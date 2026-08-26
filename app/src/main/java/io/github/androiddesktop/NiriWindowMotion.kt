package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.view.View
import android.widget.HorizontalScrollView
import kotlin.math.min

/**
 * Window motion for the desktop shell.
 *
 * Normal focus/scroll transitions stay compact, while app open/close uses a
 * Dock-origin zoom similar to macOS: the window grows from the corresponding
 * Dock item and collapses back to it when closed. Only the window view is
 * transformed, so VirtualDisplay content is not re-created during animation.
 */
object NiriWindowMotion {
    private const val DockOpenMs = 320L
    private const val DockCloseMs = 260L

    fun enterColumn(view: View, delayMs: Long = 0L) {
        AppMotion.cancel(view)
        if (AppMotion.reducedMotion(view.context)) {
            resetTransform(view)
            return
        }
        val offset = dp(view, 18).toFloat()
        view.alpha = 0f
        view.translationX = offset
        view.scaleX = MotionTokens.SurfaceEnterScale
        view.scaleY = MotionTokens.SurfaceEnterScale
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_X, offset, 0f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, MotionTokens.SurfaceEnterScale, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, MotionTokens.SurfaceEnterScale, 1f)
            )
            duration = MotionTokens.ContentSwitchMs
            startDelay = delayMs
            interpolator = MotionTokens.EaseOut
        }
        AppMotion.start(view, set)
    }

    fun openFromDock(view: View, dockAnchor: View?, fallbackContainer: View) {
        AppMotion.cancel(view)
        if (AppMotion.reducedMotion(view.context)) {
            resetTransform(view)
            return
        }
        val origin = originFor(view, dockAnchor, fallbackContainer)
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        view.alpha = 0.18f
        view.translationX = origin.dx
        view.translationY = origin.dy
        view.scaleX = origin.scale
        view.scaleY = origin.scale

        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, 0.18f, 0.92f, 1f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_X, origin.dx, origin.dx * 0.06f, 0f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, origin.dy, -dp(view, 4).toFloat(), 0f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, origin.scale, 1.018f, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, origin.scale, 1.018f, 1f)
            )
            duration = DockOpenMs
            interpolator = MotionTokens.EaseOut
        }
        AppMotion.start(view, set)
    }

    fun closeToDock(view: View, dockAnchor: View?, fallbackContainer: View, onClosed: () -> Unit) {
        AppMotion.cancel(view)
        if (AppMotion.reducedMotion(view.context)) {
            onClosed()
            return
        }
        val target = originFor(view, dockAnchor, fallbackContainer)
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 0.90f, 0.04f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_X, view.translationX, target.dx * 0.08f, target.dx),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, dp(view, 4).toFloat(), target.dy),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 0.94f, target.scale),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 0.94f, target.scale)
            )
            duration = DockCloseMs
            interpolator = MotionTokens.EaseInOut
            addListener(object : AnimatorListenerAdapter() {
                private var finished = false
                private fun finishOnce() {
                    if (finished) return
                    finished = true
                    onClosed()
                }
                override fun onAnimationEnd(animation: Animator) = finishOnce()
                override fun onAnimationCancel(animation: Animator) = finishOnce()
            })
        }
        AppMotion.start(view, set)
    }

    fun focusColumn(view: View, focused: Boolean) {
        val targetScale = if (focused) 1f else MotionTokens.UnfocusedWindowScale
        val targetAlpha = if (focused) 1f else 0.84f
        val targetTranslationY = if (focused) 0f else dp(view, 4).toFloat()
        if (AppMotion.reducedMotion(view.context)) {
            view.scaleX = targetScale
            view.scaleY = targetScale
            view.alpha = targetAlpha
            view.translationY = targetTranslationY
            view.elevation = if (focused) dp(view, 18).toFloat() else dp(view, 8).toFloat()
            return
        }
        val alreadyAtTarget = kotlin.math.abs(view.scaleX - targetScale) < 0.001f &&
            kotlin.math.abs(view.alpha - targetAlpha) < 0.01f &&
            kotlin.math.abs(view.translationY - targetTranslationY) < 0.5f
        if (!alreadyAtTarget) {
            val set = AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, targetScale),
                    ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, targetScale),
                    ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, targetAlpha),
                    ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, targetTranslationY)
                )
                duration = MotionTokens.ContentSwitchMs
                interpolator = MotionTokens.EaseInOut
            }
            AppMotion.start(view, set)
        }
        view.elevation = if (focused) dp(view, 18).toFloat() else dp(view, 8).toFloat()
    }

    fun smoothScrollTo(scrollView: HorizontalScrollView, targetX: Int) {
        val boundedTarget = targetX.coerceAtLeast(0)
        if (AppMotion.reducedMotion(scrollView.context)) {
            scrollView.scrollTo(boundedTarget, 0)
            return
        }
        if (scrollView.scrollX == boundedTarget) return
        val animator = ObjectAnimator.ofInt(scrollView, "scrollX", scrollView.scrollX, boundedTarget).apply {
            duration = MotionTokens.ContentSwitchMs
            interpolator = MotionTokens.EaseInOut
        }
        AppMotion.start(scrollView, animator)
    }

    fun pulse(view: View) = AppMotion.settlePulse(view)

    private data class DockOrigin(val dx: Float, val dy: Float, val scale: Float)

    private fun originFor(view: View, dockAnchor: View?, fallbackContainer: View): DockOrigin {
        val viewLocation = IntArray(2)
        view.getLocationInWindow(viewLocation)
        val viewCenterX = viewLocation[0] + view.width / 2f
        val viewCenterY = viewLocation[1] + view.height / 2f

        val anchorUsable = dockAnchor != null && dockAnchor.isShown && dockAnchor.width > 0 && dockAnchor.height > 0
        val targetCenterX: Float
        val targetCenterY: Float
        val targetScale: Float
        if (anchorUsable) {
            val anchorLocation = IntArray(2)
            dockAnchor!!.getLocationInWindow(anchorLocation)
            targetCenterX = anchorLocation[0] + dockAnchor.width / 2f
            targetCenterY = anchorLocation[1] + dockAnchor.height / 2f
            val sx = dockAnchor.width.toFloat() / view.width.coerceAtLeast(1)
            val sy = dockAnchor.height.toFloat() / view.height.coerceAtLeast(1)
            targetScale = min(sx, sy).coerceIn(0.14f, 0.34f)
        } else {
            val fallbackLocation = IntArray(2)
            fallbackContainer.getLocationInWindow(fallbackLocation)
            targetCenterX = fallbackLocation[0] + fallbackContainer.width / 2f
            targetCenterY = fallbackLocation[1] + fallbackContainer.height.toFloat()
            targetScale = 0.18f
        }
        return DockOrigin(targetCenterX - viewCenterX, targetCenterY - viewCenterY, targetScale)
    }

    private fun resetTransform(view: View) {
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    private fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density).toInt()
}
