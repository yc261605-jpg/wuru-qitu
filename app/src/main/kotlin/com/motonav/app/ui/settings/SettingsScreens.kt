package com.motonav.app.ui.settings

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.motonav.app.BuildConfig
import com.motonav.app.core.model.AudioAlertPreferences
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideDay
import com.motonav.app.core.model.RideLogMode
import com.motonav.app.core.model.RideLogRetention
import com.motonav.app.core.model.RideRecord
import com.motonav.app.di.AppGraph
import com.motonav.app.ui.theme.RacingCarbonCard
import com.motonav.app.ui.theme.RacingColors
import com.motonav.app.ui.theme.carbonFiberBackground
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt

/** v1.8.0：設定頁內的子畫面 */
sealed interface SettingsRoute {
    data object Main : SettingsRoute
    data object RideLog : SettingsRoute
    data class RideDetail(val id: String) : SettingsRoute
    data class DayDetail(val date: LocalDate) : SettingsRoute
}

/**
 * v1.8.0：設定頁容器（音量、記錄騎乘、騎乘紀錄）。
 * 畫面本體拆成無狀態的 *Content，方便預覽截圖與測試。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsHost(
    appGraph: AppGraph,
    route: SettingsRoute,
    onNavigate: (SettingsRoute?) -> Unit,
) {
    val audio by appGraph.audioPreferences.collectAsState()
    val rideLogEnabled by appGraph.rideLogEnabled.collectAsState()
    val records by appGraph.rideRecords.collectAsState()
    val rideMode by appGraph.rideLogMode.collectAsState(initial = RideLogMode.TRIP)
    val zone = remember { ZoneId.systemDefault() }
    val days = remember(records, zone) { RideDay.group(records, zone) }
    LaunchedEffect(route) {
        if (route == SettingsRoute.RideLog) appGraph.refreshRideRecords()
    }

    val back: () -> Unit = {
        when (route) {
            SettingsRoute.Main -> onNavigate(null)
            SettingsRoute.RideLog -> onNavigate(SettingsRoute.Main)
            is SettingsRoute.RideDetail, is SettingsRoute.DayDetail -> onNavigate(SettingsRoute.RideLog)
        }
    }
    BackHandler(onBack = back)

    val title = when (route) {
        SettingsRoute.Main -> "設定"
        SettingsRoute.RideLog -> "騎乘紀錄"
        is SettingsRoute.RideDetail -> "騎乘明細"
        is SettingsRoute.DayDetail -> "單日騎乘明細"
    }

    SettingsScaffold(title = title, onBack = back) {
        when (route) {
            SettingsRoute.Main -> SettingsContent(
                audio = audio,
                onAudioChange = appGraph::setAudioPreferences,
                rideLogEnabled = rideLogEnabled,
                onRideLogEnabledChange = appGraph::setRideLogEnabled,
                rideCount = if (rideMode == RideLogMode.DAY) days.size else records.size,
                rideMode = rideMode,
                onRideModeChange = appGraph::setRideLogMode,
                onOpenRideLog = { onNavigate(SettingsRoute.RideLog) },
            )
            SettingsRoute.RideLog -> RideLogListContent(
                records = records,
                zone = zone,
                onOpen = { onNavigate(SettingsRoute.RideDetail(it.id)) },
                days = days.takeIf { rideMode == RideLogMode.DAY },
                onOpenDay = { onNavigate(SettingsRoute.DayDetail(it.date)) },
                onDeleteAll = appGraph::deleteAllRideRecords,
            )
            is SettingsRoute.DayDetail -> {
                val day = days.firstOrNull { it.date == route.date }
                if (day == null) EmptyHint("這天的紀錄已刪除或已超過 30 天。")
                else RideDayDetailContent(day)
            }
            is SettingsRoute.RideDetail -> {
                val record = records.firstOrNull { it.id == route.id }
                if (record == null) {
                    EmptyHint("這筆紀錄已刪除或已超過 30 天。")
                } else {
                    RideLogDetailContent(
                        record = record,
                        zone = zone,
                        onDelete = {
                            appGraph.deleteRideRecord(record.id) { onNavigate(SettingsRoute.RideLog) }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        containerColor = RacingColors.CarbonVoid,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = RacingColors.CarbonBar,
                    titleContentColor = RacingColors.TextPrimary,
                    navigationIconContentColor = RacingColors.ElectricCyan,
                ),
                title = { Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { inner ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .carbonFiberBackground(darkMode = true),
        ) {
            content()
        }
    }
}

// ───────────────────────── 設定主頁 ─────────────────────────

@Composable
fun SettingsContent(
    audio: AudioAlertPreferences,
    onAudioChange: (AudioAlertPreferences) -> Unit,
    rideLogEnabled: Boolean,
    onRideLogEnabledChange: (Boolean) -> Unit,
    rideCount: Int,
    onOpenRideLog: () -> Unit,
    rideMode: RideLogMode = RideLogMode.TRIP,
    onRideModeChange: (RideLogMode) -> Unit = {},
) {
    val context = LocalContext.current
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var editGoogleKey by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SectionTitle("音量")
        RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
            PercentSlider(
                label = "提示音量",
                description = "App 自己的測速、超速與導航語音及提示音。",
                percent = audio.promptVolumePercent,
                onChange = { onAudioChange(audio.copy(promptVolumePercent = it)) },
            )
            Spacer(Modifier.height(12.dp))
            SwitchRow(
                label = "提示時自動調高音量",
                description = "播報測速、超速、導航提示時暫時調高到目標音量，播完恢復原音量；其他音樂會自動壓低。",
                checked = audio.boostEnabled,
                onCheckedChange = { onAudioChange(audio.copy(boostEnabled = it)) },
            )
            if (audio.boostEnabled) {
                Spacer(Modifier.height(8.dp))
                PercentSlider(
                    label = "目標音量",
                    description = null,
                    percent = audio.boostTargetPercent,
                    onChange = { onAudioChange(audio.copy(boostTargetPercent = it)) },
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.DirectionsCar,
                    contentDescription = null,
                    tint = RacingColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "接上車機時，音量由車機控制。",
                    color = RacingColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        SectionTitle("騎乘紀錄")
        RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
            SwitchRow(
                label = "記錄騎乘",
                description = "開始導航或巡航時記錄日期、時間、距離、最高與平均時速及路線。" +
                    "只存在這支手機、不會上傳，保留最近 ${RideLogRetention.RETENTION_DAYS} 天。",
                checked = rideLogEnabled,
                onCheckedChange = onRideLogEnabledChange,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("紀錄方式", color = RacingColors.TextPrimary)
                RideLogMode.entries.forEach { mode ->
                    FilterChip(
                        selected = rideMode == mode,
                        onClick = { onRideModeChange(mode) },
                        label = { Text(mode.label) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenRideLog)
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "查看騎乘紀錄",
                    color = RacingColors.ElectricCyan,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$rideCount 筆",
                    color = RacingColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = RacingColors.ElectricCyan,
                )
            }
        }

        if (BuildConfig.IS_PUBLIC_EDITION) {
            SectionTitle("Google API 金鑰")
            RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                OutlinedButton(onClick = { editGoogleKey = true }) { Text("更換或清除金鑰") }
            }
        }

        if (BuildConfig.IS_FEEDBACK_ENABLED) {
            SectionTitle("意見回饋")
            RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                OutlinedButton(onClick = { showFeedbackDialog = true }) {
                    Text("意見回饋", color = RacingColors.ElectricCyan)
                }
            }
        }
    }

    if (editGoogleKey) {
        GoogleKeyEditor(activity = context as Activity, initialSetup = false, onDismiss = { editGoogleKey = false })
    }

    if (showFeedbackDialog) {
        FeedbackDialog(
            onDismiss = { showFeedbackDialog = false },
            onOpen = {
                showFeedbackDialog = false
                FeedbackForm.open(context)
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        color = RacingColors.ElectricCyan,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun PercentSlider(
    label: String,
    description: String?,
    percent: Int,
    onChange: (Int) -> Unit,
) {
    // 拖動時只更新畫面，放開才寫入設定，避免每一格都觸發 DataStore 寫入
    var dragging by remember { mutableStateOf(false) }
    var local by remember { mutableFloatStateOf(percent.toFloat()) }
    val shown = if (dragging) local else percent.toFloat()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = RacingColors.TextPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text("${shown.roundToInt()}%", color = RacingColors.ElectricCyan, fontWeight = FontWeight.Bold)
    }
    if (description != null) {
        Text(description, color = RacingColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
    }
    Slider(
        value = shown,
        onValueChange = {
            dragging = true
            local = it
        },
        onValueChangeFinished = {
            dragging = false
            onChange(local.roundToInt().coerceIn(0, 100))
        },
        valueRange = 0f..100f,
        steps = 19,
        colors = SliderDefaults.colors(
            thumbColor = RacingColors.ElectricCyan,
            activeTrackColor = RacingColors.ElectricCyan,
            inactiveTrackColor = RacingColors.BorderSubtle,
        ),
    )
}

@Composable
private fun SwitchRow(
    label: String,
    description: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = RacingColors.TextPrimary, fontWeight = FontWeight.Bold)
            if (description != null) {
                Text(description, color = RacingColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = RacingColors.OnCyan,
                checkedTrackColor = RacingColors.ElectricCyan,
            ),
        )
    }
}

@Composable
private fun EmptyHint(text: String) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = RacingColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
    }
}

// ───────────────────────── 騎乘紀錄列表 ─────────────────────────

@Composable
fun RideLogListContent(
    records: List<RideRecord>,
    zone: ZoneId,
    onOpen: (RideRecord) -> Unit,
    onDeleteAll: () -> Unit,
    days: List<RideDay>? = null,
    onOpenDay: (RideDay) -> Unit = {},
) {
    var confirmDeleteAll by remember { mutableStateOf(false) }
    if (records.isEmpty()) {
        EmptyHint("還沒有騎乘紀錄。\n到「設定」開啟「記錄騎乘」後，開始導航或巡航就會自動記錄。")
        return
    }
    val grouped = remember(records, zone) { records.groupBy { it.localDate(zone) }.toList() }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "最近 ${RideLogRetention.RETENTION_DAYS} 天 · ${days?.size ?: records.size} 筆",
                    color = RacingColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { confirmDeleteAll = true },
                    border = BorderStroke(1.dp, RacingColors.ErrorTextBright),
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = null,
                        tint = RacingColors.ErrorTextBright,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("清除全部", color = RacingColors.ErrorTextBright, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (days != null) {
            items(days, key = { it.date.toString() }) { day ->
                RacingCarbonCard(
                    modifier = Modifier.fillMaxWidth().clickable { onOpenDay(day) },
                    contentPadding = PaddingValues(14.dp),
                ) {
                    DayHeader(day.date, day.rides)
                }
            }
        } else grouped.forEach { (date, dayRecords) ->
            item(key = "day-$date") {
                DayHeader(date, dayRecords)
            }
            items(dayRecords, key = { it.id }) { record ->
                RideRow(record, zone, onClick = { onOpen(record) })
            }
        }
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("清除全部騎乘紀錄？") },
            text = { Text("將刪除 ${records.size} 筆騎乘紀錄，無法復原。") },
            confirmButton = {
                OutlinedButton(
                    border = BorderStroke(1.dp, RacingColors.ErrorTextBright),
                    onClick = {
                        confirmDeleteAll = false
                        onDeleteAll()
                    },
                ) {
                    Text("清除", color = RacingColors.ErrorTextBright, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DayHeader(date: LocalDate, records: List<RideRecord>) {
    val totalKm = records.sumOf { it.distanceM } / 1000.0
    val totalMs = records.sumOf { it.durationMs }
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 4.dp)) {
        Text(
            text = RideFormat.date(date),
            color = RacingColors.ElectricCyan,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${RideFormat.km(totalKm)} · ${RideFormat.duration(totalMs)}",
            color = RacingColors.TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun RideRow(record: RideRecord, zone: ZoneId, onClick: () -> Unit) {
    RacingCarbonCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${RideFormat.time(record.startMs, zone)}–${RideFormat.time(record.endMs, zone)} · ${record.kind.label}",
                    color = RacingColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${RideFormat.km(record.distanceM / 1000.0)} · ${RideFormat.duration(record.durationMs)} · " +
                        "最高 ${record.maxSpeedKmh.roundToInt()} km/h",
                    color = RacingColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = RacingColors.ElectricCyan)
        }
    }
}

// ───────────────────────── 騎乘明細 ─────────────────────────

@Composable
fun RideLogDetailContent(
    record: RideRecord,
    zone: ZoneId,
    onDelete: () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "${RideFormat.date(record.localDate(zone))} · ${record.kind.label}",
            color = RacingColors.ElectricCyan,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
            RideRouteCanvas(
                track = record.track,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.2f),
            )
        }
        RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
            StatRow(
                "開始" to RideFormat.time(record.startMs, zone),
                "結束" to RideFormat.time(record.endMs, zone),
                "騎乘時間" to RideFormat.duration(record.durationMs),
            )
            Spacer(Modifier.height(14.dp))
            StatRow(
                "距離" to RideFormat.km(record.distanceM / 1000.0),
                "最高時速" to "${record.maxSpeedKmh.roundToInt()} km/h",
                "平均時速" to "${record.avgSpeedKmh.roundToInt()} km/h",
            )
        }
        Text(
            text = "紀錄只存在這支手機，不會上傳。",
            color = RacingColors.TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(
            onClick = { confirmDelete = true },
            border = BorderStroke(1.dp, RacingColors.ErrorTextBright),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = null,
                tint = RacingColors.ErrorTextBright,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text("刪除這筆紀錄", color = RacingColors.ErrorTextBright, fontWeight = FontWeight.Bold)
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("刪除這筆騎乘紀錄？") },
            text = { Text("刪除後無法復原。") },
            confirmButton = {
                OutlinedButton(
                    border = BorderStroke(1.dp, RacingColors.ErrorTextBright),
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                ) {
                    Text("刪除", color = RacingColors.ErrorTextBright, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

@Composable
internal fun RideDayDetailContent(day: RideDay) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            "${RideFormat.date(day.date)} · ${day.rides.size} 趟",
            color = RacingColors.ElectricCyan,
            style = MaterialTheme.typography.titleMedium,
        )
        RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
            RideTracksCanvas(day.rides.map { it.track }, Modifier.fillMaxWidth().aspectRatio(1.2f))
        }
        Text("綠點為起點，紅點為終點", color = RacingColors.TextSecondary)
        RacingCarbonCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
            StatRow("總距離" to RideFormat.km(day.distanceM / 1000.0), "總騎乘時間" to RideFormat.duration(day.durationMs))
            Spacer(Modifier.height(14.dp))
            StatRow(
                "最高時速" to "${day.maxSpeedKmh.roundToInt()} km/h",
                "平均時速" to "${day.avgSpeedKmh.roundToInt()} km/h",
            )
        }
    }
}

@Composable
private fun StatRow(vararg stats: Pair<String, String>) {
    Row(modifier = Modifier.fillMaxWidth()) {
        stats.forEach { (label, value) ->
            Column(modifier = Modifier.weight(1f)) {
                Text(label, color = RacingColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
                Text(
                    value,
                    color = RacingColors.TextPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 路線簡圖：以等距投影把軌跡畫在畫布上（不呼叫地圖 API，離線也能看），起點綠點、終點紅點。
 */
