package com.opensab.sab.session.projection

import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.session.ble.GattInventorySnapshot
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.coroutines.runCatchingCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ControlPointGatewayRawTest {
    private val gateway = DefaultControlPointGateway()
    private val link = MockGattTransport().apply { connect() }
    private val frame = byteArrayOf(1, 11)
    private suspend fun rx(vararg bytes: Byte) = link.emitNotification(
        SabGattUuids.SERVICE_DATA_COMM, SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT, bytes
    )

    private suspend fun ordinary() = gateway.dispatch(link, CommandId.REQUEST_SAB_MODE, 7, byteArrayOf(10, 7))

    @Test
    fun blocksMalformedAndDisguisedFirmwareFramesBeforeWriting() = runTest {
        gateway.start(link, backgroundScope)
        val lease = gateway.acquireExclusive("lab")
        var writes = 0
        link.onCharacteristicWrite = { _, _ -> writes++ }
        for ((cmd, bytes) in listOf(
            11 to byteArrayOf(11, 11), 1 to byteArrayOf(11, 11), 267 to byteArrayOf(11, 11),
            257 to frame, 1 to byteArrayOf(1), 1 to byteArrayOf(1, 12)
        )) {
            val failure = runCatchingCancellable { gateway.dispatchRaw(lease, cmd, 11, bytes) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
        assertEquals(0, writes)
        link.inventorySnapshot = GattInventorySnapshot(emptyList(), 247)
        assertEquals(247, link.gattInventorySnapshot()?.negotiatedMtu)
    }

    @Test
    fun closesAdmissionBeforeDrainingAndRejectsQueuedWriters() = runTest {
        gateway.start(link, backgroundScope)
        var writes = 0
        link.onCharacteristicWrite = { _, _ -> writes++ }
        val first = async { ordinary() }
        val queued = async { runCatchingCancellable { ordinary() }.exceptionOrNull() }
        val acquisition = async { gateway.acquireExclusive("lab") }
        runCurrent()
        assertFalse(acquisition.isCompleted)
        rx(10, 7, 0)
        first.await()
        assertTrue(queued.await() is ControlPointExclusiveHoldException)
        val lease = acquisition.await()
        assertTrue(runCatchingCancellable { ordinary() }.exceptionOrNull() is ControlPointExclusiveHoldException)
        assertTrue(runCatchingCancellable { gateway.acquireExclusive("second") }.isFailure)
        assertTrue(gateway.releaseExclusive(lease))
        val next = gateway.acquireExclusive("lab")
        assertFalse(gateway.releaseExclusive(lease))
        assertTrue(runCatchingCancellable { gateway.dispatchRaw(lease, 1, 11, frame) }.isFailure)
        assertEquals(1, writes)
        assertTrue(gateway.releaseExclusive(next))
        link.onCharacteristicWrite = { _, _ -> rx(10, 7, 0) }
        assertEquals(7, ordinary().requestId)
    }

    @Test
    fun preservesUnknownStatusAndLimitsUnmatchedNotifications() = runTest {
        gateway.start(link, backgroundScope)
        val lease = gateway.acquireExclusive("lab")
        link.onCharacteristicWrite = { uuid, _ ->
            assertEquals(SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT, uuid)
            rx(1, 11)
            rx(1, 11, 0, 0, 0)
            rx(2, 11, 0)
            repeat(20) { rx(1, 12, 0) }
            rx(1, 11, -1, -2)
        }
        val response = gateway.dispatchRaw(lease, 1, 267, frame)
        assertTrue(response.matched)
        assertFalse(response.timedOut)
        assertEquals(255, response.statusCode)
        assertEquals(254, response.errorPosition)
        assertArrayEquals(byteArrayOf(1, 11, -1, -2), response.rxRaw)
        assertEquals(16, response.unexpectedRx.size)
        val copy = response.copy(rxRaw = response.rxRaw?.copyOf(), unexpectedRx = response.unexpectedRx.map { it.copyOf() })
        assertEquals(response, copy)
        assertEquals(response.hashCode(), copy.hashCode())
    }

    @Test
    fun copiesQueuedFramesAndRechecksLeaseWhenDequeued() = runTest {
        gateway.start(link, backgroundScope)
        val lease = gateway.acquireExclusive("lab")
        val sent = mutableListOf<Byte>()
        link.onCharacteristicWrite = { _, bytes -> sent += bytes.first() }
        val first = async { gateway.dispatchRaw(lease, 1, 11, frame) }
        val second = async { gateway.dispatchRaw(lease, 1, 11, frame) }
        val stale = async { runCatchingCancellable { gateway.dispatchRaw(lease, 1, 11, frame) } }
        runCurrent()
        frame[0] = 11
        rx(1, 11, 0)
        assertEquals(0, first.await().statusCode)
        runCurrent()
        gateway.releaseExclusive(lease)
        assertTrue(second.await().timedOut)
        assertTrue(stale.await().isFailure)
        assertEquals(listOf<Byte>(1, 1), sent)
    }

    @Test
    fun stopRevokesLeaseAndCancelsWaitWithoutWatchdogDelay() = runTest {
        gateway.start(link, backgroundScope)
        val lease = gateway.acquireExclusive("lab")
        val waiting = async { gateway.dispatchRaw(lease, 1, 11, frame) }
        runCurrent()
        gateway.stop()
        runCurrent()
        assertTrue(waiting.isCancelled)
        assertFalse(gateway.releaseExclusive(lease))
    }

    @Test
    fun cancelledStartupCannotTearDownTheReplacementSubscription() = runTest {
        val delayed = object : GattTransport by link {
            override fun observeNotifications(
                serviceUuid: UUID, characteristicUuid: UUID, onSubscriptionArmed: (suspend () -> Unit)?
            ) = flow<ByteArray> { awaitCancellation() }
        }
        val starting = async { gateway.start(delayed, backgroundScope) }
        runCurrent()
        gateway.stop()
        gateway.start(link, backgroundScope)
        runCurrent()
        assertTrue(starting.isCancelled)
        val lease = gateway.acquireExclusive("replacement")
        link.onCharacteristicWrite = { _, _ -> rx(1, 11, 0) }
        assertTrue(gateway.dispatchRaw(lease, 1, 11, frame).matched)
    }

    @Test
    fun failingWritePropagatesWithoutWaitingAndNextProbeCanRun() = runTest {
        gateway.start(link, backgroundScope)
        val lease = gateway.acquireExclusive("lab")
        val failure = IllegalStateException("write failed")
        link.onCharacteristicWrite = { _, _ -> throw failure }
        val result = runCatchingCancellable { gateway.dispatchRaw(lease, 1, 11, frame) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(failure.message, result.exceptionOrNull()?.message)
        link.onCharacteristicWrite = { _, _ -> rx(1, 11, 0) }
        assertTrue(gateway.dispatchRaw(lease, 1, 11, frame).matched)
    }

    @Test
    fun subscriptionCompletionCancelsEitherWaiter() = runTest {
        for (raw in listOf(true, false)) {
            val end = CompletableDeferred<Unit>()
            val transport = object : GattTransport by link {
                override fun observeNotifications(
                    serviceUuid: UUID, characteristicUuid: UUID, onSubscriptionArmed: (suspend () -> Unit)?
                ) = flow<ByteArray> {
                    onSubscriptionArmed?.invoke()
                    end.await()
                }
            }
            gateway.start(transport, backgroundScope)
            val waiting = async {
                if (raw) gateway.dispatchRaw(gateway.acquireExclusive("lab"), 1, 11, frame)
                else gateway.dispatch(transport, CommandId.REQUEST_SAB_MODE, 7, byteArrayOf(10, 7))
            }
            runCurrent()
            end.complete(Unit)
            runCurrent()
            assertTrue(waiting.isCancelled)
        }
    }
}
