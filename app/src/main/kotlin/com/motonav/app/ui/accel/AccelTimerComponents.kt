package com.motonav.app.ui.accel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.motonav.app.accel.AccelFormat
import com.motonav.app.accel.AccelHistory
import com.motonav.app.accel.AccelRecord
import com.motonav.app.accel.AccelTimerState
import com.motonav.app.di.AppGraph
import com.motonav.app.ui.theme.RacingCarbonCard
import com.motonav.app.ui.theme.RacingColors
import com.motonav.app.ui.theme.RacingDangerButton
import com.motonav.app.ui.theme.RacingPrimaryButton
import com.motonav.app.ui.theme.carbonFiberBackground
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val AccelGold = RacingColors.WarningYellow
private val PurpleTint = Color(0xFF24163A)
private val GreenTint = Color(0xFF0A281E)

/**
 * 騎乘儀表分頁的「加速計時」入口（依使用者確認的預覽圖 ①）。
 * 只放在手機端；車機畫面不新增按鍵。
 */
@Composable
fun AccelTimerEntry(
    appGraph: AppGraph,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = appGraph.accelTimer
    val history by controller.history.collectAsState()
    val state by controller.state.collectAsState()
    var showDialog by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RacingCarbonCard(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showDialog = true },
            borderColor = RacingColors.NeonPurple,
            borderWidth = 2.dp,
            background = Brush.linearGradient(listOf(PurpleTint, RacingColors.TitaniumSurface)),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Timer,
                    contentDescription = null,
                    tint = RacingColors.ElectricCyan,
                    modifier = Modifier.size(36.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("加速計時", color = RacingColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (state.isActive()) statusTitle(state) else "0–60 / 0–100 km/h",
                        color = if (state.isActive()) RacingColors.SafeEmerald else RacingColors.TextSecondary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text("›", color = RacingColors.ElectricCyan, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            }
        }
        BestCard(history = history, highlighted = false)
    }

    if (showDialog) {
        AccelTimerDialog(
            appGraph = appGraph,
            hasLocationPermission = hasLocationPermission,
            onRequestLocationPermission = onRequestLocationPermission,
            onDismiss = { showDialog = false },
        )
    }
}

@Composable
private fun BestCard(history: AccelHistory, highlighted: Boolean) {
    val bestSixty = history.records.firstOrNull { it.id == history.bestSixtyId }?.run?.zeroToSixtyMs
    val bestHundred = history.records.firstOrNull { it.id == history.bestHundredId }?.run?.zeroToHundredMs
    RacingCarbonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = if (highlighted) RacingColors.NeonPurple else RacingColors.BorderSubtle,
        borderWidth = if (highlighted) 2.dp else 1.dp,
        background = if (highlighted) {
            Brush.linearGradient(listOf(PurpleTint, RacingColors.TitaniumSurface))
        } else {
            Brush.linearGradient(listOf(RacingColors.TitaniumSurface, RacingColors.TitaniumSurface))
        },
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Text(
            "最佳成績",
            color = if (highlighted) AccelGold else RacingColors.TextSecondary,
            style = MaterialTheme.typography.labelLarge,
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            val valueColor = if (highlighted) RacingColors.TextPrimary else AccelGold
            Text("0–60  ${secondsLabel(bestSixty)}", color = valueColor, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("0–100  ${secondsLabel(bestHundred)}", color = valueColor, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
    }
}

/** 全螢幕的計時（預覽圖 ②）與紀錄（預覽圖 ③）兩頁。 */
@Composable
private fun AccelTimerDialog(
    appGraph: AppGraph,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit,
    onDismiss: () -> Unit,
) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(RacingColors.CarbonVoid)
                .carbonFiberBackground(darkMode = true)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (page == 0) "加速計時" else "加速紀錄",
                    color = RacingColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "關閉", tint = RacingColors.TextSecondary)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PageTab("計時", selected = page == 0) { page = 0 }
                PageTab("紀錄", selected = page == 1) { page = 1 }
            }
            Box(Modifier.weight(1f)) {
                if (page == 0) {
                    TimerPage(appGraph, hasLocationPermission, onRequestLocationPermission)
                } else {
                    HistoryPage(appGraph)
                }
            }
        }
    }
}

