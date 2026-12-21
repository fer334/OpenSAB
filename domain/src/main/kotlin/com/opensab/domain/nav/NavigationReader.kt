package com.opensab.domain.nav

/**
 * Reads a navigation notification format, with vectors from upstream code or captured notifications.
 */
interface NavigationReader {
    val packageNames: Set<String>
    val arrowDrawables: Set<String>

    /** `null` when the notification is not guidance (an empty title, say). */
    fun read(notification: NavigationNotification): NavInstruction?
}
