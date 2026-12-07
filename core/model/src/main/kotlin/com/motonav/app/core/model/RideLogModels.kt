package com.motonav.app.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 騎乘紀錄的顯示方式。 */
enum class RideLogMode(val label: String) { TRIP("單程"), DAY("單日") }

data class RideDay(val date: LocalDate, val rides: List<RideRecord>) {
    val distanceM = rides.sumOf { it.distanceM }
    val durationMs = rides.sumOf { it.durationMs }
    val maxSpeedKmh = rides.maxOf { it.maxSpeedKmh }
    val avgSpeedKmh = if (durationMs == 0L) 0f else (distanceM * 3600 / durationMs).toFloat()

    companion object {
        fun group(records: List<RideRecord>, zone: ZoneId): List<RideDay> =
            records.groupBy { it.localDate(zone) }.toSortedMap(reverseOrder()).map { (date, rides) ->
                RideDay(date, rides.sortedBy { it.startMs })
            }
    }
}

/** 一趟騎乘的種類。 */
enum class RideKind(val label: String) {
    NAVIGATION("導航"),
    CRUISE("巡航"),
}

/**
 * v1.8.0：一趟騎乘紀錄（只存在手機本機，不上傳）。
 * [track] 是簡化後的路線軌跡座標點。
 */
data class RideRecord(
    val id: String,
    val kind: RideKind,
    val startMs: Long,
    val endMs: Long,
    val distanceM: Double,
    val maxSpeedKmh: Float,
    val track: List<GeoPoint>,
) {
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(0L)

    /** 平均時速＝距離 ÷ 騎乘時間 */
    val avgSpeedKmh: Float
        get() = if (durationMs <= 0L) 0f else (distanceM / 1000.0 / (durationMs / 3_600_000.0)).toFloat()

    fun localDate(zone: ZoneId): LocalDate = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
}

/**
 * v1.8.0：騎乘紀錄只保留最近 [RETENTION_DAYS] 天（含今天），超過自動刪除。
 * 以開始時間所在的本地日期判斷：今天往前推 29 天（共 30 個日曆日）以前的紀錄會被刪除。
 */
object RideLogRetention {
    const val RETENTION_DAYS: Int = 30

    fun cutoffMs(nowMs: Long, zone: ZoneId): Long {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return today.minusDays((RETENTION_DAYS - 1).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    fun prune(records: List<RideRecord>, nowMs: Long, zone: ZoneId): List<RideRecord> {
        val cutoff = cutoffMs(nowMs, zone)
        return records.filter { it.startMs >= cutoff }
    }
}

/**
 * v1.8.0：騎乘中逐點累計距離、最高時速與軌跡（純 Kotlin，可單元測試）。
 * - 精度差（> [maxAccuracyM]）的定位點不採用。
 * - 兩點間換算時速超過 [maxPlausibleKmh] 視為定位跳點，不計距離。
 * - 停車時 GPS 漂移：時速低於 [stationaryKmh] 且移動不到 [stationaryJitterM] 不計距離。
 * - 最高時速取「連續三個有效速度的中位數」最大值，單一突波不會被記成最高時速。
 */
class RideTrackAccumulator(
    private val maxAccuracyM: Float = 30f,
    private val maxPlausibleKmh: Float = 250f,
    private val stationaryKmh: Float = 3f,
    private val stationaryJitterM: Double = 8.0,
) {
    private val points = ArrayList<GeoPoint>()
    private val recentSpeeds = ArrayDeque<Float>()
    private var lastAccepted: GeoFix? = null

    var distanceM: Double = 0.0
        private set
    var maxSpeedKmh: Float = 0f
        private set
    val pointCount: Int
        get() = points.size

    fun onFix(fix: GeoFix) {
        if (fix.accuracyM > maxAccuracyM) return
        val prev = lastAccepted
        val speedKmh = fix.speedKmh?.takeIf { it.isFinite() && it >= 0f && it <= maxPlausibleKmh }
        if (prev != null) {
            val dtMs = fix.timeMs - prev.timeMs
            if (dtMs <= 0L) return
            val d = RideGeo.distanceM(prev.point, fix.point)
            val impliedKmh = d / 1000.0 / (dtMs / 3_600_000.0)
            if (impliedKmh > maxPlausibleKmh) return
            val stationary = (speedKmh ?: impliedKmh.toFloat()) < stationaryKmh && d < stationaryJitterM
            if (!stationary) {
                distanceM += d
                points.add(fix.point)
                lastAccepted = fix
            }
        } else {
            points.add(fix.point)
            lastAccepted = fix
        }
        if (speedKmh != null) recordSpeed(speedKmh)
    }

    private fun recordSpeed(kmh: Float) {
        recentSpeeds.addLast(kmh)
        if (recentSpeeds.size > SPEED_WINDOW) recentSpeeds.removeFirst()
        if (recentSpeeds.size == SPEED_WINDOW) {
            val median = recentSpeeds.sorted()[SPEED_WINDOW / 2]
            maxSpeedKmh = max(maxSpeedKmh, median)
        }
    }

    fun rawTrack(): List<GeoPoint> = points.toList()

    companion object {
        private const val SPEED_WINDOW = 3
    }
}

/** v1.8.0：Douglas–Peucker 軌跡簡化，並限制最多 [maxPoints] 點 */
object RideTrackSimplifier {
    const val DEFAULT_TOLERANCE_M: Double = 10.0
    const val DEFAULT_MAX_POINTS: Int = 1_500

    fun simplify(
        track: List<GeoPoint>,
        toleranceM: Double = DEFAULT_TOLERANCE_M,
        maxPoints: Int = DEFAULT_MAX_POINTS,
    ): List<GeoPoint> {
        if (track.size <= 2) return track
        var tolerance = toleranceM
        var result = douglasPeucker(track, tolerance)
        while (result.size > maxPoints) {
            tolerance *= 2
            result = douglasPeucker(track, tolerance)
        }
        return result
    }

    private fun douglasPeucker(track: List<GeoPoint>, toleranceM: Double): List<GeoPoint> {
        val keep = BooleanArray(track.size)
        keep[0] = true
        keep[track.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to track.lastIndex)
        while (stack.isNotEmpty()) {
            val (start, end) = stack.removeLast()
            if (end - start < 2) continue
            var maxDist = -1.0
            var index = -1
            for (i in start + 1 until end) {
                val d = RideGeo.perpendicularDistanceM(track[i], track[start], track[end])
                if (d > maxDist) {
                    maxDist = d
                    index = i
                }
            }
            if (maxDist > toleranceM && index > 0) {
                keep[index] = true
                stack.addLast(start to index)
                stack.addLast(index to end)
            }
        }
        return track.filterIndexed { i, _ -> keep[i] }
    }
}

object RideGeo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceM(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** 小範圍等距投影下，點到線段的距離（公尺） */
    fun perpendicularDistanceM(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        val refLat = Math.toRadians(a.lat)
        fun x(g: GeoPoint) = Math.toRadians(g.lng - a.lng) * cos(refLat) * EARTH_RADIUS_M
        fun y(g: GeoPoint) = Math.toRadians(g.lat - a.lat) * EARTH_RADIUS_M
        val bx = x(b)
        val by = y(b)
        val px = x(p)
        val py = y(p)
        val len2 = bx * bx + by * by
        if (len2 == 0.0) return sqrt(px * px + py * py)
        val t = ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return sqrt(dx * dx + dy * dy)
    }
}
