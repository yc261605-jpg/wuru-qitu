package com.motonav.app.car

import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.navapi.CarBottomStatusBarState
import com.motonav.app.core.navapi.CarSpeedCamStatus
import com.motonav.app.core.navapi.CarTripStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * v1.4.4：車機底部整合狀態列內容建構器（純函式）。
 * - 時間路程膠囊：僅導航中且尚未抵達時顯示（取代原生 TravelEstimate）
 * - 測速膠囊：待命／巡航／導航三態皆顯示（取代左上 MessageInfo 黑卡與導航中 showAlert），
 *   遵循 OVERSPEED_ONLY；區間進行中若前方另有固定／闖紅燈測速點則優先顯示該點倒數。
 */
internal object CarBottomStatusBarBuilder {

    private const val MAX_SHORT_ADDRESS_CHARS: Int = 12
    private const val SEPARATOR = " · "

    fun build(
        mode: CarMapMode,
        guidance: GuidanceState?,
        arrived: Boolean,
        activeAlert: ActiveCameraAlert?,
        section: ActiveSectionSpeedState?,
        prefs: SpeedCamAlertPreferences,
        darkMode: Boolean,
        timeZone: TimeZone = DEFAULT_TIME_ZONE,
        showCancelButton: Boolean = true,
    ): CarBottomStatusBarState {
        val trip = if (mode == CarMapMode.NAVIGATING && !arrived) {
            guidance?.let { buildTrip(it, timeZone, showCancelButton) }
        } else {
            null
        }
        return CarBottomStatusBarState(
            trip = trip,
            speedCam = buildSpeedCam(activeAlert, section, prefs),
            darkMode = darkMode,
        )
    }

    /**
     * @param showCancelButton v1.5.0：車機不支援 Surface 點擊（Car API < 5）時為 false，隱藏無法觸發的 X 取消鍵。
     */
    fun buildTrip(
        guidance: GuidanceState,
        timeZone: TimeZone = DEFAULT_TIME_ZONE,
        showCancelButton: Boolean = true,
    ): CarTripStatus? {
        if (guidance.phase == GuidanceState.Phase.ARRIVED) return null
        if (guidance.phase == GuidanceState.Phase.REROUTING) {
            return CarTripStatus(primaryText = "重新規劃路線...", secondaryText = "", showCancelButton = showCancelButton)
        }
        val sec = guidance.remainingTimeSec.coerceAtLeast(0)
        val distM = guidance.remainingDistanceM.coerceAtLeast(0)
        val primary = formatRemainingTime(sec, distM)
        val secondary = formatClock(guidance.etaEpochMs, timeZone) + SEPARATOR + formatDistance(distM)
        return CarTripStatus(primaryText = primary, secondaryText = secondary, showCancelButton = showCancelButton)
    }

    fun formatRemainingTime(sec: Int, distM: Int): String = when {
        sec < 60 && distM < 50 -> "即將抵達"
        sec < 60 -> "1 分鐘"
        sec < 3600 -> "${sec / 60} 分鐘"
        else -> {
            val hr = sec / 3600
            val min = (sec % 3600) / 60
            if (min == 0) "$hr 小時" else "$hr 小時 $min 分鐘"
        }
    }

    fun formatClock(epochMs: Long, timeZone: TimeZone = DEFAULT_TIME_ZONE): String =
        SimpleDateFormat("HH:mm", Locale.US).apply { this.timeZone = timeZone }.format(Date(epochMs))

    /** ≥1000 m →「15.1 公里」；<1000 m →「450 公尺」 */
    fun formatDistance(meters: Int): String = if (meters >= 1000) {
        String.format(Locale.US, "%.1f 公里", meters / 1000.0)
    } else {
        "${meters.coerceAtLeast(0)} 公尺"
    }

    fun buildSpeedCam(
        activeAlert: ActiveCameraAlert?,
        section: ActiveSectionSpeedState?,
        prefs: SpeedCamAlertPreferences,
    ): CarSpeedCamStatus? {
        val fixed = CarCameraMarkerPolicy.visibleAlertFor(activeAlert, prefs)
        return when {
            fixed != null && !fixed.camera.isSectionSpeed -> buildFixed(fixed)
            section != null ->
                if (prefs.triggerMode == AlertTriggerMode.OVERSPEED_ONLY && !section.isAverageOverspeed) {
                    null
                } else {
                    buildSection(section)
                }
            else -> fixed?.let { buildFixed(it) }
        }
    }

    fun typeLabel(type: CameraType): String = when (type) {
        CameraType.RED_LIGHT -> "闖紅燈"
        CameraType.SECTION_SPEED -> "區間測速"
        CameraType.FIXED_SPEED -> "固定測速"
    }

    private fun buildFixed(alert: ActiveCameraAlert): CarSpeedCamStatus {
        val cam = alert.camera
        val distM = CarSpeedCamMessageInfoBuilder.formatDisplayDistanceM(alert.distanceM)
        val label = typeLabel(cam.cameraType)
        val speed = alert.currentSpeedKmh
        val primary: String
        val secondary: String
        if (alert.isOverspeed) {
            primary = "超速！剩 $distM 公尺"
            secondary = "目前 $speed km/h${SEPARATOR}$label"
        } else {
            primary = "剩 $distM 公尺${SEPARATOR}$label"
            val shortAddr = cam.address.ifBlank { cam.displayLocation }.trim()
                .takeIf { it.isNotEmpty() }
                ?.take(MAX_SHORT_ADDRESS_CHARS)
            secondary = if (shortAddr != null) "目前 $speed km/h${SEPARATOR}$shortAddr" else "目前 $speed km/h"
        }
        return CarSpeedCamStatus(
            speedLimitKmh = cam.speedLimitKmh,
            cameraType = cam.cameraType,
            primaryText = primary,
            secondaryText = secondary,
            isOverspeed = alert.isOverspeed,
        )
    }

    private fun buildSection(section: ActiveSectionSpeedState): CarSpeedCamStatus {
        val over = section.isAverageOverspeed
        val avg = section.averageSpeedKmh
        val remaining = section.remainingDistanceM
        val grace = section.graceRemainingSec
        val primary = if (over) "區間超速！均速 $avg" else "區間均速 $avg"
        val secondary = if (over) {
            val rec = section.recommendedMaxSpeedKmh
            when {
                rec != null && remaining != null -> "建議 $rec 以下${SEPARATOR}剩 ${formatDistance(remaining)}"
                rec != null -> "建議 $rec 以下"
                grace != null -> "請減速${SEPARATOR}寬限 $grace 秒"
                else -> "請減速"
            }
        } else if (remaining != null) {
            if ((grace ?: 0) > 0) {
                "寬限 $grace 秒${SEPARATOR}剩 ${formatDistance(remaining)}"
            } else {
                "已達安全時間${SEPARATOR}剩 ${formatDistance(remaining)}"
            }
        } else {
            "已行駛 ${formatDistance(section.traveledDistanceM)}${SEPARATOR}${section.elapsedSec} 秒"
        }
        return CarSpeedCamStatus(
            speedLimitKmh = section.speedLimitKmh,
            cameraType = CameraType.SECTION_SPEED,
            primaryText = primary,
            secondaryText = secondary,
            isOverspeed = over,
        )
    }

    private val DEFAULT_TIME_ZONE: TimeZone = TimeZone.getTimeZone("Asia/Taipei")
}
