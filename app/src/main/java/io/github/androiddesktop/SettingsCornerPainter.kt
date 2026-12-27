package io.github.androiddesktop

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import java.nio.ByteBuffer
import java.nio.IntBuffer
import kotlin.math.ceil

/** Reuse Qt Quick coverage, not precolored frames. Coordinates are physical pixels. */
internal class SettingsCornerPainter(private val assets: AssetManager) {
    private val paint = Paint().apply { isFilterBitmap = false }
    private val src = Rect()
    private val dst = Rect()

    fun draw(canvas: Canvas, bounds: Rect, top: Float, bottom: Float, radius: Float,
             base: Int, ink: Int, level: Int, uniform: Boolean = false): Boolean {
        val limit = minOf(bounds.width(), bounds.height()) / 2
        if (limit == 0 || minOf(limit.toFloat(), maxOf(top, bottom, radius)) > MAX_RADIUS) return false
        val overlay = minOf(radius.toInt(), limit)
        val key = Tile(minOf(top, limit.toFloat()), minOf(bottom, limit.toFloat()),
            overlay, base, ink, level, uniform)
        val n = key.size
        if (n == 0) return false
        val tile = cache[key] ?: key.render(assets).also { cache.put(key, it) }
        val left = bounds.left
        val right = bounds.right
        val upper = bounds.top
        val lower = bounds.bottom
        paint.color = settingsComposite(base, ink, level, pixmap = false)
        canvas.drawRect((left+n).toFloat(), upper.toFloat(), (right-n).toFloat(), lower.toFloat(), paint)
        canvas.drawRect(left.toFloat(), (upper+n).toFloat(), (left+n).toFloat(), (lower-n).toFloat(), paint)
        canvas.drawRect((right-n).toFloat(), (upper+n).toFloat(), right.toFloat(), (lower-n).toFloat(), paint)
        for (y in 0..1) {
            for (x in 0..1) {
                src.set(x*n, y*n, (x+1)*n, (y+1)*n)
                dst.set(src)
                dst.offsetTo(if (x == 0) left else right-n, if (y == 0) upper else lower-n)
                canvas.drawBitmap(tile, src, dst, paint)
            }
        }
        return true
    }

    private data class Tile(
        val top: Float, val bottom: Float, val radius: Int,
        val base: Int, val ink: Int, val level: Int, val uniform: Boolean,
    ) {
        val size = if (uniform) radius else maxOf(ceil(maxOf(top, bottom)).toInt(), radius)

        fun render(assets: AssetManager): Bitmap {
            val side = 2 * size
            val back = if (uniform) null else DesktopCoreNative.settingsCoverage(side, top, bottom)
            val pixels = IntArray(side * side)
            val front = IntArray(side)
            val shade = Mask(masks(assets), radius)
            val alpha = level * 255 / 256
            for (row in 0 until side) {
                val distance = minOf(row, side - row - 1)
                if (distance < radius) shade.read(front)
                for (col in 0 until side) {
                    val inShade = distance < radius && minOf(col, side - col - 1) < radius
                    val b = if (inShade) front[col] else 255
                    val a = back?.get(row * side + col) ?: b
                    val amount = if (inShade) alpha else level
                    val keep = 255 - mul(b, amount)
                    fun channel(shift: Int): Int {
                        val s = (ink ushr shift) and 255
                        val d = (base ushr shift) and 255
                        val over = if (inShade) mul(mul(s, b), amount) else (s * level + 127) / 256
                        return over + mul(mul(d, a), keep)
                    }
                    // Android ARGB_8888 native memory is premultiplied RGBA.
                    pixels[row * side + col] = ((255 - keep + mul(a, keep)) shl 24) or
                        (channel(0) shl 16) or (channel(8) shl 8) or channel(16)
                }
            }
            return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(IntBuffer.wrap(pixels))
            }
        }
    }

    private class Mask(val data: ByteBuffer, val width: Int) {
        private var pos = if (width == 0) 0 else HEADER + data.getInt((width - 1) * 4)
        private fun next() = data.get(pos++).toInt() and 255

        fun read(dst: IntArray) {
            val offset = dst.size - 2 * width
            val start = next()
            val split = next()
            val left = minOf(split, width)
            val right = (if (split > width) width else next()) + offset
            if (split > width) next()
            val end = next() + offset
            dst.fill(0, 0, start)
            for (x in start until left) dst[x] = next()
            dst.fill(255, left, right)
            for (x in right until end) dst[x] = next()
            dst.fill(0, end)
        }
    }

    companion object {
        private const val MAX_RADIUS = 112
        private const val HEADER = MAX_RADIUS * 4
        private var atlas: ByteBuffer? = null
        private val cache = object : LruCache<Tile, Bitmap>(1024 * 1024) {
            override fun sizeOf(key: Tile, value: Bitmap) = value.byteCount
        }

        private fun masks(assets: AssetManager) =
            atlas ?: ByteBuffer.wrap(assets.open("settings-corners.dat").use { it.readBytes() })
                .also { atlas = it }

        fun circleMask(assets: AssetManager, radius: Int): IntArray {
            val mask = Mask(masks(assets), radius)
            val side = radius * 2
            val row = IntArray(side)
            val coverage = IntArray(side * side)
            repeat(side) {
                mask.read(row)
                row.copyInto(coverage, it * side)
            }
            return coverage
        }

        // Match Qt's fixed-point channel product, including its rounding at the halfway boundary.
        private fun mul(a: Int, b: Int): Int {
            val value = a * b
            return (value + (value ushr 8) + 128) ushr 8
        }
    }
}
