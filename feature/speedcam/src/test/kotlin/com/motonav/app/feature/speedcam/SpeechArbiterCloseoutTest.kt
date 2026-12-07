package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * N1：轉彎避讓不得卡住語音佇列，超速雙嗶可立即插隊；
 * QA P2-1：OVERSPEED_ONLY 模式下只有「曾觸發超速警示」的測速點通過時才播叮咚。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeechArbiterCloseoutTest {

    private class Focus : AudioFocusGateway {
        override fun requestNavigationFocus(): Boolean = true
        override fun abandonNavigationFocus() = Unit
    }

    private class Sink : SpeechSink {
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

    private fun cam(id: Long) = SpeedCamera(
        id = id, lat = DemoLocations.STATION_LAT, lng = DemoLocations.STATION_LNG, gridLat = 2742, gridLng = 12334,
        directionMode = DirectionMode.SINGLE, primaryBearing = 0f, secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH, speedLimitKmh = 50, isHighway = false,
        isSectionSpeed = false, isRedLightCombo = false, city = DemoLocations.CITY, district = DemoLocations.DISTRICT,
        address = "測試路段 #$id", deptName = DemoLocations.POLICE_DEPT, branchName = DemoLocations.POLICE_BRANCH, rawDirection = "南向北",
    )

    private fun turnImminentGuidance(timeToTurnSec: Int) = GuidanceState(
        maneuver = Maneuver.TURN_LEFT,
        roadName = "中華路",
        distanceToStepM = 70,
        remainingDistanceM = 800,
        remainingTimeSec = 90,
        etaEpochMs = 120_000L,
        phase = GuidanceState.Phase.ENROUTE,
        stepIndex = 1,
        stepChangedAtMs = 1_000L,
        estimatedTimeToTurnSec = timeToTurnSec,
    )

    @Test
    fun n1_overspeedBeepJumpsQueue_whileApproachAlertIsDeferredForTurn() = runTest {
        val sink = Sink()
        val arbiter = SpeechArbiter(
            audioFocusGateway = Focus(),
            speechSink = sink,
            navSdkSpeaksGuidance = true,
            guidanceProvider = { turnImminentGuidance(timeToTurnSec = 6) }, // 6 秒：避讓一般警示，不避讓超速嗶
            nowProvider = { 10_000L + testScheduler.currentTime },
            scope = this,
        )
        val c = cam(1L)

        // 接近警示因轉彎避讓而被保留
        arbiter.enqueueAlertEvent(AlertEvent.Approach(c, 480, 500))
        runCurrent()
        advanceTimeBy(1_000L)
        assertTrue("轉彎避讓期間接近警示不應播出", sink.actions.isEmpty())

        // 避讓期間發生超速：雙嗶（maxDelay 1.5 秒）必須立即插隊播出，而非被卡在佇列後過期丟棄
        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.OVERSPEED_BEEP, text = "", isToneOnly = true, enqueuedAtMs = 10_000L),
        )
        runCurrent()
        advanceTimeBy(500L)
        assertEquals(listOf("TONE:OVERSPEED_BEEP"), sink.actions)
        assertTrue(
            "超速雙嗶不得被記為過期丟棄",
            arbiter.recentSpeechLog.value.none { it.contains("略過（已過期）") && it.contains("超速") },
        )

        // 避讓至逾時後接近警示被丟棄，不會補播
        advanceTimeBy(7_000L)
        assertEquals(listOf("TONE:OVERSPEED_BEEP"), sink.actions)
    }

    @Test
    fun n1_deferredApproachPlaysAfterTurnWindowEnds() = runTest {
        val sink = Sink()
        var guidance: GuidanceState? = turnImminentGuidance(timeToTurnSec = 6)
        val arbiter = SpeechArbiter(
            audioFocusGateway = Focus(),
            speechSink = sink,
            navSdkSpeaksGuidance = true,
            guidanceProvider = { guidance },
            nowProvider = { 10_000L + testScheduler.currentTime },
            scope = this,
        )
        arbiter.enqueueAlertEvent(AlertEvent.Approach(cam(2L), 480, 500))
        runCurrent()
        advanceTimeBy(1_000L)
        assertTrue(sink.actions.isEmpty())

        guidance = null // 轉彎結束，避讓解除
        advanceTimeBy(1_000L)
        assertEquals(
            listOf("TONE:APPROACH_CHIME", "SPEAK:測速 50"),
            sink.actions,
        )
    }

    @Test
    fun p2_1_overspeedOnly_passedChimeOnlyForCamerasThatTriggeredOverspeed() = runTest {
        val sink = Sink()
        val prefs = SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.OVERSPEED_ONLY)
        val arbiter = SpeechArbiter(
            audioFocusGateway = Focus(),
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { 10_000L + testScheduler.currentTime },
            scope = this,
            preferencesProvider = { prefs },
        )
        val speeding = cam(10L)
        val calm = cam(11L)

        // 曾超速的測速點：通過時播叮咚
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(speeding, 250, 65, 50))
        runCurrent()
        sink.actions.clear()
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(speeding))
        runCurrent()
        assertEquals(listOf("TONE:PASSED_CHIME", "SPEAK:通過"), sink.actions)

        // 全程未超速通過：靜默解除
        sink.actions.clear()
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(calm))
        runCurrent()
        assertTrue("OVERSPEED_ONLY 下未超速通過不應播叮咚", sink.actions.isEmpty())

        // 同一點第二次通過（上次超速記錄已消耗）也應靜默
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(speeding))
        runCurrent()
        assertTrue(sink.actions.isEmpty())
    }

    @Test
    fun p2_1_defaultAlwaysOnApproach_stillChimesForEveryPassedCamera() = runTest {
        val sink = Sink()
        val arbiter = SpeechArbiter(
            audioFocusGateway = Focus(),
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { 10_000L + testScheduler.currentTime },
            scope = this,
        )
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(cam(12L)))
        runCurrent()
        assertEquals(listOf("TONE:PASSED_CHIME", "SPEAK:通過"), sink.actions)
    }

    @Test
    fun m2t1_resetTripState_clearsOverspeedHistoryForNextTrip() = runTest {
        val sink = Sink()
        val prefs = SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.OVERSPEED_ONLY)
        val arbiter = SpeechArbiter(
            audioFocusGateway = Focus(),
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { 10_000L + testScheduler.currentTime },
            scope = this,
            preferencesProvider = { prefs },
        )
        val c = cam(99L)

        // 第一趟曾超速但中途停止行程（未通過該測速點）
        arbiter.enqueueAlertEvent(AlertEvent.Overspeed(c, 220, 68, 50))
        runCurrent()
        sink.actions.clear()

        // 停止行程呼叫 resetTripState() 必須清空 overspeedTriggeredCameraIds
        arbiter.resetTripState()
        runCurrent()

        // 下一趟以 OVERSPEED_ONLY 未超速通過同一點 -> 不得誤播叮咚
        arbiter.enqueueAlertEvent(AlertEvent.PassedChime(c))
        runCurrent()
        assertTrue("resetTripState 後下一趟未超速通過同點不應誤播叮咚", sink.actions.isEmpty())
    }
}
