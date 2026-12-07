package com.motonav.app.car

import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.core.graphics.drawable.IconCompat
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer

/**
 * 抽象化車機 AppManager 輸出介面，讓單元測試可透過 Robolectric 驗證真實 Alert 物件內容、
 * 遞增 alertId、2.5 秒節流與 AlertCallback 狀態同步。
 */
internal interface CarAlertHost {
    val carAppApiLevel: Int
    val isDarkMode: Boolean
    fun showAlert(alert: Alert)
    fun dismissAlert(alertId: Int)
    fun showFallbackToast(message: String)
}

internal class AndroidCarAlertHost(
    private val carContext: CarContext,
) : CarAlertHost {
    override val carAppApiLevel: Int
        get() = carContext.carAppApiLevel

    override val isDarkMode: Boolean
        get() = carContext.isDarkMode

    override fun showAlert(alert: Alert) {
        carContext.getCarService(AppManager::class.java).showAlert(alert)
    }

    override fun dismissAlert(alertId: Int) {
        carContext.getCarService(AppManager::class.java).dismissAlert(alertId)
    }

    override fun showFallbackToast(message: String) {
        CarToast.makeText(carContext, message, CarToast.LENGTH_LONG).show()
    }
}

/**
 * Android Auto 神盾風格測速 Alert 提醒卡片控制器（Car App Library 1.7.0 合規）：
 * - 採遞增 alertId（73201 起）避免 car-app 1.7.0 同 alertId 重送 no-op 問題
 * - 階梯倒數（500→400→300→200→100→50 m）一般階採 1,800 ms 防閃爍節流；最後關鍵 50 m 階僅套用 600 ms 保護，確保高速 > 100 km/h 不掉階
 * - 進入超速（AlertEvent.Overspeed）無視節流立即覆蓋，並使用 64 dp 無 tint 神盾紅底黃框圖示
 *   搭配 ForegroundCarColorSpan(CarColor.RED) 標紅標題與目前車速
 * - 掛載 AlertCallback，卡片被車機取消或自動消失時同步清除 currentAlertId
 * - 預設 ALWAYS_ON_APPROACH 有測速即顯示；切換為 OVERSPEED_ONLY 時僅超速才顯示紅卡
 */
