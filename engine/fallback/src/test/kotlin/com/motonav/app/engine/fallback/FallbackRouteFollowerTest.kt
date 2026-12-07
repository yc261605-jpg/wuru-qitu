package com.motonav.app.engine.fallback

import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.RouteStep
import com.motonav.app.feature.speedcam.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackRouteFollowerTest {

    @Test
    fun detectsOffRouteAfter3ConsecutiveDeviations_andArrivesNearDestination() {
        val start = GeoPoint(24.6800, 120.8800)
        val end = GeoPoint(24.6865, 120.8800)
        val option = RouteOption(
            id = "r0",
            distanceM = 720,
            durationSec = 120,
            encodedPolyline = "",
            steps = listOf(
                RouteStep(
                    maneuver = Maneuver.STRAIGHT,
                    instruction = "直行中華路",
                    roadName = "中華路",
                    distanceM = 720,
                    startPoint = start,
                    endPoint = end,
                ),
            ),
        )
        // 手動建構 polyline 用 Google 標準點
        val decoded = FallbackRouteFollower.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, decoded.size)

        val follower = FallbackRouteFollower()
        follower.setRoute(option.copy(encodedPolyline = "_p~iF~ps|U_ulLnnqC_mqNvxq`@"), nowMs = 1000L)

        // 偏離路線超過 40m 連續 3 筆（accuracy = 10m <= 25m）
        val offPoint = GeoPoint(24.6800, 120.8900)
        val u1 = follower.onLocation(offPoint, speedMps = 10f, accuracyM = 10f, nowMs = 2000L)
        val u2 = follower.onLocation(offPoint, speedMps = 10f, accuracyM = 10f, nowMs = 3000L)
        val u3 = follower.onLocation(offPoint, speedMps = 10f, accuracyM = 10f, nowMs = 4000L)
        assertNotNull(u1)
        assertFalse(u1!!.shouldReroute)
        assertFalse(u2!!.shouldReroute)
        assertTrue(u3!!.shouldReroute)
        assertEquals(GuidanceState.Phase.REROUTING, u3.guidance.phase)

        // 測試抵達目的地（距終點 <= 30m）
        follower.setRoute(option, nowMs = 5000L)
        val arrived = follower.onLocation(GeoPoint(24.6864, 120.8800), speedMps = 5f, accuracyM = 8f, nowMs = 6000L)
        assertEquals(GuidanceState.Phase.ARRIVED, arrived!!.guidance.phase)
    }

    @Test
    fun b7_stepGuidance_pairsCurrentSegmentRemainingDistanceWithUpcomingNextStepManeuver() {
        val p0 = GeoPoint(24.6800, 120.8800)
        val p1 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 500.0)
        val p2 = GeoMath.destinationPoint(p1, bearingDeg = 90.0, distanceM = 300.0)

        val option = RouteOption(
            id = "b7",
            distanceM = 800,
            durationSec = 90,
            encodedPolyline = encodePolyline(listOf(p0, p1, p2)),
            steps = listOf(
                RouteStep(
                    maneuver = Maneuver.STRAIGHT,
                    instruction = "往北沿中華路直行",
                    roadName = "中華路",
                    distanceM = 500,
                    startPoint = p0,
                    endPoint = p1,
                ),
                RouteStep(
                    maneuver = Maneuver.TURN_RIGHT,
                    instruction = "右轉中正路",
                    roadName = "中正路",
                    distanceM = 300,
                    startPoint = p1,
                    endPoint = p2,
                ),
            ),
        )

        val follower = FallbackRouteFollower()
        follower.setRoute(option, nowMs = 1_000L)

        // 1. 車輛在 steps[0] 上、距轉彎路口 p1 還有 200 m → 必須提前顯示 steps[1] 的右轉提示！
        val onStep0 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 300.0)
        val u0 = follower.onLocation(onStep0, speedMps = 12f, accuracyM = 5f, nowMs = 2_000L)!!
        assertEquals("應顯示即將執行的 steps[1] 右轉，而非當前段起點直行", Maneuver.TURN_RIGHT, u0.guidance.maneuver)
        assertEquals("右轉中正路", u0.guidance.instruction)
        assertTrue("距離應接近 200 m，實際 ${u0.guidance.distanceToStepM}", u0.guidance.distanceToStepM in 185..215)

        // 2. 通過路口 p1 進入最後一段 steps[1] → 應顯示前方抵達目的地
        val onStep1 = GeoMath.destinationPoint(p1, bearingDeg = 90.0, distanceM = 120.0)
        val u1 = follower.onLocation(onStep1, speedMps = 12f, accuracyM = 5f, nowMs = 3_000L)!!
        assertEquals("最後一段應顯示 DESTINATION", Maneuver.DESTINATION, u1.guidance.maneuver)
        assertEquals("前方抵達目的地", u1.guidance.instruction)
        assertTrue("距離應接近 180 m，實際 ${u1.guidance.distanceToStepM}", u1.guidance.distanceToStepM in 165..195)
    }

    @Test
    fun b8_longStraightSegmentMidpoint_doesNotFalseTriggerOffRoute() {
        // 兩個折線頂點相距 500 m（遠大於 80 m），車輛正好開在正中點（距兩端頂點各 250 m，但距線段距離 ≈ 0 m）
        val start = GeoPoint(24.6800, 120.8800)
        val end = GeoMath.destinationPoint(start, bearingDeg = 0.0, distanceM = 500.0)
        val midpoint = GeoMath.destinationPoint(start, bearingDeg = 0.0, distanceM = 250.0)

        val option = RouteOption(
            id = "b8",
            distanceM = 500,
            durationSec = 60,
            encodedPolyline = encodePolyline(listOf(start, end)),
            steps = listOf(
                RouteStep(
                    maneuver = Maneuver.STRAIGHT,
                    instruction = "直行台一線",
                    roadName = "台一線",
                    distanceM = 500,
                    startPoint = start,
                    endPoint = end,
                ),
            ),
        )

        val follower = FallbackRouteFollower()
        follower.setRoute(option, nowMs = 1_000L)

        // 連續 5 筆位於長直線中點，不應誤判偏航
        for (i in 0 until 5) {
            val u = follower.onLocation(midpoint, speedMps = 14f, accuracyM = 5f, nowMs = 2_000L + i * 1_000L)!!
            assertTrue("長直線中點到線段距離應 < 5 m，實際 ${u.lateralDeviationM}", u.lateralDeviationM < 5.0)
            assertFalse("在長直線中點絕不應誤判偏航", u.shouldReroute)
        }
    }

    private fun encodePolyline(points: List<GeoPoint>): String {
        val sb = StringBuilder()
        var lastLat = 0
        var lastLng = 0
        for (pt in points) {
            val lat = kotlin.math.round(pt.lat * 1e5).toInt()
            val lng = kotlin.math.round(pt.lng * 1e5).toInt()
            encodeValue(lat - lastLat, sb)
            encodeValue(lng - lastLng, sb)
            lastLat = lat
            lastLng = lng
        }
        return sb.toString()
    }

    private fun encodeValue(value: Int, sb: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else (value shl 1)
        while (v >= 0x20) {
            sb.append(((0x20 or (v and 0x1f)) + 63).toChar())
            v = v ushr 5
        }
        sb.append((v + 63).toChar())
    }
}
