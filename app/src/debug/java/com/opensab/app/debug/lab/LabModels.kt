package com.opensab.app.debug.lab

import kotlinx.serialization.Serializable

/**
 * How much of the catalog a garage visit spends.
 *
 * [nominalTx] is the staged budget of wire probes; the plan adds two blank controls per atlas
 * block on top of it so the PC extractor has a same-geometry reference in every atlas suite.
 */
enum class LabProfile(val nominalTx: Int, val defaultMaxDurationSeconds: Int) {
    QUICK(nominalTx = 367, defaultMaxDurationSeconds = 240),
    RECOMMENDED(nominalTx = 763, defaultMaxDurationSeconds = 390)
}

/** Experimental blocks, all off unless the rider ticks them before starting. */
enum class LabExtension(val nominalTx: Int) {
    ANIMATION(4),
    LIMITS_OVER(24),
    INDICATORS_RESERVED(14),
    ATLAS_UNKNOWN(528),
    COLORS_UNASSIGNED(15),
    ACTIONS_SAMPLE(52),
    OPT_GATT_PASSIVE_SNIFF(0),
    OPT_HANDOVER_NATIVE_OVERLAY(0);

    val isStandalone: Boolean get() = this == OPT_GATT_PASSIVE_SNIFF || this == OPT_HANDOVER_NATIVE_OVERLAY
}

enum class LabSuiteId {
    SYNC_ANCHORS,
    GEOMETRY_LM,
    POPUP_NATIVE,
    TEXT_GRAPHICS,
    LIMITS_NOMINAL,
    PALETTE_TINTS,
    INDICATORS_CORE,
    ATLAS_SEED,
    ACTIONS_PACKED,
    CADENCE_5_10HZ,
    ATLAS_KNOWN_REST,
    OPT_ANIMATION,
    OPT_LIMITS_OVER,
    OPT_INDICATORS_RESERVED,
    OPT_ATLAS_UNKNOWN,
    OPT_COLORS_UNASSIGNED,
    OPT_ACTIONS_SAMPLE,
    OPT_GATT_PASSIVE_SNIFF,
    OPT_HANDOVER_NATIVE_OVERLAY,

    /** The DismissModal the wire guard sends on the way out, recorded like any other write. */
    CLEANUP
}

data class LabRunConfig(
    val profile: LabProfile = LabProfile.RECOMMENDED,
    val extensions: Set<LabExtension> = emptySet(),
    /** Start-to-start period of a standard screen; 250, 300, 400 or 500 ms in the picker. */
    val dwellMs: Long = 300L,
    /** Hard cap for the whole run; [TIME_BUDGET_RESERVE_MS] of it is kept for a clean exit. */
    val maxDurationSeconds: Int = 390,
    val dismissDwellMs: Long = 100L,
    val overlayResume: LabOverlayResume? = null
) {
    val standalone: LabExtension? get() = extensions.singleOrNull()?.takeIf { it.isStandalone }

    init {
        require(dwellMs > 0) { "dwellMs must be positive" }
        require(dismissDwellMs > 0) { "dismissDwellMs must be positive" }
        require(maxDurationSeconds * 1000L > TIME_BUDGET_RESERVE_MS) { "maxDurationSeconds leaves no room to run" }
    }

    companion object {
        const val TIME_BUDGET_RESERVE_MS = 10_000L

        /** The profile's own cap: 240 s for QUICK, 390 s once the atlas is in. */
        fun forProfile(profile: LabProfile, extensions: Set<LabExtension> = emptySet()) = LabRunConfig(
            profile = profile,
            extensions = extensions,
            maxDurationSeconds = if (profile == LabProfile.QUICK && extensions.isEmpty()) {
                LabProfile.QUICK.defaultMaxDurationSeconds
            } else {
                LabProfile.RECOMMENDED.defaultMaxDurationSeconds
            }
        )
    }
}

/**
 * One write the lab intends to make. [buildPayload] receives the requestId the runner drew from the
 * session's shared generator and returns the whole frame, command byte first.
 *
 * A label carrying a `BLANK` token marks a same-geometry blank control for the PC extractor.
 */
data class LabProbe(
    val suite: LabSuiteId,
    val label: String,
    val slot: String?,
    val iconId: Int? = null,
    val colorId: Int? = null,
    val dwellMs: Long,
    val isPopup: Boolean = false,
    val isDismiss: Boolean = false,
    val isBlankControl: Boolean = false,
    val anchorCode: String? = null,
    val buildPayload: (requestId: Int) -> ByteArray
)

enum class ProbeOutcome { ACK, NACK, TIMEOUT, SKIPPED_MTU, SKIPPED_CAPABILITY, TRANSPORT_ERROR }

/** A camera timing event on the shared monotonic clock; one line of `camera_events.jsonl`. */
@Serializable
data class LabCameraEvent(
    val event: String,
    val monoNs: Long,
    val recordedDurationNs: Long? = null,
    val detail: String? = null
)

/** Maps the shared monotonic clock onto the recording, when there is one. */
interface LabVideoClock {
    val isRecording: Boolean
    fun offsetMsFor(monoNs: Long): Long?
}

enum class LabRunState { IDLE, PREFLIGHT_BLOCKED, STARTING, RUNNING, FINALIZING, COMPLETED, ABORTED, FAILED }

