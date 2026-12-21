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
import kotlin.math.roundToInt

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
        val key = if (uniform) {
            Tile(PATH_COUNT + overlay, PATH_COUNT + overlay, overlay, base, ink, level)
        } else {
            Tile(index(minOf(top, limit.toFloat())), index(minOf(bottom, limit.toFloat())),
                overlay, base, ink, level)
        }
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

    private data class Tile(val top: Int, val bottom: Int, val radius: Int, val base: Int, val ink: Int, val level: Int) {
        val size = maxOf(extent(top), extent(bottom), radius)

        fun render(assets: AssetManager): Bitmap {
            val masks = atlas ?: ByteBuffer.wrap(assets.open("settings-corners.dat").use { it.readBytes() })
                .also { atlas = it }
            val side = 2 * size
            val pixels = IntArray(side * side)
            val back = IntArray(side) { 255 }
            val front = IntArray(side) { 255 }
            val upper = Mask(masks, top, extent(top))
            val lower = Mask(masks, bottom, extent(bottom))
            lower.skipTop()
            val shade = Mask(masks, PATH_COUNT + radius, radius)
            val alpha = level * 255 / 256
            for (row in 0 until side) {
                val distance = minOf(row, side - row - 1)
                val fill = if (row < size) upper else lower
                if (distance < fill.width) fill.read(back) else back.fill(255)
                if (distance < radius) shade.read(front)
                for (col in 0 until side) {
                    val inShade = distance < radius && minOf(col, side - col - 1) < radius
                    val a = back[col]
                    val b = if (inShade) front[col] else 255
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

    private class Mask(val data: ByteBuffer, index: Int, val width: Int) {
        private var pos = if (width == 0) 0 else HEADER + data.getInt((index - 1) * 4)
        private fun next() = data.get(pos++).toInt() and 255

        fun skipTop() {
            repeat(width) {
                val start = next()
                val left = next()
                val right = next()
                val end = next()
                pos += left - start + end - right
            }
        }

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
        private const val PATH_COUNT = 32 * 256 + (MAX_RADIUS - 32) * 32
        private const val HEADER = (PATH_COUNT + MAX_RADIUS) * 4
        private var atlas: ByteBuffer? = null
        private val cache = object : LruCache<Tile, Bitmap>(1024 * 1024) {
            override fun sizeOf(key: Tile, value: Bitmap) = value.byteCount
        }

        fun circleMask(assets: AssetManager, radius: Int): IntArray {
            val data = atlas ?: ByteBuffer.wrap(assets.open("settings-corners.dat").use { it.readBytes() })
                .also { atlas = it }
            val mask = Mask(data, PATH_COUNT + radius, radius)
            val side = radius * 2
            val row = IntArray(side)
            val coverage = IntArray(side * side)
            repeat(side) {
                mask.read(row)
                row.copyInto(coverage, it * side)
            }
            return coverage
        }

        private fun index(r: Float) = if (r <= 32) (r * 256).roundToInt() else 8192 + ((r - 32) * 32).roundToInt()
        private fun extent(i: Int) = when {
            i > PATH_COUNT -> i - PATH_COUNT
            i <= 8192 -> (i + 255) / 256
            else -> 32 + (i - 8192 + 31) / 32
        }
        private fun mul(a: Int, b: Int) = (a * b + 127) / 255
    }
}
