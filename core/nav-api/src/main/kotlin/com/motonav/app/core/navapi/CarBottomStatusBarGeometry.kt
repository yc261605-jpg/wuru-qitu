package com.motonav.app.core.navapi

import kotlin.math.roundToInt

/**
 * v1.4.4：車機底部整合狀態列的精確像素版面（全部由 Surface 高度比例推得）。
 * 車機 VirtualDisplay 的渲染 DPI 被抬升至 320–440 dpi，若以 dp 換算會讓狀態列膨脹約 2.2 倍，
 * 因此所有尺寸、圓角與字級皆為像素值，字級請以 TypedValue.COMPLEX_UNIT_PX 套用。
 */
data class CarBottomBarLayout(
    val totalWidthPx: Int,
    val totalHeightPx: Int,
    val hasTrip: Boolean,
    val hasSpeedCam: Boolean,
    val showCancelButton: Boolean,
    val pillHeightPx: Int,
    val pillCornerRadiusPx: Float,
    /** 路程 X 取消鍵的圓形直徑 */
    val circleIconDiameterPx: Int,
    /**
     * v1.8.0：限速圓牌直徑＝X 鍵的 2 倍。圓牌底緣貼齊膠囊底緣、向上超出膠囊，
     * 不擠壓膠囊內的剩餘距離文字，也不會蓋到左側的時間／行程膠囊。
     */
    val speedSignDiameterPx: Int,
    val padStartPx: Int,
    val padEndPx: Int,
    val iconTextGapPx: Int,
    val primaryTextPx: Float,
    val secondaryTextPx: Float,
    val pillGapPx: Int,
    val barBottomMarginPx: Int,
    val logoClearancePx: Int,
    /** 狀態列可見時地圖底部至少保留的 padding（含 Google Logo 上移避讓）；隱藏時為 0 */
    val reservedMapBottomPaddingPx: Int,
    val barLeftPx: Int,
    val barRightPx: Int,
    val availableWidthPx: Int,
    val tripMaxWidthPx: Int,
    val speedCamMaxWidthPx: Int,
) {
    /** 底部 X 取消鍵點擊判定（圓形外接方框 + 14 px 熱區） */
    fun hitTestCancelButton(x: Float, y: Float): Boolean {
        if (!hasTrip || !showCancelButton) return false
        val r = circleIconDiameterPx / 2f
        val cx = barLeftPx + padStartPx + r
        val cy = totalHeightPx - barBottomMarginPx - pillHeightPx / 2f
        val reach = r + CANCEL_HIT_SLOP_PX
        return x in (cx - reach)..(cx + reach) && y in (cy - reach)..(cy + reach)
    }

    companion object {
        const val CANCEL_HIT_SLOP_PX: Float = 14f
    }
}

object CarBottomStatusBarGeometry {
    /** v1.8.0：限速圓牌相對 X 鍵的放大倍數 */
    const val SPEED_SIGN_SCALE: Int = 2
    private const val MAX_RESERVED_HEIGHT_RATIO: Float = 0.25f

