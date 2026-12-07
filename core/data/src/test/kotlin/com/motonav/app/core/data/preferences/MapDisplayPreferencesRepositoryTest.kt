package com.motonav.app.core.data.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.motonav.app.core.model.MapOrientationMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M3.1-T1：MapDisplayPreferencesRepository 預設值、持久化、切換與毀損值降級測試。
 */
class MapDisplayPreferencesRepositoryTest {

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }

    @Test
    fun defaultsToHeadingUp() = runTest {
        val repo = MapDisplayPreferencesRepository(InMemoryPreferencesDataStore())
        assertEquals(MapOrientationMode.HEADING_UP, repo.currentOrientationMode())
        assertEquals(MapOrientationMode.HEADING_UP, MapOrientationMode.DEFAULT)
    }

    @Test
    fun persistsNorthUp_acrossRepositoryInstances() = runTest {
        val store = InMemoryPreferencesDataStore()
        MapDisplayPreferencesRepository(store).setOrientationMode(MapOrientationMode.NORTH_UP)

        val reloaded = MapDisplayPreferencesRepository(store)
        assertEquals(MapOrientationMode.NORTH_UP, reloaded.currentOrientationMode())

        reloaded.setOrientationMode(reloaded.currentOrientationMode().toggled())
        assertEquals(MapOrientationMode.HEADING_UP, MapDisplayPreferencesRepository(store).currentOrientationMode())
    }

    @Test
    fun corruptedValue_fallsBackToHeadingUp() = runTest {
        val store = InMemoryPreferencesDataStore()
        store.edit { prefs -> prefs[stringPreferencesKey("map_orientation_mode")] = "TILTED_3D" }

        assertEquals(MapOrientationMode.HEADING_UP, MapDisplayPreferencesRepository(store).currentOrientationMode())
    }

    @Test
    fun toggled_flipsBetweenTwoModes_andLabelsMatchSpec() {
        assertEquals(MapOrientationMode.NORTH_UP, MapOrientationMode.HEADING_UP.toggled())
        assertEquals(MapOrientationMode.HEADING_UP, MapOrientationMode.NORTH_UP.toggled())
        assertEquals("車頭朝上", MapOrientationMode.HEADING_UP.shortLabel)
        assertEquals("正北朝上", MapOrientationMode.NORTH_UP.shortLabel)
        assertEquals(MapOrientationMode.HEADING_UP, MapOrientationMode.fromStorage(null))
        assertEquals(MapOrientationMode.NORTH_UP, MapOrientationMode.fromStorage("NORTH_UP"))
    }
}
