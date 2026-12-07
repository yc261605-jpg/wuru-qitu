package com.motonav.app.core.navapi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import kotlin.math.roundToInt

/**
 * v1.5.0：無圓框高解析自車圖示引擎（附 LruCache(32)）；v1.5.1 依使用者回饋放大一倍。
 *
 * - 直式貼合尺寸：高 52dp（限制於 112..168 px）、寬 = 高 × 0.46；車機 density 2.75 → 66×143 px
 * - 以 `inScaled = false` 解碼寫實重機 PNG（drawable-nodpi，236×512）高品質縮繪；
 *   無 Context 或解碼失敗時降級為同尺寸的無圓框直式超跑向量剪影
 * - 絕對不畫圓盤底座或方向尖角：日間僅車身正下方 +1.5 px 極淡縱向橢圓接地陰影，
 *   夜間僅貼身縱向極微弱霓虹光暈
 * - 所有圖示皆朝正北（0°）繪製，車體中心即點陣圖中心（地圖 Marker anchor 0.5／0.5）
 * - [VehicleIconStyle.DEFAULT] 只供 Picker 預覽（地圖上改用系統原生箭頭）
 */
class VehicleIconRenderer private constructor(
    private val appContext: Context?,
    private val density: Float,
) {
    constructor(context: Context) : this(
        context.applicationContext ?: context,
        context.resources.displayMetrics.density,
    )

    constructor(density: Float) : this(null, density)

    private val cache = LruCache<String, Bitmap>(CACHE_MAX_ENTRIES)

    fun render(
        prefs: VehicleIconPreferences,
        darkMode: Boolean,
    ): Bitmap = render(
        style = prefs.style,
        color = prefs.color,
        darkMode = darkMode,
    )

    /** [color] 自 v1.5.0 起不影響繪製（寫實素材自帶配色），保留以相容既有呼叫端。 */
    @Suppress("UNUSED_PARAMETER")
    fun render(
        style: VehicleIconStyle,
        color: VehicleIconColor,
        darkMode: Boolean,
    ): Bitmap = renderAtHeight(style, darkMode, computeBikeHeightPx(density))

    /** 以指定高度繪製（Picker 大尺寸預覽用）；地圖一律走 [render] 的精巧尺寸。 */
    fun renderAtHeight(
        style: VehicleIconStyle,
        darkMode: Boolean,
        heightPx: Int,
    ): Bitmap {
        val h = heightPx.coerceAtLeast(1)
        val w = computeBikeWidthPx(h)
        val key = "${style.name}|$darkMode|${w}x$h"
        cache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawVehicle(Canvas(bitmap), w.toFloat(), h.toFloat(), style, darkMode)
        cache.put(key, bitmap)
        return bitmap
    }

    internal fun cacheHitCountForTest(): Int = cache.hitCount()

    /** 解碼寫實重機原始素材（236×512，未經密度縮放）；無 Context、DEFAULT 或解碼失敗回傳 null。 */
    internal fun loadBikeAsset(style: VehicleIconStyle): Bitmap? {
        val ctx = appContext ?: return null
        val resId = when (style) {
            VehicleIconStyle.PURPLE_CARBON_MOTO -> R.drawable.ic_vehicle_purple_carbon
            VehicleIconStyle.RED_TITANIUM_MOTO -> R.drawable.ic_vehicle_red_titanium
            VehicleIconStyle.DEFAULT -> return null
        }
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeResource(ctx.resources, resId, options) }
            .getOrNull()
            ?.takeIf { it.width > 0 && it.height > 0 }
    }

    private fun drawVehicle(
        canvas: Canvas,
        w: Float,
        h: Float,
        style: VehicleIconStyle,
        darkMode: Boolean,
    ) {
        if (style == VehicleIconStyle.DEFAULT) {
            drawElectricArrow(canvas, w, h)
            return
        }
        if (darkMode) {
            drawNeonGlow(canvas, w, h, style)
        } else {
            drawGroundShadow(canvas, w, h)
        }
        val asset = loadBikeAsset(style)
        if (asset != null) {
            drawAssetHighQuality(canvas, asset, w, h)
        } else {
            drawVectorSportBike(canvas, w, h, style)
        }
    }

    /** 逐次減半縮小再雙線性繪入，避免 512 → 143 px 一次縮放的鋸齒與閃爍。 */
    private fun drawAssetHighQuality(canvas: Canvas, asset: Bitmap, w: Float, h: Float) {
        var src = asset
        while (src.height / 2 >= h.roundToInt() && src.width / 2 >= 1) {
            val next = Bitmap.createScaledBitmap(src, src.width / 2, src.height / 2, true)
            if (src !== asset) src.recycle()
            src = next
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(src, null, RectF(0f, 0f, w, h), paint)
        if (src !== asset) src.recycle()
        asset.recycle()
    }

    /** 日間：車身正下方 +1.5 px 極淡縱向橢圓接地陰影（#48000000 → 透明）。 */
    private fun drawGroundShadow(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.5f + SHADOW_OFFSET_PX
        drawVerticalGlow(canvas, cx, cy, w * 0.44f, h * 0.48f, DAY_SHADOW_COLOR, 0.55f)
    }

    /** 夜間：貼身縱向極微弱霓虹光暈（非圓框）。 */
    private fun drawNeonGlow(canvas: Canvas, w: Float, h: Float, style: VehicleIconStyle) {
        val color = if (style == VehicleIconStyle.RED_TITANIUM_MOTO) NIGHT_GLOW_RED else NIGHT_GLOW_PURPLE_CARBON
        drawVerticalGlow(canvas, w * 0.5f, h * 0.5f, w * 0.50f, h * 0.50f, color, 0.62f)
    }

    private fun drawVerticalGlow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        argb: Int,
        solidStop: Float,
    ) {
        val transparent = argb and 0x00FFFFFF
        val gradient = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(argb, argb, transparent),
            floatArrayOf(0f, solidStop, 1f),
            Shader.TileMode.CLAMP,
        )
        gradient.setLocalMatrix(
            Matrix().apply {
                setScale(rx, ry)
                postTranslate(cx, cy)
            },
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = gradient
        }
        canvas.drawOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), paint)
    }

    /** 降級：無圓框直式超跑俯視向量剪影（以 0..1 正規化座標繪於 w×h 直式畫布）。 */
    private fun drawVectorSportBike(canvas: Canvas, w: Float, h: Float, style: VehicleIconStyle) {
        val red = style == VehicleIconStyle.RED_TITANIUM_MOTO
        val bodyColor = if (red) Color.parseColor("#E53935") else Color.parseColor("#8E24AA")
        val accentColor = if (red) Color.parseColor("#CFD8DC") else Color.parseColor("#1C1F26")
        val lightColor = if (red) Color.WHITE else Color.parseColor("#7CF4FF")
        val tailColor = if (red) Color.parseColor("#FF5252") else Color.parseColor("#E040FB")
        val dark = Color.parseColor("#111318")

        fun x(u: Float) = w * u
        fun y(v: Float) = h * v
        fun rect(u0: Float, v0: Float, u1: Float, v1: Float) = RectF(x(u0), y(v0), x(u1), y(v1))
        val corner = w * 0.10f

        // 前後輪
        canvas.drawRoundRect(rect(0.39f, 0.03f, 0.61f, 0.20f), corner, corner, fillPaint(dark))
        canvas.drawRoundRect(rect(0.35f, 0.70f, 0.65f, 0.97f), corner, corner, fillPaint(dark))

        // 分離把
        canvas.drawLine(x(0.06f), y(0.27f), x(0.94f), y(0.27f), strokePaint(dark, (w * 0.08f).coerceAtLeast(1.5f)))

        // 整流罩＋收腰油箱＋尖尾
        val body = Path().apply {
            moveTo(x(0.50f), y(0.04f))
            lineTo(x(0.80f), y(0.16f))
            lineTo(x(0.86f), y(0.30f))
            lineTo(x(0.74f), y(0.46f))
            lineTo(x(0.70f), y(0.62f))
            lineTo(x(0.62f), y(0.78f))
            lineTo(x(0.50f), y(0.82f))
            lineTo(x(0.38f), y(0.78f))
            lineTo(x(0.30f), y(0.62f))
            lineTo(x(0.26f), y(0.46f))
            lineTo(x(0.14f), y(0.30f))
            lineTo(x(0.20f), y(0.16f))
            close()
        }
        canvas.drawPath(body, fillPaint(bodyColor))
        canvas.drawPath(body, strokePaint(dark, (w * 0.04f).coerceAtLeast(1f)))

        // 深色風鏡
        val shield = Path().apply {
            moveTo(x(0.50f), y(0.07f))
            lineTo(x(0.66f), y(0.18f))
            lineTo(x(0.34f), y(0.18f))
            close()
        }
        canvas.drawPath(shield, fillPaint(dark))

        // 油箱飾板、坐墊、雙眼頭燈、尾燈
        canvas.drawRoundRect(rect(0.36f, 0.31f, 0.64f, 0.46f), corner, corner, fillPaint(accentColor))
        canvas.drawRoundRect(rect(0.38f, 0.48f, 0.62f, 0.70f), corner, corner, fillPaint(dark))
        canvas.drawOval(rect(0.30f, 0.12f, 0.40f, 0.16f), fillPaint(lightColor))
        canvas.drawOval(rect(0.60f, 0.12f, 0.70f, 0.16f), fillPaint(lightColor))
        canvas.drawRoundRect(rect(0.42f, 0.75f, 0.58f, 0.79f), corner, corner, fillPaint(tailColor))
    }

    /** DEFAULT（僅 Picker 預覽）：精簡電光藍箭頭，無圓框。 */
    private fun drawElectricArrow(canvas: Canvas, w: Float, h: Float) {
        val path = Path().apply {
            moveTo(w * 0.50f, h * 0.22f)
            lineTo(w * 0.94f, h * 0.78f)
            lineTo(w * 0.50f, h * 0.64f)
            lineTo(w * 0.06f, h * 0.78f)
            close()
        }
        canvas.drawPath(path, fillPaint(ELECTRIC_BLUE))
        canvas.drawPath(path, strokePaint(Color.WHITE, (w * 0.06f).coerceAtLeast(1.5f)))
    }

    private fun fillPaint(argb: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = argb
        style = Paint.Style.FILL
    }

    private fun strokePaint(argb: Int, widthPx: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = argb
        style = Paint.Style.STROKE
        strokeWidth = widthPx
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    companion object {
        private const val CACHE_MAX_ENTRIES: Int = 32

        /** v1.5.1：依使用者回饋精準放大一倍（車機 2.75x 由 33×72 → 66×143 px） */
        const val BIKE_HEIGHT_DP: Float = 52f
        const val MIN_HEIGHT_PX: Int = 112
        const val MAX_HEIGHT_PX: Int = 168
        const val BIKE_ASPECT_RATIO: Float = 0.46f
        private const val MIN_WIDTH_PX: Int = 28

        /** 日間接地陰影相對車身中心的下移量 */
        const val SHADOW_OFFSET_PX: Float = 1.5f

        const val DAY_SHADOW_COLOR: Int = 0x48000000
        const val NIGHT_GLOW_PURPLE_CARBON: Int = 0x3000E5FF
        const val NIGHT_GLOW_RED: Int = 0x30FF3B30
        private const val ELECTRIC_BLUE: Int = 0xFF00A8FF.toInt()

        fun computeBikeHeightPx(density: Float): Int =
            (BIKE_HEIGHT_DP * density).roundToInt().coerceIn(MIN_HEIGHT_PX, MAX_HEIGHT_PX)

        fun computeBikeWidthPx(heightPx: Int): Int =
            (heightPx * BIKE_ASPECT_RATIO).roundToInt().coerceAtLeast(MIN_WIDTH_PX)
    }
}
