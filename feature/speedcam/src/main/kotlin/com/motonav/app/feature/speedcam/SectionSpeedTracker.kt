package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.ResolvedSectionSpec
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamera
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * M3-T2 區間測速狀態機（純 Kotlin）：以 [GeoFix.timeMs] 為時間基準；
 * GPS 中斷時由 [onClockTick] 以末速推估距離，讓寬限秒數與進度持續更新。
 */
class SectionSpeedTracker {

    private class Session(
        val camera: SpeedCamera,
        val spec: ResolvedSectionSpec,
        val enteredAtMs: Long,
        var nowMs: Long,
        var anchor: GeoPoint,
        var lastGoodFixAtMs: Long,
        var lastValidSpeedMps: Double,
        var smoothedSpeedKmh: Double,
    ) {
        var confirmedDistanceM = 0.0
        var estimatedGapM = 0.0
        var stationarySinceMs: Long? = null
        var overSinceMs: Long? = null
        var isOverspeed = false
        var lastOverspeedEventAtMs = 0L

        val minLegalDurationSec: Int?
            get() = spec.lengthMeters?.let { ceil(it / (camera.speedLimitKmh / 3.6) - 1e-9).toInt() }
    }

    private class Completion(val camera: SpeedCamera, val atMs: Long)

    private var session: Session? = null
    private var lastCompletion: Completion? = null

    var state: ActiveSectionSpeedState? = null
        @Synchronized get
        private set

    /** [CameraMatchEngine] 通過一支測速點時呼叫；非區間點忽略。 */
    @Synchronized
    fun onCameraPassed(camera: SpeedCamera, fix: GeoFix): List<SectionSpeedEvent> {
        if (!camera.isSectionSpeed || camera.speedLimitKmh <= 0) return emptyList()
        val current = session
        if (current != null) {
            return if (isPairedEnd(current, camera)) complete(current, camera.id) else emptyList()
        }
        if (isEndOfJustCompleted(camera, fix.timeMs)) return emptyList()

        val bearing = fix.bearingDeg ?: GeoMath.bearingDegrees(camera.point, fix.point).toFloat()
        val speedMps = (fix.speedMps ?: 0f).toDouble()
        val created = Session(
            camera = camera,
            spec = SectionSpeedLengthResolver.resolve(camera, bearing),
            enteredAtMs = fix.timeMs,
            nowMs = fix.timeMs,
            anchor = fix.point,
            lastGoodFixAtMs = fix.timeMs,
            lastValidSpeedMps = speedMps,
            smoothedSpeedKmh = speedMps * 3.6,
        )
        session = created
        val snapshot = snapshot(created)
        state = snapshot
        return listOf(SectionSpeedEvent.Entered(snapshot))
    }

    @Synchronized
    fun onFix(fix: GeoFix): List<SectionSpeedEvent> {
        val s = session ?: return emptyList()
        if (fix.timeMs <= s.lastGoodFixAtMs) return emptyList()
        s.nowMs = maxOf(s.nowMs, fix.timeMs)
        if (fix.accuracyM > MAX_ACCURACY_M) return evaluate(s)

        val gapMs = fix.timeMs - s.lastGoodFixAtMs
        val deltaM = GeoMath.distanceMeters(s.anchor, fix.point)
        val speedMps = fix.speedMps?.toDouble() ?: (deltaM / (gapMs / 1000.0))
        val speedKmh = speedMps * 3.6
        val recoveringFromGap = gapMs > GPS_GAP_MS && s.lastValidSpeedMps >= MIN_DEAD_RECKONING_MPS

        if (recoveringFromGap) {
            // 出隧道：以最後有效點到目前位置的實際距離校正推估值
            s.confirmedDistanceM += minOf(deltaM, s.lastValidSpeedMps * (gapMs / 1000.0) * GAP_DISTANCE_CAP_FACTOR)
        } else if (speedKmh >= MIN_MOVING_KMH && deltaM / (gapMs / 1000.0) * 3.6 <= MAX_IMPLIED_KMH) {
            s.confirmedDistanceM += deltaM
        }
        s.estimatedGapM = 0.0
        s.anchor = fix.point
        s.lastGoodFixAtMs = fix.timeMs
        s.lastValidSpeedMps = speedMps
        s.smoothedSpeedKmh = (s.smoothedSpeedKmh + speedKmh) / 2.0
        s.stationarySinceMs = if (speedKmh < MIN_MOVING_KMH) s.stationarySinceMs ?: fix.timeMs else null

        val fromStartM = GeoMath.distanceMeters(s.camera.point, fix.point)
        if (fromStartM > (s.spec.lengthMeters ?: OPEN_ENDED_CORRIDOR_M) + OFF_CORRIDOR_MARGIN_M) {
            return cancelSession(s, SectionSpeedEvent.CancelReason.OFF_CORRIDOR)
        }
        return evaluate(s)
    }

