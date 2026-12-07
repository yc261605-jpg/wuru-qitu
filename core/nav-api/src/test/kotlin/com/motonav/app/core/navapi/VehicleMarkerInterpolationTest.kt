package com.motonav.app.core.navapi

import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3-T4：VehicleMarkerInterpolator 跨 0°/360° 最短弧航向插值與大距離（> 150m）瞬移保護測試。
 */
class VehicleMarkerInterpolationTest {

    @Test
    fun shortestAngleDelta_crossesZeroDegreesViaShortestArc() {
        assertEquals(20f, VehicleMarkerInterpolator.shortestAngleDelta(350f, 10f), 1e-4f)
        assertEquals(-20f, VehicleMarkerInterpolator.shortestAngleDelta(10f, 350f), 1e-4f)
        assertEquals(180f, VehicleMarkerInterpolator.shortestAngleDelta(0f, 180f), 1e-4f)
        assertEquals(0f, VehicleMarkerInterpolator.shortestAngleDelta(360f, 0f), 1e-4f)
    }

    @Test
    fun interpolateBearing_smoothlyCrossesNorthWithoutSpinningBackwards() {
        // 350° -> 10° 的 25% / 50% / 75% 應為 355° / 0° / 5°（順時針 +20°）
        assertEquals(355f, VehicleMarkerInterpolator.interpolateBearing(350f, 10f, 0.25f), 1e-3f)
        assertEquals(0f, VehicleMarkerInterpolator.interpolateBearing(350f, 10f, 0.5f), 1e-3f)
        assertEquals(5f, VehicleMarkerInterpolator.interpolateBearing(350f, 10f, 0.75f), 1e-3f)

        // 10° -> 350° 的中點亦應經過正北 0°
        assertEquals(0f, VehicleMarkerInterpolator.interpolateBearing(10f, 350f, 0.5f), 1e-3f)
        assertEquals(355f, VehicleMarkerInterpolator.interpolateBearing(10f, 350f, 0.75f), 1e-3f)
    }

    @Test
    fun interpolatePoint_interpolatesShortHops_andTeleportsBeyond150Meters() {
        val origin = GeoPoint(24.6800, 120.8800)
        // 約 50m（0.00045 度緯度）→ 線性插值
        val nearTarget = GeoPoint(24.68045, 120.8800)
        assertFalse(VehicleMarkerInterpolator.shouldTeleport(origin, nearTarget))
        val mid = VehicleMarkerInterpolator.interpolatePoint(origin, nearTarget, 0.5f)
        assertEquals(24.680225, mid.lat, 1e-6)
        assertEquals(120.8800, mid.lng, 1e-6)

        // 約 330m（0.003 度緯度，大於 150m）→ 直接瞬移至目標點不拉線
        val farTarget = GeoPoint(24.6830, 120.8800)
        assertTrue(VehicleMarkerInterpolator.shouldTeleport(origin, farTarget))
        val teleported = VehicleMarkerInterpolator.interpolatePoint(origin, farTarget, 0.2f)
        assertEquals(farTarget, teleported)
    }

    @Test
    fun m3_vehicleMarkerPolicy_keepsNativeBlueDotWhenInactive_andSwitchesToCustomWhenActive() {
        val purpleCarbon = VehicleIconPreferences(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.PURPLE)
        val defaultIcon = VehicleIconPreferences(VehicleIconStyle.DEFAULT, VehicleIconColor.PURPLE)

        // IDLE 非模擬（customMarkerActive = false）：不顯示自訂 Marker，fallback 保留原生藍點
        assertFalse(VehicleMarkerPolicy.shouldShowCustomMarker(customMarkerActive = false, prefs = purpleCarbon))
        assertTrue(
            VehicleMarkerPolicy.shouldShowNativeBlueDot(
                myLocationEnabled = true,
                hasLocationPermission = true,
                customMarkerActive = false,
                prefs = purpleCarbon,
            ),
        )

        // 進入導航／巡航／模擬（customMarkerActive = true）：顯示自訂紫電碳纖重機 Marker，fallback 關閉原生藍點避免重疊
        assertTrue(VehicleMarkerPolicy.shouldShowCustomMarker(customMarkerActive = true, prefs = purpleCarbon))
        assertFalse(
            VehicleMarkerPolicy.shouldShowNativeBlueDot(
                myLocationEnabled = true,
                hasLocationPermission = true,
                customMarkerActive = true,
                prefs = purpleCarbon,
            ),
        )

        // 若使用者顯式選 DEFAULT：即使 active 也不畫自訂 Marker，保留原生藍點
        assertFalse(VehicleMarkerPolicy.shouldShowCustomMarker(customMarkerActive = true, prefs = defaultIcon))
        assertTrue(
            VehicleMarkerPolicy.shouldShowNativeBlueDot(
                myLocationEnabled = true,
                hasLocationPermission = true,
                customMarkerActive = true,
                prefs = defaultIcon,
            ),
        )
    }

