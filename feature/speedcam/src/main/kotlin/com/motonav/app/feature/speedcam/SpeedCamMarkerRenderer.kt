package com.motonav.app.feature.speedcam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import com.motonav.app.core.model.CameraType
import kotlin.math.roundToInt

/**
 * 神盾風格共用視覺色票（ARGB Int），供車機 Bitmap 繪製與手機 Compose HUD 共用，確保日／夜／超速配色完全一致。
 */
object ShieldVisualTokens {
    const val DAY_SIGN_FILL: Int = 0xFFFFFFFF.toInt()
    const val DAY_SIGN_RING: Int = 0xFFD32F2F.toInt()
    const val DAY_SIGN_TEXT: Int = 0xFF111111.toInt()

    const val NIGHT_SIGN_FILL: Int = 0xFF1E242B.toInt()
    const val NIGHT_SIGN_RING: Int = 0xFFFF453A.toInt()
    const val NIGHT_SIGN_TEXT: Int = 0xFFFFFFFF.toInt()

    const val ALERTING_RING: Int = 0xFFFF5252.toInt()

    const val OVERSPEED_FILL: Int = 0xFFD50000.toInt()
    const val OVERSPEED_RING: Int = 0xFFFFEB3B.toInt()
    const val OVERSPEED_TEXT: Int = 0xFFFFFFFF.toInt()

    const val OVERSPEED_HUD_CARD_BG: Int = 0xFFC62828.toInt()
    const val OVERSPEED_SPEED_TEXT: Int = 0xFFFF1744.toInt()
    const val PASSED_SAFE_GREEN: Int = 0xFF2E7D32.toInt()

    const val BADGE_FIXED_BG: Int = 0xFF263238.toInt()
    const val BADGE_RED_LIGHT_BG: Int = 0xFF111111.toInt()
    const val BADGE_SECTION_BG: Int = 0xFF1976D2.toInt()

    /** v1.4.4：底部狀態列大號限速圓牌（日／夜一律高對比白底紅框黑字） */
    const val STATUS_BAR_DAY_SIGN_FILL: Int = 0xFFFFFFFF.toInt()
    const val STATUS_BAR_NIGHT_SIGN_FILL: Int = 0xFFF2F4F7.toInt()
    const val STATUS_BAR_DAY_SIGN_RING: Int = 0xFFD32F2F.toInt()
    const val STATUS_BAR_NIGHT_SIGN_RING: Int = 0xFFFF453A.toInt()
    const val STATUS_BAR_SIGN_TEXT: Int = 0xFF111111.toInt()

    const val LIGHT_RED: Int = 0xFFFF1744.toInt()
    const val LIGHT_YELLOW: Int = 0xFFFFC400.toInt()
    const val LIGHT_GREEN: Int = 0xFF00E676.toInt()
}

/**
 * 神盾風格測速照相標記與車機 Alert 圖示繪製器（符合 Android Auto VD-1 / MR-1 規範）：
 * - 地圖標記尺寸：一般 40 dp、接近警戒 44 dp、超速 48 dp（皆 ≥ 36 dp）
 * - 車機 Alert 圖示：64 dp（上限 192×192 px 避免 IPC 傳輸過大，不可套 tint）
 * - 右上角三類徽章：照相機（FIXED_SPEED）／三燈紅綠燈（RED_LIGHT）／雙向區間符號（SECTION_SPEED）
 * - 內建 LruCache(96) 避免頻繁重繪造成 GC 與 UI 卡頓
 */
