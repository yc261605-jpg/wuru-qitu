package com.motonav.app.core.navapi

import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

enum class CameraFollowMode { IDLE, CRUISE, NAVIGATING }

data class CarViewportMetrics(
    val widthPx: Int,
    val heightPx: Int,
    val visibleWidthPx: Int,
    val visibleHeightPx: Int,
    val density: Float,
)

data class AutoZoomInput(
    val mode: CameraFollowMode,
    val rawSpeedMps: Float?,
    val accuracyM: Float = 0f,
    val bearingDeg: Float? = null,
    val nowMs: Long,
    val viewport: CarViewportMetrics? = null,
    val guidancePhase: GuidanceState.Phase? = null,
    val maneuver: Maneuver? = null,
    val distanceToStepM: Int? = null,
    val forceImmediate: Boolean = false,
    /** 定位樣本時間戳；同一筆定位因其他狀態變動而重算時，不重複進入速度濾波 */
    val sampleTimeMs: Long? = null,
)

data class AutoZoomDecision(
    /** 目前應維持的核准倍率（無論是否剛變更） */
    val targetZoom: Float,
    /** 本次是否需要對地圖下發新的 zoom */
    val shouldApplyZoom: Boolean,
    /** M3.1-T2：全模式 2D 正俯視，恆為 [CarSpeedAutoZoomPolicy.TOP_DOWN_TILT_DEG]（0f） */
    val tiltDeg: Float,
    val resolvedBearingDeg: Float?,
    val smoothedSpeedKmh: Float,
)

/**
 * M2.3：車機速度感應動態縮放（純邏輯，非執行緒安全，由單一畫面於主執行緒使用）。
 * 速度越高倍率越低（看得越遠）；非對稱 EMA ＋ 遲滯 ＋ 節流防抖。
 */
class CarSpeedAutoZoomPolicy(private val config: Config = Config()) {

    data class Config(
        /** 0~80 km/h 平台區預設停用路口微放大，確保 0~80 km/h 穩定鎖定 17.40f（m-1、v1.4.3） */
        val enableTurnApproachBoost: Boolean = false,
        /** 全曲線額外偏移（正值更近） */
        val zoomOffset: Float = 0f,
    )

    private var smoothedSpeedKmh = 0f
    private var lastSpeedAtMs: Long? = null
    private var lastSampleTimeMs: Long? = null
    private var lastValidBearingDeg: Float? = null

    private var lastAppliedZoom: Float? = null
    private var lastAppliedAtMs = 0L
    /** 目前已套用的倍率是否處於路口微放大狀態 */
    private var inTurnFocus = false
    private var lastMode: CameraFollowMode? = null
    private var hadViewport = false

    fun evaluate(input: AutoZoomInput): AutoZoomDecision {
        updateSpeed(input)
        val boost = turnBoost(input)
        val candidate = candidateZoom(input, boost)
        val turnFocus = boost > 0f

        val viewportJustReady = input.viewport != null && !hadViewport
        if (input.viewport != null) hadViewport = true
        val modeChanged = input.mode != lastMode
        lastMode = input.mode

        val last = lastAppliedZoom
        val apply = if (last == null || input.forceImmediate || modeChanged || viewportJustReady) {
            true
        } else {
            val delta = candidate - last
            val elapsed = input.nowMs - lastAppliedAtMs
            // 進出路口微放大的幅度最多 0.30，需用較低門檻；仍受一般節流保護
            val turnFocusChanged = turnFocus != inTurnFocus
            // M-1：平滑車速回到 <= 80 km/h 平台區且目前倍率仍低於平台值時，過節流即回復平台值，避免卡在 17.90
            // v1.5.0：EMA 由上方漸近 80 km/h 時永遠略大於 80，加 0.1 km/h 容差避免精準定速 80 時卡在平台值以下
            val plateauZoom = plateauZoomFor(input)
            val returningToPlateau = smoothedSpeedKmh <= PLATEAU_SPEED_KMH + PLATEAU_RETURN_TOLERANCE_KMH &&
                plateauZoom > last + EPSILON &&
                candidate >= plateauZoom - EPSILON
            // v1.4.3 M-1：進入 100+ km/h 高速下限時，逐步加速殘留的 < ZOOM_OUT_DELTA 差距（如 16.50 → 16.40）過節流即收斂
            val floorZoom = highSpeedFloorZoomFor(input)
            val reachingHighSpeedFloor = candidate <= floorZoom + EPSILON &&
                last > candidate + EPSILON
            when {
                turnFocusChanged && abs(delta) >= TURN_FOCUS_DELTA - EPSILON && elapsed >= NORMAL_INTERVAL_MS -> true
                abs(delta) >= URGENT_DELTA - EPSILON && elapsed >= URGENT_INTERVAL_MS -> true
                returningToPlateau && elapsed >= NORMAL_INTERVAL_MS -> true
                reachingHighSpeedFloor && elapsed >= NORMAL_INTERVAL_MS -> true
                -delta >= ZOOM_OUT_DELTA - EPSILON && elapsed >= NORMAL_INTERVAL_MS -> true
                delta >= ZOOM_IN_DELTA - EPSILON && elapsed >= NORMAL_INTERVAL_MS -> true
                else -> false
            }
        }
        if (apply) {
            lastAppliedZoom = candidate
            lastAppliedAtMs = input.nowMs
            inTurnFocus = turnFocus
        }

        return AutoZoomDecision(
            targetZoom = lastAppliedZoom ?: candidate,
            shouldApplyZoom = apply,
            tiltDeg = TOP_DOWN_TILT_DEG,
            resolvedBearingDeg = resolveBearing(input.bearingDeg),
            smoothedSpeedKmh = smoothedSpeedKmh,
        )
    }

