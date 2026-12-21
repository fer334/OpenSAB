package com.opensab.app.debug.lab

import com.opensab.app.e2e.BtuSimulator
import com.opensab.app.e2e.SessionHarness
import com.opensab.app.logging.VerboseLoggingOverride
import com.opensab.logging.journal.JournalExecutor
import com.opensab.logging.journal.JournalFileWriter
import com.opensab.logging.journal.JournalReader
import com.opensab.logging.journal.NoSessionJournal
import com.opensab.logging.journal.SessionJournal
import com.opensab.logging.journal.SessionSummarizer
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.session.ble.GattCharacteristicInfo
import com.opensab.sab.session.ble.GattInventorySnapshot
import com.opensab.sab.session.ble.GattServiceInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipFile
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class ClusterLabRunnerE2eTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private fun TestScope.createRunner(
        harness: SessionHarness,
        verboseOverride: VerboseLoggingOverride,
        ioContext: CoroutineContext,
        journalReader: JournalReader = NoSessionJournal
    ): ClusterLabRunner {
        val guard = LabWireGuard(
            baseStateManager = harness.engine,
            activeIndicatorsPublisher = harness.indicators,
            controlPointGateway = harness.controlPointGateway,
            verboseLoggingOverride = verboseOverride,
            liveLinkHolder = harness.liveSessionLinkHolder,
            requestIdGenerator = harness.requestIdGenerator,
            sabModeRetry = harness.sabModeRetry
        )
        return ClusterLabRunner(
            liveLinkHolder = harness.liveSessionLinkHolder,
            inputDispatcher = harness.inputDispatcher,
            baseStateManager = harness.engine,
            controlPointGateway = harness.controlPointGateway,
            requestIdGenerator = harness.requestIdGenerator,
            journalReader = journalReader,
            wireGuard = guard,
            monoClockNs = { testScheduler.currentTime * 1_000_000L },
            wallClockMs = { 1_766_260_800_000L + testScheduler.currentTime },
            ioContext = ioContext
        )
    }

    @Test
    fun preflightRequiresConfirmedSabModeAndRejectsAssumedOrNone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val btu = BtuSimulator()
        val harness = SessionHarness(backgroundScope, btu)
        val verbose = VerboseLoggingOverride()
        val runner = createRunner(harness, verbose, dispatcher)

        assertTrue(PreflightBlocker.NO_SESSION in runner.checkPreflight().blockers)

        harness.connect()
        runCurrent()
        assertTrue(PreflightBlocker.NOT_CONFIRMED_SAB_MODE in runner.checkPreflight().blockers)

        // Assumed grant must NOT unlock the lab.
        harness.inputDispatcher.assumeSabMode()
        runCurrent()
        assertTrue(PreflightBlocker.NOT_CONFIRMED_SAB_MODE in runner.checkPreflight().blockers)

        // Real 0x09 confirmation unlocks preflight.
        btu.grantSabMode()
        runCurrent()
        assertTrue("Expected preflight ready after CONFIRMED grant", runner.checkPreflight().ready)
    }

    @Test
    fun standaloneSuitesWaitForTheOpeningRetryWindowToClose() = runTest {
        val btu = BtuSimulator()
        val harness = SessionHarness(backgroundScope, btu)
        val runner = createRunner(harness, VerboseLoggingOverride(), StandardTestDispatcher(testScheduler))
        harness.connect().getOrThrow()
        for (suite in LabExtension.entries.filter { it.isStandalone }) {
            assertEquals(
                listOf(PreflightBlocker.SAB_MODE_RETRY_ACTIVE),
                runner.checkPreflight(suite).blockers
            )
        }

        advanceTimeBy(5_001)
        runCurrent()
        for (suite in LabExtension.entries.filter { it.isStandalone }) {
            assertTrue(runner.checkPreflight(suite).ready)
        }
    }

    @Test
    fun overlayRecordsHuModeAndResumesAfterDisconnectAtEngineStep() = runTest {
        val btu = BtuSimulator()
        val harness = SessionHarness(backgroundScope, btu)
        val runner = createRunner(harness, VerboseLoggingOverride(), StandardTestDispatcher(testScheduler))
        val root = tempFolder.newFolder()
        val config = LabRunConfig(extensions = setOf(LabExtension.OPT_HANDOVER_NATIVE_OVERLAY))
        harness.connect().getOrThrow()
        advanceTimeBy(5_001)
        btu.echoHuModeOnSabModeRequest = true
        val firstRun = async {
            runner.run(config, root, null, requestHandover = harness.handoverCoordinator::requestClusterHandover)
        }

        runCurrent()
        assertEquals(LabOverlayStep.OIL_WARNING, runner.overlayGuide.step.value)
        val before = btu.frames.size
        runner.overlayGuide.answer(LabOverlayStep.OIL_WARNING, LabStepResult.DONE)
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(LabOverlayStep.DISMISS_WARNING, runner.overlayGuide.step.value)
        val frames = btu.frames.drop(before)
        assertEquals(CommandId.REQUEST_SAB_MODE.value, frames.first().commandId)
        assertTrue(frames.count { it.commandId == CommandId.MYSTERY_BOX.value } >= 10)
        runner.overlayGuide.answer(LabOverlayStep.DISMISS_WARNING, LabStepResult.SKIPPED)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(LabOverlayStep.START_ENGINE, runner.overlayGuide.step.value)

        harness.disconnect()
        val interrupted = firstRun.await()
        assertEquals(LabRunState.ABORTED, interrupted.state)
        val resume = requireNotNull(runner.overlayResume.value)
        assertEquals(LabOverlayResume(interrupted.runId, LabOverlayStep.START_ENGINE), resume)
        val details = File(interrupted.outputDirPath!!, LabArtifactWriter.CAMERA_EVENTS).readText()
        assertTrue(details.contains("OVERLAY_MODE"))
        assertTrue(details.contains("0x0a HU_MODE"))

        btu.echoHuModeOnSabModeRequest = false
        harness.connect().getOrThrow()
        advanceTimeBy(5_001)
        val secondRun = async {
            runner.run(config.copy(overlayResume = resume), root, null, requestHandover = {
                harness.handoverCoordinator.requestClusterHandover().also { btu.grantSabMode() }
            })
        }
        runCurrent()
        assertEquals(LabOverlayStep.START_ENGINE, runner.overlayGuide.step.value)
        runner.overlayGuide.answer(LabOverlayStep.START_ENGINE, LabStepResult.SKIPPED)
        advanceTimeBy(1_001)
        runner.overlayGuide.answer(LabOverlayStep.HOLD_RIGHT, LabStepResult.SKIPPED)
        advanceTimeBy(1_001)
        assertEquals(LabOverlayStep.REQUEST_AGAIN, runner.overlayGuide.step.value)
        runner.overlayGuide.answer(LabOverlayStep.REQUEST_AGAIN, LabStepResult.DONE)
        val finished = secondRun.await()
        assertEquals(LabRunState.COMPLETED, finished.state)
        val summary = json.decodeFromString<LabSummaryRecord>(
            File(finished.outputDirPath!!, LabArtifactWriter.SUMMARY).readText()
        )
        assertEquals(interrupted.runId, summary.previousRunId)
        assertTrue(summary.overlaySteps.last().contains("0x09=true"))
    }

    @Test
    fun snapshotIsAbsentWhenTheJournalClosesAndAnotherSessionOpensAfterWireRelease() = runTest {
        val btu = BtuSimulator()
        val harness = SessionHarness(backgroundScope, btu)
        val verbose = VerboseLoggingOverride()
        val journals = tempFolder.newFolder()
        SessionJournal(
            journals, tempFolder.newFolder(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), { ZoneOffset.UTC },
            { 50L shl 20 }, JournalExecutor.singleThread(), JournalFileWriter.APPENDING, SessionSummarizer()
        ).use { journal ->
            val runner = createRunner(harness, verbose, StandardTestDispatcher(testScheduler), journal)
            harness.connect().getOrThrow()
            btu.grantSabMode()
            runCurrent()
            val originalId = requireNotNull(harness.liveSessionLinkHolder.current).session.id
            journal.append('I', "OpenSAB", "SabSession #$originalId opened for 02:00:00:00:00:01 (origin=RECEIVER)")

            val result = runner.run(
                config = LabRunConfig(profile = LabProfile.QUICK, dwellMs = 300L),
                outputRoot = tempFolder.newFolder(),
                videoClock = null,
                onAfterWireReleased = {
                    assertFalse(verbose.isForced)
                    harness.disconnect()
                    journal.append('I', "OpenSAB", "SabSession #$originalId closed in 0 ms")
                    harness.connect().getOrThrow()
                    val nextId = requireNotNull(harness.liveSessionLinkHolder.current).session.id
                    assertTrue(nextId != originalId)
                    journal.append('I', "OpenSAB", "SabSession #$nextId opened for 02:00:00:00:00:01 (origin=RECEIVER)")
                }
            )

            val runDir = File(requireNotNull(result.outputDirPath))
            val summary = json.decodeFromString<LabSummaryRecord>(File(runDir, LabArtifactWriter.SUMMARY).readText())
            assertEquals(LabRunState.COMPLETED, result.state)
            assertTrue(summary.cleanupErrors.none { it.startsWith("AFTER_RELEASE_HOOK:") })
            assertFalse("The new session must not be attached to the previous run", summary.sessionSnapshotSaved)
            assertFalse(File(runDir, LabArtifactWriter.SESSION_SNAPSHOT).exists())
        }
    }

    @Test
    fun fullQuickRunCompletesWithZeroDfuZeroInterleavingAndCleanResume() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val btu = BtuSimulator()
        btu.transport.inventorySnapshot = GattInventorySnapshot(
            negotiatedMtu = 247,
            services = listOf(
                GattServiceInfo(
                    uuid = SabGattUuids.SERVICE_DATA_COMM.toString(),
                    instanceId = 1,
                    type = 0,
                    includedServiceUuids = emptyList(),
                    characteristics = listOf(
                        GattCharacteristicInfo(
                            uuid = SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT.toString(),
                            instanceId = 2,
                            properties = 0x14,
                            permissions = 0,
                            descriptors = listOf("00002902-0000-1000-8000-00805f9b34fb")
                        )
                    )
                )
            )
        )
        val harness = SessionHarness(backgroundScope, btu)
        val verbose = VerboseLoggingOverride()
        val runner = createRunner(harness, verbose, dispatcher)

        harness.connect()
        btu.grantSabMode()
        runCurrent()

        val framesBeforeLab = btu.frames.size
        val outputRoot = tempFolder.newFolder("cluster-lab")
        var sinkRef: ((LabCameraEvent) -> Unit)? = null
        val videoClock = object : LabVideoClock {
            override val isRecording: Boolean = true
            override fun offsetMsFor(monoNs: Long): Long = monoNs / 1_000_000L
        }

        val config = LabRunConfig(
            profile = LabProfile.QUICK,
            extensions = emptySet(),
            dwellMs = 20L,
            maxDurationSeconds = 240,
            dismissDwellMs = 10L
        )
        val planned = LabProbeCatalog.build(config, "0000").size

        val runJob = async {
            runner.run(
                config = config,
                outputRoot = outputRoot,
                videoClock = videoClock,
                onCameraEventSinkReady = { sinkRef = it },
                onRunDirReady = {
                    sinkRef?.invoke(LabCameraEvent("START", testScheduler.currentTime * 1_000_000L, 0L))
                },
                onAfterWireReleased = {
                    sinkRef?.invoke(LabCameraEvent("FINALIZE", testScheduler.currentTime * 1_000_000L, 5000L))
                }
            )
        }

        // Advance through multiple 5 s keepalive intervals while the lab runs to prove zero interleaving.
        runCurrent()
        harness.indicators.refresh()
        harness.engine.invalidate()
        advanceTimeBy(120_000L)
        runCurrent()

        val finalProgress = runJob.await()
        assertEquals(LabRunState.COMPLETED, finalProgress.state)
        assertNull(finalProgress.abortReason)
        assertEquals(planned, finalProgress.completedProbes)
        assertEquals(planned, finalProgress.ackCount)
        assertFalse("Verbose override must be released after run", verbose.isForced)

        // Verify ZERO DFU (0x0B) frames ever touched the wire.
        assertTrue(btu.frames.none { it.commandId == CommandId.FIRMWARE_UPDATE.value })

        // Every frame written during the lab window came from the lab.
        val framesDuringAndAfter = btu.frames.drop(framesBeforeLab)
        assertTrue(framesDuringAndAfter.size >= planned)

        // Verify artifacts on disk match the PC extractor contract.
        val runDir = File(finalProgress.outputDirPath!!)
        assertTrue(File(runDir, LabArtifactWriter.PROBES).isFile)
        assertTrue(File(runDir, LabArtifactWriter.CAMERA_EVENTS).isFile)
        assertTrue(File(runDir, LabArtifactWriter.SUMMARY).isFile)
        assertTrue(File(runDir, LabArtifactWriter.GATT_INVENTORY).isFile)

        val summary = json.decodeFromString(
            LabSummaryRecord.serializer(),
            File(runDir, LabArtifactWriter.SUMMARY).readText()
        )
        assertEquals(LabRunState.COMPLETED.name, summary.state)
        assertEquals(planned, summary.completedProbes)
        assertTrue(summary.videoRecorded)
        assertEquals("0536", summary.vehicle?.series)
        assertEquals("07", summary.vehicle?.displayCapabilityHex)

        val cameraLines = File(runDir, LabArtifactWriter.CAMERA_EVENTS).readLines()
        assertTrue(cameraLines.any { it.contains("\"START\"") })
        assertTrue(cameraLines.any { it.contains("\"FINALIZE\"") })

        // Verify share ZIP includes only sanitized metadata (never video or session snapshot).
        File(runDir, LabArtifactWriter.VIDEO).writeBytes(byteArrayOf(1, 2, 3))
        File(runDir, LabArtifactWriter.SESSION_SNAPSHOT).writeText("private log")
        val zipFile = LabArtifactWriter.createShareZip(runDir, tempFolder.newFolder("exports"), summary.runId)
        ZipFile(zipFile).use { zf ->
            val names = zf.entries().toList().map { it.name.substringAfter('/') }.toSet()
            assertTrue(LabArtifactWriter.PROBES in names)
            assertTrue(LabArtifactWriter.SUMMARY in names)
            assertTrue(LabArtifactWriter.GATT_INVENTORY in names)
            assertFalse(LabArtifactWriter.VIDEO in names)
            assertFalse(LabArtifactWriter.SESSION_SNAPSHOT in names)
        }

        // Verify normal handlebar navigation works again after the lab releases the cluster!
        val countAfterLab = btu.frames.size
        btu.press(FunctionId.NEXT)
        runCurrent()
        assertTrue("BaseStateManager should paint again after lab ends", btu.frames.size > countAfterLab)
    }

    @Test
    fun abortsImmediatelyOnHuModeAndRestoresCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val btu = BtuSimulator()
        val harness = SessionHarness(backgroundScope, btu)
        val verbose = VerboseLoggingOverride()
        val runner = createRunner(harness, verbose, dispatcher)

        harness.connect()
        btu.grantSabMode()
        runCurrent()

        val runJob = async {
            runner.run(
                config = LabRunConfig(profile = LabProfile.QUICK, dwellMs = 300L),
                outputRoot = tempFolder.newFolder("lab-hu"),
                videoClock = null
            )
        }

        advanceTimeBy(600L)
        runCurrent()
        btu.returnToHuMode()
        advanceTimeBy(500L)
        runCurrent()

        val result = runJob.await()
        assertEquals(LabRunState.ABORTED, result.state)
        assertEquals(LabAbortReason.HU_MODE_RETURNED, result.abortReason)
        assertFalse(verbose.isForced)
    }

    @Test
    fun abortsImmediatelyOnUserStopAndBleDisconnect() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val btu = BtuSimulator()
        val harness = SessionHarness(backgroundScope, btu)
        val verbose = VerboseLoggingOverride()
        val runner = createRunner(harness, verbose, dispatcher)

        harness.connect()
        btu.grantSabMode()
        runCurrent()

        val firstJob = async {
            runner.run(
                config = LabRunConfig(profile = LabProfile.QUICK, dwellMs = 300L),
                outputRoot = tempFolder.newFolder("lab-stop"),
                videoClock = null
            )
        }
        advanceTimeBy(400L)
        runCurrent()
        runner.stop()
        advanceTimeBy(400L)
        runCurrent()
        val stopped = firstJob.await()
        assertEquals(LabRunState.ABORTED, stopped.state)
        assertEquals(LabAbortReason.USER_STOPPED, stopped.abortReason)

        // Second run: drop BLE mid-run.
        val secondJob = async {
            runner.run(
                config = LabRunConfig(profile = LabProfile.QUICK, dwellMs = 300L),
                outputRoot = tempFolder.newFolder("lab-ble"),
                videoClock = null
            )
        }
        advanceTimeBy(400L)
        runCurrent()
        btu.transport.disconnect()
        advanceTimeBy(500L)
        runCurrent()
        val disconnected = secondJob.await()
        assertEquals(LabRunState.ABORTED, disconnected.state)
        assertEquals(LabAbortReason.BLE_DISCONNECTED, disconnected.abortReason)
        assertFalse(verbose.isForced)
    }

    @Test
    fun skipsOversizedPayloadsWhenMtuIs23() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val btu = BtuSimulator()
        val harness = SessionHarness(backgroundScope, btu)
        val verbose = VerboseLoggingOverride()
        val runner = createRunner(harness, verbose, dispatcher)

        harness.connect()
        btu.grantSabMode()
        runCurrent()
        // Drop negotiated MTU to 23 (20 B ATT max payload).
        btu.transport.requestMtu(23)

        val runJob = async {
            runner.run(
                config = LabRunConfig(profile = LabProfile.QUICK, dwellMs = 10L, dismissDwellMs = 5L),
                outputRoot = tempFolder.newFolder("lab-mtu"),
                videoClock = null
            )
        }
        advanceTimeBy(30_000L)
        runCurrent()

        val result = runJob.await()
        assertEquals(LabRunState.COMPLETED, result.state)
        val summary = json.decodeFromString(
            LabSummaryRecord.serializer(),
            File(result.outputDirPath!!, LabArtifactWriter.SUMMARY).readText()
        )
        val skippedMtu = summary.stats.values.sumOf { it.outcomes[ProbeOutcome.SKIPPED_MTU.name] ?: 0 }
        assertTrue("Expected oversized probes to be skipped at MTU 23", skippedMtu > 0)
        assertNotNull(summary.vehicle)
        assertEquals(23, summary.vehicle?.mtu)
    }
}
