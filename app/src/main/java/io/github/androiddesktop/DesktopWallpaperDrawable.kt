package io.github.androiddesktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import java.util.Calendar

/** The desktop and its previews use the same local clock, including manual time changes. */
internal class DesktopWallpaperDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val waves = List(4) { Path() }
    private var gradients = emptyList<Shader>()
    private var lightness = 0f
    private var background = 0
    private var primary = 0

    override fun onBoundsChange(bounds: Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        fun wave(index: Int, start: Float, crest: Float, trough: Float, end: Float) {
            waves[index].apply {
                rewind()
                moveTo(0f, start * h)
                cubicTo(.34f * w, crest * h, .65f * w, trough * h, w, end * h)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
        }
        wave(0, .36f, .04f, .83f, .32f)
        wave(1, .46f, .89f, .08f, .41f)
        wave(2, .59f, .19f, .96f, .53f)
        wave(3, .72f, 1.03f, .39f, .68f)
        gradients = emptyList()
    }

    fun refresh() {
        val tone = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 7..16 -> .81f
            in 5..6, in 17..19 -> .55f
            else -> .25f
        }
        if (tone == lightness && background == Material3Tokens.Background && primary == Material3Tokens.Primary) return
        lightness = tone
        background = Material3Tokens.Background
        primary = Material3Tokens.Primary
        gradients = emptyList()
        invalidateSelf()
    }

    private fun palette(): List<Shader> {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(background, hsl)
        // Neutral surfaces borrow hue from the current Material accent.
        if (hsl[1] < .08f) ColorUtils.colorToHSL(primary, hsl)
        val hue = hsl[0]
        val saturation = hsl[1].coerceIn(.28f, .65f)
        fun color(shift: Float, delta: Float, strength: Float) =
            ColorUtils.HSLToColor(floatArrayOf((hue + shift + 360f) % 360f, saturation * strength, lightness + delta))
        fun gradient(left: Int, right: Int) = LinearGradient(
            0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(), left, right, Shader.TileMode.CLAMP
        )
        return listOf(
            gradient(ColorUtils.blendARGB(color(0f, .14f, .54f), background, .14f), color(-14f, .02f, .78f)),
            gradient(color(-8f, .02f, .78f), color(14f, .13f, .68f)),
            gradient(color(16f, .09f, .86f), color(-8f, -.09f, 1f)),
            gradient(color(-12f, -.12f, 1f), color(9f, .06f, .82f)),
            gradient(color(6f, -.18f, .96f), color(-16f, -.04f, 1f)),
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (gradients.isEmpty()) {
            refresh()
            gradients = palette()
        }
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        paint.shader = gradients.first()
        canvas.drawRect(0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(), paint)
        waves.forEachIndexed { index, path ->
            paint.shader = gradients[index + 1]
            canvas.drawPath(path, paint)
        }
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal fun ImageView.observeWallpaperClock() {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            (drawable as? DesktopWallpaperDrawable)?.refresh()
        }
    }
    val listener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            (drawable as? DesktopWallpaperDrawable)?.refresh()
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
            })
        }

        override fun onViewDetachedFromWindow(view: View) {
            context.unregisterReceiver(receiver)
        }
    }
    addOnAttachStateChangeListener(listener)
    if (isAttachedToWindow) listener.onViewAttachedToWindow(this)
}
