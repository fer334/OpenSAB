package com.opensab.app.debug.lab

import com.opensab.app.logging.VerboseLoggingOverride
import com.opensab.cluster.BaseStateManager
import com.opensab.logging.Log
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.LiveSessionLink
import com.opensab.sab.session.LiveSessionLinkHolder
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import com.opensab.sab.session.input.SabModeRetry
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ControlPointGateway
import com.opensab.sab.session.projection.ControlPointLease
import com.opensab.sab.session.projection.RawControlPointResponse
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sole owner of the lab's exclusive hold on one session's cluster.
 *
 * [acquire] takes, in order, the engine (suspended inside the session's confinement), the status
 * bar (suppressed), the ControlPoint lease and the verbose log, and undoes whatever it already took
 * in reverse order when a later step fails. [release] gives everything back exactly once per token,
 * and only writes to the cluster while the token's session is still the live, open, connected one:
 * a session that closed or was replaced gets its local resources back and not one byte.
 */
@Singleton
class LabWireGuard @Inject constructor(
    private val baseStateManager: BaseStateManager,
    private val activeIndicatorsPublisher: ActiveIndicatorsPublisher,
    private val controlPointGateway: ControlPointGateway,
    private val verboseLoggingOverride: VerboseLoggingOverride,
    private val liveLinkHolder: LiveSessionLinkHolder,
    private val requestIdGenerator: RequestIdGenerator,
    private val sabModeRetry: SabModeRetry
) {

    class Token internal constructor(
        val session: SabSession,
        val transport: GattTransport,
        val lease: ControlPointLease,
        internal val onSessionClosed: () -> Unit
    ) {
        internal val released = AtomicBoolean(false)
    }

    /** What [release] did, so the runner can record it next to the probes. */
    data class ReleaseReport(
        val wroteToCluster: Boolean,
        val dismissPayload: ByteArray?,
        val dismissRequestId: Int?,
        val dismissResponse: RawControlPointResponse?,
        val errors: List<String>
    )

    class AcquireException(val reason: String, cause: Throwable? = null) :
        IllegalStateException("Cannot take the cluster: $reason", cause)

    private val held = AtomicBoolean(false)
    private val activeToken = AtomicReference<Token?>(null)

    val isHeld: Boolean get() = held.get()
    val isSabModeRetryActive: Boolean get() = sabModeRetry.isWindowOpen

    internal fun checkStandaloneAdmission(link: LiveSessionLink) {
        if (link.session.isClosed || link.session.connected == null) throw AcquireException("NO_SESSION")
        if (liveLinkHolder.current !== link) throw AcquireException("SESSION_REPLACED")
        if (link.transport.connectionState.value !is BleConnectionState.Connected) {
            throw AcquireException("BLE_DISCONNECTED")
        }
        if (isSabModeRetryActive) throw AcquireException(PreflightBlocker.SAB_MODE_RETRY_ACTIVE.name)
    }

    suspend fun acquire(
        link: LiveSessionLink,
        onPriorityInterrupt: () -> Unit,
        onSessionClosed: () -> Unit = {},
        requireConfirmedGrant: Boolean = true
    ): Token {
        if (!held.compareAndSet(false, true)) throw AcquireException("ALREADY_HELD")
        val session = link.session
        val transport = link.transport
        var engineSuspended = false
        var indicatorsSuppressed = false
        var lease: ControlPointLease? = null
        try {
            if (session.isClosed) throw AcquireException("SESSION_CLOSED")
            if (transport.connectionState.value !is BleConnectionState.Connected) throw AcquireException("BLE_DISCONNECTED")
            if (liveLinkHolder.current !== link) throw AcquireException("SESSION_REPLACED")

            session.confined {
                if (!requireConfirmedGrant) checkStandaloneAdmission(link)
                if (!baseStateManager.isReadyForLab(requireConfirmedGrant)) throw AcquireException("ENGINE_BUSY")
                baseStateManager.setSuspended(true, onPriorityInterrupt)
                engineSuspended = true
            }
            activeIndicatorsPublisher.setSuppressed(true)
            indicatorsSuppressed = true
            lease = controlPointGateway.acquireExclusive(OWNER_ID)
            verboseLoggingOverride.acquire()

            val token = Token(session, transport, lease, onSessionClosed)
            activeToken.set(token)
            session.onCloseOnce(CLOSE_HOOK) {
                activeToken.get()?.takeIf { it.session === session }?.onSessionClosed?.invoke()
            }
            if (session.isClosed) onSessionClosed()
            Log.i("Cluster lab holds session #%d exclusively", session.id)
            return token
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                lease?.let { controlPointGateway.releaseExclusive(it) }
                if (indicatorsSuppressed) rollbackStep("indicators") { activeIndicatorsPublisher.setSuppressed(false) }
                if (engineSuspended && !session.isClosed) {
                    rollbackStep("engine") { session.confined { baseStateManager.setSuspended(false) } }
                }
                held.set(false)
            }
            Log.w(failure, "Cluster lab could not take session #%d", session.id)
            throw failure
        }
    }

    /** Allows the normal handover path to request the screen while the engine remains suspended. */
    fun releaseControlPointForHandover(token: Token) {
        check(activeToken.get() === token && controlPointGateway.releaseExclusive(token.lease))
    }

    suspend fun release(token: Token, dismissModalIfNeeded: Boolean): ReleaseReport {
        if (!token.released.compareAndSet(false, true)) {
            return ReleaseReport(false, null, null, null, listOf("ALREADY_RELEASED"))
        }
        return withContext(NonCancellable) {
            val errors = mutableListOf<String>()
            verboseLoggingOverride.release()
            activeToken.compareAndSet(token, null)
            val session = token.session
            val stillLive = liveLinkHolder.current?.session === session && !session.isClosed &&
                token.transport.connectionState.value is BleConnectionState.Connected

            var dismissPayload: ByteArray? = null
            var dismissRequestId: Int? = null
            var dismissResponse: RawControlPointResponse? = null
            if (stillLive) {
                if (dismissModalIfNeeded) {
                    val requestId = requestIdGenerator.nextId()
                    val payload = LabRawFrameCodec.encodeDismissModal(requestId)
                    dismissRequestId = requestId
                    dismissPayload = payload
                    try {
                        dismissResponse = controlPointGateway.dispatchRaw(
                            token.lease, LabRawFrameCodec.CMD_POP_UP, requestId, payload
                        )
                    } catch (failure: Exception) {
                        errors += "DISMISS: ${failure.javaClass.simpleName}"
                        Log.w(failure, "Cluster lab cleanup dismiss failed")
                    }
                }
                controlPointGateway.releaseExclusive(token.lease)
                try {
                    activeIndicatorsPublisher.setSuppressed(false)
                } catch (failure: Exception) {
                    errors += "INDICATORS: ${failure.javaClass.simpleName}"
                    Log.w(failure, "Cluster lab could not restore the status bar")
                }
                try {
                    session.confined { baseStateManager.setSuspended(false) }
                } catch (failure: Exception) {
                    errors += "ENGINE: ${failure.javaClass.simpleName}"
                    Log.w(failure, "Cluster lab could not resume the engine")
                }
            } else {
                controlPointGateway.releaseExclusive(token.lease)
                Log.i("Cluster lab released session #%d locally: it is no longer the live one", session.id)
            }
            held.set(false)
            ReleaseReport(stillLive, dismissPayload, dismissRequestId, dismissResponse, errors)
        }
    }

    private suspend fun rollbackStep(name: String, step: suspend () -> Unit) {
        try {
            step()
        } catch (failure: Throwable) {
            if (failure.isCancellationOfTheCaller()) throw failure
            Log.w(failure, "Cluster lab rollback of %s failed", name)
        }
    }

    /** A capability with no characteristic write or raw transport access. */
    interface PassiveGatt {
        suspend fun read(service: UUID, characteristic: UUID): Result<ByteArray>
        fun observe(service: UUID, characteristic: UUID, armed: suspend () -> Unit): Flow<ByteArray>
    }

    companion object {
        internal fun passive(transport: GattTransport): PassiveGatt = object : PassiveGatt {
            override suspend fun read(service: UUID, characteristic: UUID) =
                transport.readCharacteristic(service, characteristic)

            override fun observe(service: UUID, characteristic: UUID, armed: suspend () -> Unit) =
                transport.observeNotifications(service, characteristic, armed)
        }

        const val OWNER_ID = "ClusterHardwareLab"
        const val CLOSE_HOOK = "cluster-lab-guard"
    }
}
