package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Thin renderer for the Rust-owned projective Dock/app-launch transition. */
internal class DockWindowWarpOverlay(context: Context) : View(context) {
    private val source = RectF()
    private val target = RectF()
    private val bitmapPoints = FloatArray(8)
    private var destinationPoints = FloatArray(8)
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var snapshot: Bitmap? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun configure(bitmap: Bitmap, sourceRect: RectF, targetRect: RectF) {
        snapshot = bitmap
        source.set(sourceRect)
        target.set(targetRect)
        bitmapPoints[0] = 0f
        bitmapPoints[1] = 0f
        bitmapPoints[2] = bitmap.width.toFloat()
        bitmapPoints[3] = 0f
        bitmapPoints[4] = bitmap.width.toFloat()
        bitmapPoints[5] = bitmap.height.toFloat()
        bitmapPoints[6] = 0f
        bitmapPoints[7] = bitmap.height.toFloat()
        setProgress(0f)
    }

    fun setProgress(value: Float) {
        destinationPoints = DesktopCoreNative.dockWarpQuad(source, target, value.coerceIn(0f, 1f))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = snapshot ?: return
        matrix.reset()
        if (matrix.setPolyToPoly(bitmapPoints, 0, destinationPoints, 0, 4)) {
            canvas.drawBitmap(bitmap, matrix, paint)
        }
    }
}
