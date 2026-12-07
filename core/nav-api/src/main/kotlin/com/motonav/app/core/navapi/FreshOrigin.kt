package com.motonav.app.core.navapi

import com.motonav.app.core.model.GeoFix

/**
 * NB1：導航算路起點解析器。
 *
 * 規則：
 * 1. 只接受「真實」定位（呼叫端不得傳入模擬演練座標）；
 * 2. 傳入的快取定位若不超過 [MAX_AGE_MS]（30 秒）才視為新鮮，可直接使用；
 * 3. 否則呼叫 [LocationProvider.awaitCurrentFix] 取得單次即時定位（無權限時立即回 null，逾時回 null）。
 */
object FreshOrigin {
    const val MAX_AGE_MS: Long = 30_000L
    const val DEFAULT_TIMEOUT_MS: Long = 10_000L

    const val ERROR_NO_FIX: String =
        "無法取得目前位置（未授權定位或 10 秒內未取得 GPS），請移至開闊處確認定位已開啟後重試"

    fun isFresh(fix: GeoFix?, nowMs: Long): Boolean =
        fix != null && (nowMs - fix.timeMs) <= MAX_AGE_MS

    suspend fun resolve(
        cachedRealFix: GeoFix?,
        nowMs: () -> Long,
        provider: LocationProvider,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): GeoFix? {
        if (isFresh(cachedRealFix, nowMs())) return cachedRealFix
        return provider.awaitCurrentFix(timeoutMs)
    }
}
