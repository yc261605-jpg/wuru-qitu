package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class V192SpeedCameraBoundaryTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun east(point: GeoPoint, m: Double) = GeoMath.destinationPoint(point, 90.0, m)
    private val straight = CameraRoadMatcher(listOf(origin, north(700.0)))
    private fun fix(point: GeoPoint = origin, seconds: Long = 1, kmh: Double = 45.0) =
        GeoFix(point, 0f, (kmh / 3.6).toFloat(), 5f, seconds * 1000)

    private fun camera(point: GeoPoint, id: Long = 1, bearing: Float? = 0f) = SpeedCamera(
        id = id, lat = point.lat, lng = point.lng, gridLat = 0, gridLng = 0,
        directionMode = if (bearing == null) DirectionMode.ALL else DirectionMode.SINGLE,
        primaryBearing = bearing, secondaryBearing = null,
        dirConfidence = if (bearing == null) DirectionConfidence.LOW else DirectionConfidence.HIGH,
        speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
        city = "", district = "", address = "", deptName = "", branchName = "", rawDirection = "",
    )

    private fun approaches(result: CameraMatchEngine.EvaluationResult) =
        result.events.count { it is AlertEvent.Approach }

    @Test
    fun wideRoadRecordsSameDirectionOffsets() {
        val counts = (listOf(0, 15, 20, 25)).associateWith { offset ->
            val point = east(north(250.0), offset.toDouble())
            assertEquals(offset.toDouble(), straight.project(point)!!.offsetM, 0.1)
            approaches(CameraMatchEngine().evaluate(fix(), listOf(camera(point)), straight))
        }
        println("wide road offset m -> approach count: $counts")
        assertTrue(counts.values.all { it == 1 })
    }

    @Test
    fun taiwanBoulevardSlowLaneMatchesAt22Meters() {
        val point = GeoPoint(24.182938, 120.60272)
        val center = GeoMath.destinationPoint(point, 0.0, 22.3)
        val west = GeoMath.destinationPoint(center, 270.0, 230.0)
        val east = GeoMath.destinationPoint(center, 90.0, 270.0)
        val route = CameraRoadMatcher(listOf(west, center, east))
        val camera = camera(point, bearing = 90f).copy(address = "西屯區臺灣大道四段近東大路一段(側門慢車道)")
        assertEquals(22.3, route.project(point)!!.offsetM, 0.15)
        assertEquals("台灣大道四段", CameraRoadMatcher.roadName(camera.address))
        assertEquals(1, approaches(CameraMatchEngine().evaluate(fix(west).copy(bearingDeg = 90f), listOf(camera), route)))
    }

    @Test
    fun navigationCrossStreetWithAndWithoutBearing() {
        val counts = listOf(90f, null).map { bearing ->
            val camera = camera(east(north(250.0), 8.0), bearing = bearing).copy(address = "中正路")
            val roads = listOf(CameraRoadMatcher.RoadSpan(0.0, 700.0, "中山路"))
            approaches(CameraMatchEngine().evaluate(fix(), listOf(camera), straight, roadSpans = roads))
        }
        assertEquals("cross street 8 m east, bearing 90/null", listOf(0, 0), counts)
    }

    @Test
    fun cameraOnSparseBend() {
        val corner = north(180.0)
        val route = CameraRoadMatcher(listOf(origin, corner, east(corner, 450.0)))
        val camera = camera(east(corner, 120.0), bearing = 90f)
        val result = CameraMatchEngine().evaluate(fix(), listOf(camera), route)
        println("sparse bend distance along route: ${route.project(camera.point)!!.distanceAlongM}; approaches: ${approaches(result)}")
        assertEquals(1, approaches(result))
        assertEquals(camera.id, result.activeAlert?.camera?.id)

        // Model a smooth bend whose midpoint is absent from the sparse polyline.
        val sparse = CameraRoadMatcher(listOf(origin, north(500.0)))
        val midpoint = east(north(250.0), 20.0)
        val midpointResult = CameraMatchEngine().evaluate(fix(), listOf(camera(midpoint)), sparse)
        assertEquals("bend midpoint 20 m from the 500 m chord", 1, approaches(midpointResult))
    }

    @Test
    fun rerouteKeepsCountdownThenClearsRemovedCamera() {
        val camera = camera(north(250.0))
        val engine = CameraMatchEngine()
        val first = engine.evaluate(fix(), listOf(camera), straight)
        assertEquals(1, approaches(first))
        val nextPoint = north(35.0)
        val retained = CameraRoadMatcher(listOf(nextPoint, north(350.0), east(north(350.0), 400.0)))
        assertTrue(engine.retainRouteCameras(retained, nextPoint).isEmpty())
        val next = engine.evaluate(fix(nextPoint, 2), listOf(camera), retained)
        assertEquals(camera.id, next.activeAlert?.camera?.id)
        assertEquals(0, approaches(next))
        assertTrue(next.activeAlert!!.distanceM < first.activeAlert!!.distanceM)
        val removed = CameraRoadMatcher(listOf(nextPoint, east(nextPoint, 700.0)))
        val cleared = engine.retainRouteCameras(removed, nextPoint).filterIsInstance<AlertEvent.Cleared>()
        assertEquals(listOf(camera.id), cleared.map { it.cameraId })
        assertNull(engine.evaluate(fix(nextPoint, 3), listOf(camera), removed).activeAlert)
        println("reroute: approaches 1/0; distance ${first.activeAlert.distanceM} -> ${next.activeAlert.distanceM} m; cleared IDs ${cleared.map { it.cameraId }}")
    }

    @Test
    fun speedOscillationAndNextCameraEachPlayOnce() = runTest {
        val engine = CameraMatchEngine()
        val tones = RecordingTones()
        var now = 0L
        val arbiter = SpeechArbiter(nullFocus, tones, false, { null }, nowProvider = { now }, scope = this)
        val cameras = listOf(camera(north(250.0)), camera(north(950.0), id = 2))
        val bursts = listOf(72.0, 72.0, 36.0, 36.0, 72.0, 72.0, 36.0, 36.0, 72.0, 72.0)
        val counts = listOf(0.0, 700.0).map { start ->
            if (start > 0) {
                for (meters in listOf(170.0, 205.0, 240.0, 265.0, 295.0, 330.0)) {
                    now += 1000
                    val result = engine.evaluate(fix(north(meters), now / 1000), cameras)
                    result.events.forEach(arbiter::enqueueAlertEvent)
                    testScheduler.advanceUntilIdle()
                }
            }
            val before = tones.overspeed
            val events = bursts.flatMapIndexed { index, speed ->
                now += 1000
                val result = engine.evaluate(fix(north(start + index * 15.0), now / 1000, speed), cameras)
                result.events.forEach(arbiter::enqueueAlertEvent)
                testScheduler.advanceUntilIdle()
                result.events
            }
            assertEquals(3, events.count { it is AlertEvent.Overspeed })
            tones.overspeed - before
        }
        println("fixed camera audio calls: $counts")
        assertEquals(listOf(1, 1), counts)
    }

    @Test
    fun successiveSectionsEachPlayOnce() = runTest {
        val tracker = SectionSpeedTracker()
        val tones = RecordingTones()
        var now = 0L
        val arbiter = SpeechArbiter(nullFocus, tones, false, { null }, nowProvider = { now }, scope = this)
        val counts = listOf(0.0, 1500.0).mapIndexed { index, start ->
            val before = tones.overspeed
            val section = camera(north(start), id = index + 1L).copy(
                isSectionSpeed = true, speedLimitKmh = 60,
                address = if (index == 0) {
                    "\u53f013\u7532\u7dda8.3\u516c\u91cc\u81f39.5\u516c\u91cc"
                } else {
                    "\u53f013\u7532\u7dda9.8\u516c\u91cc\u81f311\u516c\u91cc"
                },
            )
            now = (index * 80L + 1) * 1000
            val entry = tracker.onCameraPassed(section, fix(north(start), now / 1000, 78.0))
            assertEquals(1, entry.filterIsInstance<SectionSpeedEvent.Entered>().size)
            entry.forEach(arbiter::enqueueSectionSpeedEvent)
            testScheduler.advanceUntilIdle()
            val events = (1..60).flatMap { second ->
                now += 1000
                val tick = tracker.onFix(fix(north(start + 78.0 / 3.6 * second), now / 1000, 78.0))
                tick.forEach(arbiter::enqueueSectionSpeedEvent)
                testScheduler.advanceUntilIdle()
                tick
            }
            assertEquals(1, events.filterIsInstance<SectionSpeedEvent.Completed>().size)
            assertTrue(events.filterIsInstance<SectionSpeedEvent.AverageOverspeed>().size > 1)
            tones.overspeed - before
        }
        println("section audio calls: $counts")
        assertEquals(listOf(1, 1), counts)
    }

    @Test
    fun cruiseRejectsCrossStreetAndAcceptsSameRoad() {
        val cases = listOf(
            camera(north(250.0), bearing = 90f),
            camera(east(north(250.0), 25.0), bearing = null),
            camera(east(north(250.0), 8.0), bearing = null).copy(address = "中正路"),
            camera(north(250.0)),
        )
        val counts = cases.map { camera ->
            approaches(CameraMatchEngine().evaluate(fix(), listOf(camera), matchCruiseRoad = true, currentRoadName = "中山路"))
        }
        println("cruise approach counts: $counts")
        assertEquals(listOf(0, 0, 0, 1), counts)
    }

    @Test
    fun cruiseSameRoadAtBendDoesNotNeedTwelveMeterHeadingLine() {
        val camera = camera(east(north(285.0), 45.0), bearing = null).copy(address = "台灣大道四段")
        val result = CameraMatchEngine().evaluate(
            fix(), listOf(camera), matchCruiseRoad = true, currentRoadName = "臺灣大道四段",
        )
        assertEquals(1, approaches(result))
    }

    @Test
    fun pendingRoutePausesAlertsAndResumesWithoutInitialAnnouncement() {
        val camera = camera(north(250.0))
        val engine = CameraMatchEngine()
        assertEquals(1, approaches(engine.evaluate(fix(), listOf(camera), straight)))
        val pending = engine.evaluate(fix(north(80.0), 2), listOf(camera), straight, routeUpdating = true)
        assertTrue(pending.events.isEmpty())
        assertNull(pending.activeAlert)
        val resumed = engine.evaluate(fix(north(85.0), 3), listOf(camera), straight)
        assertNotNull(resumed.activeAlert)
        assertFalse(resumed.events.filterIsInstance<AlertEvent.Approach>().any { it.isInitialApproach })
    }

    @Test
    fun rerouteMustCoverSectionRoadAndEndpoint() {
        val tracker = SectionSpeedTracker()
        tracker.onCameraPassed(
            camera(origin).copy(isSectionSpeed = true, address = "台13甲線8.3公里至9.5公里"),
            fix(),
        )
        val finish = north(1200.0)
        val original = CameraRoadMatcher(listOf(origin, north(1300.0)))
        val shared = CameraRoadMatcher(listOf(north(100.0), north(1300.0)))
        val exit = CameraRoadMatcher(listOf(north(100.0), north(500.0), east(north(500.0), 800.0)))
        val wrongRoad = listOf(CameraRoadMatcher.RoadSpan(0.0, 1300.0, "中正路"))
        assertTrue(tracker.routeStillCoversSection(original, shared, north(100.0), finish, emptyList()))
        assertFalse(tracker.routeStillCoversSection(original, exit, north(100.0), finish, emptyList()))
        assertFalse(tracker.routeStillCoversSection(original, shared, north(100.0), finish, wrongRoad))
    }

    @Test
    fun switchbackDoesNotPassCameraUntilVehicleProgressCrossesIt() {
        val bend = north(200.0)
        val finalLeg = east(bend, 35.0)
        val nearCamera = east(origin, 35.0)
        val route = CameraRoadMatcher(listOf(origin, bend, finalLeg, nearCamera, GeoMath.destinationPoint(nearCamera, 180.0, 100.0)))
        val camera = camera(nearCamera, bearing = 180f)
        val engine = CameraMatchEngine()
        val first = engine.evaluate(fix(), listOf(camera), route)
        assertTrue(first.activeAlert!!.distanceM > 400)
        val beforeTurn = engine.evaluate(fix(north(65.0), 2), listOf(camera), route)
        assertTrue(beforeTurn.events.none { it is AlertEvent.PassedChime })
        val past = GeoMath.destinationPoint(nearCamera, 180.0, 25.0)
        assertTrue(engine.evaluate(fix(past, 3), listOf(camera), route).events.any { it is AlertEvent.PassedChime })
    }

    @Test
    fun failedFocusRetriesOverspeedAndRouteChangeDiscardsQueuedAudio() = runTest {
        var focus = false
        var route = 0
        val focusGate = object : AudioFocusGateway {
            override fun requestNavigationFocus() = focus
            override fun abandonNavigationFocus() = Unit
        }
        val tones = RecordingTones()
        val arbiter = SpeechArbiter(focusGate, tones, false, { null }, nowProvider = { testScheduler.currentTime },
            scope = this, cameraRouteGuard = { val version = route; { version == route } })
        val camera = camera(north(100.0))
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(camera, 100, 70, 50))
        testScheduler.advanceUntilIdle()
        assertEquals(0, tones.overspeed)
        focus = true
        arbiter.enqueueAlertEvent(AlertEvent.OverspeedPulse(camera, 85, 70, 50))
        route++
        testScheduler.advanceUntilIdle()
        assertEquals(0, tones.overspeed)
        repeat(2) {
            arbiter.enqueueAlertEvent(AlertEvent.OverspeedPulse(camera, 65, 70, 50))
            testScheduler.advanceUntilIdle()
        }
        assertEquals(1, tones.overspeed)
    }

    private val nullFocus = object : AudioFocusGateway {
        override fun requestNavigationFocus() = true
        override fun abandonNavigationFocus() = Unit
    }

    private class RecordingTones : SpeechSink {
        var overspeed = 0
        override suspend fun speakText(text: String, utteranceId: String) = true
        override suspend fun playTone(kind: ToneKind): Boolean {
            if (kind == ToneKind.OVERSPEED_BEEP) overspeed++
            return true
        }
        override fun stopImmediate() = Unit
        override fun release() = Unit
    }
}
