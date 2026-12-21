package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.roundToInt

/** ConnectedRect's symmetric arc pairs, following Qt Quick 6.10's smooth geometry. */
internal class SettingsNavCorners(private val density: Float) {
    private val paint = Paint().apply { isFilterBitmap = false }
    private var upper = 0f
    private var lower = 0f

    fun setRadii(top: Float, bottom: Float) {
        upper = top
        lower = bottom
    }

    fun draw(canvas: Canvas, bounds: Rect, fill: Int, backdrop: Int) {
        val limit = minOf(bounds.width(), bounds.height()) / 2
        if (limit <= 0) return
        val top = tile(upper.coerceIn(0f, limit.toFloat()), fill, backdrop)
        val bottom = if (upper == lower) top else tile(lower.coerceIn(0f, limit.toFloat()), fill, backdrop)
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        paint.color = fill
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        val start = top?.height?.toFloat() ?: 0f
        val end = height - (bottom?.height ?: 0)
        canvas.drawRect(0f, start, width, end, paint)
        if (top != null) pair(canvas, top, width)
        if (bottom != null) {
            canvas.translate(0f, height)
            canvas.scale(1f, -1f)
            pair(canvas, bottom, width)
        }
        canvas.restore()
    }

    private fun pair(canvas: Canvas, tile: Bitmap, width: Float) {
        val side = tile.width.toFloat()
        canvas.drawRect(side, 0f, width - side, side, paint)
        canvas.drawBitmap(tile, 0f, 0f, paint)
        canvas.save()
        canvas.translate(width, 0f)
        canvas.scale(-1f, 1f)
        canvas.drawBitmap(tile, 0f, 0f, paint)
        canvas.restore()
    }

    private fun tile(radius: Float, fill: Int, backdrop: Int): Bitmap? {
        if (radius <= 0f) return null
        val segments = ceil(radius / density * PI / 6).toInt().coerceIn(3, 18)
        val key = Corner(radius, segments, fill, backdrop)
        return tiles[key] ?: key.render().also { tiles.put(key, it) }
    }

    private data class Corner(val radius: Float, val segments: Int, val fill: Int, val backdrop: Int) {
        fun render(): Bitmap {
            val n = ceil(radius).toInt()
            val pixels = IntArray(n * n)
            val points = DoubleArray(segments + 1) { i ->
                val position = radius * (1.0 - cos(i * PI / (2 * segments)))
                round(position * 256) / 256
            }
            // The inner and outer edges move by half a pixel on both axes.
            // A diagonal x-y=constant therefore crosses a single linear ramp.
            for (i in 0 until segments) {
                val x = points[i]
                val start = x - points[segments - i]
                val end = points[i + 1] - points[segments - i - 1]
                for (diagonal in ceil(start).toInt() until ceil(end).toInt()) {
                    val cross = x + (diagonal - start) * (points[i + 1] - x) / (end - start)
                    val col = cross.toInt()
                    val row = col - diagonal
                    if (row !in 0 until n || col !in 0 until n) continue
                    val index = row * n + col
                    pixels[index] = blend(1.0 - (cross - col))
                    if (col + 1 < n && pixels[index + 1] == 0) pixels.fill(fill, index + 1, (row + 1) * n)
                }
            }
            return Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888).apply {
                density = Bitmap.DENSITY_NONE
            }
        }

        private fun blend(coverage: Double): Int {
            val alpha = (255 * coverage).roundToInt()
            if (Color.alpha(backdrop) != 255) return (fill and 0xffffff) or (alpha shl 24)
            fun channel(shift: Int): Int {
                val fg = fill ushr shift and 255
                val bg = backdrop ushr shift and 255
                return ((fg * coverage).roundToInt() + (bg * (255 - alpha) + 127) / 255).coerceAtMost(255)
            }
            return Color.rgb(channel(16), channel(8), channel(0))
        }
    }

    private companion object {
        val tiles = object : LruCache<Corner, Bitmap>(1024 * 1024) {
            override fun sizeOf(key: Corner, value: Bitmap) = value.byteCount
        }
    }
}
