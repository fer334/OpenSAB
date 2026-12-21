package com.opensab.app.debug.lab

import com.opensab.sab.session.ble.GattCharacteristicInfo
import com.opensab.sab.session.ble.GattInventorySnapshot
import com.opensab.sab.session.ble.GattServiceInfo
import com.opensab.sab.session.ble.GattTransport
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.UUID

class LabDiagnosticTest {
    @Test
    fun passiveGuardBlocksWritesWithAndWithoutResponse() = runTest {
        val transport = Proxy.newProxyInstance(
            GattTransport::class.java.classLoader, arrayOf(GattTransport::class.java)
        ) { _, method, _ -> error("Unexpected transport access: ${method.name}") } as GattTransport
        val passive: Any = LabWireGuard.passive(transport)
        assertFalse(passive is GattTransport)
        val write = LabWireGuard.PassiveGatt::class.java.methods.any { it.name.contains("write", true) }
        assertFalse(write)
        for (service in listOf(
            "cc036c66-e0c9-42ce-b11f-257c546c5ac2",
            "146a0176-b46f-48e7-ab74-70a7ce1a5341",
            "e95a363a-5a67-437a-88a4-153dbe498bf1"
        )) {
            for (withResponse in listOf(true, false)) {
                val attempt = runCatching {
                    (passive as GattTransport).writeCharacteristic(UUID.fromString(service), UUID.randomUUID(), byteArrayOf(1), withResponse)
                }
                assertEquals(ClassCastException::class, attempt.exceptionOrNull()?.let { it::class })
            }
        }
    }

    @Test
    fun passiveCaptureContinuesAfterFailuresAndEndsSubscription() = runTest {
        val service = "cc036c66-e0c9-42ce-b11f-257c546c5ac2"
        val battery = "00002a19-0000-1000-8000-00805f9b34fb"
        val failedNotify = "00000001-0000-1000-8000-00805f9b34fb"
        val activeNotify = "00000002-0000-1000-8000-00805f9b34fb"
        var subscriptionClosed = false
        val gatt = object : LabWireGuard.PassiveGatt {
            override suspend fun read(service: UUID, characteristic: UUID): Result<ByteArray> {
                assertEquals(battery, characteristic.toString())
                return Result.failure(IllegalStateException())
            }

            override fun observe(
                service: UUID,
                characteristic: UUID,
                armed: suspend () -> Unit
            ): Flow<ByteArray> = flow {
                if (characteristic.toString() == failedNotify) error("CCCD rejected")
                assertEquals(activeNotify, characteristic.toString())
                armed()
                try {
                    emit(byteArrayOf(0x10, 0x20))
                    awaitCancellation()
                } finally {
                    subscriptionClosed = true
                }
            }
        }
        val snapshot = GattInventorySnapshot(
            listOf(
                GattServiceInfo(service, 0, 0, emptyList(), listOf(
                    GattCharacteristicInfo(battery, 0, 0x02, 0, emptyList()),
                    GattCharacteristicInfo(failedNotify, 0, 0x10, 0, emptyList()),
                    GattCharacteristicInfo(activeNotify, 0, 0x20, 0, emptyList())
                ))
            ),
            247
        )
        val events = mutableListOf<Pair<String, String>>()
        capturePassiveGatt(gatt, snapshot) { event, detail -> events += event to detail }

        assertTrue(subscriptionClosed)
        assertEquals(17_000L, testScheduler.currentTime)
        assertTrue(events.any { it.first == "GATT_READ_FAILED" })
        assertTrue(events.any { it.first == "GATT_SUBSCRIBE_FAILED" })
        assertTrue(events.any { it.first == "GATT_NOTIFICATION" && it.second == "$service/$activeNotify 1020" })
    }

    @Test
    fun guidedStepsAdvanceOnDoneSkipAndTimeout() = runTest {
        val guide = LabOverlayGuide()
        val results = mutableListOf<LabStepResult>()
        guide.run { step, awaitDecision ->
            results += when (step) {
                LabOverlayStep.OIL_WARNING -> {
                    guide.answer(step, LabStepResult.DONE)
                    awaitDecision()
                }
                LabOverlayStep.DISMISS_WARNING -> {
                    guide.answer(step, LabStepResult.SKIPPED)
                    awaitDecision()
                }
                else -> awaitDecision()
            }
        }
        assertEquals(
            listOf(LabStepResult.DONE, LabStepResult.SKIPPED) + List(3) { LabStepResult.TIMED_OUT },
            results
        )
        assertEquals(null, guide.step.value)
    }
}
