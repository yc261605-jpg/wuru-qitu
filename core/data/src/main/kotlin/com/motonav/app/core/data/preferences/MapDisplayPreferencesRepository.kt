package com.motonav.app.core.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.motonav.app.core.model.MapOrientationMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.mapDisplayPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "motonav_map_display_prefs",
)

/**
 * M3.1-T1：地圖顯示偏好倉儲（獨立 DataStore Preferences，零 Room Schema 變更）。
 * 目前僅存 2D 正俯視朝向模式；預設 [MapOrientationMode.HEADING_UP]。
 */
class MapDisplayPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.mapDisplayPrefsDataStore)

    val orientationMode: Flow<MapOrientationMode> = dataStore.data.map { prefs ->
        MapOrientationMode.fromStorage(prefs[KEY_ORIENTATION_MODE])
    }

    suspend fun currentOrientationMode(): MapOrientationMode = orientationMode.first()

    suspend fun setOrientationMode(mode: MapOrientationMode) {
        dataStore.edit { prefs ->
            prefs[KEY_ORIENTATION_MODE] = mode.name
        }
    }

    companion object {
        const val STORE_NAME: String = "motonav_map_display_prefs"
        private val KEY_ORIENTATION_MODE = stringPreferencesKey("map_orientation_mode")
    }
}
