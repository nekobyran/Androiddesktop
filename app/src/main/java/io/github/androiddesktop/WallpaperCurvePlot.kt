package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as Material
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.hypot

/** The graph shows the same normalized progress used by the wallpaper renderer. */
internal class WallpaperCurvePlot(
    context: Context,
    private val config: WallpaperTransitions,
    private val edited: (WallpaperBezier) -> Unit,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val inset = 14f * density
    private val side get() = (minOf(width, height) - 2 * inset).coerceAtLeast(1f)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val dash = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
    private fun plotColor(attr: Int, fallback: Int) = MaterialColors.getColor(context, attr, fallback)
        .takeIf { androidx.core.graphics.ColorUtils.calculateContrast(it, M3.SurfaceContainerLowest) >= 3.0 } ?: fallback
    private val secondary = plotColor(Material.attr.colorSecondary, M3.OnSecondaryContainer)
    private val tertiary = plotColor(Material.attr.colorTertiary, M3.OnTertiaryContainer)
    private val editable = config.easing == PaperEasing.Bezier
    private var moving = -1
    private var original = config.curve
    var curve = config.curve
        set(value) {
            field = value
            invalidate()
        }
    var progress = 0f
        set(value) {
            field = value
            invalidate()
        }

    private fun x(value: Double) = inset + side * value.coerceIn(0.0, 1.0).toFloat()
    private fun y(value: Double) = inset + side * (1f - value.coerceIn(0.0, 1.0).toFloat())

    override fun onDraw(canvas: Canvas) {
        ink.style = Paint.Style.FILL
        ink.color = M3.SurfaceContainerLowest
        canvas.drawRect(inset, inset, inset+side, inset+side, ink)
        ink.style = Paint.Style.STROKE
        ink.color = M3.OnSurfaceVariant
        ink.strokeWidth = density * 1.4f
        canvas.drawRect(inset, inset, inset+side, inset+side, ink)
        if (editable) {
            ink.pathEffect = dash
            ink.strokeWidth = density * 1.6f
            ink.color = secondary
            ink.alpha = 184
            canvas.drawLine(x(0.0), y(0.0), x(curve.x1), y(curve.y1), ink)
            canvas.drawLine(x(1.0), y(1.0), x(curve.x2), y(curve.y2), ink)
            ink.pathEffect = null
        }
        val current = config.copy(curve = curve)
        fun trace(end: Double, color: Int) {
            ink.color = color
            ink.strokeWidth = 3.4f * density
            path.rewind()
            path.moveTo(x(0.0), y(0.0))
            for (i in 1..120) {
                val t = end * i / 120
                path.lineTo(x(t), y(current.progress(context, t)))
            }
            canvas.drawPath(path, ink)
        }
        trace(1.0, M3.Primary)
        if (progress > 0f) trace(progress.toDouble(), tertiary)
        fun handle(index: Int, cx: Float, cy: Float) {
            val selected = index == moving
            val radius = (if (selected) 7.5f else 6.5f) * density
            ink.style = Paint.Style.FILL
            ink.color = M3.SurfaceContainerLowest
            canvas.drawRect(cx-radius, cy-radius, cx+radius, cy+radius, ink)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = density * if (selected) 2.4f else 2f
            ink.color = if (selected) tertiary else secondary
            canvas.drawRect(cx-radius, cy-radius, cx+radius, cy+radius, ink)
        }
        if (editable) {
            handle(0, x(curve.x1), y(curve.y1))
            handle(1, x(curve.x2), y(curve.y2))
        }
        ink.style = Paint.Style.FILL
        ink.color = tertiary
        canvas.drawCircle(x(progress.toDouble()), y(current.progress(context, progress.toDouble())), 9f*density, ink)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editable || !isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fun distance(a: Double, b: Double) = hypot(event.x - x(a), event.y - y(b))
                val first = distance(curve.x1, curve.y1)
                val second = distance(curve.x2, curve.y2)
                if (minOf(first, second) >= 18 * density) return false
                moving = if (first <= second) 0 else 1
                original = curve
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (moving < 0) return false
                val horizontal = ((event.x - inset) / side).toDouble().coerceIn(0.0, 1.0)
                val vertical = (1.0 - (event.y - inset) / side).coerceIn(0.0, 1.0)
                val next = if (moving == 0) curve.copy(x1 = horizontal, y1 = vertical)
                    else curve.copy(x2 = horizontal, y2 = vertical)
                if (next.valid()) curve = next
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (moving < 0) return false
                moving = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) curve = original
                else if (curve != original) edited(curve)
                invalidate()
            }
        }
        return true
    }
}
