package com.motonav.app.core.navapi

import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.PlaceSuggestion

/**
 * Places API (New) 地點搜尋抽象介面（零 Places SDK 相依）。
 */
interface PlaceSearchClient {
    suspend fun autocomplete(
        query: String,
        sessionToken: String,
        biasLocation: GeoPoint? = null,
    ): Result<List<PlaceSuggestion>>

    suspend fun fetchDetails(
        placeId: String,
        sessionToken: String,
        preferredName: String? = null,
    ): Result<Destination>
}
