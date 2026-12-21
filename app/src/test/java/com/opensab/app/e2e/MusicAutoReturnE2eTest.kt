package com.opensab.app.e2e

import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.BodyType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * "Return to menu automatically", read off the bytes the simulated BTU received: the music card is
 * a LIVE_SCREEN body and the carousel it falls back to is a MENU body. The setting is the real one,
 * read from the harness's settings repository at its factory default.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicAutoReturnE2eTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    /** Plays a track so the music entry opens the live card rather than the loading page. */
    private suspend fun TestScope.openMusic(harness: SessionHarness) {
        harness.connect().getOrThrow()
        harness.handOverScreen()
        harness.media.setTrack(TrackMetadata("Yesterday", "The Beatles"))
        harness.media.setStatus(PlaybackStatus.PLAYING)
        runCurrent()

        // Weather -> Navigation -> Phone -> Messages -> Music.
        repeat(4) {
            harness.btu.press(FunctionId.NEXT)
            runCurrent()
        }
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals("SELECT on Music must open the live card", BodyType.LIVE_SCREEN.value, lastBody(harness))
    }

    private fun lastBody(harness: SessionHarness): Int? = harness.btu.baseFrames().last().bodyType

    private fun TestScope.advance(by: Duration) {
        advanceTimeBy(by)
        runCurrent()
    }

    @Test
    fun `the music card hands the cluster back to the carousel after fifteen idle seconds`() = testScope.runTest {
        val harness = SessionHarness(backgroundScope)
        openMusic(harness)

        advance(15.seconds - 1.milliseconds)
        assertEquals("Still inside the default timeout", BodyType.LIVE_SCREEN.value, lastBody(harness))

        advance(1.milliseconds)
        assertEquals("Fifteen idle seconds return to the carousel", BodyType.MENU.value, lastBody(harness))
    }

    @Test
    fun `a press on the music card restarts the countdown`() = testScope.runTest {
        val harness = SessionHarness(backgroundScope)
        openMusic(harness)

        advance(10.seconds)
        harness.btu.press(FunctionId.VOLUME_MUTE)
        runCurrent()

        advance(10.seconds)
        assertEquals("The press at 10 s must carry the card past 15 s", BodyType.LIVE_SCREEN.value, lastBody(harness))

        advance(5.seconds)
        assertEquals("Fifteen seconds after the last press it leaves", BodyType.MENU.value, lastBody(harness))
    }

    @Test
    fun `off keeps the music card mounted`() = testScope.runTest {
        val harness = SessionHarness(backgroundScope)
        harness.settings.updateSettings { it.copy(musicAutoReturnSeconds = 0) }
        openMusic(harness)

        advance(10.minutes)

        assertEquals(BodyType.LIVE_SCREEN.value, lastBody(harness))
    }
}
