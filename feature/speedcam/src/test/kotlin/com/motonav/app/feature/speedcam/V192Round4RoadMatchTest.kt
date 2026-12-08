package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.*
import com.motonav.app.feature.speedcam.CameraRoadMatcher.RoadMatch
import org.junit.Assert.assertEquals
import org.junit.Test

/** v1.9.2 第四輪：編號道路 vs 街名的橫距（N2；第五輪 m2 由 15 m 放寬為 18 m）、同段地址的編號道路算同一條路（Minor）。 */
class V192Round4RoadMatchTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun east(point: GeoPoint, m: Double) = GeoMath.destinationPoint(point, 90.0, m)
    private val fix = GeoFix(origin, 0f, 12.5f, 5f, 1000)
    private val route = CameraRoadMatcher(listOf(origin, north(800.0)))

    private fun camera(lateralM: Double, address: String, bearing: Float?) = east(north(250.0), lateralM).let { p ->
        SpeedCamera(
            id = 1, lat = p.lat, lng = p.lng, gridLat = 0, gridLng = 0,
            directionMode = if (bearing == null) DirectionMode.ALL else DirectionMode.SINGLE,
            primaryBearing = bearing, secondaryBearing = null, dirConfidence = DirectionConfidence.HIGH,
            speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
            city = "", district = "", address = address, deptName = "", branchName = "", rawDirection = "",
        )
    }

    private fun count(road: String, address: String, lateralM: Double, bearing: Float? = 0f) = CameraMatchEngine()
        .evaluate(fix, listOf(camera(lateralM, address, bearing)), route, roadSpans = listOf(CameraRoadMatcher.RoadSpan(0.0, 800.0, road)))
        .events.count { it is AlertEvent.Approach }

    @Test
    fun routeNumberInSameAddressPartIsSameRoad() {
        assertEquals(RoadMatch.SAME, CameraRoadMatcher.roadMatch("大坑路台29線86.5K處", "台29線"))
        assertEquals(RoadMatch.SAME, CameraRoadMatcher.roadMatch("中環路2段台65線高架下", "台65線"))
        assertEquals(RoadMatch.SAME, CameraRoadMatcher.roadMatch("大坑路台29線86.5K處", "大坑路"))
    }

    @Test
    fun onlyNamesAfterJunctionWordsAreJunction() {
        assertEquals(RoadMatch.JUNCTION, CameraRoadMatcher.roadMatch("中正路與台1線口", "台1線"))
        assertEquals(RoadMatch.JUNCTION, CameraRoadMatcher.roadMatch("中正路台1線口", "台1線"))
        assertEquals(RoadMatch.JUNCTION, CameraRoadMatcher.roadMatch("中正路與中山路口", "中山路"))
        assertEquals(RoadMatch.JUNCTION, CameraRoadMatcher.roadMatch("中正路中山路口", "中山路"))
        assertEquals(RoadMatch.SAME, CameraRoadMatcher.roadMatch("中正路與中山路口", "中正路"))
    }

    @Test
    fun routeNumberAgainstStreetIsItsOwnUncertainKind() {
        assertEquals(RoadMatch.ROUTE_VS_STREET, CameraRoadMatcher.roadMatch("台1線", "中山路"))
        assertEquals(RoadMatch.ROUTE_VS_STREET, CameraRoadMatcher.roadMatch("中清路", "台10線"))
        assertEquals(RoadMatch.UNCERTAIN, CameraRoadMatcher.roadMatch("中山路一段", "中山路二段"))
        assertEquals(RoadMatch.UNCERTAIN, CameraRoadMatcher.roadMatch("市道136", "縣道136"))
        assertEquals(RoadMatch.DIFFERENT, CameraRoadMatcher.roadMatch("中正路", "中山路"))
        assertEquals(null, CameraRoadMatcher.sameRoad("台1線", "中山路"))
    }

    @Test
    fun directedRouteVsStreetCameraNeedsEighteenMetres() {
        assertEquals("20 m", 0, count("中山路", "台1線", 20.0))
        assertEquals("25 m", 0, count("中山路", "台1線", 25.0))
        assertEquals("15 m", 1, count("中山路", "台1線", 14.5))
        assertEquals("8 m", 1, count("中山路", "台1線", 8.0))
        // B3：中清路 vs 台10線，測速點在路中央仍要提醒
        assertEquals("B3 0 m", 1, count("台10線", "中清路", 0.0))
        // 第五輪 m2：B3 中清路 vs 台10線，測速點離路線 12 m、18 m 都要提醒
        assertEquals("B3 12 m", 1, count("台10線", "中清路", 12.0))
        assertEquals("B3 18 m", 1, count("台10線", "中清路", 18.0))
        assertEquals("18 m", 1, count("中山路", "台1線", 18.0))
        // 同路名不同段（一般不確定）維持 30 m
        assertEquals("section uncertain 25 m", 1, count("中山路二段", "中山路一段100號", 25.0))
        // 反方向仍不提醒
        assertEquals("opposite 8 m", 0, count("中山路", "台1線", 8.0, bearing = 180f))
    }

    @Test
    fun bearinglessCameraWithRouteNumberInAddressUsesSameRoadOffset() {
        assertEquals("same road 20 m", 1, count("台29線", "大坑路台29線86.5K處", 20.0, bearing = null))
        assertEquals("junction 20 m", 0, count("台1線", "中正路與台1線口", 20.0, bearing = null))
        assertEquals("junction 8 m", 1, count("台1線", "中正路與台1線口", 8.0, bearing = null))
    }
}
