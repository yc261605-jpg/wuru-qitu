package com.motonav.app.core.navapi

import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.VehicleIconPreferences
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * M3-T4：純 Kotlin 自車標記插值運算（支援跨 0°/360° 最短弧航向插值與大距離瞬移保護），
 * 可於 JVM 單元測試直接驗證，並由 [VehicleMarkerAnimator] 在主執行緒驅動 250ms 平滑補間。
 */
object VehicleMarkerInterpolator {
    const val DEFAULT_DURATION_MS: Long = 250L
    const val TELEPORT_THRESHOLD_M: Double = 150.0
    private const val EARTH_RADIUS_M: Double = 6_371_000.0

    fun normalizeDegrees(deg: Float): Float = ((deg % 360f) + 360f) % 360f

    /**
     * 計算 fromDeg → toDeg 的最短圓弧角度差，結果落在 (-180f, 180f]。
     * 例：350° → 10° 回傳 +20°；10° → 350° 回傳 -20°。
     */
    fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float {
        val raw = normalizeDegrees(toDeg) - normalizeDegrees(fromDeg)
        return when {
            raw > 180f -> raw - 360f
            raw <= -180f -> raw + 360f
            else -> raw
        }
    }

    fun interpolateBearing(fromDeg: Float, toDeg: Float, fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        val delta = shortestAngleDelta(fromDeg, toDeg)
        return normalizeDegrees(normalizeDegrees(fromDeg) + delta * t)
    }

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2.0).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2.0).pow(2)
        return 2.0 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun shouldTeleport(
        from: GeoPoint,
        to: GeoPoint,
        thresholdM: Double = TELEPORT_THRESHOLD_M,
    ): Boolean = distanceMeters(from, to) > thresholdM

    fun interpolatePoint(
        from: GeoPoint,
        to: GeoPoint,
        fraction: Float,
        teleportThresholdM: Double = TELEPORT_THRESHOLD_M,
    ): GeoPoint {
        if (shouldTeleport(from, to, teleportThresholdM)) return to
        val t = fraction.coerceIn(0f, 1f).toDouble()
        return GeoPoint(
            lat = from.lat + (to.lat - from.lat) * t,
            lng = from.lng + (to.lng - from.lng) * t,
        )
    }
}

/**
 * M3-T4：主執行緒 250ms 自車 Marker 座標＋最短弧航向平滑補間器。
 * 位移超過 150m（例如剛開始定位或切模擬劇本）直接瞬移不拉線。
 */
class VehicleMarkerAnimator(
    private val durationMs: Long = VehicleMarkerInterpolator.DEFAULT_DURATION_MS,
) {
    private var animator: ValueAnimator? = null
    private var currentPoint: GeoPoint? = null
    private var currentBearingDeg: Float = 0f

    fun animateTo(
        targetPoint: GeoPoint,
        targetBearingDeg: Float?,
        onApply: (point: GeoPoint, bearingDeg: Float) -> Unit,
    ) {
        val resolvedTargetBearing = targetBearingDeg
            ?.takeIf { !it.isNaN() }
            ?.let { VehicleMarkerInterpolator.normalizeDegrees(it) }
            ?: currentBearingDeg

        val startPoint = currentPoint
        if (startPoint == null || VehicleMarkerInterpolator.shouldTeleport(startPoint, targetPoint)) {
            cancel()
            currentPoint = targetPoint
            currentBearingDeg = resolvedTargetBearing
            onApply(targetPoint, resolvedTargetBearing)
            return
        }

        val startBearing = currentBearingDeg
        cancel()

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { valueAnim ->
                val f = (valueAnim.animatedValue as? Float) ?: 1f
                val pt = VehicleMarkerInterpolator.interpolatePoint(startPoint, targetPoint, f)
                val brg = VehicleMarkerInterpolator.interpolateBearing(startBearing, resolvedTargetBearing, f)
                currentPoint = pt
                currentBearingDeg = brg
                onApply(pt, brg)
            }
        }
        animator = anim
        anim.start()
    }

    fun cancel() {
        animator?.cancel()
        animator = null
    }

    fun reset() {
        cancel()
        currentPoint = null
        currentBearingDeg = 0f
    }
}

/**
 * M-3 / m-6：自訂自車 Marker 的顯示與圖示重繪純邏輯決策（雙變體共用）。
 */
data class VehicleMarkerIconKey(
    val prefs: VehicleIconPreferences,
    val darkMode: Boolean,
)

