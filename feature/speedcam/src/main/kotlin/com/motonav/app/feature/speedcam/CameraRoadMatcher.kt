package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.GeoPoint
import kotlin.math.sin

/** Geometry shared by navigation and cruise camera matching. */
class CameraRoadMatcher(points: List<GeoPoint>) {
    private data class Segment(
        val start: GeoPoint,
        val end: GeoPoint,
        val distanceAlongM: Double,
        val lengthM: Double,
        val heading: Double,
    )

    data class Projection(val offsetM: Double, val distanceAlongM: Double, val heading: Double)

    private val segments = buildList {
        var distanceAlongM = 0.0
        for ((start, end) in points.zipWithNext()) {
            val length = GeoMath.distanceMeters(start, end)
            if (length < 0.5) continue
            add(Segment(start, end, distanceAlongM, length, GeoMath.bearingDegrees(start, end)))
            distanceAlongM += length
        }
    }

    fun project(point: GeoPoint): Projection? {
        var nearest: Projection? = null
        for (segment in segments) {
            val (offset, fraction) = GeoMath.pointToSegmentProjection(point, segment.start, segment.end)
            if (nearest == null || offset < nearest.offsetM) {
                nearest = Projection(offset, segment.distanceAlongM + fraction * segment.lengthM, segment.heading)
            }
        }
        return nearest
    }

    companion object {
        const val ROAD_OFFSET_M = 12.0
        const val PASS_ALLOWANCE_M = 60.0

        internal fun withinCruiseCorridor(distanceM: Double, forwardDiff: Double): Boolean =
            forwardDiff <= 90.0 && distanceM * sin(Math.toRadians(forwardDiff)) <= ROAD_OFFSET_M
    }
}
