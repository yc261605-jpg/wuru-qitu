package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode

/**
 * 警政署 Dataset 7320「拍攝方向 (direct)」三態解析器。
 *
 * 完整覆蓋實測 154 種原始值（去空白後 146 種）：
 * 1. 屏東雙向異速限（如「南向60北向70」）拆成 2 筆 SINGLE（180° / 0°）各自套用速限。
 * 2. BI_AXIS 南北軸線（0° & 180°）與東西軸線（90° & 270°）。
 * 3. ALL 泛用雙向／多向。
 * 4. SINGLE 八方位（斜向 4 方位優先 → 起迄 4 方位 → 單一方向詞）。
 * 5. ALL 安全 Fallback（地標型或模糊描述如「往大溪方向」、「往下山」、「單向」），標記 LOW confidence。
 */
object DirectionNormalizer {

    data class NormalizedDirectionEntry(
        val mode: DirectionMode,
        val primaryBearing: Float?,
        val secondaryBearing: Float?,
        val confidence: DirectionConfidence,
        val speedLimitOverride: Int? = null,
        val isSectionSpeed: Boolean = false,
        val isRedLightCombo: Boolean = false,
        val matchedRule: String,
    )

    private val splitSpeedRegex = Regex("""南向(\d+)北向(\d+)""")
    private val splitSpeedReverseRegex = Regex("""北向(\d+)南向(\d+)""")
    private val splitSpeedEwRegex = Regex("""東向(\d+)西向(\d+)""")
    private val splitSpeedWeRegex = Regex("""西向(\d+)東向(\d+)""")
    private val parenContentRegex = Regex("""\([^)]*\)""")
    private val comboSuffixRegex = Regex("""兼.*$""")

