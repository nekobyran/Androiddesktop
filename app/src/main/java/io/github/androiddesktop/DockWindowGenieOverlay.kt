package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Thin renderer for the Rust-owned Dock/app-launch Genie strip mesh. */
internal class DockWindowGenieOverlay(context: Context) : View(context) {
    private val source = RectF()
    private val target = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var snapshot: Bitmap? = null
    private var columns = 0
    private var rows = 0
    private var vertices = FloatArray(0)
    private var effect = 0

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // The mesh is redrawn every frame, so a hardware layer would re-render a full-screen FBO
        // each frame without caching benefit; the default hardware Canvas draws the mesh directly.
    }

    fun configure(bitmap: Bitmap, sourceRect: RectF, targetRect: RectF, effect: Int = 0) {
        snapshot = bitmap
        source.set(sourceRect)
        target.set(targetRect)
        this.effect = effect
    }

    fun setProgress(value: Float) {
        val mesh = DesktopCoreNative.dockMinimizeMesh(source, target, value.coerceIn(0f, 1f), effect)
        columns = mesh.columns
        rows = mesh.rows
        vertices = mesh.vertices
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = snapshot ?: return
        if (columns <= 0 || rows <= 0 || vertices.isEmpty()) return
        canvas.drawBitmapMesh(bitmap, columns, rows, vertices, 0, null, 0, paint)
    }
}
