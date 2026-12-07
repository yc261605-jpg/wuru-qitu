package com.motonav.app.places

import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlace
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.GeoPoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceNameMemoryCacheTest {

    private fun recent(label: String, address: String? = null, lat: Double = 0.0, lng: Double = 0.0, placeId: String? = null) =
        FavoritePlace(type = FavoritePlaceType.RECENT, label = label, address = address, lat = lat, lng = lng, placeId = placeId)

    private val google = recent(SavedPlaceLabel.GENERIC, placeId = "p1")
    private val details = Destination("新竹巨城", GeoPoint(24.8098, 120.9749), placeId = "p1", address = "新竹市東區中央路229號")

    @Test
    fun Google地點以查回的地名顯示並把地址放第二行() {
        assertEquals("新竹巨城", SavedPlaceLabel.title(google, details))
        assertEquals("新竹市東區中央路229號", SavedPlaceLabel.subtitle(google, details))
    }

    @Test
    fun 家公司槽位顯示記憶體地名而手填名稱優先() {
        val home = FavoritePlace(type = FavoritePlaceType.HOME, label = "家", address = null, lat = 0.0, lng = 0.0, placeId = "p1")
        assertEquals("新竹巨城", SavedPlaceLabel.title(home, details))
        assertEquals("新竹市東區中央路229號", SavedPlaceLabel.subtitle(home, details))
        assertEquals("已儲存地點（連線後顯示地名）", SavedPlaceLabel.title(home, null))
        val userNamed = home.copy(label = "我家", labelFromUser = true)
        assertEquals("我家", SavedPlaceLabel.title(userNamed, details))
        val manualHome = FavoritePlace(type = FavoritePlaceType.HOME, label = "家", address = null, lat = 24.8, lng = 120.9)
        assertEquals("家", SavedPlaceLabel.title(manualHome, null))
    }

    @Test
    fun 非Google地點直接用存下的名稱與地址() {
        val place = recent("自訂點", address = "新竹市北區", lat = 24.8, lng = 120.97)
        assertEquals("自訂點", SavedPlaceLabel.title(place, null))
        assertEquals("新竹市北區", SavedPlaceLabel.subtitle(place, null))
    }

    @Test
    fun 舊紀錄依序退回地址座標與離線提示() {
        assertEquals("新竹市東區", SavedPlaceLabel.title(recent(SavedPlaceLabel.GENERIC, address = "新竹市東區"), null))
        assertNull("地址已當標題時第二行不重複", SavedPlaceLabel.subtitle(recent(SavedPlaceLabel.GENERIC, address = "新竹市東區"), null))
        assertEquals("24.80980, 120.97490", SavedPlaceLabel.title(recent(SavedPlaceLabel.GENERIC, lat = 24.8098, lng = 120.9749), null))
        assertEquals("已儲存地點（連線後顯示地名）", SavedPlaceLabel.title(google, null))
        assertEquals(SavedPlaceLabel.GENERIC, SavedPlaceLabel.title(recent(""), null))
    }

    @Test
    fun 同一placeId只查一次且失敗不重試() = runBlocking {
        val calls = mutableListOf<String>()
        val cache = PlaceNameMemoryCache { id ->
            calls += id
            if (id == "bad") Result.failure(IllegalStateException("offline")) else Result.success(details.copy(placeId = id))
        }

        cache.ensure(listOf("p1", "bad"))
        cache.ensure(listOf("p1", "bad", "p2"))

        assertEquals(listOf("p1", "bad", "p2"), calls)
        assertEquals(setOf("p1", "p2"), cache.names.value.keys)
    }

    @Test
    fun 剛選定的地點直接記住不再查詢() = runBlocking {
        val calls = mutableListOf<String>()
        val cache = PlaceNameMemoryCache { id -> calls += id; Result.success(details) }

        cache.remember(details)
        cache.ensure(listOf("p1"))

        assertEquals(emptyList<String>(), calls)
        assertEquals("新竹巨城", cache.names.value["p1"]?.name)
    }
}
