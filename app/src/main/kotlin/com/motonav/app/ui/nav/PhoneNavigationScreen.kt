package com.motonav.app.ui.nav

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.ForkLeft
import androidx.compose.material.icons.filled.ForkRight
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.RoundaboutLeft
import androidx.compose.material.icons.filled.Straight
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSharpLeft
import androidx.compose.material.icons.filled.TurnSharpRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material.icons.filled.UTurnRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.navapi.toCameraMarker
import com.motonav.app.di.AppGraph
import com.motonav.app.ui.hud.CompactSectionSpeedBanner
import com.motonav.app.ui.hud.SpeedLimitSignCanvas
import com.motonav.app.ui.theme.RacingBrushedTitaniumBrush
import com.motonav.app.ui.theme.RacingButtonShape
import com.motonav.app.ui.theme.RacingCardShape
import com.motonav.app.ui.theme.RacingColors
import com.motonav.app.ui.theme.RacingDangerButton
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * M2：判斷手機導航畫面是否因外部停止行程（車機結束導航、鎖屏通知停止監控）而應自動退出。
 */
internal fun shouldAutoExitNavigation(hadActiveTrip: Boolean, isTripActive: Boolean): Boolean =
    hadActiveTrip && !isTripActive

/** M3.1-T5：手機 fallback 2D 俯視跟車鏡頭 bearing（正北朝上固定 0，車頭朝上沿用定位航向） */
internal fun phoneNavigationCameraBearing(mode: MapOrientationMode, fixBearingDeg: Float?): Float? =
    if (mode == MapOrientationMode.NORTH_UP) 0f else fixBearingDeg

/** M3.1-T5：手機浮動快捷列朝向切換鈕文字（顯示目前模式） */
internal fun phoneOrientationChipLabel(mode: MapOrientationMode): String = when (mode) {
    MapOrientationMode.HEADING_UP -> "車頭"
    MapOrientationMode.NORTH_UP -> "正北"
}

/**
 * M2 F3：手機端即時逐向導航全螢幕畫面（雙變體統一掛載 PhoneMapController ＋ 接近才跳出精簡神盾倒數橫幅 ＋ 共用 TripSession）。
 * - 按返回鍵僅收起畫面不中斷導航，讓騎士可切到騎乘儀表 或關螢幕放口袋繼續聽語音
 * - 僅按下「結束導航」才呼叫 appGraph.stopTrip()
 */
