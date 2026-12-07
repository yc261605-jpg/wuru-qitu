package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 神盾風格 v1.1 QA 邊界補齊測試：
 * 1. SUPERSEDED 取代較遠測速點時不得誤發 PassedChime（且超速中須先發 OverspeedCleared）。
 * 2. passedByRearDrift（未曾 ≤ 50m，但方位角 > 90° 且距離連續 3 筆增加）須正常發 PassedChime。
 * 3. 低速停紅燈期間凍結階梯進度 ApproachingProgress 與 PassedChime，不誤發。
 * 4. 三項偏好開關交叉組合（ALWAYS_ON + overspeedTone=false、OVERSPEED_ONLY + passedChime=false、全關不影響導航語音）。
 * 5. 轉彎避讓視窗邊界：距轉彎 5 秒（> 3s 且 ≤ 8s）時 OVERSPEED_BEEP 立即播報，CAMERA_ALERT / PASSED_CHIME 避讓。
 */
class ShieldStyleQaBoundaryTest {

    private fun makeCamera(
        id: Long,
        point: GeoPoint = DemoLocations.STATION_POINT,
        limitKmh: Int = 50,
        primaryBearing: Float? = 0f,
    ): SpeedCamera = SpeedCamera(
        id = id,
        lat = point.lat,
        lng = point.lng,
        gridLat = 2742,
        gridLng = 12334,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = primaryBearing,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = limitKmh,
        isHighway = false,
        isSectionSpeed = false,
        isRedLightCombo = false,
        city = DemoLocations.CITY,
        district = DemoLocations.DISTRICT,
        address = "QA邊界路段 #$id",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    private class RecordingAudioFocus : AudioFocusGateway {
        var requestCount = 0
        var abandonCount = 0
        override fun requestNavigationFocus(): Boolean {
            requestCount++
            return true
        }

        override fun abandonNavigationFocus() {
            abandonCount++
        }
    }

    private class RecordingSpeechSink : SpeechSink {
        val actions = mutableListOf<String>()
        override suspend fun speakText(text: String, utteranceId: String): Boolean {
            actions.add("SPEAK:$text")
            return true
        }

        override suspend fun playTone(kind: ToneKind): Boolean {
            actions.add("TONE:${kind.name}")
            return true
        }

        override fun stopImmediate() = Unit
        override fun release() = Unit
    }

    @Test
    fun supersededCamera_doesNotEmitPassedChime_andEmitsOverspeedClearedIfOverspeeding() {
        val origin = GeoPoint(24.6800, 120.8800)
        // A 在正前方 260m，B 在更近處 150m（稍後出現於 nearbyCameras 模擬動態焦點切換）
        val camA = makeCamera(id = 501L, point = GeoMath.destinationPoint(origin, 0.0, 260.0), limitKmh = 50)
        val camB = makeCamera(id = 502L, point = GeoMath.destinationPoint(origin, 0.0, 150.0), limitKmh = 60)
        val engine = CameraMatchEngine()

        // 1. 先追蹤 A 並連續 2 筆超速進入超速紅卡
        engine.evaluate(
            GeoFix(origin, bearingDeg = 0f, speedMps = (65.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 1_000L),
            listOf(camA),
        )
        val r2 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(origin, 0.0, 10.0), bearingDeg = 0f, speedMps = (65.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 2_000L),
            listOf(camA),
        )
        assertTrue("A 應處於超速狀態", r2.activeAlert?.isOverspeed == true)

        // 2. 更近的 B 進入候選並取代 A 成為焦點
        val r3 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(origin, 0.0, 20.0), bearingDeg = 0f, speedMps = (55.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 3_000L),
            listOf(camA, camB),
        )

        val overspeedClearedIdx = r3.events.indexOfFirst { it is AlertEvent.OverspeedCleared && it.cameraId == 501L }
        val supersededIdx = r3.events.indexOfFirst {
            it is AlertEvent.Cleared && it.cameraId == 501L && it.reason == AlertEvent.ClearReason.SUPERSEDED
        }
        assertTrue("被取代前應先補發 OverspeedCleared(501)", overspeedClearedIdx >= 0)
        assertTrue("應發出 Cleared(501, SUPERSEDED)", supersededIdx > overspeedClearedIdx)
        assertTrue("SUPERSEDED 絕不可誤發 PassedChime", r3.events.none { it is AlertEvent.PassedChime })
        assertEquals(502L, r3.activeAlert?.camera?.id)
    }

