package com.motonav.app.accel

import com.motonav.app.accel.AccelTimerState.Reason
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccelerationTimerTest {

    private val base = 1_700_000_000_000L

    private fun fix(ms: Long, kmh: Float?) =
        GeoFix(GeoPoint(24.0, 120.0), null, kmh?.let { it / 3.6f }, 5f, base + ms)

    private fun AccelerationTimer.feed(vararg samples: Pair<Long, Float?>): AccelTimerState {
        samples.forEach { (ms, kmh) -> onFix(fix(ms, kmh)) }
        return state
    }

    private fun armedReady(): AccelerationTimer = AccelerationTimer().apply {
        arm()
        feed(0L to 0f)
    }

    @Test
    fun 等加速每秒十公里時以內插計出起點與兩段成績() {
        val timer = armedReady()
        val samples = (1L..10L).map { it * 1000 to it * 10f }.toTypedArray()

        val done = timer.feed(*samples) as AccelTimerState.Completed

        assertEquals(base + 300, done.run.startedAtEpochMs)
        assertEquals(5_700L, done.run.zeroToSixtyMs)
        assertEquals(9_700L, done.run.zeroToHundredMs)
    }

    @Test
    fun 取樣跨越門檻時在兩點之間線性內插() {
        val timer = armedReady()

        val running = timer.feed(1000L to 50f, 2000L to 70f) as AccelTimerState.Running

        // 起點 0→50 km/h 跨 3 km/h 於 60 ms；60 km/h 位於 50→70 中點 1500 ms
        assertEquals(1_440L, running.zeroToSixtyMs)
        assertEquals(1_940L, running.elapsedMs)
    }

    @Test
    fun 按下時仍在移動會先等到靜止才待命() {
        val timer = AccelerationTimer()
        timer.arm()

        assertEquals(AccelTimerState.WaitingForStop, timer.feed(0L to 30f, 1000L to 12f))
        assertEquals(AccelTimerState.Ready, timer.feed(2000L to 3f))
        assertTrue(timer.feed(3000L to 20f) is AccelTimerState.Running)
    }

    @Test
    fun 過六十後停下保留零到六十並判定未完成() {
        val timer = armedReady()

        val result = timer.feed(1000L to 30f, 2000L to 66f, 3000L to 40f, 4000L to 2f)

        result as AccelTimerState.Incomplete
        assertEquals(Reason.STOPPED, result.reason)
        assertEquals(1_733L, result.partial?.zeroToSixtyMs)
        assertNull(result.partial?.zeroToHundredMs)
    }

    @Test
    fun 六十秒內未達目標以逾時結束() {
        val timer = armedReady()
        timer.feed(1000L to 20f, 2000L to 30f)

        assertTrue(timer.onTick(base + 59_000) is AccelTimerState.Running)
        val result = timer.onTick(base + 61_000) as AccelTimerState.Incomplete

        assertEquals(Reason.TIMEOUT, result.reason)
        assertNull(result.partial)
    }

    @Test
    fun 定位中斷超過門檻判定未完成() {
        val timer = armedReady()

        val result = timer.feed(1000L to 20f, 5000L to 70f) as AccelTimerState.Incomplete

        assertEquals(Reason.GPS_LOST, result.reason)
        assertNull(result.partial)
    }

    @Test
    fun 無車速與時間倒退的定位被忽略() {
        val timer = armedReady()
        timer.feed(1000L to 20f)
        val before = timer.state

        timer.feed(1500L to null, 900L to 90f)

        assertEquals(before, timer.state)
    }

    @Test
    fun 取消後回到未啟用且不再計時() {
        val timer = armedReady()
        timer.feed(1000L to 20f)
        timer.cancel()

        assertEquals(AccelTimerState.Idle, timer.feed(2000L to 70f))
    }

    @Test
    fun 歷史紀錄標示兩項最佳成績並可刪除() {
        val history = AccelHistory()
            .add(AccelRun(1, 5_200, 10_100))
            .add(AccelRun(2, 4_900, null))
            .add(AccelRun(3, 5_000, 9_800))
            .add(AccelRun(4, null, null))

        assertEquals(listOf(3L, 2L, 1L), history.records.map { it.id })
        assertEquals(2L, history.bestSixtyId)
        assertEquals(3L, history.bestHundredId)

        val trimmed = history.delete(2)
        assertEquals(3L, trimmed.bestSixtyId)
        assertEquals(4L, trimmed.add(AccelRun(5, 6_000, null)).records.first().id)
    }

    @Test
    fun 成績四捨五入到零點一秒() {
        assertEquals("4.8", AccelFormat.seconds(4_849))
        assertEquals("4.9", AccelFormat.seconds(4_850))
        assertEquals("10.0", AccelFormat.seconds(9_950))
        assertEquals("—", AccelFormat.seconds(null))
    }

    @Test
    fun 語音播報完成與未完成的成績() {
        assertEquals(
            "六十 5.7 秒，一百 9.7 秒",
            AccelFormat.announcement(AccelTimerState.Completed(AccelRun(0, 5_700, 9_700))),
        )
        assertEquals(
            "六十 4.2 秒，一百未完成",
            AccelFormat.announcement(AccelTimerState.Incomplete(Reason.TIMEOUT, AccelRun(0, 4_200, null))),
        )
        assertEquals("未完成", AccelFormat.announcement(AccelTimerState.Incomplete(Reason.STOPPED, null)))
        assertNull(AccelFormat.announcement(AccelTimerState.Ready))
    }
}
