package com.motonav.app.core.data.speedcam

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.SpeedCamAlertPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.speedCamPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "motonav_speedcam_prefs",
)

/**
 * 神盾風格測速提醒偏好倉儲（沿用 QuotaGuard 的 DataStore Preferences 模式，零 Room Schema 變更）。
 *
 * 預設值嚴格依使用者拍板鎖定：
 * - triggerMode = ALWAYS_ON_APPROACH（有測速即警示）
 * - overspeedToneEnabled = true（超速加發通知音）
 * - passedChimeEnabled = true（開啟通過叮咚音）
 * - countdownVoiceEnabled = true（每 100 m 語音倒數）
 * - passedVoiceEnabled = true（通過後語音「已通過」）
 */
class SpeedCamPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.speedCamPrefsDataStore)

    val preferences: Flow<SpeedCamAlertPreferences> = dataStore.data.map { prefs ->
        val rawMode = prefs[KEY_TRIGGER_MODE]
        val triggerMode = rawMode?.let {
            runCatching { AlertTriggerMode.valueOf(it) }.getOrNull()
        } ?: AlertTriggerMode.ALWAYS_ON_APPROACH

        SpeedCamAlertPreferences(
            triggerMode = triggerMode,
            overspeedToneEnabled = prefs[KEY_OVERSPEED_TONE_ENABLED] ?: true,
            passedChimeEnabled = prefs[KEY_PASSED_CHIME_ENABLED] ?: true,
            showOnlyApproachingCameraOnCar = prefs[KEY_SHOW_ONLY_APPROACHING_CAMERA_ON_CAR] ?: true,
            keepScreenOnDuringCruise = prefs[KEY_KEEP_SCREEN_ON_DURING_CRUISE] ?: false,
            countdownVoiceEnabled = prefs[KEY_COUNTDOWN_VOICE_ENABLED] ?: true,
            passedVoiceEnabled = prefs[KEY_PASSED_VOICE_ENABLED] ?: true,
        )
    }

    suspend fun current(): SpeedCamAlertPreferences = preferences.first()

    suspend fun setTriggerMode(mode: AlertTriggerMode) {
        dataStore.edit { prefs ->
            prefs[KEY_TRIGGER_MODE] = mode.name
        }
    }

    suspend fun setOverspeedToneEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_OVERSPEED_TONE_ENABLED] = enabled
        }
    }

    suspend fun setPassedChimeEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_PASSED_CHIME_ENABLED] = enabled
        }
    }

    suspend fun setShowOnlyApproachingCameraOnCar(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_SHOW_ONLY_APPROACHING_CAMERA_ON_CAR] = enabled
        }
    }

    suspend fun setKeepScreenOnDuringCruise(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_KEEP_SCREEN_ON_DURING_CRUISE] = enabled
        }
    }

    suspend fun setCountdownVoiceEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_COUNTDOWN_VOICE_ENABLED] = enabled
        }
    }

    suspend fun setPassedVoiceEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_PASSED_VOICE_ENABLED] = enabled
        }
    }

    /** v1.6.0：上次測速資料更新摘要（無或損毀時為 null） */
    suspend fun lastUpdateSummary(): SpeedCamUpdateSummary? =
        SpeedCamUpdateSummary.decodeOrNull(dataStore.data.first()[KEY_LAST_UPDATE_SUMMARY])

    suspend fun setLastUpdateSummary(summary: SpeedCamUpdateSummary) {
        dataStore.edit { prefs ->
            prefs[KEY_LAST_UPDATE_SUMMARY] = summary.encode()
        }
    }

    companion object {
        const val STORE_NAME: String = "motonav_speedcam_prefs"
        private val KEY_TRIGGER_MODE = stringPreferencesKey("trigger_mode")
        private val KEY_OVERSPEED_TONE_ENABLED = booleanPreferencesKey("overspeed_tone_enabled")
        private val KEY_PASSED_CHIME_ENABLED = booleanPreferencesKey("passed_chime_enabled")
        private val KEY_SHOW_ONLY_APPROACHING_CAMERA_ON_CAR =
            booleanPreferencesKey("show_only_approaching_camera_on_car")
        private val KEY_KEEP_SCREEN_ON_DURING_CRUISE =
            booleanPreferencesKey("keep_screen_on_during_cruise")
        private val KEY_COUNTDOWN_VOICE_ENABLED = booleanPreferencesKey("countdown_voice_enabled")
        private val KEY_PASSED_VOICE_ENABLED = booleanPreferencesKey("passed_voice_enabled")
        private val KEY_LAST_UPDATE_SUMMARY = stringPreferencesKey("speedcam_last_update_summary")
    }
}
