package com.motonav.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * v1.5.0：手機端「賽車／科技／競速」視覺系統色票。
 *
 * 全 App 共用同一組深碳纖底色＋電光青／霓虹紫霓虹點綴；警示類顏色（競速紅、警示黃、安全綠）
 * 只用於超速、合規警語與運作中狀態，避免整個畫面過度花俏。
 */
object RacingColors {
    /** 全域底色（深碳纖黑） */
    val CarbonVoid = Color(0xFF0B0D12)

    /** 主卡片、底欄 */
    val TitaniumSurface = Color(0xFF141923)

    /** 輸入框、浮動鈕、彈窗 */
    val TitaniumElevated = Color(0xFF1C2331)

    /** 頂欄／底部導覽列深碳纖 */
    val CarbonBar = Color(0xFF0E121A)

    /** 主 CTA、切角亮框、選中分頁、弧形條左端 */
    val ElectricCyan = Color(0xFF00E5FF)

    /** 電光青上的深黑字 */
    val OnCyan = Color(0xFF071018)

    /** 弧形條右端、停靠點徽章、副霓虹點綴 */
    val NeonPurple = Color(0xFFA855F7)

    /** 超速警報、停止巡航／結束導航 */
    val RacingRed = Color(0xFFFF2A3B)

    val OverspeedCardTop = Color(0xFFD32F2F)
    val OverspeedCardBot = Color(0xFF8E0000)

    /** 超速副標／框、合規警語圖示 */
    val WarningYellow = Color(0xFFFFD600)

    /** 運作中綠燈、安全通過橫幅、安全均速 */
    val SafeEmerald = Color(0xFF00E676)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)

    val BorderSubtle = Color(0xFF2A3446)
    val BorderCyanGlow = Color(0x9900E5FF)

    /** 取代舊淺黃卡 0xFFFFF8E1 */
    val DarkAmberCard = Color(0xFF261C0A)

    /** 取代舊淺粉錯誤卡 0xFFFFEBEE */
    val DarkErrorCard = Color(0xFF2D1217)

    /** 取代暗底對比不足的 0xFFB71C1C */
    val ErrorTextBright = Color(0xFFFF6B7A)
}

private val RacingDarkColorScheme = darkColorScheme(
    primary = RacingColors.ElectricCyan,
    onPrimary = RacingColors.OnCyan,
    primaryContainer = Color(0xFF0B3A44),
    onPrimaryContainer = Color(0xFFB8F6FF),
    secondary = RacingColors.NeonPurple,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF2A1A40),
    onSecondaryContainer = Color(0xFFE9D5FF),
    tertiary = RacingColors.SafeEmerald,
    onTertiary = RacingColors.OnCyan,
    background = RacingColors.CarbonVoid,
    onBackground = RacingColors.TextPrimary,
    surface = RacingColors.TitaniumSurface,
    onSurface = RacingColors.TextPrimary,
    surfaceVariant = RacingColors.TitaniumElevated,
    onSurfaceVariant = RacingColors.TextSecondary,
    surfaceContainerLowest = RacingColors.CarbonVoid,
    surfaceContainerLow = RacingColors.TitaniumSurface,
    surfaceContainer = RacingColors.TitaniumSurface,
    surfaceContainerHigh = RacingColors.TitaniumElevated,
    surfaceContainerHighest = RacingColors.TitaniumElevated,
    outline = RacingColors.BorderSubtle,
    outlineVariant = RacingColors.BorderSubtle,
    error = RacingColors.ErrorTextBright,
    onError = RacingColors.OnCyan,
    errorContainer = RacingColors.DarkErrorCard,
    onErrorContainer = RacingColors.ErrorTextBright,
)

/**
 * 根層主題：Material 3 深色配色，所有未個別指定顏色的 Card／Button／Dialog 自動換成賽車科技色系。
 */
@Composable
fun MotoNavRacingTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RacingDarkColorScheme,
        content = content,
    )
}
