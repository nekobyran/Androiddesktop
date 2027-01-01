package io.github.androiddesktop.media

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Normalized coordinates before EXIF, rotation, mirroring and cropping. */
data class ImageSample(val x: Float, val y: Float) {
    init {
        require(x in 0f..1f && y in 0f..1f)
    }
}

data class ImageCutout(
    val sample: ImageSample? = null,
    val tolerance: Int = 15,
    val feather: Int = 10,
) {
    init {
        require(tolerance in 0..100 && feather in 0..100)
    }

    internal fun removeBackground(bitmap: Bitmap, region: Rect, fullWidth: Int, fullHeight: Int,
        regionDecoded: Boolean, checkCancelled: () -> Unit): Bitmap {
        val w = region.width()
        val h = region.height()
        val left = if (regionDecoded) 0 else region.left
        val top = if (regionDecoded) 0 else region.top
        val seed = sample?.let {
            val x = (it.x * fullWidth).toInt().coerceAtMost(fullWidth - 1)
            val y = (it.y * fullHeight).toInt().coerceAtMost(fullHeight - 1)
            if (!region.contains(x, y)) return bitmap
            (y - region.top) * w + x - region.left
        }
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, left, top, w, h)
        val distance = connectedMask(pixels, w, h, seed, checkCancelled)
        val radius = (min(w, h) * feather / 10000f).roundToInt().coerceIn(if (feather == 0) 0 else 1, 126)
        if (radius > 0) featherEdges(distance, w, radius, checkCancelled)
        for (i in pixels.indices) {
            if (i % 65536 == 0) checkCancelled()
            val d = distance[i].toInt()
            if (d <= radius) {
                val alpha = (pixels[i] ushr 24) * d / (radius + 1)
                pixels[i] = (pixels[i] and 0xffffff) or (alpha shl 24)
            }
        }
        checkCancelled()
        if (!bitmap.isMutable) return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        bitmap.setHasAlpha(true)
        bitmap.setPixels(pixels, 0, w, left, top, w, h)
        return bitmap
    }

    private fun connectedMask(pixels: IntArray, w: Int, h: Int, seed: Int?, checkCancelled: () -> Unit): ByteArray {
        val reference = if (seed == null) edgeColor(pixels, w, h) else pixels[seed]
        val limit = (tolerance * 255 + 50) / 100
        val distance = ByteArray(pixels.size) { 127 }
        val queue = IntArray(pixels.size)
        var head = 0
        var tail = 0
        fun visit(index: Int) {
            if (distance[index].toInt() == 0) return
            val color = pixels[index]
            if (color ushr 24 != 0 && (reference ushr 24 == 0 ||
                    abs((color shr 16 and 255) - (reference shr 16 and 255)) > limit ||
                    abs((color shr 8 and 255) - (reference shr 8 and 255)) > limit ||
                    abs((color and 255) - (reference and 255)) > limit)) return
            distance[index] = 0
            queue[tail++] = index
        }
        if (seed != null) visit(seed) else forEachEdge(w, h) { visit(it) }
        while (head < tail) {
            if (head % 16384 == 0) checkCancelled()
            val i = queue[head++]
            val x = i % w
            if (x > 0) visit(i - 1)
            if (x + 1 < w) visit(i + 1)
            if (i >= w) visit(i - w)
            if (i + w < pixels.size) visit(i + w)
        }
        return distance
    }
}

private inline fun forEachEdge(w: Int, h: Int, visit: (Int) -> Unit) {
    for (x in 0 until w) {
        visit(x)
        if (h > 1) visit((h - 1) * w + x)
    }
    for (y in 1 until h - 1) {
        visit(y * w)
        if (w > 1) visit(y * w + w - 1)
    }
}

/** Pick an actual edge pixel from the most frequent 4-bit-per-channel bucket. */
private fun edgeColor(pixels: IntArray, w: Int, h: Int): Int {
    val counts = IntArray(4097)
    var best = 0
    var reference = 0
    forEachEdge(w, h) {
        val c = pixels[it]
        val bucket = if (c ushr 24 == 0) 4096 else
            (c shr 12 and 0xf00) or (c shr 8 and 0xf0) or (c shr 4 and 0xf)
        if (++counts[bucket] > best) {
            best = counts[bucket]
            reference = c
        }
    }
    return reference
}

/** Two passes measure foreground distance to the mask without expanding the background. */
private fun featherEdges(distance: ByteArray, w: Int, radius: Int, checkCancelled: () -> Unit) {
    fun relax(i: Int, neighbor: Int) {
        val d = distance[neighbor].toInt() + 1
        if (d <= radius && d < distance[i]) distance[i] = d.toByte()
    }
    for (i in distance.indices) {
        if (i % 65536 == 0) checkCancelled()
        if (i % w != 0) relax(i, i - 1)
        if (i >= w) relax(i, i - w)
    }
    for (i in distance.lastIndex downTo 0) {
        if (i % 65536 == 0) checkCancelled()
        if (i % w != w - 1) relax(i, i + 1)
        if (i + w < distance.size) relax(i, i + w)
    }
}
