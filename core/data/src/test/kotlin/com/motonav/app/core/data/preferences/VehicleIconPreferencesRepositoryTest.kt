package com.motonav.app.core.data.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3-T4 / v1.5.0：VehicleIconPreferencesRepository 預設紫電碳纖重機、3 樣式、舊 DataStore 值遷移、讀寫持久化與異常值降級測試。
 */
class VehicleIconPreferencesRepositoryTest {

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
    fun defaultsToPurpleCarbonMoto_threeStyles_andPersistsSelection() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repo = VehicleIconPreferencesRepository(store)

        val defaults = repo.current()
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, defaults.style)
        assertEquals(VehicleIconColor.PURPLE, defaults.color)
        assertTrue("預設紫電碳纖重機即為自訂 Marker", defaults.isCustomIcon)
        assertEquals("紫電碳纖重機", defaults.summaryLabel())
        assertEquals(VehicleIconPreferences(), defaults)

        // v1.5.0：精簡為 3 款（順序即 Picker 顯示順序）；色票枚舉保留相容
        assertEquals(
            listOf(
                VehicleIconStyle.PURPLE_CARBON_MOTO,
                VehicleIconStyle.RED_TITANIUM_MOTO,
                VehicleIconStyle.DEFAULT,
            ),
            VehicleIconStyle.entries,
        )
        assertEquals(8, VehicleIconColor.entries.size)

        repo.setStyle(VehicleIconStyle.RED_TITANIUM_MOTO)
        val red = repo.current()
        assertEquals(VehicleIconStyle.RED_TITANIUM_MOTO, red.style)
        assertTrue(red.isCustomIcon)
        assertEquals("賽道紅銀重機", red.summaryLabel())

        // 切回系統原生箭頭 → 非自訂 Marker
        repo.update(VehicleIconPreferences(VehicleIconStyle.DEFAULT, VehicleIconColor.RED))
        val reloaded = VehicleIconPreferencesRepository(store).current()
        assertEquals(VehicleIconStyle.DEFAULT, reloaded.style)
        assertEquals(VehicleIconColor.RED, reloaded.color)
        assertFalse(reloaded.isCustomIcon)
        assertEquals("系統原生箭頭", reloaded.summaryLabel())

        repo.setColor(VehicleIconColor.PURPLE)
        assertEquals(VehicleIconColor.PURPLE, repo.current().color)
    }

    @Test
    fun resolveMigratedStyle_mapsNullNewLegacyAndUnknownValues() {
        val resolve = VehicleIconPreferencesRepository::resolveMigratedStyle
        // 從未設定
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, resolve(null, VehicleIconColor.RED))
        // 新樣式名稱直接對應（不受配色影響）
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, resolve("PURPLE_CARBON_MOTO", VehicleIconColor.RED))
        assertEquals(VehicleIconStyle.RED_TITANIUM_MOTO, resolve("RED_TITANIUM_MOTO", VehicleIconColor.PURPLE))
        assertEquals(VehicleIconStyle.DEFAULT, resolve("DEFAULT", VehicleIconColor.RED))
        // 舊機車樣式：紅色 → 賽道紅銀，其餘配色 → 紫電碳纖
        for (legacy in listOf("SCOOTER", "SPORT_MOTO", "CRUISER")) {
            assertEquals(legacy, VehicleIconStyle.RED_TITANIUM_MOTO, resolve(legacy, VehicleIconColor.RED))
            for (color in VehicleIconColor.entries.filter { it != VehicleIconColor.RED }) {
                assertEquals("$legacy/$color", VehicleIconStyle.PURPLE_CARBON_MOTO, resolve(legacy, color))
            }
        }
        // 未知字串
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, resolve("REMOVED_STYLE", VehicleIconColor.RED))
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, resolve("", VehicleIconColor.PURPLE))
    }

    @Test
    fun legacyDataStoreValues_migrateOnRead() = runTest {
        val styleKey = stringPreferencesKey("vehicle_icon_style")
        val colorKey = stringPreferencesKey("vehicle_icon_color")

        val redSport = InMemoryPreferencesDataStore().apply {
            edit { it[styleKey] = "SPORT_MOTO"; it[colorKey] = "RED" }
        }
        val redPrefs = VehicleIconPreferencesRepository(redSport).current()
        assertEquals(VehicleIconStyle.RED_TITANIUM_MOTO, redPrefs.style)
        assertEquals(VehicleIconColor.RED, redPrefs.color)

        val blueScooter = InMemoryPreferencesDataStore().apply {
            edit { it[styleKey] = "SCOOTER"; it[colorKey] = "BLUE" }
        }
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconPreferencesRepository(blueScooter).current().style)

        // 舊版明確選了預設箭頭 → 維持系統原生箭頭
        val legacyDefault = InMemoryPreferencesDataStore().apply {
            edit { it[styleKey] = "DEFAULT"; it[colorKey] = "PURPLE" }
        }
        assertEquals(VehicleIconStyle.DEFAULT, VehicleIconPreferencesRepository(legacyDefault).current().style)
    }

    @Test
    fun unknownPersistedEnumNames_fallBackSafelyToDefaults() = runTest {
        val store = InMemoryPreferencesDataStore()
        store.edit { prefs ->
            prefs[stringPreferencesKey("vehicle_icon_style")] = "REMOVED_STYLE"
            prefs[stringPreferencesKey("vehicle_icon_color")] = "REMOVED_COLOR"
        }

        val repo = VehicleIconPreferencesRepository(store)
        val current = repo.current()
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, current.style)
        assertEquals(VehicleIconColor.PURPLE, current.color)
    }
}