    /** 1 Hz 時鐘滴答；[nowMs] 須與 [GeoFix.timeMs] 同一時間基準。 */
    @Synchronized
    fun onClockTick(nowMs: Long): List<SectionSpeedEvent> {
        val s = session ?: return emptyList()
        if (nowMs <= s.nowMs) return emptyList()
        s.nowMs = nowMs
        val gapMs = nowMs - s.lastGoodFixAtMs
        if (gapMs > GPS_GAP_MS && s.lastValidSpeedMps >= MIN_DEAD_RECKONING_MPS) {
            s.estimatedGapM = s.lastValidSpeedMps * (gapMs / 1000.0)
        }
        return evaluate(s)
    }

    @Synchronized
    fun routeStillCoversSection(
        original: CameraRoadMatcher,
        replacement: CameraRoadMatcher,
        current: GeoPoint,
        end: GeoPoint?,
        roads: List<CameraRoadMatcher.RoadSpan>,
    ): Boolean {
        val active = session ?: return false
        val finish = end ?: return false
        val oldCurrent = original.project(current) ?: return false
        val oldEnd = original.project(finish) ?: return false
        val newCurrent = replacement.project(current) ?: return false
        val newEnd = replacement.project(finish) ?: return false
        val endRoad = CameraRoadMatcher.sameRoad(active.camera.address, CameraRoadMatcher.roadAt(roads, newEnd.distanceAlongM))
        if (endRoad == false) return false
        // 終點測速點本身可能設在路側：路名相同或無法判斷時容許離中心線 30 m
        if (newEnd.offsetM > REROUTE_SECTION_END_OFFSET_M ||
            newCurrent.offsetM > REROUTE_SECTION_OFFSET_M ||
            newEnd.distanceAlongM <= newCurrent.distanceAlongM ||
            oldEnd.distanceAlongM <= oldCurrent.distanceAlongM
        ) return false
        var distance = oldCurrent.distanceAlongM + REROUTE_SECTION_SAMPLE_M
        var previousProgress = newCurrent.distanceAlongM
        while (distance < oldEnd.distanceAlongM) {
            val overlap = original.pointAt(distance)?.let(replacement::project) ?: return false
            if (overlap.offsetM > REROUTE_SECTION_OFFSET_M ||
                overlap.distanceAlongM !in previousProgress..newEnd.distanceAlongM ||
                CameraRoadMatcher.sameRoad(
                    active.camera.address,
                    CameraRoadMatcher.roadAt(roads, overlap.distanceAlongM),
                ) == false
            ) return false
            previousProgress = overlap.distanceAlongM
            distance += REROUTE_SECTION_SAMPLE_M
        }
        return true
    }

    @Synchronized
    fun cancel(reason: SectionSpeedEvent.CancelReason): List<SectionSpeedEvent> {
        val s = session ?: return emptyList()
        return cancelSession(s, reason)
    }

    @Synchronized
    fun reset() {
        session = null
        lastCompletion = null
        state = null
    }

