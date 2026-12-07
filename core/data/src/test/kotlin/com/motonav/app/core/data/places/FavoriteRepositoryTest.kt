package com.motonav.app.core.data.places

import com.motonav.app.core.data.db.FavoritePlaceDao
import com.motonav.app.core.data.db.FavoritePlaceEntity
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.GeoPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M2-T3：FavoriteRepository 常用地點 CRUD 與家／公司單槽覆寫測試（零 Room Schema 變動）。
 */
class FavoriteRepositoryTest {

    private class FakeFavoritePlaceDao : FavoritePlaceDao {
        private var nextId = 1L
        private val rows = MutableStateFlow<List<FavoritePlaceEntity>>(emptyList())

        private fun sorted(list: List<FavoritePlaceEntity>): List<FavoritePlaceEntity> =
            list.sortedWith(compareBy<FavoritePlaceEntity> { it.sortOrder }.thenByDescending { it.lastUsedAt })

        override fun observeAll(): Flow<List<FavoritePlaceEntity>> = rows.map { sorted(it) }

        override suspend fun getAll(): List<FavoritePlaceEntity> = sorted(rows.value)

        override suspend fun countAll(): Int = rows.value.size

        override suspend fun upsert(place: FavoritePlaceEntity): Long {
            val id = if (place.id == 0L) nextId++ else place.id
            val entity = place.copy(id = id)
            val current = rows.value.filterNot { it.id == id } + entity
            rows.value = current
            return id
        }

        override suspend fun insertAll(places: List<FavoritePlaceEntity>) {
            places.forEach { upsert(it) }
        }

        override suspend fun markUsed(id: Long, timestampMs: Long) {
            rows.value = rows.value.map { if (it.id == id) it.copy(lastUsedAt = timestampMs) else it }
        }

        override suspend fun deleteById(id: Long) {
            rows.value = rows.value.filterNot { it.id == id }
        }
    }

    @Test
    fun saveQuickSlot_overwritesSingleHomeAndWorkSlots_andAppendsCustomWithLiveFlowSync() = runTest {
        val dao = FakeFavoritePlaceDao()
        val repo = FavoriteRepository(dao)

        // 1. 首次設定家與公司
        val home1 = Destination("舊家", GeoPoint(24.6800, 120.8800), placeId = "p_home_1", address = "${DemoLocations.CITY}${DemoLocations.DISTRICT}舊址")
        val work1 = Destination("竹科", GeoPoint(24.7800, 121.0000), placeId = "p_work_1", address = "新竹市東區")
        val homeId = repo.saveQuickSlot(FavoritePlaceType.HOME, "家", home1)
        val workId = repo.saveQuickSlot(FavoritePlaceType.WORK, "公司", work1)

        // 2. 再次設定家 -> 必須覆寫原本 HOME 紀錄（同 id、sortOrder=0，不長出第二個家）
        val home2 = Destination("新家", GeoPoint(24.6900, 120.8900), placeId = "p_home_2", address = "${DemoLocations.CITY}${DemoLocations.DISTRICT}新址")
        val overwrittenHomeId = repo.saveQuickSlot(FavoritePlaceType.HOME, "新家", home2)
        assertEquals("HOME 覆寫應沿用既有 id 不重複長出多筆", homeId, overwrittenHomeId)

        // 3. 新增兩筆自訂常用地點 -> 遞增 sortOrder >= 2
        val c1Id = repo.saveQuickSlot(
            FavoritePlaceType.CUSTOM,
            DemoLocations.LEGACY_SHORT_NAME,
            Destination(DemoLocations.LEGACY_SHORT_NAME, GeoPoint(DemoLocations.LEGACY_SEED_LAT, DemoLocations.LEGACY_SEED_LNG), address = DemoLocations.LEGACY_SEED_DISTRICT),
        )
        val c2Id = repo.saveQuickSlot(
            FavoritePlaceType.CUSTOM,
            "新竹巨城",
            Destination("新竹巨城", GeoPoint(24.8098, 120.9749), address = "新竹市東區"),
        )

        val observed = repo.observeFavorites().first()
        assertEquals(4, observed.size)
        assertEquals(1, observed.count { it.type == FavoritePlaceType.HOME })
        assertEquals(1, observed.count { it.type == FavoritePlaceType.WORK })
        assertEquals("家", observed[0].label)
        assertEquals("p_home_2", observed[0].placeId)
        assertEquals(0.0, observed[0].lat, 0.0)
        assertEquals(0.0, observed[0].lng, 0.0)
        assertEquals(null, observed[0].address)
        assertEquals("公司", observed[1].label)
        repo.recordRecent(home2)
        val recent = repo.getAll().single { it.type == FavoritePlaceType.RECENT }
        assertEquals("p_home_2", recent.placeId)
        assertEquals("已儲存地點", recent.label)
        assertEquals(null, recent.address)
        assertEquals(0.0, recent.lat, 0.0)
        assertEquals(0, observed[0].sortOrder)
        assertEquals(workId, observed[1].id)
        assertEquals(1, observed[1].sortOrder)
        assertTrue(observed[2].sortOrder >= 2)
        assertTrue(observed[3].sortOrder > observed[2].sortOrder)

        // 4. 刪除其中一筆自訂地點 -> Flow 即時反映（同步車機）
        repo.delete(c1Id)
        val afterDelete = repo.observeFavorites().first()
        assertEquals(4, afterDelete.size)
        assertTrue(afterDelete.none { it.id == c1Id })
        assertTrue(afterDelete.any { it.id == c2Id })
    }

