package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** Nyxuri 31d080c ControlCenterWindow.qml. The title is outside the moving viewport. */
internal class SettingsPageHost(context: Context) : FrameLayout(context) {
    private var motion: ValueAnimator? = null
    private var pending: (() -> View)? = null
    val awaitingSwap get() = pending != null

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        pending != null || super.onInterceptTouchEvent(event)

    private fun replaceBody(): View {
        val create = requireNotNull(pending)
        pending = null
        val body = create()
        removeAllViews()
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        return body
    }

    fun show(direction: Int, animate: Boolean, create: () -> View) {
        motion?.cancel()
        motion = null
        pending = create
        val outgoing = getChildAt(0)
        if (!animate || outgoing == null || !isLaidOut || AppMotion.reducedMotion(context)) {
            replaceBody()
            return
        }
        // Keep the interrupted page's actual translation and opacity. Disabling its widgets
        // would visibly recolor them before the fade, especially switches and sliders.
        val initialOpacity = outgoing.alpha
        val offset = direction * 28f * resources.displayMetrics.density
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        outgoing.clearFocus()
        val next = ValueAnimator.ofFloat(0f, 220f)
        motion = next
        next.duration = 220L
        next.interpolator = LinearInterpolator()
        next.addUpdateListener { animation ->
            val elapsed = (animation.animatedValue as Float).roundToInt()
            if (elapsed < 80) {
                val progress = MaterialSurfaceControls.outCubic(elapsed / 80.0)
                outgoing.alpha = (initialOpacity * (1.0 - progress)).toFloat()
            } else {
                val body = if (pending != null) replaceBody() else getChildAt(0)
                val progress = MaterialSurfaceControls.outCubic((elapsed - 80) / 140.0)
                body.alpha = progress.toFloat()
                body.translationY = (offset - offset * progress).toFloat()
                if (elapsed >= 220) motion = null
            }
        }
        next.start()
    }

    override fun onDetachedFromWindow() {
        motion?.cancel()
        motion = null
        getChildAt(0)?.apply {
            alpha = 1f
            translationY = 0f
        }
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pending != null) replaceBody()
    }
}
