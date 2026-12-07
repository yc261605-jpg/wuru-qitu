package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.GeoPoint
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object GeoMath {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLat = lat2 - lat1
        val dLng = Math.toRadians(b.lng - a.lng)
        val sinDLat = sin(dLat / 2.0)
        val sinDLng = sin(dLng / 2.0)
        val h = sinDLat * sinDLat + cos(lat1) * cos(lat2) * sinDLng * sinDLng
        val c = 2.0 * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
        return EARTH_RADIUS_M * c
    }

    /**
     * 從起點 a 到終點 b 的初始方位角，回傳 [0.0, 360.0) 度（正北=0、正東=90、正南=180、正西=270）。
     */
    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Double {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLng = Math.toRadians(to.lng - from.lng)
        val y = sin(dLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
        val raw = Math.toDegrees(atan2(y, x))
        return normalizeAngle(raw)
    }

    /**
     * 兩個方位角的最小夾角，回傳 [0.0, 180.0]。
     */
    fun angleDifferenceDegrees(a: Double, b: Double): Double {
        val diff = abs(normalizeAngle(a) - normalizeAngle(b)) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }

    fun normalizeAngle(deg: Double): Double {
        val mod = deg % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
    }

    /**
     * 從起點沿指定方位角前進 distanceM 公尺後的目標座標（用於模擬行車與測試）。
     */
    fun destinationPoint(start: GeoPoint, bearingDeg: Double, distanceM: Double): GeoPoint {
        val angularDist = distanceM / EARTH_RADIUS_M
        val bearingRad = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(start.lat)
        val lng1 = Math.toRadians(start.lng)

        val lat2 = asin(
            sin(lat1) * cos(angularDist) +
                cos(lat1) * sin(angularDist) * cos(bearingRad),
        )
        val lng2 = lng1 + atan2(
            sin(bearingRad) * sin(angularDist) * cos(lat1),
            cos(angularDist) - sin(lat1) * sin(lat2),
        )
        return GeoPoint(
            lat = Math.toDegrees(lat2),
            lng = Math.toDegrees(lng2),
        )
    }

    /**
     * 計算點 [point] 到線段 ([segStart], [segEnd]) 的最短垂直距離（公尺）與投影比例 t ∈ [0, 1]。
     * 採用以 [segStart] 為原點的局部等距平面近似，在道路線段尺度（數十公尺至數公里）精度極高。
     */
    fun pointToSegmentProjection(
        point: GeoPoint,
        segStart: GeoPoint,
        segEnd: GeoPoint,
    ): Pair<Double, Double> {
        val refLatRad = Math.toRadians((segStart.lat + segEnd.lat) * 0.5)
        val metersPerDegLat = 111_132.92
        val metersPerDegLng = 111_319.49 * cos(refLatRad)

        val ax = 0.0
        val ay = 0.0
        val bx = (segEnd.lng - segStart.lng) * metersPerDegLng
        val by = (segEnd.lat - segStart.lat) * metersPerDegLat
        val px = (point.lng - segStart.lng) * metersPerDegLng
        val py = (point.lat - segStart.lat) * metersPerDegLat

        val abx = bx - ax
        val aby = by - ay
        val abLenSq = abx * abx + aby * aby
        if (abLenSq <= 1e-9) {
            return distanceMeters(point, segStart) to 0.0
        }

        val t = ((px * abx + py * aby) / abLenSq).coerceIn(0.0, 1.0)
        val projX = ax + t * abx
        val projY = ay + t * aby
        val dx = px - projX
        val dy = py - projY
        return sqrt(dx * dx + dy * dy) to t
    }

    fun distancePointToSegmentMeters(
        point: GeoPoint,
        segStart: GeoPoint,
        segEnd: GeoPoint,
    ): Double = pointToSegmentProjection(point, segStart, segEnd).first
}
