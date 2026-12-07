package com.motonav.app.feature.speedcam

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.motonav.app.core.navapi.CarBottomBarLayout
import com.motonav.app.core.navapi.CarBottomStatusBarState
import com.motonav.app.core.navapi.CarSpeedCamStatus
import com.motonav.app.core.navapi.CarTripStatus
import kotlin.math.roundToInt

/**
 * v1.4.4：車機底部整合狀態列（navsdk / fallback 雙變體 Presentation Overlay 共用）。
 * - 左：時間路程膠囊（圓形 X 取消鍵＋剩餘時間／抵達時刻·剩餘距離）
 * - 右：測速膠囊（大號限速圓牌＋倒數／區間均速），X 鍵與限速圓牌嚴格同直徑
 * 所有尺寸由 [CarBottomBarLayout] 提供精確像素，字級一律 COMPLEX_UNIT_PX（不可用 dp，VirtualDisplay DPI 已抬升）。
 * 實際點擊由渲染器的 SurfaceCallback.onClick 以 [CarBottomBarLayout.hitTestCancelButton] 判定。
 */
class CarBottomStatusBarView(
    context: Context,
    private val markerRenderer: SpeedCamMarkerRenderer = SpeedCamMarkerRenderer(context),
) : FrameLayout(context) {

    private var currentState: CarBottomStatusBarState? = null
    private var currentLayout: CarBottomBarLayout? = null

    internal val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM or Gravity.START
        // v1.8.0：放大的限速圓牌會向上超出膠囊
        clipChildren = false
        clipToPadding = false
    }

    internal val tripPill = createPill(context)
    internal val cancelIcon = ImageView(context).apply {
        setImageDrawable(CancelCircleDrawable())
        scaleType = ImageView.ScaleType.FIT_XY
    }
    internal val tripPrimary = createText(context, bold = true)
    internal val tripSecondary = createText(context, bold = false)
    private val tripTexts = createTextColumn(context, tripPrimary, tripSecondary)

    internal val speedCamPill = createPill(context)
    internal val speedSignIcon = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
    }
    internal val speedPrimary = createText(context, bold = true)
    internal val speedSecondary = createText(context, bold = false)
    private val speedTexts = createTextColumn(context, speedPrimary, speedSecondary)

    init {
        clipChildren = false
        speedCamPill.clipChildren = false
        speedCamPill.clipToPadding = false
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        tripPill.addView(cancelIcon)
        tripPill.addView(tripTexts)
        speedCamPill.addView(speedSignIcon)
        speedCamPill.addView(speedTexts)
        row.addView(tripPill)
        row.addView(speedCamPill)
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        visibility = View.GONE
    }

    /** 套用新內容；結構相等時直接略過，避免每秒倒數重複重繪 */
    fun applyState(state: CarBottomStatusBarState) {
        if (state == currentState) return
        currentState = state
        render()
    }

    /** 套用新版面（精確像素）；相等時直接略過 */
    fun applyLayout(layout: CarBottomBarLayout) {
        if (layout == currentLayout) return
        currentLayout = layout
        render()
    }

    internal fun currentStateForTest(): CarBottomStatusBarState? = currentState

    private fun render() {
        val state = currentState
        if (state == null || !state.isVisible) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        val layout = currentLayout
        val trip = state.trip
        val speedCam = state.speedCam

        if (trip != null) {
            tripPill.visibility = View.VISIBLE
            bindTrip(trip, state.darkMode)
        } else {
            tripPill.visibility = View.GONE
        }
        if (speedCam != null) {
            speedCamPill.visibility = View.VISIBLE
            bindSpeedCam(speedCam, state.darkMode, layout?.speedSignDiameterPx)
        } else {
            speedCamPill.visibility = View.GONE
        }
        if (layout != null) applyGeometry(layout, trip, speedCam, state.darkMode)
    }

    private fun bindTrip(trip: CarTripStatus, darkMode: Boolean) {
        tripPrimary.text = trip.primaryText
        tripSecondary.text = trip.secondaryText
        tripSecondary.visibility = if (trip.secondaryText.isEmpty()) View.GONE else View.VISIBLE
        cancelIcon.visibility = if (trip.showCancelButton) View.VISIBLE else View.GONE
        tripPrimary.setTextColor(PRIMARY_TEXT)
        tripSecondary.setTextColor(SECONDARY_TEXT)
        styleBackground(tripPill.background as GradientDrawable, darkMode, overspeed = false, cornerPx = null)
    }

    private fun bindSpeedCam(status: CarSpeedCamStatus, darkMode: Boolean, signSizePx: Int?) {
        speedPrimary.text = status.primaryText
        speedSecondary.text = status.secondaryText
        speedSecondary.visibility = if (status.secondaryText.isEmpty()) View.GONE else View.VISIBLE
        speedPrimary.setTextColor(PRIMARY_TEXT)
        speedSecondary.setTextColor(if (status.isOverspeed) OVERSPEED_SECONDARY_TEXT else SECONDARY_TEXT)
        styleBackground(speedCamPill.background as GradientDrawable, darkMode, status.isOverspeed, cornerPx = null)
        if (signSizePx != null && signSizePx > 0) {
            speedSignIcon.setImageBitmap(
                markerRenderer.renderStatusBarSign(
                    sizePx = signSizePx,
                    speedLimitKmh = status.speedLimitKmh,
                    cameraType = status.cameraType,
                    darkMode = darkMode,
                    overspeed = status.isOverspeed,
                ),
            )
        }
    }

    private fun applyGeometry(
        layout: CarBottomBarLayout,
        trip: CarTripStatus?,
        speedCam: CarSpeedCamStatus?,
        darkMode: Boolean,
    ) {
        (row.layoutParams as LayoutParams).apply {
            width = LayoutParams.WRAP_CONTENT
            height = layout.pillHeightPx
            gravity = Gravity.BOTTOM or Gravity.START
            leftMargin = layout.barLeftPx
            bottomMargin = layout.barBottomMarginPx
        }.also { row.layoutParams = it }

        val d = layout.circleIconDiameterPx
        tripPill.setPadding(layout.padStartPx, 0, layout.padEndPx, 0)
        speedCamPill.setPadding(layout.padStartPx, 0, layout.padEndPx, 0)
        tripPill.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, layout.pillHeightPx)
        speedCamPill.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            layout.pillHeightPx,
        ).apply { leftMargin = if (trip != null) layout.pillGapPx else 0 }

        cancelIcon.layoutParams = LinearLayout.LayoutParams(d, d)
        // v1.8.0：限速圓牌 2 倍大，底緣貼齊膠囊底緣、向上超出膠囊（不撐高膠囊、不擠壓文字）
        val sign = layout.speedSignDiameterPx
        speedSignIcon.layoutParams = LinearLayout.LayoutParams(sign, sign).apply { gravity = Gravity.BOTTOM }

        val showCancel = trip?.showCancelButton == true
        val tripIconSpace = if (showCancel) d + layout.iconTextGapPx else 0
        (tripTexts.layoutParams as LinearLayout.LayoutParams).leftMargin = if (showCancel) layout.iconTextGapPx else 0
        (speedTexts.layoutParams as LinearLayout.LayoutParams).leftMargin = layout.iconTextGapPx
        val tripTextMax = (layout.tripMaxWidthPx - layout.padStartPx - layout.padEndPx - tripIconSpace).coerceAtLeast(0)
        val speedTextMax =
            (layout.speedCamMaxWidthPx - layout.padStartPx - layout.padEndPx - sign - layout.iconTextGapPx).coerceAtLeast(0)
        listOf(tripPrimary, tripSecondary).forEach { it.maxWidth = tripTextMax }
        listOf(speedPrimary, speedSecondary).forEach { it.maxWidth = speedTextMax }

        listOf(tripPrimary, speedPrimary).forEach {
            it.setTextSize(TypedValue.COMPLEX_UNIT_PX, layout.primaryTextPx)
        }
        listOf(tripSecondary, speedSecondary).forEach {
            it.setTextSize(TypedValue.COMPLEX_UNIT_PX, layout.secondaryTextPx)
        }

        styleBackground(tripPill.background as GradientDrawable, darkMode, false, layout.pillCornerRadiusPx)
        styleBackground(
            speedCamPill.background as GradientDrawable,
            darkMode,
            speedCam?.isOverspeed == true,
            layout.pillCornerRadiusPx,
        )
        (cancelIcon.drawable as? CancelCircleDrawable)?.crossStrokePx = (d * 0.045f).coerceAtLeast(2f)
        row.requestLayout()
    }

    private fun styleBackground(bg: GradientDrawable, darkMode: Boolean, overspeed: Boolean, cornerPx: Float?) {
        val colors = pillColors(darkMode, overspeed)
        bg.setColor(colors.fill)
        if (colors.strokeWidthPx > 0f) {
            bg.setStroke(colors.strokeWidthPx.roundToInt().coerceAtLeast(1), colors.stroke)
        } else {
            bg.setStroke(0, 0)
        }
        cornerPx?.let { bg.cornerRadius = it }
    }

    /** 膠囊配色（日／夜／超速） */
    data class PillColors(val fill: Int, val stroke: Int, val strokeWidthPx: Float)

    /** 圓形底＋置中抗鋸齒 X */
    internal class CancelCircleDrawable : Drawable() {
        var crossStrokePx: Float = 3f
            set(value) {
                field = value
                invalidateSelf()
            }
        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CANCEL_CIRCLE
            style = Paint.Style.FILL
        }
        private val circleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CANCEL_CIRCLE_STROKE
            style = Paint.Style.STROKE
            strokeWidth = CANCEL_CIRCLE_STROKE_WIDTH_PX
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CANCEL_CROSS
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val r = minOf(b.width(), b.height()) / 2f
            if (r <= 0f) return
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            canvas.drawCircle(cx, cy, r, circlePaint)
            // 青色細描邊（內縮半個線寬，直徑仍為 70 px，不超出 bounds）
            canvas.drawCircle(cx, cy, r - CANCEL_CIRCLE_STROKE_WIDTH_PX / 2f, circleStrokePaint)
            val arm = r * 0.36f
            crossPaint.strokeWidth = crossStrokePx
            canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, crossPaint)
            canvas.drawLine(cx - arm, cy + arm, cx + arm, cy - arm, crossPaint)
        }

        override fun setAlpha(alpha: Int) {
            circlePaint.alpha = alpha
            circleStrokePaint.alpha = alpha
            crossPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            circlePaint.colorFilter = colorFilter
            circleStrokePaint.colorFilter = colorFilter
            crossPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        // v1.5.0 賽博碳纖配色：深藍黑膠囊＋青色霓虹描邊
        const val DAY_PILL_FILL: Int = 0xF210141C.toInt()
        const val NIGHT_PILL_FILL: Int = 0xEE10141C.toInt()
        const val DAY_PILL_STROKE: Int = 0xCC00E5FF.toInt()
        const val NIGHT_PILL_STROKE: Int = 0xB300E5FF.toInt()
        const val PILL_STROKE_WIDTH_PX: Float = 2f
        const val DAY_OVERSPEED_PILL_FILL: Int = 0xF2C62828.toInt()
        const val NIGHT_OVERSPEED_PILL_FILL: Int = 0xF2B71C1C.toInt()
        const val OVERSPEED_PILL_STROKE: Int = 0xFFFFEB3B.toInt()
        const val OVERSPEED_PILL_STROKE_WIDTH_PX: Float = 2.5f
        const val PRIMARY_TEXT: Int = 0xFFFFFFFF.toInt()
        const val SECONDARY_TEXT: Int = 0xFF5CEBFF.toInt()
        const val OVERSPEED_SECONDARY_TEXT: Int = 0xFFFFF176.toInt()
        const val CANCEL_CIRCLE: Int = 0xFF1A2230.toInt()
        const val CANCEL_CIRCLE_STROKE: Int = 0x8000E5FF.toInt()
        const val CANCEL_CIRCLE_STROKE_WIDTH_PX: Float = 1.5f
        const val CANCEL_CROSS: Int = 0xFFFFFFFF.toInt()

        fun pillColors(darkMode: Boolean, overspeed: Boolean): PillColors = when {
            overspeed -> PillColors(
                fill = if (darkMode) NIGHT_OVERSPEED_PILL_FILL else DAY_OVERSPEED_PILL_FILL,
                stroke = OVERSPEED_PILL_STROKE,
                strokeWidthPx = OVERSPEED_PILL_STROKE_WIDTH_PX,
            )
            darkMode -> PillColors(fill = NIGHT_PILL_FILL, stroke = NIGHT_PILL_STROKE, strokeWidthPx = PILL_STROKE_WIDTH_PX)
            else -> PillColors(fill = DAY_PILL_FILL, stroke = DAY_PILL_STROKE, strokeWidthPx = PILL_STROKE_WIDTH_PX)
        }

        private fun createPill(context: Context): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(DAY_PILL_FILL)
            }
        }

        private fun createText(context: Context, bold: Boolean): TextView = TextView(context).apply {
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (bold) PRIMARY_TEXT else SECONDARY_TEXT)
        }

        private fun createTextColumn(context: Context, primary: TextView, secondary: TextView): LinearLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                addView(primary)
                addView(secondary)
            }
    }
}
