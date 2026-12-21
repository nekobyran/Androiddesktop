package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.core.animation.doOnEnd
import com.google.android.material.R as Material
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.hypot
import kotlin.math.roundToInt

/** All viewport geometry is in logical pixels. Only the curve, never the viewport, is saved. */
internal class WallpaperCurveCanvas(
    context: Context,
    initial: WallpaperBezier,
    private val edited: (WallpaperBezier) -> Unit,
) : View(context) {
    private val d = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val info = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val number = java.text.DecimalFormat("0.###", java.text.DecimalFormatSymbols(java.util.Locale.ROOT))
    private val path = Path()
    private val boundary = DashPathEffect(floatArrayOf(7f, 5f), 0f)
    private val guide = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    private val secondary = plotColor(Material.attr.colorSecondary, M3.OnSecondaryContainer)
    private val tertiary = plotColor(Material.attr.colorTertiary, M3.OnTertiaryContainer)
    private var transition: ValueAnimator? = null
    private var displayed = initial
    var curve = initial
        set(value) {
            transition?.cancel()
            field = value
            displayed = value
            invalidate()
        }
    fun flip() {
        val from = displayed
        val to = curve.flipped()
        edited(to)
        if (AppMotion.reducedMotion(context)) return
        val easing = WallpaperBezier(.2, .0, .0, 1.0)
        val animation = ValueAnimator.ofFloat(0f, 1f)
        transition = animation
        animation.duration = 400L
        animation.interpolator = android.animation.TimeInterpolator { easing.valueAt(it.toDouble()).toFloat() }
        animation.addUpdateListener {
            val t = it.animatedValue as Float
            fun mix(a: Double, b: Double) = a + (b - a) * t
            displayed = WallpaperBezier(mix(from.x1, to.x1), mix(from.y1, to.y1),
                mix(from.x2, to.x2), mix(from.y2, to.y2))
            invalidate()
        }
        animation.doOnEnd {
            transition = null
            displayed = curve
            invalidate()
        }
        animation.start()
    }

    override fun onDetachedFromWindow() {
        transition?.cancel()
        super.onDetachedFromWindow()
    }
    var progress = 0f
        set(value) {
            field = value
            invalidate()
        }
    var unit = 220f
        private set
    private var panX = 0f
    private var panY = 0f
    val originX get() = (width / d - unit) / 2 + panX
    val originY get() = (height / d + unit) / 2 + panY
    private var active = -1
    private var multi = false
    private var lastX = 0f
    private var lastY = 0f
    private var before = initial
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom(detector.focusX / d, detector.focusY / d, detector.scaleFactor)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    fun resetView() {
        unit = (minOf(width, height) / d * .46f).coerceIn(140f, 280f)
        panX = 0f
        panY = 0f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (oldw == 0 || oldh == 0) resetView()
    }

    private fun zoom(x: Float, y: Float, factor: Float) {
        val next = (unit * factor).coerceIn(48f, 720f)
        val delta = 1 - next / unit
        panX += (x - width / d / 2 - panX) * delta
        panY += (y - height / d / 2 - panY) * delta
        unit = next
        invalidate()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val scroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (event.action != MotionEvent.ACTION_SCROLL || scroll == 0f) return super.onGenericMotionEvent(event)
        zoom(event.x / d, event.y / d, if (scroll > 0) 1.12f else .89f)
        return true
    }

    private fun sx(x: Double) = originX + unit * x.toFloat()
    private fun sy(y: Double) = originY - unit * y.toFloat()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x / d
        val y = event.y / d
        pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                transition?.cancel()
                parent?.requestDisallowInterceptTouchEvent(true)
                multi = false
                before = curve
                val a = hypot(x - sx(curve.x1), y - sy(curve.y1))
                val b = hypot(x - sx(curve.x2), y - sy(curve.y2))
                active = when {
                    minOf(a, b) >= 18 -> -1
                    a <= b -> 0
                    else -> 1
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multi = true
                active = -1
            }
            MotionEvent.ACTION_MOVE -> if (!multi) {
                if (active < 0) {
                    panX += x - lastX
                    panY += y - lastY
                } else {
                    edited(curve.moveHandle(active, (x - originX).toDouble() / unit, (originY - y).toDouble() / unit))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_CANCEL && curve != before) edited(before)
                active = -1
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        lastX = x
        lastY = y
        invalidate()
        return true
    }

    private fun stroke(color: Int, thickness: Float, opacity: Float = 1f, dash: DashPathEffect? = null) {
        ink.style = Paint.Style.STROKE
        ink.color = color
        ink.alpha = (opacity * 255).roundToInt()
        ink.strokeWidth = thickness
        ink.pathEffect = dash
    }

    private fun grid(c: Canvas, step: Float, major: Boolean) {
        stroke(M3.OnSurfaceVariant, if (major) 1.1f else .8f, if (major) .24f else .1f)
        val spacing = step * unit
        path.rewind()
        var x = originX % spacing
        while (x <= width / d) {
            path.moveTo(x, 0f)
            path.lineTo(x, height / d)
            x += spacing
        }
        var y = originY % spacing
        while (y <= height / d) {
            path.moveTo(0f, y)
            path.lineTo(width / d, y)
            y += spacing
        }
        c.drawPath(path, ink)
    }

    private fun handle(c: Canvas, x: Float, y: Float, selected: Boolean) {
        val r = if (selected) 8.5f else 7.5f
        ink.style = Paint.Style.FILL
        ink.color = M3.SurfaceContainerLowest
        c.drawRect(x-r, y-r, x+r, y+r, ink)
        stroke(if (selected) tertiary else secondary, if (selected) 2.7f else 2.2f)
        c.drawRect(x-r, y-r, x+r, y+r, ink)
    }

    override fun onDraw(canvas: Canvas) {
        val curve = displayed
        canvas.save()
        canvas.scale(d, d)
        canvas.drawColor(M3.SurfaceContainerLowest)
        val step = when {
            unit >= 320 -> .1f
            unit >= 160 -> .25f
            unit >= 80 -> .5f
            else -> 1f
        }
        grid(canvas, step, false)
        grid(canvas, 1f, true)
        val x = originX
        val y = originY
        stroke(M3.Primary, 1.8f, .74f)
        canvas.drawLine(x, 0f, x, height / d, ink)
        canvas.drawLine(0f, y, width / d, y, ink)
        stroke(secondary, 1.6f, .74f, boundary)
        canvas.drawRect(x, y-unit, x+unit, y, ink)
        val x1 = sx(curve.x1)
        val y1 = sy(curve.y1)
        val x2 = sx(curve.x2)
        val y2 = sy(curve.y2)
        stroke(secondary, 1.8f, .78f, guide)
        canvas.drawLine(x, y, x1, y1, ink)
        canvas.drawLine(x+unit, y-unit, x2, y2, ink)
        stroke(M3.Primary, 3.6f)
        ink.strokeJoin = Paint.Join.ROUND
        ink.strokeCap = Paint.Cap.ROUND
        path.rewind()
        path.moveTo(x, y)
        for (i in 1..180) {
            val t = i / 180.0
            path.lineTo(sx(curve.pointX(t)), sy(curve.pointY(t)))
        }
        canvas.drawPath(path, ink)
        ink.strokeCap = Paint.Cap.BUTT
        ink.style = Paint.Style.FILL
        ink.color = tertiary
        val t = progress.toDouble()
        canvas.drawCircle(sx(curve.pointX(t)), sy(curve.pointY(t)), 9f, ink)
        ink.color = M3.Primary
        canvas.drawCircle(x, y, 5f, ink)
        canvas.drawCircle(x+unit, y-unit, 5f, ink)
        handle(canvas, x1, y1, active == 0)
        handle(canvas, x2, y2, active == 1)
        info.color = M3.OnSurfaceVariant
        val available = (width / d - 210f).coerceAtMost(168f)
        fun coordinate(label: String, a: Double, b: Double, y: Float) {
            val line = "$label ${number.format(a)}, ${number.format(b)}"
            info.textSize = 12f
            info.textSize = (12f * available / info.measureText(line)).coerceIn(9f, 12f)
            canvas.drawText(line, 18f, y, info)
        }
        val top = if (available < 90f) 68f else 30f
        coordinate("P1", curve.x1, curve.y1, top)
        coordinate("P2", curve.x2, curve.y2, top + 17f)
        canvas.restore()
    }
}
