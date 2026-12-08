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

    /**
     * 測速點地址與道路名稱的比對結果；[JUNCTION] 表示只靠路口地址裡（「與」「口」等分隔）的其他路名比對到。
     * [ROUTE_VS_STREET] 表示只剩編號道路對一般路名（台1線 vs 中山路）無法判斷，同一條路或平行道路都有可能。
     */
    enum class RoadMatch { SAME, JUNCTION, ROUTE_VS_STREET, UNCERTAIN, DIFFERENT }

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

        /** 編號道路對一般路名無法判斷時，有方向的測速點只接受離路線 18 m 內（寧可多提醒；20 m 外的平行道路仍排除）。 */
        const val ROUTE_VS_STREET_OFFSET_M = 18.0

        /** 18 m 含邊界：App 內球面與平面距離算法約差 0.1%（18 m 量成約 18.02 m），邊界多留 5 cm。 */
        const val ROUTE_VS_STREET_LIMIT_M = ROUTE_VS_STREET_OFFSET_M + 0.05
        const val PASS_ALLOWANCE_M = 60.0
        const val PASSED_PROGRESS_M = 15.0
        const val PASSED_AT_ROUTE_END_M = 3.0

        /** 反查（Geocoder）路名只代表目前位置附近：前後各 80 m。 */
        const val LOOKUP_SPAN_M = 80.0

        private val routeNumber = Regex(
            """(台|縣道|市道|國道)(\d+)(?![\d.])([甲乙丙丁])?[線號]?|(\d+)(?![\d.])([甲乙丙丁])?(縣道|市道|線)""",
        )
        private val routePrefix = Regex("""^(?:省道|(?:東西向|南北向)?快速(?:道路|公路))(?=台|\d)""")
        private val street = Regex("""([\p{IsHan}A-Za-z0-9]+?(?:大道|路|街|道))([一二三四五六七八九十百零〇\d]+段)?(\d+巷)?(\d+弄)?""")
        private val districtPrefix = Regex("""^\p{IsHan}{2,3}[縣市](?:\p{IsHan}{1,4}[區鄉鎮市])?|^\p{IsHan}{1,4}[區鄉鎮]""")
        private val junction = Regex("""(?:與|及|交會|交叉|近|往|/|、|[()])""")
        private val notStreets = setOf("道路", "公路", "省道", "國道", "縣道", "市道", "快速道")
        private val localRouteKinds = setOf("縣道", "市道")
        private val junctionMouths = setOf("口", "路口")
        private val digits = "零一二三四五六七八九"

        private data class Name(
            val display: String,
            val base: String,
            val section: Int? = null,
            val qualifier: String? = null,
            val alley: String? = null,
            val lane: String? = null,
            /** 地址主體（第一個「與／口」之前）裡的路名；路口另一條路不算。 */
            val primary: Boolean = false,
        ) {
            val numbered: Boolean get() = base.startsWith("route:")

            /** true＝同一條路；false＝確定不同；null＝無法判斷，交給幾何。 */
            fun relation(other: Name): Boolean? {
                if (numbered != other.numbered) return null
                if (base != other.base) return false
                if (numbered) {
                    if (qualifier == null || other.qualifier == null || qualifier == other.qualifier) return true
                    return if (qualifier in localRouteKinds && other.qualifier in localRouteKinds) null else false
                }
                if (alley != other.alley || lane != other.lane) return false
                if (section != null && other.section != null && section != other.section) return null
                return true
            }
        }

        fun roadName(text: String?): String? = names(text).firstOrNull()?.display

        fun sameRoad(first: String?, second: String?): Boolean? = when (roadMatch(first, second)) {
            RoadMatch.SAME, RoadMatch.JUNCTION -> true
            RoadMatch.ROUTE_VS_STREET, RoadMatch.UNCERTAIN -> null
            RoadMatch.DIFFERENT -> false
        }

        fun roadMatch(address: String?, road: String?): RoadMatch {
            val a = names(address)
            val b = names(road)
            if (a.isEmpty() || b.isEmpty()) return RoadMatch.UNCERTAIN
            val pairs = a.flatMap { left -> b.map { right -> Triple(left, right, left.relation(right)) } }
            val unknown = pairs.filter { it.third == null }
            return when {
                pairs.any { it.third == true && it.first.primary } -> RoadMatch.SAME
                pairs.any { it.third == true } -> RoadMatch.JUNCTION
                unknown.isEmpty() -> RoadMatch.DIFFERENT
                unknown.all { it.first.numbered != it.second.numbered } -> RoadMatch.ROUTE_VS_STREET
                else -> RoadMatch.UNCERTAIN
            }
        }

        /** 依清單順序取第一個涵蓋 [distanceM] 的路名；SDK 路段排在反查路名之前即為 SDK 優先。 */
        fun roadAt(roads: List<RoadSpan>, distanceM: Double): String? =
            roads.firstOrNull { distanceM >= it.startM && distanceM <= it.endM }?.name

        /** SDK 路名優先；反查路名只補在目前位置前後 [LOOKUP_SPAN_M]，排在最後。 */
        fun withLookupRoad(sdkRoads: List<RoadSpan>, vehicleAlongM: Double, lookupName: String?): List<RoadSpan> {
            if (lookupName.isNullOrBlank()) return sdkRoads
            val lookup = RoadSpan((vehicleAlongM - LOOKUP_SPAN_M).coerceAtLeast(0.0), vehicleAlongM + LOOKUP_SPAN_M, lookupName)
            return sdkRoads + lookup
        }

        private fun names(text: String?): List<Name> {
            if (text.isNullOrBlank()) return emptyList()
            val compact = Normalizer.normalize(text, Normalizer.Form.NFKC).replace('臺', '台')
                .filterNot(Char::isWhitespace)
            return compact.split(junction).flatMapIndexed { index, part ->
                val main = index == 0
                val clean = part.replaceFirst(districtPrefix, "").replaceFirst(routePrefix, "")
                buildList {
                    val startsWithRoute = routeNumber.find(clean)?.range?.first == 0
                    val first = if (startsWithRoute) null else parseStreet(clean)
                    first?.let { add(it.first.copy(primary = main)) }
                    val remainder = first?.let { clean.substring(it.second) }.orEmpty()
                    if (remainder.endsWith("口") && remainder.firstOrNull()?.isDigit() != true) {
                        parseStreet(remainder)?.takeIf { remainder.substring(it.second) in junctionMouths }
                            ?.let { add(it.first) }
                    }
                    // 編號道路可能寫在開頭，也可能夾在地址中（大坑路台29線…、中環路2段台65線…）；
                    // 同一段地址裡的編號道路就是測速點所在道路，只有「…台1線口」這種路口寫法才算另一條路
                    routeNumber.findAll(clean).forEach {
                        val atMouth = clean.substring(it.range.last + 1) in junctionMouths
                        add(routeName(it).copy(primary = main && !atMouth))
                    }
                }
            }.distinctBy { it.copy(primary = false) }
        }

        private fun routeName(match: MatchResult): Name {
            val g = match.groupValues
            val tagged = g[2].isNotEmpty()
            val id = if (tagged) g[2] + g[3] else g[4] + g[5]
            val qualifier = if (tagged) g[1] else g[6].takeIf { it != "線" }
            return Name((qualifier ?: "") + id, "route:$id", qualifier = qualifier)
        }

        private fun parseStreet(text: String): Pair<Name, Int>? {
            val match = street.find(text)?.takeIf { it.range.first == 0 } ?: return null
            val (_, base, section, alley, lane) = match.groupValues
            if (base.length < 2 || base in notStreets || base.endsWith("交流道")) return null
            val remainder = text.substring(match.range.last + 1)
            if (remainder.startsWith("段") || remainder.startsWith("巷") || remainder.startsWith("弄") ||
                Regex("""^[一二三四五六七八九十百零〇]+[巷弄]""").containsMatchIn(remainder)
            ) return null
            val number = section.removeSuffix("段")
            val normalizedSection = if (number.isEmpty()) null else sectionNumber(number) ?: return null
            // 「188巷口」是巷子在主線上的路口：測速點在主線，不算巷內
            val atMouth = remainder.startsWith("口") && alley.isNotEmpty()
            val name = Name(
                match.value, base, normalizedSection,
                alley = alley.ifEmpty { null }?.takeUnless { atMouth },
                lane = lane.ifEmpty { null }?.takeUnless { atMouth },
            )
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