class CarAlertPresenter internal constructor(
    private val host: CarAlertHost,
    private val markerRenderer: SpeedCamMarkerRenderer,
    private val preferencesProvider: () -> SpeedCamAlertPreferences = { SpeedCamAlertPreferences() },
    private val nowProvider: () -> Long = { SystemClock.elapsedRealtime() },
) {
    constructor(
        carContext: CarContext,
        markerRenderer: SpeedCamMarkerRenderer = SpeedCamMarkerRenderer(carContext),
        preferencesProvider: () -> SpeedCamAlertPreferences = { SpeedCamAlertPreferences() },
        nowProvider: () -> Long = { SystemClock.elapsedRealtime() },
    ) : this(
        host = AndroidCarAlertHost(carContext),
        markerRenderer = markerRenderer,
        preferencesProvider = preferencesProvider,
        nowProvider = nowProvider,
    )

    private var nextAlertId: Int = INITIAL_ALERT_ID
    private var currentAlertId: Int? = null
    private var currentCameraId: Long? = null
    private var isShowingOverspeed: Boolean = false
    private var lastShownAtMs: Long = Long.MIN_VALUE
    private var lastOverspeedShownAtMs: Long = Long.MIN_VALUE

    /** 區間卡片不綁 cameraId，避免起點測速點的 Cleared 事件把它收掉 */
    private var isShowingSection: Boolean = false
    private var halfKmShownForEnteredAtMs: Long? = null

    internal fun activeAlertIdForTest(): Int? = currentAlertId

    fun onSectionSpeedEvent(event: SectionSpeedEvent) {
        val silentUnlessOverspeed = preferencesProvider().triggerMode == AlertTriggerMode.OVERSPEED_ONLY
        when (event) {
            is SectionSpeedEvent.Entered -> {
                if (silentUnlessOverspeed) return
                val state = event.state
                val length = state.sectionLengthM
                val grace = state.graceRemainingSec
                val subtitle = if (length != null && grace != null) {
                    "全長 ${CarSpeedCamMessageInfoBuilder.formatKm(length)} 公里 · 寬限 $grace 秒"
                } else {
                    "均速監控中"
                }
                presentSectionAlert(
                    state = state,
                    title = "進入區間測速 · 限速 ${state.speedLimitKmh}",
                    subtitle = subtitle,
                    overspeed = false,
                    durationMs = SECTION_ENTERED_DURATION_MS,
                )
            }
            is SectionSpeedEvent.AverageOverspeed -> {
                val state = event.state
                val advice = state.recommendedMaxSpeedKmh?.let { "建議時速 $it 以下" } ?: "請減速"
                presentSectionAlert(
                    state = state,
                    title = "區間超速！均速 ${state.averageSpeedKmh} / 限速 ${state.speedLimitKmh}",
                    subtitle = advice,
                    overspeed = true,
                    durationMs = ALERT_DURATION_MS,
                )
            }
            is SectionSpeedEvent.AverageOverspeedCleared -> {
                if (isShowingSection && isShowingOverspeed) dismissCurrent()
            }
            is SectionSpeedEvent.Completed,
            is SectionSpeedEvent.Cancelled,
            -> if (isShowingSection) dismissCurrent()
        }
    }

    /** 剩餘 500 m 時提示一次（過短的區間不提示）。 */
    fun onSectionSpeedProgress(state: ActiveSectionSpeedState) {
        if (preferencesProvider().triggerMode == AlertTriggerMode.OVERSPEED_ONLY) return
        val length = state.sectionLengthM ?: return
        val remaining = state.remainingDistanceM ?: return
        if (length < SECTION_REMINDER_MIN_LENGTH_M || remaining > SECTION_REMINDER_REMAINING_M) return
        if (halfKmShownForEnteredAtMs == state.enteredAtMs) return
        halfKmShownForEnteredAtMs = state.enteredAtMs
        presentSectionAlert(
            state = state,
            title = "區間剩 500m · 均速 ${state.averageSpeedKmh}",
            subtitle = "寬限 ${state.graceRemainingSec ?: 0} 秒",
            overspeed = state.isAverageOverspeed,
            durationMs = ALERT_DURATION_MS,
        )
    }

    private fun presentSectionAlert(
        state: ActiveSectionSpeedState,
        title: String,
        subtitle: String,
        overspeed: Boolean,
        durationMs: Long,
    ) {
        val nowMs = nowProvider()
        if (host.carAppApiLevel < MIN_ALERT_API_LEVEL) {
            runCatching { host.showFallbackToast("$title · $subtitle") }
            return
        }
        val alertId = ++nextAlertId
        val titleText = if (overspeed) {
            CarText.Builder(
                SpannableString(title).apply {
                    setSpan(
                        ForegroundCarColorSpan.create(CarColor.RED),
                        0,
                        title.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                },
            ).build()
        } else {
            CarText.create(title)
        }
        val iconBmp = markerRenderer.renderCarAlertIcon(
            speedLimitKmh = state.speedLimitKmh,
            cameraType = CameraType.SECTION_SPEED,
            darkMode = host.isDarkMode,
            overspeed = overspeed,
        )
        val alert = Alert.Builder(alertId, titleText, durationMs)
            .setSubtitle(CarText.create(subtitle))
            .setIcon(CarIcon.Builder(IconCompat.createWithBitmap(iconBmp)).build())
            .setCallback(alertCallback(alertId))
            .build()
        runCatching {
            host.showAlert(alert)
            currentAlertId = alertId
            currentCameraId = null
            isShowingSection = true
            isShowingOverspeed = overspeed
            lastShownAtMs = nowMs
        }
    }

    private fun alertCallback(alertId: Int): AlertCallback = object : AlertCallback {
        override fun onCancel(reason: Int) = clearIfCurrent(alertId)

        override fun onDismiss() = clearIfCurrent(alertId)
    }

    private fun clearIfCurrent(alertId: Int) {
        if (currentAlertId == alertId) {
            currentAlertId = null
            currentCameraId = null
            isShowingOverspeed = false
            isShowingSection = false
        }
    }

    fun onAlertEvent(
        event: AlertEvent,
        activeAlert: ActiveCameraAlert? = null,
    ) {
        val prefs = preferencesProvider()
        val now = nowProvider()

        when (event) {
            is AlertEvent.Approach -> {
                if (prefs.triggerMode == AlertTriggerMode.OVERSPEED_ONLY) return
                val speed = activeAlert?.takeIf { it.camera.id == event.camera.id }?.currentSpeedKmh
                presentAlert(
                    camera = event.camera,
                    displayDistanceM = event.distanceBucketM,
                    currentSpeedKmh = speed,
                    overspeed = false,
                    nowMs = now,
                )
            }
            is AlertEvent.ApproachingProgress -> {
                if (!event.isOverspeed && prefs.triggerMode == AlertTriggerMode.OVERSPEED_ONLY) return
                // m4：最後關鍵 50m 階僅套用 600ms 動畫防閃爍保護，避免高速 (>100 km/h) 因 1.8s 節流掉階
                val throttleMs = if (event.stepBucketM <= FINAL_STEP_THRESHOLD_M) {
                    FINAL_STEP_THROTTLE_MS
                } else {
                    PROGRESS_THROTTLE_MS
                }
                if (lastShownAtMs != Long.MIN_VALUE && (now - lastShownAtMs) < throttleMs) {
                    return
                }
                presentAlert(
                    camera = event.camera,
                    displayDistanceM = event.stepBucketM,
                    currentSpeedKmh = event.currentSpeedKmh,
                    overspeed = event.isOverspeed,
                    nowMs = now,
                )
            }
            is AlertEvent.Overspeed -> {
                // 進入超速：無視節流與 triggerMode，立即覆蓋顯示紅色強調卡片
                presentAlert(
                    camera = event.camera,
                    displayDistanceM = event.distanceM,
                    currentSpeedKmh = event.currentSpeedKmh,
                    overspeed = true,
                    nowMs = now,
                )
            }
            is AlertEvent.OverspeedCleared -> {
                if (currentCameraId == event.cameraId && isShowingOverspeed) {
                    val stillApproaching = activeAlert != null &&
                        activeAlert.camera.id == event.cameraId &&
                        prefs.triggerMode == AlertTriggerMode.ALWAYS_ON_APPROACH
                    if (stillApproaching) {
                        presentAlert(
                            camera = activeAlert.camera,
                            displayDistanceM = activeAlert.displayStepBucketM,
                            currentSpeedKmh = activeAlert.currentSpeedKmh,
                            overspeed = false,
                            nowMs = now,
                        )
                    } else {
                        dismissCurrent()
                    }
                }
            }
            is AlertEvent.Cleared -> {
                if (currentCameraId == event.cameraId) {
                    dismissCurrent()
                }
            }
            is AlertEvent.OverspeedPulse -> {
                // m6：持續超速時 12 秒紅卡會自動消失；距上次顯示超速卡片已達節流間隔（≥ 10 秒）則重發，避免卡片消失後不再出現
                if (lastOverspeedShownAtMs == Long.MIN_VALUE ||
                    (now - lastOverspeedShownAtMs) >= OVERSPEED_REPRESENT_INTERVAL_MS
                ) {
                    presentAlert(
                        camera = event.camera,
                        displayDistanceM = event.distanceM,
                        currentSpeedKmh = event.currentSpeedKmh,
                        overspeed = true,
                        nowMs = now,
                    )
                }
            }
            is AlertEvent.PassedChime -> Unit
        }
    }

    fun dismissCurrent() {
        val activeId = currentAlertId ?: return
        currentAlertId = null
        currentCameraId = null
        isShowingOverspeed = false
        isShowingSection = false
        if (host.carAppApiLevel >= MIN_ALERT_API_LEVEL) {
            runCatching {
                host.dismissAlert(activeId)
            }
        }
    }

    private fun presentAlert(
        camera: SpeedCamera,
        displayDistanceM: Int,
        currentSpeedKmh: Int?,
        overspeed: Boolean,
        nowMs: Long,
    ) {
        val shortAddress = extractShortAddress(camera)

        if (host.carAppApiLevel < MIN_ALERT_API_LEVEL) {
            val toastMsg = if (overspeed) {
                "超速！限速 ${camera.speedLimitKmh} · 剩 ${displayDistanceM}m"
            } else {
                "限速 ${camera.speedLimitKmh} · 剩 ${displayDistanceM} 公尺 · ${camera.cameraType.shortLabel}"
            }
            runCatching { host.showFallbackToast(toastMsg) }
            lastShownAtMs = nowMs
            if (overspeed) lastOverspeedShownAtMs = nowMs
            return
        }

        val alertId = ++nextAlertId
        val titleText = buildTitleCarText(
            camera = camera,
            displayDistanceM = displayDistanceM,
            overspeed = overspeed,
        )
        val subtitleText = buildSubtitleCarText(
            camera = camera,
            currentSpeedKmh = currentSpeedKmh,
            shortAddress = shortAddress,
            overspeed = overspeed,
        )

        // 64 dp 神盾彩色速限＋類型徽章圖示（不可加 setTint，否則彩色紅圈會被染單色）
        val iconBmp = markerRenderer.renderCarAlertIcon(
            speedLimitKmh = camera.speedLimitKmh,
            cameraType = camera.cameraType,
            darkMode = host.isDarkMode,
            overspeed = overspeed,
        )
        val carIcon = CarIcon.Builder(IconCompat.createWithBitmap(iconBmp)).build()

        val alert = Alert.Builder(alertId, titleText, ALERT_DURATION_MS)
            .setSubtitle(subtitleText)
            .setIcon(carIcon)
            .setCallback(alertCallback(alertId))
            .build()

        // M2.1-T2：換用新遞增 alertId 直接呼叫 showAlert() 由 Host 原子取代舊卡，
        // 絕不在覆蓋前先呼 dismissAlert(prevId)，避免實機 IPC 競爭吃掉新卡
        runCatching {
            host.showAlert(alert)
            currentAlertId = alertId
            currentCameraId = camera.id
            isShowingSection = false
            isShowingOverspeed = overspeed
            lastShownAtMs = nowMs
            if (overspeed) lastOverspeedShownAtMs = nowMs
        }
    }

    private fun buildTitleCarText(
        camera: SpeedCamera,
        displayDistanceM: Int,
        overspeed: Boolean,
    ): CarText {
        if (!overspeed) {
            return CarText.create("限速 ${camera.speedLimitKmh} · 剩 ${displayDistanceM} 公尺")
        }
        val raw = "超速！限速 ${camera.speedLimitKmh} · 剩 ${displayDistanceM}m"
        val span = SpannableString(raw).apply {
            setSpan(
                ForegroundCarColorSpan.create(CarColor.RED),
                0,
                raw.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return CarText.Builder(span).build()
    }

    private fun buildSubtitleCarText(
        camera: SpeedCamera,
        currentSpeedKmh: Int?,
        shortAddress: String,
        overspeed: Boolean,
    ): CarText {
        if (!overspeed) {
            val parts = buildList {
                add(camera.cameraType.shortLabel)
                if (currentSpeedKmh != null) {
                    add("目前 $currentSpeedKmh km/h")
                }
                if (shortAddress.isNotBlank()) {
                    add(shortAddress)
                }
            }
            return CarText.create(parts.joinToString(" · "))
        }

        val speedPrefix = if (currentSpeedKmh != null) {
            "目前 $currentSpeedKmh km/h"
        } else {
            "超速警戒"
        }
        val tail = buildString {
            append(" · ")
            append(camera.cameraType.shortLabel)
            if (shortAddress.isNotBlank()) {
                append(" · ")
                append(shortAddress)
            }
        }
        val full = speedPrefix + tail
        val span = SpannableString(full).apply {
            setSpan(
                ForegroundCarColorSpan.create(CarColor.RED),
                0,
                speedPrefix.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return CarText.Builder(span).build()
    }

    private fun extractShortAddress(camera: SpeedCamera): String {
        val raw = camera.address.ifBlank { camera.displayLocation }.trim()
        return if (raw.length > MAX_ADDRESS_CHARS) raw.take(MAX_ADDRESS_CHARS) else raw
    }

    companion object {
        const val ALERT_DURATION_MS: Long = 12_000L
        const val SECTION_ENTERED_DURATION_MS: Long = 10_000L
        private const val SECTION_REMINDER_REMAINING_M: Int = 500
        private const val SECTION_REMINDER_MIN_LENGTH_M: Int = 700
        const val PROGRESS_THROTTLE_MS: Long = 1_800L
        const val FINAL_STEP_THRESHOLD_M: Int = 50
        const val FINAL_STEP_THROTTLE_MS: Long = 600L
        const val OVERSPEED_REPRESENT_INTERVAL_MS: Long = 10_000L
        private const val MIN_ALERT_API_LEVEL: Int = 5
        private const val INITIAL_ALERT_ID: Int = 73200
        private const val MAX_ADDRESS_CHARS: Int = 16
    }
}
