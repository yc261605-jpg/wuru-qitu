package com.motonav.app.ui.nav

import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.motonav.app.core.data.network.RoutesApiClient
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.PolylineDecoder
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.navapi.EngineState
import com.motonav.app.core.navapi.FreshOrigin
import com.motonav.app.di.AppGraph
import com.motonav.app.di.TripInitiator
import com.motonav.app.ui.theme.RacingButtonShape
import com.motonav.app.ui.theme.RacingCardShape
import com.motonav.app.ui.theme.RacingCarbonCard
import com.motonav.app.ui.theme.RacingColors
import com.motonav.app.ui.theme.RacingPrimaryButton
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/**
 * M2 F2：手機端機車路線預覽（最多 3 條 TWO_WHEELER 路線 ＋ 雙變體地圖折線預覽 ＋ 測試版警語 ＋ 防連點開始導航）。
 */
@Composable
fun RoutePreviewScreen(
    activity: ComponentActivity,
    appGraph: AppGraph,
    destination: Destination,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit,
    onBack: () -> Unit,
    onNavigationStarted: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val favorites by appGraph.favoriteRepository.observeFavorites().collectAsState(initial = emptyList())
    val excludeHighway by appGraph.excludeHighway.collectAsState()

    var isLoading by remember { mutableStateOf(true) }
    var routeOptions by remember { mutableStateOf<List<RouteOption>>(emptyList()) }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isStartingNav by remember { mutableStateOf(false) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var waypoints by remember(destination) { mutableStateOf<List<Destination>>(emptyList()) }
    var showWaypointPicker by remember { mutableStateOf(false) }

    val matchingFavorite = remember(favorites, destination) {
        favorites.firstOrNull { fav ->
            fav.type != FavoritePlaceType.RECENT && (
                (destination.placeId != null && fav.placeId == destination.placeId) ||
                    (abs(fav.lat - destination.point.lat) < 1e-4 && abs(fav.lng - destination.point.lng) < 1e-4)
                )
        }
    }

    LaunchedEffect(destination, waypoints, retryNonce, excludeHighway) {
        isLoading = true
        errorMessage = null
        routeOptions = emptyList()
        selectedIdx = 0

        if (!appGraph.isApiKeyConfigured) {
            isLoading = false
            errorMessage = "尚未設定 MAPS_API_KEY，無法呼叫 Routes API 規劃機車路線"
            return@LaunchedEffect
        }
        if (!hasLocationPermission && !appGraph.hasLocationPermission()) {
            isLoading = false
            errorMessage = "尚未授予定位權限，請授權後點擊「重新規劃」"
            return@LaunchedEffect
        }

        // NB1：嚴格採用 30 秒內真實定位或 10 秒單次即時定位，絕不採用模擬座標
        val originFix = appGraph.awaitOriginFix()
        if (originFix == null) {
            isLoading = false
            errorMessage = FreshOrigin.ERROR_NO_FIX
            return@LaunchedEffect
        }

        val res = appGraph.routePlanner.preview(
            origin = originFix.point,
            dest = destination,
            waypoints = waypoints,
            maxOptions = if (waypoints.isEmpty()) 3 else 1,
        )
        isLoading = false
        res.fold(
            onSuccess = { list ->
                routeOptions = list.take(3)
                selectedIdx = 0
            },
            onFailure = { err ->
                errorMessage = err.message ?: "路線規劃失敗，請稍後重試"
            },
        )
    }

    val selectedOption = routeOptions.getOrNull(selectedIdx)

    // 地圖最多占畫面高度約 38%，避免擠掉下方路線卡
    val mapMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.38f).dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 整頁內容可垂直捲動；底部「開始機車導航」固定不捲動
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. 頂部標題列（返回、目的地名稱與地址、愛心收藏）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回搜尋")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = destination.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    destination.address?.takeIf { it.isNotBlank() }?.let { addr ->
                        Text(
                            text = addr,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = {
                        scope.launch {
                            if (matchingFavorite != null) {
                                appGraph.favoriteRepository.delete(matchingFavorite.id)
                            } else {
                                appGraph.favoriteRepository.saveQuickSlot(
                                    type = FavoritePlaceType.CUSTOM,
                                    label = destination.name,
                                    dest = destination,
                                )
                                // Google 地點只存 placeId，地名留在記憶體顯示
                                appGraph.placeNames.remember(destination)
                            }
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (matchingFavorite != null) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (matchingFavorite != null) "取消收藏" else "加入常用地點",
                        tint = if (matchingFavorite != null) RacingColors.RacingRed else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val displayedPlaces = listOf(destination) + waypoints
            if (displayedPlaces.any { it.placeId != null } || routeOptions.isNotEmpty()) {
                GoogleMapsAttribution(displayedPlaces.flatMap { it.attributions }.distinct())
            }

            // 1.5 M2.1-T3：機車模式與避開國道可視化確認列
            val avoidHighwaysActive = selectedOption?.avoidHighwaysApplied ?: excludeHighway
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = RacingColors.TitaniumElevated,
                    shape = RacingButtonShape,
                    border = BorderStroke(1.dp, RacingColors.ElectricCyan),
                ) {
                    Text(
                        text = "🏍️ 機車路線（TWO_WHEELER）",
                        color = RacingColors.ElectricCyan,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                val badge = resolveHighwayBadge(
                    isLoading = isLoading,
                    selectedOption = selectedOption,
                    avoidHighwaysActive = avoidHighwaysActive,
                )
                if (badge != null) Surface(
                    color = Color(badge.colorArgb),
                    shape = RacingButtonShape,
                ) {
                    Text(
                        text = badge.text,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            // 1.8 M3-T3：精簡中途停靠點管理區（最多 5 個，支援新增、上下調序、刪除）
            WaypointsEditorSection(
                waypoints = waypoints,
                onAddClick = { showWaypointPicker = true },
                onMoveUp = { idx ->
                    if (idx > 0) {
                        val copy = waypoints.toMutableList()
                        val item = copy.removeAt(idx)
                        copy.add(idx - 1, item)
                        waypoints = copy
                    }
                },
                onMoveDown = { idx ->
                    if (idx < waypoints.lastIndex) {
                        val copy = waypoints.toMutableList()
                        val item = copy.removeAt(idx)
                        copy.add(idx + 1, item)
                        waypoints = copy
                    }
                },
                onRemove = { idx ->
                    waypoints = waypoints.filterIndexed { i, _ -> i != idx }
                },
            )

            // 2. 地圖路線預覽區（約 38% 高度；未設 API Key 時降級提示卡，不建 MapView）
            if (appGraph.isApiKeyConfigured) {
                PreviewMapBox(
                    appGraph = appGraph,
                    destination = destination,
                    waypoints = waypoints,
                    selectedOption = selectedOption,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(minOf(if (waypoints.isEmpty()) 220.dp else 185.dp, mapMaxHeight))
                        .clip(RacingCardShape)
                        .border(1.dp, RacingColors.BorderCyanGlow, RacingCardShape),
                )
            } else {
                RacingCarbonCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "尚未設定 MAPS_API_KEY，設定後可顯示機車路線地圖折線預覽",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 3. 強制合規警語（Google TWO_WHEELER 測試版）
            RacingCarbonCard(
                borderColor = RacingColors.WarningYellow,
                background = SolidColor(RacingColors.DarkAmberCard),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = RacingColors.WarningYellow,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = RoutesApiClient.TWO_WHEELER_BETA_WARNING,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFFE0B2),
                    )
                }
            }

            // 4. 路線選項區（最多 3 條 TWO_WHEELER）
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(modifier = Modifier.height(10.dp))
                                Text("正在取得真實定位並規劃機車路線...", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    errorMessage != null -> {
                        RacingCarbonCard(
                            borderColor = RacingColors.ErrorTextBright.copy(alpha = 0.6f),
                            background = SolidColor(RacingColors.DarkErrorCard),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = errorMessage!!,
                                    color = RacingColors.ErrorTextBright,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!hasLocationPermission && !appGraph.hasLocationPermission()) {
                                        Button(onClick = onRequestLocationPermission) {
                                            Text("授予定位權限")
                                        }
                                    }
                                    OutlinedButton(onClick = { retryNonce++ }) {
                                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("重新規劃")
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        routeOptions.forEachIndexed { idx, opt ->
                            val isSelected = idx == selectedIdx
                            val mins = max(1, (opt.durationSec + 30) / 60)
                            val titleLabel = opt.label?.takeIf { it.isNotBlank() && it != "DEFAULT_ROUTE" }
                                ?: if (idx == 0) "建議機車路線" else "替代路線 ${idx + 1}"

                            Surface(
                                shape = RacingCardShape,
                                border = BorderStroke(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) RacingColors.ElectricCyan else RacingColors.BorderSubtle,
                                ),
                                color = if (isSelected) {
                                    Color(0xFF0F2530)
                                } else {
                                    RacingColors.TitaniumSurface
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedIdx = idx },
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = titleLabel,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            Text(
                                                text = routeViaLabel(opt.description),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = formatDistanceLabel(opt.distanceM),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "$mins 分鐘",
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Black,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        )
                                    }

                                    if (opt.highwayHints.isNotEmpty()) {
                                        Surface(
                                            color = RacingColors.DarkErrorCard,
                                            shape = RacingButtonShape,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = "⚠ 偵測到含「${opt.highwayHints.joinToString("、")}」，白牌機車出發前請確認路段" +
                                                    "（文字檢查範圍：國道與快速道路，僅供提醒）",
                                                color = RacingColors.ErrorTextBright,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. 底部大按鈕（56 dp，必帶 isStartingNav 防連點鎖）
        val onStartNavigationClick: () -> Unit = startNav@{
            if (isStartingNav) return@startNav
            val chosen = selectedOption ?: return@startNav
            if (!hasLocationPermission && !appGraph.hasLocationPermission()) {
                onRequestLocationPermission()
                errorMessage = "請先授予定位權限，再開始機車導航"
                return@startNav
            }
            // m6：於 scope.launch 前同步上鎖，杜絕同幀雙擊
            isStartingNav = true
            errorMessage = null
            scope.launch {
                try {
                    val initState = appGraph.navigationEngine.initialize(activity)
                    if (initState is EngineState.Failed) {
                        errorMessage = "導航引擎初始化失敗 [${initState.reason}]：${initState.detail}"
                        return@launch
                    }
                    val res = appGraph.startNavigationTrip(
                        dest = destination,
                        option = chosen,
                        initiator = TripInitiator.PHONE,
                        waypoints = waypoints,
                    )
                    res.fold(
                        onSuccess = { onNavigationStarted() },
                        onFailure = { err ->
                            errorMessage = "啟動機車導航失敗：${err.message}"
                        },
                    )
                } finally {
                    isStartingNav = false
                }
            }
        }
        RacingPrimaryButton(
            onClick = onStartNavigationClick,
            enabled = !isStartingNav && selectedOption != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            if (isStartingNav) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = RacingColors.OnCyan,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("啟動導航中...", fontWeight = FontWeight.Bold)
            } else {
                Icon(Icons.Default.Navigation, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (waypoints.isEmpty()) "開始機車導航" else "開始機車導航（含 ${waypoints.size} 停靠點）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }

    if (showWaypointPicker) {
        PlacePickerDialog(
            appGraph = appGraph,
            title = "新增中途停靠點（${waypoints.size}/${RouteOption.MAX_INTERMEDIATE_WAYPOINTS}）",
            onDismiss = { showWaypointPicker = false },
            onPlaceSelected = { picked ->
                if (waypoints.size < RouteOption.MAX_INTERMEDIATE_WAYPOINTS) {
                    waypoints = waypoints + picked
                }
                showWaypointPicker = false
            },
        )
    }
}

@Composable
private fun WaypointsEditorSection(
    waypoints: List<Destination>,
    onAddClick: () -> Unit,
    onMoveUp: (Int) -> Unit,
    onMoveDown: (Int) -> Unit,
    onRemove: (Int) -> Unit,
) {
    val maxStops = RouteOption.MAX_INTERMEDIATE_WAYPOINTS
    val canAddMore = waypoints.size < maxStops
    if (waypoints.isEmpty()) {
        OutlinedButton(
            onClick = onAddClick,
            modifier = Modifier.fillMaxWidth(),
            shape = RacingButtonShape,
            border = BorderStroke(1.dp, RacingColors.NeonPurple),
        ) {
            Icon(Icons.Default.AddLocationAlt, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("＋ 新增停靠點（最多 $maxStops 個）", style = MaterialTheme.typography.labelLarge)
        }
        return
    }

    RacingCarbonCard(
        borderColor = RacingColors.NeonPurple.copy(alpha = 0.6f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            waypoints.forEachIndexed { idx, stop ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = RacingColors.NeonPurple,
                        shape = RoundedCornerShape(999.dp),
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
                        onClick = { onMoveUp(idx) },
                        enabled = idx > 0,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "上移停靠點", modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = { onMoveDown(idx) },
                        enabled = idx < waypoints.lastIndex,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "下移停靠點", modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = { onRemove(idx) },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "移除停靠點", modifier = Modifier.size(16.dp))
                    }
                }
            }
            OutlinedButton(
                onClick = onAddClick,
                enabled = canAddMore,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Default.AddLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (canAddMore) {
                        "＋ 新增停靠點（目前 ${waypoints.size}/$maxStops）"
                    } else {
                        "最多可新增 $maxStops 個停靠點"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun PreviewMapBox(
    appGraph: AppGraph,
    destination: Destination,
    waypoints: List<Destination>,
    selectedOption: RouteOption?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember(appGraph) {
        appGraph.mapSurfaceFactory.createPhoneMapController(context).apply {
            setNavigationUiEnabled(false)
            canvas.setMyLocationEnabled(true)
        }
    }

    DisposableEffect(lifecycleOwner, controller) {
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
            // m5：controller.release() 內部已完整呼叫 detach/onPause/onStop/onDestroy，不重複呼叫
            controller.release()
        }
    }

    LaunchedEffect(controller, selectedOption, destination, waypoints) {
        val pts = selectedOption?.encodedPolyline
            ?.let { PolylineDecoder.decode(it) }
            .orEmpty()
        val wpPoints = waypoints.map { it.point }
        if (pts.isNotEmpty()) {
            controller.canvas.setRoutePolyline(pts, destination.point, wpPoints)
            controller.canvas.fitBounds(pts + wpPoints + destination.point, paddingPx = 88)
        } else {
            controller.canvas.setRoutePolyline(emptyList(), destination.point, wpPoints)
            if (wpPoints.isNotEmpty()) {
                controller.canvas.fitBounds(wpPoints + destination.point, paddingPx = 88)
            } else {
                controller.canvas.moveCamera(destination.point, zoom = 15f)
            }
        }
    }

    Box(modifier = modifier.background(RacingColors.TitaniumElevated)) {
        AndroidView(
            factory = { controller.view },
            modifier = Modifier.fillMaxSize(),
        )
        // 預覽地圖為靜態（已自動框住整條路線）；覆蓋一層攔下觸控，
        // 讓手指在地圖上滑動時捲動的是整頁，而不是地圖本身。
        Box(
            modifier = Modifier
                .matchParentSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent()
                    }
                },
        )
    }
}
