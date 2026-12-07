package com.motonav.app.core.data.speedcam

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * T1/T2 單元測試：
 * - 三類型 CameraType 映射與防「科技大學／科技公司」地名誤判
 * - SpeedCamPreferencesRepository DataStore 預設值與三項開關持久化
 */
class SpeedCamPreferencesAndTypeMappingTest {

    /**
     * 跨平台記憶體 DataStore<Preferences>，完整執行 SpeedCamPreferencesRepository 的鍵值讀寫與 Flow 映射，
     * 避免 Windows JVM 單元測試因 Build.VERSION.SDK_INT=0 退回 File.renameTo 覆蓋已存在檔而失敗。
     */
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
    fun csvParser_mapsThreeCameraTypes_andDoesNotMisclassifyTechUniversityOrCompany() {
        val csv = """
            CityName,RegionName,Address,DeptNm,BranchNm,Longitude,Latitude,direct,limit
            設置縣市,設置市區鄉鎮,設置地址,管轄警察局,管轄分局,經度,緯度,拍攝方向,速限
            雲林縣,斗六市,大學路三段雲林科技大學前,雲林縣警察局,斗六分局,120.5340,23.6950,南向北,50
            雲林縣,虎尾鎮,元翎科技公司前路段,雲林縣警察局,虎尾分局,120.4310,23.7080,東向西,60
            嘉義市,西區,博愛路與北港路口,嘉義市政府警察局,交通隊,120.4350,23.4810,超速闖紅燈,50
            澎湖縣,馬公市,中華路與新店路口兼闖紅燈,澎湖縣政府警察局,交通隊,119.5750,23.5710,南北雙向,50
            新北市,萬里區,台2線萬里隧道區間測速,新北市政府警察局,金山分局,121.6850,25.1780,北向南,50
            台北市,中山區,自強隧道北向南區間,台北市政府警察局,交通大隊,121.5520,25.0910,北向南,40
        """.trimIndent()

        val report = CameraCsvParser.parseBytes(csv.toByteArray(StandardCharsets.UTF_8))
        assertEquals(6, report.cameras.size)

        val techUni = report.cameras[0]
        assertEquals("含「科技大學」不得誤判為區間或闖紅燈", CameraType.FIXED_SPEED, techUni.cameraType)
        assertFalse(techUni.isSectionSpeed)
        assertFalse(techUni.isRedLightCombo)

        val techCompany = report.cameras[1]
        assertEquals("含「科技公司」不得誤判", CameraType.FIXED_SPEED, techCompany.cameraType)

        val redLightDirect = report.cameras[2]
        assertEquals(CameraType.RED_LIGHT, redLightDirect.cameraType)

        val redLightAddress = report.cameras[3]
        assertEquals(CameraType.RED_LIGHT, redLightAddress.cameraType)

        val sectionDirect = report.cameras[4]
        assertEquals(CameraType.SECTION_SPEED, sectionDirect.cameraType)

        val sectionAddress = report.cameras[5]
        assertEquals(CameraType.SECTION_SPEED, sectionAddress.cameraType)
    }

    @Test
    fun preferencesRepository_defaultsMatchUserLockedBehavior_andPersistChanges() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SpeedCamPreferencesRepository(dataStore)

        // 使用者明確鎖定的預設行為：有測速即警示 + 超速通知音 + 通過叮咚音皆預設開啟；
        // M2-T1：車機預設僅顯示接近測速點 (true)，巡航預設不強制螢幕常亮 (false) 支援關螢幕背景偵測
        val defaults = repo.current()
        assertEquals(AlertTriggerMode.ALWAYS_ON_APPROACH, defaults.triggerMode)
        assertTrue(defaults.overspeedToneEnabled)
        assertTrue(defaults.passedChimeEnabled)
        assertTrue(defaults.showOnlyApproachingCameraOnCar)
        assertFalse(defaults.keepScreenOnDuringCruise)

        // 更新並驗證持久化結果（模擬重啟後以同一 DataStore 重建 Repository 讀回）
        repo.setTriggerMode(AlertTriggerMode.OVERSPEED_ONLY)
        repo.setOverspeedToneEnabled(false)
        repo.setPassedChimeEnabled(false)
        repo.setShowOnlyApproachingCameraOnCar(false)
        repo.setKeepScreenOnDuringCruise(true)

        val reopenedRepo = SpeedCamPreferencesRepository(dataStore)
        val updated = reopenedRepo.current()
        assertEquals(AlertTriggerMode.OVERSPEED_ONLY, updated.triggerMode)
        assertFalse(updated.overspeedToneEnabled)
        assertFalse(updated.passedChimeEnabled)
        assertFalse(updated.showOnlyApproachingCameraOnCar)
        assertTrue(updated.keepScreenOnDuringCruise)

        // 切回預設
        reopenedRepo.setPassedChimeEnabled(true)
        reopenedRepo.setShowOnlyApproachingCameraOnCar(true)
        reopenedRepo.setKeepScreenOnDuringCruise(false)
        val restored = reopenedRepo.current()
        assertTrue(restored.passedChimeEnabled)
        assertTrue(restored.showOnlyApproachingCameraOnCar)
        assertFalse(restored.keepScreenOnDuringCruise)
    }
}