    private fun evaluate(s: Session): List<SectionSpeedEvent> {
        val length = s.spec.lengthMeters
        if (length != null) {
            // 純推估值需超出全長一定餘裕才結算，避免隧道內塞車時提早播「已通過」
            val reached = s.confirmedDistanceM >= length ||
                (s.estimatedGapM > 0.0 && s.confirmedDistanceM + s.estimatedGapM >= length * ESTIMATED_COMPLETE_FACTOR)
            if (reached) return complete(s, endCameraId = null)
        }
        val elapsedSec = elapsedSec(s)
        val timeoutSec = maxOf((s.minLegalDurationSec ?: 0) * 3, MIN_TIMEOUT_SEC)
        if (elapsedSec > timeoutSec) return cancelSession(s, SectionSpeedEvent.CancelReason.TIMEOUT)
        val stationarySince = s.stationarySinceMs
        if (stationarySince != null && s.nowMs - stationarySince >= IDLE_CANCEL_MS) {
            return cancelSession(s, SectionSpeedEvent.CancelReason.IDLE_STOPPED)
        }

        val events = mutableListOf<SectionSpeedEvent>()
        var becameOverspeed = false
        var cleared = false
        if (!isStabilizing(s)) {
            val average = rawAverageKmh(s)
            val limit = s.camera.speedLimitKmh
            if (average > limit + OVERSPEED_TOLERANCE_KMH) {
                val since = s.overSinceMs ?: s.nowMs.also { s.overSinceMs = it }
                if (!s.isOverspeed && s.nowMs - since >= OVERSPEED_CONFIRM_MS) {
                    s.isOverspeed = true
                    becameOverspeed = true
                }
            } else {
                s.overSinceMs = null
                if (s.isOverspeed && average <= limit - OVERSPEED_RELEASE_KMH) {
                    s.isOverspeed = false
                    cleared = true
                }
            }
        }
        val snapshot = snapshot(s)
        state = snapshot
        val repeatDue = s.isOverspeed &&
            s.nowMs - s.lastOverspeedEventAtMs >= SpeechArbiter.SECTION_OVERSPEED_COOLDOWN_MS
        if (becameOverspeed || repeatDue) {
            s.lastOverspeedEventAtMs = s.nowMs
            events.add(SectionSpeedEvent.AverageOverspeed(snapshot))
        }
        if (cleared) events.add(SectionSpeedEvent.AverageOverspeedCleared(s.camera.id))
        return events
    }

    private fun snapshot(s: Session): ActiveSectionSpeedState {
        val length = s.spec.lengthMeters
        val traveled = s.confirmedDistanceM + s.estimatedGapM
        val elapsedSec = elapsedSec(s)
        val remaining = length?.let { (it - traveled).coerceAtLeast(0.0).roundToInt() }
        val minLegal = s.minLegalDurationSec
        val grace = minLegal?.let { (it - elapsedSec).coerceAtLeast(0) }
        val stabilizing = isStabilizing(s)
        val limit = s.camera.speedLimitKmh
        val recommended = if (remaining != null && remaining > RECOMMEND_MIN_REMAINING_M && grace != null && grace > 0) {
            ((remaining / grace.toDouble()) * 3.6).toInt().coerceIn(minOf(RECOMMEND_MIN_KMH, limit), limit)
        } else {
            null
        }
        return ActiveSectionSpeedState(
            camera = s.camera,
            speedLimitKmh = limit,
            sectionLengthM = length,
            lengthSource = s.spec.source,
            enteredAtMs = s.enteredAtMs,
            elapsedSec = elapsedSec,
            traveledDistanceM = traveled.roundToInt(),
            remainingDistanceM = remaining,
            minLegalDurationSec = minLegal,
            graceRemainingSec = grace,
            averageSpeedKmh = (if (stabilizing) s.smoothedSpeedKmh else rawAverageKmh(s)).roundToInt(),
            recommendedMaxSpeedKmh = recommended,
            isStabilizing = stabilizing,
            isAverageOverspeed = s.isOverspeed,
            isTunnelEstimated = s.estimatedGapM > 0.0,
            progressFraction = length?.let { (traveled / it).coerceIn(0.0, 1.0).toFloat() } ?: 0f,
        )
    }

