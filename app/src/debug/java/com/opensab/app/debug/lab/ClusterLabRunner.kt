package com.opensab.app.debug.lab

import android.os.SystemClock
import com.opensab.app.debug.lab.LabRawFrameCodec.toHex
import com.opensab.cluster.BaseStateManager
import com.opensab.logging.Log
import com.opensab.logging.journal.JournalReader
import com.opensab.logging.journal.OpenJournalSnapshot
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.InputSource
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.LiveSessionLink
import com.opensab.sab.session.LiveSessionLinkHolder
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.projection.ControlPointGateway
import com.opensab.sab.session.projection.RawControlPointResponse
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext

/**
 * Single owner of a lab run: preflight, the exclusive hold through [LabWireGuard], the probe loop,
 * the monitors that end it early, and the bundle on disk.
 *
 * One run at a time. Every exit — completion, [stop], a lost link, HU_MODE, a replaced session, a
 * priority interrupt, the time budget, an unresponsive BTU or a cancelled caller — goes through the
 * same finalization: the wire is released (with a DismissModal when a modal may be up) before the
 * summary is written and before anyone waits for the video to finalize.
 *
 * All timestamps come from [monoClockNs], the clock the camera events share, so the PC side can
 * align probes and frames without extrapolating.
 */
@Singleton
class ClusterLabRunner(
    private val liveLinkHolder: LiveSessionLinkHolder,
    private val inputDispatcher: InputDispatcher,
    private val baseStateManager: BaseStateManager,
    private val controlPointGateway: ControlPointGateway,
    private val requestIdGenerator: RequestIdGenerator,
    private val journalReader: JournalReader,
    private val wireGuard: LabWireGuard,
    private val monoClockNs: () -> Long,
    private val wallClockMs: () -> Long,
    private val ioContext: CoroutineContext,
    private val linkPollMs: Long = LINK_POLL_MS
) {

    @Inject constructor(
        liveLinkHolder: LiveSessionLinkHolder,
        inputDispatcher: InputDispatcher,
        baseStateManager: BaseStateManager,
        controlPointGateway: ControlPointGateway,
        requestIdGenerator: RequestIdGenerator,
        journalReader: JournalReader,
        wireGuard: LabWireGuard
    ) : this(
        liveLinkHolder, inputDispatcher, baseStateManager, controlPointGateway, requestIdGenerator, journalReader,
        wireGuard, { SystemClock.elapsedRealtimeNanos() }, { System.currentTimeMillis() }, Dispatchers.IO
    )

    val overlayGuide = LabOverlayGuide()
    private val _overlayResume = MutableStateFlow<LabOverlayResume?>(null)
    val overlayResume = _overlayResume.asStateFlow()

    private val running = AtomicBoolean(false)
    private val activeRun = AtomicReference<ActiveRun?>(null)
    private val _progress = MutableStateFlow(LabProgress.Idle)
    val progress: StateFlow<LabProgress> = _progress.asStateFlow()

    /** The first abort reason wins; aborting cancels the probe loop, never the finalization. */
    private class ActiveRun {
        val abortReason = AtomicReference<String?>(null)
        val work = AtomicReference<Job?>(null)

        fun abort(reason: String) {
            if (abortReason.compareAndSet(null, reason)) {
                Log.w("Cluster lab aborting: %s", reason)
                work.get()?.cancel()
            }
        }
    }

    fun checkPreflight(standalone: LabExtension? = null): PreflightStatus {
        val blockers = mutableListOf<PreflightBlocker>()
        if (running.get() || wireGuard.isHeld) blockers += PreflightBlocker.ALREADY_RUNNING
        val link = liveLinkHolder.current
        when {
            link == null || link.session.isClosed || link.session.connected == null -> blockers += PreflightBlocker.NO_SESSION
            link.transport.connectionState.value !is BleConnectionState.Connected ->
                blockers += PreflightBlocker.BLE_DISCONNECTED
        }
        if (standalone != null && wireGuard.isSabModeRetryActive) {
            blockers += PreflightBlocker.SAB_MODE_RETRY_ACTIVE
        }
        if (standalone == null && inputDispatcher.screenGrant.value != ScreenGrant.CONFIRMED) {
            blockers += PreflightBlocker.NOT_CONFIRMED_SAB_MODE
        } else if (standalone != LabExtension.OPT_GATT_PASSIVE_SNIFF &&
            !baseStateManager.isReadyForLab(requireConfirmedGrant = standalone == null)
        ) {
            blockers += PreflightBlocker.ENGINE_BUSY
        }
        return PreflightStatus(blockers)
    }

    /** Idempotent: a second call, or a call with no run, does nothing. */
    fun stop() {
        activeRun.get()?.abort(LabAbortReason.USER_STOPPED)
    }

    /**
     * Runs one lab session to the end and returns its final progress.
     *
     * [onCameraEventSinkReady] receives the sink that appends to `camera_events.jsonl` once the run
     * directory exists, and `null` once it is closed. [onRunDirReady] runs right after the run
     * directory and camera event sink exist, before taking the cluster wire (for starting video
     * recording into the same run folder). [onBeforeReleaseAfterRun] runs after the last probe and
     * before the wire is released, bounded to [HOOK_TIMEOUT_MS]. [onAfterWireReleased] runs after
     * the cluster wire is restored and before closing `camera_events.jsonl` and writing
     * `summary.json` (for awaiting video finalization without holding the motorcycle cluster).
     */
    suspend fun run(
        config: LabRunConfig,
        outputRoot: File,
        videoClock: LabVideoClock?,
        onCameraEventSinkReady: (((LabCameraEvent) -> Unit)?) -> Unit = {},
        onRunDirReady: (suspend (File) -> Unit)? = null,
        onBeforeReleaseAfterRun: (suspend () -> Unit)? = null,
        onAfterWireReleased: (suspend () -> Unit)? = null,
        requestHandover: (suspend () -> Result<Unit>)? = null
    ): LabProgress {
        require(config.extensions.none { it.isStandalone } || config.standalone != null)
        require(config.standalone != LabExtension.OPT_HANDOVER_NATIVE_OVERLAY || requestHandover != null)
        val preflight = checkPreflight(config.standalone)
        if (!preflight.ready) return blocked(preflight.blockers)
        if (!running.compareAndSet(false, true)) return blocked(listOf(PreflightBlocker.ALREADY_RUNNING))
        val run = ActiveRun()
        activeRun.set(run)
        try {
            return withContext(ioContext) {
                execute(
                    config = config,
                    outputRoot = outputRoot,
                    videoClock = videoClock,
                    onCameraEventSinkReady = onCameraEventSinkReady,
                    onRunDirReady = onRunDirReady,
                    onBeforeReleaseAfterRun = onBeforeReleaseAfterRun,
                    onAfterWireReleased = onAfterWireReleased,
                    requestHandover = requestHandover,
                    run = run
                )
            }
        } finally {
            activeRun.compareAndSet(run, null)
            running.set(false)
        }
    }

    private fun blocked(blockers: List<PreflightBlocker>): LabProgress =
        LabProgress.Idle.copy(state = LabRunState.PREFLIGHT_BLOCKED, abortReason = blockers.joinToString(",")).also {
            _progress.value = it
        }

    // --- One run -------------------------------------------------------------------------------

    private class Tally {
        var completed = 0
        var ack = 0
        var nack = 0
        var timeout = 0
        var lastRttMs: Long? = null
        var lastTxHex: String? = null
        var lastRxHex: String? = null
        var currentSuite: LabSuiteId? = null
        var currentLabel: String? = null
        var modalPossible = false
        var videoRecorded = false
        var seq = 0L
        val outcomes = linkedMapOf<String, MutableMap<String, Int>>()
        val rtts = linkedMapOf<String, MutableList<Long>>()

        fun count(suite: LabSuiteId, outcome: ProbeOutcome, rttMs: Long?) {
            val perSuite = outcomes.getOrPut(suite.name) { linkedMapOf() }
            perSuite[outcome.name] = (perSuite[outcome.name] ?: 0) + 1
            if (rttMs != null) rtts.getOrPut(suite.name) { mutableListOf() } += rttMs
            when (outcome) {
                ProbeOutcome.ACK -> ack++
                ProbeOutcome.NACK -> nack++
                ProbeOutcome.TIMEOUT -> timeout++
                else -> Unit
            }
        }
    }

    private class Context(
        val runId: String,
        val runDir: File,
        val link: LiveSessionLink,
        val config: LabRunConfig,
        val plan: List<LabProbe>,
        val remainingDwellMs: LongArray,
        val startMonoNs: Long,
        val startWallMs: Long,
        val writer: LabArtifactWriter,
        val videoClock: LabVideoClock?,
        val journalSnapshot: OpenJournalSnapshot?,
        val run: ActiveRun,
        val tally: Tally = Tally(),
        val cleanupErrors: MutableList<String> = mutableListOf(),
        val overlaySteps: MutableList<String> = mutableListOf()
    )

    private suspend fun execute(
        config: LabRunConfig,
        outputRoot: File,
        videoClock: LabVideoClock?,
        onCameraEventSinkReady: (((LabCameraEvent) -> Unit)?) -> Unit,
        onRunDirReady: (suspend (File) -> Unit)?,
        onBeforeReleaseAfterRun: (suspend () -> Unit)?,
        onAfterWireReleased: (suspend () -> Unit)?,
        requestHandover: (suspend () -> Result<Unit>)?,
        run: ActiveRun
    ): LabProgress {
        val link = liveLinkHolder.current ?: return blocked(listOf(PreflightBlocker.NO_SESSION))
        val journalSnapshot = journalReader.openSessionSnapshot(link.session.id)
        val startWallMs = wallClockMs()
        val startMonoNs = monoClockNs()
        val runId = uniqueRunId(outputRoot, formatUtc(startWallMs, "yyyyMMdd-HHmmss"))
        val runDir = File(outputRoot, runId)
        val plan = if (config.standalone == null) LabProbeCatalog.build(config, runId.takeLast(4)) else emptyList()
        val remaining = LongArray(plan.size + 1)
        for (i in plan.indices.reversed()) remaining[i] = remaining[i + 1] + plan[i].dwellMs
        val ctx = Context(
            runId, runDir, link, config, plan, remaining, startMonoNs, startWallMs,
            LabArtifactWriter(runDir), videoClock, journalSnapshot, run
        )
        publish(ctx, LabRunState.STARTING)
        try {
            ctx.writer.writeGattInventory(link.transport.gattInventorySnapshot(), link.transport.negotiatedMtu)
        } catch (failure: Exception) {
            ctx.cleanupErrors += "GATT_INVENTORY: ${failure.javaClass.simpleName}"
            Log.w(failure, "Cluster lab could not write the GATT inventory")
        }
        onCameraEventSinkReady(ctx.writer::appendCameraEvent)
        if (onRunDirReady != null) {
            try {
                onRunDirReady(runDir)
            } catch (failure: Throwable) {
                val callerCancelled = failure.isCancellationOfTheCaller()
                run.abort(if (callerCancelled) LabAbortReason.CANCELLED else "RUN_DIR_HOOK: ${failure.javaClass.simpleName}")
                withContext(NonCancellable) {
                    finalizeRun(ctx, null, null, onAfterWireReleased, onCameraEventSinkReady, failed = true)
                }
                if (callerCancelled) throw failure
                return _progress.value
            }
        }

        val passive = config.standalone == LabExtension.OPT_GATT_PASSIVE_SNIFF
        val guided = config.standalone == LabExtension.OPT_HANDOVER_NATIVE_OVERLAY
        val token = try {
            if (passive) {
                wireGuard.checkStandaloneAdmission(link)
                null
            } else wireGuard.acquire(
                link,
                onPriorityInterrupt = { run.abort(LabAbortReason.PRIORITY_INTERRUPT) },
                onSessionClosed = { run.abort(LabAbortReason.SESSION_CLOSED) },
                requireConfirmedGrant = !guided
            )
        } catch (failure: Throwable) {
            val callerCancelled = failure.isCancellationOfTheCaller()
            val reason = if (callerCancelled) {
                LabAbortReason.CANCELLED
            } else {
                "${LabAbortReason.ACQUIRE_FAILED}:" + ((failure as? LabWireGuard.AcquireException)?.reason ?: failure.javaClass.simpleName)
            }
            run.abort(reason)
            withContext(NonCancellable) {
                finalizeRun(ctx, null, null, onAfterWireReleased, onCameraEventSinkReady, failed = true)
            }
            if (callerCancelled) throw failure
            return _progress.value
        }

        try {
            ctx.tally.videoRecorded = ctx.videoClock?.isRecording == true
            publish(ctx, LabRunState.RUNNING)
            coroutineScope {
                val monitors = launch(start = CoroutineStart.UNDISPATCHED) { monitor(ctx) }
                val work = launch {
                    when {
                        passive -> executePassiveGatt(ctx)
                        guided -> executeOverlay(ctx, checkNotNull(token), checkNotNull(requestHandover))
                        else -> executePlan(ctx, checkNotNull(token))
                    }
                }
                run.work.set(work)
                if (run.abortReason.get() != null) work.cancel()
                work.join()
                monitors.cancel()
            }
        } finally {
            if (!currentCoroutineContext().isActive) run.abort(LabAbortReason.CANCELLED)
            withContext(NonCancellable) {
                finalizeRun(ctx, token, onBeforeReleaseAfterRun, onAfterWireReleased, onCameraEventSinkReady, failed = false)
            }
        }
        return _progress.value
    }

    private suspend fun monitor(ctx: Context) = coroutineScope {
        val link = ctx.link
        launch(start = CoroutineStart.UNDISPATCHED) {
            link.transport.connectionState.first { it !is BleConnectionState.Connected }
            ctx.run.abort(LabAbortReason.BLE_DISCONNECTED)
        }
        if (ctx.config.standalone == null) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                inputDispatcher.screenGrant.first { it == ScreenGrant.NONE }
                ctx.run.abort(LabAbortReason.HU_MODE_RETURNED)
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                inputDispatcher.events.filterIsInstance<HandlebarEvent.ModeChanged>().first { it.mode == DashboardMode.HU_MODE }
                ctx.run.abort(LabAbortReason.HU_MODE_RETURNED)
            }
        }
        launch {
            while (liveLinkHolder.current === link) delay(linkPollMs)
            ctx.run.abort(LabAbortReason.SESSION_REPLACED)
        }
    }

    private suspend fun executePassiveGatt(ctx: Context) {
        ctx.tally.currentSuite = LabSuiteId.OPT_GATT_PASSIVE_SNIFF
        publish(ctx, LabRunState.RUNNING)
        val inventory = ctx.link.transport.gattInventorySnapshot()
        val budgetMs = ctx.config.maxDurationSeconds * 1_000L - LabRunConfig.TIME_BUDGET_RESERVE_MS
        if (withTimeoutOrNull(budgetMs) {
            capturePassiveGatt(LabWireGuard.passive(ctx.link.transport), inventory) { event, detail ->
                ctx.writer.appendGattEvent(LabCameraEvent(event, monoClockNs(), detail = detail))
            }
            true
        } == null) ctx.run.abort(LabAbortReason.TIME_BUDGET_EXCEEDED)
    }

    private suspend fun executeOverlay(
        ctx: Context,
        token: LabWireGuard.Token,
        requestHandover: suspend () -> Result<Unit>
    ) {
        _overlayResume.value = null
        ctx.config.overlayResume?.let { recordOverlay(ctx, "OVERLAY_RESUMED", it.previousRunId) }
        val first = ctx.config.overlayResume?.step ?: LabOverlayStep.OIL_WARNING
        val budgetMs = ctx.config.maxDurationSeconds * 1_000L - LabRunConfig.TIME_BUDGET_RESERVE_MS
        if (withTimeoutOrNull(budgetMs) {
            overlayGuide.run(first) { step, awaitDecision ->
                measureOverlayStep(ctx, token, step, awaitDecision, requestHandover)
            }
            true
        } == null) ctx.run.abort(LabAbortReason.TIME_BUDGET_EXCEEDED)
    }

    private suspend fun measureOverlayStep(
        ctx: Context,
        token: LabWireGuard.Token,
        step: LabOverlayStep,
        awaitDecision: suspend () -> LabStepResult,
        requestHandover: suspend () -> Result<Unit>
    ) = coroutineScope {
        val modeBefore = inputDispatcher.currentMode.value
        val modes = mutableListOf<Pair<Long, DashboardMode>>()
        val buttons = mutableListOf<String>()
        val frames = mutableListOf<ProbeOutcome>()
        val startedAt = monoClockNs()
        var sampler: Job? = null
        val samplingFinished = AtomicBoolean(false)
        var requestAt: Long? = null
        var receipt: String? = null
        var result: LabStepResult? = null
        recordOverlay(ctx, "OVERLAY_STEP_START", "${step.name} mode=$modeBefore")
        val listener = launch(start = CoroutineStart.UNDISPATCHED) {
            inputDispatcher.events.collect { event ->
                val now = monoClockNs()
                when (event) {
                    is HandlebarEvent.ModeChanged -> {
                        modes += now to event.mode
                        val hex = if (event.mode == DashboardMode.SAB_MODE) "09" else "0a"
                        recordOverlay(ctx, "OVERLAY_MODE", "${step.name} 0x$hex ${event.mode}", now)
                    }
                    is HandlebarEvent.ButtonPressed -> if (event.source == InputSource.HANDLEBAR) {
                        val button = "${event.functionId.name}(0x${event.functionId.value.toString(16)})"
                        buttons += button
                        recordOverlay(ctx, "OVERLAY_BUTTON", "${step.name} $button", now)
                    }
                }
            }
        }
        suspend fun sampleMenu(count: Int) {
            repeat(count) { index ->
                if (samplingFinished.get()) return
                val started = monoClockNs()
                val probe = LabProbeCatalog.overlayMenu(ctx.runId.takeLast(4), step, index == 0)
                frames += send(ctx, token, probe, ctx.tally.completed).outcome
                waitUntil(started + NS_PER_MS * 1_000)
            }
        }

        try {
            when (step) {
                LabOverlayStep.OIL_WARNING -> {
                    result = awaitDecision()
                    if (result == LabStepResult.DONE) {
                        requestAt = monoClockNs()
                        val probe = LabProbe(
                            suite = LabSuiteId.OPT_HANDOVER_NATIVE_OVERLAY,
                            label = "OIL_WARNING REQUEST_SAB_MODE",
                            slot = null,
                            dwellMs = 0
                        ) { id -> byteArrayOf(REQUEST_SAB_MODE.toByte(), id.toByte()) }
                        receipt = send(ctx, token, probe, ctx.tally.completed).outcome.name
                        sampleMenu(10)
                    }
                }
                LabOverlayStep.REQUEST_AGAIN -> {
                    result = awaitDecision()
                    if (result == LabStepResult.DONE) {
                        wireGuard.releaseControlPointForHandover(token)
                        requestAt = monoClockNs()
                        receipt = requestHandover().fold({ "ACK" }, { "FAILED(${it.javaClass.simpleName})" })
                        delay(5_000)
                    }
                }
                else -> {
                    sampler = launch { sampleMenu((step.timeoutMs / 1_000).toInt() + 2) }
                    result = awaitDecision()
                    if (result == LabStepResult.DONE) delay(2_000)
                    samplingFinished.set(true)
                    sampler.join()
                }
            }
        } finally {
            withContext(NonCancellable) {
                sampler?.cancelAndJoin()
                listener.cancelAndJoin()
                val signal = modes.firstOrNull { (at, mode) ->
                    (requestAt == null || at >= checkNotNull(requestAt)) && mode == DashboardMode.SAB_MODE
                }
                val latency = signal?.let { (at, _) -> (at - (requestAt ?: startedAt)) / NS_PER_MS }
                val reason = ctx.run.abortReason.get()
                val summary = "${step.name} result=${result ?: "INTERRUPTED"} abort=$reason " +
                    "mode=$modeBefore->${inputDispatcher.currentMode.value} 0x09=${signal != null} " +
                    "latencyMs=$latency requestReceipt=$receipt buttons=$buttons " +
                    "framesOK=${frames.count { it == ProbeOutcome.ACK }} framesKO=${frames.count { it != ProbeOutcome.ACK }}"
                ctx.overlaySteps += summary
                recordOverlay(ctx, "OVERLAY_STEP_RESULT", summary)
                if (reason in setOf(LabAbortReason.BLE_DISCONNECTED, LabAbortReason.SESSION_CLOSED, LabAbortReason.SESSION_REPLACED)) {
                    _overlayResume.value = LabOverlayResume(ctx.runId, step)
                }
            }
        }
    }

    private fun recordOverlay(ctx: Context, event: String, detail: String, at: Long = monoClockNs()) {
        ctx.writer.appendCameraEvent(LabCameraEvent(event, at, detail = detail))
    }

    private suspend fun executePlan(ctx: Context, token: LabWireGuard.Token) {
        val budgetMs = ctx.config.maxDurationSeconds * 1000L - LabRunConfig.TIME_BUDGET_RESERVE_MS
        var consecutiveTimeouts = 0
        for ((index, probe) in ctx.plan.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (liveLinkHolder.current !== ctx.link) {
                ctx.run.abort(LabAbortReason.SESSION_REPLACED)
                return
            }
            if (elapsedMs(ctx) + probe.dwellMs > budgetMs) {
                ctx.run.abort(LabAbortReason.TIME_BUDGET_EXCEEDED)
                return
            }
            val sent = send(ctx, token, probe, index)
            when (sent.outcome) {
                ProbeOutcome.TIMEOUT -> {
                    consecutiveTimeouts++
                    if (consecutiveTimeouts >= 2) {
                        val golden = LabProbeCatalog.goldenControl(probe.suite, ctx.config.dwellMs)
                        val control = send(ctx, token, golden, index)
                        if (control.outcome != ProbeOutcome.ACK) {
                            ctx.run.abort(LabAbortReason.BTU_UNRESPONSIVE)
                            return
                        }
                        consecutiveTimeouts = 0
                        control.txMonoNs?.let { waitUntil(it + golden.dwellMs * NS_PER_MS) }
                    }
                }
                ProbeOutcome.TRANSPORT_ERROR -> {
                    ctx.run.abort(LabAbortReason.TRANSPORT_ERROR)
                    return
                }
                ProbeOutcome.ACK, ProbeOutcome.NACK -> consecutiveTimeouts = 0
                else -> Unit
            }
            sent.txMonoNs?.let { waitUntil(it + probe.dwellMs * NS_PER_MS) }
        }
    }

    private class Sent(val outcome: ProbeOutcome, val txMonoNs: Long?)

    /** One probe on the wire, or its skip, recorded before and after. */
    private suspend fun send(ctx: Context, token: LabWireGuard.Token, probe: LabProbe, index: Int): Sent {
        val tally = ctx.tally
        val requestId = requestIdGenerator.nextId()
        val payload = probe.buildPayload(requestId)
        val command = if (probe.suite == LabSuiteId.OPT_HANDOVER_NATIVE_OVERLAY &&
            payload.contentEquals(byteArrayOf(REQUEST_SAB_MODE.toByte(), requestId.toByte()))
        ) REQUEST_SAB_MODE else LabRawFrameCodec.requireLabCommand(payload)
        val seq = ++tally.seq
        tally.currentSuite = probe.suite
        tally.currentLabel = probe.label
        val base = LabProbeRecord(
            seq = seq,
            phase = LabProbeRecord.PHASE_TX_INTENT,
            suite = probe.suite.name,
            label = probe.label,
            slot = probe.slot,
            iconId = probe.iconId,
            colorId = probe.colorId,
            commandId = command,
            requestId = requestId,
            txHex = payload.toHex(),
            payloadBytes = payload.size,
            dwellMs = probe.dwellMs,
            anchorCode = probe.anchorCode,
            blank = probe.isBlankControl,
            role = if (probe.isBlankControl) "BLANK_CONTROL" else null
        )

        val skip = when {
            !capabilityAllows(ctx.link, command) -> ProbeOutcome.SKIPPED_CAPABILITY
            payload.size > ctx.link.transport.negotiatedMtu - ATT_OVERHEAD -> ProbeOutcome.SKIPPED_MTU
            else -> null
        }
        if (skip != null) {
            ctx.writer.appendProbe(base.copy(phase = LabProbeRecord.PHASE_RESULT, outcome = skip.name))
            tally.completed++
            tally.count(probe.suite, skip, null)
            publish(ctx, LabRunState.RUNNING, index + 1)
            return Sent(skip, null)
        }

        ctx.writer.appendProbe(base)
        if (probe.isPopup && !probe.isDismiss) tally.modalPossible = true
        val txMonoNs = monoClockNs()
        var error: String? = null
        val response: RawControlPointResponse? = try {
            if (probe.suite == LabSuiteId.OPT_HANDOVER_NATIVE_OVERLAY && command != REQUEST_SAB_MODE) {
                controlPointGateway.dispatchRaw(token.lease, command, requestId, payload, timeoutMs = 750L)
            } else {
                controlPointGateway.dispatchRaw(token.lease, command, requestId, payload)
            }
        } catch (failure: Throwable) {
            if (failure.isCancellationOfTheCaller()) throw failure
            error = failure.javaClass.simpleName + (failure.message?.let { ": $it" } ?: "")
            null
        }
        val rxMonoNs = monoClockNs()
        val outcome = when {
            response == null -> ProbeOutcome.TRANSPORT_ERROR
            response.timedOut -> ProbeOutcome.TIMEOUT
            response.statusCode == STATUS_SUCCESS || response.statusCode == STATUS_SUCCESS_ALT -> ProbeOutcome.ACK
            else -> ProbeOutcome.NACK
        }
        if (probe.isDismiss && outcome == ProbeOutcome.ACK) tally.modalPossible = false
        val settleMonoNs = txMonoNs + probe.dwellMs * NS_PER_MS
        val clock = ctx.videoClock
        if (clock?.isRecording == true) tally.videoRecorded = true
        val rxHex = response?.rxRaw?.toHex()
        ctx.writer.appendProbe(
            base.copy(
                phase = LabProbeRecord.PHASE_RESULT,
                rxRawHex = rxHex,
                statusCode = response?.statusCode,
                errorPosition = response?.errorPosition,
                rttMs = response?.rttMs,
                outcome = outcome.name,
                txMonoNs = txMonoNs,
                rxMonoNs = if (response?.matched == true) rxMonoNs else null,
                settleMonoNs = settleMonoNs,
                videoOffsetMs = clock?.offsetMsFor(txMonoNs),
                videoSettledOffsetMs = clock?.offsetMsFor(settleMonoNs),
                unexpectedRxHex = response?.unexpectedRx?.takeIf { it.isNotEmpty() }?.map { it.toHex() },
                error = error
            )
        )
        tally.completed++
        tally.count(probe.suite, outcome, response?.rttMs)
        tally.lastRttMs = response?.rttMs
        tally.lastTxHex = base.txHex
        tally.lastRxHex = rxHex
        publish(ctx, LabRunState.RUNNING, index + 1)
        return Sent(outcome, txMonoNs)
    }

    private fun capabilityAllows(link: LiveSessionLink, command: Int): Boolean {
        val raw = link.session.connected?.vehicle?.vehicleInfo?.displayCapability
        if (raw == null || raw.isEmpty()) return true
        val declared = raw[0].toInt() and 0xFF
        val needed = when (command) {
            REQUEST_SAB_MODE -> return true
            LabRawFrameCodec.CMD_MYSTERY_BOX -> VehicleCapabilities.CAP_MYSTERY_BOX
            LabRawFrameCodec.CMD_POP_UP -> VehicleCapabilities.CAP_POP_UP_DISPLAY
            LabRawFrameCodec.CMD_ACTIVE_INDICATORS -> VehicleCapabilities.CAP_INDICATOR
            else -> return false
        }
        return declared and needed != 0
    }

    /** Absolute start-to-start deadlines: a late probe shortens the next wait, never stacks a burst. */
    private suspend fun waitUntil(deadlineMonoNs: Long) {
        val remainingMs = (deadlineMonoNs - monoClockNs()) / NS_PER_MS
        if (remainingMs > 0) delay(remainingMs)
    }

    private suspend fun finalizeRun(
        ctx: Context,
        token: LabWireGuard.Token?,
        onBeforeReleaseAfterRun: (suspend () -> Unit)?,
        onAfterWireReleased: (suspend () -> Unit)?,
        onCameraEventSinkReady: (((LabCameraEvent) -> Unit)?) -> Unit,
        failed: Boolean
    ) {
        publish(ctx, LabRunState.FINALIZING)
        var cleanupDismissSent = false
        if (token != null) {
            if (onBeforeReleaseAfterRun != null) {
                try {
                    if (withTimeoutOrNull(HOOK_TIMEOUT_MS) { onBeforeReleaseAfterRun() } == null) {
                        ctx.cleanupErrors += "BEFORE_RELEASE_HOOK: timeout"
                    }
                } catch (failure: Exception) {
                    ctx.cleanupErrors += "BEFORE_RELEASE_HOOK: ${failure.javaClass.simpleName}"
                }
            }
            val report = wireGuard.release(token, dismissModalIfNeeded = ctx.tally.modalPossible)
            ctx.cleanupErrors += report.errors
            if (report.dismissPayload != null) {
                cleanupDismissSent = true
                recordCleanup(ctx, report)
            }
        }

        if (onAfterWireReleased != null) {
            try {
                onAfterWireReleased()
            } catch (failure: Exception) {
                ctx.cleanupErrors += "AFTER_RELEASE_HOOK: ${failure.javaClass.simpleName}"
                Log.w(failure, "Cluster lab after-release hook failed")
            }
        }

        val snapshotSaved = try {
            ctx.journalSnapshot?.saveTo(File(ctx.runDir, LabArtifactWriter.SESSION_SNAPSHOT)) == true
        } catch (failure: Exception) {
            ctx.cleanupErrors += "SESSION_SNAPSHOT: ${failure.javaClass.simpleName}"
            false
        }
        val abortReason = ctx.run.abortReason.get()
        val state = when {
            failed -> LabRunState.FAILED
            abortReason != null -> LabRunState.ABORTED
            else -> LabRunState.COMPLETED
        }
        val endMonoNs = monoClockNs()
        try {
            ctx.writer.writeSummary(summary(ctx, state, abortReason, endMonoNs, snapshotSaved, cleanupDismissSent))
        } catch (failure: Exception) {
            Log.w(failure, "Cluster lab could not write summary.json")
        }
        onCameraEventSinkReady(null)
        ctx.writer.close()
        publish(ctx, state)
        Log.i("Cluster lab run %s ended %s (%s)", ctx.runId, state, abortReason ?: "no abort")
    }

    private fun recordCleanup(ctx: Context, report: LabWireGuard.ReleaseReport) {
        val payload = report.dismissPayload ?: return
        val response = report.dismissResponse
        val outcome = when {
            response == null -> ProbeOutcome.TRANSPORT_ERROR
            response.timedOut -> ProbeOutcome.TIMEOUT
            response.statusCode == STATUS_SUCCESS || response.statusCode == STATUS_SUCCESS_ALT -> ProbeOutcome.ACK
            else -> ProbeOutcome.NACK
        }
        ctx.writer.appendProbe(
            LabProbeRecord(
                seq = ++ctx.tally.seq,
                phase = LabProbeRecord.PHASE_RESULT,
                suite = LabSuiteId.CLEANUP.name,
                label = "CLEANUP DISMISS",
                slot = "POPUP",
                commandId = LabRawFrameCodec.CMD_POP_UP,
                requestId = report.dismissRequestId,
                txHex = payload.toHex(),
                payloadBytes = payload.size,
                rxRawHex = response?.rxRaw?.toHex(),
                statusCode = response?.statusCode,
                errorPosition = response?.errorPosition,
                rttMs = response?.rttMs,
                outcome = outcome.name,
                dwellMs = 0,
                txMonoNs = monoClockNs()
            )
        )
        ctx.tally.count(LabSuiteId.CLEANUP, outcome, response?.rttMs)
    }

    private fun summary(
        ctx: Context,
        state: LabRunState,
        abortReason: String?,
        endMonoNs: Long,
        snapshotSaved: Boolean,
        cleanupDismissSent: Boolean
    ): LabSummaryRecord {
        val vehicle = ctx.link.session.connected?.vehicle
        val info = vehicle?.vehicleInfo
        val stats = ctx.tally.outcomes.mapValues { (suite, outcomes) ->
            LabSuiteStatsRecord(
                total = outcomes.values.sum(),
                outcomes = outcomes.toMap(),
                rtt = ctx.tally.rtts[suite]?.takeIf { it.isNotEmpty() }?.let { rttStats(it) }
            )
        }
        return LabSummaryRecord(
            runId = ctx.runId,
            profile = ctx.config.profile.name,
            extensions = ctx.config.extensions.map { it.name }.sorted(),
            dwellMs = ctx.config.dwellMs,
            dismissDwellMs = ctx.config.dismissDwellMs,
            maxDurationSeconds = ctx.config.maxDurationSeconds,
            startedAtIso = formatUtc(ctx.startWallMs, ISO_PATTERN),
            finishedAtIso = formatUtc(ctx.startWallMs + (endMonoNs - ctx.startMonoNs) / NS_PER_MS, ISO_PATTERN),
            startMonoNs = ctx.startMonoNs,
            endMonoNs = endMonoNs,
            state = state.name,
            abortReason = abortReason,
            plannedProbes = ctx.plan.size,
            completedProbes = ctx.tally.completed,
            vehicle = LabVehicleRecord(
                series = info?.seriesCode,
                vehicleType = info?.vehicleType,
                displayCapabilityHex = info?.displayCapability?.toHex(),
                displayCapabilityReservedBits = info?.displayCapability?.firstOrNull()?.toInt()?.and(0xF8),
                switchType = info?.switchType?.name,
                categoryId = info?.categoryId,
                destinationId = info?.destinationId?.name,
                firmwareVersion = vehicle?.firmwareVersion?.versionString,
                clusterDisplay = vehicle?.clusterDisplay?.name,
                mtu = ctx.link.transport.negotiatedMtu
            ),
            stats = stats,
            videoRecorded = ctx.tally.videoRecorded,
            sessionSnapshotSaved = snapshotSaved,
            cleanupDismissSent = cleanupDismissSent,
            cleanupErrors = ctx.cleanupErrors.toList(),
            overlaySteps = ctx.overlaySteps.toList(),
            previousRunId = ctx.config.overlayResume?.previousRunId
        )
    }

    private fun rttStats(values: List<Long>): LabRttStats {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        val median = if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
        return LabRttStats(sorted.first(), median, sorted.last())
    }

    private fun elapsedMs(ctx: Context): Long = (monoClockNs() - ctx.startMonoNs) / NS_PER_MS

    private fun publish(ctx: Context, state: LabRunState, nextIndex: Int? = null) {
        val tally = ctx.tally
        _progress.value = LabProgress(
            runId = ctx.runId,
            state = state,
            currentSuite = tally.currentSuite,
            currentLabel = tally.currentLabel,
            completedProbes = tally.completed,
            totalProbes = ctx.plan.size,
            ackCount = tally.ack,
            nackCount = tally.nack,
            timeoutCount = tally.timeout,
            lastRttMs = tally.lastRttMs,
            lastTxHex = tally.lastTxHex,
            lastRxHex = tally.lastRxHex,
            elapsedMs = elapsedMs(ctx),
            etaMs = nextIndex?.let { ctx.remainingDwellMs.getOrNull(it) } ?: _progress.value.etaMs.takeIf { state == LabRunState.RUNNING },
            abortReason = ctx.run.abortReason.get(),
            outputDirPath = ctx.runDir.absolutePath
        )
    }

    private fun uniqueRunId(root: File, base: String): String {
        if (!File(root, base).exists()) return base
        var n = 2
        while (File(root, "$base-$n").exists()) n++
        return "$base-$n"
    }

    private fun formatUtc(epochMs: Long, pattern: String): String =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(epochMs))

    companion object {
        private const val REQUEST_SAB_MODE = 0x0A
        const val ATT_OVERHEAD = 3
        const val HOOK_TIMEOUT_MS = 2_000L
        const val LINK_POLL_MS = 50L
        private const val NS_PER_MS = 1_000_000L
        private const val STATUS_SUCCESS = 0x01
        private const val STATUS_SUCCESS_ALT = 0x00
        private const val ISO_PATTERN = "yyyy-MM-dd'T'HH:mm:ss'Z'"
    }
}
