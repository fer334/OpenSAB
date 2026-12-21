package com.opensab.cluster.safety

import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.AccelSample
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashDetector
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.closeForTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrashDetectionParticipantTest {

    private val g = CrashDetector.STANDARD_GRAVITY

    private fun sampleG(totalG: Double, timestampMillis: Long) = AccelSample(
        x = 0.0,
        y = 0.0,
        z = totalG * g,
        timestampMillis = timestampMillis,
    )

    private fun TestScope.newSession() = SabSession(
        id = 1,
        macAddress = "AA:BB:CC:DD:EE:FF",
        origin = SessionOrigin.RECEIVER,
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> },
    )

    @Test
    fun rearmsDetectorAfterRiderCancelsFalseAlarmSoSecondCrashTriggers() = runTest {
        val samples = MutableSharedFlow<AccelSample>(extraBufferCapacity = 16)
        val settings = MutableStateFlow(
            CrashAlertSettings(
                enabled = true,
                emergencyContactPhone = "+34600111222",
                countdownSeconds = 15,
                sensitivity = CrashSensitivity.NORMAL,
            )
        )
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings.value },
        )
        val participant = CrashDetectionParticipant(
            controller = controller,
            settings = settings,
            accelerometerSource = AccelerometerSource { samples },
            detector = CrashDetector(settleMillis = 1_500L, stillnessWindowMillis = 5_000L),
        )
        val session = newSession()

        participant.onSessionStarted(session)
        runCurrent()

        // First impact + stillness -> triggers countdown.
        samples.tryEmit(sampleG(5.5, 1_000L))
        samples.tryEmit(sampleG(1.0, 3_000L))
        samples.tryEmit(sampleG(1.0, 6_500L))
        runCurrent()
        assertTrue(controller.state.value is CrashAlertState.Countdown)

        // Rider cancels false alarm.
        controller.cancel()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        // Calm sample after cancellation must not re-trigger on its own.
        samples.tryEmit(sampleG(1.0, 7_500L))
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        // Second real crash later in the same session MUST trigger again.
        samples.tryEmit(sampleG(5.8, 20_000L))
        samples.tryEmit(sampleG(1.0, 22_000L))
        samples.tryEmit(sampleG(1.0, 25_500L))
        runCurrent()
        assertTrue(
            "Expected detector to re-arm after rider cancelled previous alert, got ${controller.state.value}",
            controller.state.value is CrashAlertState.Countdown,
        )

        participant.onSessionClosing(session)
        session.closeForTest(CloseReason.DISCONNECT)
    }

    @Test
    fun stopsCollectingAccelerometerWhenDisabledOrSessionCloses() = runTest {
        val samples = MutableSharedFlow<AccelSample>(extraBufferCapacity = 8)
        var activeCollectors = 0
        val source = AccelerometerSource {
            samples
                .onStart { activeCollectors++ }
                .onCompletion { activeCollectors-- }
        }
        val settings = MutableStateFlow(
            CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222")
        )
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings.value },
        )
        val participant = CrashDetectionParticipant(
            controller = controller,
            settings = settings,
            accelerometerSource = source,
        )
        val session = newSession()

        participant.onSessionStarted(session)
        runCurrent()
        assertEquals(1, activeCollectors)

        settings.value = settings.value.copy(enabled = false)
        runCurrent()
        assertEquals(0, activeCollectors)

        settings.value = settings.value.copy(enabled = true)
        runCurrent()
        assertEquals(1, activeCollectors)

        participant.onSessionClosing(session)
        runCurrent()
        assertEquals(0, activeCollectors)
        session.closeForTest(CloseReason.DISCONNECT)
    }

    @Test
    fun realImpactPreemptsActiveSimulationEvenAfterPreviousCancelledAlert() = runTest {
        val samples = MutableSharedFlow<AccelSample>(extraBufferCapacity = 16)
        val settings = MutableStateFlow(
            CrashAlertSettings(
                enabled = true,
                emergencyContactPhone = "+34600111222",
                countdownSeconds = 15,
                sensitivity = CrashSensitivity.NORMAL,
            )
        )
        val controller = CrashAlertController(
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings.value },
        )
        val participant = CrashDetectionParticipant(
            controller = controller,
            settings = settings,
            accelerometerSource = AccelerometerSource { samples },
            detector = CrashDetector(settleMillis = 1_500L, stillnessWindowMillis = 5_000L),
        )
        val session = newSession()

        participant.onSessionStarted(session)
        runCurrent()

        // First real impact -> rider cancels -> immediately starts simulation before next sample.
        samples.tryEmit(sampleG(5.5, 1_000L))
        samples.tryEmit(sampleG(1.0, 3_000L))
        samples.tryEmit(sampleG(1.0, 6_500L))
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = false), controller.state.value)

        controller.cancel()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        controller.startCountdown(isSimulation = true)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = true), controller.state.value)

        // Real impact occurs while the simulation is running -> must re-arm and preempt simulation.
        samples.tryEmit(sampleG(6.0, 20_000L))
        samples.tryEmit(sampleG(1.0, 22_000L))
        samples.tryEmit(sampleG(1.0, 25_500L))
        runCurrent()
        assertEquals(
            CrashAlertState.Countdown(15, isSimulation = false),
            controller.state.value,
        )

        participant.onSessionClosing(session)
        session.closeForTest(CloseReason.DISCONNECT)
    }
}