    /** 清除節流狀態（保留速度濾波與航向），下一次 [evaluate] 立即套用 */
    fun resetThrottle() {
        lastAppliedZoom = null
        lastAppliedAtMs = 0L
        inTurnFocus = false
    }

    fun resetAll() {
        resetThrottle()
        smoothedSpeedKmh = 0f
        lastSpeedAtMs = null
        lastSampleTimeMs = null
        lastValidBearingDeg = null
        lastMode = null
        hadViewport = false
    }

    private fun updateSpeed(input: AutoZoomInput) {
        val mps = input.rawSpeedMps ?: return
        if (mps.isNaN() || mps < 0f || input.accuracyM > MAX_ACCURACY_M) return
        if (input.sampleTimeMs != null && input.sampleTimeMs == lastSampleTimeMs) return
        lastSampleTimeMs = input.sampleTimeMs

        val rawKmh = (mps * 3.6f).coerceIn(0f, MAX_SPEED_KMH)
        val previousAt = lastSpeedAtMs
        smoothedSpeedKmh = if (previousAt == null || input.nowMs - previousAt > SIGNAL_GAP_MS) {
            rawKmh
        } else {
            val alpha = if (rawKmh >= smoothedSpeedKmh) ALPHA_ACCELERATE else ALPHA_DECELERATE
            smoothedSpeedKmh + alpha * (rawKmh - smoothedSpeedKmh)
        }
        lastSpeedAtMs = input.nowMs
    }

    private fun plateauZoomFor(input: AutoZoomInput): Float {
        val base = if (input.mode == CameraFollowMode.NAVIGATING) NAV_PLATEAU_ZOOM else CRUISE_PLATEAU_ZOOM
        val target = (base + compactScreenOffset(input.viewport) + config.zoomOffset)
            .coerceIn(MIN_ZOOM, MAX_ZOOM)
        return (target * 20f).roundToInt() / 20f
    }

    /** 100+ km/h 高速下限倍率（與 [plateauZoomFor] 相同偏移與 0.05 量化） */
    private fun highSpeedFloorZoomFor(input: AutoZoomInput): Float {
        val target = (HIGH_SPEED_FLOOR_ZOOM + compactScreenOffset(input.viewport) + config.zoomOffset)
            .coerceIn(MIN_ZOOM, MAX_ZOOM)
        return (target * 20f).roundToInt() / 20f
    }

    private fun candidateZoom(input: AutoZoomInput, boost: Float): Float {
        val curve = if (input.mode == CameraFollowMode.NAVIGATING) NAV_CURVE else CRUISE_CURVE
        val compact = compactScreenOffset(input.viewport)
        var target = interpolate(curve, smoothedSpeedKmh) + compact + config.zoomOffset

        if (boost > 0f) {
            target = min(target + boost, MAX_NAV_ZOOM + compact + config.zoomOffset)
        }
        target = target.coerceIn(MIN_ZOOM, MAX_ZOOM)
        return (target * 20f).roundToInt() / 20f
    }