    private fun elapsedSec(s: Session): Int = ((s.nowMs - s.enteredAtMs) / 1000L).toInt()

    private fun rawAverageKmh(s: Session): Double {
        val seconds = (s.nowMs - s.enteredAtMs) / 1000.0
        if (seconds <= 0.0) return 0.0
        return (s.confirmedDistanceM + s.estimatedGapM) / seconds * 3.6
    }

    private fun isStabilizing(s: Session): Boolean =
        s.nowMs - s.enteredAtMs < STABILIZE_MS || s.confirmedDistanceM + s.estimatedGapM < STABILIZE_DISTANCE_M

    private fun isPairedEnd(s: Session, other: SpeedCamera): Boolean {
        val length = s.spec.lengthMeters ?: return false
        return other.id != s.camera.id &&
            other.city == s.camera.city &&
            s.confirmedDistanceM + s.estimatedGapM >= length * PAIRED_END_MIN_PROGRESS &&
            GeoMath.distanceMeters(s.camera.point, other.point) >= length * PAIRED_END_MIN_SPAN
    }

    /** 里程先到全長、隨後才經過反向列的終點點位時，不可又當成新區間起點。 */
    private fun isEndOfJustCompleted(camera: SpeedCamera, nowMs: Long): Boolean {
        val done = lastCompletion ?: return false
        return nowMs - done.atMs <= PAIRED_END_GRACE_MS &&
            camera.id != done.camera.id &&
            camera.city == done.camera.city &&
            SectionMileageParser.rangesOverlap(done.camera.address, camera.address)
    }

    private fun complete(s: Session, endCameraId: Long?): List<SectionSpeedEvent> {
        val event = SectionSpeedEvent.Completed(
            camera = s.camera,
            finalAverageSpeedKmh = rawAverageKmh(s).roundToInt(),
            elapsedSec = elapsedSec(s),
            endCameraId = endCameraId,
        )
        lastCompletion = Completion(s.camera, s.nowMs)
        session = null
        state = null
        return listOf(event)
    }

    private fun cancelSession(s: Session, reason: SectionSpeedEvent.CancelReason): List<SectionSpeedEvent> {
        session = null
        state = null
        return listOf(SectionSpeedEvent.Cancelled(s.camera.id, reason))
    }

    companion object {
        private const val REROUTE_SECTION_OFFSET_M = 15.0
        private const val REROUTE_SECTION_END_OFFSET_M = CameraRoadMatcher.DIRECTED_OFFSET_M
        private const val REROUTE_SECTION_SAMPLE_M = 50.0
        private const val MAX_ACCURACY_M = 50f
        private const val MIN_MOVING_KMH = 3.0
        private const val MAX_IMPLIED_KMH = 220.0
        private const val GPS_GAP_MS = 2_500L
        private const val MIN_DEAD_RECKONING_MPS = 4.0
        private const val GAP_DISTANCE_CAP_FACTOR = 1.4
        private const val ESTIMATED_COMPLETE_FACTOR = 1.15
        private const val STABILIZE_MS = 5_000L
        private const val STABILIZE_DISTANCE_M = 50.0
        private const val OVERSPEED_TOLERANCE_KMH = 0.5
        private const val OVERSPEED_RELEASE_KMH = 2.0
        private const val OVERSPEED_CONFIRM_MS = 1_000L
        private const val RECOMMEND_MIN_REMAINING_M = 30
        private const val RECOMMEND_MIN_KMH = 20
        private const val MIN_TIMEOUT_SEC = 900
        private const val IDLE_CANCEL_MS = 300_000L
        private const val OPEN_ENDED_CORRIDOR_M = 15_000
        private const val OFF_CORRIDOR_MARGIN_M = 1_500
        private const val PAIRED_END_MIN_PROGRESS = 0.6
        private const val PAIRED_END_MIN_SPAN = 0.5
        private const val PAIRED_END_GRACE_MS = 120_000L
    }
}