    @Test
    fun googlePlaces_storeOnlyDefaultOrUserTypedNames() = runTest {
        val dao = FakeFavoritePlaceDao()
        val repo = FavoriteRepository(dao)
        val google = Destination("台北101", GeoPoint(25.0339, 121.5645), placeId = "p_101", address = "台北市信義區")

        repo.saveQuickSlot(FavoritePlaceType.HOME, "家 · 台北101", google)
        repo.saveQuickSlot(FavoritePlaceType.CUSTOM, google.name, google.copy(placeId = "p_101_c"))
        val all = repo.getAll()
        assertEquals("家", all.single { it.type == FavoritePlaceType.HOME }.label)
        val custom = all.single { it.type == FavoritePlaceType.CUSTOM }
        assertEquals("已儲存地點", custom.label)
        assertTrue(all.none { it.label.contains("台北101") || it.address != null || it.lat != 0.0 })

        // 使用者在編輯對話框手動輸入的名稱才會保留，並標示來源
        repo.upsert(custom.copy(label = "週末咖啡", labelFromUser = true))
        val edited = repo.getAll().single { it.id == custom.id }
        assertEquals("週末咖啡", edited.label)
        assertTrue(edited.labelFromUser)

        // 手填預設名稱不算自訂名稱
        repo.upsert(edited.copy(label = "已儲存地點", labelFromUser = true))
        assertTrue(!repo.getAll().single { it.id == custom.id }.labelFromUser)
    }

    @Test
    fun recordRecent_capsMaxItemsAndStaysAfterSavedFavorites() = runTest {
        val repo = FavoriteRepository(FakeFavoritePlaceDao())
        repo.saveQuickSlot(FavoritePlaceType.HOME, "家", Destination("家", GeoPoint(24.68, 120.88)))

        repeat(7) { i ->
            repo.recordRecent(
                Destination("最近地點 $i", GeoPoint(24.68 + i * 0.01, 120.88), placeId = "recent_$i"),
                maxRecent = 5,
            )
        }

        val all = repo.observeFavorites().first()
        val recents = all.filter { it.type == FavoritePlaceType.RECENT }
        assertEquals("最近搜尋應限制上限 5 筆", 5, recents.size)
        assertEquals("家應排在最近搜尋前面，不污染車機前 6 筆常用地點", FavoritePlaceType.HOME, all.first().type)
        assertTrue(recents.all { it.sortOrder == FavoriteRepository.RECENT_SORT_ORDER })
    }

