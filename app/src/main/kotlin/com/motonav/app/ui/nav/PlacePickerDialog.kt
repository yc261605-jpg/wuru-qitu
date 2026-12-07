package com.motonav.app.ui.nav

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.motonav.app.core.data.network.PlaceSessionManager
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.PlaceSuggestion
import com.motonav.app.places.SavedPlaceLabel
import com.motonav.app.di.AppGraph
import com.motonav.app.ui.theme.RacingColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * M3-T3：共用停靠點／地點挑選彈窗（供路線預覽頁與手機即時導航頁共用）。
 * 內建 Google Places API (New) 400ms Debounce + Session Token 搜尋，以及常用地點快選。
 */
@Composable
fun PlacePickerDialog(
    appGraph: AppGraph,
    title: String = "新增中途停靠點",
    onDismiss: () -> Unit,
    onPlaceSelected: (Destination) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val favorites by appGraph.favoriteRepository.observeFavorites().collectAsState(initial = emptyList())
    val placeNames by appGraph.placeNames.names.collectAsState()
    val favoritePlaceIds = favorites.take(10).mapNotNull { it.placeId?.takeIf(String::isNotBlank) }
    LaunchedEffect(favoritePlaceIds) {
        // 資料庫只存 placeId；顯示時在記憶體補回地名
        appGraph.placeNames.ensure(favoritePlaceIds)
    }
    val sessionManager = remember { PlaceSessionManager() }

    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<PlaceSuggestion>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var isFetchingDetails by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            sessionManager.invalidate()
            suggestions = emptyList()
            errorMessage = null
            isSearching = false
            return@LaunchedEffect
        }
        if (!PlaceSessionManager.shouldTriggerAutocomplete(trimmed)) {
            suggestions = emptyList()
            errorMessage = null
            isSearching = false
            return@LaunchedEffect
        }
        delay(PlaceSessionManager.DEBOUNCE_MS)
        isSearching = true
        errorMessage = null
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
                    errorMessage = "找不到相符地點，請嘗試其他關鍵字"
                }
            },
            onFailure = { err ->
                suggestions = emptyList()
                errorMessage = err.message ?: "地點搜尋失敗"
            },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = title, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text("搜尋停靠點地址、加油站或地標...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        when {
                            isSearching || isFetchingDetails -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                            query.isNotEmpty() -> {
                                IconButton(
                                    onClick = {
                                        query = ""
                                        sessionManager.invalidate()
                                        suggestions = emptyList()
                                        errorMessage = null
                                    },
                                ) {
                                    Icon(Icons.Default.Clear, contentDescription = "清除")
                                }
                            }
                        }
                    },
                )

                errorMessage?.let { err ->
                    Text(
                        text = err,
                        color = RacingColors.ErrorTextBright,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (suggestions.isNotEmpty()) {
                        GoogleMapsAttribution()
                        suggestions.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isFetchingDetails) {
                                        scope.launch {
                                            isFetchingDetails = true
                                            errorMessage = null
                                            val token = sessionManager.consumeTokenForDetails()
                                            val res = appGraph.placeSearchClient.fetchDetails(
                                                placeId = item.placeId,
                                                sessionToken = token,
                                                preferredName = item.primaryText,
                                            )
                                            isFetchingDetails = false
                                            res.fold(
                                                onSuccess = { dest ->
                                                    appGraph.favoriteRepository.recordRecent(dest)
                                                    appGraph.placeNames.remember(dest)
                                                    onPlaceSelected(dest)
                                                },
                                                onFailure = { err ->
                                                    errorMessage = err.message ?: "讀取地點座標失敗"
                                                },
                                            )
                                        }
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Place,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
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
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = formatDistanceLabel(distM),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            if (idx < suggestions.lastIndex) HorizontalDivider()
                        }
                    } else if (favorites.isNotEmpty()) {
                        Text(
                            text = "常用與最近地點",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                        favorites.take(10).forEachIndexed { idx, fav ->
                            val favResolved = fav.placeId?.let { placeNames[it] }
                            val icon = when (fav.type) {
                                FavoritePlaceType.HOME -> Icons.Default.Home
                                FavoritePlaceType.WORK -> Icons.Default.Work
                                FavoritePlaceType.CUSTOM -> Icons.Default.Star
                                FavoritePlaceType.RECENT -> Icons.Default.History
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (!isFetchingDetails) scope.launch {
                                            isFetchingDetails = true
                                            errorMessage = null
                                            val result = appGraph.resolveSavedPlace(fav)
                                            isFetchingDetails = false
                                            result.fold(onSuccess = onPlaceSelected, onFailure = {
                                                errorMessage = it.message ?: "目前無法讀取已儲存地點"
                                            })
                                        }
                                    }
                                    .padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = SavedPlaceLabel.title(fav, favResolved),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    SavedPlaceLabel.subtitle(fav, favResolved)?.let { addr ->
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
                            if (idx < favorites.take(10).lastIndex) HorizontalDivider()
                        }
                    } else if (!appGraph.isApiKeyConfigured) {
                        Text(
                            text = "尚未設定 MAPS_API_KEY 且尚無常用地點，請先於導航搜尋頁新增常用地點。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = "請輸入關鍵字搜尋中途停靠點（例如：加油站、超商或景點名稱）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
