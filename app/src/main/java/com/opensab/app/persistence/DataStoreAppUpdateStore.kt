package com.opensab.app.persistence

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.opensab.domain.update.AppUpdateStore
import kotlinx.coroutines.flow.first

/** [AppUpdateStore] backed by the shared DataStore Preferences file. */
class DataStoreAppUpdateStore(
    private val dataStore: DataStore<Preferences>,
) : AppUpdateStore {

    override suspend fun lastCheckEpochMillis(): Long = dataStore.data.first()[LAST_CHECK_KEY] ?: 0L

    override suspend fun setLastCheckEpochMillis(epochMillis: Long) {
        dataStore.edit { it[LAST_CHECK_KEY] = epochMillis }
    }

    override suspend fun lastNotifiedTag(): String? = dataStore.data.first()[LAST_NOTIFIED_TAG_KEY]

    override suspend fun setLastNotifiedTag(tagName: String) {
        dataStore.edit { it[LAST_NOTIFIED_TAG_KEY] = tagName }
    }

    private companion object {
        val LAST_CHECK_KEY = longPreferencesKey("update_last_check_epoch_ms")
        val LAST_NOTIFIED_TAG_KEY = stringPreferencesKey("update_last_notified_tag")
    }
}