@Composable
fun RideRouteCanvas(track: List<GeoPoint>, modifier: Modifier = Modifier) {
    RideTracksCanvas(listOf(track).filter { it.size >= 2 }, modifier)
}

@Composable
private fun RideTracksCanvas(tracks: List<List<GeoPoint>>, modifier: Modifier) {
    val segments = remember(tracks) { tracks.filter { it.isNotEmpty() } }
    val points = remember(segments) { segments.flatten() }
    Box(
        modifier = modifier.background(Color(0xFF0E141E)),
        contentAlignment = Alignment.Center,
    ) {
        if (points.isEmpty()) {
            Text("軌跡點不足，無法繪製路線", color = RacingColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
            return@Box
        }
        Canvas(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            val allPoints = RideRouteProjection.project(points, size.width, size.height)
            var offset = 0
            segments.forEach { segment ->
                val projected = allPoints.subList(offset, offset + segment.size)
                offset += segment.size
                val path = Path().apply {
                    projected.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
                }
                drawPath(path, RacingColors.ElectricCyan.copy(alpha = 0.25f), style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path, RacingColors.ElectricCyan, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawCircle(Color.White, radius = 8.dp.toPx(), center = projected.first())
                drawCircle(RacingColors.SafeEmerald, radius = 6.dp.toPx(), center = projected.first())
                drawCircle(Color.White, radius = 8.dp.toPx(), center = projected.last())
                drawCircle(RacingColors.RacingRed, radius = if (projected.first() == projected.last()) 3.dp.toPx() else 6.dp.toPx(), center = projected.last())
            }
        }
    }
}

/** 軌跡經緯度 → 畫布座標（北方朝上、等比縮放置中） */
internal object RideRouteProjection {
    fun project(track: List<GeoPoint>, width: Float, height: Float): List<Offset> {
        val minLat = track.minOf { it.lat }
        val maxLat = track.maxOf { it.lat }
        val minLng = track.minOf { it.lng }
        val maxLng = track.maxOf { it.lng }
        val cosLat = cos(Math.toRadians((minLat + maxLat) / 2))
        val spanX = ((maxLng - minLng) * cosLat).coerceAtLeast(1e-9)
        val spanY = (maxLat - minLat).coerceAtLeast(1e-9)
        val scale = minOf(width / spanX, height / spanY)
        val offX = (width - spanX * scale) / 2
        val offY = (height - spanY * scale) / 2
        return track.map { p ->
            Offset(
                x = (offX + (p.lng - minLng) * cosLat * scale).toFloat(),
                y = (offY + (maxLat - p.lat) * scale).toFloat(),
            )
        }
    }
}

internal object RideFormat {
    private val dateFormatter = DateTimeFormatter.ofPattern("M 月 d 日（E）", Locale.TAIWAN)
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)

    fun date(date: LocalDate): String = date.format(dateFormatter)

    fun time(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).format(timeFormatter)

    fun km(km: Double): String = String.format(Locale.US, "%.1f km", km)

    fun duration(ms: Long): String {
        val totalMin = (ms / 60_000L).toInt()
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "$h 小時 $m 分" else "$m 分"
    }
}