    fun compute(
        totalW: Int,
        totalH: Int,
        visibleArea: SurfaceArea?,
        stableArea: SurfaceArea?,
        hasTrip: Boolean,
        hasSpeedCam: Boolean,
        showCancelButton: Boolean,
    ): CarBottomBarLayout {
        val w = totalW.coerceAtLeast(0)
        val h = totalH.coerceAtLeast(0)
        val pillHeightPx = (h * 0.084f).roundToInt().coerceIn(64, 104)
        val circleIconDiameterPx = (pillHeightPx * 0.78f).roundToInt()
        val padStartPx = (pillHeightPx * 0.14f).roundToInt()
        val padEndPx = (pillHeightPx * 0.24f).roundToInt()
        val iconTextGapPx = (pillHeightPx * 0.15f).roundToInt()
        val pillGapPx = (pillHeightPx * 0.18f).roundToInt().coerceIn(10, 20)
        val barBottomMarginPx = (h * 0.020f).roundToInt().coerceIn(12, 26)
        val logoClearancePx = (pillHeightPx * 0.14f).roundToInt().coerceIn(8, 16)
        // v1.8.0：圓牌 2 倍大；極小車機畫面（如 800×480）以「保留空間 ≤ 畫面高 25%」為上限微縮
        val maxSignForHeight = (h * MAX_RESERVED_HEIGHT_RATIO).toInt() - barBottomMarginPx - logoClearancePx
        val speedSignDiameterPx = minOf(circleIconDiameterPx * SPEED_SIGN_SCALE, maxSignForHeight)
            .coerceAtLeast(circleIconDiameterPx)
        // v1.8.0：狀態列可見時一律保留「放大圓牌」高度，測速出現／消失時地圖 padding 不跳動，Google Logo 不被圓牌蓋住
        val barTallestPx = maxOf(pillHeightPx, speedSignDiameterPx)
        val reserved = if (hasTrip || hasSpeedCam) barBottomMarginPx + barTallestPx + logoClearancePx else 0

        // 水平防重疊：右緣與 CarSurfaceGeometry.layout 同源（Coolwalk 右側副卡片前停住）
        val area = visibleArea?.takeUnless { it.isEmpty } ?: stableArea?.takeUnless { it.isEmpty }
        val rawRight = area?.let { (w - it.right).coerceIn(0, w) } ?: 0
        val clampedRight = rawRight.coerceAtMost((w * CarSurfaceGeometry.MAX_RIGHT_PADDING_RATIO).roundToInt())
        val mapCardRightPx = w - clampedRight
        val barLeftPx = (w * 0.013f).roundToInt().coerceIn(14, 28)
        val rightSafeMarginPx = (pillHeightPx * 1.05f).roundToInt().coerceIn(64, 108)
        val barRightPx = (mapCardRightPx - rightSafeMarginPx)
            .coerceAtLeast(barLeftPx + pillHeightPx * 3)
            .coerceAtMost(w)
        val availableWidthPx = (barRightPx - barLeftPx).coerceAtLeast(0)

        val tripMaxWidthPx: Int
        val speedCamMaxWidthPx: Int
        when {
            hasTrip && hasSpeedCam -> {
                tripMaxWidthPx = minOf((availableWidthPx * 0.40f).roundToInt(), (pillHeightPx * 4.4f).roundToInt())
                    .coerceAtLeast(0)
                speedCamMaxWidthPx = (availableWidthPx - tripMaxWidthPx - pillGapPx)
                    .coerceAtLeast(0)
                    .coerceAtMost((pillHeightPx * 6.5f).roundToInt())
            }
            hasTrip -> {
                tripMaxWidthPx = minOf(availableWidthPx, (pillHeightPx * 4.8f).roundToInt())
                speedCamMaxWidthPx = 0
            }
            hasSpeedCam -> {
                tripMaxWidthPx = 0
                speedCamMaxWidthPx = minOf(availableWidthPx, (pillHeightPx * 6.8f).roundToInt())
            }
            else -> {
                tripMaxWidthPx = 0
                speedCamMaxWidthPx = 0
            }
        }

        return CarBottomBarLayout(
            totalWidthPx = w,
            totalHeightPx = h,
            hasTrip = hasTrip,
            hasSpeedCam = hasSpeedCam,
            showCancelButton = showCancelButton,
            pillHeightPx = pillHeightPx,
            pillCornerRadiusPx = pillHeightPx / 2f,
            circleIconDiameterPx = circleIconDiameterPx,
            speedSignDiameterPx = speedSignDiameterPx,
            padStartPx = padStartPx,
            padEndPx = padEndPx,
            iconTextGapPx = iconTextGapPx,
            primaryTextPx = pillHeightPx * 0.295f,
            secondaryTextPx = pillHeightPx * 0.240f,
            pillGapPx = pillGapPx,
            barBottomMarginPx = barBottomMarginPx,
            logoClearancePx = logoClearancePx,
            reservedMapBottomPaddingPx = reserved,
            barLeftPx = barLeftPx,
            barRightPx = barRightPx,
            availableWidthPx = availableWidthPx,
            tripMaxWidthPx = tripMaxWidthPx,
            speedCamMaxWidthPx = speedCamMaxWidthPx,
        )
    }

    /** 依狀態列內容計算版面的便利多載 */
    fun compute(
        totalW: Int,
        totalH: Int,
        visibleArea: SurfaceArea?,
        stableArea: SurfaceArea?,
        state: CarBottomStatusBarState,
    ): CarBottomBarLayout = compute(
        totalW = totalW,
        totalH = totalH,
        visibleArea = visibleArea,
        stableArea = stableArea,
        hasTrip = state.trip != null,
        hasSpeedCam = state.speedCam != null,
        showCancelButton = state.trip?.showCancelButton == true,
    )
}
