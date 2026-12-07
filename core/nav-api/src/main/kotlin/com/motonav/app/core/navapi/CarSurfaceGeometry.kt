package com.motonav.app.core.navapi

import kotlin.math.ln
import kotlin.math.roundToInt

/** 不依賴 android.graphics.Rect 的矩形，讓車機 Surface 幾何可用純 JVM 測試 */
data class SurfaceArea(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

data class MapPadding(val left: Int, val top: Int, val right: Int, val bottom: Int)

data class CarViewportLayout(val padding: MapPadding, val metrics: CarViewportMetrics)

/** M2.3：雙變體車機渲染器共用的 Surface 幾何規則 */
object CarSurfaceGeometry {
    private const val DEFAULT_DPI = 160

    /** M3.1-T2：車機渲染 DPI 抬升 —— 讓 Surface 短邊約等於 360 dp，對齊手機地圖倍率與字體 */
    const val TARGET_SHORT_SIDE_DP = 360f
    const val BASELINE_DPI = 160f
    const val MIN_RENDER_DPI = 240
    const val MAX_RENDER_DPI = 440
    const val HARD_MAX_RENDER_DPI = 480
    private const val LOOK_AHEAD_RATIO = 0.40f
    private const val MIN_LOOK_AHEAD_REMAINDER_PX = 240
    private const val FLING_SCALE = 0.25f
    const val CAMERA_JUMP_THRESHOLD_M = 150.0

    /** v1.4.3：左側僅保留極小系統安全邊距（總寬 2%），剝離 Android Auto 浮動 ActionStrip / TravelEstimate 擠壓 */
    const val MAX_LEFT_EDGE_PADDING_RATIO = 0.02f

    /** v1.4.3：右側保留真實可視邊界（含 Coolwalk 寬螢幕右側副卡片），單邊上限總寬 50% */
    const val MAX_RIGHT_PADDING_RATIO = 0.50f

    /** 扣除左右 padding 後至少保留的可視寬度比例（總寬 30%） */
    const val MIN_USABLE_WIDTH_RATIO = 0.30f

    /** 垂直 padding 單邊上限（總高 25%，雙邊合計最多 50%，避免極端不對稱將自車擠至邊緣） */
    const val MAX_VERTICAL_PADDING_RATIO = 0.25f

    /** 車機回報 DPI 的安全值（≤ 0 時回 160）；車機渲染請改用 [effectiveRenderDpi] */
    fun displayDpi(surfaceDpi: Int): Int = if (surfaceDpi > 0) surfaceDpi else DEFAULT_DPI

    /**
     * M3.1-T2：車機 VirtualDisplay 實際渲染 DPI。
     * 以短邊目標 360 dp 推算並夾在 240..440 dpi（1280×720 → 320、1920×1080 → 440），
     * 車機回報值較高時沿用回報值（硬上限 480），讓車機道路寬度、路名字體與視野與手機 1:1 對齊。
     * Surface 像素寬高與 padding 均不變，只改變地圖 tile 的 dp 換算密度。
     */
    fun effectiveRenderDpi(surfaceWidthPx: Int, surfaceHeightPx: Int, reportedDpi: Int): Int {
        val safeReported = displayDpi(reportedDpi)
        val shortSidePx = minOf(surfaceWidthPx, surfaceHeightPx)
        if (shortSidePx <= 0) return safeReported.coerceIn(MIN_RENDER_DPI, MAX_RENDER_DPI)
        val targetDpi = ((shortSidePx / TARGET_SHORT_SIDE_DP) * BASELINE_DPI)
            .roundToInt()
            .coerceIn(MIN_RENDER_DPI, MAX_RENDER_DPI)
        return maxOf(safeReported, targetDpi).coerceAtMost(HARD_MAX_RENDER_DPI)
    }

    /**
     * 依可視區域（優先）或穩定區域（僅在尚無可視區域時補位）計算地圖 padding 與 viewport。
     * View 尚未完成 layout（寬高為 0）時以 Surface 尺寸計算。
     * v1.4.3：右側 padding 保留 Host 回報的真實可視邊界（Coolwalk 分割畫面右側副卡片，上限 50% W），
     * 讓自車水平置中於可視地圖卡片、右對齊 Google Logo 不被推到副卡片後方；
     * 左側只保留極小系統安全邊距（上限 2% W，且至少保留 30% W 可用寬度）；
     * 垂直 padding 保留 Host 上下安全區但單邊上限 25% H。
     * v1.4.4：[minBottomPaddingPx] 為底部整合狀態列保留的最小底部 padding（讓自車與 Google Logo 上移避讓），
     * 同樣受單邊 25% H 上限夾緊；預設 0 維持既有行為。
     */
    fun layout(
        visibleArea: SurfaceArea?,
        stableArea: SurfaceArea?,
        viewWidth: Int,
        viewHeight: Int,
        surfaceWidth: Int,
        surfaceHeight: Int,
        density: Float,
        minBottomPaddingPx: Int = 0,
    ): CarViewportLayout? {
        val area = visibleArea?.takeUnless { it.isEmpty }
            ?: stableArea?.takeUnless { it.isEmpty }
            ?: return null
        val totalW = if (viewWidth > 0) viewWidth else surfaceWidth
        val totalH = if (viewHeight > 0) viewHeight else surfaceHeight
        if (totalW <= 0 || totalH <= 0) return null
        val rawLeft = area.left.coerceIn(0, totalW)
        val rawTop = area.top.coerceIn(0, totalH)
        val rawRight = (totalW - area.right).coerceIn(0, totalW - rawLeft)
        val rawBottom = (totalH - area.bottom).coerceIn(0, totalH - rawTop)

        // 右側保留真實可視邊界（含 Coolwalk 寬螢幕右側副卡片），確保自車置中於可視地圖卡且 Google Logo 不被推出畫面；
        // 左側剝離 Android Auto 浮動 ActionStrip / TravelEstimate 擠壓，僅保留極小系統安全邊距。
        val maxRightPad = (totalW * MAX_RIGHT_PADDING_RATIO).roundToInt()
        val right = rawRight.coerceAtMost(maxRightPad)
        val maxLeftByRatio = (totalW * MAX_LEFT_EDGE_PADDING_RATIO).roundToInt()
        val maxLeftByRemaining = (totalW - right - (totalW * MIN_USABLE_WIDTH_RATIO).roundToInt()).coerceAtLeast(0)
        val left = rawLeft.coerceAtMost(minOf(maxLeftByRatio, maxLeftByRemaining))

        // 垂直保留 Host 上下安全區（避開頂部橫幅／底部 TravelEstimate），但單邊限制上限防極端偏移。
        val maxVerticalPad = (totalH * MAX_VERTICAL_PADDING_RATIO).roundToInt()
        val top = rawTop.coerceAtMost(maxVerticalPad)
        val bottom = maxOf(rawBottom, minBottomPaddingPx.coerceAtLeast(0)).coerceAtMost(maxVerticalPad)

        return CarViewportLayout(
            padding = MapPadding(left, top, right, bottom),
            metrics = CarViewportMetrics(
                widthPx = totalW,
                heightPx = totalH,
                visibleWidthPx = totalW - left - right,
                visibleHeightPx = totalH - top - bottom,
                density = density,
            ),
        )
    }

    /**
     * 3D 前瞻偏置：上方 padding 加大 40% 可視高度，讓自車落在可視區下方約 30%。
     * 緊湊畫面需保留至少 240px 的置中區域，此時偏置逐步收斂、最低為可視高度的 1/3。
     */
    fun lookAheadPadding(base: MapPadding, mapHeightPx: Int, enabled: Boolean): MapPadding {
        if (!enabled) return base
        val visibleH = mapHeightPx - base.top - base.bottom
        if (visibleH <= 0) return base
        val cap = maxOf(visibleH - MIN_LOOK_AHEAD_REMAINDER_PX, visibleH / 3)
        val extraTop = (visibleH * LOOK_AHEAD_RATIO).roundToInt().coerceAtMost(cap)
        return base.copy(top = base.top + extraTop)
    }

    /** 雙指縮放倍率 → 地圖 zoom 增量（連續值，單次限制在 ±1 級） */
    fun zoomDeltaForScale(scaleFactor: Float): Float {
        if (scaleFactor.isNaN()) return 0f
        return ln(scaleFactor.coerceIn(0.5f, 2.0f)) / ln(2.0f)
    }

    /** 甩動速度（px/s，手指方向）→ 地圖平滑捲動距離（px） */
    fun flingScrollDistance(velocity: Float): Float =
        if (velocity.isNaN()) 0f else -velocity * FLING_SCALE
}

/**
 * v1.4.3：車機 viewport 診斷快照（純資料，供 Log 與手機診斷頁顯示）。
 * [expectedCenterXPx] 為依 [appliedPadding] 推得的自車預期水平中心；[vehicleScreenX]/[vehicleScreenY]
 * 為地圖投影實測的自車螢幕座標（無投影時為 null）。
 */
data class CarViewportDiagnosticSnapshot(
    val updatedAtMs: Long,
    val surfaceWidthPx: Int,
    val surfaceHeightPx: Int,
    val reportedDpi: Int,
    val effectiveDpi: Int,
    val density: Float,
    val viewWidthPx: Int,
    val viewHeightPx: Int,
    val rawVisibleArea: SurfaceArea?,
    val rawStableArea: SurfaceArea?,
    val appliedPadding: MapPadding,
    val expectedCenterXPx: Int,
    val cameraFollowActive: Boolean,
    val paddingSyncedAfterNavReady: Boolean,
    val targetZoom: Float?,
    val vehicleScreenX: Int?,
    val vehicleScreenY: Int?,
)
