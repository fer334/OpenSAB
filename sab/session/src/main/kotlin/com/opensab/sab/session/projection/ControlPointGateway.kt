package com.opensab.sab.session.projection

import com.opensab.logging.Log
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.ReceiptParser
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import com.opensab.sab.session.coroutines.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import java.util.Deque
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class ControlPointLease internal constructor(val token: Long, val ownerId: String)

class ControlPointExclusiveHoldException(ownerId: String) :
    IllegalStateException("ControlPoint reserved by $ownerId")

data class RawControlPointResponse(
    val matched: Boolean,
    val rxRaw: ByteArray?,
    val statusCode: Int?,
    val errorPosition: Int?,
    val rttMs: Long,
    val timedOut: Boolean,
    val unexpectedRx: List<ByteArray> = emptyList()
) {
    override fun equals(other: Any?): Boolean =
        other is RawControlPointResponse && matched == other.matched && rxRaw.contentEquals(other.rxRaw) &&
            statusCode == other.statusCode && errorPosition == other.errorPosition && rttMs == other.rttMs &&
            timedOut == other.timedOut && unexpectedRx.size == other.unexpectedRx.size &&
            unexpectedRx.indices.all { unexpectedRx[it].contentEquals(other.unexpectedRx[it]) }

    override fun hashCode(): Int {
        var hash = 31 * matched.hashCode() + rxRaw.contentHashCode()
        hash = 31 * hash + statusCode.hashCode()
        hash = 31 * hash + errorPosition.hashCode()
        hash = 31 * hash + rttMs.hashCode()
        hash = 31 * hash + timedOut.hashCode()
        return unexpectedRx.fold(hash) { acc, bytes -> 31 * acc + bytes.contentHashCode() }
    }
}

/**
 * Single owner of the Data Communication ControlPoint write path.
 *
 * One writer (FIFO queue + Mutex), because the BTU takes one command in flight at a time; one
 * subscription to ControlPoint notifications for the whole session; and each write waits for the
 * Receipt matching its commandId and requestId, with a 2000 ms watchdog.
 */
interface ControlPointGateway {
    suspend fun start(transport: GattTransport, scope: CoroutineScope)
    fun stop()

    suspend fun dispatch(
        transport: GattTransport,
        commandId: CommandId,
        requestId: Int,
        payload: ByteArray
    ): Receipt

    suspend fun acquireExclusive(ownerId: String): ControlPointLease
    fun releaseExclusive(lease: ControlPointLease): Boolean
    suspend fun dispatchRaw(
        lease: ControlPointLease,
        rawCommandId: Int,
        requestId: Int,
        payload: ByteArray,
        timeoutMs: Long = 2000L
    ): RawControlPointResponse

    fun clear()
}

class DefaultControlPointGateway : ControlPointGateway {

    private class Pending(val commandId: CommandId, val requestId: Int)

    private val pendingCommands: Deque<Pending> = ArrayDeque()
    private val commandMutex = Mutex()
    private class Waiter(val command: CommandId, val id: Int) {
        val result = CompletableDeferred<Receipt>()
    }

    private class RawWaiter(val command: Int, val id: Int) {
        val result = CompletableDeferred<ByteArray>()
        private val unexpected = mutableListOf<ByteArray>()

        @Synchronized
        fun accept(raw: ByteArray) {
            if (result.isCompleted) return
            if (raw.size in 3..4 && raw[0] == command.toByte() && raw[1] == id.toByte()) {
                result.complete(raw.copyOf())
            } else if (unexpected.size < 16) {
                unexpected.add(raw.copyOf())
            }
        }

        @Synchronized
        fun unexpectedRx() = unexpected.toList()
    }

    /** The gateway owns one subscription and its waiters. Old collectors cannot signal a new link. */
    private class Link(val transport: GattTransport) {
        @Volatile var waiter: Waiter? = null
        @Volatile var rawWaiter: RawWaiter? = null

        fun cancelWaiters() {
            waiter?.result?.cancel()
            rawWaiter?.result?.cancel()
        }
    }

    @Volatile private var subscriptionJob: Job? = null
    private var link: Link? = null
    private var nextToken = 0L
    private var acquiring: ControlPointLease? = null
    private var exclusiveLease: ControlPointLease? = null

