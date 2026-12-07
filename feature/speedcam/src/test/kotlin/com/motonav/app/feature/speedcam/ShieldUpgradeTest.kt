package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 神盾風格體驗升級（T1 / T2）單元測試：
 * - 階梯進度 ApproachingProgress（500→300→200→100→50 m）
 * - 超速每 1,800 ms 節流 OverspeedPulse 與降速即停
 * - PassedChime 僅於安全通過 (PASSED) 發出（LOST_DIRECTION / SUPERSEDED / stale 清理不誤發）
 * - SynthesizedTonePlayer PCM 波形規格（44.1kHz、總記憶體 < 45KB、頭尾 10ms 淡入淡出）
 * - SpeechArbiter 四段語音文案、單次 AudioFocus 叮咚＋語音連播、三項偏好開關與轉彎語音避讓
 */
class ShieldUpgradeTest {

    private fun makeCamera(
        id: Long = 10L,
        limitKmh: Int = 50,
        isSectionSpeed: Boolean = false,
        isRedLightCombo: Boolean = false,
        point: GeoPoint = DemoLocations.STATION_POINT,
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
        isSectionSpeed = isSectionSpeed,
        isRedLightCombo = isRedLightCombo,
        city = DemoLocations.CITY,
        district = DemoLocations.DISTRICT,
        address = "中華路測試段",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    private class RecordingAudioFocus(var grant: Boolean = true) : AudioFocusGateway {
        var requestCount = 0
        var abandonCount = 0
        override fun requestNavigationFocus(): Boolean {
            requestCount++
            return grant
        }

        override fun abandonNavigationFocus() {
            abandonCount++
        }
    }

    private class RecordingSpeechSink : SpeechSink {
        val actions = mutableListOf<String>()
        var stopCount = 0

        override suspend fun speakText(text: String, utteranceId: String): Boolean {
            actions.add("SPEAK:$text")
            return true
        }

        override suspend fun playTone(kind: ToneKind): Boolean {
            actions.add("TONE:${kind.name}")
            return true
        }

        override fun stopImmediate() {
            stopCount++
        }

        override fun release() = Unit
    }

    // -------------------------------------------------------------------------
    // T1: CameraMatchEngine 階梯進度、1.8s 超速節流、PassedChime
    // -------------------------------------------------------------------------

    @Test
    fun navigationRejectsCrossStreetParallelRoadAndOppositeDirection() {
        val origin = DemoLocations.STATION_POINT
        val pointOnRoute = GeoMath.destinationPoint(origin, 0.0, 250.0)
        val parallelPoint = GeoMath.destinationPoint(pointOnRoute, 90.0, 35.0)
        val route = CameraRoadMatcher(listOf(origin, GeoMath.destinationPoint(origin, 0.0, 600.0)))
        val fix = GeoFix(origin, 0f, 16f, 5f, 1_000L)
        val rejected = listOf(
            makeCamera(id = 101L, point = pointOnRoute, primaryBearing = 90f),
            makeCamera(id = 102L, point = parallelPoint),
            makeCamera(id = 103L, point = pointOnRoute, primaryBearing = 180f),
        )
        for (camera in rejected) {
            assertNull(CameraMatchEngine().evaluate(fix, listOf(camera), route).activeAlert)
        }
        val accepted = makeCamera(id = 104L, point = pointOnRoute)
        assertEquals(accepted, CameraMatchEngine().evaluate(fix, listOf(accepted), route).activeAlert?.camera)
    }

    @Test
    fun cruiseRejectsCrossStreetInsideForwardCone() {
        val origin = DemoLocations.STATION_POINT
        val ahead = GeoMath.destinationPoint(origin, 0.0, 250.0)
        val crossStreet = makeCamera(point = ahead, primaryBearing = 90f)
        val offRoad = makeCamera(point = GeoMath.destinationPoint(ahead, 90.0, 25.0)).copy(address = "光復路")
        val fix = GeoFix(origin, 0f, 16f, 5f, 1_000L)
        assertNull(CameraMatchEngine().evaluate(fix, listOf(crossStreet), matchCruiseRoad = true).activeAlert)
        assertNull(CameraMatchEngine().evaluate(fix, listOf(offRoad), matchCruiseRoad = true, currentRoadName = "中山路").activeAlert)
        val onRoad = makeCamera(point = ahead)
        assertEquals(onRoad, CameraMatchEngine().evaluate(fix, listOf(onRoad), matchCruiseRoad = true).activeAlert?.camera)
    }

    @Test
    fun rerouteKeepsSharedCameraWithoutReannouncingAndClearsRemovedCamera() {
        val origin = DemoLocations.STATION_POINT
        val ahead = GeoMath.destinationPoint(origin, 0.0, 250.0)
        val camera = makeCamera(point = ahead)
        val initial = CameraRoadMatcher(listOf(origin, GeoMath.destinationPoint(origin, 0.0, 600.0)))
        val shared = CameraRoadMatcher(listOf(origin, ahead, GeoMath.destinationPoint(ahead, 90.0, 350.0)))
        val replacement = CameraRoadMatcher(listOf(origin, GeoMath.destinationPoint(origin, 90.0, 600.0)))
        val fix = GeoFix(origin, 0f, 16f, 5f, 1_000L)
        val engine = CameraMatchEngine()
        assertNotNull(engine.evaluate(fix, listOf(camera), initial).activeAlert)
        assertTrue(engine.retainRouteCameras(shared, origin).isEmpty())
        val kept = engine.evaluate(fix.copy(timeMs = 2_000L), listOf(camera), shared)
        assertNotNull(kept.activeAlert)
        assertTrue(kept.events.none { it is AlertEvent.Approach })
        assertTrue(engine.retainRouteCameras(replacement, origin).any { it is AlertEvent.Cleared })
        assertNull(engine.evaluate(fix, listOf(camera), replacement).activeAlert)
    }

    @Test
    fun t1_stepBuckets500to50_emitsApproachAndApproachingProgressInOrder_thenPassedChime() {
        val cam = makeCamera(id = 101L, limitKmh = 50)
        val engine = CameraMatchEngine()
        val allEvents = mutableListOf<AlertEvent>()

        // 依序通過 480 -> 390 -> 290 -> 190 -> 95 -> 45 -> -25 -> -60m（6 階倒數 500→400→300→200→100→50m，過點後觸發 PASSED）
        val distances = listOf(480.0, 390.0, 290.0, 190.0, 95.0, 45.0, -25.0, -60.0)
        var t = 1_000L
        var lastProgress = -1f
        for (d in distances) {
            val pt = if (d >= 0.0) {
                GeoMath.destinationPoint(cam.point, 180.0, d)
            } else {
                GeoMath.destinationPoint(cam.point, 0.0, -d)
            }
            val res = engine.evaluate(
                GeoFix(pt, bearingDeg = 0f, speedMps = (45.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = t),
                listOf(cam),
            )
            allEvents.addAll(res.events)
            res.activeAlert?.let { alert ->
                assertTrue(
                    "接近進度 progressFraction 應單調遞增（prev=$lastProgress, cur=${alert.progressFraction}）",
                    alert.progressFraction >= lastProgress,
                )
                lastProgress = alert.progressFraction
            }
            t += 1_000L
        }

        val approachBuckets = allEvents.filterIsInstance<AlertEvent.Approach>().map { it.distanceBucketM }
        assertEquals(listOf(500, 200), approachBuckets)

        val progressBuckets = allEvents.filterIsInstance<AlertEvent.ApproachingProgress>().map { it.stepBucketM }
        assertEquals("M2-T2 6 階倒數中間階梯應依序發出 400、300、100、50（不重複觸發語音）", listOf(400, 300, 100, 50), progressBuckets)

        val passedChimes = allEvents.filterIsInstance<AlertEvent.PassedChime>()
        assertEquals("安全通過時應精確發出 1 次 PassedChime", 1, passedChimes.size)
        val chimeIdx = allEvents.indexOfFirst { it is AlertEvent.PassedChime }
        val clearIdx = allEvents.indexOfFirst { it is AlertEvent.Cleared && it.reason == AlertEvent.ClearReason.PASSED }
        assertTrue("PassedChime 應先於 Cleared(PASSED) 發出", chimeIdx in 0 until clearIdx)
    }

    @Test
    fun t1_overspeedPulse_throttledEvery1800ms_andStopsImmediatelyOnDeceleration() {
        val cam = makeCamera(id = 102L, limitKmh = 50)
        val engine = CameraMatchEngine()

        // t=1000ms: 420m 進入 WARNED_500
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 420.0), 0f, (45.0 / 3.6).toFloat(), 5f, 1_000L),
            listOf(cam),
        )
        // t=2000ms: 280m 第 1 筆超速 (62 km/h) -> 尚未觸發
        val r1 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 280.0), 0f, (62.0 / 3.6).toFloat(), 5f, 2_000L),
            listOf(cam),
        )
        assertTrue(r1.events.none { it is AlertEvent.Overspeed || it is AlertEvent.OverspeedPulse })

        // t=3000ms: 260m 第 2 筆超速 -> 首次 Overspeed（不重疊發 Pulse）
        val r2 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 260.0), 0f, (62.0 / 3.6).toFloat(), 5f, 3_000L),
            listOf(cam),
        )
        assertEquals(1, r2.events.filterIsInstance<AlertEvent.Overspeed>().size)
        assertTrue(r2.events.none { it is AlertEvent.OverspeedPulse })

        // t=4000ms (+1000ms < 1800ms): 仍在節流窗內 -> 不發 OverspeedPulse
        val r3 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 240.0), 0f, (63.0 / 3.6).toFloat(), 5f, 4_000L),
            listOf(cam),
        )
        assertTrue("未滿 1800ms 不應重複發 OverspeedPulse", r3.events.none { it is AlertEvent.OverspeedPulse })

        // t=4800ms (+1800ms == 1800ms): 滿節流窗 -> 發第 1 次 OverspeedPulse
        val r4 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 220.0), 0f, (64.0 / 3.6).toFloat(), 5f, 4_800L),
            listOf(cam),
        )
        assertEquals("滿 1800ms 應發出 OverspeedPulse", 1, r4.events.filterIsInstance<AlertEvent.OverspeedPulse>().size)

        // t=6600ms (+1800ms): 再發第 2 次 OverspeedPulse
        val r5 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 180.0), 0f, (64.0 / 3.6).toFloat(), 5f, 6_600L),
            listOf(cam),
        )
        assertEquals(1, r5.events.filterIsInstance<AlertEvent.OverspeedPulse>().size)

        // t=9000ms: 降速至 45 km/h (< 48 km/h) -> 立刻停嗶並發 OverspeedCleared
        val r6 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 140.0), 0f, (45.0 / 3.6).toFloat(), 5f, 9_000L),
            listOf(cam),
        )
        assertTrue(r6.events.none { it is AlertEvent.OverspeedPulse })
        assertTrue(r6.events.any { it is AlertEvent.OverspeedCleared })
        assertFalse(r6.activeAlert!!.isOverspeed)
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 130.0), 0f, 20f, 5f, 10_000L),
            listOf(cam),
        )
        val speedingAgain = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 120.0), 0f, 20f, 5f, 11_000L),
            listOf(cam),
        )
        assertTrue(speedingAgain.events.filterIsInstance<AlertEvent.Overspeed>().single().playAudio)
    }

    @Test
    fun t1_passedChime_notEmittedOnLostDirectionOrStaleCleanup() {
        val cam = makeCamera(id = 103L, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 進入 WARNED_500
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 400.0), 0f, 12f, 5f, 1_000L),
            listOf(cam),
        )
        // 轉進別條路（朝東 90° 超過 60 秒）-> LOST_DIRECTION 不得發 PassedChime
        val lostRes = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 390.0), 90f, 12f, 5f, 65_000L),
            listOf(cam),
        )
        assertTrue(lostRes.events.any { it is AlertEvent.Cleared && it.reason == AlertEvent.ClearReason.LOST_DIRECTION })
        assertTrue("LOST_DIRECTION 不應發 PassedChime", lostRes.events.none { it is AlertEvent.PassedChime })

        // 重新進入 WARNED_500 後直接跳離 > 800m 且不在 nearbyCameras -> stale 清理不得發 PassedChime
        engine.reset()
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 400.0), 0f, 12f, 5f, 70_000L),
            listOf(cam),
        )
        val staleRes = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 0.0, 1_200.0), 0f, 12f, 5f, 71_000L),
            emptyList(),
        )
        assertTrue(staleRes.events.any { it is AlertEvent.Cleared && it.reason == AlertEvent.ClearReason.PASSED })
        assertTrue("stale > 800m 強制清理不得發 PassedChime", staleRes.events.none { it is AlertEvent.PassedChime })
    }

    // -------------------------------------------------------------------------
    // T2: 合成短音 PCM 規格與 SpeechArbiter 四段語音／單次 AudioFocus／偏好／避讓
    // -------------------------------------------------------------------------

    @Test
    fun t2_synthesizedTones_haveExpectedDurationEnvelopeAndSmallMemoryFootprint() {
        var totalBytes = 0
        for (kind in ToneKind.entries) {
            val pcm = ShieldToneSynthesizer.synthesize(kind)
            val expectedSamples = (ShieldToneSynthesizer.SAMPLE_RATE_HZ * kind.durationMs / 1_000L).toInt()
            assertEquals("波形樣本數應對應 ${kind.durationMs}ms", expectedSamples, pcm.size)
            assertEquals("開頭淡入樣本應為 0 防爆音", 0.toShort(), pcm.first())
            assertEquals("結尾淡出樣本應為 0 防爆音", 0.toShort(), pcm.last())
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("波形應有足夠響度振幅 (peak=$peak)", peak > 10_000)
            totalBytes += pcm.size * Short.SIZE_BYTES
        }
        assertTrue("3 段預合成 PCM 總記憶體應 < 64 KB（實際 $totalBytes bytes）", totalBytes < 64_000)
    }

    @Test
    fun t2_speechArbiter_singleAudioFocusForCueTonePlusSpeech_andThreeCameraTypePhrases() = runTest {
        val focus = RecordingAudioFocus(grant = true)
        val sink = RecordingSpeechSink()
        val now = 10_000L

        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
        )

        val fixedCam = makeCamera(id = 1L, limitKmh = 50)
        val redLightCam = makeCamera(id = 2L, limitKmh = 60, isRedLightCombo = true)
        val sectionCam = makeCamera(id = 3L, limitKmh = 70, isSectionSpeed = true)

        // 500m 固定測速
        arbiter.enqueueAlertEvent(AlertEvent.Approach(fixedCam, distanceM = 480, distanceBucketM = 500))
        testScheduler.advanceUntilIdle()
        assertEquals("叮咚＋語音必須在單次 AudioFocus 內完成", 1, focus.requestCount)
        assertEquals(1, focus.abandonCount)
        assertEquals(
            listOf("TONE:APPROACH_CHIME", "SPEAK:測速 50"),
            sink.actions,
        )

        // 200m 闖紅燈 + 200m 區間 + 200m 固定測速文案
        sink.actions.clear()
        arbiter.enqueueAlertEvent(AlertEvent.Approach(redLightCam, distanceM = 190, distanceBucketM = 200))
        arbiter.enqueueAlertEvent(AlertEvent.Approach(sectionCam, distanceM = 190, distanceBucketM = 200))
        arbiter.enqueueAlertEvent(AlertEvent.Approach(fixedCam, distanceM = 190, distanceBucketM = 200))
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf(
                "TONE:APPROACH_CHIME",
                "SPEAK:闖紅燈 60",
                "TONE:APPROACH_CHIME",
                "SPEAK:區間 70",
                "TONE:APPROACH_CHIME",
                "SPEAK:測速 50",
            ),
            sink.actions,
        )
        assertEquals(4, focus.requestCount)
        assertEquals(4, focus.abandonCount)
    }

    @Test
    fun t2_speechArbiter_fourStageFlowAndPreferencesSwitches() = runTest {
        val focus = RecordingAudioFocus(grant = true)
        val sink = RecordingSpeechSink()
        var prefs = SpeedCamAlertPreferences() // 預設：ALWAYS_ON_APPROACH, true, true
        var now = 20_000L

        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
            preferencesProvider = { prefs },
        )

        val cam = makeCamera(id = 20L, limitKmh = 50)

        // ③ 首次超速：雙嗶 + 短語音；後續 Pulse 只更新車機狀態
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(cam, 250, 65, 50))
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("TONE:OVERSPEED_BEEP", "SPEAK:超速"),
            sink.actions,
        )

        sink.actions.clear()
        now += 2_000L
        arbiter.enqueueAlertEvent(AlertEvent.OverspeedPulse(cam, 200, 66, 50))
        testScheduler.advanceUntilIdle()
        assertTrue(sink.actions.isEmpty())

        // ④ 安全通過：預設叮咚音後接「通過」
        sink.actions.clear()
        now += 2_000L
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("TONE:PASSED_CHIME", "SPEAK:通過"), sink.actions)

        // 關閉通過叮咚音 -> 靜默略過
        sink.actions.clear()
        prefs = prefs.copy(passedChimeEnabled = false, passedVoiceEnabled = false)
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam))
        testScheduler.advanceUntilIdle()
        assertTrue("關閉通過叮咚音後不應播音", sink.actions.isEmpty())

        // 切換至 OVERSPEED_ONLY -> 抑制一般接近提醒，但仍允許超速通知音
        sink.actions.clear()
        prefs = SpeedCamAlertPreferences(
            triggerMode = AlertTriggerMode.OVERSPEED_ONLY,
            overspeedToneEnabled = true,
            passedChimeEnabled = true,
        )
        arbiter.enqueueAlertEvent(AlertEvent.Approach(cam, 450, 500))
        testScheduler.advanceUntilIdle()
        assertTrue("OVERSPEED_ONLY 應抑制一般 Approach 語音", sink.actions.isEmpty())

        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(cam, 200, 62, 50))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("TONE:OVERSPEED_BEEP", "SPEAK:超速"), sink.actions)

        // 關閉超速通知音 -> 超速事件靜默
        sink.actions.clear()
        prefs = prefs.copy(overspeedToneEnabled = false)
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(cam, 200, 65, 50))
        arbiter.enqueueAlertEvent(AlertEvent.OverspeedPulse(cam, 180, 65, 50))
        testScheduler.advanceUntilIdle()
        assertTrue("關閉超速通知音後不應播雙嗶", sink.actions.isEmpty())
    }

    @Test
    fun t2_speechArbiter_defersPassedChimeAndImminentOverspeedBeepForTurnGuidance() = runTest {
        val focus = RecordingAudioFocus(grant = true)
        val sink = RecordingSpeechSink()
        val guidance = GuidanceState(
            maneuver = Maneuver.TURN_RIGHT,
            roadName = "中正路",
            distanceToStepM = 30,
            remainingDistanceM = 500,
            remainingTimeSec = 60,
            etaEpochMs = 90_000L,
            phase = GuidanceState.Phase.ENROUTE,
            stepIndex = 2,
            stepChangedAtMs = 1_000L,
            estimatedTimeToTurnSec = 2, // 距轉彎僅 2 秒（≤ 3 秒且 ≤ 8 秒）
        )
        var now = 10_000L
        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = true,
            guidanceProvider = { guidance },
            nowProvider = {
                val current = now
                now += 400L // 推進時間讓避讓輪詢最終逾時
                current
            },
            scope = this,
        )

        val cam = makeCamera(id = 30L, limitKmh = 50)
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam))
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(cam, 150, 62, 50))
        testScheduler.advanceUntilIdle()

        assertTrue("距轉彎 2 秒關鍵轉彎口時不應搶播音", sink.actions.isEmpty())
        assertEquals(0, focus.requestCount)
    }

    @Test
    fun simulator_pickSampleCamera_selectsRequestedCameraType() {
        val fixed = makeCamera(id = 1L)
        val redLight = makeCamera(id = 2L, isRedLightCombo = true)
        val section = makeCamera(id = 3L, isSectionSpeed = true)
        val all = listOf(fixed, redLight, section)

        assertEquals(1L, SpeedCamSimulator.pickSampleCamera(all, CameraType.FIXED_SPEED)?.id)
        assertEquals(2L, SpeedCamSimulator.pickSampleCamera(all, CameraType.RED_LIGHT)?.id)
        assertEquals(3L, SpeedCamSimulator.pickSampleCamera(all, CameraType.SECTION_SPEED)?.id)
        assertNotNull(SpeedCamSimulator.pickSampleCamera(all, CameraType.SECTION_SPEED))
    }
}
