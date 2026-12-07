package com.motonav.app.ui.hud

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.ui.accel.AccelTimerEntry
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.di.AppGraph
import com.motonav.app.feature.speedcam.ShieldVisualTokens
import com.motonav.app.feature.speedcam.SpeedCamSimulator
import com.motonav.app.service.BatteryOptimizationHelper
import com.motonav.app.ui.nav.VehicleIconBadgePreview
import com.motonav.app.ui.nav.VehicleIconPickerDialog
import com.motonav.app.ui.speedcam.SpeedCamUpdateCard
import com.motonav.app.ui.theme.RacingButtonShape
import com.motonav.app.ui.theme.RacingCardShape
import com.motonav.app.ui.theme.RacingCarbonCard
import com.motonav.app.ui.theme.RacingColors
import com.motonav.app.ui.theme.RacingDangerButton
import com.motonav.app.ui.theme.RacingPrimaryButton
import com.motonav.app.ui.theme.carbonFiberBackground
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 手機端「騎乘儀表巡航主畫面」（規格 v1.1 §4）：
 * - v1.5.0：220° 弧形賽車時速表（84 sp 斜體等寬大字，超速轉競速紅＋脈動光條）
 * - 168 dp（v1.8.0 放大 2 倍）紅圈白底黑字速限圓標＋右上角三類型徽章（固定／闖紅燈／區間）
 * - 即時公尺倒數、24 格 LED 接近倒數條、超速整卡轉高對比紅、安全通過 1.5 秒綠色提示
 * - 底部大觸控目標（≥ 56 dp）：開始／停止巡航、免 API Key 三類型模擬演練
 * - DataStore 持久化三項提醒開關（預設：有測速即警示、超速通知音、通過叮咚音皆開）
 * - 巡航／模擬演練中自動啟用 FLAG_KEEP_SCREEN_ON 避免手機休眠
 */
