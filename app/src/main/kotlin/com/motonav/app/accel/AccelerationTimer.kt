package com.motonav.app.accel

import com.motonav.app.core.model.GeoFix
import kotlin.math.roundToLong

/** 加速計時結果。時間以毫秒保存，顯示時再四捨五入到 0.1 秒。 */
data class AccelRun(
    val startedAtEpochMs: Long,
    val zeroToSixtyMs: Long?,
    val zeroToHundredMs: Long?,
)

sealed interface AccelTimerState {
    /** 未啟用。 */
    data object Idle : AccelTimerState

    /** 已按下按鍵，等待車速降到靜止門檻以下。 */
    data object WaitingForStop : AccelTimerState

    /** 已靜止，車速一超過門檻即起算。 */
    data object Ready : AccelTimerState

    data class Running(val elapsedMs: Long, val speedKmh: Float, val zeroToSixtyMs: Long?) : AccelTimerState

    /** 抵達 100 km/h。 */
    data class Completed(val run: AccelRun) : AccelTimerState

    /** 未完成。若已過 60 km/h，[partial] 保留 0–60 成績。 */
    data class Incomplete(val reason: Reason, val partial: AccelRun?) : AccelTimerState

    enum class Reason { STOPPED, TIMEOUT, GPS_LOST }
}

/**
 * 0–60、0–100 km/h 加速計時狀態機（純邏輯，不依賴 Android）。
 *
 * - 車速 ≤ [stationaryKmh] 視為靜止；由靜止升過門檻的瞬間（相鄰兩點線性內插）為起點。
 * - 抵達 60／100 km/h 的時間同樣在相鄰兩點間線性內插。
 * - 起算後回到靜止、超過 [timeoutMs] 或定位間隔超過 [maxFixGapMs] 即判定未完成。
 */
class AccelerationTimer(
    private val stationaryKmh: Float = 3f,
    private val timeoutMs: Long = 60_000L,
    private val maxFixGapMs: Long = 2_500L,
) {
    var state: AccelTimerState = AccelTimerState.Idle
        private set

    private var lastTimeMs = 0L
    private var lastSpeedKmh = 0f
    private var startMs = 0L
    private var sixtyMs: Long? = null

    fun arm() {
        state = AccelTimerState.WaitingForStop
        sixtyMs = null
    }

    fun cancel() {
        state = AccelTimerState.Idle
    }

    /** 餵入定位；無車速或時間倒退的點會被忽略。回傳更新後的狀態。 */
    fun onFix(fix: GeoFix): AccelTimerState {
        val speed = fix.speedKmh ?: return state
        val time = fix.timeMs
        when (val current = state) {
            AccelTimerState.Idle, is AccelTimerState.Completed, is AccelTimerState.Incomplete -> return state
            AccelTimerState.WaitingForStop -> {
                if (speed <= stationaryKmh) state = AccelTimerState.Ready
            }
            AccelTimerState.Ready -> {
                if (time <= lastTimeMs) return state
                if (speed > stationaryKmh) {
                    startMs = if (time - lastTimeMs > maxFixGapMs) {
                        time
                    } else {
                        crossingTime(lastTimeMs, lastSpeedKmh, time, speed, stationaryKmh)
                    }
                    sixtyMs = null
                    state = AccelTimerState.Running(time - startMs, speed, null)
                    advance(lastTimeMs, lastSpeedKmh, time, speed)
                }
            }
            is AccelTimerState.Running -> {
                if (time <= lastTimeMs) return state
                if (time - lastTimeMs > maxFixGapMs) {
                    state = incomplete(AccelTimerState.Reason.GPS_LOST)
                } else {
                    state = current.copy(elapsedMs = time - startMs, speedKmh = speed)
                    advance(lastTimeMs, lastSpeedKmh, time, speed)
                }
            }
        }
        lastTimeMs = time
        lastSpeedKmh = speed
        return state
    }

    /** 沒有新定位時也要能逾時；[nowMs] 須與定位時間同一時基。 */
    fun onTick(nowMs: Long): AccelTimerState {
        if (state is AccelTimerState.Running && nowMs - startMs > timeoutMs) {
            state = incomplete(AccelTimerState.Reason.TIMEOUT)
        }
        return state
    }

    private fun advance(t0: Long, v0: Float, t1: Long, v1: Float) {
        if (sixtyMs == null && v0 < SIXTY && v1 >= SIXTY) {
            sixtyMs = crossingTime(t0, v0, t1, v1, SIXTY) - startMs
        }
        if (v0 < HUNDRED && v1 >= HUNDRED) {
            val hundred = crossingTime(t0, v0, t1, v1, HUNDRED) - startMs
            if (hundred <= timeoutMs) {
                state = AccelTimerState.Completed(AccelRun(startMs, sixtyMs, hundred))
                return
            }
        }
        val running = state as AccelTimerState.Running
        state = when {
            v1 <= stationaryKmh -> incomplete(AccelTimerState.Reason.STOPPED)
            t1 - startMs > timeoutMs -> incomplete(AccelTimerState.Reason.TIMEOUT)
            else -> running.copy(zeroToSixtyMs = sixtyMs)
        }
    }

    private fun incomplete(reason: AccelTimerState.Reason): AccelTimerState.Incomplete {
        val sixty = sixtyMs?.takeIf { it <= timeoutMs }
        return AccelTimerState.Incomplete(reason, sixty?.let { AccelRun(startMs, it, null) })
    }

    private companion object {
        const val SIXTY = 60f
        const val HUNDRED = 100f

        fun crossingTime(t0: Long, v0: Float, t1: Long, v1: Float, target: Float): Long {
            if (v1 <= v0) return t1
            val ratio = ((target - v0) / (v1 - v0)).coerceIn(0f, 1f)
            return t0 + ((t1 - t0) * ratio.toDouble()).roundToLong()
        }
    }
}
