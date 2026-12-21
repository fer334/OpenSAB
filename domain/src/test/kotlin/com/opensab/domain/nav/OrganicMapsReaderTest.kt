package com.opensab.domain.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OrganicMapsReaderTest {

    @Test
    fun sourceVectorsPreserveDistanceAndStreetAndReadTheArrow() {
        assertGuidance("app.organicmaps", "200\u00A0m", "Calle Mayor", "ic_turn_right", ManeuverType.TURN_RIGHT)
        assertGuidance("app.organicmaps.web", "1.2\u00A0mi", "Main Street", "ic_turn_left_slight", ManeuverType.TURN_SLIGHT_LEFT)
        assertGuidance("app.organicmaps", "90\u00A0متر", "", "ic_roundabout_exit_3", ManeuverType.ROUNDABOUT)
        assertGuidance("app.organicmaps", "1.2\u00A0km", "A-6", "ic_exit_highway_to_right", ManeuverType.RAMP_RIGHT)
        for (pkg in listOf("app.comaps", "app.comaps.google", "app.comaps.fdroid", "app.comaps.huawei")) {
            assertGuidance(pkg, "350\u00A0ft", "Main Street", "ic_turn_round", ManeuverType.ROUNDABOUT)
        }
        assertGuidance("app.comaps", "350\u00A0pie", "Calle Mayor", "ic_turn_left", ManeuverType.TURN_LEFT)
    }

    @Test
    fun spanishMetricDistanceUsesDecimalComma() {
        assertGuidance("app.organicmaps", "1,2\u00A0km", "A-6", "ic_exit_highway_to_right", ManeuverType.RAMP_RIGHT)
    }

    @Test
    fun spanishImperialDistanceUsesDecimalComma() {
        assertGuidance("app.organicmaps", "0,2\u00A0mi", "Calle Mayor", "ic_turn_left", ManeuverType.TURN_LEFT)
    }

    @Test
    fun arabicDistanceUsesArabicDecimalSeparator() {
        assertGuidance("app.organicmaps", "1٫2\u00A0كم", "", "ic_turn_straight", ManeuverType.STRAIGHT)
    }

    @Test
    fun initialNotificationAndInvalidDistanceHaveNoGuidance() {
        for (pkg in listOf("app.organicmaps", "app.comaps")) {
            val reader = requireNotNull(NavigationReaders.readerFor(pkg))
            assertNull(reader.read(notification(pkg, null, null, null)))
            assertNull(reader.read(notification(pkg, "", "Main Street", "ic_turn_straight")))
            assertNull(reader.read(notification(pkg, "Download complete", null, null)))
            assertNull(reader.read(notification(pkg, "1x2\u00A0km", null, null)))
        }
    }

    @Test
    fun missingOrUnrecognizedArrowKeepsTheGuidance() {
        assertGuidance("app.organicmaps", "200\u00A0m", null, null, ManeuverType.UNKNOWN)
        assertGuidance("app.comaps", "350\u00A0ft", "Main Street", "unrecognized_arrow", ManeuverType.UNKNOWN)
    }

    private fun assertGuidance(pkg: String, distance: String, street: String?, arrow: String?, maneuver: ManeuverType) {
        val result = NavigationReaders.readerFor(pkg)?.read(notification(pkg, distance, street, arrow))
        assertNotNull("$pkg: $distance", result)
        assertEquals(NavInstruction(distance, street.orEmpty(), distance, maneuver, timestamp = 0), result?.copy(timestamp = 0))
    }

    private fun notification(pkg: String, title: String?, street: String?, arrow: String?) =
        NavigationNotification.fromExtras(
            packageName = pkg,
            arrow = arrow,
            text = mapOf(NavigationNotification.EXTRA_TITLE to title, NavigationNotification.EXTRA_TEXT to street)::get,
            int = { null }
        )
}