    private fun checkAdmission() {
        (exclusiveLease ?: acquiring)?.let { throw ControlPointExclusiveHoldException(it.ownerId) }
    }

    override suspend fun acquireExclusive(ownerId: String): ControlPointLease {
        val lease = synchronized(pendingCommands) {
            checkAdmission()
            check(link != null) { "ControlPoint subscription is inactive" }
            ControlPointLease(++nextToken, ownerId).also { acquiring = it }
        }
        try {
            return commandMutex.withLock {
                synchronized(pendingCommands) {
                    if (acquiring !== lease) throw CancellationException("ControlPoint stopped")
                    exclusiveLease = lease
                    acquiring = null
                    lease
                }
            }
        } finally {
            synchronized(pendingCommands) { if (acquiring === lease) acquiring = null }
        }
    }

    override fun releaseExclusive(lease: ControlPointLease): Boolean = synchronized(pendingCommands) {
        if (exclusiveLease !== lease) return false
        exclusiveLease = null
        true
    }

    override suspend fun dispatchRaw(
        lease: ControlPointLease,
        rawCommandId: Int,
        requestId: Int,
        payload: ByteArray,
        timeoutMs: Long
    ): RawControlPointResponse {
        val frame = payload.copyOf()
        require(frame.size >= 2)
        require(rawCommandId in 0..0xFF)
        require(rawCommandId != CommandId.FIRMWARE_UPDATE.value) { "DFU command 0x0B is unconditionally blocked" }
        require((frame[0].toInt() and 0xFF) == rawCommandId)
        require((frame[1].toInt() and 0xFF) == (requestId and 0xFF))
        synchronized(pendingCommands) { check(exclusiveLease === lease) }
        return commandMutex.withLock {
            val target = RawWaiter(rawCommandId, requestId)
            val current = synchronized(pendingCommands) {
                check(exclusiveLease === lease)
                checkNotNull(link).also { it.rawWaiter = target }
            }
            try {
                val started = TimeSource.Monotonic.markNow()
                writeFrame(current.transport, frame)
                val rx = withTimeoutOrNull(timeoutMs) { target.result.await() }
                RawControlPointResponse(
                    matched = rx != null,
                    rxRaw = rx,
                    statusCode = rx?.get(2)?.toInt()?.and(0xFF),
                    errorPosition = rx?.getOrNull(3)?.toInt()?.and(0xFF),
                    rttMs = started.elapsedNow().inWholeMilliseconds,
                    timedOut = rx == null,
                    unexpectedRx = target.unexpectedRx()
                )
            } finally {
                current.rawWaiter = null
            }
        }
    }

    private suspend fun writeFrame(transport: GattTransport, frame: ByteArray) {
        transport.writeCharacteristic(
            serviceUuid = SabGattUuids.SERVICE_DATA_COMM,
            characteristicUuid = SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
            payload = frame,
            withResponse = false
        ).getOrThrow()
    }

