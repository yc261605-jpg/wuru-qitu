package com.motonav.app.core.data.places

import com.motonav.app.core.data.db.FavoritePlaceDao
import com.motonav.app.core.data.db.FavoritePlaceEntity
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlace
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class FavoriteRepository(
    private val dao: FavoritePlaceDao,
) {
    fun observeFavorites(): Flow<List<FavoritePlace>> =
        dao.observeAll().map { rows -> rows.map { it.toModel() } }

    suspend fun getAll(): List<FavoritePlace> = withContext(Dispatchers.IO) {
        dao.getAll().map { it.toModel() }
    }

    /**
     * M2.1-T1：不再自動塞入 M1 測試假種子；啟動時一次性精準清除既有資料庫中殘留的 3 筆 M1 假資料，
     * 絕不誤刪使用者透過 Places 搜尋或手動新增的真實收藏（零 Room Schema 變動）。
     */
    suspend fun purgeLegacyM1Seeds(): Int = withContext(Dispatchers.IO) {
        val all = dao.getAll()
        var deletedCount = 0
        for (row in all) {
            if (isLegacyM1Seed(row)) {
                dao.deleteById(row.id)
                deletedCount++
            }
        }
        deletedCount
    }

    private fun isLegacyM1Seed(row: FavoritePlaceEntity): Boolean {
        if (row.placeId != null) return false
        if (row.label.contains("M1 固定驗證點")) return true
        if (row.label.contains("（測試路線）")) return true
        return row.label == DemoLocations.LEGACY_SEED_LABEL &&
            row.address == DemoLocations.LEGACY_SEED_ADDRESS &&
            kotlin.math.abs(row.lat - DemoLocations.LEGACY_SEED_LAT) < 1e-4 &&
            kotlin.math.abs(row.lng - DemoLocations.LEGACY_SEED_LNG) < 1e-4
    }

    suspend fun upsert(place: FavoritePlace): Long = withContext(Dispatchers.IO) {
        dao.upsert(FavoritePlaceEntity.fromModel(storable(place)))
    }

    /**
     * M2-T3：新增或覆寫常用地點槽位（零 Room Schema 變動）：
     * - HOME / WORK：自動沿用既有同類型紀錄之 id 與固定 sortOrder（HOME=0, WORK=1），不重複產生多筆
     * - CUSTOM：自動接續現有最大 sortOrder + 1（至少從 2 起算）
     */
    suspend fun saveQuickSlot(
        type: FavoritePlaceType,
        label: String,
        dest: Destination,
        labelFromUser: Boolean = false,
    ): Long = saveQuickSlot(
        type = type,
        place = FavoritePlace(
            type = type,
            label = label.trim().ifBlank { dest.name },
            address = dest.address,
            lat = dest.point.lat,
            lng = dest.point.lng,
            placeId = dest.placeId,
            labelFromUser = labelFromUser,
        ),
    )

    /** 以使用者編輯的資料或既有 placeId 建立自訂／快捷槽位。 */
    suspend fun saveQuickSlot(type: FavoritePlaceType, place: FavoritePlace): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val all = dao.getAll()

        val (existingId, sortOrder) = when (type) {
            FavoritePlaceType.HOME -> {
                val existing = all.firstOrNull { it.type == FavoritePlaceType.HOME.name }
                (existing?.id ?: 0L) to 0
            }
            FavoritePlaceType.WORK -> {
                val existing = all.firstOrNull { it.type == FavoritePlaceType.WORK.name }
                (existing?.id ?: 0L) to 1
            }
            FavoritePlaceType.CUSTOM -> {
                val maxCustomOrder = all
                    .filter { it.type != FavoritePlaceType.RECENT.name }
                    .maxOfOrNull { it.sortOrder } ?: 1
                0L to (maxCustomOrder + 1).coerceAtLeast(2)
            }
            FavoritePlaceType.RECENT -> 0L to RECENT_SORT_ORDER
        }

        upsert(place.copy(id = existingId, type = type, sortOrder = sortOrder, lastUsedAt = now))
    }

    /**
     * M2-T3：紀錄最近搜尋地點（sortOrder = 100 排於家／公司／自訂之後，上限 maxRecent 筆不污染車機首頁）。
     */
    suspend fun recordRecent(
        dest: Destination,
        maxRecent: Int = 5,
    ): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val recents = dao.getAll().filter { it.type == FavoritePlaceType.RECENT.name }
        val existingMatch = recents.firstOrNull { row ->
            (dest.placeId != null && row.placeId == dest.placeId) ||
                (row.placeId == null && dest.placeId == null && row.label == dest.name && kotlin.math.abs(row.lat - dest.point.lat) < 1e-4 && kotlin.math.abs(row.lng - dest.point.lng) < 1e-4)
        }
        val savedId = dao.upsert(
            FavoritePlaceEntity(
                id = existingMatch?.id ?: 0L,
                type = FavoritePlaceType.RECENT.name,
                label = if (dest.placeId == null) dest.name else GENERIC_LABEL,
                address = dest.address.takeIf { dest.placeId == null },
                lat = if (dest.placeId == null) dest.point.lat else 0.0,
                lng = if (dest.placeId == null) dest.point.lng else 0.0,
                placeId = dest.placeId,
                sortOrder = RECENT_SORT_ORDER,
                lastUsedAt = now,
            ),
        )
        val refreshedRecents = dao.getAll()
            .filter { it.type == FavoritePlaceType.RECENT.name }
            .sortedByDescending { it.lastUsedAt }
        if (refreshedRecents.size > maxRecent) {
            refreshedRecents.drop(maxRecent).forEach { extra ->
                dao.deleteById(extra.id)
            }
        }
        savedId
    }

    /** 一鍵清除所有最近搜尋；家、公司與自訂常用地點不受影響。回傳刪除筆數。 */
    suspend fun clearRecents(): Int = withContext(Dispatchers.IO) {
        val recents = dao.getAll().filter { it.type == FavoritePlaceType.RECENT.name }
        recents.forEach { dao.deleteById(it.id) }
        recents.size
    }

    /**
     * Google 地點（有 placeId）落地前的唯一關卡：Google 回傳的名稱、地址、座標一律不寫入資料庫。
     * 名稱只保留「家」「公司」「已儲存地點」等預設名稱，或使用者手動輸入（labelFromUser）的名稱。
     */
    private fun storable(place: FavoritePlace): FavoritePlace {
        if (place.placeId.isNullOrBlank()) return place.copy(labelFromUser = false)
        val default = defaultLabel(place.type)
        val userLabel = place.label.trim().takeIf { place.labelFromUser && it.isNotBlank() && it != GENERIC_LABEL && it != default }
        return place.copy(
            label = userLabel ?: default,
            labelFromUser = userLabel != null,
            address = null,
            lat = 0.0,
            lng = 0.0,
        )
    }

    suspend fun markUsed(id: Long) = withContext(Dispatchers.IO) {
        dao.markUsed(id, System.currentTimeMillis())
    }

    suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
    }

    companion object {
        const val DEFAULT_M1_DEST_LAT = DemoLocations.STATION_LAT
        const val DEFAULT_M1_DEST_LNG = DemoLocations.STATION_LNG
        const val RECENT_SORT_ORDER = 100
        const val GENERIC_LABEL = "已儲存地點"
        const val HOME_LABEL = "家"
        const val WORK_LABEL = "公司"

        /** Google 地點在資料庫中可使用的預設名稱。 */
        fun defaultLabel(type: FavoritePlaceType): String = when (type) {
            FavoritePlaceType.HOME -> HOME_LABEL
            FavoritePlaceType.WORK -> WORK_LABEL
            else -> GENERIC_LABEL
        }

        val DEFAULT_M1_DESTINATION = Destination(
            name = "${DemoLocations.STATION_NAME}（M1 驗證點）",
            point = GeoPoint(DEFAULT_M1_DEST_LAT, DEFAULT_M1_DEST_LNG),
            address = DemoLocations.STATION_ADDRESS,
        )
    }
}
