package com.motonav.app.core.model

enum class FavoritePlaceType {
    HOME,
    WORK,
    CUSTOM,
    RECENT,
}

data class FavoritePlace(
    val id: Long = 0,
    val type: FavoritePlaceType,
    val label: String,
    val address: String?,
    val lat: Double,
    val lng: Double,
    val placeId: String? = null,
    val sortOrder: Int = 0,
    val lastUsedAt: Long = 0L,
    /** 名稱是否由使用者手動輸入；Google 地點（有 placeId）只保留此類名稱或「家」「公司」等預設名稱。 */
    val labelFromUser: Boolean = false,
) {
    fun toDestination(): Destination = Destination(
        name = label,
        point = GeoPoint(lat, lng),
        placeId = placeId,
        address = address,
    )
}

data class DatasetMeta(
    val datasetKey: String,
    val sourceUrl: String,
    val remoteModifiedDate: String?,
    val contentSha256: String,
    val rowCount: Int,
    val parserVersion: Int,
    val importedAt: Long,
    val lastCheckedAt: Long,
)

data class CameraDatabaseStats(
    val totalStoredRows: Int,
    val highwayRows: Int,
    val sectionSpeedRows: Int,
    val redLightComboRows: Int,
    val singleDirectionRows: Int,
    val biAxisRows: Int,
    val allDirectionRows: Int,
    val meta: DatasetMeta?,
)

data class PlaceSuggestion(
    val placeId: String,
    val primaryText: String,
    val secondaryText: String,
    val distanceMeters: Int? = null,
)

enum class QuotaCategory(
    val dailyLimit: Int,
    val displayName: String,
) {
    ROUTES_PREVIEW(60, "Routes 路線預覽"),
    NAV_SET_DESTINATION(30, "Navigation SDK 算路"),
    PLACES_AUTOCOMPLETE(150, "Places 搜尋建議"),
    PLACES_DETAILS(50, "Places 地點詳情"),
    FALLBACK_REROUTE(15, "備案單趟重算"),
}

data class QuotaSnapshot(
    val taipeiDate: String,
    val counts: Map<QuotaCategory, Int>,
    val tripRerouteCount: Int,
    val consecutiveRerouteFailures: Int,
    val lastRerouteAtMs: Long,
)

sealed interface QuotaCheckResult {
    data object Allowed : QuotaCheckResult
    data class Denied(
        val category: QuotaCategory,
        val reason: String,
        val currentCount: Int,
        val limit: Int,
    ) : QuotaCheckResult
}
