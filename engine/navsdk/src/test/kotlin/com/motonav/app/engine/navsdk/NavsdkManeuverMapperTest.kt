package com.motonav.app.engine.navsdk

import com.google.android.libraries.mapsplatform.turnbyturn.model.Maneuver as NavSdkManeuver
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavInfo
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavState
import com.google.android.libraries.mapsplatform.turnbyturn.model.StepInfo
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B9 驗證：NavSDK Turn-by-Turn NavInfo 與 Maneuver 正確映射，且取得真實 step 前不顯示假轉向卡。
 */
class NavsdkManeuverMapperTest {

    @Test
    fun b9_mapsNavSdkManeuversAccurately_notHardcodedStraight() {
        assertEquals(Maneuver.TURN_LEFT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_LEFT))
        assertEquals(Maneuver.TURN_RIGHT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_RIGHT))
        assertEquals(Maneuver.SLIGHT_LEFT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_SLIGHT_LEFT))
        assertEquals(Maneuver.SLIGHT_RIGHT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_KEEP_RIGHT))
        assertEquals(Maneuver.SHARP_LEFT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_SHARP_LEFT))
        assertEquals(Maneuver.SHARP_RIGHT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_SHARP_RIGHT))
        assertEquals(Maneuver.U_TURN_LEFT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_U_TURN_COUNTERCLOCKWISE))
        assertEquals(Maneuver.U_TURN_RIGHT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.TURN_U_TURN_CLOCKWISE))
        assertEquals(Maneuver.ROUNDABOUT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.ROUNDABOUT_COUNTERCLOCKWISE))
        assertEquals(Maneuver.ROUNDABOUT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.ROUNDABOUT_LEFT_COUNTERCLOCKWISE))
        assertEquals(Maneuver.MERGE, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.MERGE_LEFT))
        assertEquals(Maneuver.FORK_RIGHT, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.FORK_RIGHT))
        assertEquals(Maneuver.DESTINATION, NavsdkManeuverMapper.mapManeuver(NavSdkManeuver.DESTINATION))
    }

    @Test
    fun b9_toGuidanceState_mapsRealStepInfoAndTracksStepChangeTimestamp() {
        val step = StepInfo.builder()
            .setManeuver(NavSdkManeuver.ROUNDABOUT_RIGHT_COUNTERCLOCKWISE)
            .setSimpleRoadName("中正路")
            .setFullRoadName("${DemoLocations.CITY}${DemoLocations.DISTRICT}中正路")
            .setFullInstructionText("於圓環第 2 出口駛出接中正路")
            .setRoundaboutTurnNumber(2)
            .setStepNumber(3)
            .build()

        val navInfo = NavInfo.builder()
            .setNavState(NavState.ENROUTE)
            .setCurrentStep(step)
            .setDistanceToCurrentStepMeters(120)
            .setTimeToCurrentStepSeconds(11)
            .setDistanceToFinalDestinationMeters(2_500)
            .setTimeToFinalDestinationSeconds(240)
            .build()

        val state = NavsdkManeuverMapper.toGuidanceState(
            navInfo = navInfo,
            previousStepNumber = 2,
            previousStepChangedAtMs = 1_000L,
            fallbackDestName = DemoLocations.STATION_NAME,
            nowMs = 50_000L,
        )!!

        assertTrue(state.hasStepInfo)
        assertEquals(Maneuver.ROUNDABOUT, state.maneuver)
        assertEquals(2, state.roundaboutExitNumber)
        assertEquals("中正路", state.roadName)
        assertEquals("於圓環第 2 出口駛出接中正路", state.instruction)
        assertEquals(120, state.distanceToStepM)
        assertEquals(11, state.estimatedTimeToTurnSec)
        assertEquals(2_500, state.remainingDistanceM)
        assertEquals(240, state.remainingTimeSec)
        assertEquals(3, state.stepIndex)
        assertEquals(50_000L, state.stepChangedAtMs)
        assertEquals(GuidanceState.Phase.ENROUTE, state.phase)
    }

    @Test
    fun b9_toGuidanceState_withoutCurrentStepMarksHasStepInfoFalse() {
        val navInfo = NavInfo.builder()
            .setNavState(NavState.ENROUTE)
            .setCurrentStep(null)
            .setDistanceToFinalDestinationMeters(1_500)
            .setTimeToFinalDestinationSeconds(180)
            .build()

        val state = NavsdkManeuverMapper.toGuidanceState(
            navInfo = navInfo,
            previousStepNumber = null,
            previousStepChangedAtMs = 0L,
            fallbackDestName = DemoLocations.STATION_NAME,
            nowMs = 10_000L,
        )!!

        assertFalse("無真實 step 時 hasStepInfo 必為 false，避免顯示假轉向卡", state.hasStepInfo)
        assertNull(state.estimatedTimeToTurnSec)
        assertEquals(1_500, state.remainingDistanceM)
    }
}
