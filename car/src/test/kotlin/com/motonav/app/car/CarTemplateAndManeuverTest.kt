package com.motonav.app.car

import androidx.car.app.navigation.model.Maneuver as CarManeuver
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android Auto 車機轉向映射合規驗證測試（B3）。
 * 透過 Robolectric 真實執行 Car App Library 1.7.0 內部驗證邏輯，確保所有轉向型別皆不會在車機端閃退。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarTemplateAndManeuverTest {

    @Test
    fun b3_roundaboutWithoutExitNumber_andAllManeuverTypes_buildSafely() {
        // 無出口編號圓環必須安全使用 TYPE_ROUNDABOUT_ENTER_CCW，不可拋 IllegalArgumentException
        val noExit = CarManeuverMapper.toCarManeuver(Maneuver.ROUNDABOUT, roundaboutExitNumber = null)
        assertEquals(CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW, noExit.type)

        // 有出口編號圓環應正確設為 ENTER_AND_EXIT_CCW 並帶出口編號
        val withExit = CarManeuverMapper.toCarManeuver(Maneuver.ROUNDABOUT, roundaboutExitNumber = 2)
        assertEquals(CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, withExit.type)
        assertEquals(2, withExit.roundaboutExitNumber)

        // 遍歷所有 Maneuver 型別建立 CarManeuver 與 RoutingInfo 皆不得閃退
        for (m in Maneuver.entries) {
            val guidance = GuidanceState(
                maneuver = m,
                roadName = "中華路",
                instruction = "沿路行駛",
                distanceToStepM = 180,
                remainingDistanceM = 1_200,
                remainingTimeSec = 150,
                etaEpochMs = 1_700_000_000_000L,
                phase = GuidanceState.Phase.ENROUTE,
            )
            val routing = CarManeuverMapper.toRoutingInfo(guidance)
            assertTrue("RoutingInfo 應包含 currentStep ($m)", routing.currentStep != null)
        }
    }
}
