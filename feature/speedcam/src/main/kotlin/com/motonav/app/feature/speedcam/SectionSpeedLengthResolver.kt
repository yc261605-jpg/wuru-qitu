package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.ResolvedSectionSpec
import com.motonav.app.core.model.SectionLengthSource
import com.motonav.app.core.model.SpeedCamera
import kotlin.math.abs
import kotlin.math.roundToInt

/** 地址內解析出的一組里程區間（公里）與其行車方向（度，null = 文字未標示）。 */
data class SectionMileageSegment(
    val fromKm: Double,
    val toKm: Double,
    val bearingDeg: Float?,
) {
    val lengthMeters: Int
        get() = (abs(toKm - fromKm) * 1000.0).roundToInt()
}

/** 通用台灣道路里程解析（`68k+600m至56k+600m`、`5.3K至8.1K`、`82.2公里至84.3公里`、`429.5-433K`）。 */
object SectionMileageParser {
    private const val MIN_LENGTH_M = 300
    private const val MAX_LENGTH_M = 25_000

    /** 大貨車速限註記中的「80公里/小時」不是里程 */
    private val SPEED_UNIT = Regex("""\d+\s*公里\s*/\s*(?:小時|時|[hH])""")
    private val KILO_PLUS_METER = Regex("""(\d+(?:\.\d+)?)\s*[kK]\s*\+\s*(\d+)\s*[mM]?""")
    private val RANGE = Regex(
        """(\d+(?:\.\d+)?)\s*([kK]|公里)?\s*(?:主線)?\s*(?:至|-)\s*""" +
            """(?:[^\d]{0,8}?(?:台|臺|市道|縣道)\d+[甲乙丙丁]?線)?\s*""" +
            """(\d+(?:\.\d+)?)\s*([kK]|公里)?""",
    )
    private val CHUNK_SEPARATOR = Regex("""[/／;；及、]""")

    /** 複合詞必須排在單詞之前（「北向南」同時含「北向」） */
    private val DIRECTION_MARKERS: List<Pair<Regex, Float>> = listOf(
        Regex("南向北|南往北") to 0f,
        Regex("北向南|北往南") to 180f,
        Regex("西向東|西往東") to 90f,
        Regex("東向西|東往西") to 270f,
        Regex("北向|往北") to 0f,
        Regex("南向|往南") to 180f,
        Regex("東向|往東|往高雄") to 90f,
        Regex("西向|往西|往關廟") to 270f,
    )

    fun normalize(address: String): String {
        val unified = address
            .replace('Ｋ', 'K')
            .replace('ｋ', 'K')
            .replace("～", "至")
            .replace("~", "至")
            .replace(SPEED_UNIT, "")
        return KILO_PLUS_METER.replace(unified) { m ->
            val km = m.groupValues[1].toDouble() + m.groupValues[2].toDouble() / 1000.0
            "${km}K"
        }
    }

    fun parse(address: String): List<SectionMileageSegment> {
        val segments = normalize(address).split(CHUNK_SEPARATOR).flatMap { chunk ->
            val bearing = DIRECTION_MARKERS.firstOrNull { it.first.containsMatchIn(chunk) }?.second
            RANGE.findAll(chunk).mapNotNull { m ->
                val hasUnit = m.groupValues[2].isNotEmpty() || m.groupValues[4].isNotEmpty()
                if (!hasUnit) return@mapNotNull null
                SectionMileageSegment(m.groupValues[1].toDouble(), m.groupValues[3].toDouble(), bearing)
                    .takeIf { it.lengthMeters in MIN_LENGTH_M..MAX_LENGTH_M }
            }.toList()
        }
        // 只有一側標方向時，另一段視為反向
        val marked = segments.singleOrNull { it.bearingDeg != null }
        if (segments.size != 2 || marked == null) return segments
        val opposite = (marked.bearingDeg!! + 180f) % 360f
        return segments.map { if (it.bearingDeg == null) it.copy(bearingDeg = opposite) else it }
    }