@Composable
fun ShieldHudScreen(
    activity: ComponentActivity,
    appGraph: AppGraph,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit,
    isIgnoringBatteryOptimizations: Boolean = true,
    onOpenBatteryOptimizationSettings: () -> Unit = {
        BatteryOptimizationHelper.openBatteryOptimizationSettings(activity)
    },
) {
    val scope = rememberCoroutineScope()
    val stats by appGraph.dbStats.collectAsState()
    val latestFix by appGraph.latestFix.collectAsState()
    val activeAlert by appGraph.activeCameraAlert.collectAsState()
    val activeSection by appGraph.activeSectionSpeed.collectAsState()
    val excludeHighway by appGraph.excludeHighway.collectAsState()
    val isTripActive by appGraph.isTripActive.collectAsState()
    val alertPrefs by appGraph.alertPreferences.collectAsState()
    val vehicleIconPrefs by appGraph.vehicleIconPreferences.collectAsState()
    val mapOrientationMode by appGraph.mapOrientationMode.collectAsState()
    val lastError by appGraph.lastErrorMessage.collectAsState()

    var darkMode by remember { mutableStateOf(true) }
    var voiceEnabled by remember { mutableStateOf(appGraph.speechArbiter.isVoiceEnabled()) }
    var showPrefsDialog by remember { mutableStateOf(false) }
    var showVehicleIconDialog by remember { mutableStateOf(false) }
    var hudFeedback by remember { mutableStateOf<String?>(null) }
    var batteryBannerDismissed by remember { mutableStateOf(false) }

    var selectedSimType by remember { mutableStateOf(CameraType.FIXED_SPEED) }
    var simJob by remember { mutableStateOf<Job?>(null) }
    var isSimulating by remember { mutableStateOf(false) }
    var simTargetLabel by remember { mutableStateOf<String?>(null) }

    var passedBannerText by remember { mutableStateOf<String?>(null) }

    // 確保離線 1,911 筆種子點位已載入
    LaunchedEffect(Unit) {
        if (stats == null) {
            appGraph.initializeLocalData()
        }
    }

    // 安全通過短暫 1.5 秒綠色提示（QA P2-2：只監聽 PassedChime；stale > 800 m 的 Cleared(PASSED) 清理不誤跳橫幅）
    LaunchedEffect(appGraph) {
        var clearBannerJob: Job? = null
        appGraph.alertEvents.collect { event ->
            val passedLabel = (event as? AlertEvent.PassedChime)
                ?.let { "已安全通過 ${it.camera.cameraType.shortLabel}" }
            if (passedLabel != null) {
                passedBannerText = passedLabel
                clearBannerJob?.cancel()
                clearBannerJob = launch {
                    delay(1_500L)
                    passedBannerText = null
                }
            }
        }
    }

    LaunchedEffect(appGraph) {
        var clearBannerJob: Job? = null
        appGraph.sectionSpeedEvents.collect { event ->
            if (event is SectionSpeedEvent.Completed) {
                passedBannerText = "已通過區間測速 · 均速 ${event.finalAverageSpeedKmh}"
                clearBannerJob?.cancel()
                clearBannerJob = launch {
                    delay(3_000L)
                    passedBannerText = null
                }
            }
        }
    }

    // M2-T1：預設巡航允許關閉螢幕放口袋，靠前景服務＋WakeLock 背景偵測；僅當使用者開啟常亮或模擬演練時才強制常亮
    val keepScreenOn = (isTripActive && alertPrefs.keepScreenOnDuringCruise) || isSimulating
    DisposableEffect(activity, keepScreenOn) {
        if (keepScreenOn) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // 依使用者提醒偏好決定是否顯示一般接近卡（OVERSPEED_ONLY 僅於超速時展開紅卡）
    val visibleAlert = activeAlert?.takeIf { alert ->
        alertPrefs.triggerMode == AlertTriggerMode.ALWAYS_ON_APPROACH || alert.isOverspeed
    }
    val isOverspeed = visibleAlert?.isOverspeed == true

    val speedKmh: Int? = visibleAlert?.currentSpeedKmh
        ?: latestFix?.speedMps?.let { (it * 3.6f).roundToInt().coerceAtLeast(0) }
    val headingDeg: Float? = latestFix?.bearingDeg

    val bgColor = if (darkMode) RacingColors.CarbonVoid else Color(0xFFE9EEF5)
    val surfaceColor = if (darkMode) RacingColors.TitaniumSurface else Color.White
    val primaryText = if (darkMode) RacingColors.TextPrimary else Color(0xFF111111)
    val secondaryText = if (darkMode) RacingColors.TextSecondary else Color(0xFF546E7A)
    val panelBorder = if (darkMode) RacingColors.BorderSubtle else Color(0xFFCBD5E1)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .carbonFiberBackground(darkMode)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // M2-T1：電池最佳化未豁免引導橫幅（避免關螢幕放口袋後被 OEM 省電中斷測速）
        if (!isIgnoringBatteryOptimizations && !batteryBannerDismissed) {
            RacingCarbonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = RacingColors.WarningYellow.copy(alpha = 0.7f),
                background = SolidColor(if (darkMode) RacingColors.DarkAmberCard else Color(0xFFFFF8E1)),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "建議將 誤入騎圖 設為「無限制／不最佳化電池」，避免關螢幕放口袋後被系統省電中斷測速",
                        color = if (darkMode) Color(0xFFFFE0B2) else Color(0xFF5D4037),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { batteryBannerDismissed = true }) {
                            Text(
                                text = "稍後",
                                color = if (darkMode) Color(0xFFBCAAA4) else Color(0xFF6D4C41),
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        RacingPrimaryButton(onClick = onOpenBatteryOptimizationSettings) {
                            Text("前往設定")
                        }
                    }
                }
            }
        }

        // 1. 頂部精簡狀態列（監控燈號、離線筆數）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RacingCardShape)
                .background(surfaceColor)
                .border(1.dp, panelBorder, RacingCardShape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val dotColor = when {
                isOverspeed -> RacingColors.RacingRed
                isSimulating -> Color(0xFFFFA000)
                isTripActive -> RacingColors.SafeEmerald
                else -> Color(0xFF64748B)
            }
            GlowIndicatorDot(color = dotColor, glowing = isOverspeed || isSimulating || isTripActive)
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                val statusLabel = when {
                    isSimulating -> "模擬演練中"
                    isTripActive -> "巡航監控中"
                    else -> "巡航待命"
                }
                Text(
                    text = statusLabel,
                    color = primaryText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                val countText = stats?.totalStoredRows?.let { "離線 %,d 筆".format(it) } ?: "載入離線點位..."
                Text(
                    text = "$countText · ${if (excludeHighway) "白牌模式" else "含國道"}",
                    color = secondaryText,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 1b. 3 格帶發光指示燈的科技感快捷開關（語音播報／日夜面板／測速與圖示設定）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HudQuickToggleTile(
                icon = if (voiceEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                label = if (voiceEnabled) "語音播報" else "語音靜音",
                contentDescription = if (voiceEnabled) "語音提示開啟" else "語音提示靜音",
                indicatorColor = if (voiceEnabled) RacingColors.SafeEmerald else RacingColors.RacingRed,
                active = voiceEnabled,
                darkMode = darkMode,
                surfaceColor = surfaceColor,
                textColor = primaryText,
                onClick = {
                    voiceEnabled = !voiceEnabled
                    appGraph.speechArbiter.setVoiceEnabled(voiceEnabled)
                    appGraph.navigationEngine.setVoiceEnabled(voiceEnabled)
                },
                modifier = Modifier.weight(1f),
            )
            HudQuickToggleTile(
                icon = if (darkMode) Icons.Default.DarkMode else Icons.Default.LightMode,
                label = if (darkMode) "夜間面板" else "日間面板",
                contentDescription = "切換日／夜模式",
                indicatorColor = if (darkMode) RacingColors.NeonPurple else RacingColors.WarningYellow,
                active = true,
                darkMode = darkMode,
                surfaceColor = surfaceColor,
                textColor = primaryText,
                onClick = { darkMode = !darkMode },
                modifier = Modifier.weight(1f),
            )
            HudQuickToggleTile(
                icon = Icons.Default.Settings,
                label = "測速與圖示",
                contentDescription = "測速提醒設定",
                indicatorColor = RacingColors.ElectricCyan,
                active = true,
                darkMode = darkMode,
                surfaceColor = surfaceColor,
                textColor = primaryText,
                onClick = { showPrefsDialog = true },
                modifier = Modifier.weight(1f),
            )
        }

        // 2. 動態前方測速警示區（正常接近 / 超速紅卡 / 安全通過 1.5 秒綠標淡出 / 乾淨巡航態）
        val alertZoneState = when {
            activeSection != null -> 3
            visibleAlert != null -> 2
            passedBannerText != null -> 1
            else -> 0
        }
        AnimatedContent(
            targetState = alertZoneState,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(260)) },
            label = "hudAlertZone",
            modifier = Modifier.fillMaxWidth(),
        ) { state ->
            when (state) {
                3 -> activeSection?.let { section ->
                    SectionSpeedHudCard(
                        state = section,
                        nearbyAlert = visibleAlert?.takeIf { !it.camera.isSectionSpeed },
                        darkMode = darkMode,
                        onDismiss = { appGraph.dismissActiveSectionSpeed() },
                    )
                }
                2 -> visibleAlert?.let { alert ->
                    ShieldCameraAlertCard(
                        alert = alert,
                        darkMode = darkMode,
                    )
                }
                1 -> PassedSafeBanner(message = passedBannerText ?: "已安全通過")
                else -> CleanCruiseStatusCard(
                    surfaceColor = surfaceColor,
                    borderColor = panelBorder,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    isTripActive = isTripActive,
                    isSimulating = isSimulating,
                    headingDeg = headingDeg,
                    totalCameras = stats?.totalStoredRows,
                    excludeHighway = excludeHighway,
                    alertPrefs = alertPrefs,
                )
            }
        }

        // 3. 220° 弧形賽車時速表（84 sp 斜體等寬粗體）
        RacingArcSpeedometer(
            speedKmh = speedKmh,
            speedLimitKmh = visibleAlert?.camera?.speedLimitKmh ?: activeSection?.speedLimitKmh,
            isOverspeed = isOverspeed,
            darkMode = darkMode,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        // 4. 免 API Key 三類型模擬樣本選擇列（固定測速 / 闖紅燈測速 / 區間測速）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RacingCardShape)
                .background(surfaceColor)
                .border(1.dp, panelBorder, RacingCardShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "免 API Key 模擬演練點位類型",
                color = secondaryText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CameraType.entries.forEach { type ->
                    FilterChip(
                        selected = selectedSimType == type,
                        onClick = { selectedSimType = type },
                        label = {
                            Text(
                                text = type.shortLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.weight(1f),
                        shape = RacingButtonShape,
                        colors = FilterChipDefaults.filterChipColors(
                            labelColor = primaryText,
                            selectedLabelColor = if (type == CameraType.FIXED_SPEED) RacingColors.OnCyan else Color.White,
                            selectedContainerColor = when (type) {
                                CameraType.FIXED_SPEED -> RacingColors.ElectricCyan
                                CameraType.RED_LIGHT -> RacingColors.RacingRed
                                CameraType.SECTION_SPEED -> RacingColors.NeonPurple
                            },
                        ),
                    )
                }
            }
            simTargetLabel?.let { label ->
                Text(
                    text = "演練目標：$label",
                    color = secondaryText,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 5. 底部大觸控目標（高度 ≥ 56 dp，戴機車手套也能穩按）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val onCruiseClick: () -> Unit = cruise@{
                    if (isTripActive) {
                        appGraph.stopTrip()
                        hudFeedback = "已停止巡航監控"
                    } else {
                        simJob?.cancel()
                        isSimulating = false
                        if (!hasLocationPermission && !appGraph.hasLocationPermission()) {
                            onRequestLocationPermission()
                            hudFeedback = "請先授予定位權限，再啟動巡航監控"
                            return@cruise
                        }
                        val res = appGraph.startCruiseTrip()
                        hudFeedback = res.fold(
                            onSuccess = {
                                if (alertPrefs.keepScreenOnDuringCruise) {
                                    "已啟動巡航測速（螢幕常亮開啟）"
                                } else {
                                    "已啟動巡航測速（支援鎖屏背景偵測，可安心關閉螢幕放口袋）"
                                }
                            },
                            onFailure = { "啟動巡航失敗：${it.message}" },
                        )
                    }
            }
            val cruiseButtonModifier = Modifier
                .weight(1f)
                .height(58.dp)
            val cruiseButtonContent: @Composable RowScope.() -> Unit = {
                Icon(
                    imageVector = if (isTripActive) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isTripActive) "停止巡航" else "開始巡航",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (isTripActive) {
                RacingDangerButton(onClick = onCruiseClick, modifier = cruiseButtonModifier, content = cruiseButtonContent)
            } else {
                RacingPrimaryButton(onClick = onCruiseClick, modifier = cruiseButtonModifier, content = cruiseButtonContent)
            }

            val onSimulationClick: () -> Unit = {
                    if (isSimulating) {
                        simJob?.cancel()
                        isSimulating = false
                        simTargetLabel = null
                        appGraph.setSimulating(false)
                        appGraph.clearSimulationState()
                        hudFeedback = "已停止模擬演練"
                    } else {
                        simJob?.cancel()
                        simJob = scope.launch {
                            appGraph.stopTrip()
                            appGraph.initializeLocalData()
                            appGraph.clearSimulationState()
                            appGraph.speechArbiter.setSuppressed(false)
                            isSimulating = true
                            hudFeedback = null
                            try {
                                appGraph.setSimulating(true)
                                val sectionCam = if (selectedSimType == CameraType.SECTION_SPEED) {
                                    appGraph.findSectionDemoCamera()
                                } else {
                                    null
                                }
                                val cam = sectionCam ?: appGraph.findSampleCameraByType(selectedSimType)
                                if (cam == null) {
                                    hudFeedback = "離線資料庫尚無可用點位"
                                    return@launch
                                }
                                simTargetLabel = "${cam.cameraType.shortLabel} · 限速 ${cam.speedLimitKmh} · ${cam.displayLocation}"

                                val fixes = SpeedCamSimulator.generateFixes(
                                    camera = cam,
                                    scenario = if (sectionCam != null) {
                                        SpeedCamSimulator.Scenario.SECTION_SPEED_TIMING
                                    } else {
                                        SpeedCamSimulator.Scenario.APPROACH_WITH_OVERSPEED
                                    },
                                )
                                hudFeedback = if (appGraph.runSimulationSteps(fixes)) {
                                    if (sectionCam != null) {
                                        "完成區間測速計時演練（倒數→進入→均速超速→結束）"
                                    } else {
                                        "完成「${cam.cameraType.shortLabel}」四段演練（接近→超速→安全通過）"
                                    }
                                } else {
                                    "已有行程啟動，模擬演練中止"
                                }
                            } finally {
                                isSimulating = false
                                appGraph.setSimulating(false)
                                appGraph.clearSimulationState()
                            }
                        }
                    }
            }
            val simButtonModifier = Modifier
                .weight(1f)
                .height(58.dp)
            // m5：真實導航／巡航行程進行中鎖定「模擬演練」，避免誤觸中止行程
            val simButtonEnabled = isSimulating || !isTripActive
            val simButtonContent: @Composable RowScope.() -> Unit = {
                Icon(
                    imageVector = if (isSimulating) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = when {
                        isSimulating -> "停止演練"
                        isTripActive -> "行程中已鎖定"
                        else -> "模擬演練"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (isSimulating) {
                RacingDangerButton(
                    onClick = onSimulationClick,
                    modifier = simButtonModifier,
                    enabled = simButtonEnabled,
                    content = simButtonContent,
                )
            } else {
                RacingPrimaryButton(
                    onClick = onSimulationClick,
                    modifier = simButtonModifier,
                    enabled = simButtonEnabled,
                    containerColor = RacingColors.NeonPurple,
                    contentColor = Color.White,
                    content = simButtonContent,
                )
            }
        }

        // 6. 0–60／0–100 加速計時入口（只在手機端，車機畫面不新增）
        AccelTimerEntry(
            appGraph = appGraph,
            hasLocationPermission = hasLocationPermission,
            onRequestLocationPermission = onRequestLocationPermission,
            modifier = Modifier.fillMaxWidth(),
        )

        (hudFeedback ?: lastError)?.let { msg ->
            Text(
                text = msg,
                color = secondaryText,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showPrefsDialog) {
        AlertDialog(
            onDismissRequest = { showPrefsDialog = false },
            title = { Text("騎乘儀表測速提醒設定") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ShieldAlertPreferencesContent(
                        preferences = alertPrefs,
                        excludeHighway = excludeHighway,
                        onTriggerModeChange = { appGraph.setTriggerMode(it) },
                        onOverspeedToneChange = { appGraph.setOverspeedToneEnabled(it) },
                        onPassedChimeChange = { appGraph.setPassedChimeEnabled(it) },
                        onCountdownVoiceChange = { appGraph.setCountdownVoiceEnabled(it) },
                        onPassedVoiceChange = { appGraph.setPassedVoiceEnabled(it) },
                        onKeepScreenOnChange = { appGraph.setKeepScreenOnDuringCruise(it) },
                        onExcludeHighwayChange = { appGraph.setExcludeHighway(it) },
                        mapNorthUp = mapOrientationMode == MapOrientationMode.NORTH_UP,
                        onMapNorthUpChange = { northUp ->
                            appGraph.setMapOrientationMode(
                                if (northUp) MapOrientationMode.NORTH_UP else MapOrientationMode.HEADING_UP,
                            )
                        },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    // v1.6.0 T8：測速資料更新暫用按鈕（與診斷頁、測速與模擬共用同一個 Controller 狀態）
                    SpeedCamUpdateCard(
                        controller = appGraph.speedCamUpdateController,
                        modifier = Modifier.padding(vertical = 6.dp),
                        compact = true,
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showPrefsDialog = false
                                showVehicleIconDialog = true
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "地圖自車圖示",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "目前：${vehicleIconPrefs.summaryLabel()}（點擊更換自車圖示樣式）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        VehicleIconBadgePreview(
                            preferences = vehicleIconPrefs,
                            darkMode = true,
                            size = 38.dp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPrefsDialog = false }) {
                    Text("完成")
                }
            },
        )
    }

    if (showVehicleIconDialog) {
        VehicleIconPickerDialog(
            current = vehicleIconPrefs,
            onSelect = { appGraph.setVehicleIconPreferences(it) },
            onDismiss = { showVehicleIconDialog = false },
        )
    }
}

/**
 * 經典神盾紅圈白底黑字速限圓標（預設 84 dp） ＋ 右上角類型徽章（Compose Canvas，共用 ShieldVisualTokens）。
 */
@Composable
fun SpeedLimitSignCanvas(
    speedLimitKmh: Int,
    cameraType: CameraType,
    darkMode: Boolean,
    overspeed: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 84.dp,
) {
    val fillColor = Color(
        when {
            overspeed -> ShieldVisualTokens.OVERSPEED_FILL
            darkMode -> ShieldVisualTokens.NIGHT_SIGN_FILL
            else -> ShieldVisualTokens.DAY_SIGN_FILL
        },
    )
    val ringColor = Color(
        when {
            overspeed -> ShieldVisualTokens.OVERSPEED_RING
            darkMode -> ShieldVisualTokens.NIGHT_SIGN_RING
            else -> ShieldVisualTokens.DAY_SIGN_RING
        },
    )
    val textColor = Color(
        when {
            overspeed -> ShieldVisualTokens.OVERSPEED_TEXT
            darkMode -> ShieldVisualTokens.NIGHT_SIGN_TEXT
            else -> ShieldVisualTokens.DAY_SIGN_TEXT
        },
    )

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val cx = w * 0.48f
            val cy = h * 0.52f
            val radius = w * 0.42f
            val strokePx = w * 0.13f

            drawCircle(
                color = fillColor,
                radius = radius,
                center = Offset(cx, cy),
            )
            drawCircle(
                color = ringColor,
                radius = radius - strokePx * 0.45f,
                center = Offset(cx, cy),
                style = Stroke(width = strokePx),
            )

            // 右上角類型徽章（照相機 / 紅綠燈 / 區間雙鏡）
            val bx = w * 0.80f
            val by = h * 0.20f
            val br = w * 0.17f
            val badgeBg = Color(
                when (cameraType) {
                    CameraType.FIXED_SPEED -> ShieldVisualTokens.BADGE_FIXED_BG
                    CameraType.RED_LIGHT -> ShieldVisualTokens.BADGE_RED_LIGHT_BG
                    CameraType.SECTION_SPEED -> ShieldVisualTokens.BADGE_SECTION_BG
                },
            )
            drawCircle(color = badgeBg, radius = br, center = Offset(bx, by))
            drawCircle(
                color = Color.White,
                radius = br,
                center = Offset(bx, by),
                style = Stroke(width = 1.5.dp.toPx()),
            )

            when (cameraType) {
                CameraType.FIXED_SPEED -> {
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(bx - br * 0.50f, by - br * 0.26f),
                        size = Size(br * 1.00f, br * 0.68f),
                        cornerRadius = CornerRadius(br * 0.14f, br * 0.14f),
                    )
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(bx - br * 0.24f, by - br * 0.44f),
                        size = Size(br * 0.48f, br * 0.22f),
                        cornerRadius = CornerRadius(br * 0.08f, br * 0.08f),
                    )
                    drawCircle(color = badgeBg, radius = br * 0.22f, center = Offset(bx, by + br * 0.08f))
                    drawCircle(color = Color.White, radius = br * 0.09f, center = Offset(bx, by + br * 0.08f))
                }
                CameraType.RED_LIGHT -> {
                    val dotR = br * 0.18f
                    val spacing = br * 0.44f
                    drawCircle(Color(ShieldVisualTokens.LIGHT_RED), dotR, Offset(bx, by - spacing))
                    drawCircle(Color(ShieldVisualTokens.LIGHT_YELLOW), dotR, Offset(bx, by))
                    drawCircle(Color(ShieldVisualTokens.LIGHT_GREEN), dotR, Offset(bx, by + spacing))
                }
                CameraType.SECTION_SPEED -> {
                    val leftX = bx - br * 0.40f
                    val rightX = bx + br * 0.40f
                    drawLine(
                        color = Color.White,
                        start = Offset(leftX, by),
                        end = Offset(rightX, by),
                        strokeWidth = (br * 0.18f).coerceAtLeast(2f),
                        cap = StrokeCap.Round,
                    )
                    drawCircle(Color.White, br * 0.18f, Offset(leftX, by))
                    drawCircle(Color.White, br * 0.18f, Offset(rightX, by))
                }
            }
        }

        val label = speedLimitKmh.toString()
        // v1.8.0：圓標大於 84 dp 時字級等比放大；84 dp 以下（含區間測速 56 dp）維持原字級不變
        val scale = (size / 84.dp).coerceAtLeast(1f)
        Text(
            text = label,
            color = textColor,
            fontSize = (if (label.length >= 3) 24.sp else 30.sp) * scale,
            fontWeight = FontWeight.Black,
            style = TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier.padding(end = 3.dp * scale, top = 3.dp * scale),
        )
    }
}

/** v1.8.0：測速警示卡速限圓標尺寸（原 84 dp 的 2 倍） */
internal val ALERT_CARD_SIGN_SIZE = 168.dp
private val ALERT_CARD_MIN_TEXT_WIDTH = 130.dp

@Composable
fun ShieldCameraAlertCard(
    alert: ActiveCameraAlert,
    darkMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val isOverspeed = alert.isOverspeed
    val titleColor = if (isOverspeed || darkMode) RacingColors.TextPrimary else Color(0xFF111111)
    val subColor = when {
        isOverspeed -> Color(0xFFFFEBEE)
        darkMode -> RacingColors.TextSecondary
        else -> Color(0xFF546E7A)
    }
    val accentColor = when {
        isOverspeed -> RacingColors.WarningYellow
        darkMode -> RacingColors.ElectricCyan
        else -> Color(0xFF0891B2)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .racingHudAlertCard(isOverspeed = isOverspeed, darkMode = darkMode)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // v1.8.0：速限圓標放大 2 倍（84 → 168 dp）；窄螢幕時保留剩餘距離文字至少 130 dp，圓標等比縮小、不擠壓文字
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val signSize = (maxWidth - 14.dp - ALERT_CARD_MIN_TEXT_WIDTH).coerceIn(84.dp, ALERT_CARD_SIGN_SIZE)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SpeedLimitSignCanvas(
                    speedLimitKmh = alert.camera.speedLimitKmh,
                    cameraType = alert.camera.cameraType,
                    darkMode = darkMode,
                    overspeed = isOverspeed,
                    size = signSize,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isOverspeed) "超速警戒 · ${alert.camera.cameraType.shortLabel}" else alert.camera.cameraType.shortLabel,
                        color = accentColor,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.ExtraBold,
                    )

                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = "剩",
                            color = subColor,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 5.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${alert.distanceM}",
                            color = titleColor,
                            fontSize = 38.sp,
                            lineHeight = 42.sp,
                            fontWeight = FontWeight.Black,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "公尺",
                            color = subColor,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 5.dp),
                        )
                    }

                    Text(
                        text = alert.camera.address.ifBlank { alert.camera.displayLocation },
                        color = accentColor,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 24 格 LED 接近倒數條（500m → 0m 漸亮；≤ 200m 轉橘紅；超速全亮紅黃）
        LedSegmentedProgressBar(
            progressFraction = alert.progressFraction,
            isOverspeed = isOverspeed,
            isNearWarning = alert.distanceM <= 200,
            darkMode = darkMode || isOverspeed,
        )
    }
}

@Composable
private fun PassedSafeBanner(message: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RacingCardShape)
            .background(Brush.linearGradient(listOf(Color(0xFF0B3D27), Color(0xFF07261A))))
            .border(1.5.dp, RacingColors.SafeEmerald, RacingCardShape)
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = null,
            tint = RacingColors.SafeEmerald,
            modifier = Modifier.size(24.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = "✓ $message",
            color = RacingColors.SafeEmerald,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun CleanCruiseStatusCard(
    surfaceColor: Color,
    borderColor: Color,
    primaryText: Color,
    secondaryText: Color,
    isTripActive: Boolean,
    isSimulating: Boolean,
    headingDeg: Float?,
    totalCameras: Int?,
    excludeHighway: Boolean,
    alertPrefs: SpeedCamAlertPreferences,
) {
    val headingText = headingDeg?.let { formatCompassHeading(it) } ?: "待定位航向"
    val modeDesc = if (alertPrefs.triggerMode == AlertTriggerMode.ALWAYS_ON_APPROACH) {
        "有測速即警示"
    } else {
        "僅超速警示"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RacingCardShape)
            .background(surfaceColor)
            .border(1.dp, borderColor, RacingCardShape)
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "前方無測速點",
            color = primaryText,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "航向 $headingText · $modeDesc",
            color = secondaryText,
            style = MaterialTheme.typography.bodyMedium,
        )
        val dbLine = buildString {
            append(if (isTripActive || isSimulating) "即時監控中" else "巡航待命")
            totalCameras?.let { append(" · 離線 %,d 筆".format(it)) }
            append(if (excludeHighway) " · 白牌模式（已排除國道）" else " · 含國道點位")
        }
        Text(
            text = dbLine,
            color = secondaryText,
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
        )
    }
}

/** 帶柔光暈的狀態指示燈 */
@Composable
private fun GlowIndicatorDot(color: Color, glowing: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (glowing) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .background(
                        Brush.radialGradient(listOf(color.copy(alpha = 0.55f), Color.Transparent)),
                        CircleShape,
                    ),
            )
        }
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
    }
}

