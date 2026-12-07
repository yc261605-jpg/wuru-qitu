package com.motonav.app.engine.navsdk

import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3-T3：NavSDK 中途停靠點抵達處理驗證（isFinalDestination == false 不結束行程、3 秒自動續行與手動提前續行去重）。
 */
class NavsdkWaypointArrivalTest {

    private class FakeScheduler {
        var lastDelayMs: Long? = null
        var pendingAction: (() -> Unit)? = null
        var cancelledCount: Int = 0

        fun schedule(delayMs: Long, action: () -> Unit): NavsdkWaypointArrivalHandler.CancellableHandle {
            lastDelayMs = delayMs
            pendingAction = action
            return NavsdkWaypointArrivalHandler.CancellableHandle {
                if (pendingAction === action) {
                    pendingAction = null
                    cancelledCount++
                }
            }
        }

        fun firePending() {
            val action = pendingAction
            pendingAction = null
            action?.invoke()
        }
    }

    @Test
    fun intermediateArrival_doesNotEndTrip_andAutoContinuesAfter3Seconds() {
        val scheduler = FakeScheduler()
        var continueCalls = 0
        val observedRemaining = mutableListOf<List<Destination>>()
        val observedBanners = mutableListOf<String?>()

        val handler = NavsdkWaypointArrivalHandler(
            scheduleDelayed = scheduler::schedule,
            onContinueToNextDestination = { continueCalls++ },
            onStateChanged = { remaining, banner ->
                observedRemaining.add(remaining)
                observedBanners.add(banner)
            },
            nowProvider = { 50_000L },
        )

        val stop1 = Destination("中油加油站", GeoPoint(24.69, 120.88))
        val stop2 = Destination("全家超商", GeoPoint(24.71, 120.89))
        handler.setStops(listOf(stop1, stop2))

        val outcome = handler.onArrival(
            isFinalDestination = false,
            waypointTitle = "中油加油站",
            finalDestName = "新竹火車站",
        )
        assertTrue(outcome is NavsdkWaypointArrivalHandler.ArrivalOutcome.IntermediateStop)
        val inter = outcome as NavsdkWaypointArrivalHandler.ArrivalOutcome.IntermediateStop
        assertEquals("中油加油站", inter.stopName)
        assertEquals(listOf(stop2), inter.remainingStops)
        assertEquals("中油加油站", handler.activeArrivedStopName)
        assertEquals(NavsdkWaypointArrivalHandler.AUTO_CONTINUE_DELAY_MS, scheduler.lastDelayMs)
        assertEquals("3 秒到期前不應提早呼叫 continueToNextDestination", 0, continueCalls)

        // 3 秒後自動續行
        scheduler.firePending()
        assertEquals(1, continueCalls)
        assertNull("續行後應清除抵達橫幅", handler.activeArrivedStopName)
        assertEquals(listOf(stop2), observedRemaining.last())
        assertNull(observedBanners.last())
    }

    @Test
    fun manualContinueNow_invokesImmediatelyOnceAndCancelsAutoTimer() {
        val scheduler = FakeScheduler()
        var continueCalls = 0

        val handler = NavsdkWaypointArrivalHandler(
            scheduleDelayed = scheduler::schedule,
            onContinueToNextDestination = { continueCalls++ },
            onStateChanged = { _, _ -> },
        )

        val stop1 = Destination("便利商店", GeoPoint(24.69, 120.88))
        handler.setStops(listOf(stop1))
        handler.onArrival(isFinalDestination = false, waypointTitle = null, finalDestName = "目的地")
        assertEquals("waypointTitle 為空時應回退站點名稱", "便利商店", handler.activeArrivedStopName)

        // 使用者點擊「立即前往」
        assertTrue(handler.continueNow())
        assertEquals(1, continueCalls)
        assertEquals(1, scheduler.cancelledCount)
        assertNull(handler.activeArrivedStopName)

        // 重複點擊或計時器遲到都不得二次觸發
        assertFalse(handler.continueNow())
        scheduler.firePending()
        assertEquals(1, continueCalls)
    }