    fun normalize(rawDirect: String): List<NormalizedDirectionEntry> {
        val trimmed = rawDirect.trim()
        val halfWidth = trimmed
            .replace('（', '(')
            .replace('）', ')')
            .replace('　', ' ')
            .trim()

        val isSectionSpeed = halfWidth.contains("區間")
        val isRedLightCombo = halfWidth.contains("闖紅燈")

        // 1. 屏東雙向異速限拆分（優先於去括號與一般規則）
        splitSpeedRegex.find(halfWidth)?.let { m ->
            val southLimit = m.groupValues[1].toIntOrNull()
            val northLimit = m.groupValues[2].toIntOrNull()
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 180f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = southLimit,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_SN_SPEED_SOUTH",
                ),
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 0f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = northLimit,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_SN_SPEED_NORTH",
                ),
            )
        }
        splitSpeedReverseRegex.find(halfWidth)?.let { m ->
            val northLimit = m.groupValues[1].toIntOrNull()
            val southLimit = m.groupValues[2].toIntOrNull()
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 0f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = northLimit,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_NS_SPEED_NORTH",
                ),
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 180f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = southLimit,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_NS_SPEED_SOUTH",
                ),
            )
        }
        splitSpeedEwRegex.find(halfWidth)?.let { m ->
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 90f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = m.groupValues[1].toIntOrNull(),
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_EW_SPEED_EAST",
                ),
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 270f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = m.groupValues[2].toIntOrNull(),
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_EW_SPEED_WEST",
                ),
            )
        }
        splitSpeedWeRegex.find(halfWidth)?.let { m ->
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 270f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = m.groupValues[1].toIntOrNull(),
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_WE_SPEED_WEST",
                ),
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = 90f,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    speedLimitOverride = m.groupValues[2].toIntOrNull(),
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SPLIT_WE_SPEED_EAST",
                ),
            )
        }

        // 保留括號內是否含「雙向」的訊號（例如「東往西(雙向)」）
        val hasDualWordRaw = halfWidth.contains("雙向") || halfWidth.contains("相向")

        // 清理括號附註、兼...後綴、區間測速/測速字樣取得核心方向字串
        val core = halfWidth
            .replace(parenContentRegex, "")
            .replace(comboSuffixRegex, "")
            .replace("區間測速", "")
            .replace("測速", "")
            .trim()

        // 2. BI_AXIS 南北軸線 (0° & 180°)
        if (
            (core.contains("南向北") && core.contains("北向南")) ||
            (core.contains("南往北") && core.contains("北往南")) ||
            (hasDualWordRaw && (core.contains("南北") || core.contains("北南") || core.contains("南向北") || core.contains("北向南"))) ||
            core in setOf("南北向", "南北", "往南北", "南北雙向", "北南雙向", "南北相向")
        ) {
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.BI_AXIS,
                    primaryBearing = 0f,
                    secondaryBearing = 180f,
                    confidence = DirectionConfidence.HIGH,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "BI_AXIS_NS",
                ),
            )
        }

        // 3. BI_AXIS 東西軸線 (90° & 270°)
        if (
            (core.contains("東向西") && core.contains("西向東")) ||
            (core.contains("東往西") && core.contains("西往東")) ||
            (hasDualWordRaw && (core.contains("東西") || core.contains("西東") || core.contains("東往西") || core.contains("西往東") || core.contains("東向西") || core.contains("西向東"))) ||
            core in setOf("東西向", "東西", "往東西向", "往東西", "東西雙向", "西東雙向", "東西相向")
        ) {
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.BI_AXIS,
                    primaryBearing = 90f,
                    secondaryBearing = 270f,
                    confidence = DirectionConfidence.HIGH,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "BI_AXIS_EW",
                ),
            )
        }

        // 4. ALL 泛用雙向 / 多向
        if (hasDualWordRaw || core.contains("多向")) {
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.ALL,
                    primaryBearing = null,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "ALL_DUAL_GENERIC",
                ),
            )
        }

        // 5. SINGLE 斜向 4 方位優先（避免被單字東南西北提前命中）
        val diagonalBearing: Float? = when {
            core.contains("西南向東北") || core.contains("西南往東北") -> 45f
            core.contains("西北向東南") || core.contains("西北往東南") -> 135f
            core.contains("東北向西南") || core.contains("東北往西南") -> 225f
            core.contains("東南向西北") || core.contains("東南往西北") -> 315f
            else -> null
        }
        if (diagonalBearing != null) {
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = diagonalBearing,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SINGLE_DIAGONAL",
                ),
            )
        }

        // 6. SINGLE 起迄單向 (A向B / A往B 取目標 B 方位)
        val fromToBearing: Float? = when {
            core.contains("南向北") || core.contains("南往北") -> 0f
            core.contains("西向東") || core.contains("西往東") -> 90f
            core.contains("北向南") || core.contains("北往南") -> 180f
            core.contains("東向西") || core.contains("東往西") -> 270f
            else -> null
        }
        if (fromToBearing != null) {
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = fromToBearing,
                    secondaryBearing = null,
                    confidence = DirectionConfidence.HIGH,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = "SINGLE_FROM_TO",
                ),
            )
        }

        // 7. SINGLE 單一方向詞（注意排除像「往南桃園交流道方向」「往南崁方向」這類地名開頭帶方位字！）
        val singleWordBearing: Pair<Float, DirectionConfidence>? = when {
            // 明確北上/往北
            core == "往北" || core == "往北方向" || core == "往北上方向" ||
                core.startsWith("北上") || core.endsWith("往北") ->
                0f to DirectionConfidence.HIGH
            core == "北向" ->
                0f to DirectionConfidence.MEDIUM

            // 明確東行/往東
            core == "往東" || core == "往東方向" || core.endsWith("往東") ->
                90f to DirectionConfidence.HIGH
            core == "東向" ->
                90f to DirectionConfidence.MEDIUM

            // 明確南下/往南
            core == "往南" || core == "往南方向" || core == "往南下方向" ||
                core.startsWith("南下") || core.endsWith("往南") ->
                180f to DirectionConfidence.HIGH
            core == "南向" ->
                180f to DirectionConfidence.MEDIUM

            // 明確西行/往西
            core == "往西" || core == "往西方向" || core.endsWith("往西") ->
                270f to DirectionConfidence.HIGH
            core == "西向" ->
                270f to DirectionConfidence.MEDIUM

            else -> null
        }
        if (singleWordBearing != null) {
            return listOf(
                NormalizedDirectionEntry(
                    mode = DirectionMode.SINGLE,
                    primaryBearing = singleWordBearing.first,
                    secondaryBearing = null,
                    confidence = singleWordBearing.second,
                    isSectionSpeed = isSectionSpeed,
                    isRedLightCombo = isRedLightCombo,
                    matchedRule = if (singleWordBearing.second == DirectionConfidence.MEDIUM) {
                        "SINGLE_CARDINAL_WORD"
                    } else {
                        "SINGLE_EXPLICIT_DIRECTION"
                    },
                ),
            )
        }

        // 8. ALL 安全 Fallback（地標方向與模糊值，如「往大溪方向」「往南崁方向」「往下山」「單向」）
        return listOf(
            NormalizedDirectionEntry(
                mode = DirectionMode.ALL,
                primaryBearing = null,
                secondaryBearing = null,
                confidence = DirectionConfidence.LOW,
                isSectionSpeed = isSectionSpeed,
                isRedLightCombo = isRedLightCombo,
                matchedRule = "ALL_LANDMARK_FALLBACK",
            ),
        )
    }
}