object VehicleMarkerPolicy {
    /** 僅在具有即時定位串流且選擇非 DEFAULT 樣式時掛載自訂自車 Marker（M-3）。 */
    fun shouldShowCustomMarker(
        customMarkerActive: Boolean,
        prefs: VehicleIconPreferences,
    ): Boolean = customMarkerActive && prefs.isCustomIcon

    /**
     * M3.1-T3：雙變體共用 —— 顯示自訂 Marker 時關閉原生藍點／導航箭頭（零重疊）；
     * 未顯示時維持原生藍點隨 GPS 移動（M-3）。
     */
    fun shouldShowNativeBlueDot(
        myLocationEnabled: Boolean,
        hasLocationPermission: Boolean,
        customMarkerActive: Boolean,
        prefs: VehicleIconPreferences,
    ): Boolean = myLocationEnabled && hasLocationPermission && !shouldShowCustomMarker(customMarkerActive, prefs)

    /** 舊名稱相容別名（M3.1 起雙變體共用 [shouldShowNativeBlueDot]） */
    @Deprecated("改用 shouldShowNativeBlueDot", ReplaceWith("shouldShowNativeBlueDot(myLocationEnabled, hasLocationPermission, customMarkerActive, prefs)"))
    fun shouldShowFallbackNativeBlueDot(
        myLocationEnabled: Boolean,
        hasLocationPermission: Boolean,
        customMarkerActive: Boolean,
        prefs: VehicleIconPreferences,
    ): Boolean = shouldShowNativeBlueDot(myLocationEnabled, hasLocationPermission, customMarkerActive, prefs)

    /** M3.1-T3：轉彎／重算路線後重壓原生箭頭的最短間隔 */
    const val NATIVE_DOT_REASSERT_INTERVAL_MS: Long = 5_000L

    /** M3.1-T3：顯示自訂 Marker 期間，距上次脈衝超過間隔才再重壓（避免每筆定位都脈衝） */
    fun shouldReassertNativeDotHidden(
        nowMs: Long,
        lastPulseAtMs: Long,
        intervalMs: Long = NATIVE_DOT_REASSERT_INTERVAL_MS,
    ): Boolean = lastPulseAtMs <= 0L || nowMs - lastPulseAtMs >= intervalMs || nowMs < lastPulseAtMs

    /**
     * M3.1-T3：navsdk 原生藍點同步決策。
     *
     * Navigation SDK 首次 followMyLocation 會暗中重開原生導航箭頭，但 `isMyLocationEnabled` 仍回報 false，
     * 此時再設 false 會被 SDK 吞掉；因此需要時以 true → false 脈衝強制關閉。
     *
     * @param shouldShow [shouldShowNativeBlueDot] 的結果
     * @param reportedEnabled 目前 `GoogleMap.isMyLocationEnabled` 回報值
     * @param hasLocationPermission 無權限時不可設 true（SecurityException），也就不能脈衝
     * @param pulseIfNeeded 跟車剛啟動／重新跟車／導航 UI 開啟／圖示切換等可能被 SDK 重開的時機
     */
    fun navsdkMyLocationSyncAction(
        shouldShow: Boolean,
        reportedEnabled: Boolean,
        hasLocationPermission: Boolean,
        pulseIfNeeded: Boolean,
    ): NavsdkMyLocationSyncAction = when {
        shouldShow -> if (reportedEnabled) NavsdkMyLocationSyncAction.KEEP else NavsdkMyLocationSyncAction.TURN_ON
        reportedEnabled -> NavsdkMyLocationSyncAction.TURN_OFF
        pulseIfNeeded && hasLocationPermission -> NavsdkMyLocationSyncAction.PULSE_OFF
        else -> NavsdkMyLocationSyncAction.KEEP_OFF
    }

    /** 僅在 Marker 尚未套用或（樣式／顏色／日夜模式）改變時才需重繪與呼叫 setIcon(...)（m-6）。 */
    fun shouldUpdateMarkerIcon(
        renderedKey: VehicleMarkerIconKey?,
        desiredKey: VehicleMarkerIconKey,
    ): Boolean = renderedKey != desiredKey
}

/** M3.1-T3：navsdk 原生藍點／導航箭頭同步動作 */
enum class NavsdkMyLocationSyncAction {
    /** 應顯示且已開啟：不動作 */
    KEEP,

    /** 應顯示但目前關閉：設為 true */
    TURN_ON,

    /** 應隱藏且回報開啟：設為 false */
    TURN_OFF,

    /** 應隱藏、回報已關閉但 SDK 可能暗中重開：同一幀 true → false 脈衝 */
    PULSE_OFF,

    /** 應隱藏且回報已關閉，非高風險時機：不動作 */
    KEEP_OFF,
}
