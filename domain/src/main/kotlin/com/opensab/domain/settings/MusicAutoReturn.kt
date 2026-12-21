package com.opensab.domain.settings

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long the music page waits without a handlebar press before handing the cluster back to the
 * root menu. Stored as written in [AppSettings.musicAutoReturnSeconds] and normalized on read.
 */
object MusicAutoReturn {
    const val OFF_SECONDS = 0
    const val DEFAULT_SECONDS = 15
    val OPTIONS_SECONDS: List<Int> = listOf(OFF_SECONDS, 10, DEFAULT_SECONDS, 30, 60)

    private const val MIN_SECONDS = 5
    private const val MAX_SECONDS = 300

    fun normalize(seconds: Int): Int = when {
        seconds <= 0 -> OFF_SECONDS
        else -> seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
    }

    /** null means off: the music page stays mounted until the rider leaves it. */
    fun durationOf(seconds: Int): Duration? {
        val normalized = normalize(seconds)
        return if (normalized == OFF_SECONDS) null else normalized.seconds
    }
}
