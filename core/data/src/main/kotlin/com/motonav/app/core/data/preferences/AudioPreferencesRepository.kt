package com.motonav.app.core.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.motonav.app.core.model.AudioAlertPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.audioPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "motonav_audio_prefs",
)

/** v1.8.0：提示音量設定倉儲（獨立 DataStore，零 Room Schema 變更） */
class AudioPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.audioPrefsDataStore)

    val preferences: Flow<AudioAlertPreferences> = dataStore.data.map { prefs ->
        AudioAlertPreferences(
            promptVolumePercent = (prefs[KEY_PROMPT_VOLUME] ?: AudioAlertPreferences.DEFAULT_PROMPT_VOLUME_PERCENT)
                .coerceIn(0, 100),
            boostEnabled = prefs[KEY_BOOST_ENABLED] ?: false,
            boostTargetPercent = (prefs[KEY_BOOST_TARGET] ?: AudioAlertPreferences.DEFAULT_BOOST_TARGET_PERCENT)
                .coerceIn(0, 100),
        )
    }

    suspend fun update(value: AudioAlertPreferences) {
        dataStore.edit { prefs ->
            prefs[KEY_PROMPT_VOLUME] = value.promptVolumePercent.coerceIn(0, 100)
            prefs[KEY_BOOST_ENABLED] = value.boostEnabled
            prefs[KEY_BOOST_TARGET] = value.boostTargetPercent.coerceIn(0, 100)
        }
    }

    companion object {
        private val KEY_PROMPT_VOLUME = intPreferencesKey("prompt_volume_percent")
        private val KEY_BOOST_ENABLED = booleanPreferencesKey("boost_enabled")
        private val KEY_BOOST_TARGET = intPreferencesKey("boost_target_percent")
    }
}
