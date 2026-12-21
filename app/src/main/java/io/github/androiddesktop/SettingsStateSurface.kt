package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import kotlin.math.roundToInt

/** StateLayer has its own uniform radius, independent of the connected base corners. */
internal class SettingsStateSurface(
    private val context: Context,
    capsule: Boolean = false,
    private val navBackdrop: (() -> Int)? = null,
) : GradientDrawable() {
    private val nav = navBackdrop?.let { SettingsNavCorners(context.resources.displayMetrics.density) }
    private val painter = if (capsule) SettingsCornerPainter(context.assets) else null
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private var target = 0f
    private var opacity = 0f
    private var radius = 0f
    var motion: ValueAnimator? = null
        private set

    fun interact(value: Float, layerRadius: Float) {
        if (radius != layerRadius) {
            radius = layerRadius
            invalidateSelf()
        }
        if (target == value) return
        target = value
        motion?.cancel()
        val from = opacity
        if (AppMotion.reducedMotion(context) || from == value) {
            opacity = value
            invalidateSelf()
        } else {
            motion = SettingsCurves.load(context).fastEffects.animate {
                opacity = (from + (value - from) * it).toFloat()
                invalidateSelf()
            }
        }
    }

    fun setConnectedCorners(top: Float, bottom: Float) {
        nav?.setRadii(top, bottom)
        cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
    }

    override fun draw(canvas: Canvas) {
        if (painter != null && alpha == 255) {
            val r = minOf(bounds.width(), bounds.height()) / 2f
            if (painter.draw(canvas, bounds, r, r, r, requireNotNull(color).defaultColor,
                    Material3Tokens.OnSurface, (opacity * 256).toInt(), uniform = true)) return
        }
        if (nav != null && navBackdrop != null && alpha == 255) {
            nav.draw(canvas, bounds, requireNotNull(color).defaultColor, navBackdrop.invoke())
        } else {
            super.draw(canvas)
        }
        if (opacity <= 0f) return
        ink.color = Material3Tokens.OnSurface
        ink.alpha = (opacity * alpha).roundToInt()
        val r = minOf(radius, bounds.width() / 2f, bounds.height() / 2f)
        canvas.drawRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
            bounds.bottom.toFloat(), r, r, ink)
    }

    fun resetInteraction() {
        motion?.cancel()
        motion = null
        target = 0f
        opacity = 0f
        invalidateSelf()
    }
}
