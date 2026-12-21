package com.opensab.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class MusicAutoReturnTest {

    @Test
    fun aFreshInstallReturnsToTheMenuAfterFifteenSeconds() {
        assertEquals(15, AppSettings().musicAutoReturnSeconds)
        assertEquals(15.seconds, MusicAutoReturn.durationOf(AppSettings().musicAutoReturnSeconds))
    }

    @Test
    fun zeroMeansOffAndHasNoDuration() {
        assertEquals(MusicAutoReturn.OFF_SECONDS, MusicAutoReturn.normalize(0))
        assertNull(MusicAutoReturn.durationOf(0))
    }

    @Test
    fun aNegativeValueReadsAsOff() {
        assertEquals(MusicAutoReturn.OFF_SECONDS, MusicAutoReturn.normalize(-7))
        assertNull(MusicAutoReturn.durationOf(-7))
    }

    @Test
    fun everyOfferedOptionSurvivesNormalizationUnchanged() {
        MusicAutoReturn.OPTIONS_SECONDS.forEach { assertEquals(it, MusicAutoReturn.normalize(it)) }
    }

    @Test
    fun theOfferedOptionsAreOffAndFourDelays() {
        assertEquals(listOf(0, 10, 15, 30, 60), MusicAutoReturn.OPTIONS_SECONDS)
    }

    @Test
    fun aHandEditedValueBelowTheFloorIsClampedUpToFiveSeconds() {
        assertEquals(5, MusicAutoReturn.normalize(1))
        assertEquals(5.seconds, MusicAutoReturn.durationOf(1))
    }

    @Test
    fun aHandEditedValueAboveTheCeilingIsClampedDownToFiveMinutes() {
        assertEquals(300, MusicAutoReturn.normalize(10_000))
        assertEquals(300.seconds, MusicAutoReturn.durationOf(10_000))
    }

    @Test
    fun anOfferedDelayBecomesThatManySeconds() {
        assertEquals(30.seconds, MusicAutoReturn.durationOf(30))
    }
}
