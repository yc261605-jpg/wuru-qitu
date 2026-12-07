package com.motonav.app.ui.nav

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import com.motonav.app.core.navapi.VehicleIconRenderer

/**
 * v1.5.0：無圓框自車圖示縮圖（直接以 VehicleIconRenderer 繪製，與地圖顯示同一套素材）。
 * [size] 為預覽高度；直式點陣圖以 Fit 置中，寬度約為高度的 0.46。
 */
@Composable
fun VehicleIconBadgePreview(
    preferences: VehicleIconPreferences,
    darkMode: Boolean = false,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val renderer = remember(context) { VehicleIconRenderer(context) }
    val heightPx = with(LocalDensity.current) { size.roundToPx() }
    val imageBitmap = remember(renderer, preferences.style, darkMode, heightPx) {
        renderer.renderAtHeight(preferences.style, darkMode, heightPx).asImageBitmap()
    }
    Image(
        bitmap = imageBitmap,
        contentDescription = preferences.summaryLabel(),
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

private data class VehicleStyleOption(
    val style: VehicleIconStyle,
    val title: String,
    val subtitle: String,
)

private val STYLE_OPTIONS = listOf(
    VehicleStyleOption(VehicleIconStyle.PURPLE_CARBON_MOTO, "紫電碳纖重機〔推薦〕", "碳纖車身＋紫電霓虹，夜間辨識最清楚"),
    VehicleStyleOption(VehicleIconStyle.RED_TITANIUM_MOTO, "賽道紅銀重機", "賽道紅烤漆＋鈦銀油箱"),
    VehicleStyleOption(VehicleIconStyle.DEFAULT, "系統原生箭頭", "使用導航引擎內建的藍色箭頭"),
)

/**
 * v1.5.0：地圖自車圖示選擇器（96dp 無圓框即時預覽＋日／夜模擬道路底圖＋3 張樣式選項卡）。
 */
@Composable
fun VehicleIconPickerDialog(
    current: VehicleIconPreferences,
    onSelect: (VehicleIconPreferences) -> Unit,
    onDismiss: () -> Unit,
) {
    var previewDark by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "地圖自車圖示",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1. 頂部即時預覽區（日／夜模擬道路底圖）
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (previewDark) Color(0xFF0B0D12) else Color(0xFFE8ECF1),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp, horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(132.dp)
                                .clip(RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            SimulatedRoadBackdrop(dark = previewDark)
                            VehicleIconBadgePreview(
                                preferences = current,
                                darkMode = previewDark,
                                size = 96.dp,
                            )
                        }
                        Text(
                            text = current.summaryLabel(),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (previewDark) Color.White else Color(0xFF0F172A),
                        )
                        Text(
                            text = "無圓框高解析純機車圖示，隨行進方向旋轉",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (previewDark) Color(0xFF5CEBFF) else Color(0xFF475569),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !previewDark,
                                onClick = { previewDark = false },
                                leadingIcon = {
                                    Icon(Icons.Default.LightMode, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text("日間底圖") },
                            )
                            FilterChip(
                                selected = previewDark,
                                onClick = { previewDark = true },
                                leadingIcon = {
                                    Icon(Icons.Default.DarkMode, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text("夜間底圖") },
                            )
                        }
                    }
                }

                // 2. 三張樣式選項卡
                Text(
                    text = "圖示樣式",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in STYLE_OPTIONS) {
                        StyleOptionCard(
                            option = option,
                            selected = current.style == option.style,
                            darkMode = previewDark,
                            onClick = { onSelect(current.copy(style = option.style)) },
                        )
                    }
                }

                Text(
                    text = "設定會自動儲存，並即時同步至手機導航地圖與 Android Auto 車機畫面。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成")
            }
        },
    )
}

@Composable
private fun StyleOptionCard(
    option: VehicleStyleOption,
    selected: Boolean,
    darkMode: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) Color(0xFF00E5FF) else MaterialTheme.colorScheme.outlineVariant,
        ),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 52.dp)
                    .clip(RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                SimulatedRoadBackdrop(dark = darkMode, compact = true)
                VehicleIconBadgePreview(
                    preferences = VehicleIconPreferences(style = option.style),
                    darkMode = darkMode,
                    size = 44.dp,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = option.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                )
                Text(
                    text = option.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "已選擇${option.title}",
                    tint = Color(0xFF00B8D4),
                    modifier = Modifier.width(22.dp),
                )
            }
        }
    }
}

/** 日／夜模擬道路底圖：純色地面＋直向道路＋虛線分隔線。 */
@Composable
private fun SimulatedRoadBackdrop(dark: Boolean, compact: Boolean = false) {
    val ground = if (dark) Color(0xFF1A1E26) else Color(0xFFE6EBE3)
    val road = if (dark) Color(0xFF2C323D) else Color(0xFFFFFFFF)
    val edge = if (dark) Color(0xFF3A4250) else Color(0xFFCBD2DC)
    val lane = if (dark) Color(0xFF8A94A6) else Color(0xFFF2B33D)
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(ground)
        val roadWidth = if (compact) size.width * 0.8f else size.width * 0.32f
        val left = (size.width - roadWidth) / 2f
        drawRect(edge, topLeft = Offset(left - 2f, 0f), size = Size(roadWidth + 4f, size.height))
        drawRect(road, topLeft = Offset(left, 0f), size = Size(roadWidth, size.height))
        if (!compact) {
            drawLine(
                color = lane,
                start = Offset(size.width / 2f, 0f),
                end = Offset(size.width / 2f, size.height),
                strokeWidth = 3f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 14f)),
            )
        }
    }
}
