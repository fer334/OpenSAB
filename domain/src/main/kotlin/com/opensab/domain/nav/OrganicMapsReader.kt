package com.opensab.domain.nav

import com.opensab.domain.nav.ManeuverType.*

/** Organic Maps and CoMaps publish the turn distance as the title and the next street as the text. */
object OrganicMapsReader : NavigationReader {

    override val packageNames: Set<String> = setOf(
        "app.organicmaps", "app.organicmaps.web",
        "app.comaps", "app.comaps.google", "app.comaps.fdroid", "app.comaps.huawei"
    )

    private val byDrawable: Map<String, ManeuverType> = mapOf(
        "ic_turn_straight" to STRAIGHT,
        "ic_turn_left" to TURN_LEFT,
        "ic_turn_left_slight" to TURN_SLIGHT_LEFT,
        "ic_turn_left_sharp" to TURN_SHARP_LEFT,
        "ic_turn_right" to TURN_RIGHT,
        "ic_turn_right_slight" to TURN_SLIGHT_RIGHT,
        "ic_turn_right_sharp" to TURN_SHARP_RIGHT,
        "ic_turn_uleft" to UTURN,
        "ic_turn_uright" to UTURN_RIGHT,
        "ic_exit_highway_to_left" to RAMP_LEFT,
        "ic_exit_highway_to_right" to RAMP_RIGHT,
        "ic_turn_finish" to DESTINATION,
        "ic_turn_round" to ROUNDABOUT
    ) + (1..12).associate { "ic_roundabout_exit_$it" to ROUNDABOUT }

    override val arrowDrawables: Set<String> get() = byDrawable.keys

    private val distanceTitle = Regex("""[0-9]+(?:[.,\u066B][0-9]+)?\u00A0.*\p{L}.*""")

    override fun read(notification: NavigationNotification): NavInstruction? {
        val distance = notification.title?.takeIf(distanceTitle::matches) ?: return null
        return NavInstruction(
            title = distance,
            streetName = notification.text.orEmpty(),
            distanceFormatted = distance,
            maneuver = byDrawable[notification.arrow] ?: UNKNOWN
        )
    }
}
