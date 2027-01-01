package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import com.google.android.material.shape.MaterialShapes
import kotlin.math.roundToInt

internal class WeatherInstrument(context: Context, private val kind: Kind) : LinearLayout(context) {
    enum class Kind { Air, Pressure, Visibility, Uv, Humidity, Wind, Sun, Rain }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Material3Tokens.SurfaceContainerHigh
    private val density = resources.displayMetrics.density
    private val cookie = if (kind == Kind.Visibility || kind == Kind.Uv) {
        MaterialShapes.createShapeDrawable(MaterialShapes.COOKIE_12).apply { setTint(fill) }
    } else null
    private val wave = Path()
    private val mask = Path()
    private val frame = RectF()
    private var value: Double? = null
    private var tint = Material3Tokens.Primary
    private var fraction = 1f
    private var animator: ValueAnimator? = null
    private var entered = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setWillNotDraw(false)
        val pad = (density * 22).roundToInt()
        setPadding(pad, pad, pad, pad)
    }

    fun reading(number: Double?, color: Int = tint) {
        value = number
        tint = color
        if (entered) animateReading(500)
        invalidate()
    }

    fun enter() {
        if (entered) return
        entered = true
        animateReading(1000)
    }

    private fun animateReading(millis: Long) {
        if (value == null || kind !in listOf(Kind.Air, Kind.Pressure, Kind.Humidity) ||
            AppMotion.reducedMotion(context)) return
        animator?.cancel()
        fraction = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = millis
            interpolator = PathInterpolator(.05f, .7f, .1f, 1f)
            addUpdateListener {
                fraction = it.animatedFraction
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        if (MeasureSpec.getMode(h) != MeasureSpec.EXACTLY && measuredWidth > measuredHeight) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY))
        }
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val reading = value?.toFloat()
        paint.style = Paint.Style.FILL
        paint.color = fill
        frame.set(0f, 0f, width.toFloat(), height.toFloat())
        if (height > width || kind == Kind.Sun || kind == Kind.Rain || kind == Kind.Humidity) {
            canvas.drawRoundRect(frame, 26*density, 26*density, paint)
            if (kind == Kind.Humidity && reading != null) {
                val y = height * (1 - reading / 100f * fraction)
                wave.rewind()
                wave.moveTo(0f, y)
                wave.cubicTo(width*.32f, y-size*.13f, width*.66f, y+size*.13f, width.toFloat(), y)
                wave.lineTo(width.toFloat(), height.toFloat())
                wave.lineTo(0f, height.toFloat())
                wave.close()
                canvas.save()
                mask.rewind()
                mask.addRoundRect(frame, 26*density, 26*density, Path.Direction.CW)
                canvas.clipPath(mask)
                paint.color = 0x48625985
                canvas.drawPath(wave, paint)
                canvas.restore()
            }
            return
        }
        if (cookie != null) {
            if (kind == Kind.Visibility) {
                layer(canvas, .93f, -8f, 97)
                layer(canvas, .89f, 0f, 163)
                layer(canvas, .85f, 8f, 255)
            } else {
                layer(canvas, .98f, 0f, 255)
                if (reading != null) drawUv(canvas, size, reading)
            }
            return
        }
        canvas.drawCircle(cx, cy, size/2, paint)
        if (reading == null) return
        if (kind == Kind.Wind) {
            canvas.save()
            canvas.rotate(reading, cx, cy)
            paint.color = Material3Tokens.OnSurfaceVariant
            for (i in 0 until 36) {
                paint.strokeWidth = density * if (i % 9 == 0) 3f else 1f
                canvas.drawLine(cx, size*.04f, cx, size*.08f, paint)
                canvas.rotate(10f, cx, cy)
            }
            paint.color = tint
            canvas.drawCircle(cx, size*.07f, size*.032f, paint)
            canvas.restore()
            return
        }
        val ratio = if (kind == Kind.Air) reading/250f else (reading-963f)/100f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = maxOf(12*density, size*.042f)
        val radius = size*.465f - paint.strokeWidth/2 - 3*density
        frame.set(cx-radius, cy-radius, cx+radius, cy+radius)
        val factor = if (kind == Kind.Air) 2.9f else 3.1f
        paint.color = Color.argb(148, (Color.red(tint)/factor).roundToInt(),
            (Color.green(tint)/factor).roundToInt(), (Color.blue(tint)/factor).roundToInt())
        canvas.drawArc(frame, 135f, 270f, false, paint)
        paint.color = tint
        canvas.drawArc(frame, 135f, 270f * ratio.coerceIn(0f, 1f) * fraction, false, paint)
    }

    private fun layer(canvas: Canvas, scale: Float, tilt: Float, opacity: Int) {
        val inset = (width * (1f-scale)/2).roundToInt()
        canvas.save()
        canvas.rotate(tilt, width/2f, height/2f)
        cookie!!.setBounds(inset, inset, width-inset, height-inset)
        cookie.alpha = opacity
        cookie.draw(canvas)
        canvas.restore()
    }

    private fun drawUv(canvas: Canvas, size: Float, uv: Float) {
        val active = when {
            uv < 3 -> 0
            uv < 6 -> 1
            uv < 8 -> 2
            uv < 11 -> 3
            else -> 4
        }
        val unit = size * .98f / 176
        for (i in uvColors.indices) {
            paint.color = uvColors[i] or Color.BLACK
            if (i != active) paint.alpha = 38
            canvas.drawCircle(size*.01f + xs[i]*unit, size*.01f + ys[i]*unit,
                unit * if (i == active) 8 else 6, paint)
        }
    }

    companion object {
        private val xs = intArrayOf(31, 54, 88, 120, 144)
        private val ys = intArrayOf(121, 145, 155, 145, 121)
        private val uvColors = intArrayOf(0x6dd58c, 0xfcc934, 0xfa903e, 0xee675c, 0xaf5cf7)
    }
}