    @Test
    fun clearRecents_removesOnlyRecents_keepsHomeWorkAndCustom() = runTest {
        val repo = FavoriteRepository(FakeFavoritePlaceDao())
        repo.saveQuickSlot(FavoritePlaceType.HOME, "家", Destination("家", GeoPoint(24.68, 120.88)))
        repo.saveQuickSlot(FavoritePlaceType.WORK, "公司", Destination("公司", GeoPoint(24.78, 121.0)))
        repo.saveQuickSlot(FavoritePlaceType.CUSTOM, "新竹巨城", Destination("新竹巨城", GeoPoint(24.8098, 120.9749)))
        repeat(3) { i -> repo.recordRecent(Destination("最近 $i", GeoPoint(24.7 + i * 0.01, 120.9), placeId = "r_$i")) }

        val removed = repo.clearRecents()

        assertEquals(3, removed)
        val left = repo.getAll()
        assertTrue(left.none { it.type == FavoritePlaceType.RECENT })
        assertEquals(
            listOf(FavoritePlaceType.HOME, FavoritePlaceType.WORK, FavoritePlaceType.CUSTOM),
            left.map { it.type },
        )
        assertEquals("沒有最近搜尋時應回傳 0", 0, repo.clearRecents())
    }

    @Test
    fun m21_purgeLegacyM1Seeds_onEmptyDb_staysEmptyWithoutInsertingFakeSeeds() = runTest {
        val dao = FakeFavoritePlaceDao()
        val repo = FavoriteRepository(dao)

        val deleted = repo.purgeLegacyM1Seeds()
        assertEquals(0, deleted)
        assertTrue("全新 DB 不得再寫入任何 M1 假種子", repo.getAll().isEmpty())
    }

    @Test
    fun m21_purgeLegacyM1Seeds_deletesOnly3LegacySeedsAndPreservesUserFavorites() = runTest {
        val dao = FakeFavoritePlaceDao()
        val repo = FavoriteRepository(dao)

        // 預先填入舊版 3 筆 M1 假種子 + 2 筆使用者真實 Places 收藏（其中 1 筆故意與舊示範地點同名但具 placeId）
        dao.insertAll(
            listOf(
                FavoritePlaceEntity(
                    type = FavoritePlaceType.HOME.name,
                    label = "${DemoLocations.STATION_NAME}（M1 固定驗證點）",
                    address = DemoLocations.STATION_ADDRESS,
                    lat = FavoriteRepository.DEFAULT_M1_DEST_LAT,
                    lng = FavoriteRepository.DEFAULT_M1_DEST_LNG,
                    placeId = null,
                    sortOrder = 0,
                    lastUsedAt = 1000L,
                ),
                FavoritePlaceEntity(
                    type = FavoritePlaceType.WORK.name,
                    label = "${DemoLocations.TOWN}科學園區（測試路線）",
                    address = "${DemoLocations.CITY}${DemoLocations.DISTRICT}科研路",
                    lat = 24.7145,
                    lng = 120.9035,
                    placeId = null,
                    sortOrder = 1,
                    lastUsedAt = 900L,
                ),
                FavoritePlaceEntity(
                    type = FavoritePlaceType.CUSTOM.name,
                    label = DemoLocations.LEGACY_SEED_LABEL,
                    address = DemoLocations.LEGACY_SEED_ADDRESS,
                    lat = DemoLocations.LEGACY_SEED_LAT,
                    lng = DemoLocations.LEGACY_SEED_LNG,
                    placeId = null,
                    sortOrder = 2,
                    lastUsedAt = 800L,
                ),
                FavoritePlaceEntity(
                    type = FavoritePlaceType.HOME.name,
                    label = "我的家",
                    address = "新竹市東區光復路二段",
                    lat = 24.7960,
                    lng = 120.9960,
                    placeId = "ChIJ_user_home",
                    sortOrder = 3,
                    lastUsedAt = 2000L,
                ),
                FavoritePlaceEntity(
                    type = FavoritePlaceType.CUSTOM.name,
                    label = DemoLocations.LEGACY_SEED_LABEL,
                    address = DemoLocations.LEGACY_SEED_ADDRESS,
                    lat = DemoLocations.LEGACY_SEED_LAT,
                    lng = DemoLocations.LEGACY_SEED_LNG,
                    placeId = "ChIJ_real_places_demo",
                    sortOrder = 4,
                    lastUsedAt = 1900L,
                ),
            ),
        )

        val deleted = repo.purgeLegacyM1Seeds()
        assertEquals("應精準清除 3 筆 M1 歷史假種子", 3, deleted)

        val remaining = repo.getAll()
        assertEquals("使用者 2 筆真實 Places 收藏應 100% 保留", 2, remaining.size)
        assertTrue(remaining.any { it.placeId == "ChIJ_user_home" && it.label == "我的家" })
        assertTrue(remaining.any { it.placeId == "ChIJ_real_places_demo" })
    }
}
