package com.motonav.app.core.navapi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.LruCache
import kotlin.math.roundToInt

/**
 * M3-T3：純 Canvas 向量繪製編號中途停靠點標記（1..5 紫藍圓底白邊白字），
 * 零外部圖檔相依，與終點紅針視覺明確區隔。
 */
class WaypointMarkerRenderer(
    private val density: Float,
) {
    constructor(context: Context) : this(context.resources.displayMetrics.density)

    private val cache = LruCache<Int, Bitmap>(12)

    fun render(stopNumber: Int): Bitmap {
        val number = stopNumber.coerceIn(1, 99)
        cache.get(number)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val sizePx = (30f * density).roundToInt().coerceIn(56, 120)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val radius = sizePx * 0.42f

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + sizePx * 0.04f, radius, shadowPaint)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = WAYPOINT_FILL_ARGB
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = (sizePx * 0.085f).coerceAtLeast(3f)
        }
        canvas.drawCircle(cx, cy, radius - borderPaint.strokeWidth * 0.4f, borderPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = sizePx * if (number >= 10) 0.40f else 0.48f
        }
        val fm = textPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(number.toString(), cx, baseline, textPaint)

        cache.put(number, bitmap)
        return bitmap
    }

    companion object {
        private val WAYPOINT_FILL_ARGB = Color.parseColor("#5E35B1")
    }
}