@Composable
private fun PageTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Color(0xFF003C46) else RacingColors.TitaniumSurface)
            .border(1.dp, if (selected) RacingColors.ElectricCyan else RacingColors.BorderSubtle, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (selected) RacingColors.ElectricCyan else RacingColors.TextSecondary, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TimerPage(
    appGraph: AppGraph,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit,
) {
    val controller = appGraph.accelTimer
    val state by controller.state.collectAsState()
    val fix by appGraph.realLatestFix.collectAsState()
    var feedback by remember { mutableStateOf<String?>(null) }

    val (elapsedMs, sixtyMs, hundredMs) = when (val s = state) {
        is AccelTimerState.Running -> Triple(s.elapsedMs, s.zeroToSixtyMs, null)
        is AccelTimerState.Completed -> Triple(s.run.zeroToHundredMs, s.run.zeroToSixtyMs, s.run.zeroToHundredMs)
        is AccelTimerState.Incomplete -> Triple(null, s.partial?.zeroToSixtyMs, s.partial?.zeroToHundredMs)
        else -> Triple(null, null, null)
    }
    val speedKmh = (state as? AccelTimerState.Running)?.speedKmh ?: fix?.speedKmh ?: 0f

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val bannerColor = statusColor(state)
        RacingCarbonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = bannerColor,
            borderWidth = 2.dp,
            background = Brush.linearGradient(listOf(statusTint(state), RacingColors.TitaniumSurface)),
            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
        ) {
            Text(statusTitle(state), color = bannerColor, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text(statusHint(state), color = RacingColors.TextSecondary, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }

        RacingCarbonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = RacingColors.ElectricCyan,
            borderWidth = 2.dp,
            contentPadding = PaddingValues(vertical = 16.dp, horizontal = 24.dp),
        ) {
            Text("經過時間", color = RacingColors.TextSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text(
                AccelFormat.seconds(elapsedMs ?: 0L),
                color = RacingColors.TextPrimary,
                fontSize = 88.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("s", color = RacingColors.ElectricCyan, fontSize = 20.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(RacingColors.TitaniumElevated),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth((speedKmh / 100f).coerceIn(0f, 1f))
                        .clip(RoundedCornerShape(7.dp))
                        .background(RacingColors.ElectricCyan),
                )
            }
            Text(
                "${speedKmh.toInt()} km/h",
                color = RacingColors.ElectricCyan,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ResultCard("0–60 km/h", sixtyMs, Modifier.weight(1f))
            ResultCard("0–100 km/h", hundredMs, Modifier.weight(1f))
        }

        if (state.isActive()) {
            RacingDangerButton(
                onClick = { controller.cancel(); feedback = null },
                modifier = Modifier.fillMaxWidth().height(58.dp),
            ) {
                Text("取消計時", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        } else {
            RacingPrimaryButton(
                onClick = start@{
                    if (!appGraph.isTripActive.value) {
                        if (!hasLocationPermission && !appGraph.hasLocationPermission()) {
                            onRequestLocationPermission()
                            feedback = "請先授予定位權限，再開始計時"
                            return@start
                        }
                        val result = appGraph.startCruiseTrip()
                        if (result.isFailure) {
                            feedback = "無法取得定位：${result.exceptionOrNull()?.message}"
                            return@start
                        }
                        feedback = "已自動開始巡航以取得定位"
                    } else {
                        feedback = null
                    }
                    controller.arm()
                },
                modifier = Modifier.fillMaxWidth().height(58.dp),
            ) {
                Text(
                    if (state is AccelTimerState.Idle) "開始計時" else "再測一次",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            }
        }
        Text(
            feedback ?: "減速回靜止或 60 秒未達即判定未完成；完成後語音播報",
            color = RacingColors.TextSecondary,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ResultCard(label: String, ms: Long?, modifier: Modifier) {
    val reached = ms != null
    RacingCarbonCard(
        modifier = modifier,
        borderColor = if (reached) RacingColors.NeonPurple else RacingColors.BorderSubtle,
        borderWidth = if (reached) 2.dp else 1.dp,
        contentPadding = PaddingValues(vertical = 14.dp),
    ) {
        Text(label, color = RacingColors.TextSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Text(
            secondsLabel(ms),
            color = if (reached) RacingColors.TextPrimary else RacingColors.TextSecondary,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun HistoryPage(appGraph: AppGraph) {
    val controller = appGraph.accelTimer
    val history by controller.history.collectAsState()
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.TAIWAN) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { BestCard(history = history, highlighted = true) }
        if (history.records.isEmpty()) {
            item {
                Text(
                    "尚無紀錄。抵達 60 km/h 的測試會自動收錄。",
                    color = RacingColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                )
            }
        }
        items(history.records, key = { it.id }) { record ->
            HistoryRow(
                record = record,
                date = formatter.format(Date(record.run.startedAtEpochMs)),
                bestSixty = record.id == history.bestSixtyId,
                bestHundred = record.id == history.bestHundredId,
                onDelete = { controller.delete(record.id) },
            )
        }
    }
}

@Composable
private fun HistoryRow(
    record: AccelRecord,
    date: String,
    bestSixty: Boolean,
    bestHundred: Boolean,
    onDelete: () -> Unit,
) {
    RacingCarbonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = if (bestSixty || bestHundred) RacingColors.ElectricCyan else RacingColors.BorderSubtle,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(date, color = RacingColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            HistoryValue("0–60", record.run.zeroToSixtyMs, bestSixty, Modifier.weight(1f))
            HistoryValue("0–100", record.run.zeroToHundredMs, bestHundred, Modifier.weight(1f))
            OutlinedButton(
                onClick = onDelete,
                border = androidx.compose.foundation.BorderStroke(1.dp, RacingColors.RacingRed),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text("刪除", color = RacingColors.ErrorTextBright, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun HistoryValue(label: String, ms: Long?, best: Boolean, modifier: Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = RacingColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
            if (best) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "最佳",
                    color = AccelGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF3C3200))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        if (ms == null) {
            Text("未完成", color = RacingColors.TextSecondary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        } else {
            Text(
                "${AccelFormat.seconds(ms)} s",
                color = if (best) AccelGold else RacingColors.TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private fun AccelTimerState.isActive(): Boolean =
    this is AccelTimerState.WaitingForStop || this is AccelTimerState.Ready || this is AccelTimerState.Running

private fun secondsLabel(ms: Long?): String = if (ms == null) "—" else "${AccelFormat.seconds(ms)} s"

private fun statusTitle(state: AccelTimerState): String = when (state) {
    AccelTimerState.Idle -> "尚未開始"
    AccelTimerState.WaitingForStop -> "請先停車"
    AccelTimerState.Ready -> "停車待命"
    is AccelTimerState.Running -> "計時中"
    is AccelTimerState.Completed -> "完成"
    is AccelTimerState.Incomplete -> when (state.reason) {
        AccelTimerState.Reason.STOPPED -> "未完成：中途停下"
        AccelTimerState.Reason.TIMEOUT -> "未完成：超過 60 秒"
        AccelTimerState.Reason.GPS_LOST -> "未完成：定位中斷"
    }
}

private fun statusHint(state: AccelTimerState): String = when (state) {
    AccelTimerState.Idle -> "按「開始計時」後停車待命"
    AccelTimerState.WaitingForStop -> "車速降到 3 km/h 以下即可待命"
    AccelTimerState.Ready, is AccelTimerState.Running -> "停車待命 → 起步即自動起算"
    is AccelTimerState.Completed -> "成績已存入紀錄"
    is AccelTimerState.Incomplete ->
        if (state.partial?.zeroToSixtyMs != null) "已達 0–60，成績已存入紀錄" else "未達 60 km/h，不列入紀錄"
}

private fun statusColor(state: AccelTimerState): Color = when (state) {
    AccelTimerState.Idle -> RacingColors.BorderSubtle
    AccelTimerState.WaitingForStop -> RacingColors.WarningYellow
    AccelTimerState.Ready, is AccelTimerState.Running -> RacingColors.SafeEmerald
    is AccelTimerState.Completed -> RacingColors.ElectricCyan
    is AccelTimerState.Incomplete -> RacingColors.RacingRed
}

private fun statusTint(state: AccelTimerState): Color = when (state) {
    AccelTimerState.Ready, is AccelTimerState.Running -> GreenTint
    is AccelTimerState.Incomplete -> RacingColors.DarkErrorCard
    else -> RacingColors.TitaniumSurface
}
