package com.motonav.app.ui.nav

import com.motonav.app.core.model.RouteOption

internal data class HighwayBadge(
    val text: String,
    val colorArgb: Long,
)

private const val BADGE_GREEN = 0xFF2E7D32
private const val BADGE_AMBER = 0xFFB26A00
private const val BADGE_ORANGE = 0xFFE65100

/**
 * m3：路線預覽的國道徽章。路線載入完成前不顯示任何結論（回傳 null）；
 * 避開國道只是向 Google 提出的偏好，因此文字是「已要求」，偵測到可疑路段時改為琥珀色提醒。
 */
internal fun resolveHighwayBadge(
    isLoading: Boolean,
    selectedOption: RouteOption?,
    avoidHighwaysActive: Boolean,
): HighwayBadge? = when {
    isLoading || selectedOption == null -> null
    selectedOption.highwayHints.isNotEmpty() -> HighwayBadge("⚠️ 請確認路段", BADGE_AMBER)
    avoidHighwaysActive -> HighwayBadge("✓ 已要求避開國道", BADGE_GREEN)
    else -> HighwayBadge("含國道（重機）", BADGE_ORANGE)
}

internal fun routeViaLabel(description: String?): String =
    description?.takeIf { it.isNotBlank() }?.let { "經由：$it" } ?: "未提供主要道路"
