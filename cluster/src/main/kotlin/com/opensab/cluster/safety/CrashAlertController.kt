package com.opensab.cluster.safety

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.EmergencySmsFormatter
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Live state of an active crash alert countdown or SOS dispatch. */
sealed interface CrashAlertState {
    data object Idle : CrashAlertState
    data class Countdown(val secondsRemaining: Int, val isSimulation: Boolean = false) : CrashAlertState
    data object SosSending : CrashAlertState
    data class SosSent(val isSimulation: Boolean = false) : CrashAlertState
    data object SosFailed : CrashAlertState

    fun isSimulationState(): Boolean = when (this) {
        is Countdown -> isSimulation
        is SosSent -> isSimulation
        Idle, SosSending, SosFailed -> false
    }

    fun isRealAlertActive(): Boolean = when (this) {
        is Countdown -> !isSimulation
        is SosSent -> !isSimulation
        SosSending, SosFailed -> true
        Idle -> false
    }
}

/**
 * Single owner of the crash-alert countdown and emergency SMS dispatch.
 *
 * **Owner:** [CrashDetectionParticipant] attaches/detaches the session [CoroutineScope].
 * Any handlebar press cancels immediately via [cancel]; if the countdown reaches zero without
 * cancellation, dispatches the SOS SMS (unless [isSimulation] is true).
 *
 * All transitions of [scope], [countdownJob], [activeRunId], [lastRealSos] and [_state]
 * are serialized under [lock] because UI simulations run on the main thread while session
 * monitoring runs on the session dispatcher.
 *
 * Each real countdown job owns its own bounded wake lease through SMS dispatch.
 *
 * [CrashAlertController] owns both acceptance of [cancel] and the SMS commitment decision.
 * The sender requests commitment immediately before dispatch. Under [lock] the current run
 * commits the cooldown and enters [CrashAlertState.SosSending], which a rider press cannot cancel.
 *
 * **Post-SOS cooldown:** once a real SOS SMS is committed, further real countdowns are ignored
 * for [postSosCooldownMillis], measured with [clockMillis], a monotonic clock that includes
 * deep sleep. This prevents repeated impacts from flooding the emergency contact. Simulations
 * bypass the cooldown. The controller retains it across [detach] and Bluetooth reconnects,
 * and clears it only when the sender reports a definitive rejection of that commitment.
 */
