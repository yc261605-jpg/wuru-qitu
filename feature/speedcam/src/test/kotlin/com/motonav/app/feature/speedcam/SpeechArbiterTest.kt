package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechArbiterTest {

    private class FakeAudioFocus(var grantFocus: Boolean = true) : AudioFocusGateway {
        var requestCount = 0
        var abandonCount = 0
        override fun requestNavigationFocus(): Boolean {
            requestCount++
            return grantFocus
        }

        override fun abandonNavigationFocus() {
            abandonCount++
        }
    }

    private class FakeSpeechSink : SpeechSink {
        val spoken = mutableListOf<String>()
        var toneCount = 0
        var stopCount = 0

        override suspend fun speakText(text: String, utteranceId: String): Boolean {
            spoken.add(text)
            return true
        }

        override suspend fun playOverspeedTone(): Boolean {
            toneCount++
            spoken.add("TONE")
            return true
        }

        override fun stopImmediate() {
            stopCount++
        }

        override fun release() = Unit
    }

    @Test
    fun priorityQueue_speaksOverspeedBeforeGuidanceBeforeCamera() = runTest {
        val focus = FakeAudioFocus(grantFocus = true)
        val sink = FakeSpeechSink()
        var now = 10_000L

        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
        )

        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.CAMERA_ALERT, text = "前方測速照相，限速 50", enqueuedAtMs = now),
        )
        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.GUIDANCE, text = "前方左轉", enqueuedAtMs = now),
        )
        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.OVERSPEED_TONE, text = "超速", isToneOnly = true, enqueuedAtMs = now),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(3, focus.requestCount)
        assertEquals(3, focus.abandonCount)
        assertEquals(1, sink.toneCount)
        assertEquals("TONE", sink.spoken.first())
    }

    @Test
    fun audioFocusDenied_skipsSpeechSilently() = runTest {
        val focus = FakeAudioFocus(grantFocus = false)
        val sink = FakeSpeechSink()
        val now = 10_000L

        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
        )

        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.CAMERA_ALERT, text = "前方測速照相，限速 50", enqueuedAtMs = now),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(1, focus.requestCount)
        assertEquals(0, focus.abandonCount)
        assertTrue(sink.spoken.isEmpty())
    }

    @Test
    fun navSdkTurnAvoidance_defersWhenTurnImminentOrStepRecentlyChanged() {
        val focus = FakeAudioFocus(grantFocus = true)
        val sink = FakeSpeechSink()
        var guidance: GuidanceState? = GuidanceState(
            maneuver = Maneuver.TURN_LEFT,
            roadName = "中華路",
            distanceToStepM = 80,
            remainingDistanceM = 1200,
            remainingTimeSec = 180,
            etaEpochMs = 200_000L,
            phase = GuidanceState.Phase.ENROUTE,
            stepIndex = 1,
            stepChangedAtMs = 5_000L,
            estimatedTimeToTurnSec = 5,
        )

        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = true,
            guidanceProvider = { guidance },
        )

        // 距轉彎 5 秒 (≤ 8 秒) → 應避讓
        assertTrue(arbiter.shouldDeferForTurnGuidance(nowMs = 10_000L))

        // 距轉彎 20 秒，但剛換 step 僅 1 秒 (< 3 秒) → 仍應避讓
        guidance = guidance!!.copy(estimatedTimeToTurnSec = 20, stepChangedAtMs = 9_000L)
        assertTrue(arbiter.shouldDeferForTurnGuidance(nowMs = 10_000L))

        // 距轉彎 20 秒且換 step 已 5 秒 → 可立即播報
        guidance = guidance!!.copy(estimatedTimeToTurnSec = 20, stepChangedAtMs = 5_000L)
        assertFalse(arbiter.shouldDeferForTurnGuidance(nowMs = 10_000L))
    }

    @Test
    fun b4_interruptedOrHungSpeech_releasesAudioFocusAndAllowsSubsequentAlerts() = runTest {
        val focus = FakeAudioFocus(grantFocus = true)
        var callIndex = 0
        val spokenAfterRecovery = mutableListOf<String>()
        var stopCalls = 0

        val flakySink = object : SpeechSink {
            override suspend fun speakText(text: String, utteranceId: String): Boolean {
                callIndex++
                if (callIndex == 1) {
                    // 模擬第 1 次播報被系統中斷且 TTS 引擎未回呼 onDone（卡住直到逾時）
                    kotlinx.coroutines.delay(5_000L)
                    return false
                }
                spokenAfterRecovery.add(text)
                return true
            }

            override suspend fun playOverspeedTone(): Boolean = true
            override fun stopImmediate() {
                stopCalls++
            }

            override fun release() = Unit
        }

        val now = 10_000L
        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = flakySink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
            speakTimeoutMs = 500L,
        )

        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.CAMERA_ALERT, text = "第一則被中斷的語音", enqueuedAtMs = now),
        )
        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.CAMERA_ALERT, text = "第二則應正常播報", enqueuedAtMs = now + 1),
        )
        testScheduler.advanceUntilIdle()

        assertEquals("每次申請音訊焦點後都必須釋放（含逾時/中斷）", focus.requestCount, focus.abandonCount)
        assertEquals(2, focus.requestCount)
        assertTrue("逾時後應主動呼叫 stopImmediate", stopCalls >= 1)
        assertEquals("中斷後後續測速語音必須能正常恢復播報，不可永久靜音", listOf("第二則應正常播報"), spokenAfterRecovery)
    }

    @Test
    fun m11_clearQueueAndStop_doesNotDropNewlyEnqueuedItemAfterClear() = runTest {
        val focus = FakeAudioFocus(grantFocus = true)
        val sink = FakeSpeechSink()
        val now = 10_000L

        val arbiter = SpeechArbiter(
            audioFocusGateway = focus,
            speechSink = sink,
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { now },
            scope = this,
        )

        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.CAMERA_ALERT, text = "舊語音應被清除", enqueuedAtMs = now),
        )
        arbiter.clearQueueAndStop()
        arbiter.enqueue(
            SpeechItem(priority = SpeechPriority.CAMERA_ALERT, text = "清除後新加入語音應保留", enqueuedAtMs = now),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("清除後新加入語音應保留"), sink.spoken)
    }
}
