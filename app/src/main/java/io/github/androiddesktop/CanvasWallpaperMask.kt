package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect

/** The same transition coordinates as WallpaperMask, for canvases without RuntimeShader. */
internal class CanvasWallpaperMask(
    private val view: WallpaperImageView,
    effect: PaperEffect,
    private val geometry: WallpaperGeometry,
) {
    private val kind = effect.maskNumber
    private val blocks = if (effect == PaperEffect.Pixelate) WallpaperBlocks() else null
    private val singleColumn = effect == PaperEffect.Fade ||
        (effect == PaperEffect.Wipe && geometry.direction >= 1.5f)
    private val singleRow = effect == PaperEffect.Fade ||
        (effect == PaperEffect.Wipe && geometry.direction < 1.5f)
    private val destination = Rect()
    private val modulate = Paint().apply {
        // Multiply premultiplied channels, including alpha. The separate alpha
        // controls how much of the outgoing layer remains after composition.
        xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
        isFilterBitmap = false
    }
    private var buffer: Bitmap? = null
    private var progress = 0f

    fun render(value: Float) {
        progress = value
        view.alpha = 1f
        view.invalidate()
    }

    fun draw(canvas: Canvas) {
        val width = view.width
        val height = view.height
        if (progress <= 0f || width == 0 || height == 0) return
        if (progress >= 1f) return view.drawSource(canvas)
        if (blocks != null) return blocks.draw(view, canvas, progress)

        // A fade needs one pixel, a wipe one scanline. Only two-dimensional
        // effects need a bitmap as large as the view.
        val w = if (singleColumn) 1 else width
        val h = if (singleRow) 1 else height
        val mask = buffer?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { buffer = it }
        DesktopCoreNative.wallpaperMask(
            mask, kind, progress, geometry.centerX, geometry.centerY,
            geometry.angleDegrees.toFloat(), geometry.count, geometry.direction,
        )
        destination.set(0, 0, width, height)
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        view.drawSource(canvas)
        canvas.drawBitmap(mask, null, destination, modulate)
        canvas.restoreToCount(layer)
    }
}
