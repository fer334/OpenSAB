package com.opensab.cluster.music

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.music.MusicState
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.RecordingMusicManager
import com.opensab.domain.music.TrackMetadata
import com.opensab.sab.protocol.assignment.FunctionId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The music page hands the cluster back to the root menu after a stretch without handlebar
 * presses. Only the rider's presses count as activity: a track change on its own does not.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicPageAutoReturnTest {

    private val musicManager = RecordingMusicManager()

    private fun page(timeout: MutableStateFlow<Duration?>) = MusicPageProvider(
        musicState = musicManager.currentState,
        copy = englishClusterText,
        volumeControl = volumeControlOn,
        autoReturnTimeout = timeout,
        musicManager = musicManager
    )

    private fun TestScope.mount(provider: MusicPageProvider) =
        backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { provider.work() }

    private fun TestScope.advance(by: Duration) {
        advanceTimeBy(by)
        runCurrent()
    }

    @Test
    fun returnsToTheRootMenuAfterTheConfiguredTimeoutWithoutInput() = runTest {
        val work = mount(page(MutableStateFlow(15.seconds)))

        advance(15.seconds - 1.milliseconds)
        assertFalse(work.isCompleted)

        advance(1.milliseconds)
        assertTrue(work.isCompleted)
        assertEquals(NavigationAction.Reset, work.await())
    }

    @Test
    fun everyButtonThatStaysOnThePageRestartsTheCountdown() {
        listOf(
            FunctionId.BACK,
            FunctionId.SELECT,
            FunctionId.PREVIOUS,
            FunctionId.VOLUME_UP,
            FunctionId.NEXT,
            FunctionId.VOLUME_DOWN,
            FunctionId.VOLUME_MUTE
        ).forEach { button ->
            runTest {
                val provider = page(MutableStateFlow(15.seconds))
                val work = mount(provider)

                advance(10.seconds)
                assertEquals(NavigationAction.None, provider.onInput(button))
                runCurrent()

                advance(5.seconds)
                assertFalse("$button should have restarted the countdown", work.isCompleted)

                advance(10.seconds - 1.milliseconds)
                assertFalse(work.isCompleted)

                advance(1.milliseconds)
                assertTrue("$button: 15 s after the last press the page should leave", work.isCompleted)
                assertEquals(NavigationAction.Reset, work.await())
            }
        }
    }

    @Test
    fun aTrackChangeDoesNotCountAsActivity() = runTest {
        val work = mount(page(MutableStateFlow(15.seconds)))

        advance(10.seconds)
        musicManager.state.value = MusicState(TrackMetadata("Next Song", "Someone"), PlaybackStatus.PLAYING)
        runCurrent()

        advance(5.seconds)
        assertTrue(work.isCompleted)
        assertEquals(NavigationAction.Reset, work.await())
    }

    @Test
    fun offKeepsThePageMountedIndefinitely() = runTest {
        val work = mount(page(MutableStateFlow(null)))

        advance(24.hours)

        assertFalse(work.isCompleted)
    }

    @Test
    fun turningTheSettingOffMidCountdownCancelsTheReturn() = runTest {
        val timeout = MutableStateFlow<Duration?>(15.seconds)
        val work = mount(page(timeout))

        advance(10.seconds)
        timeout.value = null
        runCurrent()

        advance(1.hours)
        assertFalse(work.isCompleted)
    }

    @Test
    fun turningTheSettingOnStartsTheCountdownFromThatInstant() = runTest {
        val timeout = MutableStateFlow<Duration?>(null)
        val work = mount(page(timeout))

        advance(1.hours)
        timeout.value = 10.seconds
        runCurrent()

        advance(10.seconds - 1.milliseconds)
        assertFalse(work.isCompleted)

        advance(1.milliseconds)
        assertTrue(work.isCompleted)
        assertEquals(NavigationAction.Reset, work.await())
    }

    @Test
    fun menuStillResetsImmediately() {
        assertEquals(NavigationAction.Reset, page(MutableStateFlow(15.seconds)).onInput(FunctionId.MENU))
    }
}
