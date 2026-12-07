package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.GeoPoint
import java.text.Normalizer
import kotlin.math.cos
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

    data class Projection(
        val offsetM: Double,
        val distanceAlongM: Double,
        val heading: Double,
        val beyondEndM: Double = 0.0,
        val atRouteEnd: Boolean = false,
    )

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
        for ((index, segment) in segments.withIndex()) {
            val (offset, fraction) = GeoMath.pointToSegmentProjection(point, segment.start, segment.end)
            if (nearest == null || offset < nearest.offsetM) {
                val atRouteEnd = index == segments.lastIndex && fraction == 1.0
                val beyondEnd = if (atRouteEnd) {
                    val angle = GeoMath.angleDifferenceDegrees(segment.heading, GeoMath.bearingDegrees(segment.end, point))
                    (GeoMath.distanceMeters(segment.end, point) * cos(Math.toRadians(angle))).coerceAtLeast(0.0)
                } else 0.0
                nearest = Projection(offset, segment.distanceAlongM + fraction * segment.lengthM, segment.heading, beyondEnd, atRouteEnd)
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
        const val PASSED_AT_ROUTE_END_M = 3.0

        private val routeNumber = Regex("""(?:(台|縣道|市道|國道)(\d+[甲乙丙丁]?)線?|(\d+[甲乙丙丁]?)線)(?![\d.])""")
        private val street = Regex("""([\p{IsHan}A-Za-z0-9]+?(?:大道|路|街|道))([一二三四五六七八九十百零〇\d]+段)?(\d+巷)?(\d+弄)?""")
        private val districtPrefix = Regex("""^.{2,3}[縣市](?:.{1,4}[區鄉鎮市])?|^.{1,4}[區鄉鎮]""")
        private val junction = Regex("""(?:與|及|交會|交叉|近|往|/|、|[()])""")
        private val digits = "零一二三四五六七八九"

        private data class Name(
            val display: String,
            val base: String,
            val section: Int? = null,
            val qualifier: String? = null,
            val alley: String? = null,
            val lane: String? = null,
        ) {
            fun matches(other: Name): Boolean = base == other.base && alley == other.alley && lane == other.lane &&
                (section == null || other.section == null || section == other.section) &&
                (qualifier == null || other.qualifier == null || qualifier == other.qualifier)
        }

        fun roadName(text: String?): String? = names(text).firstOrNull()?.display

        fun sameRoad(first: String?, second: String?): Boolean? {
            val a = names(first)
            val b = names(second)
            if (a.isEmpty() || b.isEmpty()) return null
            return a.any { left -> b.any(left::matches) }
        }

        private fun names(text: String?): List<Name> {
            if (text.isNullOrBlank()) return emptyList()
            val compact = Normalizer.normalize(text, Normalizer.Form.NFKC).replace('臺', '台')
                .filterNot(Char::isWhitespace)
            return compact.split(junction).flatMap { part ->
                val clean = part.replaceFirst(districtPrefix, "")
                val first = parseName(clean) ?: return@flatMap emptyList()
                val remainder = clean.substring(first.second)
                val second = if (remainder.endsWith("口") && remainder.firstOrNull()?.isDigit() != true) {
                    parseName(remainder)?.takeIf { remainder.substring(it.second) in setOf("口", "路口") }
                } else null
                listOfNotNull(first.first, second?.first)
            }
        }

        private fun parseName(text: String): Pair<Name, Int>? {
            val numbered = routeNumber.find(text)?.takeIf { it.range.first == 0 }
            if (numbered != null) {
                val (_, kind, taggedNumber, bareNumber) = numbered.groupValues
                val name = Name(numbered.value.removeSuffix("線"), "route:" + taggedNumber.ifEmpty { bareNumber },
                    qualifier = kind.ifEmpty { null })
                return name to (numbered.range.last + 1)
            }
            val match = street.find(text)?.takeIf { it.range.first == 0 } ?: return null
            val (_, base, section, alley, lane) = match.groupValues
            if (base.length < 2 || base == "道路" || base == "公路" || base.endsWith("交流道")) return null
            val remainder = text.substring(match.range.last + 1)
            if (remainder.startsWith("段") || remainder.startsWith("巷") || remainder.startsWith("弄") ||
                Regex("""^[一二三四五六七八九十百零〇]+[巷弄]""").containsMatchIn(remainder)
            ) return null
            val number = section.removeSuffix("段")
            val normalizedSection = if (number.isEmpty()) null else sectionNumber(number) ?: return null
            val name = Name(match.value, base, normalizedSection, alley = alley.ifEmpty { null }, lane = lane.ifEmpty { null })
            return name to (match.range.last + 1)
        }

        private fun sectionNumber(text: String): Int? {
            text.toIntOrNull()?.let { return it }
            val ten = text.indexOf('十')
            if (ten < 0) return text.singleOrNull()?.let(digits::indexOf)?.takeIf { it >= 0 }
            val left = text.substring(0, ten)
            val right = text.substring(ten + 1)
            val tens = if (left.isEmpty()) 1 else left.singleOrNull()?.let(digits::indexOf)?.takeIf { it > 0 } ?: return null
            val units = if (right.isEmpty()) 0 else right.singleOrNull()?.let(digits::indexOf)?.takeIf { it >= 0 } ?: return null
            return tens * 10 + units
        }
    }
}
