package com.opensab.app.debug.lab

import com.opensab.sab.session.ble.GattInventorySnapshot
import kotlinx.serialization.json.Json
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes one run's bundle into [runDir].
 *
 * `probes.jsonl` and `camera_events.jsonl` are flushed after every line, so a crash or a pulled
 * battery loses at most the line being written; the PC extractor drops a truncated last line.
 * Each stream has its own lock because camera events arrive on CameraX's executor while probes
 * arrive from the runner.
 */
class LabArtifactWriter(val runDir: File) : Closeable {

    private val probesLock = Any()
    private val cameraLock = Any()
    private var probes: BufferedWriter? = null
    private var camera: BufferedWriter? = null
    private var gatt: BufferedWriter? = null
    @Volatile private var closed = false

    init {
        runDir.mkdirs()
        check(runDir.isDirectory) { "Cannot create run directory ${runDir.path}" }
    }

    fun writeGattInventory(snapshot: GattInventorySnapshot?, negotiatedMtu: Int) {
        val record = LabGattInventoryRecord(
            negotiatedMtu = snapshot?.negotiatedMtu ?: negotiatedMtu,
            available = snapshot != null,
            services = snapshot?.services.orEmpty().map { service ->
                LabGattServiceRecord(
                    uuid = service.uuid,
                    instanceId = service.instanceId,
                    type = service.type,
                    includedServices = service.includedServiceUuids,
                    characteristics = service.characteristics.map { characteristic ->
                        LabGattCharacteristicRecord(
                            uuid = characteristic.uuid,
                            instanceId = characteristic.instanceId,
                            properties = characteristic.properties,
                            propertyNames = propertyNames(characteristic.properties),
                            permissions = characteristic.permissions,
                            descriptors = characteristic.descriptors
                        )
                    }
                )
            }
        )
        writeAtomically(File(runDir, GATT_INVENTORY), json.encodeToString(LabGattInventoryRecord.serializer(), record))
    }

    fun appendProbe(record: LabProbeRecord) {
        synchronized(probesLock) {
            if (closed) return
            val writer = probes ?: open(PROBES).also { probes = it }
            writer.write(json.encodeToString(LabProbeRecord.serializer(), record))
            writer.write("\n")
            writer.flush()
        }
    }

    fun appendCameraEvent(event: LabCameraEvent) {
        synchronized(cameraLock) {
            if (closed) return
            val writer = camera ?: open(CAMERA_EVENTS).also { camera = it }
            writer.write(json.encodeToString(LabCameraEvent.serializer(), event))
            writer.write("\n")
            writer.flush()
        }
    }

    fun appendGattEvent(event: LabCameraEvent) {
        synchronized(cameraLock) {
            if (closed) return
            val writer = gatt ?: open("gatt_passive.jsonl").also { gatt = it }
            writer.write(json.encodeToString(LabCameraEvent.serializer(), event))
            writer.newLine()
            writer.flush()
        }
    }

    fun writeSummary(summary: LabSummaryRecord) {
        writeAtomically(File(runDir, SUMMARY), prettyJson.encodeToString(LabSummaryRecord.serializer(), summary))
    }

    override fun close() {
        closed = true
        synchronized(probesLock) {
            probes?.close()
            probes = null
        }
        synchronized(cameraLock) {
            camera?.close()
            camera = null
            gatt?.close()
            gatt = null
        }
    }

    private fun open(name: String): BufferedWriter =
        BufferedWriter(OutputStreamWriter(FileOutputStream(File(runDir, name), true), Charsets.UTF_8))

    private fun writeAtomically(target: File, content: String) {
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(content, Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.delete()
            check(temp.renameTo(target)) { "Cannot write ${target.path}" }
        }
    }

    companion object {
        const val PROBES = "probes.jsonl"
        const val CAMERA_EVENTS = "camera_events.jsonl"
        const val SUMMARY = "summary.json"
        const val GATT_INVENTORY = "gatt_inventory.json"
        const val SESSION_SNAPSHOT = "session_snapshot.log"
        const val VIDEO = "cluster_video.mp4"

        /** What may leave the phone by the share sheet: metadata only, never the video or the verbose log. */
        val SHAREABLE: List<String> = listOf(PROBES, CAMERA_EVENTS, SUMMARY, GATT_INVENTORY)

        private val json = Json {
            encodeDefaults = true
            explicitNulls = false
        }
        private val prettyJson = Json {
            encodeDefaults = true
            explicitNulls = true
            prettyPrint = true
        }

        fun createShareZip(runDir: File, exportsDir: File, runId: String): File {
            exportsDir.mkdirs()
            val zip = File(exportsDir, "cluster-lab-$runId.zip")
            ZipOutputStream(FileOutputStream(zip)).use { out ->
                for (name in SHAREABLE) {
                    val file = File(runDir, name)
                    if (!file.isFile) continue
                    out.putNextEntry(ZipEntry("$runId/$name"))
                    file.inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            return zip
        }

        /** `BluetoothGattCharacteristic.PROPERTY_*` bits, named the way the extractor reports them. */
        fun propertyNames(properties: Int): List<String> = buildList {
            if (properties and 0x01 != 0) add("BROADCAST")
            if (properties and 0x02 != 0) add("READ")
            if (properties and 0x04 != 0) add("WRITE_NO_RESPONSE")
            if (properties and 0x08 != 0) add("WRITE")
            if (properties and 0x10 != 0) add("NOTIFY")
            if (properties and 0x20 != 0) add("INDICATE")
            if (properties and 0x40 != 0) add("SIGNED_WRITE")
            if (properties and 0x80 != 0) add("EXTENDED_PROPS")
        }
    }
}
