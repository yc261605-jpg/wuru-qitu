package com.motonav.app.car

import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.navigation.model.MessageInfo
import androidx.core.graphics.drawable.IconCompat
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import java.util.Locale

internal data class CarSpeedCamBanner(
    val cameraId: Long,
    val isOverspeed: Boolean,
    val messageInfo: MessageInfo,
    val backgroundColor: CarColor?,
    val renderKey: String,
)

/**
 * M2.1-T2：非導航態（待命／純巡航／測速模擬）車機測速倒數建構器。
 * 產出 NavigationTemplate 原生 MessageInfo（Car API 1 起 100% 全車機必顯、不依賴 navigationStarted()）：
 * - 一般接近態：64dp 無 tint 神盾圓標、主標「限速 XX · 剩 XXX 公尺」、沿用車機日夜主題預設底色
 * - 超速態：紅底黃框白字 64dp 無 tint 圖示、主標「超速！限速 XX · 剩 XXX 公尺」、整張卡片底色轉 CarColor.RED
 * - 所有文字皆為純文字（符合 CarTextConstraints.TEXT_ONLY，絕不附加 ForegroundCarColorSpan）
 */
internal object CarSpeedCamMessageInfoBuilder {

    const val BANNER_THROTTLE_MS: Long = 450L
    private const val MAX_SHORT_ADDRESS_CHARS: Int = 12

    fun formatDisplayDistanceM(distanceM: Int): Int =
        if (distanceM <= 50) {
            distanceM.coerceAtLeast(10)
        } else {
            ((distanceM + 5) / 10) * 10
        }

    fun formatKm(meters: Int): String = String.format(Locale.US, "%.1f", meters / 1000.0)

    /**
     * M3-T2：區間進行中預設顯示區間資訊；前方另一支「非區間」測速點仍優先顯示其倒數。
     */
    fun buildForState(
        activeAlert: ActiveCameraAlert?,
        section: ActiveSectionSpeedState?,
        prefs: SpeedCamAlertPreferences,
        isDarkMode: Boolean,
        markerRenderer: SpeedCamMarkerRenderer,
    ): CarSpeedCamBanner? {
        val fixedAlert = CarCameraMarkerPolicy.visibleAlertFor(activeAlert, prefs)
        if (section == null || (fixedAlert != null && !fixedAlert.camera.isSectionSpeed)) {
            return build(activeAlert, prefs, isDarkMode, markerRenderer)
        }
        return buildSection(section, isDarkMode, markerRenderer)
    }

    fun buildSection(
        section: ActiveSectionSpeedState,
        isDarkMode: Boolean,
        markerRenderer: SpeedCamMarkerRenderer,
    ): CarSpeedCamBanner {
        val over = section.isAverageOverspeed
        val average = section.averageSpeedKmh
        val limit = section.speedLimitKmh
        val title = if (over) {
            "區間超速！均速 $average / 限速 $limit"
        } else {
            "區間均速 $average / 限速 $limit"
        }
        val grace = section.graceRemainingSec
        val remaining = section.remainingDistanceM
        val detail = if (grace != null && remaining != null) {
            val graceText = if (grace > 0) "寬限 $grace 秒" else "已達安全時間"
            "$graceText · 剩 ${formatKm(remaining)} 公里"
        } else {
            "已行駛 ${section.traveledDistanceM} 公尺 · 已耗 ${section.elapsedSec} 秒"
        }
        val iconBmp = markerRenderer.renderCarAlertIcon(
            speedLimitKmh = limit,
            cameraType = CameraType.SECTION_SPEED,
            darkMode = isDarkMode,
            overspeed = over,
        )
        val messageInfo = MessageInfo.Builder(title)
            .setText(if (over) "請減速 · $detail" else detail)
            .setImage(CarIcon.Builder(IconCompat.createWithBitmap(iconBmp)).build())
            .build()
        return CarSpeedCamBanner(
            cameraId = section.camera.id,
            isOverspeed = over,
            messageInfo = messageInfo,
            backgroundColor = if (over) CarColor.RED else null,
            renderKey = "section:${section.camera.id}:${section.elapsedSec}:$over",
        )
    }

    fun build(
        activeAlert: ActiveCameraAlert?,
        prefs: SpeedCamAlertPreferences,
        isDarkMode: Boolean,
        markerRenderer: SpeedCamMarkerRenderer,
    ): CarSpeedCamBanner? {
        val visible = CarCameraMarkerPolicy.visibleAlertFor(activeAlert, prefs) ?: return null
        val cam = visible.camera
        val displayDistM = formatDisplayDistanceM(visible.distanceM)
        val isOverspeed = visible.isOverspeed

        val title = if (isOverspeed) {
            "超速！限速 ${cam.speedLimitKmh} · 剩 $displayDistM 公尺"
        } else {
            "限速 ${cam.speedLimitKmh} · 剩 $displayDistM 公尺"
        }

        val text = if (isOverspeed) {
            "目前 ${visible.currentSpeedKmh} km/h · ${cam.cameraType.shortLabel}"
        } else {
            val shortAddr = cam.address.ifBlank { cam.displayLocation }.trim()
                .takeIf { it.isNotEmpty() }
                ?.take(MAX_SHORT_ADDRESS_CHARS)
            if (shortAddr != null) {
                "${cam.cameraType.shortLabel} · 目前 ${visible.currentSpeedKmh} km/h · $shortAddr"
            } else {
                "${cam.cameraType.shortLabel} · 目前 ${visible.currentSpeedKmh} km/h"
            }
        }

        // 64dp 無 tint 神盾速限圓標（不可設 tint，避免彩色紅圈／黃框被染單色）
        val iconBmp = markerRenderer.renderCarAlertIcon(
            speedLimitKmh = cam.speedLimitKmh,
            cameraType = cam.cameraType,
            darkMode = isDarkMode,
            overspeed = isOverspeed,
        )
        val carIcon = CarIcon.Builder(IconCompat.createWithBitmap(iconBmp)).build()

        val messageInfo = MessageInfo.Builder(title)
            .setText(text)
            .setImage(carIcon)
            .build()

        val backgroundColor = if (isOverspeed) CarColor.RED else null
        val renderKey = "${cam.id}:$displayDistM:$isOverspeed:${visible.currentSpeedKmh / 5}"

        return CarSpeedCamBanner(
            cameraId = cam.id,
            isOverspeed = isOverspeed,
            messageInfo = messageInfo,
            backgroundColor = backgroundColor,
            renderKey = renderKey,
        )
    }
}
