package com.motonav.app.ui.nav

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.motonav.app.core.data.network.PlaceSessionManager
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlace
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.PlaceSuggestion
import com.motonav.app.di.AppGraph
import com.motonav.app.places.SavedPlaceLabel
import com.motonav.app.ui.theme.RacingButtonShape
import com.motonav.app.ui.theme.RacingCarbonCard
import com.motonav.app.ui.theme.RacingColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * M2 F1：目的地即時搜尋（Places API New REST + 400ms Debounce + Session Token）與常用地點（家／公司／自訂）CRUD。
 */
@Composable
fun NavigationSearchScreen(
    appGraph: AppGraph,
    onSelectDestination: (Destination) -> Unit,
    onResumeActiveNavigation: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val favorites by appGraph.favoriteRepository.observeFavorites().collectAsState(initial = emptyList())
    val isTripActive by appGraph.isTripActive.collectAsState()
    val activeDestination by appGraph.activeDestination.collectAsState()
    val vehicleIconPrefs by appGraph.vehicleIconPreferences.collectAsState()

    val sessionManager = remember { PlaceSessionManager() }

    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<PlaceSuggestion>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var isFetchingDetails by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }

    // 設為家／公司槽位的選取模式（若非 null，點選搜尋結果會存入該槽位而非直接預覽）
    var pickingQuickSlot by remember { mutableStateOf<FavoritePlaceType?>(null) }
    var editingFavorite by remember { mutableStateOf<FavoritePlace?>(null) }
    var showAddManualDialog by remember { mutableStateOf(false) }
    var showVehicleIconDialog by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var showClearRecentsDialog by remember { mutableStateOf(false) }
    val placeNames by appGraph.placeNames.names.collectAsState()

    LaunchedEffect(Unit) {
        appGraph.favoriteRepository.purgeLegacyM1Seeds()
    }

    // 400ms Debounce + Session Token 自動完成搜尋（僅用真實定位作為 locationBias）
    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            sessionManager.invalidate()
            suggestions = emptyList()
            searchError = null
            isSearching = false
            return@LaunchedEffect
        }
        if (!PlaceSessionManager.shouldTriggerAutocomplete(trimmed)) {
            suggestions = emptyList()
            searchError = null
            isSearching = false
            return@LaunchedEffect
        }
        delay(PlaceSessionManager.DEBOUNCE_MS)
        isSearching = true
        searchError = null
        val token = sessionManager.currentOrCreateToken()
        val bias = appGraph.realLatestFix.value?.point
        val result = appGraph.placeSearchClient.autocomplete(
            query = trimmed,
            sessionToken = token,
            biasLocation = bias,
        )
        isSearching = false
        result.fold(
            onSuccess = { list ->
                suggestions = list
                if (list.isEmpty()) {
                    searchError = "找不到相符地點，請嘗試其他關鍵字"
                }
            },
            onFailure = { err ->
                suggestions = emptyList()
                searchError = err.message ?: "地點搜尋失敗"
            },
        )
    }

    fun selectSavedPlace(place: FavoritePlace) {
        scope.launch {
            appGraph.resolveSavedPlace(place).fold(
                onSuccess = onSelectDestination,
                onFailure = { statusBanner = it.message ?: "目前無法讀取已儲存地點" },
            )
        }
    }

    val homeSlot = favorites.firstOrNull { it.type == FavoritePlaceType.HOME }
    val workSlot = favorites.firstOrNull { it.type == FavoritePlaceType.WORK }
    val savedList = favorites.filter { it.type != FavoritePlaceType.RECENT }
    val recentList = favorites.filter { it.type == FavoritePlaceType.RECENT }
    val savedPlaceIds = favorites.mapNotNull { it.placeId?.takeIf(String::isNotBlank) }
    LaunchedEffect(savedPlaceIds) {
        // 資料庫只存 placeId；顯示時在記憶體補回地名（家、公司、常用地點、最近搜尋）
        appGraph.placeNames.ensure(savedPlaceIds)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // M2-T4：若車機或手機已有導航進行中，顯示醒目「返回地圖」卡片，共用單一 TripSession 不重啟管線
        if (isTripActive && activeDestination != null) {
            RacingCarbonCard(
                borderColor = RacingColors.ElectricCyan,
                borderWidth = 1.5.dp,
                background = ResumeNavCyanBrush,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onResumeActiveNavigation() },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Navigation,
                            contentDescription = null,
                            tint = RacingColors.ElectricCyan,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "導航進行中：前往 ${activeDestination!!.name}",
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "點擊返回手機即時導航地圖（與車機共用單一行程）",
                                color = RacingColors.TextSecondary,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    Text(
                        text = "返回地圖",
                        color = RacingColors.ElectricCyan,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        // 若正處於「設定家／公司」模式，顯示提示列
        pickingQuickSlot?.let { slot ->
            val slotLabel = if (slot == FavoritePlaceType.HOME) "家" else "公司"
            RacingCarbonCard(
                borderColor = RacingColors.BorderCyanGlow,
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
                        text = "請在下方搜尋並點選要設為「$slotLabel」的地點",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { pickingQuickSlot = null }) {
                        Text("取消")
                    }
                }
            }
        }

        // 搜尋列（Google Places API New REST）＋ 右上角自訂自車圖示快速入口（M3-T4）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    statusBanner = null
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RacingButtonShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = RacingColors.TitaniumElevated,
                    unfocusedContainerColor = RacingColors.TitaniumElevated,
                    focusedBorderColor = RacingColors.ElectricCyan,
                    unfocusedBorderColor = RacingColors.BorderSubtle,
                    cursorColor = RacingColors.ElectricCyan,
                    focusedLeadingIconColor = RacingColors.ElectricCyan,
                ),
                placeholder = {
                    Text(
                        text = if (pickingQuickSlot != null) {
                            "輸入地址或地標設定快速地點..."
                        } else {
                            "搜尋台灣地點、地址或地標..."
                        },
                    )
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    when {
                        isSearching || isFetchingDetails -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        query.isNotEmpty() -> {
                            IconButton(
                                onClick = {
                                    query = ""
                                    sessionManager.invalidate()
                                    suggestions = emptyList()
                                    searchError = null
                                },
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "清除搜尋")
                            }
                        }
                    }
                },
            )
            Surface(
                shape = RacingButtonShape,
                color = RacingColors.TitaniumElevated,
                border = BorderStroke(1.5.dp, RacingColors.ElectricCyan),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .size(54.dp)
                    .clickable { showVehicleIconDialog = true },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    VehicleIconBadgePreview(
                        preferences = vehicleIconPrefs,
                        darkMode = true,
                        size = 40.dp,
                    )
                }
            }
        }

        if (!appGraph.isApiKeyConfigured) {
            Text(
                text = "未設定 MAPS_API_KEY：線上地點搜尋暫停，您仍可直接使用下方常用地點或手動輸入座標。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        statusBanner?.let { banner ->
            RacingCarbonCard(
                borderColor = RacingColors.BorderCyanGlow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = banner,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        searchError?.let { err ->
            RacingCarbonCard(
                borderColor = RacingColors.ErrorTextBright.copy(alpha = 0.6f),
                background = SolidColor(RacingColors.DarkErrorCard),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = RacingColors.ErrorTextBright,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        // Places 搜尋建議清單
        if (suggestions.isNotEmpty()) {
            RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    GoogleMapsAttribution()
                    suggestions.forEachIndexed { idx, item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isFetchingDetails) {
                                    scope.launch {
                                        isFetchingDetails = true
                                        searchError = null
                                        // M2-T3 / m1：選取候選立即消耗並輪替 Session Token，景點名稱直接沿用建議清單 mainText
                                        val token = sessionManager.consumeTokenForDetails()
                                        val res = appGraph.placeSearchClient.fetchDetails(
                                            placeId = item.placeId,
                                            sessionToken = token,
                                            preferredName = item.primaryText,
                                        )
                                        isFetchingDetails = false
                                        res.fold(
                                            onSuccess = { dest ->
                                                val targetSlot = pickingQuickSlot
                                                if (targetSlot != null) {
                                                    val label = if (targetSlot == FavoritePlaceType.HOME) "家" else "公司"
                                                    // 永久資料只存「家」「公司」；Google 地名只放在記憶體顯示
                                                    appGraph.favoriteRepository.saveQuickSlot(
                                                        type = targetSlot,
                                                        label = label,
                                                        dest = dest,
                                                    )
                                                    appGraph.placeNames.remember(dest)
                                                    pickingQuickSlot = null
                                                    query = ""
                                                    suggestions = emptyList()
                                                    statusBanner = "已更新「$label」為 ${dest.name}"
                                                } else {
                                                    appGraph.favoriteRepository.recordRecent(dest)
                                                    appGraph.placeNames.remember(dest)
                                                    query = ""
                                                    suggestions = emptyList()
                                                    onSelectDestination(dest)
                                                }
                                            },
                                            onFailure = { err ->
                                                searchError = err.message ?: "讀取地點座標失敗"
                                            },
                                        )
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Place,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.primaryText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.secondaryText.isNotBlank()) {
                                    Text(
                                        text = item.secondaryText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            item.distanceMeters?.let { distM ->
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = formatDistanceLabel(distM),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        if (idx < suggestions.lastIndex) {
                            HorizontalDivider()
                        }
                    }
                }
            }
        }

        // 快速出發：家 / 公司
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            QuickSlotCard(
                title = "家",
                place = homeSlot,
                resolved = homeSlot?.placeId?.let { placeNames[it] },
                icon = Icons.Default.Home,
                modifier = Modifier.weight(1f),
                onNavigate = { fav ->
                    selectSavedPlace(fav)
                },
                onEditSlot = { pickingQuickSlot = FavoritePlaceType.HOME },
            )
            QuickSlotCard(
                title = "公司",
                place = workSlot,
                resolved = workSlot?.placeId?.let { placeNames[it] },
                icon = Icons.Default.Work,
                modifier = Modifier.weight(1f),
                onNavigate = { fav ->
                    selectSavedPlace(fav)
                },
                onEditSlot = { pickingQuickSlot = FavoritePlaceType.WORK },
            )
        }

        // 常用地點清單（手機快速出發）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = "常用地點（手機快速出發）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "點選即進入機車路線預覽",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { showAddManualDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("新增")
            }
        }

        if (savedList.isEmpty()) {
            RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "尚無常用地點，可透過上方搜尋加入收藏或點擊「新增」建立。",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    savedList.forEachIndexed { idx, fav ->
                        val favResolved = fav.placeId?.let { placeNames[it] }
                        val favTitle = SavedPlaceLabel.title(fav, favResolved)
                        FavoritePlaceRow(
                            place = fav,
                            title = favTitle,
                            subtitle = SavedPlaceLabel.subtitle(fav, favResolved),
                            onClick = {
                                selectSavedPlace(fav)
                            },
                            onEdit = { editingFavorite = fav },
                            onDelete = {
                                scope.launch {
                                    appGraph.favoriteRepository.delete(fav.id)
                                    statusBanner = "已刪除「$favTitle」"
                                }
                            },
                        )
                        if (idx < savedList.lastIndex) {
                            HorizontalDivider()
                        }
                    }
                }
            }
        }

        // 最近搜尋紀錄
        if (recentList.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "最近搜尋",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { showClearRecentsDialog = true },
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
            RacingCarbonCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    recentList.forEachIndexed { idx, recent ->
                        val resolved = recent.placeId?.let { placeNames[it] }
                        val recentTitle = SavedPlaceLabel.title(recent, resolved)
                        val recentSubtitle = SavedPlaceLabel.subtitle(recent, resolved)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectSavedPlace(recent)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = recentTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                recentSubtitle?.let { addr ->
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
                                        appGraph.favoriteRepository.saveQuickSlot(
                                            type = FavoritePlaceType.CUSTOM,
                                            place = recent,
                                        )
                                        statusBanner = "已加入常用地點：「$recentTitle」"
                                    }
                                },
                            ) {
                                Icon(Icons.Default.Star, contentDescription = "加入常用")
                            }
                            IconButton(
                                onClick = {
                                    scope.launch { appGraph.favoriteRepository.delete(recent.id) }
                                },
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "刪除紀錄")
                            }
                        }
                        if (idx < recentList.lastIndex) {
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    if (showClearRecentsDialog) {
        AlertDialog(
            onDismissRequest = { showClearRecentsDialog = false },
            title = { Text("清除全部最近搜尋？") },
            text = { Text("將刪除 ${recentList.size} 筆最近搜尋紀錄，無法復原。家、公司與常用地點不受影響。") },
            confirmButton = {
                OutlinedButton(
                    border = BorderStroke(1.dp, RacingColors.ErrorTextBright),
                    onClick = {
                        showClearRecentsDialog = false
                        scope.launch {
                            val removed = appGraph.favoriteRepository.clearRecents()
                            statusBanner = "已清除 $removed 筆最近搜尋"
                        }
                    },
                ) {
                    Text("清除", color = RacingColors.ErrorTextBright, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearRecentsDialog = false }) { Text("取消") }
            },
        )
    }

    // 編輯既有常用地點 Dialog
    editingFavorite?.let { target ->
        FavoriteEditDialog(
            initial = target,
            onDismiss = { editingFavorite = null },
            onSave = { updatedType, label, address, lat, lng ->
                scope.launch {
                    if (updatedType == FavoritePlaceType.HOME || updatedType == FavoritePlaceType.WORK) {
                        if (target.type != updatedType) {
                            appGraph.favoriteRepository.delete(target.id)
                        }
                        appGraph.favoriteRepository.saveQuickSlot(
                            type = updatedType,
                            place = target.copy(
                                label = label,
                                lat = lat,
                                lng = lng,
                                address = address.takeIf { it.isNotBlank() },
                                labelFromUser = true,
                            ),
                        )
                    } else {
                        appGraph.favoriteRepository.upsert(
                            target.copy(
                                type = updatedType,
                                label = label,
                                labelFromUser = true,
                                address = address.takeIf { it.isNotBlank() },
                                lat = lat,
                                lng = lng,
                                lastUsedAt = System.currentTimeMillis(),
                            ),
                        )
                    }
                    editingFavorite = null
                    statusBanner = "已儲存「$label」"
                }
            },
        )
    }

    // 手動新增常用地點 Dialog（支援離線使用）
    if (showAddManualDialog) {
        FavoriteEditDialog(
            initial = null,
            onDismiss = { showAddManualDialog = false },
            onSave = { type, label, address, lat, lng ->
                scope.launch {
                    appGraph.favoriteRepository.saveQuickSlot(
                        type = type,
                        label = label,
                        dest = Destination(
                            name = label,
                            point = GeoPoint(lat, lng),
                            address = address.takeIf { it.isNotBlank() },
                        ),
                    )
                    showAddManualDialog = false
                    statusBanner = "已新增常用地點：「$label」"
                }
            },
        )
    }

    if (showVehicleIconDialog) {
        VehicleIconPickerDialog(
            current = vehicleIconPrefs,
            onSelect = { updated ->
                appGraph.setVehicleIconPreferences(updated)
                statusBanner = "地圖自車圖示已更新為「${updated.summaryLabel()}」"
            },
            onDismiss = { showVehicleIconDialog = false },
        )
    }
}