class CrashAlertController(
    private val smsSender: SmsSender,
    private val cuePlayer: CuePlayer,
    private val currentSettings: () -> CrashAlertSettings,
    private val clockMillis: () -> Long,
    private val lastKnownPosition: suspend () -> Pair<Double, Double>? = { null },
    private val currentVehicleName: () -> String? = { null },
    private val resultDisplayMillis: Long = DEFAULT_RESULT_DISPLAY_MILLIS,
    private val postSosCooldownMillis: Long = DEFAULT_POST_SOS_COOLDOWN_MILLIS,
    private val holdAwake: (timeoutMillis: Long) -> AutoCloseable? = { null },
) {
    private data class SosCommit(val runId: Long, val atMillis: Long)

    private val _state = MutableStateFlow<CrashAlertState>(CrashAlertState.Idle)
    val state: StateFlow<CrashAlertState> = _state.asStateFlow()

    private val lock = Any()
    private var activeRunId: Long = 0L
    private var scope: CoroutineScope? = null
    private var countdownJob: Job? = null
    private var lastRealSos: SosCommit? = null

    fun attach(sessionScope: CoroutineScope) {
        synchronized(lock) {
            scope = sessionScope
        }
    }

    fun detach() {
        val jobToCancel = synchronized(lock) {
            ++activeRunId
            val job = countdownJob
            countdownJob = null
            _state.value = CrashAlertState.Idle
            scope = null
            job
        }
        jobToCancel?.cancel()
    }

    fun startCountdown(isSimulation: Boolean = false, overrideScope: CoroutineScope? = null) {
        val settings = currentSettings()
        val totalSeconds = settings.normalizedCountdownSeconds()

        var jobToCancel: Job? = null
        var jobToStart: Job? = null
        synchronized(lock) {
            val targetScope = overrideScope ?: scope ?: return
            if (!targetScope.isActive) return
            val currentState = _state.value
            val canStart = currentState is CrashAlertState.Idle ||
                (!isSimulation && currentState.isSimulationState())
            if (!canStart) return
            if (!isSimulation && isInPostSosCooldownLocked()) {
                Log.w("Ignoring crash alert: a real SOS was committed less than %dms ago", postSosCooldownMillis)
                return
            }

            val deadlineMillis = clockMillis() + totalSeconds * 1_000L
            val runId = ++activeRunId
            jobToCancel = countdownJob
            _state.value = CrashAlertState.Countdown(totalSeconds, isSimulation = isSimulation)
            val job = targetScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val wakeLease = if (isSimulation) null else holdAwakeBestEffort(
                        (deadlineMillis - clockMillis()).coerceAtLeast(0L) + SOS_DISPATCH_WAKE_BUDGET_MILLIS
                    )
                    wakeLease.use {
                        var lastTick: Int? = null
                        while (true) {
                            val remainingMillis = deadlineMillis - clockMillis()
                            if (remainingMillis <= 0L) break
                            val secondsRemaining = ((remainingMillis + 999L) / 1_000L).toInt()
                            if (secondsRemaining != lastTick) {
                                if (!updateStateIfCurrent(
                                        runId, CrashAlertState.Countdown(secondsRemaining, isSimulation)
                                    )
                                ) return@launch
                                if (lastTick == null || secondsRemaining % 5 == 0 || secondsRemaining <= 3) {
                                    cuePlayer.play(Cue.FAILURE)
                                }
                                lastTick = secondsRemaining
                            }
                            val nextTickAt = deadlineMillis - (secondsRemaining - 1) * 1_000L
                            delay(nextTickAt - clockMillis())
                        }
                        ensureActive()

                        if (isSimulation) {
                            Log.i("Simulated crash countdown finished (no SMS sent)")
                            if (!updateStateIfCurrent(runId, CrashAlertState.SosSent(isSimulation = true))) {
                                return@launch
                            }
                            cuePlayer.play(Cue.SUCCESS)
                        } else {
                            val phone = settings.emergencyContactPhone.trim()
                            if (phone.isEmpty()) {
                                Log.w("Crash countdown expired with no emergency phone configured")
                                if (!updateStateIfCurrent(runId, CrashAlertState.SosFailed)) {
                                    return@launch
                                }
                                cuePlayer.play(Cue.FAILURE)
                            } else {
                                val pos = resolvePositionBestEffort()
                                val sms = EmergencySmsFormatter.format(
                                    latitude = pos?.first,
                                    longitude = pos?.second,
                                    vehicleName = currentVehicleName(),
                                )
                                val sent = smsSender.send(
                                    phone,
                                    sms,
                                    tryCommit = { tryCommitSos(runId) },
                                    onDispatchRejected = { rollbackSosCommit(runId) },
                                )
                                if (sent) {
                                    if (!updateStateIfCurrent(runId, CrashAlertState.SosSent())) return@launch
                                    Log.w("Emergency SOS SMS dispatched")
                                    cuePlayer.play(Cue.SUCCESS)
                                } else {
                                    if (!updateStateIfCurrent(runId, CrashAlertState.SosFailed)) return@launch
                                    Log.e("Emergency SOS SMS failed")
                                    cuePlayer.play(Cue.FAILURE)
                                }
                            }
                        }
                    }

                    delay(resultDisplayMillis)
                } finally {
                    resetIfCurrent(runId)
                }
            }
            countdownJob = job
            job.invokeOnCompletion { resetIfCurrent(runId) }
            jobToStart = job
        }
        jobToCancel?.cancel()
        val started = jobToStart
        if (started != null) {
            Log.w("Starting crash alert countdown (%ds, simulation=%s)", totalSeconds, isSimulation)
            started.start()
        }
    }

    fun cancel(playCue: Boolean = true, simulationOnly: Boolean = false): Boolean {
        val (jobToCancel, wasCountdown) = synchronized(lock) {
            val current = _state.value
            if (current is CrashAlertState.Idle || current is CrashAlertState.SosSending) return false
            if (simulationOnly && !current.isSimulationState()) return false
            ++activeRunId
            val job = countdownJob
            countdownJob = null
            _state.value = CrashAlertState.Idle
            job to (current is CrashAlertState.Countdown)
        }
        jobToCancel?.cancel()
        if (wasCountdown) {
            Log.i("Crash alert cancelled by rider")
            if (playCue) cuePlayer.play(Cue.LEAVE)
        }
        return true
    }

    private fun tryCommitSos(runId: Long): Boolean = synchronized(lock) {
        if (activeRunId != runId || _state.value !is CrashAlertState.Countdown) return false
        lastRealSos = SosCommit(runId, clockMillis())
        _state.value = CrashAlertState.SosSending
        true
    }

    private fun rollbackSosCommit(runId: Long) {
        synchronized(lock) {
            if (lastRealSos?.runId == runId) lastRealSos = null
        }
    }

    private fun isInPostSosCooldownLocked(): Boolean {
        val sentAt = lastRealSos?.atMillis ?: return false
        return clockMillis() - sentAt < postSosCooldownMillis
    }

    private fun updateStateIfCurrent(runId: Long, next: CrashAlertState): Boolean = synchronized(lock) {
        if (activeRunId != runId) return false
        _state.value = next
        true
    }

    private fun resetIfCurrent(runId: Long) {
        synchronized(lock) {
            if (activeRunId == runId) {
                countdownJob = null
                _state.value = CrashAlertState.Idle
            }
        }
    }

    private fun holdAwakeBestEffort(timeoutMillis: Long): AutoCloseable? = try {
        holdAwake(timeoutMillis)
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        Log.w(e, "Crash SOS wake lock failed; continuing the countdown without it")
        null
    }

    private suspend fun resolvePositionBestEffort(): Pair<Double, Double>? = try {
        withTimeoutOrNull(LOCATION_LOOKUP_TIMEOUT_MILLIS) {
            lastKnownPosition()
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        Log.w(e, "Crash SOS location lookup failed; dispatching without coordinates")
        null
    }

    companion object {
        // Covers the 3 s position lookup, 10 s SMS result wait and dispatch overhead.
        private const val SOS_DISPATCH_WAKE_BUDGET_MILLIS = 15_000L
        const val DEFAULT_RESULT_DISPLAY_MILLIS = 5_000L
        const val LOCATION_LOOKUP_TIMEOUT_MILLIS = 3_000L
        const val DEFAULT_POST_SOS_COOLDOWN_MILLIS = 60_000L
    }
}
