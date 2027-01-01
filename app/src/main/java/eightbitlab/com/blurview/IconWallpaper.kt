package eightbitlab.com.blurview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi

/** All icons in one desktop sample one wallpaper layer, never the icon layer itself. */
internal class IconWallpaper(private val target: BlurTarget) {
    private val origin = IntArray(2)
    private val position = IntArray(2)
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private var preview: Bitmap? = null
    private var previewFrame = -1L
    private var hardware: SharedBlur? = null

    fun draw(canvas: Canvas, view: View, bounds: RectF) {
        if (target.width == 0 || target.height == 0 || view.width == 0 || view.height == 0) return
        view.getLocationInWindow(position)
        target.getLocationInWindow(origin)
        val scale = minOf(
            (view.width - view.paddingLeft - view.paddingRight) / bounds.width(),
            (view.height - view.paddingTop - view.paddingBottom) / bounds.height(),
        )
        if (scale <= 0f) return
        val checkpoint = canvas.save()
        canvas.translate(bounds.centerX(), bounds.centerY())
        canvas.scale(1f / scale, 1f / scale)
        canvas.translate(origin[0] - position[0] - view.width / 2f, origin[1] - position[1] - view.height / 2f)
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
            val blur = hardware ?: SharedBlur(target.resources.displayMetrics.density).also { hardware = it }
            blur.draw(canvas, target)
        } else {
            drawPreview(canvas)
        }
        canvas.restoreToCount(checkpoint)
    }

    private fun drawPreview(canvas: Canvas) {
        val step = 12f * target.resources.displayMetrics.density
        val w = (target.width / step).toInt().coerceAtLeast(1)
        val h = (target.height / step).toInt().coerceAtLeast(1)
        val bitmap = preview?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                preview = it
                previewFrame = -1L
            }
        if (previewFrame != target.drawingTime) {
            bitmap.eraseColor(0)
            val sample = Canvas(bitmap)
            sample.scale(w.toFloat() / target.width, h.toFloat() / target.height)
            target.draw(sample)
            previewFrame = target.drawingTime
        }
        canvas.drawBitmap(bitmap, null, RectF(0f, 0f, target.width.toFloat(), target.height.toFloat()), filter)
    }

    @RequiresApi(31)
    private class SharedBlur(density: Float) {
        private val layer = RenderNode("Shared app icon wallpaper").apply {
            val radius = 3f * density
            setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        }
        private var source: RenderNode? = null

        fun draw(canvas: Canvas, target: BlurTarget) {
            val wallpaper = target.renderNode
            val resized = layer.setPosition(0, 0, (target.width + 3) / 4, (target.height + 3) / 4)
            if (resized || source !== wallpaper || !layer.hasDisplayList()) {
                val recording = layer.beginRecording()
                recording.scale(0.25f, 0.25f)
                recording.drawRenderNode(wallpaper)
                layer.endRecording()
                source = wallpaper
            }
            canvas.scale(4f, 4f)
            canvas.drawRenderNode(layer)
        }
    }
}
