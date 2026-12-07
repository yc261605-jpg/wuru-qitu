package com.motonav.app.places

import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * Google 地點名稱的「僅記憶體」對照表（placeId → 地名／地址）。
 *
 * 依 Google Maps Platform 條款，資料庫只保存 placeId，不落地保存 Google 回傳的地名、地址；
 * 因此最近搜尋列在顯示時才以 placeId 補回地名。這裡的內容只存在 App 執行期間，關閉即清空。
 * 同一 placeId 一次執行期間最多查詢一次，失敗也不重試，避免重複耗用 Place Details 配額。
 */
class PlaceNameMemoryCache(
    private val fetch: suspend (placeId: String) -> Result<Destination>,
) {
    private val _names = MutableStateFlow<Map<String, Destination>>(emptyMap())
    val names: StateFlow<Map<String, Destination>> = _names.asStateFlow()
    private val attempted = mutableSetOf<String>()

    /** 使用者剛選定的地點：直接記住，不必再查一次。 */
    fun remember(dest: Destination) {
        val id = dest.placeId?.takeIf { it.isNotBlank() } ?: return
        synchronized(attempted) { attempted += id }
        _names.update { it + (id to dest) }
    }

    /** 補查尚未知道名稱的 placeId；每個 id 每次執行只查一次。 */
    suspend fun ensure(placeIds: Collection<String>) {
        val todo = synchronized(attempted) {
            placeIds.filter { it.isNotBlank() && it !in attempted }.also { attempted += it }
        }
        for (id in todo) {
            fetch(id).onSuccess { dest -> _names.update { it + (id to dest) } }
        }
    }

    fun clear() {
        synchronized(attempted) { attempted.clear() }
        _names.value = emptyMap()
    }
}

/** 最近搜尋／已存地點的顯示文字：地名優先，其次地址、座標，最後才是通用名稱。 */
object SavedPlaceLabel {
    const val GENERIC = "已儲存地點"

    /** Google 地點在資料庫中只存這些預設名稱；顯示時改用記憶體中的地名。 */
    private val DEFAULT_LABELS = setOf(GENERIC, "家", "公司")

    private fun storedLabel(place: FavoritePlace): String? {
        val label = place.label.trim().takeIf { it.isNotBlank() && it != GENERIC } ?: return null
        val isDefaultForGoogle = !place.placeId.isNullOrBlank() && !place.labelFromUser && label in DEFAULT_LABELS
        return label.takeUnless { isDefaultForGoogle }
    }

    fun title(place: FavoritePlace, resolved: Destination?): String =
        storedLabel(place)
            ?: resolved?.name?.takeIf { it.isNotBlank() }
            ?: resolved?.address?.takeIf { it.isNotBlank() }
            ?: place.address?.takeIf { it.isNotBlank() }
            ?: coordinates(place.lat, place.lng)
            ?: resolved?.let { coordinates(it.point.lat, it.point.lng) }
            ?: if (place.placeId.isNullOrBlank()) GENERIC else "$GENERIC（連線後顯示地名）"

    /** 第二行：有地址才顯示，且不與第一行重複。 */
    fun subtitle(place: FavoritePlace, resolved: Destination?): String? {
        val address = place.address?.takeIf { it.isNotBlank() } ?: resolved?.address?.takeIf { it.isNotBlank() }
        return address?.takeIf { it != title(place, resolved) }
    }

    private fun coordinates(lat: Double, lng: Double): String? =
        if (lat == 0.0 && lng == 0.0) null else String.format(Locale.US, "%.5f, %.5f", lat, lng)
}
