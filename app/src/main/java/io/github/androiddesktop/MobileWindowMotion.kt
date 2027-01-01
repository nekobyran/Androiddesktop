package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.roundToInt
import android.view.View
import android.view.ViewGroup

/** Opens a hosted mobile window from the selected icon along a quadratic curve. */
internal object MobileWindowMotion {
    private class Reveal : ViewOutlineProvider() {
        val bounds = Rect()
        var radius = 0f
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(bounds, radius)
        }
    }

    fun open(view: View, origin: RectF, root: ViewGroup, icon: View? = null, motion: LaunchMotion = LaunchMotion(), finished: () -> Unit = {}) {
        AppMotion.cancel(view)
        if (AppMotion.reducedMotion(view.context) || view.width <= 0 || view.height <= 0) {
            settle(view)
            finished()
            return
        }

        val viewLocation = IntArray(2).also(view::getLocationOnScreen)
        val rootLocation = IntArray(2).also(root::getLocationOnScreen)
        val left = (viewLocation[0] - rootLocation[0]).toFloat()
        val top = (viewLocation[1] - rootLocation[1]).toFloat()
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        val startX = origin.centerX()
        val startY = origin.centerY()
        val endX = left + width / 2f
        val endY = top + height / 2f
        val density = view.resources.displayMetrics.density
        val lift = minOf(88f * density, abs(endX - startX) * 0.24f + abs(endY - startY) * 0.13f + 18f * density)
        val oldOutline = view.outlineProvider
        val oldClip = view.clipToOutline
        val reveal = Reveal()
        view.pivotX = width / 2f
        view.pivotY = height / 2f
        view.visibility = View.VISIBLE
        view.outlineProvider = reveal
        view.clipToOutline = true

        val timing = motion.timing()
        fun drawFrame(time: Float) {
            // Brake the trajectory independently. Only the size spring overshoots.
            val t = (time / 0.56f).coerceAtMost(1f)
            val travel = timing?.main?.getInterpolation(time) ?: (t * t * (3f - 2f * t))
            val centerX = startX + (endX - startX) * (timing?.horizontal?.getInterpolation(time) ?: travel)
            val centerY = startY + (endY - startY) * travel - 4f * lift * travel * (1f - travel)
            val spring = if (timing == null) MotionTokens.Underdamped.getInterpolation(time) else travel
            val w = origin.width() + (width - origin.width()) * spring
            val h = origin.height() + (height - origin.height()) * spring
            // Reveal a centered crop instead of stretching text or the launch icon.
            val scale = maxOf(w / width, h / height)
            val dx = ((width - w / scale) * 0.5f).roundToInt().coerceAtLeast(0)
            val dy = ((height - h / scale) * 0.5f).roundToInt().coerceAtLeast(0)
            reveal.bounds.set(dx, dy, view.width - dx, view.height - dy)
            reveal.radius = minOf(w, h) * 0.5f * (1f - travel) / scale
            view.invalidateOutline()
            view.scaleX = scale
            view.scaleY = scale
            view.translationX = centerX - endX
            view.translationY = centerY - endY
            view.alpha = 0.84f + 0.16f * travel
            if (icon != null && icon.width > 0) {
                val initial = minOf(origin.width(), origin.height())
                val iconScale = (initial + (icon.width - initial) * travel) / (scale * icon.width)
                icon.scaleX = iconScale
                icon.scaleY = iconScale
            }
        }
        drawFrame(0f)
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = timing?.ms ?: if (icon != null) 210L else 320L
            interpolator = LinearInterpolator()
            addUpdateListener { drawFrame(it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) { canceled = true }
                override fun onAnimationEnd(animation: Animator) {
                    view.outlineProvider = oldOutline
                    view.clipToOutline = oldClip
                    if (canceled) return
                    settle(view)
                    finished()
                }
            })
        }
        AppMotion.start(view, animation)
    }

    private fun settle(view: View) {
        view.visibility = View.VISIBLE
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.alpha = 1f
    }
}
