package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M3-T1：每 100 公尺語音倒數與通過後語音。 */
class CountdownAndPassedSpeechTest {

    private class Sink : SpeechSink {
        val actions = mutableListOf<String>()
        override suspend fun speakText(text: String, utteranceId: String): Boolean {
            actions.add("SPEAK:$text")
            return true
        }

        override suspend fun playTone(kind: ToneKind): Boolean {
            actions.add("TONE:$kind")
            return true
        }

        override fun stopImmediate() = Unit
        override fun release() = Unit
    }

    private class Focus : AudioFocusGateway {
        var requests = 0
        override fun requestNavigationFocus(): Boolean {
            requests++
            return true
        }

        override fun abandonNavigationFocus() = Unit
    }

    private val sink = Sink()
    private val focus = Focus()
    private var prefs = SpeedCamAlertPreferences()
    private var guidance: GuidanceState? = null

    private fun TestScope.arbiter() = SpeechArbiter(
        audioFocusGateway = focus,
        speechSink = sink,
        navSdkSpeaksGuidance = true,
        guidanceProvider = { guidance },
        nowProvider = { 10_000L + testScheduler.currentTime },
        scope = this,
        preferencesProvider = { prefs },
    )

    private val camPoint = DemoLocations.STATION_POINT

    private fun cam(id: Long = 1L) = SpeedCamera(
        id = id,
        lat = camPoint.lat,
        lng = camPoint.lng,
        gridLat = 2742,
        gridLng = 12334,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = 0f,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = 60,
        isHighway = false,
        isSectionSpeed = false,
        isRedLightCombo = false,
        city = DemoLocations.CITY,
        district = DemoLocations.DISTRICT,
        address = "中華路測試段",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    private fun progress(bucket: Int, id: Long = 1L) =
        AlertEvent.ApproachingProgress(cam(id), bucket - 5, bucket, 50, false)

    private fun driveThrough(arbiter: SpeechArbiter, scope: TestScope) {
        val engine = CameraMatchEngine()
        var fromCamera = -620.0
        var t = 1_000L
        while (fromCamera <= 120.0) {
            val point = if (fromCamera < 0) {
                GeoMath.destinationPoint(camPoint, 180.0, -fromCamera)
            } else {
                GeoMath.destinationPoint(camPoint, 0.0, fromCamera)
            }
            engine.evaluate(GeoFix(point, 0f, 14f, 5f, t), listOf(cam()))
                .events.forEach { arbiter.enqueueAlertEvent(it) }
            scope.advanceTimeBy(1_000L)
            scope.runCurrent()
            fromCamera += 14.0
            t += 1_000L
        }
    }

    @Test
    fun fullDrive_speaksFullIntroThenEveryHundredMetersThenPassed() = runTest {
        driveThrough(arbiter(), this)
        assertEquals(
            listOf(
                "TONE:APPROACH_CHIME",
                "SPEAK:測速 60",
                "SPEAK:四百",
                "SPEAK:三百",
                "SPEAK:兩百",
                "SPEAK:一百",
                "TONE:PASSED_CHIME",
                "SPEAK:通過",
            ),
            sink.actions,
        )
    }

    @Test
    fun countdownDisabled_keepsTwoStageBehaviour() = runTest {
        prefs = SpeedCamAlertPreferences(countdownVoiceEnabled = false)
        driveThrough(arbiter(), this)
        val spoken = sink.actions.filter { it.startsWith("SPEAK:") }
        assertEquals(3, spoken.size)
        assertEquals("SPEAK:測速 60", spoken[1])
        assertEquals("SPEAK:通過", spoken[2])
    }

    @Test
    fun directEntryAt300m_speaksShortApproach() = runTest {
        val event = CameraMatchEngine().evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 290.0), 0f, 14f, 5f, 1_000L),
            listOf(cam()),
        ).events.filterIsInstance<AlertEvent.Approach>().single()
        assertTrue(event.isInitialApproach)
        arbiter().enqueueAlertEvent(event)
        runCurrent()
        assertEquals("SPEAK:測速 60", sink.actions.last())
    }

    @Test
    fun fiftyMetersIsSilent_andOverspeedOnlyHasNoCountdown() = runTest {
        val arbiter = arbiter()
        arbiter.enqueueAlertEvent(progress(50))
        runCurrent()
        prefs = SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.OVERSPEED_ONLY)
        arbiter.enqueueAlertEvent(progress(300))
        runCurrent()
        assertTrue(sink.actions.isEmpty())
    }

    @Test
    fun deferredCountdowns_coalesceToLatestAndExpireWhenStale() = runTest {
        val arbiter = arbiter()
        guidance = turnImminent()
        arbiter.enqueueAlertEvent(progress(400))
        runCurrent()
        arbiter.enqueueAlertEvent(progress(300))
        runCurrent()
        guidance = null
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(listOf("SPEAK:三百"), sink.actions)

        sink.actions.clear()
        guidance = turnImminent()
        arbiter.enqueueAlertEvent(progress(100))
        advanceTimeBy(3_000L)
        guidance = null
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue("超過 2.2 秒的倒數應丟棄", sink.actions.isEmpty())
    }

    @Test
    fun passed_playsInSingleFocus_andRespectsBothSwitches() = runTest {
        val arbiter = arbiter()
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam()))
        runCurrent()
        assertEquals(listOf("TONE:PASSED_CHIME", "SPEAK:通過"), sink.actions)
        assertEquals(1, focus.requests)

        sink.actions.clear()
        prefs = SpeedCamAlertPreferences(passedChimeEnabled = false)
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam()))
        runCurrent()
        assertEquals(listOf("SPEAK:通過"), sink.actions)

        sink.actions.clear()
        prefs = SpeedCamAlertPreferences(passedVoiceEnabled = false)
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam()))
        runCurrent()
        assertEquals(listOf("TONE:PASSED_CHIME"), sink.actions)
    }

    @Test
    fun passed_removesQueuedCountdownOfSameCamera() = runTest {
        val arbiter = arbiter()
        guidance = turnImminent()
        arbiter.enqueueAlertEvent(progress(100))
        runCurrent()
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam()))
        runCurrent()
        guidance = null
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(listOf("TONE:PASSED_CHIME", "SPEAK:通過"), sink.actions)
    }

    private fun turnImminent() = GuidanceState(
        maneuver = com.motonav.app.core.model.Maneuver.TURN_LEFT,
        roadName = "中華路",
        distanceToStepM = 40,
        remainingDistanceM = 800,
        remainingTimeSec = 90,
        etaEpochMs = 120_000L,
        phase = GuidanceState.Phase.ENROUTE,
        stepIndex = 1,
        stepChangedAtMs = 1_000L,
        estimatedTimeToTurnSec = 5,
    )
}