    @Test
    fun finalDestinationArrival_emitsArrivedAndClearsPendingTimers() {
        val scheduler = FakeScheduler()
        var continueCalls = 0

        val handler = NavsdkWaypointArrivalHandler(
            scheduleDelayed = scheduler::schedule,
            onContinueToNextDestination = { continueCalls++ },
            onStateChanged = { _, _ -> },
            nowProvider = { 99_000L },
        )

        handler.setStops(listOf(Destination("中途站", GeoPoint(24.69, 120.88))))
        handler.onArrival(isFinalDestination = false, waypointTitle = "中途站", finalDestName = "終點站")

        val finalOutcome = handler.onArrival(
            isFinalDestination = true,
            waypointTitle = "終點站",
            finalDestName = "終點站",
        )
        assertTrue(finalOutcome is NavsdkWaypointArrivalHandler.ArrivalOutcome.FinalDestination)
        val finalState = (finalOutcome as NavsdkWaypointArrivalHandler.ArrivalOutcome.FinalDestination).guidance
        assertEquals(GuidanceState.Phase.ARRIVED, finalState.phase)
        assertEquals("終點站", finalState.roadName)
        assertEquals(0, finalState.remainingWaypointCount)
        assertTrue(handler.getRemainingStops().isEmpty())
        assertEquals(0, continueCalls)
        assertEquals(1, scheduler.cancelledCount)
    }

    @Test
    fun m5_duplicateArrivalBeforeAutoContinueCompletes_doesNotDropNextStop() {
        val scheduler = FakeScheduler()
        var continueCalls = 0
        val handler = NavsdkWaypointArrivalHandler(
            scheduleDelayed = scheduler::schedule,
            onContinueToNextDestination = { continueCalls++ },
            onStateChanged = { _, _ -> },
        )

        val stop1 = Destination("中油加油站", GeoPoint(24.69, 120.88))
        val stop2 = Destination("全家超商", GeoPoint(24.71, 120.89))
        handler.setStops(listOf(stop1, stop2))

        // 第一次抵達中油加油站：移除 stop1，保留 stop2，排程 3 秒續行
        handler.onArrival(isFinalDestination = false, waypointTitle = "中油加油站", finalDestName = "新竹火車站")
        assertEquals(listOf(stop2), handler.getRemainingStops())
        assertEquals("中油加油站", handler.activeArrivedStopName)

        // 3 秒倒數尚未完成前，重複收到抵達事件（無論相同標題或空標題）皆不可誤刪 stop2
        handler.onArrival(isFinalDestination = false, waypointTitle = "中油加油站", finalDestName = "新竹火車站")
        handler.onArrival(isFinalDestination = false, waypointTitle = null, finalDestName = "新竹火車站")
        assertEquals("3 秒續行完成前不得誤刪下一站", listOf(stop2), handler.getRemainingStops())
        assertEquals("不得取消原本 3 秒倒數", 0, scheduler.cancelledCount)
        assertEquals("中油加油站", handler.activeArrivedStopName)

        // 3 秒到期後準時續行一次
        scheduler.firePending()
        assertEquals(1, continueCalls)
        assertEquals(listOf(stop2), handler.getRemainingStops())
        assertNull(handler.activeArrivedStopName)
    }

    @Test
    fun m5_duplicateArrivalForSameStopAfterAutoContinue_doesNotDropNextStop() {
        val scheduler = FakeScheduler()
        var continueCalls = 0
        val handler = NavsdkWaypointArrivalHandler(
            scheduleDelayed = scheduler::schedule,
            onContinueToNextDestination = { continueCalls++ },
            onStateChanged = { _, _ -> },
        )

        val stop1 = Destination("中油加油站", GeoPoint(24.69, 120.88))
        val stop2 = Destination("全家超商", GeoPoint(24.71, 120.89))
        handler.setStops(listOf(stop1, stop2))

        handler.onArrival(isFinalDestination = false, waypointTitle = "中油加油站", finalDestName = "新竹火車站")
        scheduler.firePending()
        assertEquals(1, continueCalls)
        assertEquals(listOf(stop2), handler.getRemainingStops())

        // 剛續行完後 SDK 又重複回報同一站「中油加油站」抵達：不可 fallback 誤刪 stop2
        handler.onArrival(isFinalDestination = false, waypointTitle = "中油加油站", finalDestName = "新竹火車站")
        assertEquals("同一站重複抵達不可誤刪下一站", listOf(stop2), handler.getRemainingStops())
        assertEquals("重複抵達不可再次排程續行", 1, continueCalls)
        assertNull(scheduler.pendingAction)

        // 接著真正抵達第二站「全家超商」時應正常移除並排程續行
        handler.onArrival(isFinalDestination = false, waypointTitle = "全家超商", finalDestName = "新竹火車站")
        assertTrue(handler.getRemainingStops().isEmpty())
        scheduler.firePending()
        assertEquals(2, continueCalls)
    }
}