data class LabProgress(
    val runId: String,
    val state: LabRunState,
    val currentSuite: LabSuiteId?,
    val currentLabel: String?,
    val completedProbes: Int,
    val totalProbes: Int,
    val ackCount: Int,
    val nackCount: Int,
    val timeoutCount: Int,
    val lastRttMs: Long?,
    val lastTxHex: String?,
    val lastRxHex: String?,
    val elapsedMs: Long,
    val etaMs: Long?,
    val abortReason: String?,
    val outputDirPath: String?
) {
    companion object {
        val Idle = LabProgress(
            runId = "", state = LabRunState.IDLE, currentSuite = null, currentLabel = null,
            completedProbes = 0, totalProbes = 0, ackCount = 0, nackCount = 0, timeoutCount = 0,
            lastRttMs = null, lastTxHex = null, lastRxHex = null, elapsedMs = 0, etaMs = null,
            abortReason = null, outputDirPath = null
        )
    }
}

/** Why a run did not start or did not finish; the name is what lands in `summary.json`. */
object LabAbortReason {
    const val USER_STOPPED = "USER_STOPPED"
    const val BLE_DISCONNECTED = "BLE_DISCONNECTED"
    const val HU_MODE_RETURNED = "HU_MODE_RETURNED"
    const val SESSION_REPLACED = "SESSION_REPLACED"
    const val SESSION_CLOSED = "SESSION_CLOSED"
    const val PRIORITY_INTERRUPT = "PRIORITY_INTERRUPT"
    const val TIME_BUDGET_EXCEEDED = "TIME_BUDGET_EXCEEDED"
    const val BTU_UNRESPONSIVE = "BTU_UNRESPONSIVE"
    const val TRANSPORT_ERROR = "TRANSPORT_ERROR"
    const val ACQUIRE_FAILED = "ACQUIRE_FAILED"
    const val CANCELLED = "CANCELLED"
}

enum class PreflightBlocker { NO_SESSION, BLE_DISCONNECTED, NOT_CONFIRMED_SAB_MODE, SAB_MODE_RETRY_ACTIVE, ENGINE_BUSY, ALREADY_RUNNING }

data class PreflightStatus(val blockers: List<PreflightBlocker>) {
    val ready: Boolean get() = blockers.isEmpty()
}

// --- On-disk records, shaped for the PC extractor -----------------------------------------------

/**
 * One line of `probes.jsonl`. Each probe is written twice under the same [seq]: a `TX_INTENT` line
 * before the write and a `RESULT` line after it; the extractor merges them, so a probe cut short
 * by a crash keeps its intent and reads as incomplete.
 */
@Serializable
data class LabProbeRecord(
    val seq: Long,
    val phase: String,
    val suite: String,
    val label: String,
    val slot: String? = null,
    val iconId: Int? = null,
    val colorId: Int? = null,
    val commandId: Int? = null,
    val requestId: Int? = null,
    val txHex: String? = null,
    val payloadBytes: Int? = null,
    val rxRawHex: String? = null,
    val statusCode: Int? = null,
    val errorPosition: Int? = null,
    val rttMs: Long? = null,
    val outcome: String? = null,
    val dwellMs: Long,
    val anchorCode: String? = null,
    val blank: Boolean = false,
    val role: String? = null,
    val txMonoNs: Long? = null,
    val rxMonoNs: Long? = null,
    val settleMonoNs: Long? = null,
    val videoOffsetMs: Long? = null,
    val videoSettledOffsetMs: Long? = null,
    val unexpectedRxHex: List<String>? = null,
    val error: String? = null
) {
    companion object {
        const val PHASE_TX_INTENT = "TX_INTENT"
        const val PHASE_RESULT = "RESULT"
    }
}

@Serializable
data class LabGattInventoryRecord(
    val negotiatedMtu: Int,
    val available: Boolean,
    val services: List<LabGattServiceRecord>
)

@Serializable
data class LabGattServiceRecord(
    val uuid: String,
    val instanceId: Int,
    val type: Int,
    val includedServices: List<String>,
    val characteristics: List<LabGattCharacteristicRecord>
)

@Serializable
data class LabGattCharacteristicRecord(
    val uuid: String,
    val instanceId: Int,
    val properties: Int,
    val propertyNames: List<String>,
    val permissions: Int,
    val descriptors: List<String>
)

@Serializable
data class LabVehicleRecord(
    val series: String? = null,
    val vehicleType: Int? = null,
    val displayCapabilityHex: String? = null,
    val displayCapabilityReservedBits: Int? = null,
    val switchType: String? = null,
    val categoryId: Int? = null,
    val destinationId: String? = null,
    val firmwareVersion: String? = null,
    val clusterDisplay: String? = null,
    val mtu: Int
)

@Serializable
data class LabRttStats(val min: Long, val median: Double, val max: Long)

@Serializable
data class LabSuiteStatsRecord(
    val total: Int,
    val outcomes: Map<String, Int>,
    val rtt: LabRttStats? = null
)

@Serializable
data class LabSummaryRecord(
    val schemaVersion: Int = 1,
    val runId: String,
    val profile: String,
    val extensions: List<String>,
    val dwellMs: Long,
    val dismissDwellMs: Long,
    val maxDurationSeconds: Int,
    val startedAtIso: String,
    val finishedAtIso: String? = null,
    val startMonoNs: Long,
    val endMonoNs: Long? = null,
    val state: String,
    val abortReason: String? = null,
    val plannedProbes: Int,
    val completedProbes: Int,
    val vehicle: LabVehicleRecord? = null,
    val stats: Map<String, LabSuiteStatsRecord>,
    val videoRecorded: Boolean,
    val sessionSnapshotSaved: Boolean,
    val cleanupDismissSent: Boolean = false,
    val cleanupErrors: List<String> = emptyList(),
    val overlaySteps: List<String> = emptyList(),
    val previousRunId: String? = null
)
