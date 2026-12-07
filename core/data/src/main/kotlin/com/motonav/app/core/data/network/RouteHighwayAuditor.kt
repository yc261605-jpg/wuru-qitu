package com.motonav.app.core.data.network

/**
 * M2.1-T3：台灣國道／高速公路與快速公路（快速道路）文字檢核器（純 Kotlin）。
 * 由於 Google Routes API v2 的 avoidHighways 屬強力偏好（bias）非絕對封鎖，
 * 額外掃描 routes.description、warnings 與步驟 instructions，偵測異常誤入國道時主動警示白牌騎士。
 */
object RouteHighwayAuditor {

    private val HIGHWAY_REGEX = Regex(
        "(國道\\s*[0-9一二三四五六八十]+號?|中山高速公路|福爾摩沙高速公路|蔣渭水高速公路|五楊高架|高速公路" +
            "|(?:台\\s*[0-9]+[甲乙]?線?)?(?:西濱)?快速(?:公路|道路))",
    )

    /** m4：機關名稱、橋下平面道路等並非行駛在國道／快速道路上，比對前先剔除 */
    private val NON_DRIVING_REGEX = Regex(
        "(?:中山|福爾摩沙|蔣渭水)?(?:高速公路|快速公路|快速道路)(?:局|(?:高架)?橋下|下方|涵洞)",
    )

    private val NON_ENTRY_CONTEXT_REGEX = Regex("(國道客運|往國道方向)")
    private val EXPLICIT_ENTRY_VERB_REGEX = Regex("(走國道|上國道|併入國道|行駛國道)")

    private const val MAX_HINTS = 3

    fun detect(
        description: String?,
        warnings: List<String> = emptyList(),
        stepInstructions: List<String> = emptyList(),
    ): List<String> {
        val candidates = buildList {
            description?.takeIf { it.isNotBlank() }?.let { add(it) }
            warnings.filterTo(this) { it.isNotBlank() }
            stepInstructions.filterTo(this) { it.isNotBlank() }
        }

        val hits = LinkedHashSet<String>()
        for (rawText in candidates) {
            // 排除「國道客運」、「往國道方向」等非上國道語境（若同時出現明確上國道動詞則仍須檢核）
            val drivingText = rawText.replace(NON_DRIVING_REGEX, " ")
            val cleaned = if (
                NON_ENTRY_CONTEXT_REGEX.containsMatchIn(rawText) &&
                !EXPLICIT_ENTRY_VERB_REGEX.containsMatchIn(rawText)
            ) {
                drivingText
                    .replace("國道客運", "")
                    .replace("往國道方向", "")
            } else {
                drivingText
            }

            for (match in HIGHWAY_REGEX.findAll(cleaned)) {
                val token = match.value.replace(Regex("\\s+"), "")
                if (token.isNotEmpty()) {
                    hits.add(token)
                    if (hits.size >= MAX_HINTS) {
                        return hits.toList()
                    }
                }
            }
        }
        return hits.toList()
    }
}
