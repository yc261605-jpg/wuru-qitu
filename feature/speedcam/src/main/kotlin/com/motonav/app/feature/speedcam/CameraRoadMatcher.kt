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

    data class RoadSpan(val startM: Double, val endM: Double, val name: String)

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

    fun pointAt(distanceM: Double): GeoPoint? {
        val segment = segments.firstOrNull { distanceM <= it.distanceAlongM + it.lengthM } ?: return null
        return GeoMath.destinationPoint(segment.start, segment.heading, (distanceM - segment.distanceAlongM).coerceAtLeast(0.0))
    }

    companion object {
        const val ROAD_OFFSET_M = 12.0
        const val DIRECTED_OFFSET_M = 30.0
        const val PASS_ALLOWANCE_M = 60.0
        const val PASSED_PROGRESS_M = 15.0

        private val routeNumber = Regex("""(?:台|臺|縣道|市道|國道)\s*\d+[甲乙丙丁]?\s*線?""")
        private val street = Regex("""[\p{IsHan}A-Za-z0-9]+?(?:大道|路|街|道)(?:[一二三四五六七八九十\d]+段)?""")
        private val districtPrefix = Regex("""^.{2,3}[縣市](?:.{1,4}[區鄉鎮市])?|^.{1,4}[區鄉鎮]""")

        fun roadName(text: String?): String? {
            val compact = text?.replace('臺', '台')?.replace(Regex("""\s+"""), "") ?: return null
            val numbered = routeNumber.find(compact)?.value
            if (numbered != null) return numbered.removeSuffix("線")
            return street.find(compact.replaceFirst(districtPrefix, ""))?.value
        }
    }
}