@Composable
private fun QuickSlotCard(
    title: String,
    place: FavoritePlace?,
    resolved: Destination?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onNavigate: (FavoritePlace) -> Unit,
    onEditSlot: () -> Unit,
) {
    RacingCarbonCard(
        modifier = modifier.clickable {
            if (place != null) onNavigate(place) else onEditSlot()
        },
        borderColor = if (place != null) RacingColors.BorderCyanGlow else RacingColors.BorderSubtle,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = title, fontWeight = FontWeight.Bold)
                }
                IconButton(
                    onClick = onEditSlot,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "變更$title",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = place?.let { SavedPlaceLabel.title(it, resolved) } ?: "尚未設定，點此搜尋",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            place?.let { SavedPlaceLabel.subtitle(it, resolved) }?.let { addr ->
                Text(
                    text = addr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FavoritePlaceRow(
    place: FavoritePlace,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val (badgeIcon, badgeLabel) = when (place.type) {
        FavoritePlaceType.HOME -> Icons.Default.Home to "家"
        FavoritePlaceType.WORK -> Icons.Default.Work to "公司"
        FavoritePlaceType.CUSTOM -> Icons.Default.Star to "自訂"
        FavoritePlaceType.RECENT -> Icons.Default.History to "最近"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = badgeIcon,
            contentDescription = badgeLabel,
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            subtitle?.let { addr ->
                Text(
                    text = addr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onEdit) {
            Icon(Icons.Default.Edit, contentDescription = "編輯常用地點")
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Default.Delete, contentDescription = "刪除常用地點")
        }
    }
}

@Composable
private fun FavoriteEditDialog(
    initial: FavoritePlace?,
    onDismiss: () -> Unit,
    onSave: (type: FavoritePlaceType, label: String, address: String, lat: Double, lng: Double) -> Unit,
) {
    var selectedType by remember { mutableStateOf(initial?.type ?: FavoritePlaceType.CUSTOM) }
    var label by remember { mutableStateOf(initial?.label.orEmpty()) }
    var address by remember { mutableStateOf(initial?.address.orEmpty()) }
    var latText by remember { mutableStateOf(initial?.lat?.toString() ?: DemoLocations.STATION_LAT.toString()) }
    var lngText by remember { mutableStateOf(initial?.lng?.toString() ?: DemoLocations.STATION_LNG.toString()) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新增常用地點" else "編輯常用地點") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        FavoritePlaceType.HOME to "家",
                        FavoritePlaceType.WORK to "公司",
                        FavoritePlaceType.CUSTOM to "自訂",
                    ).forEach { (type, text) ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(text) },
                        )
                    }
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("名稱") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (initial?.placeId != null) {
                    Text("選取時向 Google Maps 重新讀取地點座標。")
                } else {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        label = { Text("地址（選填）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = latText,
                            onValueChange = { latText = it },
                            label = { Text("緯度") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = lngText,
                            onValueChange = { lngText = it },
                            label = { Text("經度") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                validationError?.let {
                    Text(text = it, color = RacingColors.ErrorTextBright, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanLabel = label.trim()
                    val lat = latText.trim().toDoubleOrNull()
                    val lng = lngText.trim().toDoubleOrNull()
                    when {
                        cleanLabel.isEmpty() -> validationError = "請輸入地點名稱"
                        initial?.placeId != null -> onSave(selectedType, cleanLabel, "", 0.0, 0.0)
                        lat == null || lat !in -90.0..90.0 -> validationError = "緯度格式不正確"
                        lng == null || lng !in -180.0..180.0 -> validationError = "經度格式不正確"
                        else -> onSave(selectedType, cleanLabel, address.trim(), lat, lng)
                    }
                },
            ) {
                Text("儲存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

internal fun formatDistanceLabel(distanceM: Int): String =
    if (distanceM >= 1_000) {
        String.format("%.1f km", distanceM / 1_000.0)
    } else {
        "$distanceM m"
    }

/** 「返回地圖」導航進行中卡：電光青漸層發光底 */
private val ResumeNavCyanBrush = Brush.horizontalGradient(listOf(Color(0xFF0B3A44), Color(0xFF10233A)))
