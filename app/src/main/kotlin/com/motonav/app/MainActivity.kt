package com.motonav.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import com.motonav.app.ui.theme.MotoNavRacingTheme
import com.motonav.app.ui.theme.RacingButtonShape
import com.motonav.app.ui.theme.RacingCardShape
import com.motonav.app.ui.theme.RacingCarbonCard
import com.motonav.app.ui.theme.RacingColors
import com.motonav.app.ui.theme.RacingDangerButton
import com.motonav.app.ui.theme.RacingPrimaryButton
import com.motonav.app.ui.theme.carbonFiberBackground
import com.motonav.app.ui.settings.SettingsHost
import com.motonav.app.ui.settings.SettingsRoute
import com.motonav.app.ui.settings.GoogleKeyEditor
import com.motonav.app.ui.settings.NavigationSdkKeyFailure
import com.motonav.app.security.requiresGoogleKeySetup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.motonav.app.core.data.network.RoutesApiClient
import com.motonav.app.core.data.places.FavoriteRepository
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.CameraDatabaseStats
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.QuotaSnapshot
import com.motonav.app.core.navapi.CarViewportDiagnosticSnapshot
import com.motonav.app.core.navapi.DiagnosticStatus
import com.motonav.app.core.navapi.DiagnosticStepResult
import com.motonav.app.core.navapi.EngineError
import com.motonav.app.core.navapi.EngineState
import com.motonav.app.di.AppGraph
import com.motonav.app.speedcam.SpeedCamUpdateController
import com.motonav.app.ui.speedcam.SpeedCamUpdateCard
import com.motonav.app.feature.speedcam.SpeedCamSimulator
import com.motonav.app.service.BatteryOptimizationHelper
import com.motonav.app.ui.hud.ShieldAlertPreferencesCard
import com.motonav.app.ui.hud.ShieldHudScreen
import com.motonav.app.ui.legal.AppLegalDialog
import com.motonav.app.ui.nav.NavigationSearchScreen
import com.motonav.app.ui.nav.PhoneNavigationScreen
import com.motonav.app.ui.nav.RoutePreviewScreen
import kotlinx.coroutines.Job
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private val hasLocationPermissionState = mutableStateOf(false)
    private val isIgnoringBatteryOptimizationsState = mutableStateOf(true)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        val appGraph = (application as? MotoNavApplication)?.appGraph
        hasLocationPermissionState.value = granted || (appGraph?.hasLocationPermission() == true)
    }

    /** M2.2：從「安裝未知應用程式」設定頁返回後自動續裝 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appGraph = (application as MotoNavApplication).appGraph
        if (requiresGoogleKeySetup(BuildConfig.IS_PUBLIC_EDITION, appGraph.isApiKeyConfigured)) {
            setContent {
                MotoNavRacingTheme { GoogleKeyEditor(activity = this, initialSetup = true) }
            }
            return
        }
        hasLocationPermissionState.value = appGraph.hasLocationPermission()
        isIgnoringBatteryOptimizationsState.value =
            BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this)

        if (!hasLocationPermissionState.value) {
            requestNeededPermissions()
        }

        // v1.7.3：導航版第一次開啟 App 就請使用者同意 Google Navigation SDK 條款（未同意前每次開啟都會詢問）；
        // 拒絕時不初始化導航，手機與車機都不能開始導航。備案版不需條款，直接回傳 true。
        if (savedInstanceState == null) {
            lifecycleScope.launch {
                val accepted = appGraph.navigationEngine.requestTermsIfNeeded(this@MainActivity)
                if (accepted && BuildConfig.IS_PUBLIC_EDITION && BuildConfig.ENGINE_FLAVOR == "navsdk") {
                    snapshotFlow { hasLocationPermissionState.value }.first { it }
                    appGraph.navigationEngine.initialize(this@MainActivity)
                }
            }
        }

        setContent {
            MotoNavRacingTheme {
                MotoNavRootScreen(
                    activity = this,
                    appGraph = appGraph,
                    hasLocationPermission = hasLocationPermissionState.value,
                    isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizationsState.value,
                    onRequestLocationPermission = { requestNeededPermissions() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val appGraph = (application as? MotoNavApplication)?.appGraph
        if (appGraph != null) {
            hasLocationPermissionState.value = appGraph.hasLocationPermission()
            appGraph.refreshRideRecords()
        }
        isIgnoringBatteryOptimizationsState.value =
            BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this)
    }

    private fun requestNeededPermissions() {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }
}

private sealed interface NavFlowState {
    data object Search : NavFlowState
    data class Preview(val destination: Destination) : NavFlowState
    data object Guiding : NavFlowState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MotoNavRootScreen(
    activity: ComponentActivity,
    appGraph: AppGraph,
    hasLocationPermission: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    onRequestLocationPermission: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var navFlowState by remember { mutableStateOf<NavFlowState>(NavFlowState.Search) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var settingsRoute by remember { mutableStateOf<SettingsRoute?>(null) }
    var openKeySettings by remember { mutableStateOf(false) }
    val engineState by appGraph.navigationEngine.state.collectAsState()
    val state = engineState
    val sdkAuthorizationFailed = BuildConfig.IS_PUBLIC_EDITION && BuildConfig.ENGINE_FLAVOR == "navsdk" &&
        state is EngineState.Failed && state.reason in setOf(EngineError.NOT_AUTHORIZED, EngineError.API_KEY_MISSING)

    if (openKeySettings) {
        GoogleKeyEditor(activity = activity, initialSetup = false, onDismiss = { openKeySettings = false })
    }

    val isFullScreenGuidance = selectedTab == 0 && navFlowState is NavFlowState.Guiding

    if (isFullScreenGuidance) {
        PhoneNavigationScreen(
            activity = activity,
            appGraph = appGraph,
            onMinimize = { navFlowState = NavFlowState.Search },
            onNavigationStopped = { navFlowState = NavFlowState.Search },
        )
        return
    }

    settingsRoute?.let { route ->
        SettingsHost(
            appGraph = appGraph,
            route = route,
            onNavigate = { settingsRoute = it },
        )
        return
    }

    Scaffold(
        containerColor = RacingColors.CarbonVoid,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = RacingColors.CarbonBar,
                        titleContentColor = RacingColors.TextPrimary,
                        actionIconContentColor = RacingColors.ElectricCyan,
                    ),
                    title = {
                        Column {
                            Text(
                                text = "誤入騎圖",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "建置變體：${appGraph.engineFlavor.uppercase()} · v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { settingsRoute = SettingsRoute.Main }) {
                            Icon(Icons.Default.Settings, contentDescription = "設定")
                        }
                        IconButton(onClick = { showAboutDialog = true }) {
                            Icon(Icons.Default.Info, contentDescription = "關於與授權宣告")
                        }
                    },
                )
                if (sdkAuthorizationFailed) {
                    NavigationSdkKeyFailure(onOpenKeySettings = { openKeySettings = true })
                }
                // 底線 1dp 電光青漸層
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, RacingColors.ElectricCyan, RacingColors.NeonPurple, Color.Transparent),
                            ),
                        ),
                )
            }
        },
        bottomBar = {
            NavigationBar(containerColor = RacingColors.CarbonBar) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    modifier = Modifier.racingNavTopBar(selectedTab == 0),
                    colors = racingNavItemColors(),
                    icon = { Icon(Icons.Default.Navigation, contentDescription = null) },
                    label = { Text("導航") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    modifier = Modifier.racingNavTopBar(selectedTab == 1),
                    colors = racingNavItemColors(),
                    icon = { Icon(Icons.Default.Shield, contentDescription = null) },
                    label = { Text("騎乘儀表") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    modifier = Modifier.racingNavTopBar(selectedTab == 2),
                    colors = racingNavItemColors(),
                    icon = { Icon(Icons.Default.Speed, contentDescription = null) },
                    label = { Text("測速與模擬") },
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    modifier = Modifier.racingNavTopBar(selectedTab == 3),
                    colors = racingNavItemColors(),
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("診斷") },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .carbonFiberBackground(darkMode = true),
        ) {
            when (selectedTab) {
                0 -> when (val state = navFlowState) {
                    NavFlowState.Search -> NavigationSearchScreen(
                        appGraph = appGraph,
                        onSelectDestination = { dest -> navFlowState = NavFlowState.Preview(dest) },
                        onResumeActiveNavigation = { navFlowState = NavFlowState.Guiding },
                    )
                    is NavFlowState.Preview -> RoutePreviewScreen(
                        activity = activity,
                        appGraph = appGraph,
                        destination = state.destination,
                        hasLocationPermission = hasLocationPermission,
                        onRequestLocationPermission = onRequestLocationPermission,
                        onBack = { navFlowState = NavFlowState.Search },
                        onNavigationStarted = { navFlowState = NavFlowState.Guiding },
                    )
                    NavFlowState.Guiding -> Unit
                }
                1 -> ShieldHudScreen(
                    activity = activity,
                    appGraph = appGraph,
                    hasLocationPermission = hasLocationPermission,
                    onRequestLocationPermission = onRequestLocationPermission,
                    isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                    onOpenBatteryOptimizationSettings = {
                        BatteryOptimizationHelper.openBatteryOptimizationSettings(activity)
                    },
                )
                2 -> SpeedCamLabTab(appGraph = appGraph)
                else -> M1DiagnosticTab(
                    activity = activity,
                    appGraph = appGraph,
                    hasLocationPermission = hasLocationPermission,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onOpenPhoneNavigation = {
                        selectedTab = 0
                        navFlowState = NavFlowState.Guiding
                    },
                )
            }
        }
    }

    if (showAboutDialog) {
        AppLegalDialog(
            intro = "誤入騎圖（com.motonav.app）為公開版台灣機車導航與測速照相提醒原型。\n變體 ${appGraph.engineFlavor}",
            repository = appGraph.cameraRepository,
            onDismiss = { showAboutDialog = false },
        )
    }
}

@Composable
private fun M1DiagnosticTab(
    activity: ComponentActivity,
    appGraph: AppGraph,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit,
    onOpenPhoneNavigation: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val engineState by appGraph.navigationEngine.state.collectAsState()
    val isTripActive by appGraph.isTripActive.collectAsState()
    val activeDestination by appGraph.activeDestination.collectAsState()
    val guidance by appGraph.navigationEngine.guidance.collectAsState()
    val lastError by appGraph.lastErrorMessage.collectAsState()
    val carViewport by appGraph.carViewportDiagnostics.collectAsState()

    var quotaSnapshot by remember { mutableStateOf<QuotaSnapshot?>(null) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        quotaSnapshot = appGraph.quotaGuard.snapshot()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Google 機車路線測試版強制警語
        RacingCarbonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = RacingColors.WarningYellow.copy(alpha = 0.7f),
            background = SolidColor(RacingColors.DarkAmberCard),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = RacingColors.WarningYellow,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = RoutesApiClient.TWO_WHEELER_BETA_WARNING,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFFE0B2),
                )
            }
        }

        // 開始巡航／停止行程
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = {
                    if (isTripActive) {
                        appGraph.stopTrip()
                        actionFeedback = "已停止導航／巡航與前景服務"
                    } else {
                        if (!hasLocationPermission && !appGraph.hasLocationPermission()) {
                            onRequestLocationPermission()
                            actionFeedback = "請先授予定位權限，再啟動巡航模式"
                            return@FilledTonalButton
                        }
                        val res = appGraph.startCruiseTrip()
                        actionFeedback = res.fold(
                            onSuccess = { "已進入無導航巡航模式（純測速照相監控）" },
                            onFailure = { "啟動巡航失敗：${it.message}" },
                        )
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(if (isTripActive) "停止行程" else "開始巡航")
            }
        }

        (actionFeedback ?: lastError)?.let { msg ->
            RacingCarbonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = RacingColors.BorderCyanGlow,
            ) {
                Text(
                    text = msg,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        // 目前導航狀態與轉彎資訊
        RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("引擎與行程狀態", fontWeight = FontWeight.Bold)
                Text("引擎狀態：$engineState", style = MaterialTheme.typography.bodySmall)
                Text("行程監控：${if (isTripActive) "運作中（前景服務啟用）" else "待機"}", style = MaterialTheme.typography.bodySmall)
                guidance?.let { g ->
                    Text(
                        text = "轉彎提示：${g.instruction ?: g.roadName ?: g.maneuver.name} · 剩餘 ${g.remainingDistanceM} m",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (isTripActive && activeDestination != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FilledTonalButton(
                        onClick = onOpenPhoneNavigation,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("開啟手機即時導航畫面（${activeDestination!!.name}）")
                    }
                }
            }
        }

        // 配額安全閥狀態
        quotaSnapshot?.let { qs ->
            RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("防爆配額保護（台灣日期 ${qs.taipeiDate}）", fontWeight = FontWeight.Bold)
                    QuotaCategory.entries.forEach { cat ->
                        val used = if (cat == QuotaCategory.FALLBACK_REROUTE) {
                            qs.tripRerouteCount
                        } else {
                            qs.counts[cat] ?: 0
                        }
                        Text(
                            text = "• ${cat.displayName}：$used / ${cat.dailyLimit}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        // v1.6.0 T8：測速資料更新暫用按鈕（正式卡片待預覽圖確認）
        SpeedCamUpdateCard(appGraph.speedCamUpdateController)

        // M2-T1：Android Auto 側載系統特性說明卡
        RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("Android Auto 測試方式", fontWeight = FontWeight.Bold)
                Text(
                    text = "• 開發測試請使用 Android Auto Desktop Head Unit（DHU）。\n" +
                        "• 實車測試可透過 Google Play 內部測試安裝。\n" +
                        "• Android Auto 的「未知來源」設定不適用於使用 Android for Cars App Library 的導航 App，側載的 APK 可能不出現在車機。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // v1.4.3：車機畫面幾何快照（唯讀，供置中問題實機診斷）
        CarViewportSnapshotCard(carViewport)
    }
}

@Composable
private fun CarViewportSnapshotCard(snapshot: CarViewportDiagnosticSnapshot?) {
    RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("車機畫面幾何快照", fontWeight = FontWeight.Bold)
            if (snapshot == null) {
                Text(
                    text = "尚未連線車機",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            val s = snapshot
            fun area(a: com.motonav.app.core.navapi.SurfaceArea?) =
                a?.let { "[${it.left}, ${it.top}, ${it.right}, ${it.bottom}]" } ?: "（無）"
            fun yesNo(v: Boolean) = if (v) "是" else "否"
            val viewW = if (s.viewWidthPx > 0) s.viewWidthPx else s.surfaceWidthPx
            val centerPct = if (viewW > 0) s.expectedCenterXPx * 100f / viewW else 0f
            val p = s.appliedPadding
            val vehX = s.vehicleScreenX
            val vehY = s.vehicleScreenY
            val vehicle = if (vehX != null && vehY != null) {
                "($vehX, $vehY)，與預期中心水平差 ${vehX - s.expectedCenterXPx} px"
            } else {
                "尚無自車點"
            }
            val lines = listOf(
                "更新時間：${SimpleDateFormat("HH:mm:ss", Locale.TAIWAN).format(Date(s.updatedAtMs))}",
                "Surface：${s.surfaceWidthPx}×${s.surfaceHeightPx}　DPI：${s.reportedDpi} → ${s.effectiveDpi}" +
                    "（密度 ${String.format(Locale.US, "%.2f", s.density)}）",
                "地圖 View：${s.viewWidthPx}×${s.viewHeightPx}",
                "原始可視區：${area(s.rawVisibleArea)}",
                "原始穩定區：${area(s.rawStableArea)}",
                "套用 padding：左 ${p.left}／上 ${p.top}／右 ${p.right}／下 ${p.bottom}",
                "預期自車中心 X：${s.expectedCenterXPx} px（View 寬 ${String.format(Locale.US, "%.1f", centerPct)}%）",
                "實測自車座標：$vehicle",
                "跟車中：${yesNo(s.cameraFollowActive)}　padding 已補套：${yesNo(s.paddingSyncedAfterNavReady)}" +
                    "　目標倍率：${s.targetZoom?.let { String.format(Locale.US, "%.2f", it) } ?: "—"}",
            )
            lines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SpeedCamLabTab(
    appGraph: AppGraph,
) {
    val scope = rememberCoroutineScope()
    val stats by appGraph.dbStats.collectAsState()
    val excludeHighway by appGraph.excludeHighway.collectAsState()
    val alertPrefs by appGraph.alertPreferences.collectAsState()
    val activeAlert by appGraph.activeCameraAlert.collectAsState()
    val isTripActive by appGraph.isTripActive.collectAsState()
    val speechLog by appGraph.speechArbiter.recentSpeechLog.collectAsState()
    val mapOrientationMode by appGraph.mapOrientationMode.collectAsState()

    var simJob by remember { mutableStateOf<Job?>(null) }
    var simRunningLabel by remember { mutableStateOf<String?>(null) }
    var simTelemetry by remember { mutableStateOf("尚未執行模擬行車測試（無需 API Key 即可實測 M4/M5）") }
    val simEventLog = remember { mutableStateListOf<String>() }

    LaunchedEffect(Unit) {
        if (stats == null) {
            appGraph.initializeLocalData()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 即時測速／超速警報卡片（超速時轉紅）
        activeAlert?.let { alert ->
            ActiveAlertBanner(alert = alert)
        }

        // 神盾風格測速提醒開關（DataStore 持久化，含車機接近才顯示、巡航螢幕常亮）
        ShieldAlertPreferencesCard(
            preferences = alertPrefs,
            excludeHighway = excludeHighway,
            onTriggerModeChange = { appGraph.setTriggerMode(it) },
            onOverspeedToneChange = { appGraph.setOverspeedToneEnabled(it) },
            onCountdownVoiceChange = { appGraph.setCountdownVoiceEnabled(it) },
            onPassedVoiceChange = { appGraph.setPassedVoiceEnabled(it) },
            onPassedChimeChange = { appGraph.setPassedChimeEnabled(it) },
            onKeepScreenOnChange = { appGraph.setKeepScreenOnDuringCruise(it) },
            onExcludeHighwayChange = { appGraph.setExcludeHighway(it) },
            mapNorthUp = mapOrientationMode == MapOrientationMode.NORTH_UP,
            onMapNorthUpChange = { northUp ->
                appGraph.setMapOrientationMode(
                    if (northUp) MapOrientationMode.NORTH_UP else MapOrientationMode.HEADING_UP,
                )
            },
        )

        // M4 Room 資料庫狀態卡片
        DatabaseStatsCard(
            stats = stats,
            excludeHighway = excludeHighway,
            onToggleExcludeHighway = { appGraph.setExcludeHighway(it) },
            updateController = appGraph.speedCamUpdateController,
        )

        // M5 無 API Key 模擬行車實測面板
        RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "M5 模擬行車測試（離線直連 Room + 比對狀態機 + TTS）",
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = simTelemetry,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (isTripActive) {
                    Text(
                        text = "導航／巡航行程進行中，已鎖定模擬按鈕避免中斷行程",
                        style = MaterialTheme.typography.labelSmall,
                        color = RacingColors.WarningYellow,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                SpeedCamSimulator.Scenario.entries.forEach { scenario ->
                    OutlinedButton(
                        enabled = !isTripActive && simRunningLabel == null,
                        onClick = {
                            simJob?.cancel()
                            simEventLog.clear()
                            simJob = scope.launch {
                                // M8：啟動模擬前停止真實定位與行程管線，避免與模擬器並行操作 CameraMatchEngine
                                appGraph.stopTrip()
                                appGraph.initializeLocalData()
                                appGraph.clearSimulationState()
                                appGraph.speechArbiter.setSuppressed(false)
                                simRunningLabel = scenario.title

                                try {
                                    appGraph.setSimulating(true)
                                    // 從真實 Room 資料庫抓示範地點附近一支單向平面測速點進行測試
                                    val sampleCameras = appGraph.cameraRepository.queryInBoundingBox(
                                        lat = DemoLocations.STATION_LAT,
                                        lng = DemoLocations.STATION_LNG,
                                        radiusKm = 20.0,
                                        excludeHighway = true,
                                        limit = 30,
                                    )
                                    val targetCam = if (scenario == SpeedCamSimulator.Scenario.SECTION_SPEED_TIMING) {
                                        appGraph.findSectionDemoCamera()
                                    } else {
                                        sampleCameras.firstOrNull {
                                            it.directionMode == DirectionMode.SINGLE && it.primaryBearing != null
                                        } ?: sampleCameras.firstOrNull()
                                    }

                                    if (targetCam == null) {
                                        simTelemetry = "資料庫尚無可用測速點"
                                        return@launch
                                    }

                                    simEventLog.add(
                                        "目標測速點：${targetCam.displayLocation}（限速 ${targetCam.speedLimitKmh}，原文：${targetCam.rawDirection}）",
                                    )

                                    val fixes = SpeedCamSimulator.generateFixes(targetCam, scenario)
                                    val completed = appGraph.runSimulationSteps(fixes) { idx, fix, eval ->
                                        val spd = ((fix.speedMps ?: 0f) * 3.6f).roundToInt()
                                        val hdg = eval.effectiveHeadingDeg?.roundToInt()?.toString() ?: "-"
                                        val alertText = eval.activeAlert?.let {
                                            "${it.phase} (${it.distanceM}m, 超速=${it.isOverspeed})"
                                        } ?: "無提醒"
                                        simTelemetry = "[${scenario.title}] 第 ${idx + 1}/${fixes.size} 秒 · 車速 ${spd} km/h · 航向 ${hdg}° · 鎖定=${eval.isLowSpeedLocked} · $alertText"
                                        eval.events.forEach { ev ->
                                            simEventLog.add(0, "t=${idx + 1}s → $ev")
                                        }
                                    }
                                    if (!completed) {
                                        simEventLog.add(0, "已有行程啟動，模擬中止")
                                        return@launch
                                    }
                                    simEventLog.add(0, "模擬完成：${scenario.title}")
                                } finally {
                                    simRunningLabel = null
                                    appGraph.setSimulating(false)
                                    appGraph.clearSimulationState()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(scenario.title, fontWeight = FontWeight.SemiBold)
                            Text(scenario.description, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                if (simRunningLabel != null) {
                    RacingDangerButton(
                        onClick = {
                            simJob?.cancel()
                            simRunningLabel = null
                            appGraph.setSimulating(false)
                            appGraph.clearSimulationState()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("停止模擬（$simRunningLabel）")
                    }
                }

                if (simEventLog.isNotEmpty()) {
                    HorizontalDivider()
                    Text("狀態機觸發紀錄", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                    simEventLog.take(12).forEach { line ->
                        Text(text = "• $line", style = MaterialTheme.typography.labelSmall)
                    }
                }

                if (speechLog.isNotEmpty()) {
                    HorizontalDivider()
                    Text("語音避讓與 TTS 播報紀錄", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                    speechLog.take(8).forEach { line ->
                        Text(text = "• $line", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveAlertBanner(alert: ActiveCameraAlert) {
    val background = if (alert.isOverspeed) {
        Brush.linearGradient(listOf(RacingColors.OverspeedCardTop, RacingColors.OverspeedCardBot))
    } else {
        Brush.linearGradient(listOf(Color(0xFF252D3D), Color(0xFF131822)))
    }
    val kind = alert.camera.cameraType.shortLabel
    val headline = if (alert.isOverspeed) {
        "超速警戒！限速 ${alert.camera.speedLimitKmh}（目前 ${alert.currentSpeedKmh} km/h）"
    } else {
        "前方 ${alert.distanceM} 公尺 $kind · 限速 ${alert.camera.speedLimitKmh}"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RacingCardShape)
            .background(background)
            .border(
                width = if (alert.isOverspeed) 2.5.dp else 1.5.dp,
                color = if (alert.isOverspeed) RacingColors.WarningYellow else RacingColors.ElectricCyan,
                shape = RacingCardShape,
            )
            .padding(14.dp),
    ) {
        Text(
            text = headline,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "${alert.camera.displayLocation} · 狀態 ${alert.phase}",
            color = Color.White.copy(alpha = 0.9f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun DatabaseStatsCard(
    stats: CameraDatabaseStats?,
    excludeHighway: Boolean,
    onToggleExcludeHighway: (Boolean) -> Unit,
    updateController: SpeedCamUpdateController,
) {
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.TAIWAN) }
    RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("M4 測速點 Room 資料庫狀態", fontWeight = FontWeight.Bold)
            if (stats == null) {
                Text("正在從離線種子 CSV 匯入全台測速點...", style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    text = "總筆數：${stats.totalStoredRows} 筆（單向 ${stats.singleDirectionRows} / 軸向雙向 ${stats.biAxisRows} / 全向 ${stats.allDirectionRows}）",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "國道測速：${stats.highwayRows} 筆 · 區間測速：${stats.sectionSpeedRows} 筆 · 兼闖紅燈：${stats.redLightComboRows} 筆",
                    style = MaterialTheme.typography.bodySmall,
                )
                stats.meta?.let { m ->
                    Text(
                        text = "官方異動：${m.remoteModifiedDate ?: "-"} · SHA-256：${m.contentSha256.take(12)}...",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "最後匯入：${fmt.format(Date(m.importedAt))} · 最後檢查：${fmt.format(Date(m.lastCheckedAt))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("排除國道測速（白牌機車模式）", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = excludeHighway,
                    onCheckedChange = onToggleExcludeHighway,
                )
            }

            SpeedCamUpdateCard(updateController)
        }
    }
}

/** v1.5.0：底部分頁選中項的電光青頂條 */
private fun Modifier.racingNavTopBar(selected: Boolean): Modifier = this.drawBehind {
    if (selected) {
        val barWidth = size.width * 0.5f
        drawRect(
            color = RacingColors.ElectricCyan,
            topLeft = Offset((size.width - barWidth) / 2f, 0f),
            size = Size(barWidth, 3.dp.toPx()),
        )
    }
}

@Composable
private fun racingNavItemColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = RacingColors.ElectricCyan,
    selectedTextColor = RacingColors.ElectricCyan,
    indicatorColor = RacingColors.ElectricCyan.copy(alpha = 0.12f),
    unselectedIconColor = RacingColors.TextSecondary,
    unselectedTextColor = RacingColors.TextSecondary,
)