@Composable
fun PhoneNavigationScreen(
    activity: ComponentActivity,
    appGraph: AppGraph,
    onMinimize: () -> Unit,
    onNavigationStopped: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val guidance by appGraph.navigationEngine.guidance.collectAsState()
    val latestFix by appGraph.latestFix.collectAsState()
    val activeAlert by appGraph.activeCameraAlert.collectAsState()
    val activeSection by appGraph.activeSectionSpeed.collectAsState()
    val alertPrefs by appGraph.alertPreferences.collectAsState()
    val activeDestination by appGraph.activeDestination.collectAsState()
    val activeWaypoints by appGraph.activeWaypoints.collectAsState()
    val vehicleIconPrefs by appGraph.vehicleIconPreferences.collectAsState()
    val activeRouteOption by appGraph.activeRouteOption.collectAsState()
    val activeRoutePoints by appGraph.activeRoutePoints.collectAsState()
    val excludeHighway by appGraph.excludeHighway.collectAsState()
    val isTripActive by appGraph.isTripActive.collectAsState()
    val orientationMode by appGraph.mapOrientationMode.collectAsState()
    val avoidHighwaysActive = activeRouteOption?.avoidHighwaysApplied ?: excludeHighway

    var voiceEnabled by remember { mutableStateOf(appGraph.speechArbiter.isVoiceEnabled()) }
    var isFollowingUser by remember { mutableStateOf(true) }
    var passedBannerText by remember { mutableStateOf<String?>(null) }
    var hadActiveTrip by remember { mutableStateOf(isTripActive) }
    var showWaypointsDialog by remember { mutableStateOf(false) }
    var showAddWaypointPicker by remember { mutableStateOf(false) }
    var showVehicleIconPicker by remember { mutableStateOf(false) }
    var isUpdatingWaypoints by remember { mutableStateOf(false) }
    var waypointFeedback by remember { mutableStateOf<String?>(null) }

    // M2：追蹤曾進入 isTripActive == true，若外部（車機或鎖屏通知「停止監控」）停止行程，自動退出避免卡在空白導航
    LaunchedEffect(isTripActive) {
        if (isTripActive) {
            hadActiveTrip = true
        } else if (shouldAutoExitNavigation(hadActiveTrip, isTripActive)) {
            onNavigationStopped()
        }
    }

    // 按返回鍵僅收起地圖，不中斷背景導航與測速監控
    BackHandler {
        onMinimize()
    }

    // 正在觀看手機即時導航畫面時維持螢幕亮起，離開或鎖屏時即解除
    DisposableEffect(activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // 安全通過 1.5 秒綠色淡出提示
    LaunchedEffect(appGraph) {
        var clearJob: Job? = null
        appGraph.alertEvents.collect { event ->
            val passed = (event as? AlertEvent.PassedChime)
                ?.let { "已安全通過 ${it.camera.cameraType.shortLabel}" }
            if (passed != null) {
                passedBannerText = passed
                clearJob?.cancel()
                clearJob = launch {
                    delay(1_500L)
                    passedBannerText = null
                }
            }
        }
    }

    val visibleAlert = activeAlert?.takeIf { alert ->
        alertPrefs.triggerMode == AlertTriggerMode.ALWAYS_ON_APPROACH || alert.isOverspeed
    }
    val speedKmh: Int? = visibleAlert?.currentSpeedKmh
        ?: latestFix?.speedMps?.let { (it * 3.6f).roundToInt().coerceAtLeast(0) }

    val controller = remember(appGraph, appGraph.isApiKeyConfigured) {
        if (appGraph.isApiKeyConfigured) {
            appGraph.mapSurfaceFactory.createPhoneMapController(context).apply {
                setNavigationUiEnabled(true)
                canvas.setMyLocationEnabled(true)
            }
        } else {
            null
        }
    }
    val hasBuiltInChrome = controller?.hasBuiltInNavigationChrome ?: false

    // Compose DisposableEffect 完整生命週期橋接，離開時明確釋放 NavigationView / MapView 防洩漏
    if (controller != null) {
        DisposableEffect(lifecycleOwner, controller) {
            controller.canvas.setOnUserMapGestureListener {
                if (!controller.hasBuiltInNavigationChrome) {
                    isFollowingUser = false
                }
            }
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> controller.onStart()
                    Lifecycle.Event.ON_RESUME -> controller.onResume()
                    Lifecycle.Event.ON_PAUSE -> controller.onPause()
                    Lifecycle.Event.ON_STOP -> controller.onStop()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                controller.onStart()
            }
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                controller.onResume()
            }
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                controller.canvas.setOnUserMapGestureListener(null)
                // m5：controller.release() 內部已完整呼叫 detach/onPause/onStop/onDestroy，不重複呼叫
                controller.release()
            }
        }

        // fallback 繪製與偏航重算／更新停靠點後自動刷新路線折線與編號停靠點標記
        LaunchedEffect(controller, activeRoutePoints, activeDestination, activeWaypoints, hasBuiltInChrome) {
            if (!hasBuiltInChrome) {
                controller.canvas.setRoutePolyline(
                    activeRoutePoints,
                    activeDestination?.point,
                    activeWaypoints.map { it.point },
                )
            }
        }

        // M3-T4：手機導航地圖即時套用自訂自車圖示樣式與顏色
        LaunchedEffect(controller, vehicleIconPrefs) {
            controller.canvas.setVehicleIconPreferences(vehicleIconPrefs)
        }

        // M3.1-T5：2D 俯視朝向（車頭朝上／正北朝上）即時套用，與車機 ActionStrip 雙向同步
        LaunchedEffect(controller, orientationMode) {
            controller.canvas.setMapOrientationMode(orientationMode)
        }

        // M3-T4：同步自車座標與航向至平滑補間自車 Marker（雙變體共用）
        LaunchedEffect(controller, latestFix) {
            val fix = latestFix ?: return@LaunchedEffect
            controller.canvas.updateVehiclePose(fix.point, fix.bearingDeg)
        }

        // fallback 自車 2D 俯視鏡頭跟隨（M3.1：正北朝上時 bearing 固定 0）
        LaunchedEffect(controller, latestFix, isFollowingUser, hasBuiltInChrome, orientationMode) {
            val fix = latestFix ?: return@LaunchedEffect
            if (!hasBuiltInChrome && isFollowingUser) {
                controller.canvas.moveNavigationCamera(
                    center = fix.point,
                    bearingDeg = phoneNavigationCameraBearing(orientationMode, fix.bearingDeg),
                    zoom = 17.5f,
                    tiltDeg = 0f,
                )
            }
        }

        // 手機地圖測速點標記：與車機一致「平常隱藏 0 標記、進入 500m 才顯示該 1 支、通過清除」
        // Repository 更新時會同步發布新的 visibleAlert，無須等待下一筆定位。
        LaunchedEffect(controller, visibleAlert) {
            controller.canvas.setCameraMarkers(listOfNotNull(visibleAlert?.toCameraMarker()))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RacingColors.CarbonVoid),
    ) {
        // 1. 底層全螢幕地圖
        if (controller != null) {
            AndroidView(
                factory = { controller.view },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "尚未設定 MAPS_API_KEY（無法顯示底圖，語音與測速仍正常運作）",
                    color = Color(0xFFCBD5E1),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }

        // 2. 頂部區塊：fallback 自訂轉彎卡 ＋ 雙變體共用「平常隱藏、500m 才滑入」神盾倒數橫幅
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    top = if (hasBuiltInChrome) 112.dp else 12.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!hasBuiltInChrome) {
                FallbackTurnGuidanceHeader(
                    guidance = guidance,
                    destinationName = activeDestination?.name,
                    avoidHighwaysActive = avoidHighwaysActive,
                    onMinimize = onMinimize,
                )
            }

            // M3-T3：抵達中途停靠點 3 秒綠色橫幅（支援提前點擊「立即前往」）
            val arrivedStopName = guidance?.waypointArrivedName?.takeIf { it.isNotBlank() }
            AnimatedVisibility(
                visible = arrivedStopName != null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
            ) {
                if (arrivedStopName != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RacingCardShape)
                            .background(PassedEmeraldBrush)
                            .border(1.5.dp, RacingColors.SafeEmerald, RacingCardShape)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "✓ 已抵達 $arrivedStopName · 3 秒後前往下一站",
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = RacingColors.SafeEmerald,
                            shape = RacingButtonShape,
                            modifier = Modifier.clickable { appGraph.continueToNextWaypoint() },
                        ) {
                            Text(
                                text = "立即前往",
                                color = RacingColors.OnCyan,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            // M3-T3：更新停靠點進度條與短回饋訊息
            if (isUpdatingWaypoints) {
                Surface(
                    shape = RacingCardShape,
                    color = FloatingCarbon,
                    border = BorderStroke(1.dp, RacingColors.BorderCyanGlow),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(
                            text = "正在更新停靠點路線並同步車機…",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = RacingColors.ElectricCyan,
                            trackColor = RacingColors.TitaniumElevated,
                        )
                    }
                }
            } else {
                waypointFeedback?.let { msg ->
                    Surface(
                        shape = RacingCardShape,
                        color = FloatingCarbon,
                        border = BorderStroke(1.dp, RacingColors.BorderCyanGlow),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = msg,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { waypointFeedback = null },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "關閉提示",
                                    tint = Color(0xFFCBD5E1),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            activeSection?.let { section ->
                CompactSectionSpeedBanner(
                    state = section,
                    onDismiss = { appGraph.dismissActiveSectionSpeed() },
                )
            }
            // 區間進行中只讓非區間測速點的倒數橫幅併排顯示
            val bannerAlert = visibleAlert?.takeIf { activeSection == null || !it.camera.isSectionSpeed }
            val bannerPassedText = passedBannerText.takeIf { activeSection == null }

            // 精簡神盾測速倒數橫幅（平常隱藏，500m 接近才滑入）
            AnimatedVisibility(
                visible = bannerAlert != null || bannerPassedText != null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
            ) {
                if (bannerAlert != null) {
                    CompactShieldCountdownBanner(alert = bannerAlert)
                } else if (bannerPassedText != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RacingCardShape)
                            .background(PassedEmeraldBrush)
                            .border(1.5.dp, RacingColors.SafeEmerald, RacingCardShape)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = RacingColors.SafeEmerald,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "✓ $bannerPassedText",
                            color = RacingColors.SafeEmerald,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // navsdk 頂部保留縮小鍵＋精簡機車路線膠囊徽章（不干擾 NavigationView 內建轉彎卡）
        if (hasBuiltInChrome) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 12.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = FloatingCarbon,
                    border = BorderStroke(1.dp, RacingColors.BorderCyanGlow),
                ) {
                    IconButton(onClick = onMinimize) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "收起地圖（保持導航）",
                            tint = Color.White,
                        )
                    }
                }
                Surface(
                    shape = RacingButtonShape,
                    color = FloatingCarbon,
                    border = BorderStroke(1.dp, RacingColors.BorderCyanGlow),
                ) {
                    Text(
                        text = "🏍️ 機車路線",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // M3-T3 / M3-T4 / M3.1-T5：雙變體共用浮動快捷列（朝向切換 ＋ 自車圖示 ＋ 停靠點）
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 104.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RacingButtonShape,
                color = FloatingCarbon,
                border = BorderStroke(1.dp, RacingColors.ElectricCyan),
                shadowElevation = 4.dp,
                modifier = Modifier.clickable { appGraph.toggleMapOrientationMode() },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = if (orientationMode == MapOrientationMode.NORTH_UP) {
                            Icons.Default.Explore
                        } else {
                            Icons.Default.Navigation
                        },
                        contentDescription = "切換地圖朝向（目前：${orientationMode.displayName}）",
                        tint = RacingColors.ElectricCyan,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = phoneOrientationChipLabel(orientationMode),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = FloatingCarbon,
                border = BorderStroke(1.dp, RacingColors.ElectricCyan),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .size(44.dp)
                    .clickable { showVehicleIconPicker = true },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    VehicleIconBadgePreview(
                        preferences = vehicleIconPrefs,
                        darkMode = true,
                        size = 34.dp,
                    )
                }
            }
            Surface(
                shape = RacingButtonShape,
                color = FloatingCarbon,
                border = BorderStroke(1.dp, RacingColors.NeonPurple),
                shadowElevation = 4.dp,
                modifier = Modifier.clickable(enabled = !isUpdatingWaypoints) {
                    showWaypointsDialog = true
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.AddLocationAlt,
                        contentDescription = null,
                        tint = RacingColors.NeonPurple,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (activeWaypoints.isEmpty()) "＋停靠點" else "停靠點 (${activeWaypoints.size})",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            // fallback 使用者拖曳地圖後顯示「回到目前位置」浮動鈕
            if (!hasBuiltInChrome && !isFollowingUser) {
                FloatingActionButton(
                    onClick = {
                        isFollowingUser = true
                        latestFix?.let { fix ->
                            controller?.canvas?.moveNavigationCamera(
                                center = fix.point,
                                bearingDeg = phoneNavigationCameraBearing(orientationMode, fix.bearingDeg),
                                zoom = 17.5f,
                                tiltDeg = 0f,
                            )
                        }
                    },
                    containerColor = RacingColors.TitaniumElevated,
                    contentColor = RacingColors.ElectricCyan,
                    modifier = Modifier.size(46.dp),
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = "回到目前位置")
                }
            }
        }

        // 3. 雙變體統一底部控制列（左：車速＋ETA／剩餘時間距離＋下一停靠點進度；右：靜音＋紅色結束導航）
        UnifiedNavigationBottomBar(
            speedKmh = speedKmh,
            isOverspeed = visibleAlert?.isOverspeed == true,
            guidance = guidance,
            destinationName = activeDestination?.name,
            activeWaypoints = activeWaypoints,
            isTripActive = isTripActive,
            voiceEnabled = voiceEnabled,
            onToggleVoice = {
                voiceEnabled = !voiceEnabled
                appGraph.speechArbiter.setVoiceEnabled(voiceEnabled)
                appGraph.navigationEngine.setVoiceEnabled(voiceEnabled)
            },
            onStopNavigation = {
                appGraph.stopTrip()
                onNavigationStopped()
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(12.dp),
        )
    }

    if (showWaypointsDialog) {
        ActiveWaypointsDialog(
            waypoints = activeWaypoints,
            destinationName = activeDestination?.name ?: "目的地",
            isUpdating = isUpdatingWaypoints,
            onDismiss = { showWaypointsDialog = false },
            onAddWaypointClick = {
                showWaypointsDialog = false
                showAddWaypointPicker = true
            },
            onApplyWaypoints = { updated, feedbackText ->
                showWaypointsDialog = false
                scope.launch {
                    isUpdatingWaypoints = true
                    waypointFeedback = null
                    val res = appGraph.updateActiveWaypoints(updated)
                    isUpdatingWaypoints = false
                    waypointFeedback = res.fold(
                        onSuccess = { feedbackText },
                        onFailure = { "更新停靠點失敗：${it.message}" },
                    )
                }
            },
        )
    }

    if (showAddWaypointPicker) {
        PlacePickerDialog(
            appGraph = appGraph,
            title = "導航中新增停靠點（${activeWaypoints.size}/${RouteOption.MAX_INTERMEDIATE_WAYPOINTS}）",
            onDismiss = { showAddWaypointPicker = false },
            onPlaceSelected = { picked ->
                showAddWaypointPicker = false
                if (activeWaypoints.size >= RouteOption.MAX_INTERMEDIATE_WAYPOINTS) {
                    waypointFeedback = "最多可新增 ${RouteOption.MAX_INTERMEDIATE_WAYPOINTS} 個停靠點"
                    return@PlacePickerDialog
                }
                val updated = activeWaypoints + picked
                scope.launch {
                    isUpdatingWaypoints = true
                    waypointFeedback = null
                    val res = appGraph.updateActiveWaypoints(updated)
                    isUpdatingWaypoints = false
                    waypointFeedback = res.fold(
                        onSuccess = { "已新增停靠點：${picked.name}" },
                        onFailure = { "新增停靠點失敗：${it.message}" },
                    )
                }
            },
        )
    }

    if (showVehicleIconPicker) {
        VehicleIconPickerDialog(
            current = vehicleIconPrefs,
            onSelect = { appGraph.setVehicleIconPreferences(it) },
            onDismiss = { showVehicleIconPicker = false },
        )
    }
}

@Composable
private fun ActiveWaypointsDialog(
    waypoints: List<Destination>,
    destinationName: String,
    isUpdating: Boolean,
    onDismiss: () -> Unit,
    onAddWaypointClick: () -> Unit,
    onApplyWaypoints: (updated: List<Destination>, feedbackText: String) -> Unit,
) {
    var draft by remember(waypoints) { mutableStateOf(waypoints) }
    val maxStops = RouteOption.MAX_INTERMEDIATE_WAYPOINTS
    val hasChanges = draft != waypoints

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("中途停靠點管理", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "終點：$destinationName",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (draft.isEmpty()) {
                    Text(
                        text = "目前沒有尚未抵達的中途停靠點，可點擊下方按鈕立即插入加油站、超商或指定地點。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    draft.forEachIndexed { idx, stop ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                color = RacingColors.NeonPurple,
                                shape = CircleShape,
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stop.name,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    if (idx > 0) {
                                        val copy = draft.toMutableList()
                                        val moved = copy.removeAt(idx)
                                        copy.add(idx - 1, moved)
                                        draft = copy
                                    }
                                },
                                enabled = idx > 0 && !isUpdating,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(16.dp))
                            }
                            IconButton(
                                onClick = {
                                    if (idx < draft.lastIndex) {
                                        val copy = draft.toMutableList()
                                        val moved = copy.removeAt(idx)
                                        copy.add(idx + 1, moved)
                                        draft = copy
                                    }
                                },
                                enabled = idx < draft.lastIndex && !isUpdating,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = "下移", modifier = Modifier.size(16.dp))
                            }
                            IconButton(
                                onClick = { draft = draft.filterIndexed { i, _ -> i != idx } },
                                enabled = !isUpdating,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "刪除", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = onAddWaypointClick,
                    enabled = draft.size < maxStops && !isUpdating,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.AddLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (draft.size < maxStops) {
                            "＋ 新增停靠點（${draft.size}/$maxStops）"
                        } else {
                            "最多可新增 $maxStops 個停靠點"
                        },
                    )
                }
            }
        },
        confirmButton = {
            if (hasChanges) {
                Button(
                    onClick = { onApplyWaypoints(draft, "已更新中途停靠點（剩餘 ${draft.size} 站）") },
                    enabled = !isUpdating,
                ) {
                    if (isUpdating) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("套用變更")
                    }
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text("關閉")
                }
            }
        },
        dismissButton = if (hasChanges) {
            {
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
            }
        } else {
            null
        },
    )
}