    private fun turnBoost(input: AutoZoomInput): Float {
        if (!config.enableTurnApproachBoost) return 0f
        if (input.mode != CameraFollowMode.NAVIGATING) return 0f
        if (input.guidancePhase != GuidanceState.Phase.ENROUTE) return 0f
        val maneuver = input.maneuver ?: return 0f
        if (maneuver == Maneuver.STRAIGHT || maneuver == Maneuver.UNKNOWN) return 0f
        val distance = input.distanceToStepM ?: return 0f
        if (distance !in 1..TURN_BOOST_RANGE_M) return 0f
        if (smoothedSpeedKmh > TURN_BOOST_MAX_SPEED_KMH) return 0f
        return TURN_BOOST_MAX * (1f - (distance / TURN_BOOST_RANGE_M.toFloat()) * 0.5f)
    }

    private fun resolveBearing(bearingDeg: Float?): Float? {
        val normalized = bearingDeg
            ?.takeIf { !it.isNaN() && !it.isInfinite() }
            ?.let { ((it % 360f) + 360f) % 360f }
        if (smoothedSpeedKmh >= BEARING_LOCK_SPEED_KMH && normalized != null) {
            lastValidBearingDeg = normalized
        }
        return lastValidBearingDeg ?: normalized
    }

    companion object {
        const val MIN_ZOOM = 13.0f
        const val MAX_ZOOM = 19.5f
        const val MAX_NAV_ZOOM = 17.70f

        /** M3.1-T2：2D 正俯視俯角（所有模式皆不再使用 3D 斜視） */
        const val TOP_DOWN_TILT_DEG = 0f
        private const val MAX_ACCURACY_M = 50f
        private const val MAX_SPEED_KMH = 200f
        private const val SIGNAL_GAP_MS = 5_000L
        private const val ALPHA_ACCELERATE = 0.25f
        private const val ALPHA_DECELERATE = 0.18f
        private const val URGENT_DELTA = 0.80f
        private const val URGENT_INTERVAL_MS = 600L
        private const val ZOOM_OUT_DELTA = 0.30f
        private const val ZOOM_IN_DELTA = 0.35f
        private const val TURN_FOCUS_DELTA = 0.15f
        private const val NORMAL_INTERVAL_MS = 1_500L
        private const val EPSILON = 0.001f
        private const val TURN_BOOST_MAX = 0.30f
        private const val TURN_BOOST_RANGE_M = 120
        private const val TURN_BOOST_MAX_SPEED_KMH = 45f
        private const val BEARING_LOCK_SPEED_KMH = 5f

        private const val PLATEAU_SPEED_KMH = 80f
        /** v1.5.0 Minor B：回復平台倍率判斷的車速容差（吸收 EMA 漸近誤差） */
        const val PLATEAU_RETURN_TOLERANCE_KMH = 0.1f
        private const val NAV_PLATEAU_ZOOM = 17.40f
        private const val CRUISE_PLATEAU_ZOOM = 17.40f
        private const val HIGH_SPEED_FLOOR_KMH = 100f
        private const val HIGH_SPEED_FLOOR_ZOOM = 16.40f

        /**
         * (km/h, zoom) 控制節點（v1.4.3）：0~80 km/h 鎖定 17.40、80~100 km/h 線性平滑拉遠、100+ km/h 維持 16.40。
         * 導航與巡航共用同一曲線，避免 100 km/h 以上巡航比導航更近（倒掛）。
         */
        private val NAV_CURVE = listOf(
            0f to NAV_PLATEAU_ZOOM, PLATEAU_SPEED_KMH to NAV_PLATEAU_ZOOM, HIGH_SPEED_FLOOR_KMH to HIGH_SPEED_FLOOR_ZOOM,
        )
        private val CRUISE_CURVE = listOf(
            0f to CRUISE_PLATEAU_ZOOM, PLATEAU_SPEED_KMH to CRUISE_PLATEAU_ZOOM, HIGH_SPEED_FLOOR_KMH to HIGH_SPEED_FLOOR_ZOOM,
        )

        /** 取消緊湊車機負向扣分（固定 0f），避免車機橫屏導航視野被拉得過遠 */
        fun compactScreenOffset(viewport: CarViewportMetrics?): Float = 0f

        private fun interpolate(curve: List<Pair<Float, Float>>, speed: Float): Float {
            if (speed <= curve.first().first) return curve.first().second
            for (i in 1 until curve.size) {
                val (x1, y1) = curve[i]
                if (speed <= x1) {
                    val (x0, y0) = curve[i - 1]
                    return y0 + (y1 - y0) * ((speed - x0) / (x1 - x0))
                }
            }
            return curve.last().second
        }
    }
}
