package com.motonav.app.core.data.network

import com.motonav.app.core.data.db.FavoritePlaceDao
import com.motonav.app.core.data.db.FavoritePlaceEntity
import com.motonav.app.core.data.places.FavoriteRepository
import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.QuotaCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * M2-T3 QA 邊界驗收測試：
 * - PLACES_AUTOCOMPLETE 150/日配額上限攔截、空白查詢不扣額度、HTTP 403/429 友善錯誤
 * - FavoriteRepository.saveQuickSlot 公司 (WORK) 單槽唯一覆寫與空白標籤回退
 */
class M2PlacesAndFavoritesQaBoundaryTest {

    private class FakeDao : FavoritePlaceDao {
        private var nextId = 1L
        private val rows = MutableStateFlow<List<FavoritePlaceEntity>>(emptyList())

        private fun sorted(list: List<FavoritePlaceEntity>) =
            list.sortedWith(compareBy<FavoritePlaceEntity> { it.sortOrder }.thenByDescending { it.lastUsedAt })

        override fun observeAll(): Flow<List<FavoritePlaceEntity>> = rows.map { sorted(it) }
        override suspend fun getAll(): List<FavoritePlaceEntity> = sorted(rows.value)
        override suspend fun countAll(): Int = rows.value.size
        override suspend fun upsert(place: FavoritePlaceEntity): Long {
            val id = if (place.id == 0L) nextId++ else place.id
            rows.value = rows.value.filterNot { it.id == id } + place.copy(id = id)
            return id
        }
        override suspend fun insertAll(places: List<FavoritePlaceEntity>) = places.forEach { upsert(it) }
        override suspend fun markUsed(id: Long, timestampMs: Long) {
            rows.value = rows.value.map { if (it.id == id) it.copy(lastUsedAt = timestampMs) else it }
        }
        override suspend fun deleteById(id: Long) {
            rows.value = rows.value.filterNot { it.id == id }
        }
    }

    @Test
    fun autocomplete_blankQuerySkipsQuota_andDailyLimit150DeniesWithoutNetworkCall() = runTest {
        var httpCalls = 0
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                httpCalls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"suggestions":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val clock = Clock.fixed(Instant.parse("2026-12-03T04:00:00Z"), ZoneId.of("Asia/Taipei"))
        val guard = QuotaGuard(InMemoryQuotaPersistence(), clock = clock)
        val client = PlacesApiClient(
            context = null,
            apiKey = "test-key",
            isApiKeyConfigured = true,
            quotaGuard = guard,
            httpClient = fakeClient,
            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { "AABB" },
        )

        // 空白查詢不應消耗額度也不發網路請求
        val blankRes = client.autocomplete("   ", "tok-0", null)
        assertTrue(blankRes.isSuccess)
        assertTrue(blankRes.getOrThrow().isEmpty())
        assertEquals(0, httpCalls)
        assertEquals(0, guard.snapshot().counts[QuotaCategory.PLACES_AUTOCOMPLETE])

        // 消耗至每日上限 150 次
        repeat(QuotaCategory.PLACES_AUTOCOMPLETE.dailyLimit) { idx ->
            assertTrue(client.autocomplete("${DemoLocations.TOWN}$idx", "tok-1", null).isSuccess)
        }
        assertEquals(150, httpCalls)

        // 第 151 次必須由 QuotaGuard 攔截且不得發送 HTTP 請求
        val denied = client.autocomplete("${DemoLocations.TOWN}超額", "tok-1", null)
        assertTrue(denied.isFailure)
        assertTrue(denied.exceptionOrNull() is QuotaDeniedException)
        assertEquals("配額攔截後不應發起額外 HTTP 請求", 150, httpCalls)
    }

    @Test
    fun placesApiClient_maps403And429ToFriendlyTraditionalChineseMessages() = runTest {
        var statusCode = 403
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(statusCode)
                    .message("ERR")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val guard = QuotaGuard(InMemoryQuotaPersistence())
        val client = PlacesApiClient(
            context = null,
            apiKey = "test-key",
            isApiKeyConfigured = true,
            quotaGuard = guard,
            httpClient = fakeClient,
            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { "AABB" },
        )

        val err403 = client.autocomplete(DemoLocations.TOWN, "tok-403", null)
        assertTrue(err403.isFailure)
        assertTrue(err403.exceptionOrNull()!!.message!!.contains("Places API (New)"))

        statusCode = 429
        val err429 = client.fetchDetails("ChIJ_test", "tok-429")
        assertTrue(err429.isFailure)
        assertTrue(err429.exceptionOrNull()!!.message!!.contains("頻繁"))
    }

    @Test
    fun favoriteRepository_saveQuickSlotWorkOverwrite_andBlankLabelFallbackToDestName() = runTest {
        val repo = FavoriteRepository(FakeDao())

        val work1 = Destination("${DemoLocations.TOWN}科", GeoPoint(24.7145, 120.9035), placeId = "w1", address = "科研路")
        val work2 = Destination("新竹科學園區", GeoPoint(24.7810, 121.0060), placeId = "w2", address = "力行路")

        val firstWorkId = repo.saveQuickSlot(FavoritePlaceType.WORK, "公司", work1)
        val secondWorkId = repo.saveQuickSlot(FavoritePlaceType.WORK, "   ", work2)

        assertEquals("WORK 覆寫必須沿用既有 id 維持唯一", firstWorkId, secondWorkId)
        val all = repo.observeFavorites().first()
        assertEquals(1, all.count { it.type == FavoritePlaceType.WORK })
        val work = all.first { it.type == FavoritePlaceType.WORK }
        assertEquals(1, work.sortOrder)
        assertEquals("Google 地點的公司槽位只存預設名稱「公司」", "公司", work.label)
        assertEquals("w2", work.placeId)
    }
}