class SpeedCamMarkerRenderer(
    private val density: Float,
) {
    constructor(context: Context) : this(context.resources.displayMetrics.density)

    private val cache = LruCache<String, Bitmap>(CACHE_SIZE)

    fun render(
        speedLimitKmh: Int,
        darkMode: Boolean,
        alerting: Boolean = false,
        overspeed: Boolean = false,
        isSectionSpeed: Boolean = false,
        cameraType: CameraType = if (isSectionSpeed) CameraType.SECTION_SPEED else CameraType.FIXED_SPEED,
    ): Bitmap {
        val effectiveType = if (cameraType == CameraType.FIXED_SPEED && isSectionSpeed) {
            CameraType.SECTION_SPEED
        } else {
            cameraType
        }
        val key = "m_${speedLimitKmh}_${darkMode}_${alerting}_${overspeed}_${effectiveType.name}"
        cache.get(key)?.let { return it }

        val sizeDp = when {
            overspeed -> 48f
            alerting -> 44f
            else -> 40f // 超過 36dp 最低要求
        }
        val sizePx = markerSizePx(sizeDp, density)
        val bitmap = drawShieldSignBitmap(
            sizePx = sizePx,
            speedLimitKmh = speedLimitKmh,
            cameraType = effectiveType,
            darkMode = darkMode,
            alerting = alerting,
            overspeed = overspeed,
            badgeStrokePx = (1.5f * density).coerceAtLeast(2f),
        )
        cache.put(key, bitmap)
        return bitmap
    }

    /**
     * 專供 Android Auto Alert.Builder.setIcon() 使用的 64 dp 神盾紅圈速限＋類型徽章圖示
     * （依裝置 density 計算，上限 192×192 px，避免車機 Binder IPC 過大）。
     */
    fun renderCarAlertIcon(
        speedLimitKmh: Int,
        cameraType: CameraType,
        darkMode: Boolean,
        overspeed: Boolean,
    ): Bitmap {
        val key = "a_${speedLimitKmh}_${darkMode}_${overspeed}_${cameraType.name}"
        cache.get(key)?.let { return it }

        val sizePx = (CAR_ALERT_ICON_DP * density)
            .roundToInt()
            .coerceIn(MIN_CAR_ALERT_PX, MAX_CAR_ALERT_PX)

        val bitmap = drawShieldSignBitmap(
            sizePx = sizePx,
            speedLimitKmh = speedLimitKmh,
            cameraType = cameraType,
            darkMode = darkMode,
            alerting = !overspeed,
            overspeed = overspeed,
            badgeStrokePx = (1.5f * density).coerceIn(2f, 4f),
        )
        cache.put(key, bitmap)
        return bitmap
    }

    /**
     * v1.4.4：底部狀態列左側大號限速圓牌（精確 [sizePx] × [sizePx]，與路程 X 取消鍵同直徑）。
     * 非超速：高對比白底＋粗紅框＋純黑粗字；超速：紅底＋亮黃框＋純白粗字；右上角皆附三類徽章。
     * 尺寸由呼叫端依 Surface 高度比例算出的像素值決定，不經 dp 換算。
     */
    fun renderStatusBarSign(
        sizePx: Int,
        speedLimitKmh: Int,
        cameraType: CameraType,
        darkMode: Boolean,
        overspeed: Boolean,
    ): Bitmap {
        val size = sizePx.coerceAtLeast(1)
        val key = "sb_${size}_${speedLimitKmh}_${cameraType.name}_${darkMode}_$overspeed"
        cache.get(key)?.let { return it }

        val colors = statusBarSignColors(darkMode = darkMode, overspeed = overspeed)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f
        val radius = size * STATUS_BAR_SIGN_RADIUS_RATIO
        val ringWidth = size * 0.11f

        canvas.drawCircle(
            cx,
            cy,
            radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.fill
                style = Paint.Style.FILL
            },
        )
        canvas.drawCircle(
            cx,
            cy,
            radius - ringWidth / 2f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.ring
                style = Paint.Style.STROKE
                strokeWidth = ringWidth
            },
        )

        val label = speedLimitKmh.toString()
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.text
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = if (label.length >= 3) size * 0.30f else size * 0.38f
        }
        val fm = textPaint.fontMetrics
        canvas.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)

        drawTypeBadge(
            canvas = canvas,
            sizePx = size,
            cameraType = cameraType,
            badgeStrokePx = (size * 0.03f).coerceAtLeast(1.5f),
        )
        cache.put(key, bitmap)
        return bitmap
    }

    private fun drawShieldSignBitmap(
        sizePx: Int,
        speedLimitKmh: Int,
        cameraType: CameraType,
        darkMode: Boolean,
        alerting: Boolean,
        overspeed: Boolean,
        badgeStrokePx: Float,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val cx = sizePx * 0.48f
        val cy = sizePx * 0.52f
        val radius = sizePx * 0.42f
        val strokeWidth = sizePx * 0.13f

        // 外圈微陰影
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (darkMode) Color.argb(140, 0, 0, 0) else Color.argb(90, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + sizePx * 0.03f, radius + strokeWidth * 0.35f, shadowPaint)

        // 內底色、外框與字色（日／夜／超速三套配色）
        val fillColor = when {
            overspeed -> ShieldVisualTokens.OVERSPEED_FILL
            darkMode -> ShieldVisualTokens.NIGHT_SIGN_FILL
            else -> ShieldVisualTokens.DAY_SIGN_FILL
        }
        val ringColor = when {
            overspeed -> ShieldVisualTokens.OVERSPEED_RING
            alerting -> ShieldVisualTokens.ALERTING_RING
            darkMode -> ShieldVisualTokens.NIGHT_SIGN_RING
            else -> ShieldVisualTokens.DAY_SIGN_RING
        }
        val textColor = when {
            overspeed -> ShieldVisualTokens.OVERSPEED_TEXT
            darkMode -> ShieldVisualTokens.NIGHT_SIGN_TEXT
            else -> ShieldVisualTokens.DAY_SIGN_TEXT
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ringColor
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        canvas.drawCircle(cx, cy, radius - strokeWidth * 0.45f, ringPaint)

        // 速限大數字
        val label = speedLimitKmh.toString()
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = if (label.length >= 3) sizePx * 0.31f else sizePx * 0.39f
        }
        val fontMetrics = textPaint.fontMetrics
        val baseline = cy - (fontMetrics.ascent + fontMetrics.descent) / 2f
        canvas.drawText(label, cx, baseline, textPaint)

        // 右上角類型小徽章（中心 (0.80w, 0.20h)、半徑 0.17w + 1.5dp 白色描邊）
        drawTypeBadge(
            canvas = canvas,
            sizePx = sizePx,
            cameraType = cameraType,
            badgeStrokePx = badgeStrokePx,
        )

        return bitmap
    }

    private fun drawTypeBadge(
        canvas: Canvas,
        sizePx: Int,
        cameraType: CameraType,
        badgeStrokePx: Float,
    ) {
        val bx = sizePx * 0.80f
        val by = sizePx * 0.20f
        val br = sizePx * 0.17f

        val bgColor = when (cameraType) {
            CameraType.FIXED_SPEED -> ShieldVisualTokens.BADGE_FIXED_BG
            CameraType.RED_LIGHT -> ShieldVisualTokens.BADGE_RED_LIGHT_BG
            CameraType.SECTION_SPEED -> ShieldVisualTokens.BADGE_SECTION_BG
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(bx, by, br, bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = badgeStrokePx
        }
        canvas.drawCircle(bx, by, br, borderPaint)

        when (cameraType) {
            CameraType.FIXED_SPEED -> {
                // 白色簡筆照相機剪影：機身矩形 + 頂部觀景窗 + 中央圓鏡頭
                val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.FILL
                }
                val body = RectF(bx - br * 0.52f, by - br * 0.28f, bx + br * 0.52f, by + br * 0.42f)
                canvas.drawRoundRect(body, br * 0.14f, br * 0.14f, whitePaint)
                val topCap = RectF(bx - br * 0.24f, by - br * 0.46f, bx + br * 0.24f, by - br * 0.24f)
                canvas.drawRoundRect(topCap, br * 0.08f, br * 0.08f, whitePaint)
                val lensBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = bgColor
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(bx, by + br * 0.07f, br * 0.22f, lensBg)
                canvas.drawCircle(bx, by + br * 0.07f, br * 0.10f, whitePaint)
            }
            CameraType.RED_LIGHT -> {
                // 垂直紅／黃／綠三燈紅綠燈圖示
                val dotR = br * 0.18f
                val spacing = br * 0.44f
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                p.color = ShieldVisualTokens.LIGHT_RED
                canvas.drawCircle(bx, by - spacing, dotR, p)
                p.color = ShieldVisualTokens.LIGHT_YELLOW
                canvas.drawCircle(bx, by, dotR, p)
                p.color = ShieldVisualTokens.LIGHT_GREEN
                canvas.drawCircle(bx, by + spacing, dotR, p)
            }
            CameraType.SECTION_SPEED -> {
                // 區間雙鏡點＋連接對準線（雙向區間意象）
                val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.STROKE
                    strokeWidth = (br * 0.18f).coerceAtLeast(1.5f)
                    strokeCap = Paint.Cap.ROUND
                }
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.FILL
                }
                val leftX = bx - br * 0.42f
                val rightX = bx + br * 0.42f
                canvas.drawLine(leftX, by, rightX, by, whitePaint)
                canvas.drawCircle(leftX, by, br * 0.18f, dotPaint)
                canvas.drawCircle(rightX, by, br * 0.18f, dotPaint)
            }
        }
    }

    /** v1.4.4：底部狀態列限速圓牌配色 */
    data class StatusBarSignColors(val fill: Int, val ring: Int, val text: Int)

    companion object {
        const val CACHE_SIZE: Int = 96

        /** v1.4.4：底部狀態列限速圓盤半徑 = 邊長 × 0.43 */
        const val STATUS_BAR_SIGN_RADIUS_RATIO: Float = 0.43f

        fun statusBarSignColors(darkMode: Boolean, overspeed: Boolean): StatusBarSignColors = when {
            overspeed -> StatusBarSignColors(
                fill = ShieldVisualTokens.OVERSPEED_FILL,
                ring = ShieldVisualTokens.OVERSPEED_RING,
                text = ShieldVisualTokens.OVERSPEED_TEXT,
            )
            darkMode -> StatusBarSignColors(
                fill = ShieldVisualTokens.STATUS_BAR_NIGHT_SIGN_FILL,
                ring = ShieldVisualTokens.STATUS_BAR_NIGHT_SIGN_RING,
                text = ShieldVisualTokens.STATUS_BAR_SIGN_TEXT,
            )
            else -> StatusBarSignColors(
                fill = ShieldVisualTokens.STATUS_BAR_DAY_SIGN_FILL,
                ring = ShieldVisualTokens.STATUS_BAR_DAY_SIGN_RING,
                text = ShieldVisualTokens.STATUS_BAR_SIGN_TEXT,
            )
        }
        const val CAR_ALERT_ICON_DP: Float = 64f
        const val MIN_MARKER_PX: Int = 72

        /** M3.1-T2：車機渲染 DPI 抬升後避免地圖標記過大（440 dpi × 48 dp = 132 px 仍在上限內） */
        const val MAX_MARKER_PX: Int = 144

        /** 地圖測速標記實際像素尺寸（夾在 [MIN_MARKER_PX, MAX_MARKER_PX]） */
        fun markerSizePx(sizeDp: Float, density: Float): Int =
            (sizeDp * density).roundToInt().coerceIn(MIN_MARKER_PX, MAX_MARKER_PX)
        const val MIN_CAR_ALERT_PX: Int = 96
        const val MAX_CAR_ALERT_PX: Int = 192
    }
}
