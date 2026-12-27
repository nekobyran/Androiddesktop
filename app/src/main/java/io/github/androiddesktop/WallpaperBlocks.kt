package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Animatable
import kotlin.math.ceil

/** Sample the laid-out picture, including letterboxing, without reading the screen. */
internal class WallpaperBlocks {
    private var source: Bitmap? = null
    private var sourceMode: WallpaperScaleMode? = null
    private var output: Bitmap? = null
    private val destination = Rect()
    private val nearest = Paint().apply { isFilterBitmap = false }

    fun draw(view: WallpaperImageView, canvas: Canvas, progress: Float) {
        val width = view.width
        val height = view.height
        val step = ceil(minOf(width, height) * 0.17f * (1f - progress) + progress).toInt()
        val previous = source
        val image = previous?.takeIf { it.width == width && it.height == height }
            ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { source = it }
        if (image !== previous || sourceMode != view.mode || view.drawable is Animatable) {
            view.drawSource(Canvas(image))
            sourceMode = view.mode
        }

        // The last quarter mixes the block sample with the full-resolution
        // picture, so it has one output value per pixel rather than per cell.
        val scale = if (progress > 0.75f) 1 else step
        val cols = (width + scale - 1) / scale
        val rows = (height + scale - 1) / scale
        val frame = output?.takeIf { it.width == cols && it.height == rows }
            ?: Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888).also { output = it }
        DesktopCoreNative.wallpaperBlocks(image, frame, view.mode.shaderId, step, progress)
        destination.set(0, 0, cols * scale, rows * scale)
        canvas.drawBitmap(frame, null, destination, nearest)
    }
}
