package com.motonav.app.car

import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.core.navapi.CameraMarker
import com.motonav.app.core.navapi.toCameraMarker

/**
 * M2-T2 車機測速標記呈現策略（純 Kotlin，便於單元測試）：
 * - 預設 `showOnlyApproachingCameraOnCar == true`：
 *   平常無接近測速時回傳空清單且不觸發 Room 查詢；進入 500 m 僅畫該 1 支標記；
 *   `OVERSPEED_ONLY` 未超速時不顯示；通過後同步清除為空清單。
 */
internal object CarCameraMarkerPolicy {

    data class Resolution(
        val renderKey: String,
        val markers: List<CameraMarker>,
    )

    fun visibleAlertFor(
        activeAlert: ActiveCameraAlert?,
        prefs: SpeedCamAlertPreferences,
    ): ActiveCameraAlert? = activeAlert?.takeIf { alert ->
        prefs.triggerMode == AlertTriggerMode.ALWAYS_ON_APPROACH || alert.isOverspeed
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun resolveMarkers(
        prefs: SpeedCamAlertPreferences,
        activeAlert: ActiveCameraAlert?,
        center: GeoPoint? = null,
        excludeHighway: Boolean = false,
        lastRenderKey: String?,
        queryNearby: suspend (GeoPoint, Boolean) -> List<SpeedCamera> = { _, _ -> emptyList() },
    ): Resolution? {
        val visibleAlert = visibleAlertFor(activeAlert, prefs)

        return resolveSingle(visibleAlert, lastRenderKey)
    }

    private fun resolveSingle(visibleAlert: ActiveCameraAlert?, lastRenderKey: String?): Resolution? {
        val marker = visibleAlert?.toCameraMarker()
        val markers = listOfNotNull(marker)
        val renderKey = marker?.let { "single:$it" } ?: "single:none"
        return if (lastRenderKey == renderKey) null else Resolution(renderKey, markers)
    }

}
