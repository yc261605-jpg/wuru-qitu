package com.motonav.app.core.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.vehicleIconPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "motonav_vehicle_icon_prefs",
)

/**
 * M3-T4：地圖自車圖示樣式與配色偏好倉儲（獨立 DataStore Preferences，零 Room Schema 變更）。
 * v1.5.0：預設 PURPLE_CARBON_MOTO（紫電碳纖重機）；舊版樣式字串讀取時即時遷移（見 [resolveMigratedStyle]），
 * 不改寫已儲存的值，使用者下次選擇時才覆寫。
 */
class VehicleIconPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.vehicleIconPrefsDataStore)

    val preferences: Flow<VehicleIconPreferences> = dataStore.data.map { prefs ->
        val color = prefs[KEY_COLOR]?.let { raw ->
            runCatching { VehicleIconColor.valueOf(raw) }.getOrNull()
        } ?: VehicleIconColor.PURPLE
        val style = resolveMigratedStyle(prefs[KEY_STYLE], color)
        VehicleIconPreferences(style = style, color = color)
    }

    suspend fun current(): VehicleIconPreferences = preferences.first()

    suspend fun setStyle(style: VehicleIconStyle) {
        dataStore.edit { prefs ->
            prefs[KEY_STYLE] = style.name
        }
    }

    suspend fun setColor(color: VehicleIconColor) {
        dataStore.edit { prefs ->
            prefs[KEY_COLOR] = color.name
        }
    }

    suspend fun update(value: VehicleIconPreferences) {
        dataStore.edit { prefs ->
            prefs[KEY_STYLE] = value.style.name
            prefs[KEY_COLOR] = value.color.name
        }
    }

    companion object {
        /** v1.4.x 以前的機車樣式名稱（已移除），依舊配色遷移至新寫實重機。 */
        private val LEGACY_MOTO_STYLES = setOf("SCOOTER", "SPORT_MOTO", "CRUISER")

        /**
         * v1.5.0 舊 DataStore 樣式遷移（純函式）：
         * - `null`（從未設定）→ [VehicleIconStyle.PURPLE_CARBON_MOTO]
         * - 新樣式名稱直接對應
         * - 舊機車樣式：舊配色為紅色 → [VehicleIconStyle.RED_TITANIUM_MOTO]，其餘 → [VehicleIconStyle.PURPLE_CARBON_MOTO]
         * - 未知字串 → [VehicleIconStyle.PURPLE_CARBON_MOTO]
         */
        fun resolveMigratedStyle(rawStyle: String?, color: VehicleIconColor): VehicleIconStyle = when {
            rawStyle == null -> VehicleIconStyle.PURPLE_CARBON_MOTO
            rawStyle in LEGACY_MOTO_STYLES -> if (color == VehicleIconColor.RED) {
                VehicleIconStyle.RED_TITANIUM_MOTO
            } else {
                VehicleIconStyle.PURPLE_CARBON_MOTO
            }
            else -> VehicleIconStyle.entries.firstOrNull { it.name == rawStyle }
                ?: VehicleIconStyle.PURPLE_CARBON_MOTO
        }

        const val STORE_NAME: String = "motonav_vehicle_icon_prefs"
        private val KEY_STYLE = stringPreferencesKey("vehicle_icon_style")
        private val KEY_COLOR = stringPreferencesKey("vehicle_icon_color")
    }
}
