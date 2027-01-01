package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlin.math.ceil

/** Draw in the window's own overlay so compositor ordering also applies to the light. */
internal class HegimiWindowGlow(private val density: Float, color: Int) : Drawable() {
    private val tint = Paint(Paint.FILTER_BITMAP_FLAG).apply { this.color = color }
    private val src = Rect()
    private val dst = Rect()
    private var radius = -1f
    private lateinit var mask: Bitmap

    fun fit(window: BorderlessDesktopWindow) {
        val corner = window.visibleCornerRadius()
        if (radius != corner) {
            radius = corner
            mask = softCorner(corner)
            invalidateSelf()
        }
        setBounds(0, 0, window.width, window.height)
    }

    // As in ResizeTriggerFrame, blur only a small alpha mask, never window content.
    private fun softCorner(corner: Float): Bitmap {
        val blur = 13f * density
        val pad = ceil(blur * 2.5f).toInt()
        val side = ceil(corner).toInt() + pad + 1
        val end = side * 2f
        val outside = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(-end, -end, end, end, Path.Direction.CW)
            addRoundRect(0f, 0f, end, end, corner, corner, Path.Direction.CW)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
        return Bitmap.createBitmap(side, side, Bitmap.Config.ALPHA_8).also {
            val canvas = Canvas(it)
            canvas.clipPath(Path().apply {
                addRoundRect(0f, 0f, end, end, corner, corner, Path.Direction.CW)
            })
            canvas.drawPath(outside, paint)
        }
    }

    override fun draw(canvas: Canvas) {
        val width = bounds.width()
        val height = bounds.height()
        val edge = mask.width - 1
        for (index in 0..3) {
            val right = index and 1 != 0
            val bottom = index and 2 != 0
            val w = if (right) width / 2 else width - width / 2
            val h = if (bottom) height / 2 else height - height / 2
            val x = minOf(w, edge)
            val y = minOf(h, edge)
            canvas.save()
            canvas.scale(if (right) -1f else 1f, if (bottom) -1f else 1f, width / 2f, height / 2f)
            src.set(0, 0, x, y)
            canvas.drawBitmap(mask, src, src, tint)
            if (w > x) {
                src.set(edge, 0, edge + 1, y)
                dst.set(x, 0, w, y)
                canvas.drawBitmap(mask, src, dst, tint)
            }
            if (h > y) {
                src.set(0, edge, x, edge + 1)
                dst.set(0, y, x, h)
                canvas.drawBitmap(mask, src, dst, tint)
            }
            canvas.restore()
        }
    }

    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun setAlpha(alpha: Int) { tint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { tint.colorFilter = colorFilter; invalidateSelf() }
}
