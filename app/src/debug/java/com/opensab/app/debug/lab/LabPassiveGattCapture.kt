package com.opensab.app.debug.lab

import com.opensab.app.debug.lab.LabRawFrameCodec.toHex
import com.opensab.sab.session.ble.GattInventorySnapshot
import com.opensab.sab.session.coroutines.runCatchingCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Owns the subscription collectors and the 17-second observation window. */
internal suspend fun capturePassiveGatt(
    gatt: LabWireGuard.PassiveGatt,
    inventory: GattInventorySnapshot?,
    record: (event: String, detail: String) -> Unit
) = coroutineScope {
    if (inventory == null) record("GATT_UNAVAILABLE", "Service inventory unavailable")
    val subscriptions = buildList {
        val readable = mutableSetOf<String>()
        for (service in inventory?.services.orEmpty().distinctBy { it.uuid }) {
            val serviceId = UUID.fromString(service.uuid)
            for (characteristic in service.characteristics.distinctBy { it.uuid }) {
                val id = UUID.fromString(characteristic.uuid)
                val target = "$serviceId/$id"
                val properties = LabArtifactWriter.propertyNames(characteristic.properties)
                if (id.toString() in passiveReads && "READ" in properties) {
                    readable += id.toString()
                    runCatchingCancellable { gatt.read(serviceId, id).getOrThrow() }
                        .onSuccess { record("GATT_READ", "$target ${it.toHex()}") }
                        .onFailure { record("GATT_READ_FAILED", "$target ${it.javaClass.simpleName}") }
                }
                if (serviceId.toString() !in passiveServices || properties.none { it == "NOTIFY" || it == "INDICATE" }) continue
                val armed = CompletableDeferred<Unit>()
                val job = launch {
                    try {
                        runCatchingCancellable {
                            gatt.observe(serviceId, id) {
                                record("GATT_SUBSCRIBED", target)
                                armed.complete(Unit)
                            }.collect { record("GATT_NOTIFICATION", "$target ${it.toHex()}") }
                        }.onFailure { record("GATT_SUBSCRIBE_FAILED", "$target ${it.javaClass.simpleName}") }
                    } finally {
                        armed.complete(Unit)
                    }
                }
                add(armed to job)
            }
        }
        for (id in passiveReads - readable) record("GATT_READ_UNAVAILABLE", id)
    }
    subscriptions.forEach { (armed, _) -> armed.await() }
    delay(17_000)
    subscriptions.forEach { (_, job) -> job.cancel() }
    subscriptions.forEach { (_, job) -> job.cancelAndJoin() }
}

private val passiveReads = setOf(
    "fe7964e8-a8cc-4fbf-bd1d-14f6e9262bc5",
    "00002a19-0000-1000-8000-00805f9b34fb",
    "00002a4b-0000-1000-8000-00805f9b34fb"
)
private val passiveServices = setOf(
    "cc036c66-e0c9-42ce-b11f-257c546c5ac2",
    "146a0176-b46f-48e7-ab74-70a7ce1a5341",
    "e95a363a-5a67-437a-88a4-153dbe498bf1"
)
