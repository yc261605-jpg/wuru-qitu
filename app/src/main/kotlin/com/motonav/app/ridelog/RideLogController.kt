package com.motonav.app.ridelog

import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.RideKind
import com.motonav.app.core.model.RideRecord
import com.motonav.app.core.model.RideTrackAccumulator
import com.motonav.app.core.model.RideTrackSimplifier
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * v1.8.0：每日騎乘紀錄控制器。
 * - 「記錄騎乘」開關開啟時，開始導航或巡航即開始記錄，結束行程時存成一筆。
 * - 只吃真實定位（[fixes] 應傳入 realLatestFix），模擬演練不會被記錄。
 * - 太短的行程（距離 < [minDistanceM] 或時間 < [minDurationMs]）不存，避免誤觸產生雜訊紀錄。
 * - 進行中的紀錄只在記憶體；App 被系統強制結束時該趟不會保存。
 */
class RideLogController(
    private val fixes: StateFlow<GeoFix?>,
    private val scope: CoroutineScope,
    private val isEnabled: () -> Boolean,
    private val save: suspend (RideRecord) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val minDistanceM: Double = 50.0,
    private val minDurationMs: Long = 60_000L,
) {
    private class ActiveRide(val kind: RideKind, val startMs: Long) {
        val accumulator = RideTrackAccumulator()
        var lastFixTimeMs: Long? = null
    }

    private val lock = Any()
    private var active: ActiveRide? = null
    private var job: Job? = null
    private val pendingSaves = mutableSetOf<Job>()

    val isRecording: Boolean
        get() = synchronized(lock) { active != null }

    fun onTripStarted(kind: RideKind): Unit = synchronized(lock) {
        onTripStopped()
        if (!isEnabled()) return
        val ride = ActiveRide(kind, clock())
        active = ride
        job = scope.launch {
            fixes.filterNotNull().collect { fix ->
                synchronized(lock) {
                    if (active !== ride || !isEnabled()) return@synchronized
                    if (ride.lastFixTimeMs == fix.timeMs) return@synchronized
                    // 開始記錄前的舊定位不算
                    if (fix.timeMs < ride.startMs - STALE_FIX_TOLERANCE_MS) return@synchronized
                    ride.lastFixTimeMs = fix.timeMs
                    ride.accumulator.onFix(fix)
                }
            }
        }
    }

    fun onRecordingDisabled() = synchronized(lock) {
        discardActiveRide()
        val queued = pendingSaves.toList()
        pendingSaves.clear()
        queued.forEach { it.cancel() }
    }

    fun onTripStopped(): Unit = synchronized(lock) {
        val ride = discardActiveRide() ?: return
        if (!isEnabled()) return
        val record = buildRecord(ride, clock()) ?: return
        val saveJob = scope.launch(start = CoroutineStart.LAZY) {
            if (isEnabled()) runCatching { save(record) }
        }
        pendingSaves.add(saveJob)
        saveJob.invokeOnCompletion { synchronized(lock) { pendingSaves.remove(saveJob) } }
        saveJob.start()
        Unit
    }

    private fun discardActiveRide(): ActiveRide? {
        val ride = active
        active = null
        job?.cancel()
        job = null
        return ride
    }

    private fun buildRecord(ride: ActiveRide, endMs: Long): RideRecord? {
        val acc = ride.accumulator
        val durationMs = endMs - ride.startMs
        if (acc.distanceM < minDistanceM || durationMs < minDurationMs) return null
        if (acc.pointCount == 0) return null
        return RideRecord(
            id = idFactory(),
            kind = ride.kind,
            startMs = ride.startMs,
            endMs = endMs,
            distanceM = acc.distanceM,
            maxSpeedKmh = acc.maxSpeedKmh,
            track = RideTrackSimplifier.simplify(acc.rawTrack()),
        )
    }

    private companion object {
        const val STALE_FIX_TOLERANCE_MS = 5_000L
    }
}