/**
 * HUD 科技感快捷開關方塊：切角鈦金屬底、左上發光指示燈、精簡 18 dp 圖示＋標籤。
 */
@Composable
private fun HudQuickToggleTile(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    indicatorColor: Color,
    active: Boolean,
    darkMode: Boolean,
    surfaceColor: Color,
    textColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val border = if (active) indicatorColor.copy(alpha = 0.55f) else if (darkMode) RacingColors.BorderSubtle else Color(0xFFCBD5E1)
    Column(
        modifier = modifier
            .height(62.dp)
            .clip(RacingButtonShape)
            .background(surfaceColor)
            .border(1.dp, border, RacingButtonShape)
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) indicatorColor else textColor.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
            GlowIndicatorDot(color = indicatorColor, glowing = active)
        }
        Text(
            text = label,
            color = textColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 共用測速提醒開關卡片（HUD 設定 Dialog 與 Tab 2 皆可用，即時持久化至 DataStore）。
 */
@Composable
fun ShieldAlertPreferencesCard(
    preferences: SpeedCamAlertPreferences,
    excludeHighway: Boolean,
    onTriggerModeChange: (AlertTriggerMode) -> Unit,
    onOverspeedToneChange: (Boolean) -> Unit,
    onPassedChimeChange: (Boolean) -> Unit,
    onCountdownVoiceChange: (Boolean) -> Unit,
    onPassedVoiceChange: (Boolean) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    onExcludeHighwayChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    mapNorthUp: Boolean? = null,
    onMapNorthUpChange: (Boolean) -> Unit = {},
) {
    RacingCarbonCard(
        modifier = modifier.fillMaxWidth(),
        borderColor = RacingColors.BorderCyanGlow,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("測速提醒開關（自動儲存）", fontWeight = FontWeight.Bold, color = RacingColors.ElectricCyan)
            ShieldAlertPreferencesContent(
                preferences = preferences,
                excludeHighway = excludeHighway,
                onTriggerModeChange = onTriggerModeChange,
                onOverspeedToneChange = onOverspeedToneChange,
                onPassedChimeChange = onPassedChimeChange,
                onCountdownVoiceChange = onCountdownVoiceChange,
                onPassedVoiceChange = onPassedVoiceChange,
                onKeepScreenOnChange = onKeepScreenOnChange,
                onExcludeHighwayChange = onExcludeHighwayChange,
                mapNorthUp = mapNorthUp,
                onMapNorthUpChange = onMapNorthUpChange,
            )
        }
    }
}

