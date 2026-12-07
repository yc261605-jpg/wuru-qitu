package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.*
import org.junit.Assert.*
import org.junit.Test

/** v1.9.2 審查修正 A、B、C（巡航備援）、D 的單元測試。 */
class V192ReviewFixesTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun east(point: GeoPoint, m: Double) = GeoMath.destinationPoint(point, 90.0, m)
    private fun fix(point: GeoPoint = origin, seconds: Long = 1, kmh: Double = 45.0) =
        GeoFix(point, 0f, (kmh / 3.6).toFloat(), 5f, seconds * 1000)

    private fun camera(point: GeoPoint, address: String = "", bearing: Float? = 0f) = SpeedCamera(
        id = 1, lat = point.lat, lng = point.lng, gridLat = 0, gridLng = 0,
        directionMode = if (bearing == null) DirectionMode.ALL else DirectionMode.SINGLE,
        primaryBearing = bearing, secondaryBearing = null,
        dirConfidence = if (bearing == null) DirectionConfidence.LOW else DirectionConfidence.HIGH,
        speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
        city = "", district = "", address = address, deptName = "", branchName = "", rawDirection = "",
    )

    private fun approaches(result: CameraMatchEngine.EvaluationResult) =
        result.events.count { it is AlertEvent.Approach }

    // ---- A：路名確定性 ----

    @Test
    fun reviewA_routeNumberAgainstStreetNameIsUncertain() {
        assertNull(CameraRoadMatcher.sameRoad("台1線", "中山路"))
        assertNull(CameraRoadMatcher.sameRoad("中清路", "台10線"))
    }

    @Test
    fun reviewA_sameRoadDifferentSectionIsUncertain() {
        assertNull(CameraRoadMatcher.sameRoad("中山路一段", "中山路二段"))
        assertEquals(true, CameraRoadMatcher.sameRoad("中山路一段", "中山路"))
        assertEquals(false, CameraRoadMatcher.sameRoad("中山路一段", "中正路一段"))
    }

    @Test
    fun reviewA_laneMouthAddressIsNotADifferentRoad() {
        assertEquals(true, CameraRoadMatcher.sameRoad("文化路一段188巷口", "文化路一段"))
        assertEquals(false, CameraRoadMatcher.sameRoad("文化路一段188巷6號", "文化路一段"))
    }

    @Test
    fun reviewA_cityRoadAgainstCountyRoadWithSameNumberIsUncertain() {
        assertNull(CameraRoadMatcher.sameRoad("市道136", "縣道136"))
        assertEquals(false, CameraRoadMatcher.sameRoad("市道136", "縣道137"))
    }

    @Test
    fun reviewA_prefixesAreStrippedBeforeParsing() {
        assertEquals(true, CameraRoadMatcher.sameRoad("省道台1線", "台1線"))
        assertEquals(true, CameraRoadMatcher.sameRoad("快速道路台64線", "台64線"))
        assertEquals(true, CameraRoadMatcher.sameRoad("東西向快速公路台61線", "61線"))
    }

    @Test
    fun reviewA_mileageSuffixesAndEmbeddedRouteNumbersAreParsed() {
        assertEquals(true, CameraRoadMatcher.sameRoad("省道台2線73.7K至79.6K（雙向）", "台2線"))
        assertEquals(true, CameraRoadMatcher.sameRoad("臺19甲17.2公里與新生南路路口", "台19甲線"))
        assertEquals(false, CameraRoadMatcher.sameRoad("台19甲線", "台19線"))
        assertEquals(true, CameraRoadMatcher.sameRoad("大坑路台29線86.5K處", "台29線"))
        assertEquals(true, CameraRoadMatcher.sameRoad("中環路2段台65線高架下", "台65線"))
    }

    @Test
    fun reviewA_reversedCountyRoadOrderMatches() {
        assertEquals(true, CameraRoadMatcher.sameRoad("縣道145", "145縣道"))
        assertEquals(true, CameraRoadMatcher.sameRoad("西螺鎮145縣道12k+600m處(南往北)", "縣道145"))
    }

    @Test
    fun reviewA_uncertainRoadNameNeverExcludesAnOnRouteCamera() {
        val route = CameraRoadMatcher(listOf(origin, north(700.0)))
        val spans = listOf(CameraRoadMatcher.RoadSpan(0.0, 700.0, "中山路二段"))
        val result = CameraMatchEngine().evaluate(
            fix(), listOf(camera(north(250.0), "中山路一段100號")), route, roadSpans = spans,
        )
        assertEquals(1, approaches(result))
    }

    // ---- B：SDK 路名優先，反查路名只用在目前位置 ±80 m ----

    @Test
    fun reviewB_sdkRoadNameWinsOverLookupName() {
        val sdk = listOf(CameraRoadMatcher.RoadSpan(0.0, 500.0, "中清路"))
        val roads = CameraRoadMatcher.withLookupRoad(sdk, 100.0, "台10線")
        assertEquals("中清路", CameraRoadMatcher.roadAt(roads, 100.0))
    }

    @Test
    fun reviewB_lookupNameOnlyCoversEightyMetresAroundTheVehicle() {
        val sdk = listOf(CameraRoadMatcher.RoadSpan(400.0, 900.0, "中山路"))
        val roads = CameraRoadMatcher.withLookupRoad(sdk, 100.0, "中正路")
        assertEquals("中正路", CameraRoadMatcher.roadAt(roads, 20.0))
        assertEquals("中正路", CameraRoadMatcher.roadAt(roads, 180.0))
        assertNull(CameraRoadMatcher.roadAt(roads, 181.0))
        assertNull(CameraRoadMatcher.roadAt(roads, 300.0))
        assertEquals("中山路", CameraRoadMatcher.roadAt(roads, 500.0))
        assertEquals(listOf(CameraRoadMatcher.RoadSpan(0.0, 130.0, "中正路")),
            CameraRoadMatcher.withLookupRoad(emptyList(), 50.0, "中正路"))
        assertSame(sdk, CameraRoadMatcher.withLookupRoad(sdk, 100.0, null))
    }

    @Test
    fun reviewB_lookupNameFarBehindDoesNotExcludeCameraAhead() {
        val route = CameraRoadMatcher(listOf(origin, north(700.0)))
        // 反查到的「中正路」只覆蓋 0–80 m；250 m 處的「中山路」測速點不受影響。
        val spans = CameraRoadMatcher.withLookupRoad(emptyList(), 0.0, "中正路")
        val result = CameraMatchEngine().evaluate(
            fix(), listOf(camera(north(250.0), "中山路100號", bearing = null)), route, roadSpans = spans,
        )
        assertEquals(1, approaches(result))
    }

    // ---- C：改道失敗暫停期間的巡航備援（路名必須確定相同） ----

    @Test
    fun reviewC_strictCruiseNeedsAPositiveRoadNameMatch() {
        val ahead = camera(north(250.0), "中山路100號")
        fun count(road: String?, strict: Boolean) = approaches(CameraMatchEngine().evaluate(
            fix(), listOf(ahead), matchCruiseRoad = true, currentRoadName = road, requireRoadName = strict,
        ))
        assertEquals(1, count("中山路", strict = true))
        assertEquals(0, count(null, strict = true))
        assertEquals(0, count("台1線", strict = true))
        assertEquals(0, count("中正路", strict = true))
        assertEquals("non-strict cruise keeps its geometry fallback", 1, count(null, strict = false))
    }

    @Test
    fun reviewC_strictCruiseStillChecksDirection() {
        val opposite = camera(north(250.0), "中山路100號", bearing = 180f)
        val result = CameraMatchEngine().evaluate(
            fix(), listOf(opposite), matchCruiseRoad = true, currentRoadName = "中山路", requireRoadName = true,
        )
        assertEquals(0, approaches(result))
    }

    // ---- D：無方向、只靠路口地址比對到的測速點維持 12 m 橫距 ----

    @Test
    fun reviewD_bearinglessJunctionOnlyMatchKeepsTwelveMetres() {
        val route = CameraRoadMatcher(listOf(origin, north(700.0)))
        val spans = listOf(CameraRoadMatcher.RoadSpan(0.0, 700.0, "中山路"))
        fun count(address: String, lateralM: Double) = approaches(CameraMatchEngine().evaluate(
            fix(), listOf(camera(east(north(250.0), lateralM), address, bearing = null)), route, roadSpans = spans,
        ))
        assertEquals("junction-only, 20 m", 0, count("中正路與中山路口", 20.0))
        assertEquals("junction-only, 8 m", 1, count("中正路與中山路口", 8.0))
        assertEquals("primary road name, 20 m", 1, count("中山路100號", 20.0))
        assertEquals("uncertain name, 20 m", 0, count("台1線5公里", 20.0))
        assertEquals("uncertain name, 8 m", 1, count("台1線5公里", 8.0))
        assertEquals("different road, 8 m", 0, count("中正路100號", 8.0))
    }
}
