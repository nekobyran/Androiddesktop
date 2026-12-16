package io.github.androiddesktop

import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.widget.ScrollView
import android.widget.TextView

/**
 * Compatibility facade for older call sites.
 *
 * Shared durations and curves come from [DesktopCapsuleControls] and
 * [MotionTokens]; this file intentionally owns no independent motion constants.
 */
object UiMotion {
    fun runEntrance(root: View) {
        AppMotion.cancel(root)
        if (AppMotion.reducedMotion(root.context)) {
            root.alpha = 1f
            root.translationY = 0f
            root.scaleX = 1f
            root.scaleY = 1f
            return
        }
        val offset = dp(root, 12).toFloat()
        root.alpha = 0f
        root.translationY = offset
        root.scaleX = MotionTokens.SurfaceEnterScale
        root.scaleY = MotionTokens.SurfaceEnterScale
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(root, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(root, View.TRANSLATION_Y, offset, 0f),
                ObjectAnimator.ofFloat(root, View.SCALE_X, MotionTokens.SurfaceEnterScale, 1f),
                ObjectAnimator.ofFloat(root, View.SCALE_Y, MotionTokens.SurfaceEnterScale, 1f)
            )
            duration = DesktopCapsuleControls.TRANSITION_MS
            interpolator = DesktopCapsuleControls.ExpandEase
        }
        AppMotion.start(root, set)
    }

    fun attachPressFeedback(view: View) = DesktopCapsuleControls.installPressFeedback(view)

    fun pulse(view: View) {
        AppMotion.cancel(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        val down = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, MotionTokens.PressScale),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, MotionTokens.PressScale)
            )
            duration = DesktopCapsuleControls.PRESS_MS
            interpolator = DesktopCapsuleControls.FastEffectsEase
        }
        val up = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, MotionTokens.PressScale, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, MotionTokens.PressScale, 1f)
            )
            duration = DesktopCapsuleControls.PRESS_MS
            interpolator = DesktopCapsuleControls.FastEffectsEase
        }
        AppMotion.start(view, AnimatorSet().apply { playSequentially(down, up) })
    }

    fun replaceText(textView: TextView, scrollView: ScrollView?, newText: String, animated: Boolean = true) {
        AppMotion.cancel(textView)
        if (!animated || AppMotion.reducedMotion(textView.context)) {
            textView.alpha = 1f
            textView.translationY = 0f
            textView.text = newText
            scrollView?.post { scrollView.scrollTo(0, 0) }
            return
        }
        val outMs = DesktopCapsuleControls.TRANSITION_MS / 2
        val out = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(textView, View.ALPHA, textView.alpha, 0f),
                ObjectAnimator.ofFloat(textView, View.TRANSLATION_Y, textView.translationY, dp(textView, 6).toFloat())
            )
            duration = outMs
            interpolator = DesktopCapsuleControls.CollapseEase
        }
        val enterOffset = -dp(textView, 6).toFloat()
        val enter = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(textView, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(textView, View.TRANSLATION_Y, enterOffset, 0f)
            )
            duration = DesktopCapsuleControls.TRANSITION_MS - outMs
            interpolator = DesktopCapsuleControls.ExpandEase
        }
        out.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                textView.text = newText
                textView.translationY = enterOffset
                scrollView?.scrollTo(0, 0)
            }
        })
        AppMotion.start(textView, AnimatorSet().apply { playSequentially(out, enter) })
    }

    fun flash(view: View) {
        AppMotion.cancel(view)
        if (AppMotion.reducedMotion(view.context)) {
            view.alpha = 1f
            return
        }
        val halfMs = DesktopCapsuleControls.STATE_LAYER_MS / 2
        val fade = AnimatorSet().apply {
            playSequentially(
                ObjectAnimator.ofFloat(view, View.ALPHA, 1f, 0.84f).apply {
                    duration = halfMs
                    interpolator = DesktopCapsuleControls.FastEffectsEase
                },
                ObjectAnimator.ofFloat(view, View.ALPHA, 0.84f, 1f).apply {
                    duration = DesktopCapsuleControls.STATE_LAYER_MS - halfMs
                    interpolator = DesktopCapsuleControls.FastEffectsEase
                },
            )
        }
        AppMotion.start(view, fade)
    }

    fun animateFloat(
        owner: View,
        from: Float,
        to: Float,
        normalMs: Long = DesktopCapsuleControls.TRANSITION_MS,
        update: (Float) -> Unit
    ) {
        AppMotion.cancel(owner)
        if (AppMotion.reducedMotion(owner.context)) {
            update(to)
            return
        }
        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = normalMs
            interpolator = MotionTokens.DmsStandard
            addUpdateListener { update(it.animatedValue as Float) }
        }
        AppMotion.start(owner, animator)
    }

    private fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density).toInt()
}
