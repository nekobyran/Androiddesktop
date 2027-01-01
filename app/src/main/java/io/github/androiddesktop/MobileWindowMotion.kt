package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup

/** Opens a hosted mobile window from the selected icon along a quadratic curve. */
internal object MobileWindowMotion {
    private const val LaunchDurationMs = 210L

    fun open(view: View, origin: RectF, root: ViewGroup, finished: () -> Unit = {}) {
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
        val controlX = (startX + endX) / 2f
        val controlY = startY - kotlin.math.abs(endX - startX) * 0.25f
        view.pivotX = 0f
        view.pivotY = 0f
        view.visibility = View.VISIBLE

        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LaunchDurationMs
            interpolator = MotionTokens.Underdamped
            addUpdateListener {
                val scaleProgress = it.animatedValue as Float
                // Only the size overshoots. Continuing the arc would pull a fullscreen edge offscreen.
                val t = scaleProgress.coerceAtMost(1f)
                val inverse = 1f - t
                val centerX = inverse * inverse * startX + 2f * inverse * t * controlX + t * t * endX
                val centerY = inverse * inverse * startY + 2f * inverse * t * controlY + t * t * endY
                val currentWidth = origin.width() + (width - origin.width()) * scaleProgress
                val currentHeight = origin.height() + (height - origin.height()) * scaleProgress
                view.scaleX = currentWidth / width
                view.scaleY = currentHeight / height
                view.translationX = centerX - currentWidth / 2f - left
                view.translationY = centerY - currentHeight / 2f - top
                view.alpha = 0.72f + 0.28f * t
            }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) { canceled = true }
                override fun onAnimationEnd(animation: Animator) {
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