    override suspend fun start(transport: GattTransport, scope: CoroutineScope) {
        if (subscriptionJob?.isActive == true) return
        stop()

        val current = Link(transport)
        val armed = CompletableDeferred<Unit>()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            try {
                transport.observeNotifications(
                    serviceUuid = SabGattUuids.SERVICE_DATA_COMM,
                    characteristicUuid = SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                    onSubscriptionArmed = {
                        synchronized(pendingCommands) {
                            if (subscriptionJob !== owner) throw CancellationException("ControlPoint stopped")
                            link = current
                        }
                        armed.complete(Unit)
                    }
                ).collect { raw ->
                    current.rawWaiter?.let {
                        it.accept(raw)
                        return@collect
                    }
                    val receipt = runCatchingCancellable { ReceiptParser.parse(raw) }.getOrNull()
                    if (receipt != null) {
                        val target = current.waiter
                        if (target != null && target.command == receipt.commandId && target.id == receipt.requestId) {
                            target.result.complete(receipt)
                        }
                    }
                }
            } catch (e: Throwable) {
                if (e.isCancellationOfTheCaller()) {
                    Log.d("ControlPoint notifications subscription cancelled")
                    throw e
                }
                Log.w(e, "ControlPoint notifications subscription terminated with error")
                if (!armed.isCompleted) {
                    armed.completeExceptionally(e)
                }
            }
        }
        job.invokeOnCompletion { cause ->
            closeLink(current)
            if (!armed.isCompleted) {
                armed.completeExceptionally(cause ?: IllegalStateException("ControlPoint notifications ended"))
            }
        }
        subscriptionJob = job
        job.start()
        try {
            withTimeout(2.seconds) { armed.await() }
        } catch (e: Throwable) {
            job.cancel()
            closeLink(current)
            if (subscriptionJob === job) subscriptionJob = null
            throw e
        }
    }

    private fun closeLink(current: Link) {
        synchronized(pendingCommands) {
            if (link === current) {
                link = null
                acquiring = null
                exclusiveLease = null
            }
        }
        current.cancelWaiters()
    }

    override fun stop() {
        subscriptionJob?.cancel()
        subscriptionJob = null
        synchronized(pendingCommands) { link }?.let(::closeLink)
        clear()
    }

    override suspend fun dispatch(
        transport: GattTransport,
        commandId: CommandId,
        requestId: Int,
        payload: ByteArray
    ): Receipt {
        val pending = Pending(commandId, requestId)
        val current = synchronized(pendingCommands) {
            checkAdmission()
            val active = checkNotNull(link) { "ControlPointGateway must be started before dispatching frames" }
            pendingCommands.addLast(pending)
            active
        }
        Log.d("Enqueued commandId=0x%02X requestId=%d bytes=%d", commandId.value, requestId, payload.size)
        try {
            commandMutex.lock()
        } catch (cancelled: CancellationException) {
            val replacement = synchronized(pendingCommands) {
                pendingCommands.asSequence().dropWhile { it !== pending }.drop(1)
                    .firstOrNull { it.commandId == commandId }
            }
            if (replacement != null) {
                Log.d(
                    "Superseded in queue commandId=0x%02X requestId=%d cancelled with newer requestId=%d waiting",
                    commandId.value, requestId, replacement.requestId
                )
            } else {
                Log.d("Cancelled in queue commandId=0x%02X requestId=%d", commandId.value, requestId)
            }
            throw cancelled
        } finally {
            synchronized(pendingCommands) { pendingCommands.remove(pending) }
        }
        return try {
            sendFrameAndWaitForReceipt(
                current = current,
                transport = transport,
                commandId = commandId,
                requestId = requestId,
                payload = payload
            )
        } finally {
            commandMutex.unlock()
        }
    }

    override fun clear() {
        synchronized(pendingCommands) { pendingCommands.clear() }
    }

    private suspend fun sendFrameAndWaitForReceipt(
        current: Link,
        transport: GattTransport,
        commandId: CommandId,
        requestId: Int,
        payload: ByteArray
    ): Receipt {
        val target = Waiter(commandId, requestId)
        synchronized(pendingCommands) {
            if (link !== current) throw CancellationException("ControlPoint stopped")
            checkAdmission()
            current.waiter = target
        }
        val receipt = try {
            Log.d("Writing to wire commandId=0x%02X requestId=%d bytes=%d", commandId.value, requestId, payload.size)
            writeFrame(transport, payload)
            withTimeoutOrNull(2.seconds) { target.result.await() } ?: throw ProjectionTimeoutException(
                "Watchdog expired waiting for Receipt on command 0x%02X (requestId=$requestId)".format(commandId.value)
            )
        } finally {
            current.waiter = null
        }

        if (commandId == CommandId.REQUEST_SAB_MODE) {
            Log.i(
                "BTU answered SAB_MODE request: requestId=%d, status=0x%02X",
                receipt.requestId,
                receipt.status.code
            )
        }

        if (!receipt.isSuccess) {
            Log.w(
                "BTU rejected projection frame: commandId=0x%02X, requestId=%d, status=0x%02X, errorPosition=%s",
                receipt.commandId.value,
                receipt.requestId,
                receipt.status.code,
                receipt.errorPosition?.toString() ?: "none"
            )
            throw ProjectionRejectedException(
                status = receipt.status.code,
                errorPosition = receipt.errorPosition
            )
        }

        Log.i(
            "BTU acknowledged frame successfully: commandId=0x%02X, requestId=%d",
            receipt.commandId.value,
            receipt.requestId
        )
        return receipt
    }
}
