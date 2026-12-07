package com.motonav.app.engine.navsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M2-T1：驗證 NavsdkLocationProvider 貼路看門狗（4 秒逾時自動切回 Fused 高精度定位，防貼路中途斷流卡死）。
 */
class NavsdkLocationWatchdogTest {

    @Test
    fun watchdog_blocksFallbackWhileSnappedActive_andReactivatesFusedAfter4sSilence() {
        assertEquals(4_000L, NavsdkLocationProvider.FUSED_FALLBACK_TIMEOUT_MS)

        val watchdog = RoadSnappedWatchdog(
            snappedFallbackTimeoutMs = 3_000L,
            fusedFallbackTimeoutMs = 4_000L,
        )

        // 初始尚未收到任何貼路點 -> 允許啟動備援
        assertTrue(watchdog.shouldActivateFusedFallback(nowElapsedMs = 10_000L))
        assertTrue(watchdog.shouldAcceptFallbackLocation(nowElapsedMs = 10_000L))

        // t=10s 收到貼路點 -> 抑制備援（單一來源不交錯）
        watchdog.onSnappedLocation(elapsedMs = 10_000L)
        assertFalse(watchdog.shouldAcceptFallbackLocation(nowElapsedMs = 12_999L))
        assertFalse(watchdog.shouldActivateFusedFallback(nowElapsedMs = 13_999L))

        // t=13s 收到下一個貼路點 -> 看門狗順延 4 秒至 t=17s
        watchdog.onSnappedLocation(elapsedMs = 13_000L)
        assertFalse(watchdog.shouldActivateFusedFallback(nowElapsedMs = 16_500L))

        // 貼路源中途斷流滿 4 秒（t=17s）-> 必須觸發 Fused 備援並放行備援定位
        assertTrue(watchdog.shouldAcceptFallbackLocation(nowElapsedMs = 16_000L))
        assertTrue(watchdog.shouldActivateFusedFallback(nowElapsedMs = 17_000L))
    }
}