    @Test
    fun m31_nativeBlueDot_hiddenWheneverCustomIconShown_bothVariants() {
        val purpleCarbon = VehicleIconPreferences(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.PURPLE)
        val defaultIcon = VehicleIconPreferences(VehicleIconStyle.DEFAULT, VehicleIconColor.PURPLE)
        assertFalse(VehicleMarkerPolicy.shouldShowNativeBlueDot(true, true, true, purpleCarbon))
        assertTrue(VehicleMarkerPolicy.shouldShowNativeBlueDot(true, true, true, defaultIcon))
        assertTrue(VehicleMarkerPolicy.shouldShowNativeBlueDot(true, true, false, purpleCarbon))
        assertFalse(VehicleMarkerPolicy.shouldShowNativeBlueDot(true, false, false, defaultIcon))
        assertFalse(VehicleMarkerPolicy.shouldShowNativeBlueDot(false, true, false, defaultIcon))
    }

    @Test
    fun m31_navsdkSyncAction_pulsesOffWhenSdkMayHaveSilentlyReenabledArrow() {
        // 時序陷阱：回報 false 但 SDK 已暗中重開 → 高風險時機必須 true → false 脈衝
        assertEquals(
            NavsdkMyLocationSyncAction.PULSE_OFF,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(
                shouldShow = false, reportedEnabled = false, hasLocationPermission = true, pulseIfNeeded = true,
            ),
        )
        // 非高風險時機不脈衝
        assertEquals(
            NavsdkMyLocationSyncAction.KEEP_OFF,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(false, false, true, pulseIfNeeded = false),
        )
        // 無權限無法設 true，不可脈衝
        assertEquals(
            NavsdkMyLocationSyncAction.KEEP_OFF,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(false, false, hasLocationPermission = false, pulseIfNeeded = true),
        )
        // 回報開啟 → 直接關閉
        assertEquals(
            NavsdkMyLocationSyncAction.TURN_OFF,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(false, true, true, true),
        )
        // 切回 DEFAULT 或 IDLE：立即恢復原生箭頭／藍點
        assertEquals(
            NavsdkMyLocationSyncAction.TURN_ON,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(true, false, true, true),
        )
        assertEquals(
            NavsdkMyLocationSyncAction.KEEP,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(true, true, true, false),
        )
    }

    @Test
    fun m31_reassertNativeDotHidden_throttledTo5Seconds() {
        assertTrue(VehicleMarkerPolicy.shouldReassertNativeDotHidden(nowMs = 1_000L, lastPulseAtMs = 0L))
        assertFalse(VehicleMarkerPolicy.shouldReassertNativeDotHidden(nowMs = 10_000L, lastPulseAtMs = 6_000L))
        assertTrue(VehicleMarkerPolicy.shouldReassertNativeDotHidden(nowMs = 11_000L, lastPulseAtMs = 6_000L))
        // 時鐘倒退（重開機等）視為需要重壓
        assertTrue(VehicleMarkerPolicy.shouldReassertNativeDotHidden(nowMs = 100L, lastPulseAtMs = 6_000L))
    }

    @Test
    fun m6_vehicleMarkerPolicy_updatesIconOnlyWhenCreatedOrVisualKeyChanges() {
        val lightPurpleCarbon = VehicleMarkerIconKey(
            prefs = VehicleIconPreferences(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.PURPLE),
            darkMode = false,
        )
        // 剛建立 Marker（renderedKey == null）→ 必須設定圖示
        assertTrue(VehicleMarkerPolicy.shouldUpdateMarkerIcon(null, lightPurpleCarbon))
        // 一般每秒位置更新（樣式、顏色、日夜模式皆未變）→ 不得重複呼叫 setIcon(...)
        assertFalse(VehicleMarkerPolicy.shouldUpdateMarkerIcon(lightPurpleCarbon, lightPurpleCarbon))
        // 切換日夜模式 → 必須更新
        assertTrue(
            VehicleMarkerPolicy.shouldUpdateMarkerIcon(
                lightPurpleCarbon,
                lightPurpleCarbon.copy(darkMode = true),
            ),
        )
        // 切換顏色 → 必須更新
        assertTrue(
            VehicleMarkerPolicy.shouldUpdateMarkerIcon(
                lightPurpleCarbon,
                VehicleMarkerIconKey(
                    VehicleIconPreferences(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.BLUE),
                    darkMode = false,
                ),
            ),
        )
        // 切換樣式 → 必須更新
        assertTrue(
            VehicleMarkerPolicy.shouldUpdateMarkerIcon(
                lightPurpleCarbon,
                VehicleMarkerIconKey(
                    VehicleIconPreferences(VehicleIconStyle.RED_TITANIUM_MOTO, VehicleIconColor.PURPLE),
                    darkMode = false,
                ),
            ),
        )
    }
}
