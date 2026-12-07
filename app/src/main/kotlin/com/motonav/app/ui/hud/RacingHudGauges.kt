package com.motonav.app.ui.hud

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motonav.app.ui.theme.RacingColors
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * v1.5.0 騎乘儀表 賽車儀表的純邏輯（可單元測試，不依賴 Compose）。
 */
object RacingHudGaugeMath {
    /** 弧形光條滿格對應時速 */
    const val MAX_GAUGE_SPEED_KMH: Float = 140f

    /** 超速時弧形光條最少點亮比例（低速限超速也要一眼看出危險） */
    const val OVERSPEED_MIN_SWEEP: Float = 0.85f

    /** LED 倒數條預設格數 */
    const val DEFAULT_LED_SEGMENTS: Int = 24

    /**
     * 時速 → 弧形光條比例（0f..1f）。
     * - `null` 或 `<= 0` 回 0f
     * - 一般：speed / 140 夾在 0..1
     * - 超速：至少 [OVERSPEED_MIN_SWEEP]
     *
     * [speedLimitKmh] 目前只作為呼叫端語意參數保留（超速判斷以 [isOverspeed] 為準，與測速狀態機一致）。
     */
    @Suppress("UNUSED_PARAMETER")
    fun computeSpeedArcSweepFraction(speedKmh: Int?, speedLimitKmh: Int?, isOverspeed: Boolean): Float {
        if (speedKmh == null || speedKmh <= 0) return 0f
        val raw = (speedKmh / MAX_GAUGE_SPEED_KMH).coerceIn(0f, 1f)
        return if (isOverspeed) maxOf(raw, OVERSPEED_MIN_SWEEP) else raw
    }

    /** 進度比例 → 點亮格數（四捨五入，安全夾緊）；[totalSegments] `<= 0` 回 0 */
    fun computeLitLedSegments(progressFraction: Float, totalSegments: Int = DEFAULT_LED_SEGMENTS): Int {
        if (totalSegments <= 0) return 0
        return (progressFraction.coerceIn(0f, 1f) * totalSegments).roundToInt().coerceIn(0, totalSegments)
    }
}

private const val ARC_START_ANGLE = 160f
private const val ARC_SWEEP_ANGLE = 220f
private const val ARC_TICK_COUNT = 44

private val ArcTrackDark = Color(0xFF1E2636)
private val ArcTrackDay = Color(0xFFCBD5E1)

/**
 * 騎乘儀表 220° 開放弧形轉速時速表：
 * 底軌暗鈦弧＋44 條放射刻度，動態光條一般為電光青→霓虹紫，超速轉競速紅→警示黃並脈動。
 */
