package com.opensab.app.persistence

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** In-memory DataStore: repeated writes against a real file fail on some hosts. */
class DataStoreAppUpdateStoreTest {

    private class FakePreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val writeLock = Mutex()

        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences
        ): Preferences = writeLock.withLock {
            transform(state.value).also { state.value = it }
        }
    }

    @Test
    fun emptyStoreHasNeverCheckedAndNeverNotified() = runBlocking {
        val store = DataStoreAppUpdateStore(FakePreferencesDataStore())

        assertEquals(0L, store.lastCheckEpochMillis())
        assertNull(store.lastNotifiedTag())
    }

    @Test
    fun roundTripsTheLastCheckAndTheNotifiedTag() = runBlocking {
        val dataStore = FakePreferencesDataStore()
        DataStoreAppUpdateStore(dataStore).apply {
            setLastCheckEpochMillis(1_234_567L)
            setLastNotifiedTag("v1.2.0")
        }

        // A second instance over the same file sees what the first one wrote.
        val reopened = DataStoreAppUpdateStore(dataStore)
        assertEquals(1_234_567L, reopened.lastCheckEpochMillis())
        assertEquals("v1.2.0", reopened.lastNotifiedTag())
    }
}
