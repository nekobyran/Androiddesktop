package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.min

/** 只绘制开始菜单和实际栏之间的 Connected 表面，不参与命中或更改菜单位置。 */
internal class StartMenuAttachedBackdrop(
    context: Context,
    private val host: FrameLayout,
    private val panel: View,
    private val bar: View,
    private val direction: DesktopBarDirection,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Material3Tokens.SurfaceContainerHigh }
    private val path = Path()
    private val arc = RectF()
    private val body = RectF()
    private val rail = RectF()
    private val physicalBody = RectF()
    private val physicalBar = RectF()
    private val hostPos = IntArray(2)
    private val panelPos = IntArray(2)
    private val barPos = IntArray(2)
    private val observer = host.viewTreeObserver
    private val scrollListener = ViewTreeObserver.OnScrollChangedListener { invalidate() }
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }
    private val radius = DesktopShape.RADIUS_DP * resources.displayMetrics.density

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        panel.addOnLayoutChangeListener(layoutListener)
        bar.addOnLayoutChangeListener(layoutListener)
        observer.addOnScrollChangedListener(scrollListener)
    }

    fun dispose() {
        panel.removeOnLayoutChangeListener(layoutListener)
        bar.removeOnLayoutChangeListener(layoutListener)
        if (observer.isAlive) observer.removeOnScrollChangedListener(scrollListener)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (panel.width == 0 || panel.height == 0 || bar.width == 0 || bar.height == 0) return
        host.getLocationOnScreen(hostPos)
        panel.getLocationOnScreen(panelPos)
        bar.getLocationOnScreen(barPos)
        val left = (panelPos[0] - hostPos[0]).toFloat()
        val top = (panelPos[1] - hostPos[1]).toFloat()
        val barLeft = (barPos[0] - hostPos[0]).toFloat()
        val barTop = (barPos[1] - hostPos[1]).toFloat()
        physicalBody.set(left, top, left + panel.width, top + panel.height)
        physicalBar.set(barLeft, barTop, barLeft + bar.width, barTop + bar.height)
        canonical(physicalBody, body)
        canonical(physicalBar, rail)
        val insets = ViewCompat.getRootWindowInsets(host)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val safeStart = if (direction.vertical) (insets?.top ?: 0).toFloat() else (insets?.left ?: 0).toFloat()
        val safeEnd = if (direction.vertical) height - (insets?.bottom ?: 0).toFloat() else width - (insets?.right ?: 0).toFloat()
        val r = min(radius, min(body.height() / 2f, body.width() / 2f))
        val omitStart = body.left - r < maxOf(safeStart, rail.left)
        val omitEnd = body.right + r > minOf(safeEnd, rail.right)
        val start = if (omitStart) body.left else body.left - r
        val end = if (omitEnd) body.right else body.right + r
        val neck = min(rail.bottom, body.top) - 1f
        path.reset()
        path.moveTo(start, neck)
        path.lineTo(start, body.top)
        if (!omitStart) {
            arc.set(body.left - 2f * r, body.top, body.left, body.top + 2f * r)
            path.arcTo(arc, 270f, 90f, false)
        } else path.lineTo(body.left, body.top)
        path.lineTo(body.left, body.bottom - r)
        arc.set(body.left, body.bottom - 2f * r, body.left + 2f * r, body.bottom)
        path.arcTo(arc, 180f, -90f, false)
        path.lineTo(body.right - r, body.bottom)
        arc.set(body.right - 2f * r, body.bottom - 2f * r, body.right, body.bottom)
        path.arcTo(arc, 90f, -90f, false)
        path.lineTo(body.right, if (omitEnd) body.top else body.top + r)
        if (!omitEnd) {
            arc.set(body.right, body.top, body.right + 2f * r, body.top + 2f * r)
            path.arcTo(arc, 180f, 90f, false)
        } else path.lineTo(body.right, body.top)
        path.lineTo(end, neck)
        path.close()
        canvas.save()
        when (direction) {
            DesktopBarDirection.Top -> Unit
            DesktopBarDirection.Bottom -> { canvas.translate(0f, height.toFloat()); canvas.scale(1f, -1f) }
            DesktopBarDirection.Left -> { canvas.rotate(90f); canvas.scale(1f, -1f) }
            DesktopBarDirection.Right -> { canvas.translate(width.toFloat(), 0f); canvas.rotate(90f) }
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    private fun canonical(source: RectF, target: RectF) {
        when (direction) {
            DesktopBarDirection.Top -> target.set(source)
            DesktopBarDirection.Bottom -> target.set(source.left, height - source.bottom, source.right, height - source.top)
            DesktopBarDirection.Left -> target.set(source.top, source.left, source.bottom, source.right)
            DesktopBarDirection.Right -> target.set(source.top, width - source.right, source.bottom, width - source.left)
        }
    }

}