    @Test
    fun passedByRearDrift_emitsPassedChimeOnceBeforeClearedPassed() {
        val camPoint = DemoLocations.STATION_POINT
        val cam = makeCamera(id = 503L, point = camPoint, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 1. 先在 250m 正向進入 WARNED_500（未曾 ≤ 50m）
        val r1 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 250.0), bearingDeg = 0f, speedMps = 13f, accuracyM = 5f, timeMs = 1_000L),
            listOf(cam),
        )
        assertEquals(CameraTrackPhase.WARNED_500, r1.activeAlert?.phase)

        // 2. 模擬高速或平行切過測速點後方（距離 > 50m，測速點已落於車尾 > 90° 且距離連續 3 筆遞增）
        val events = mutableListOf<AlertEvent>()
        val rearDistances = listOf(80.0, 95.0, 115.0, 140.0)
        for ((idx, d) in rearDistances.withIndex()) {
            val pt = GeoMath.destinationPoint(camPoint, 0.0, d)
            val res = engine.evaluate(
                GeoFix(pt, bearingDeg = 0f, speedMps = 13f, accuracyM = 5f, timeMs = 2_000L + idx * 1_000L),
                listOf(cam),
            )
            events.addAll(res.events)
        }

        val chimes = events.filterIsInstance<AlertEvent.PassedChime>()
        assertEquals("rearDrift 通過時應精確發出 1 次 PassedChime", 1, chimes.size)
        val chimeIdx = events.indexOfFirst { it is AlertEvent.PassedChime }
        val clearIdx = events.indexOfFirst { it is AlertEvent.Cleared && it.reason == AlertEvent.ClearReason.PASSED }
        assertTrue("PassedChime 應先於 Cleared(PASSED)", chimeIdx in 0 until clearIdx)
    }

    @Test
    fun lowSpeedFreeze_doesNotEmitApproachingProgressOrPassedChime() {
        val camPoint = DemoLocations.STATION_POINT
        val cam = makeCamera(id = 504L, point = camPoint, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 進入 WARNED_500（350m，stepBucket = 500）
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 350.0), bearingDeg = 0f, speedMps = 12f, accuracyM = 5f, timeMs = 1_000L),
            listOf(cam),
        )

        // 停紅燈低速（1.0 km/h < 5 km/h），即使 GPS 飄到 290m（跨越 300m 門檻）也不得發 ApproachingProgress 或 PassedChime
        val lowSpeedRes = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 290.0), bearingDeg = 0f, speedMps = 0.28f, accuracyM = 8f, timeMs = 2_000L),
            listOf(cam),
        )
        assertTrue(lowSpeedRes.isLowSpeedLocked)
        assertTrue("低速停紅燈不應發出 ApproachingProgress", lowSpeedRes.events.none { it is AlertEvent.ApproachingProgress })
        assertTrue("低速停紅燈不應發出 PassedChime", lowSpeedRes.events.none { it is AlertEvent.PassedChime })
    }

    @Test
    fun preferencesCombinations_verifyAllCrossMatrixAndGuidanceUnaffected() = runTest {
        val focus = RecordingAudioFocus()
        val sink = RecordingSpeechSink()
        var prefs = SpeedCamAlertPreferences(
            triggerMode = AlertTriggerMode.ALWAYS_ON_APPROACH,
            overspeedToneEnabled = false,
            passedChimeEnabled = true,
        )
        val now = 30_000L
        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
            preferencesProvider = { prefs },
        )
        val cam = makeCamera(id = 505L, limitKmh = 50)

        // 組合 A：ALWAYS_ON_APPROACH + overspeedTone=false + passedChime=true
        arbiter.enqueueAlertEvent(AlertEvent.Approach(cam, 480, 500))
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(cam, 200, 68, 50))
        arbiter.enqueueAlertEvent(AlertEvent.OverspeedPulse(cam, 180, 68, 50))
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam))
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf(
                "TONE:APPROACH_CHIME",
                "SPEAK:測速 50",
                "TONE:PASSED_CHIME",
                "SPEAK:通過",
            ),
            sink.actions,
        )

        // 組合 B：OVERSPEED_ONLY + overspeedTone=true + passedChime=false
        sink.actions.clear()
        prefs = SpeedCamAlertPreferences(
            triggerMode = AlertTriggerMode.OVERSPEED_ONLY,
            overspeedToneEnabled = true,
            passedChimeEnabled = false,
            passedVoiceEnabled = false,
        )
        arbiter.enqueueAlertEvent(AlertEvent.Approach(cam, 450, 500))
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(cam, 220, 66, 50))
        testScheduler.advanceUntilIdle()
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam))
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf(
                "TONE:OVERSPEED_BEEP",
                "SPEAK:超速",
            ),
            sink.actions,
        )

        // 組合 C：OVERSPEED_ONLY + overspeedTone=false + passedChime=false -> 所有測速靜默，但導航語音仍正常播報
        sink.actions.clear()
        prefs = SpeedCamAlertPreferences(
            triggerMode = AlertTriggerMode.OVERSPEED_ONLY,
            overspeedToneEnabled = false,
            passedChimeEnabled = false,
            passedVoiceEnabled = false,
        )
        arbiter.enqueueAlertEvent(AlertEvent.Approach(cam, 450, 500))
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(cam, 220, 66, 50))
        arbiter.enqueueAlertEvent(AlertEvent.OverspeedPulse(cam, 180, 66, 50))
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam))
        arbiter.enqueueGuidanceText("前方一百公尺右轉中正路")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("SPEAK:前方一百公尺右轉中正路"), sink.actions)
    }

    @Test
    fun turnGuardWindow5Sec_allowsOverspeedBeepImmediately_whileDeferringApproachAndPassedChime() = runTest {
        val focus = RecordingAudioFocus()
        val sink = RecordingSpeechSink()
        val guidance5Sec = GuidanceState(
            maneuver = Maneuver.TURN_LEFT,
            roadName = "中華路",
            distanceToStepM = 70,
            remainingDistanceM = 800,
            remainingTimeSec = 90,
            etaEpochMs = 120_000L,
            phase = GuidanceState.Phase.ENROUTE,
            stepIndex = 1,
            stepChangedAtMs = 1_000L,
            estimatedTimeToTurnSec = 5, // 介於 3 秒與 8 秒之間
        )
        var now = 10_000L
        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = true,
            guidanceProvider = { guidance5Sec },
            nowProvider = {
                val cur = now
                now += 500L
                cur
            },
            scope = this,
        )

        assertTrue("距轉彎 5 秒應避讓一般測速與通過叮咚", arbiter.shouldDeferForTurnGuidance(10_000L))
        assertFalse("距轉彎 5 秒 (> 3s) 不應避讓超速雙嗶", arbiter.shouldDeferOverspeedBeepForImminentTurn())

        val cam = makeCamera(id = 506L, limitKmh = 50)
        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.OVERSPEED_BEEP, text = "", isToneOnly = true, enqueuedAtMs = 10_000L),
        )
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam))
        testScheduler.advanceUntilIdle()

        assertEquals("距轉彎 5 秒時僅超速雙嗶應立即播報，PassedChime 應避讓至逾時", listOf("TONE:OVERSPEED_BEEP"), sink.actions)
    }
}
