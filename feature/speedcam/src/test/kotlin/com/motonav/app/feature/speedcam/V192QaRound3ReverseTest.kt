package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.9.2 第三輪 QA 反向測試：「編號道路 vs 街名＝不確定」之後，橫向與平行道路的測速不可誤報。
 * 車輛在「中山路」往北，測速點屬於「台1線」。
 */
class V192QaRound3ReverseTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun beside(m: Double) = GeoMath.destinationPoint(north(250.0), 90.0, m)
    private val fix = GeoFix(origin, 0f, 12.5f, 5f, 1000)
    private val route = CameraRoadMatcher(listOf(origin, north(800.0)))
    private val spans = listOf(CameraRoadMatcher.RoadSpan(0.0, 800.0, "中山路"))

    private fun camera(offsetM: Double, bearing: Float?, address: String = "台1線") = beside(offsetM).let { p ->
        SpeedCamera(
            id = 1, lat = p.lat, lng = p.lng, gridLat = 0, gridLng = 0,
            directionMode = if (bearing == null) DirectionMode.ALL else DirectionMode.SINGLE,
            primaryBearing = bearing, secondaryBearing = null, dirConfidence = DirectionConfidence.HIGH,
            speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
            city = "", district = "", address = address, deptName = "", branchName = "", rawDirection = "",
        )
    }

    private fun navigation(camera: SpeedCamera) = CameraMatchEngine()
        .evaluate(fix, listOf(camera), route, roadSpans = spans).events.count { it is AlertEvent.Approach }

    private fun cruise(camera: SpeedCamera, strict: Boolean = false) = CameraMatchEngine()
        .evaluate(fix, listOf(camera), matchCruiseRoad = true, currentRoadName = "中山路", requireRoadName = strict)
        .events.count { it is AlertEvent.Approach }

    private fun check(label: String, expected: Int, actual: Map<String, Int>) {
        println("$label -> $actual")
        assertEquals(label, actual.mapValues { expected }, actual)
    }

    @Test
    fun navigationCrossingDirectedCameraStaysSilent() = check(
        "nav crossing directed", 0,
        listOf(90f, 270f).flatMap { b -> listOf(8.0, 25.0).map { "$b/$it" to navigation(camera(it, b)) } }.toMap(),
    )

    @Test
    fun navigationCrossingBearinglessCameraAt25mStaysSilent() =
        check("nav crossing bearingless 25m", 0, mapOf("25m" to navigation(camera(25.0, null))))

    // PM 2026-12-08 接受，與 B3 同一取捨：無方向、編號道路 vs 街名無法判斷、離路線 8 m（12 m 內）仍會提醒，記錄現況
    @Test
    fun navigationCrossingBearinglessCameraAt8mAlertsAsAccepted() =
        check("nav crossing bearingless 8m", 1, mapOf("8m" to navigation(camera(8.0, null))))

    @Test
    fun navigationParallelStreetWithDifferentStreetNameStaysSilent() = check(
        "nav parallel street name", 0,
        listOf(20.0, 25.0).associate { "$it" to navigation(camera(it, 0f, "中正路")) },
    )

    @Test
    fun navigationParallelRouteNumberRoadStaysSilent() = check(
        "nav parallel route number", 0,
        listOf(20.0, 25.0).associate { "$it" to navigation(camera(it, 0f)) },
    )

    @Test
    fun cruiseCrossingAndParallelCamerasStaySilent() = check(
        "cruise", 0,
        mapOf(
            "crossing90/8m" to cruise(camera(8.0, 90f)),
            "crossing90/25m" to cruise(camera(25.0, 90f)),
            "bearingless/25m" to cruise(camera(25.0, null)),
            "parallel/20m" to cruise(camera(20.0, 0f)),
            "parallel/25m" to cruise(camera(25.0, 0f)),
        ),
    )

    @Test
    fun strictCruiseAfterFailedRerouteIgnoresRouteNumberCameras() = check(
        "strict", 0,
        mapOf(
            "bearingless/8m" to cruise(camera(8.0, null), strict = true),
            "directed/0m" to cruise(camera(0.0, 0f), strict = true),
        ),
    )
}
