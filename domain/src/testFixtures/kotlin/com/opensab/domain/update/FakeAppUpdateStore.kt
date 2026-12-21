package com.opensab.domain.update

/** In-memory [AppUpdateStore]; share one instance between controllers to simulate a restart. */
class FakeAppUpdateStore(
    var lastCheck: Long = 0L,
    var notifiedTag: String? = null,
) : AppUpdateStore {
    override suspend fun lastCheckEpochMillis(): Long = lastCheck

    override suspend fun setLastCheckEpochMillis(epochMillis: Long) {
        lastCheck = epochMillis
    }

    override suspend fun lastNotifiedTag(): String? = notifiedTag

    override suspend fun setLastNotifiedTag(tagName: String) {
        notifiedTag = tagName
    }
}