@Composable
private fun FallbackTurnGuidanceHeader(
    guidance: GuidanceState?,
    destinationName: String?,
    avoidHighwaysActive: Boolean,
    onMinimize: () -> Unit,
) {
    val isRerouting = guidance?.phase == GuidanceState.Phase.REROUTING
    // 重新規劃時維持橘色底，提醒性不降級；一般導航改深碳纖＋電光青左飾條
    val headerBg: Brush = if (isRerouting) {
        SolidColor(Color(0xFFE65100))
    } else {
        RacingBrushedTitaniumBrush
    }
    val stripeColor = if (isRerouting) RacingColors.WarningYellow else RacingColors.ElectricCyan
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RacingCardShape)
            .background(headerBg)
            .border(1.dp, if (isRerouting) RacingColors.WarningYellow else RacingColors.BorderCyanGlow, RacingCardShape)
            .drawBehind {
                drawRect(color = stripeColor, size = Size(4.dp.toPx(), size.height))
            }
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMinimize) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "收起地圖（保持導航）",
                tint = Color.White,
            )
        }
        Icon(
            imageVector = maneuverIcon(guidance?.maneuver ?: Maneuver.STRAIGHT),
            contentDescription = null,
            tint = if (isRerouting) Color.White else RacingColors.ElectricCyan,
            modifier = Modifier.size(38.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            when {
                guidance == null -> {
                    Text(
                        text = "機車導航中",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = destinationName ?: "等待 GPS 定位更新...",
                        color = RacingColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                guidance.phase == GuidanceState.Phase.REROUTING -> {
                    Text(
                        text = "重新規劃機車路線中…",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "請依實際路況安全行駛",
                        color = Color(0xFFFFE0B2),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                guidance.phase == GuidanceState.Phase.ARRIVED -> {
                    Text(
                        text = "已抵達目的地",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = destinationName ?: "",
                        color = RacingColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                else -> {
                    Text(
                        text = formatDistanceLabel(guidance.distanceToStepM.coerceAtLeast(0)),
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        text = guidance.instruction?.takeIf { it.isNotBlank() }
                            ?: guidance.roadName
                            ?: "沿路線直行",
                        color = RacingColors.TextPrimary,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Surface(
            color = if (isRerouting) Color(0x44FFFFFF) else RacingColors.TitaniumElevated,
            shape = RacingButtonShape,
            border = if (isRerouting) null else BorderStroke(1.dp, RacingColors.BorderCyanGlow),
        ) {
            Text(
                text = if (avoidHighwaysActive) "🏍️ 機車·避國道" else "🏍️ 機車",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
internal fun CompactShieldCountdownBanner(
    alert: ActiveCameraAlert,
) {
    val isOverspeed = alert.isOverspeed
    // 一般：拉絲鈦金屬＋電光青 1.5dp 框；超速：紅色漸層＋警示黃 2.5dp 框
    val bg: Brush = if (isOverspeed) {
        Brush.verticalGradient(listOf(RacingColors.OverspeedCardTop, RacingColors.OverspeedCardBot))
    } else {
        RacingBrushedTitaniumBrush
    }
    val border = if (isOverspeed) RacingColors.WarningYellow else RacingColors.ElectricCyan
    val borderWidth = if (isOverspeed) 2.5.dp else 1.5.dp

    // v1.8.0：速限圓標放大 2 倍（52 → 104 dp），橫幅加高；超速改在第二行顯示，第一行固定是剩餘距離
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RacingCardShape)
            .background(bg)
            .border(width = borderWidth, color = border, shape = RacingCardShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        // 窄螢幕保底：剩餘距離與目前時速至少保留 190 dp，圓標等比縮小、不擠壓文字
        val signSize = (maxWidth - BANNER_MIN_TEXT_WIDTH).coerceIn(52.dp, BANNER_SIGN_SIZE)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SpeedLimitSignCanvas(
                speedLimitKmh = alert.camera.speedLimitKmh,
                cameraType = alert.camera.cameraType,
                darkMode = true,
                overspeed = isOverspeed,
                size = signSize,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "剩 ${alert.distanceM} m",
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                )
                Text(
                    text = if (isOverspeed) {
                        "超速！限速 ${alert.camera.speedLimitKmh}"
                    } else {
                        "${alert.camera.cameraType.shortLabel} · 限速 ${alert.camera.speedLimitKmh}"
                    },
                    color = if (isOverspeed) RacingColors.WarningYellow else RacingColors.ElectricCyan,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isOverspeed) FontWeight.Black else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${alert.currentSpeedKmh}",
                    color = if (isOverspeed) RacingColors.WarningYellow else Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
                Text(
                    text = "km/h",
                    color = Color(0xFFCBD5E1),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

/** v1.8.0：導航畫面測速橫幅速限圓標尺寸（原 52 dp 的 2 倍） */
internal val BANNER_SIGN_SIZE = 104.dp
private val BANNER_MIN_TEXT_WIDTH = 190.dp

@Composable
private fun UnifiedNavigationBottomBar(
    speedKmh: Int?,
    isOverspeed: Boolean,
    guidance: GuidanceState?,
    destinationName: String?,
    activeWaypoints: List<Destination>,
    isTripActive: Boolean,
    voiceEnabled: Boolean,
    onToggleVoice: () -> Unit,
    onStopNavigation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val etaFormatter = remember { SimpleDateFormat("HH:mm", Locale.TAIWAN) }

    Surface(
        shape = RacingCardShape,
        color = Color(0xF20E121A),
        border = BorderStroke(1.dp, RacingColors.BorderSubtle),
        modifier = modifier.drawWithContent {
            drawContent()
            // 電光青頂框（避開左上切角）
            drawRect(
                color = RacingColors.ElectricCyan,
                topLeft = Offset(14.dp.toPx(), 0f),
                size = Size(size.width - 18.dp.toPx(), 1.5.dp.toPx()),
            )
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 目前車速小圓標
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(if (isOverspeed) RacingColors.OverspeedCardTop else RacingColors.TitaniumElevated)
                    .border(
                        width = if (isOverspeed) 2.5.dp else 2.dp,
                        color = if (isOverspeed) RacingColors.WarningYellow else RacingColors.ElectricCyan,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = speedKmh?.toString() ?: "--",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Black,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        text = "km/h",
                        color = Color(0xFFCBD5E1),
                        fontSize = 9.sp,
                    )
                }
            }

            // 剩餘時間與距離 / ETA
            Column(modifier = Modifier.weight(1f)) {
                val primaryLine = if (guidance != null && guidance.phase != GuidanceState.Phase.ARRIVED) {
                    val mins = max(1, (guidance.remainingTimeSec + 30) / 60)
                    val distText = formatDistanceLabel(guidance.remainingDistanceM.coerceAtLeast(0))
                    "$mins 分鐘 · $distText"
                } else if (guidance?.phase == GuidanceState.Phase.ARRIVED) {
                    "已抵達目的地"
                } else {
                    destinationName ?: if (isTripActive) "導航運作中" else "待機"
                }
                Text(
                    text = primaryLine,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val nextStop = activeWaypoints.firstOrNull()
                val subLine = when {
                    nextStop != null -> {
                        val suffix = if (activeWaypoints.size > 1) "（共 ${activeWaypoints.size} 停靠點）" else "（停靠點）"
                        "下一站：${nextStop.name}$suffix"
                    }
                    guidance != null && guidance.etaEpochMs > 0L -> {
                        "預計 ${etaFormatter.format(Date(guidance.etaEpochMs))} 抵達 · ${destinationName.orEmpty()}"
                    }
                    else -> destinationName ?: "測速監控啟用中"
                }
                Text(
                    text = subLine,
                    color = RacingColors.TextSecondary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(onClick = onToggleVoice) {
                Icon(
                    imageVector = if (voiceEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    contentDescription = if (voiceEnabled) "語音開啟" else "語音靜音",
                    tint = if (voiceEnabled) RacingColors.ElectricCyan else RacingColors.ErrorTextBright,
                )
            }

            RacingDangerButton(onClick = onStopNavigation) {
                Text("結束導航", fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun maneuverIcon(maneuver: Maneuver): ImageVector = when (maneuver) {
    Maneuver.STRAIGHT -> Icons.Default.Straight
    Maneuver.TURN_LEFT -> Icons.Default.TurnLeft
    Maneuver.TURN_RIGHT -> Icons.Default.TurnRight
    Maneuver.SLIGHT_LEFT -> Icons.Default.TurnSlightLeft
    Maneuver.SLIGHT_RIGHT -> Icons.Default.TurnSlightRight
    Maneuver.SHARP_LEFT -> Icons.Default.TurnSharpLeft
    Maneuver.SHARP_RIGHT -> Icons.Default.TurnSharpRight
    Maneuver.U_TURN_LEFT -> Icons.Default.UTurnLeft
    Maneuver.U_TURN_RIGHT -> Icons.Default.UTurnRight
    Maneuver.ROUNDABOUT -> Icons.Default.RoundaboutLeft
    Maneuver.MERGE -> Icons.AutoMirrored.Filled.MergeType
    Maneuver.FORK_LEFT -> Icons.Default.ForkLeft
    Maneuver.FORK_RIGHT -> Icons.Default.ForkRight
    Maneuver.DESTINATION -> Icons.Default.Flag
    Maneuver.UNKNOWN -> Icons.Default.Straight
}

/** 浮動元件深碳纖半透底 */
private val FloatingCarbon = Color(0xEE0E121A)

/** 安全通過／抵達停靠點橫幅：深翡翠綠漸層 */
private val PassedEmeraldBrush = Brush.horizontalGradient(listOf(Color(0xFF06291A), Color(0xFF0B3D27)))
