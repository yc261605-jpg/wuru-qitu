package com.motonav.app.ui.hud

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.CameraType
import com.motonav.app.ui.theme.RacingButtonShape
import com.motonav.app.ui.theme.RacingCardShape
import com.motonav.app.ui.theme.RacingColors
import java.util.Locale

private fun formatSectionKm(meters: Int): String = String.format(Locale.US, "%.1f", meters / 1000.0)

private fun graceLabel(state: ActiveSectionSpeedState): String {
    val grace = state.graceRemainingSec ?: return "均速監控中"
    return when {
        grace > 0 -> "寬限 剩 $grace 秒"
        state.isAverageOverspeed -> "已達安全時間"
        else -> "可安全通過"
    }
}

private fun progressLabel(state: ActiveSectionSpeedState): String {
    val length = state.sectionLengthM
    val remaining = state.remainingDistanceM
    return if (length != null && remaining != null) {
        "剩餘 ${formatSectionKm(remaining)} km / 總長 ${formatSectionKm(length)} km"
    } else {
        "已行駛 ${state.traveledDistanceM} m · 已耗 ${state.elapsedSec} 秒 · 均速監控中"
    }
}

/** M3-T2：HUD 區間測速神盾計時卡（大字平均時速、寬限秒數、進度）。 */
@Composable
fun SectionSpeedHudCard(
    state: ActiveSectionSpeedState,
    nearbyAlert: ActiveCameraAlert?,
    darkMode: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val over = state.isAverageOverspeed
    val primary = if (over || darkMode) RacingColors.TextPrimary else Color(0xFF111111)
    val averageColor = when {
        over -> RacingColors.WarningYellow
        darkMode -> RacingColors.SafeEmerald
        else -> Color(0xFF2E7D32)
    }
    val accent = when {
        over -> RacingColors.WarningYellow
        darkMode -> RacingColors.ElectricCyan
        else -> Color(0xFF0891B2)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .racingHudAlertCard(isOverspeed = over, darkMode = darkMode)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SpeedLimitSignCanvas(
                speedLimitKmh = state.speedLimitKmh,
                cameraType = CameraType.SECTION_SPEED,
                darkMode = darkMode,
                overspeed = over,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (state.isTunnelEstimated) "區間平均時速（訊號中斷推估）" else "區間平均時速",
                    color = accent,
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    text = "${state.averageSpeedKmh}",
                    color = averageColor,
                    fontSize = 52.sp,
                    lineHeight = 56.sp,
                    fontWeight = FontWeight.Black,
                    fontStyle = FontStyle.Italic,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
            TextButton(onClick = onDismiss) {
                Text("結束", color = primary)
            }
        }
        Text(
            text = graceLabel(state),
            color = if (state.graceRemainingSec == 0 && !over) averageColor else primary,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        if (over) {
            Text(
                text = state.recommendedMaxSpeedKmh?.let { "平均超速！建議時速 $it 以下" } ?: "平均超速，請減速",
                color = RacingColors.WarningYellow,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        if (state.sectionLengthM != null) {
            LedSegmentedProgressBar(
                progressFraction = state.progressFraction,
                isOverspeed = over,
                darkMode = darkMode,
            )
        }
        Text(
            text = progressLabel(state),
            color = primary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (nearbyAlert != null) {
            Text(
                text = "前方 ${nearbyAlert.camera.cameraType.shortLabel} · 限速 ${nearbyAlert.camera.speedLimitKmh}" +
                    " · 剩 ${nearbyAlert.distanceM} m",
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RacingButtonShape)
                    .background(
                        if (nearbyAlert.isOverspeed) RacingColors.RacingRed else RacingColors.TitaniumElevated,
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

/** M3-T2：手機導航畫面的精簡區間橫幅。 */
@Composable
fun CompactSectionSpeedBanner(
    state: ActiveSectionSpeedState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val over = state.isAverageOverspeed
    val grace = state.graceRemainingSec
    val headline = "均速 ${state.averageSpeedKmh} | " +
        if (grace != null) "寬限 ${grace}秒" else "已耗 ${state.elapsedSec}秒"
    val distance = state.remainingDistanceM?.let { "剩 ${formatSectionKm(it)} km" }
        ?: "已行駛 ${state.traveledDistanceM} m"
    val advice = if (over) state.recommendedMaxSpeedKmh?.let { " · 建議 $it 以下" }.orEmpty() else ""
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 78.dp)
            .clip(RacingCardShape)
            .background(
                if (over) {
                    Brush.linearGradient(listOf(RacingColors.OverspeedCardTop, RacingColors.OverspeedCardBot))
                } else {
                    Brush.linearGradient(listOf(Color(0xF2252D3D), Color(0xF2131822)))
                },
            )
            .border(
                width = if (over) 2.5.dp else 1.5.dp,
                color = if (over) RacingColors.WarningYellow else RacingColors.ElectricCyan,
                shape = RacingCardShape,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SpeedLimitSignCanvas(
            speedLimitKmh = state.speedLimitKmh,
            cameraType = CameraType.SECTION_SPEED,
            darkMode = true,
            overspeed = over,
            size = 56.dp,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = headline,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$distance · 限速 ${state.speedLimitKmh}$advice",
                color = if (over) Color(0xFFFFF59D) else RacingColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onDismiss) {
            Text("✕", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}
