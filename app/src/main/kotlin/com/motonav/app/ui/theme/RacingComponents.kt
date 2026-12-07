package com.motonav.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 卡片：左上／右下大切角、右上／左下小切角的賽車儀表造型 */
val RacingCardShape = CutCornerShape(topStart = 14.dp, topEnd = 4.dp, bottomEnd = 14.dp, bottomStart = 4.dp)

/** 按鈕：同方向、較小比例的切角 */
val RacingButtonShape = CutCornerShape(topStart = 10.dp, topEnd = 3.dp, bottomEnd = 10.dp, bottomStart = 3.dp)

/** 拉絲鈦金屬垂直漸層（卡片底） */
val RacingBrushedTitaniumBrush = Brush.verticalGradient(
    colors = listOf(Color(0xFF1E2534), Color(0xFF121720)),
)

/** 碳纖暗紋透明度（極淡，只增加質感不干擾文字） */
internal const val CARBON_WEAVE_ALPHA = 0.045f

/**
 * 碳纖切角卡片：Surface ＋ [RacingCardShape] ＋ 拉絲鈦金屬垂直漸層 ＋ 可選邊框。
 * 一般卡片用 [RacingColors.BorderSubtle]，重點卡片傳 [RacingColors.BorderCyanGlow]。
 */
@Composable
fun RacingCarbonCard(
    modifier: Modifier = Modifier,
    borderColor: Color? = RacingColors.BorderSubtle,
    borderWidth: Dp = 1.dp,
    shape: Shape = RacingCardShape,
    background: Brush = RacingBrushedTitaniumBrush,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = Color.Transparent,
        contentColor = RacingColors.TextPrimary,
        border = borderColor?.let { BorderStroke(borderWidth, it) },
    ) {
        Column(
            modifier = Modifier
                .background(background)
                .padding(contentPadding),
            content = content,
        )
    }
}

/**
 * 低開銷斜向微碳纖暗紋：純 drawBehind 畫兩組交錯細斜線，不引入任何點陣資源。
 * 夜間用白色細線、日間用黑色細線，透明度固定 [CARBON_WEAVE_ALPHA]。
 */
fun Modifier.carbonFiberBackground(darkMode: Boolean): Modifier = this.drawBehind {
    val lineColor = (if (darkMode) Color.White else Color.Black).copy(alpha = CARBON_WEAVE_ALPHA)
    val step = 6.dp.toPx()
    val stroke = 1.dp.toPx()
    val w = size.width
    val h = size.height
    var x = -h
    while (x < w) {
        drawLine(lineColor, Offset(x, h), Offset(x + h, 0f), strokeWidth = stroke)
        x += step
    }
    var x2 = 0f
    while (x2 < w + h) {
        drawLine(lineColor.copy(alpha = CARBON_WEAVE_ALPHA * 0.6f), Offset(x2, h), Offset(x2 - h, 0f), strokeWidth = stroke)
        x2 += step * 2
    }
}

/**
 * 電光青實心切角主按鈕（深黑粗字 #071018）。
 * [containerColor]／[contentColor] 只供同一畫面需要第二顆主按鈕時換成霓虹紫等副色。
 */
@Composable
fun RacingPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = RacingColors.ElectricCyan,
    contentColor: Color = RacingColors.OnCyan,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RacingButtonShape,
        contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = RacingColors.TitaniumElevated,
            disabledContentColor = RacingColors.TextSecondary,
        ),
    ) {
        ProvideTextStyle(LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)) {
            content()
        }
    }
}

/** 競速紅實心切角危險按鈕（純白粗字） */
@Composable
fun RacingDangerButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RacingButtonShape,
        contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = RacingColors.RacingRed,
            contentColor = Color.White,
            disabledContainerColor = RacingColors.TitaniumElevated,
            disabledContentColor = RacingColors.TextSecondary,
        ),
    ) {
        ProvideTextStyle(LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)) {
            content()
        }
    }
}
