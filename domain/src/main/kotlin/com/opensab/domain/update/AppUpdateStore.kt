package com.opensab.domain.update

/**
 * What the update check has to remember across process restarts: when the last successful check
 * ran, and which release tag the rider has already been told about (or dismissed).
 */
interface AppUpdateStore {
    /** Wall-clock time of the last successful release check, or `0` if none was ever recorded. */
    suspend fun lastCheckEpochMillis(): Long
    suspend fun setLastCheckEpochMillis(epochMillis: Long)

    /** Tag of the release last announced to the rider, or `null` if none was. */
    suspend fun lastNotifiedTag(): String?
    suspend fun setLastNotifiedTag(tagName: String)
}
