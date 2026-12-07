package com.motonav.app.ui.hud

import com.motonav.app.ui.hud.RacingHudGaugeMath.computeLitLedSegments
import com.motonav.app.ui.hud.RacingHudGaugeMath.computeSpeedArcSweepFraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.5.0 T4：神盾 HUD 220° 弧形時速光條與 24 格 LED 倒數條的純邏輯 */
class RacingHudGaugeMathTest {

    @Test
    fun 常數符合規格() {
        assertEquals(140f, RacingHudGaugeMath.MAX_GAUGE_SPEED_KMH, 0f)
        assertEquals(0.85f, RacingHudGaugeMath.OVERSPEED_MIN_SWEEP, 0f)
        assertEquals(24, RacingHudGaugeMath.DEFAULT_LED_SEGMENTS)
    }

    @Test
    fun 弧形_無車速或零或負值回0() {
        assertEquals(0f, computeSpeedArcSweepFraction(null, 50, isOverspeed = false), 0f)
        assertEquals(0f, computeSpeedArcSweepFraction(0, 50, isOverspeed = false), 0f)
        assertEquals(0f, computeSpeedArcSweepFraction(-12, 50, isOverspeed = false), 0f)
        // 即使標記超速，無有效車速也不點亮
        assertEquals(0f, computeSpeedArcSweepFraction(null, 40, isOverspeed = true), 0f)
        assertEquals(0f, computeSpeedArcSweepFraction(0, 40, isOverspeed = true), 0f)
    }

    @Test
    fun 弧形_一般車速依140換算並夾在1() {
        assertEquals(0.5f, computeSpeedArcSweepFraction(70, 80, isOverspeed = false), 1e-6f)
        assertEquals(1.0f, computeSpeedArcSweepFraction(140, null, isOverspeed = false), 1e-6f)
        assertEquals(1.0f, computeSpeedArcSweepFraction(180, 110, isOverspeed = false), 1e-6f)
        assertEquals(0.25f, computeSpeedArcSweepFraction(35, null, isOverspeed = false), 1e-6f)
    }

    @Test
    fun 弧形_低速限超速強制拉升至085以上() {
        // 限速 40 騎 50：50/140 ≈ 0.357 → 超速至少 0.85
        val sweep = computeSpeedArcSweepFraction(50, 40, isOverspeed = true)
        assertTrue("sweep=$sweep", sweep >= 0.85f)
        assertEquals(0.85f, sweep, 1e-6f)
        // 高速超速沿用原比例（> 0.85）
        assertEquals(1.0f, computeSpeedArcSweepFraction(150, 110, isOverspeed = true), 1e-6f)
        assertEquals(126f / 140f, computeSpeedArcSweepFraction(126, 110, isOverspeed = true), 1e-6f)
    }

    @Test
    fun LED_基本比例() {
        assertEquals(0, computeLitLedSegments(0f))
        assertEquals(12, computeLitLedSegments(0.5f))
        assertEquals(24, computeLitLedSegments(1.0f))
        assertEquals(6, computeLitLedSegments(0.25f))
    }

    @Test
    fun LED_負值與超過1安全夾緊() {
        assertEquals(0, computeLitLedSegments(-0.3f))
        assertEquals(24, computeLitLedSegments(1.7f))
        assertEquals(10, computeLitLedSegments(2f, totalSegments = 10))
    }

    @Test
    fun LED_格數小於等於0回0() {
        assertEquals(0, computeLitLedSegments(0.5f, totalSegments = 0))
        assertEquals(0, computeLitLedSegments(1f, totalSegments = -4))
    }
}
