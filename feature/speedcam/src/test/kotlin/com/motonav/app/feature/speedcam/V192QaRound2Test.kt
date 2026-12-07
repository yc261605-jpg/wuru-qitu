package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** v1.9.2 第二輪 QA：內建測速資料的路名寫法、改道區間、終點通過與區間嗶聲。 */
@OptIn(ExperimentalCoroutinesApi::class)
class V192QaRound2Test {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun east(point: GeoPoint, m: Double) = GeoMath.destinationPoint(point, 90.0, m)
    private fun fix(point: GeoPoint = origin, seconds: Long = 1, kmh: Double = 45.0) =
        GeoFix(point, 0f, (kmh / 3.6).toFloat(), 5f, seconds * 1000)

    private fun camera(point: GeoPoint, address: String = "", id: Long = 1) = SpeedCamera(
        id = id, lat = point.lat, lng = point.lng, gridLat = 0, gridLng = 0,
        directionMode = DirectionMode.SINGLE, primaryBearing = 0f, secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
        city = "", district = "", address = address, deptName = "", branchName = "", rawDirection = "",
    )

    private fun approaches(result: CameraMatchEngine.EvaluationResult) =
        result.events.count { it is AlertEvent.Approach }

    /** 地址取自內建 speed_cameras_npa_7320.csv；測速點在正前方、橫距 0 m、同向。 */
    @Test
    fun bundledDataAddressesOnTheCurrentRoadStillAlertInCruise() {
        val cases = listOf(
            "台2線" to "省道台2線73.7K至79.6K（雙向）",
            "縣道145" to "西螺鎮145縣道12k+600m處(南往北)",
            "台19甲線" to "臺19甲17.2公里與新生南路路口",
            "台29線" to "大坑路台29線86.5K處",
            "台65線" to "中環路2段台65線高架下（新泰路401巷29號對面）",
        )
        val counts = cases.associate { (road, address) ->
            address to approaches(CameraMatchEngine().evaluate(
                fix(), listOf(camera(north(250.0), address)), matchCruiseRoad = true, currentRoadName = road,
            ))
        }
        println("bundled addresses -> approaches: $counts")
        assertEquals(cases.associate { it.second to 1 }, counts)
    }

    @Test
    fun onRouteCameraNamedByRouteNumberAlertsWhileGuidanceUsesTheStreetName() {
        val route = CameraRoadMatcher(listOf(origin, north(700.0)))
        val spans = listOf(CameraRoadMatcher.RoadSpan(0.0, 700.0, "中清路"))
        val result = CameraMatchEngine().evaluate(
            fix(), listOf(camera(north(250.0), "台10線5公里")), route, roadSpans = spans,
        )
        assertEquals("camera 0 m from the route centre line, same direction", 1, approaches(result))
    }

    @Test
    fun sectionSurvivesSameRoadRerouteWhenEndCameraIs20mFromCentreLine() {
        val tracker = SectionSpeedTracker()
        tracker.onCameraPassed(camera(origin, "台13甲線8.3公里至9.5公里").copy(isSectionSpeed = true), fix())
        val original = CameraRoadMatcher(listOf(origin, north(1300.0)))
        val sameRoad = CameraRoadMatcher(listOf(north(100.0), north(1300.0)))
        assertTrue(tracker.routeStillCoversSection(original, sameRoad, north(100.0), east(north(1200.0), 20.0), emptyList()))
    }

    @Test
    fun fixedCameraTenMetersBeforeRouteEndIsPassed() {
        val engine = CameraMatchEngine()
        val route = CameraRoadMatcher(listOf(origin, north(250.0)))
        val target = camera(north(240.0))
        assertEquals(1, approaches(engine.evaluate(fix(), listOf(target), route)))
        val result = engine.evaluate(fix(north(250.0), 2), listOf(target), route)
        assertTrue(result.events.any { it is AlertEvent.PassedChime && it.camera.id == target.id })
    }

    @Test
    fun sectionBeepAlreadyAudibleIsNotRepeatedAfterReroute() = runTest {
        var revision = 0
        var beeps = 0
        val sink = object : SpeechSink {
            override suspend fun playTone(kind: ToneKind, onAudible: () -> Unit): Boolean {
                if (kind == ToneKind.OVERSPEED_BEEP) beeps++
                onAudible()
                kotlinx.coroutines.delay(1000)
                return true
            }
            override suspend fun speakText(text: String, utteranceId: String) = true
            override fun stopImmediate() = Unit
            override fun release() = Unit
        }
        val focus = object : AudioFocusGateway {
            override fun requestNavigationFocus() = true
            override fun abandonNavigationFocus() = Unit
        }
        var now = 1000L
        val arbiter = SpeechArbiter(focus, sink, false, { null }, nowProvider = { now }, scope = this,
            cameraRouteGuard = { val captured = revision; { captured == revision } })
        val tracker = SectionSpeedTracker()
        val section = camera(origin, "台13甲線8.3公里至9.5公里").copy(isSectionSpeed = true, speedLimitKmh = 60)
        tracker.onCameraPassed(section, fix(origin, 1, 78.0))
        var rerouted = false
        var overspeedAfterReroute = 0
        for (second in 1..40) {
            now = (second + 1) * 1000L
            val events = tracker.onFix(fix(north(78.0 / 3.6 * second), second + 1L, 78.0))
            events.forEach(arbiter::enqueueSectionSpeedEvent)
            if (rerouted) overspeedAfterReroute += events.count { it is SectionSpeedEvent.AverageOverspeed }
            testScheduler.runCurrent()
            if (!rerouted && beeps == 1) {
                revision++
                arbiter.cancelStaleRouteCameraAudio()
                rerouted = true
            }
            testScheduler.advanceUntilIdle()
        }
        assertTrue(rerouted)
        assertTrue(overspeedAfterReroute > 0)
        assertEquals(1, beeps)
    }
}
