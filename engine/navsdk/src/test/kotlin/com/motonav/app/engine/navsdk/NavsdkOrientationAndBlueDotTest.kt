package com.motonav.app.engine.navsdk

import com.google.android.gms.maps.GoogleMap
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import com.motonav.app.core.navapi.NavsdkMyLocationSyncAction
import com.motonav.app.core.navapi.VehicleMarkerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3.1-T3：navsdk 朝向模式 → CameraPerspective 映射（不再使用 3D 斜視）與跟車後去藍點脈衝決策。
 */
class NavsdkOrientationAndBlueDotTest {

    @Test
    fun orientationMode_mapsToTopDownPerspectives_neverTilted() {
        // GoogleMap.CameraPerspective 公開 API：https://developers.google.com/maps/documentation/navigation/android-sdk/reference/com/google/android/gms/maps/GoogleMap.CameraPerspective
        assertEquals(
            GoogleMap.CameraPerspective.TOP_DOWN_HEADING_UP,
            NavsdkCameraPerspectives.forMode(MapOrientationMode.HEADING_UP),
        )
        assertEquals(
            GoogleMap.CameraPerspective.TOP_DOWN_NORTH_UP,
            NavsdkCameraPerspectives.forMode(MapOrientationMode.NORTH_UP),
        )
        for (mode in MapOrientationMode.entries) {
            assertNotEquals(GoogleMap.CameraPerspective.TILTED, NavsdkCameraPerspectives.forMode(mode))
        }
    }

    @Test
    fun followState_exposesExpectedFollow_forImmediateOrientationReapply() {
        val state = NavsdkFollowState()
        assertFalse(state.isFollowExpected)
        state.onFollowStarted()
        assertTrue(state.isFollowExpected)
        // 使用者手動拖曳：不可因切換朝向而強制拉回跟車
        state.onProgrammaticStop()
        assertFalse(state.isFollowExpected)
        state.onFollowStarted()
        state.reset()
        assertFalse(state.isFollowExpected)
    }

    @Test
    fun afterFollowStarts_customIconForcesPulseOff_defaultIconRestoresNativeArrow() {
        val purpleCarbon = VehicleIconPreferences(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.PURPLE)
        val shouldShowWithCustom = VehicleMarkerPolicy.shouldShowNativeBlueDot(
            myLocationEnabled = true,
            hasLocationPermission = true,
            customMarkerActive = true,
            prefs = purpleCarbon,
        )
        // 首次 followMyLocation 後 SDK 暗中重開箭頭但回報 false → 必須脈衝
        assertEquals(
            NavsdkMyLocationSyncAction.PULSE_OFF,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(
                shouldShow = shouldShowWithCustom,
                reportedEnabled = false,
                hasLocationPermission = true,
                pulseIfNeeded = true,
            ),
        )
        val shouldShowWithDefault = VehicleMarkerPolicy.shouldShowNativeBlueDot(
            myLocationEnabled = true,
            hasLocationPermission = true,
            customMarkerActive = true,
            prefs = VehicleIconPreferences(style = VehicleIconStyle.DEFAULT),
        )
        assertEquals(
            NavsdkMyLocationSyncAction.TURN_ON,
            VehicleMarkerPolicy.navsdkMyLocationSyncAction(shouldShowWithDefault, false, true, true),
        )
    }
}
