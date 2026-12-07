package com.motonav.app.service

import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.SpeedCamAlertPreferences
import java.util.Locale

/**
 * M2-T1 鎖屏測速通知文案與 1.5 秒節流決策器（純 Kotlin，便於單元測試）：
 * - 狀態切換（無警戒 ↔ 有警戒、超速狀態改變、測速點切換、速限／類型／地點變更、倒數階梯切換）立即刷新通知
 * - 同狀態內僅距離微調時節流 1,500 ms，避免頻繁通知 IPC 耗電
 */
class TripNotificationThrottler(
    private val throttleMs: Long = NOTIFICATION_UPDATE_THROTTLE_MS,
) {
    data class NotificationPayload(
        val title: String,
        val content: String,
        val isAlerting: Boolean,
    )

    private sealed interface StateSignature {
        data class Idle(val destinationName: String) : StateSignature
        data class Alert(
            val cameraId: Long,
            val speedLimitKmh: Int,
            val cameraType: CameraType,
            val locationText: String,
            val isOverspeed: Boolean,
            val displayStepBucketM: Int,
        ) : StateSignature
        data class Section(
            val cameraId: Long,
            val isAverageOverspeed: Boolean,
            val speedLimitKmh: Int,
            val locationText: String,
        ) : StateSignature
    }

    private var lastStateSignature: StateSignature? = null
    private var lastUpdatedAtMs: Long = Long.MIN_VALUE

    @Synchronized
    fun reset() {
        lastStateSignature = null
        lastUpdatedAtMs = Long.MIN_VALUE
    }

    @Synchronized
    fun evaluate(
        activeAlert: ActiveCameraAlert?,
        prefs: SpeedCamAlertPreferences,
        destinationName: String?,
        nowMs: Long,
        section: ActiveSectionSpeedState? = null,
    ): NotificationPayload? {
        val visibleAlert = activeAlert?.takeIf { alert ->
            prefs.triggerMode == AlertTriggerMode.ALWAYS_ON_APPROACH || alert.isOverspeed
        }

        // 區間進行中以區間資訊為主；前方定點超速仍優先
        if (section != null && visibleAlert?.isOverspeed != true) {
            val signature = StateSignature.Section(
                cameraId = section.camera.id,
                isAverageOverspeed = section.isAverageOverspeed,
                speedLimitKmh = section.speedLimitKmh,
                locationText = section.camera.address.ifBlank { section.camera.displayLocation },
            )
            if (signature == lastStateSignature &&
                lastUpdatedAtMs != Long.MIN_VALUE &&
                (nowMs - lastUpdatedAtMs) < SECTION_UPDATE_THROTTLE_MS
            ) {
                return null
            }
            lastStateSignature = signature
            lastUpdatedAtMs = nowMs
            return formatSectionPayload(section)
        }

        val stateSignature: StateSignature = if (visibleAlert == null) {
            StateSignature.Idle(destinationName.orEmpty())
        } else {
            val cam = visibleAlert.camera
            StateSignature.Alert(
                cameraId = cam.id,
                speedLimitKmh = cam.speedLimitKmh,
                cameraType = cam.cameraType,
                locationText = cam.address.ifBlank { cam.displayLocation },
                isOverspeed = visibleAlert.isOverspeed,
                displayStepBucketM = visibleAlert.displayStepBucketM,
            )
        }

        val stateChanged = stateSignature != lastStateSignature
        if (!stateChanged) {
            if (visibleAlert == null) {
                return null
            }
            if (lastUpdatedAtMs != Long.MIN_VALUE && (nowMs - lastUpdatedAtMs) < throttleMs) {
                return null
            }
        }

        lastStateSignature = stateSignature
        lastUpdatedAtMs = nowMs

        return formatPayload(visibleAlert, destinationName)
    }

    companion object {
        const val NOTIFICATION_UPDATE_THROTTLE_MS: Long = 1_500L
        const val SECTION_UPDATE_THROTTLE_MS: Long = 3_000L

        fun formatSectionPayload(section: ActiveSectionSpeedState): NotificationPayload {
            val grace = section.graceRemainingSec
            val remaining = section.remainingDistanceM
            val detail = if (grace != null && remaining != null) {
                "寬限 $grace 秒 · 剩 ${String.format(Locale.US, "%.1f", remaining / 1000.0)} km"
            } else {
                "已行駛 ${section.traveledDistanceM} m · ${section.elapsedSec} 秒"
            }
            return NotificationPayload(
                title = (if (section.isAverageOverspeed) "⚠️ 區間超速！" else "") +
                    "區間均速 ${section.averageSpeedKmh} / 限速 ${section.speedLimitKmh}（$detail）",
                content = section.camera.address.ifBlank { section.camera.displayLocation },
                isAlerting = true,
            )
        }

        fun formatPayload(
            visibleAlert: ActiveCameraAlert?,
            destinationName: String?,
        ): NotificationPayload {
            if (visibleAlert == null) {
                val title = if (destinationName.isNullOrBlank()) {
                    "誤入騎圖 巡航測速保護中"
                } else {
                    "誤入騎圖 導航保護中 · $destinationName"
                }
                return NotificationPayload(
                    title = title,
                    content = "鎖屏背景監控中 · 前方無測速點",
                    isAlerting = false,
                )
            }

            val cam = visibleAlert.camera
            if (visibleAlert.isOverspeed) {
                return NotificationPayload(
                    title = "⚠️ 超速！限速 ${cam.speedLimitKmh}（目前 ${visibleAlert.currentSpeedKmh} km/h）",
                    content = "剩 ${visibleAlert.distanceM}m · ${cam.cameraType.shortLabel}",
                    isAlerting = true,
                )
            }

            val locText = cam.address.ifBlank { cam.displayLocation }
            return NotificationPayload(
                title = "前方 ${visibleAlert.distanceM}m ${cam.cameraType.shortLabel} · 限速 ${cam.speedLimitKmh}",
                content = "目前 ${visibleAlert.currentSpeedKmh} km/h · $locText",
                isAlerting = true,
            )
        }
    }
}