@Composable
fun RacingArcSpeedometer(
    speedKmh: Int?,
    speedLimitKmh: Int?,
    isOverspeed: Boolean,
    darkMode: Boolean,
    modifier: Modifier = Modifier,
    gaugeHeight: Dp = 236.dp,
) {
    val targetSweep = RacingHudGaugeMath.computeSpeedArcSweepFraction(speedKmh, speedLimitKmh, isOverspeed)
    val animatedSweep by animateFloatAsState(
        targetValue = targetSweep,
        animationSpec = tween(durationMillis = 220),
        label = "racingArcSweep",
    )
    val pulse = rememberInfiniteTransition(label = "racingArcPulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(durationMillis = 480), repeatMode = RepeatMode.Reverse),
        label = "racingArcPulseAlpha",
    )
    val barAlpha = if (isOverspeed) pulseAlpha else 1f
    val startColor = if (isOverspeed) RacingColors.RacingRed else RacingColors.ElectricCyan
    val endColor = if (isOverspeed) RacingColors.WarningYellow else RacingColors.NeonPurple
    val trackColor = if (darkMode) ArcTrackDark else ArcTrackDay
    val tickColor = if (darkMode) Color(0xFF3A465C) else Color(0xFF94A3B8)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(gaugeHeight),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 16.dp.toPx()
            val glowPx = strokePx * 2.1f
            // 220° 開放弧的垂直範圍 = r（上）＋ r·sin(20°)（下）
            val radius = min(
                size.width / 2f - glowPx / 2f,
                (size.height - glowPx) / (1f + sin(Math.toRadians(20.0)).toFloat()),
            ).coerceAtLeast(1f)
            val center = Offset(size.width / 2f, glowPx / 2f + radius)
            val arcTopLeft = Offset(center.x - radius, center.y - radius)
            val arcSize = Size(radius * 2f, radius * 2f)

            // 底軌
            drawArc(
                color = trackColor,
                startAngle = ARC_START_ANGLE,
                sweepAngle = ARC_SWEEP_ANGLE,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )

            // 44 條放射狀刻度（弧內側）
            val tickOuter = radius - strokePx * 0.9f
            for (i in 0 until ARC_TICK_COUNT) {
                val angleDeg = ARC_START_ANGLE + ARC_SWEEP_ANGLE * i / (ARC_TICK_COUNT - 1)
                val rad = Math.toRadians(angleDeg.toDouble())
                val major = i % 4 == 0
                val len = if (major) 12.dp.toPx() else 6.dp.toPx()
                val c = cos(rad).toFloat()
                val s = sin(rad).toFloat()
                drawLine(
                    color = if (major) tickColor.copy(alpha = 1f) else tickColor.copy(alpha = 0.6f),
                    start = Offset(center.x + c * tickOuter, center.y + s * tickOuter),
                    end = Offset(center.x + c * (tickOuter - len), center.y + s * (tickOuter - len)),
                    strokeWidth = if (major) 2.dp.toPx() else 1.dp.toPx(),
                )
            }

            val sweep = ARC_SWEEP_ANGLE * animatedSweep
            if (sweep > 0.5f) {
                // 以 160° 為 0 起點旋轉畫布，讓 sweepGradient 從光條起點開始漸層
                rotate(degrees = ARC_START_ANGLE, pivot = center) {
                    val brush = Brush.sweepGradient(
                        0f to startColor,
                        (ARC_SWEEP_ANGLE / 360f) to endColor,
                        0.8f to endColor,
                        1f to startColor,
                        center = center,
                    )
                    // 外層半透霓虹光暈
                    drawArc(
                        brush = brush,
                        startAngle = 0f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        alpha = 0.22f * barAlpha,
                        style = Stroke(width = glowPx, cap = StrokeCap.Round),
                    )
                    drawArc(
                        brush = brush,
                        startAngle = 0f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        alpha = barAlpha,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = 18.dp),
        ) {
            if (isOverspeed && speedKmh != null && speedLimitKmh != null) {
                val delta = (speedKmh - speedLimitKmh).coerceAtLeast(1)
                Surface(
                    color = RacingColors.RacingRed,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = "超速 +$delta km/h",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 3.dp),
                    )
                }
            } else {
                Text(
                    text = "GPS SPEED",
                    color = if (darkMode) RacingColors.TextSecondary else Color(0xFF64748B),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp,
                )
            }
            Text(
                text = speedKmh?.toString() ?: "--",
                color = when {
                    isOverspeed -> RacingColors.RacingRed
                    darkMode -> RacingColors.TextPrimary
                    else -> RacingColors.CarbonVoid
                },
                fontSize = 84.sp,
                lineHeight = 88.sp,
                fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            Text(
                text = "km/h",
                color = if (darkMode) RacingColors.ElectricCyan else Color(0xFF0891B2),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

private val LedOrange = Color(0xFFFF7043)

/**
 * 24 格獨立微切角 LED 方格倒數條。
 * - 一般：由左至右電光青→霓虹紫
 * - 逼近（[isNearWarning]，例如 `<= 200 m`）：橘→競速紅
 * - 超速：全亮，紅黃交錯高對比
 */
@Composable
fun LedSegmentedProgressBar(
    progressFraction: Float,
    modifier: Modifier = Modifier,
    isOverspeed: Boolean = false,
    isNearWarning: Boolean = false,
    darkMode: Boolean = true,
    totalSegments: Int = RacingHudGaugeMath.DEFAULT_LED_SEGMENTS,
    barHeight: Dp = 12.dp,
) {
    val lit = if (isOverspeed) {
        totalSegments.coerceAtLeast(0)
    } else {
        RacingHudGaugeMath.computeLitLedSegments(progressFraction, totalSegments)
    }
    val offColor = if (darkMode) Color(0xFF1E2636) else Color(0x3390A4AE)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight),
    ) {
        if (totalSegments <= 0) return@Canvas
        val gap = 3.dp.toPx()
        val segW = (size.width - gap * (totalSegments - 1)) / totalSegments
        if (segW <= 0f) return@Canvas
        val h = size.height
        val cut = min(segW, h) * 0.28f
        for (i in 0 until totalSegments) {
            val left = i * (segW + gap)
            val t = if (totalSegments == 1) 0f else i / (totalSegments - 1).toFloat()
            val color = when {
                i >= lit -> offColor
                isOverspeed -> if (i % 2 == 0) RacingColors.RacingRed else RacingColors.WarningYellow
                isNearWarning -> lerp(LedOrange, RacingColors.RacingRed, t)
                else -> lerp(RacingColors.ElectricCyan, RacingColors.NeonPurple, t)
            }
            // 左上／右下微切角
            val path = Path().apply {
                moveTo(left + cut, 0f)
                lineTo(left + segW, 0f)
                lineTo(left + segW, h - cut)
                lineTo(left + segW - cut, h)
                lineTo(left, h)
                lineTo(left, cut)
                close()
            }
            drawPath(path, color)
        }
    }
}

private val HudMetalBrushDark = Brush.linearGradient(listOf(Color(0xFF252D3D), Color(0xFF131822)))
private val HudMetalBrushDay = Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0)))
private val HudOverspeedBrush = Brush.linearGradient(listOf(RacingColors.OverspeedCardTop, RacingColors.OverspeedCardBot))

/**
 * 騎乘儀表 測速／區間卡外框：拉絲斜向金屬漸層＋電光青 1.5dp 邊框；超速轉紅漸層＋警示黃 2.5dp 邊框。
 */
internal fun Modifier.racingHudAlertCard(isOverspeed: Boolean, darkMode: Boolean): Modifier {
    val shape = com.motonav.app.ui.theme.RacingCardShape
    return this
        .clip(shape)
        .background(
            brush = when {
                isOverspeed -> HudOverspeedBrush
                darkMode -> HudMetalBrushDark
                else -> HudMetalBrushDay
            },
        )
        .border(
            width = if (isOverspeed) 2.5.dp else 1.5.dp,
            color = if (isOverspeed) RacingColors.WarningYellow else RacingColors.ElectricCyan,
            shape = shape,
        )
}
