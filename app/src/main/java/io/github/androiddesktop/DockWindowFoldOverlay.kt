package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Thin renderer for the Rust-owned diagonal Dock/app-launch fold mesh. */
internal class DockWindowFoldOverlay(context: Context) : View(context) {
    private val source = RectF()
    private val target = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var snapshot: Bitmap? = null
    private var columns = 0
    private var rows = 0
    private var vertices = FloatArray(0)
    private var progress = 1f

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
    }

    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        val mesh = DesktopCoreNative.dockFoldMesh(source, target, progress)
        columns = mesh.columns
        rows = mesh.rows
        vertices = mesh.vertices
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = snapshot ?: return
        if (progress >= 0.9999f || columns <= 0 || rows <= 0 || vertices.isEmpty()) return
        canvas.drawBitmapMesh(bitmap, columns, rows, vertices, 0, null, 0, paint)
    }
}