@Composable
private fun ShieldAlertPreferencesContent(
    preferences: SpeedCamAlertPreferences,
    excludeHighway: Boolean,
    onTriggerModeChange: (AlertTriggerMode) -> Unit,
    onOverspeedToneChange: (Boolean) -> Unit,
    onPassedChimeChange: (Boolean) -> Unit,
    onCountdownVoiceChange: (Boolean) -> Unit,
    onPassedVoiceChange: (Boolean) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    onExcludeHighwayChange: (Boolean) -> Unit,
    mapNorthUp: Boolean? = null,
    onMapNorthUpChange: (Boolean) -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PreferenceSwitchRow(
            title = "有測速即警示",
            subtitle = "預設開啟：接近 500m／200m 即播叮咚與語音；關閉後僅超速才警示",
            checked = preferences.triggerMode == AlertTriggerMode.ALWAYS_ON_APPROACH,
            onCheckedChange = { alwaysOn ->
                onTriggerModeChange(
                    if (alwaysOn) AlertTriggerMode.ALWAYS_ON_APPROACH else AlertTriggerMode.OVERSPEED_ONLY,
                )
            },
        )
        HorizontalDivider()
        PreferenceSwitchRow(
            title = "超速通知音",
            subtitle = "預設開啟：300m 內超速時除畫面轉紅外，加發高辨識急促雙嗶音",
            checked = preferences.overspeedToneEnabled,
            onCheckedChange = onOverspeedToneChange,
        )
        HorizontalDivider()
        PreferenceSwitchRow(
            title = "通過叮咚音",
            subtitle = "預設開啟：安全通過測速點解除提醒時播放輕快叮咚音；關閉則靜默解除",
            checked = preferences.passedChimeEnabled,
            onCheckedChange = onPassedChimeChange,
        )
        HorizontalDivider()
        PreferenceSwitchRow(
            title = "每 100 公尺語音倒數（400→100m）",
            subtitle = "預設開啟：首次完整播報後，依序精簡報讀四百、三百、兩百、一百公尺",
            checked = preferences.countdownVoiceEnabled,
            onCheckedChange = onCountdownVoiceChange,
        )
        HorizontalDivider()
        PreferenceSwitchRow(
            title = "通過測速後語音提示（已通過）",
            subtitle = "預設開啟：通過測速點後語音播報「已通過」",
            checked = preferences.passedVoiceEnabled,
            onCheckedChange = onPassedVoiceChange,
        )
        HorizontalDivider()
        PreferenceSwitchRow(
            title = "巡航時螢幕常亮",
            subtitle = "關閉時可直接按電源鍵鎖屏放口袋，背景持續測速與語音播報",
            checked = preferences.keepScreenOnDuringCruise,
            onCheckedChange = onKeepScreenOnChange,
        )
        HorizontalDivider()
        PreferenceSwitchRow(
            title = "排除國道測速（白牌模式）",
            subtitle = "僅提醒一般平面與快速平面路段測速點",
            checked = excludeHighway,
            onCheckedChange = onExcludeHighwayChange,
        )
        // M3.1-T5：地圖朝向（與車機 ActionStrip「車頭朝上／正北朝上」即時雙向同步）
        if (mapNorthUp != null) {
            HorizontalDivider()
            PreferenceSwitchRow(
                title = "地圖永遠正北朝上（2D 俯視）",
                subtitle = "預設關閉：地圖隨行進方向自動旋轉（車頭朝上）；開啟後北方固定在上方，手機與車機同步",
                checked = mapNorthUp,
                onCheckedChange = onMapNorthUpChange,
            )
        }
    }
}

@Composable
private fun PreferenceSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

internal fun formatCompassHeading(bearingDeg: Float): String {
    val normalized = ((bearingDeg % 360f) + 360f) % 360f
    val dirs = listOf("北", "東北", "東", "東南", "南", "西南", "西", "西北")
    val idx = (((normalized + 22.5f) / 45f).toInt()) % dirs.size
    return "${dirs[idx]} %03d°".format(normalized.roundToInt() % 360)
}
