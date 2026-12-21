package io.github.androiddesktop

import android.content.res.AssetManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import kotlin.math.roundToInt

/** SearchAnchor has an inset stroke. Qt rasterizes its corners before applying
 * opacity, while its straight spans use the original color at the current opacity. */
internal class SettingsSearchHighlight(
    assets: AssetManager,
    private val ink: Int,
    private val radius: Int,
    private val stroke: Int,
) : ColorDrawable() {
    private val side = 2 * radius
    private class Run(val x: Int, val y: Int, val pixel: Int) {
        var width = 1
        var color = 0
    }

    private val runs = ArrayList<Run>()
    private val paint = Paint()
    private var fill = 0
    private var border = 0
    private var last = -1

    init {
        val inside = radius - stroke
        val outer = SettingsCornerPainter.circleMask(assets, radius)
        val inner = SettingsCornerPainter.circleMask(assets, inside)
        for (y in 0 until side) {
            for (x in 0 until side) {
                val a = outer[y * side + x]
                if (a == 0) continue
                val b = if (x in stroke until side - stroke && y in stroke until side - stroke)
                    inner[(y - stroke) * inside * 2 + x - stroke] else 0
                fun channel(value: Int): Int {
                    val edge = mul(a, (value * 0.38).roundToInt())
                    return mul(edge, 255 - b) + mul(b, (value * 0.10).roundToInt())
                }
                val pixel = android.graphics.Color.argb(channel(255), channel(ink shr 16 and 255),
                    channel(ink shr 8 and 255), channel(ink and 255))
                val previous = runs.lastOrNull()
                if (x != radius && previous != null && previous.pixel == pixel &&
                    previous.y == y && previous.x + previous.width == x) {
                    previous.width++
                } else runs.add(Run(x, y, pixel))
            }
        }
    }

    private fun mul(value: Int, factor: Int) = (value * factor + 127) / 255

    private fun span(alpha: Double): Int {
        val a = (255 * alpha).roundToInt()
        if (a == 0) return 0
        fun channel(shift: Int) = (((ink shr shift and 255) * alpha).roundToInt() * 255 + a / 2) / a
        return android.graphics.Color.argb(a, channel(16), channel(8), channel(0))
    }

    fun intensity(level: Int) {
        if (level == last) return
        last = level
        fill = span(0.10 * level / 256)
        border = span(0.38 * level / 256)
        val scale = level * 255 / 256
        for (run in runs) {
            val pixel = run.pixel
            val a = mul(pixel ushr 24, scale)
            fun channel(shift: Int) = (mul(pixel shr shift and 255, scale) * 255 + a / 2) / a
            run.color = if (a == 0) 0 else android.graphics.Color.argb(a, channel(16), channel(8), channel(0))
        }
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        if (last <= 0) return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val r = radius.toFloat()
        val s = stroke.toFloat()
        paint.color = fill
        canvas.drawRect(r, s, w - r, h - s, paint)
        canvas.drawRect(s, r, r, h - r, paint)
        canvas.drawRect(w - r, r, w - s, h - r, paint)
        paint.color = border
        canvas.drawRect(r, 0f, w - r, s, paint)
        canvas.drawRect(r, h - s, w - r, h, paint)
        canvas.drawRect(0f, r, s, h - r, paint)
        canvas.drawRect(w - s, r, w, h - r, paint)
        // Match the straight spans' source-over rounding, including at the seams.
        for (run in runs) {
            if (run.color == 0) continue
            val left = if (run.x < radius) run.x.toFloat() else w - side + run.x
            val top = if (run.y < radius) run.y.toFloat() else h - side + run.y
            paint.color = run.color
            canvas.drawRect(left, top, left + run.width, top + 1f, paint)
        }
    }
}