    /** 兩個地址的里程區間是否大幅重疊（同一區間的正反向兩列點位）。 */
    fun rangesOverlap(a: String, b: String): Boolean = parse(a).any { x ->
        parse(b).any { y ->
            val overlapKm = minOf(maxOf(x.fromKm, x.toKm), maxOf(y.fromKm, y.toKm)) -
                maxOf(minOf(x.fromKm, x.toKm), minOf(y.fromKm, y.toKm))
            overlapKm * 1000.0 >= minOf(x.lengthMeters, y.lengthMeters) * 0.5
        }
    }
}

/** 無里程文字的區間採 App 內建參考長度。各方向的官方比對值見 App 的「資料來源與授權」。 */
object SectionSpeedCatalog {
    data class DirectionalLength(val bearingDeg: Float, val lengthMeters: Int)

    data class Entry(
        val keywords: List<String>,
        val lengths: List<DirectionalLength>,
    )

    private fun fixed(length: Int, vararg keywords: String) =
        Entry(keywords.toList(), listOf(DirectionalLength(0f, length)))

    private fun twoWay(first: DirectionalLength, second: DirectionalLength, vararg keywords: String) =
        Entry(keywords.toList(), listOf(first, second))

    val entries: List<Entry> = listOf(
        fixed(2_250, "鳳鼻隧道"),
        fixed(2_770, "蘇花改仁水隧道"),
        fixed(2_350, "蘇花改中仁隧道"),
        fixed(3_280, "台62甲線3號隧道出口處"),
        fixed(900, "自強隧道"),
        fixed(550, "辛亥隧道"),
        fixed(1_300, "松藝路段"),
        // 往碧潭（東南）／往台北（西北）
        twoWay(DirectionalLength(135f, 1_293), DirectionalLength(315f, 1_138), "環河路", "白馬寺"),
        fixed(1_700, "向上路6段", "自立路口"),
        // 往桃園（西南）／往迴龍（東北）
        twoWay(DirectionalLength(225f, 1_300), DirectionalLength(45f, 1_200), "萬壽路一段", "1275巷"),
        // 往新莊（東北）／往龜山（西南）
        twoWay(DirectionalLength(45f, 1_750), DirectionalLength(225f, 1_550), "青山路二段", "文青路"),
    )

    fun find(address: String): Entry? = entries.firstOrNull { e -> e.keywords.all { it in address } }
}

/** 三層區間長度解析：內建目錄 → 里程文字 → 未知（OPEN_ENDED 均速模式）。 */
object SectionSpeedLengthResolver {

    fun resolve(camera: SpeedCamera, entryBearingDeg: Float? = null): ResolvedSectionSpec =
        resolve(camera.address, entryBearingDeg)

    fun resolve(address: String, entryBearingDeg: Float? = null): ResolvedSectionSpec {
        SectionSpeedCatalog.find(address)?.let { entry ->
            val chosen = closest(entry.lengths, entryBearingDeg) { it.bearingDeg }
            return ResolvedSectionSpec(
                lengthMeters = (chosen ?: entry.lengths.first()).lengthMeters,
                source = SectionLengthSource.CATALOG_EXACT,
                isEstimatedMultiSegment = entry.lengths.size > 1 && chosen == null,
            )
        }
        val segments = SectionMileageParser.parse(address)
        if (segments.isEmpty()) return ResolvedSectionSpec(null, SectionLengthSource.UNKNOWN)
        val chosen = if (segments.size == 1) {
            segments.first()
        } else {
            closest(segments.filter { it.bearingDeg != null }, entryBearingDeg) { it.bearingDeg!! }
        }
        return ResolvedSectionSpec(
            lengthMeters = (chosen ?: segments.first()).lengthMeters,
            source = SectionLengthSource.ADDRESS_PARSED,
            isEstimatedMultiSegment = chosen == null,
        )
    }

    private fun <T> closest(items: List<T>, bearingDeg: Float?, bearingOf: (T) -> Float): T? {
        if (bearingDeg == null) return null
        return items.minByOrNull {
            GeoMath.angleDifferenceDegrees(bearingDeg.toDouble(), bearingOf(it).toDouble())
        }
    }
}
