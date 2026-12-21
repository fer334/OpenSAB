package com.opensab.cluster.safety

import com.opensab.cluster.NavigationAction
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrashAlertControllerTest {

    private fun recordingCues(played: MutableList<Cue>): CuePlayer = object : CuePlayer {
        override fun play(cue: Cue) {
            played += cue
        }
    }

    @Test
    fun countdownExpiresAndSendsEmergencySmsWithCoordinates() = runTest {
        val sent = mutableListOf<Pair<String, String>>()
        val smsSender = object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String): Boolean {
                sent += recipientNumber to text
                return true
            }
        }
        val cues = mutableListOf<Cue>()
        val controller = CrashAlertController(
            smsSender = smsSender,
            cuePlayer = recordingCues(cues),
            clockMillis = { testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(
                    enabled = true,
                    emergencyContactPhone = "+34600111222",
                    countdownSeconds = 15,
                )
            },
            lastKnownPosition = { 42.2328 to -8.7226 },
            currentVehicleName = { "Forza 750" },
            resultDisplayMillis = 2_000L,
        )
        controller.attach(backgroundScope)

        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = false), controller.state.value)

        advanceTimeBy(15_000L)
        runCurrent()

        assertEquals(1, sent.size)
        assertEquals("+34600111222", sent[0].first)
        assertTrue(sent[0].second.contains("mlat=42.23280&mlon=-8.72260"))
        assertTrue(sent[0].second.contains("Forza 750"))
        assertEquals(CrashAlertState.SosSent(isSimulation = false), controller.state.value)
        assertTrue(cues.contains(Cue.SUCCESS))

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)
    }

    @Test
    fun simulationNeverSendsRealSms() = runTest {
        var smsCount = 0
        val smsSender = object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String): Boolean {
                smsCount++
                return true
            }
        }
        val controller = CrashAlertController(
            smsSender = smsSender,
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
            resultDisplayMillis = 1_000L,
        )
        controller.attach(backgroundScope)

        controller.startCountdown(isSimulation = true)
        advanceTimeBy(15_000L)
        runCurrent()

        assertEquals(0, smsCount)
        assertEquals(CrashAlertState.SosSent(isSimulation = true), controller.state.value)
    }

    @Test
    fun anyHandlebarPressOnCountdownPageCancelsWithoutSendingSms() = runTest {
        var smsCount = 0
        val smsSender = object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String): Boolean {
                smsCount++
                return true
            }
        }
        val controller = CrashAlertController(
            smsSender = smsSender,
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
        )
        controller.attach(backgroundScope)
        val page = CrashCountdownPageProvider(controller)

        controller.startCountdown(isSimulation = false)
        runCurrent()

        val frame = page.render(1) as ProjectionFrame.LiveScreen
        assertEquals(IconId.IC_NONE, frame.contentIconId)
        assertEquals("15s", frame.contentTextLine2)

        val aliases = page.mirror().actions.single().aliases
        assertTrue(aliases.containsAll(setOf(FunctionId.VOLUME_UP, FunctionId.VOLUME_DOWN, FunctionId.VOLUME_MUTE)))
        assertEquals(NavigationAction.Pop, page.onInput(FunctionId.SELECT))
        assertEquals(CrashAlertState.Idle, controller.state.value)

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(0, smsCount)
    }

    @Test
    fun cancellingOverrideScopeResetsStateToIdleSoSubsequentAlertsCanStart() = runTest {
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
        )
        val uiScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        controller.startCountdown(isSimulation = true, overrideScope = uiScope)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = true), controller.state.value)

        // Simulates leaving Settings screen before the simulation finishes.
        uiScope.cancel()
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        // A real session countdown must still be able to start afterwards.
        controller.attach(backgroundScope)
        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = false), controller.state.value)
    }

    @Test
    fun startCountdownOnAlreadyCancelledScopeLeavesStateIdle() = runTest {
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
        )
        val cancelledOverride = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).apply { cancel() }
        controller.startCountdown(isSimulation = true, overrideScope = cancelledOverride)
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        val cancelledSession = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).apply { cancel() }
        controller.attach(cancelledSession)
        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)
    }

    @Test
    fun locationLookupErrorDoesNotAbortEmergencySms() = runTest {
        val sent = mutableListOf<Pair<String, String>>()
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    sent += recipientNumber to text
                    return true
                }
            },
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
            lastKnownPosition = { throw IllegalStateException("Location provider unavailable") },
            resultDisplayMillis = 1_000L,
        )
        controller.attach(backgroundScope)

        controller.startCountdown(isSimulation = false)
        advanceTimeBy(15_000L)
        runCurrent()

        assertEquals(1, sent.size)
        assertTrue(sent[0].second.contains("GPS location unavailable"))
        assertEquals(CrashAlertState.SosSent(isSimulation = false), controller.state.value)
    }

    @Test
    fun slowLocationLookupTimesOutAndStillDispatchesEmergencySms() = runTest {
        val sent = mutableListOf<Pair<String, String>>()
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    sent += recipientNumber to text
                    return true
                }
            },
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
            lastKnownPosition = {
                delay(60_000L)
                42.0 to -8.0
            },
            resultDisplayMillis = 1_000L,
        )
        controller.attach(backgroundScope)

        controller.startCountdown(isSimulation = false)
        advanceTimeBy(15_000L + CrashAlertController.LOCATION_LOOKUP_TIMEOUT_MILLIS + 100L)
        runCurrent()

        assertEquals(1, sent.size)
        assertTrue(sent[0].second.contains("GPS location unavailable"))
        assertEquals(CrashAlertState.SosSent(isSimulation = false), controller.state.value)
    }

    @Test
    fun logsActualMessageInsteadOfSwallowingItBehindTag() = runTest {
        val logged = mutableListOf<String>()
        val sink = LogSink { _, _, message, _ -> if (message != null) logged += message }
        Log.install(sink)
        try {
            val controller = CrashAlertController(
                smsSender = object : SmsSender {
                    override suspend fun send(recipientNumber: String, text: String) = true
                },
                cuePlayer = recordingCues(mutableListOf()),
                clockMillis = { testScheduler.currentTime },
                currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
            )
            controller.attach(backgroundScope)
            controller.startCountdown(isSimulation = true)
            runCurrent()
            controller.cancel()

            assertTrue("Expected countdown start message in logs, got $logged", logged.any { it.contains("countdown", ignoreCase = true) })
            assertTrue("Expected cancel message in logs, got $logged", logged.any { it.contains("cancel", ignoreCase = true) })
            assertFalse("Log message must not be a bare class tag", logged.any { it == "CrashAlertController" })
        } finally {
            Log.uninstall(sink)
        }
    }

    @Test
    fun realCrashPreemptsActiveSimulationCountdownAndDispatchesRealSms() = runTest {
        val sent = mutableListOf<Pair<String, String>>()
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    sent += recipientNumber to text
                    return true
                }
            },
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(
                    enabled = true,
                    emergencyContactPhone = "+34600111222",
                    countdownSeconds = 15,
                )
            },
            resultDisplayMillis = 1_000L,
        )
        controller.attach(backgroundScope)

        controller.startCountdown(isSimulation = true)
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(10, isSimulation = true), controller.state.value)

        // Real crash arrives while simulation is active -> must immediately preempt simulation.
        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = false), controller.state.value)

        // Advance past when the cancelled simulation would have ended (10s): real countdown still active.
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(5, isSimulation = false), controller.state.value)
        assertEquals(0, sent.size)

        // Remaining 5s expire -> real SOS SMS is sent.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, sent.size)
        assertEquals(CrashAlertState.SosSent(isSimulation = false), controller.state.value)
    }

    @Test
    fun simulationDoesNotPreemptRealCrashCountdown() = runTest {
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(
                    enabled = true,
                    emergencyContactPhone = "+34600111222",
                    countdownSeconds = 15,
                )
            },
        )
        controller.attach(backgroundScope)

        controller.startCountdown(isSimulation = false)
        runCurrent()
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(12, isSimulation = false), controller.state.value)

        controller.startCountdown(isSimulation = true)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(12, isSimulation = false), controller.state.value)
    }

    @Test
    fun cancelSimulationOnlyCancelsSimulationButLeavesRealCountdownActive() = runTest {
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = recordingCues(mutableListOf()),
            clockMillis = { testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(
                    enabled = true,
                    emergencyContactPhone = "+34600111222",
                    countdownSeconds = 15,
                )
            },
        )
        controller.attach(backgroundScope)

        controller.startCountdown(isSimulation = true)
        runCurrent()
        controller.cancel(simulationOnly = true)
        assertEquals(CrashAlertState.Idle, controller.state.value)

        controller.startCountdown(isSimulation = false)
        runCurrent()
        controller.cancel(simulationOnly = true)
        assertEquals(CrashAlertState.Countdown(15, isSimulation = false), controller.state.value)

        controller.cancel(simulationOnly = false)
        assertEquals(CrashAlertState.Idle, controller.state.value)
    }
}
