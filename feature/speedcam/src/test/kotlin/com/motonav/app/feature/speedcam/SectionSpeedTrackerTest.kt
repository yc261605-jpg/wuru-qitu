package com.motonav.app.feature.speedcam

import com.motonav.app.core.data.speedcam.CameraCsvParser
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SectionSpeedTrackerTest {

    private val start = GeoPoint(24.632866, 120.85721)

    private fun cam(
        id: Long = 1L,
        address: String = "台13甲線8.3公里至9.5公里",
        point: GeoPoint = start,
        section: Boolean = true,
    ) = SpeedCamera(
        id = id,
        lat = point.lat,
        lng = point.lng,
        gridLat = 0,
        gridLng = 0,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = 0f,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = 60,
        isHighway = false,
        isSectionSpeed = section,
        isRedLightCombo = false,
        city = DemoLocations.CITY,
        district = "造橋鄉",
        address = address,
        deptName = "",
        branchName = "",
        rawDirection = "南向北",
    )

    private fun fix(meters: Double, timeMs: Long, speedKmh: Double) = GeoFix(
        point = GeoMath.destinationPoint(start, 0.0, meters),
        bearingDeg = 0f,
        speedMps = (speedKmh / 3.6).toFloat(),
        accuracyM = 5f,
        timeMs = timeMs,
    )

    /** 以固定時速每秒一筆行駛，回傳過程中所有事件。 */
    private fun drive(
        tracker: SectionSpeedTracker,
        speedKmh: Double,
        seconds: IntRange,
    ): List<SectionSpeedEvent> = seconds.flatMap { s ->
        tracker.onFix(fix(speedKmh / 3.6 * s, s * 1_000L, speedKmh))
    }

    private fun entered(speedKmh: Double = 60.0, camera: SpeedCamera = cam()) =
        SectionSpeedTracker().also { it.onCameraPassed(camera, fix(0.0, 0L, speedKmh)) }

    @Test
    fun enter_reportsLengthAndGrace_andIgnoresNonSectionCamera() {
        val tracker = SectionSpeedTracker()
        assertTrue(tracker.onCameraPassed(cam(section = false), fix(0.0, 0L, 60.0)).isEmpty())
        val event = tracker.onCameraPassed(cam(), fix(0.0, 0L, 60.0)).single() as SectionSpeedEvent.Entered
        assertEquals(1_200, event.state.sectionLengthM)
        assertEquals(72, event.state.minLegalDurationSec)
        assertEquals(72, event.state.graceRemainingSec)
        assertTrue(event.state.isStabilizing)
    }

    @Test
    fun overspeed_isReportedAfterStabilizing_repeatedEvery15s_andCleared() {
        val tracker = entered(78.0)
        val events = drive(tracker, 78.0, 1..4)
        assertTrue("起步 5 秒內不判超速", events.isEmpty())
        val later = drive(tracker, 78.0, 5..30)
        assertEquals(
            listOf(true, false),
            later.filterIsInstance<SectionSpeedEvent.AverageOverspeed>().map { it.playAudio },
        )
        val state = tracker.state!!
        assertEquals(78, state.averageSpeedKmh)
        assertTrue(state.isAverageOverspeed)
        assertEquals(42, state.graceRemainingSec)
        assertTrue(state.recommendedMaxSpeedKmh!! < 60)

        val base = 78.0 / 3.6 * 30
        val slow = (31..70).flatMap { s ->
            tracker.onFix(fix(base + 30.0 / 3.6 * (s - 30), s * 1_000L, 30.0))
        }
        assertTrue(slow.any { it is SectionSpeedEvent.AverageOverspeedCleared })
        assertFalse(tracker.state!!.isAverageOverspeed)
    }

    @Test
    fun reachingFullLength_completes() {
        val tracker = entered()
        val done = drive(tracker, 60.0, 1..80).filterIsInstance<SectionSpeedEvent.Completed>().single()
        assertEquals(60, done.finalAverageSpeedKmh)
        assertNull(tracker.state)
    }

    @Test
    fun tunnelWithoutGps_deadReckonsOnClockTicks_thenCorrects() {
        val tracker = entered()
        drive(tracker, 60.0, 1..10)
        for (s in 11..40) tracker.onClockTick(s * 1_000L)
        val inTunnel = tracker.state!!
        assertTrue(inTunnel.isTunnelEstimated)
        assertEquals(32, inTunnel.graceRemainingSec)
        assertEquals(667.0, inTunnel.traveledDistanceM.toDouble(), 5.0)

        tracker.onFix(fix(650.0, 41_000L, 60.0))
        assertFalse(tracker.state!!.isTunnelEstimated)
        assertEquals(650.0, tracker.state!!.traveledDistanceM.toDouble(), 5.0)
    }

    @Test
    fun pairedEndCamera_completesEarly_andReverseRowDoesNotReenter() {
        val end = cam(id = 2L, address = "台13甲線9.5公里至8.3公里", point = GeoMath.destinationPoint(start, 0.0, 900.0))
        val tracker = entered()
        drive(tracker, 60.0, 1..54)
        val done = tracker.onCameraPassed(end, fix(900.0, 54_000L, 60.0)).single() as SectionSpeedEvent.Completed
        assertEquals(2L, done.endCameraId)

        val another = entered()
        drive(another, 60.0, 1..73)
        assertNull(another.state)
        assertTrue(another.onCameraPassed(end, fix(1_210.0, 74_000L, 60.0)).isEmpty())
    }

    @Test
    fun exits_idleStopped_offCorridor_timeout_andDismiss() {
        val idle = entered()
        val idleEvents = (1..400).flatMap { idle.onFix(fix(0.0, it * 1_000L, 0.0)) }
        assertEquals(
            SectionSpeedEvent.CancelReason.IDLE_STOPPED,
            (idleEvents.single() as SectionSpeedEvent.Cancelled).reason,
        )

        val off = entered()
        val offEvent = off.onFix(
            GeoFix(GeoMath.destinationPoint(start, 90.0, 3_000.0), 90f, 16f, 5f, 200_000L),
        ).single() as SectionSpeedEvent.Cancelled
        assertEquals(SectionSpeedEvent.CancelReason.OFF_CORRIDOR, offEvent.reason)

        val slow = entered(0.0)
        val timeout = slow.onClockTick(901_000L).single() as SectionSpeedEvent.Cancelled
        assertEquals(SectionSpeedEvent.CancelReason.TIMEOUT, timeout.reason)

        val dismissed = entered()
        assertEquals(1, dismissed.cancel(SectionSpeedEvent.CancelReason.USER_DISMISSED).size)
        assertNull(dismissed.state)
    }

    @Test
    fun openEndedSection_tracksAverageWithoutGrace() {
        val tracker = entered(camera = cam(address = "某某路區間測速"))
        drive(tracker, 50.0, 1..20)
        val state = tracker.state!!
        assertNull(state.sectionLengthM)
        assertNull(state.graceRemainingSec)
        assertEquals(50, state.averageSpeedKmh)
    }

    @Test
    fun simulatorDemo_onRealCsv_runsCountdownEnterOverspeedAndComplete() = runTest {
        val cameras = CameraCsvParser.parseBytes(
            File("../../core/data/src/main/assets/speed_cameras_npa_7320.csv").readBytes(),
        ).cameras
        val demo = SpeedCamSimulator.pickSectionDemoCamera(cameras)
        assertNotNull(demo)
        val nearby = cameras.filter { GeoMath.distanceMeters(it.point, demo!!.point) < 5_000.0 }

        val actions = mutableListOf<String>()
        var now = 0L
        val arbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus() = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String): Boolean {
                    actions.add(text)
                    return true
                }

                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
        )
        val engine = CameraMatchEngine()
        val tracker = SectionSpeedTracker()
        val events = mutableListOf<SectionSpeedEvent>()
        for (fix in SpeedCamSimulator.generateFixes(demo!!, SpeedCamSimulator.Scenario.SECTION_SPEED_TIMING, 0L)) {
            now = fix.timeMs
            val evaluation = engine.evaluate(fix, nearby)
            val produced = tracker.onFix(fix).toMutableList()
            evaluation.events.filterIsInstance<AlertEvent.PassedChime>().forEach {
                produced.addAll(tracker.onCameraPassed(it.camera, fix))
            }
            produced.forEach { arbiter.enqueueSectionSpeedEvent(it) }
            evaluation.events.forEach { arbiter.enqueueAlertEvent(it) }
            events.addAll(produced)
            runCurrent()
        }
        println("demo speech=$actions")
        assertEquals(1, events.filterIsInstance<SectionSpeedEvent.Entered>().size)
        assertTrue(events.any { it is SectionSpeedEvent.AverageOverspeed })
        assertEquals(1, events.filterIsInstance<SectionSpeedEvent.Completed>().size)
        assertTrue("四百" in actions)
        assertTrue("區間開始" in actions)
        assertTrue("平均超速" in actions)
        assertEquals(1, actions.count { it == "區間結束" })
    }
}
