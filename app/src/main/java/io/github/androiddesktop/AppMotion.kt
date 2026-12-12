package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** 透明度使用单调渐变，弹簧位移与缩放共享同一条欠阻尼曲线。 */
object MotionTokens {
    const val PressScale = 0.97f
    const val SurfaceEnterScale = 0.96f
    const val PopoverEnterScale = 0.96f
    const val UnfocusedWindowScale = 0.985f

        const val PressMs = 120L
    const val StateMs = 160L
    const val PopoverMs = 200L
    const val ContentSwitchMs = 220L
    const val ModalMs = 240L
    const val ExitMs = 180L

    // DankMaterialShell's normal timing profile: shorter/short/medium/long = 100/150/300/500 ms.
    const val DmsShorterMs = 100L
    const val DmsShortMs = 150L
    const val DmsMediumMs = 300L
    const val DmsLongMs = 500L
    const val LaunchpadEnterMs = DmsMediumMs
    const val LaunchpadExitMs = DmsShortMs

    val EaseOut: TimeInterpolator = PathInterpolator(0.23f, 1f, 0.32f, 1f)
    val EaseInOut: TimeInterpolator = PathInterpolator(0.77f, 0f, 0.175f, 1f)
    val Drawer: TimeInterpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)
    val DmsStandard: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    val DmsEmphasizedDecel: TimeInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    val DmsEmphasizedAccel: TimeInterpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)

    /** 一个振动周期内完成回弹。时间按各交互的时长归一化，首峰位于一半处。 */
    object Underdamped : TimeInterpolator {
        const val dampingRatio = 0.70
        private const val phase = 2.0 * PI
        private val decay = phase * dampingRatio / sqrt(1.0 - dampingRatio * dampingRatio)
        private val span = 1.0 - exp(-decay)

        override fun getInterpolation(input: Float): Float = sample(input.toDouble()).progress.toFloat()

        /** 速度以每个动画周期的位移为单位，改换目标时可以延续原速度。 */
        internal fun sample(t: Double): Frame {
            if (t <= 0.0) return start
            if (t >= 1.0) return end
            val envelope = exp(-decay * t)
            val wave = envelope * sin(phase * t) / phase
            val cosine = envelope * cos(phase * t)
            return Frame(
                (1.0 - cosine - decay * wave) / span,
                (phase * phase + decay * decay) * wave / span,
                wave,
                cosine - decay * wave,
            )
        }

        private val start = Frame(0.0, 0.0, 0.0, 1.0)
        private val end = Frame(1.0, 0.0, 0.0, 0.0)

        internal class Frame(
            val progress: Double,
            private val rate: Double,
            private val carry: Double,
            private val carryRate: Double,
        ) {
            fun value(from: Double, to: Double, velocity: Double): Double =
                from + (to - from) * progress + velocity * carry

            fun velocity(from: Double, to: Double, initial: Double): Double =
                (to - from) * rate + initial * carryRate
        }
    }
}

object AppMotion {
    private val running = WeakHashMap<View, Animator>()

    fun reducedMotion(context: Context): Boolean {
        val platformDisabled = android.os.Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()
        val scale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return platformDisabled || scale == 0f
    }

    fun duration(context: Context, normalMs: Long): Long = if (reducedMotion(context)) 0L else normalMs

        fun installPressFeedback(view: View) {
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> animateScale(target, MotionTokens.PressScale, MotionTokens.PressMs)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animateScale(target, 1f, MotionTokens.PressMs)
            }
            false
        }
    }

    fun showTopBarIsland(clock: View?, island: View) {
        cancel(island)
        clock?.animate()?.cancel()
        if (reducedMotion(island.context)) {
            clock?.alpha = 0f
            island.visibility = View.VISIBLE
            island.alpha = 1f
            island.scaleX = 1f
            island.scaleY = 1f
            island.translationY = 0f
            return
        }
        clock?.animate()
            ?.alpha(0f)
            ?.setDuration(MotionTokens.DmsShorterMs)
            ?.setInterpolator(MotionTokens.DmsEmphasizedAccel)
            ?.start()
        island.visibility = View.VISIBLE
        island.alpha = 0f
        island.scaleX = 0.86f
        island.scaleY = 0.88f
        island.translationY = -dp(island, 4).toFloat()
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(island, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(island, View.SCALE_X, 0.86f, 1f),
                ObjectAnimator.ofFloat(island, View.SCALE_Y, 0.88f, 1f),
                ObjectAnimator.ofFloat(island, View.TRANSLATION_Y, island.translationY, 0f),
            )
            duration = MotionTokens.DmsMediumMs
            interpolator = MotionTokens.DmsEmphasizedDecel
        }
        start(island, set)
    }

    fun hideTopBarIsland(clock: View?, island: View, onHidden: () -> Unit = {}) {
        cancel(island)
        if (reducedMotion(island.context)) {
            island.visibility = View.GONE
            island.alpha = 0f
            island.scaleX = 1f
            island.scaleY = 1f
            island.translationY = 0f
            clock?.alpha = 1f
            onHidden()
            return
        }
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(island, View.ALPHA, island.alpha, 0f),
                ObjectAnimator.ofFloat(island, View.SCALE_X, island.scaleX, 0.90f),
                ObjectAnimator.ofFloat(island, View.SCALE_Y, island.scaleY, 0.92f),
                ObjectAnimator.ofFloat(island, View.TRANSLATION_Y, island.translationY, -dp(island, 3).toFloat()),
            )
            duration = MotionTokens.DmsShortMs
            interpolator = MotionTokens.DmsEmphasizedAccel
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    island.visibility = View.GONE
                    island.scaleX = 1f
                    island.scaleY = 1f
                    island.translationY = 0f
                    restoreTopBarClock(clock)
                    onHidden()
                }
            })
        }
        start(island, set)
    }

    fun restoreTopBarClock(clock: View?) {
        clock ?: return
        clock.animate().cancel()
        if (reducedMotion(clock.context)) {
            clock.alpha = 1f
            return
        }
        clock.animate()
            .alpha(1f)
            .setDuration(MotionTokens.DmsShortMs)
            .setInterpolator(MotionTokens.DmsEmphasizedDecel)
            .start()
    }

    fun showTopBarChrome(bar: View) {
        cancel(bar)
        if (reducedMotion(bar.context)) {
            bar.alpha = 1f
            bar.translationY = 0f
            return
        }
        if (bar.visibility == View.VISIBLE && bar.alpha == 1f && bar.translationY == 0f) return
        if (bar.alpha == 0f && bar.translationY == 0f) {
            bar.translationY = 8f * bar.resources.displayMetrics.density
        }
        bar.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(MotionTokens.DmsShortMs)
            .setInterpolator(MotionTokens.DmsEmphasizedDecel)
            .start()
    }

    fun installTopBarStructureMotion(host: ViewGroup) {
        if (reducedMotion(host.context) || host.layoutTransition != null) return
        host.layoutTransition = android.animation.LayoutTransition().apply {
            setDuration(android.animation.LayoutTransition.APPEARING, MotionTokens.DmsShortMs)
            setDuration(android.animation.LayoutTransition.DISAPPEARING, MotionTokens.DmsShorterMs)
            setDuration(android.animation.LayoutTransition.CHANGING, MotionTokens.DmsShortMs)
            setInterpolator(android.animation.LayoutTransition.APPEARING, MotionTokens.DmsEmphasizedDecel)
            setInterpolator(android.animation.LayoutTransition.DISAPPEARING, MotionTokens.DmsEmphasizedAccel)
            setInterpolator(android.animation.LayoutTransition.CHANGING, MotionTokens.EaseInOut)
        }
    }

    fun moveTopBarFocusIndicator(indicator: View, targetX: Float) {
        cancel(indicator)
        indicator.visibility = View.VISIBLE
        if (reducedMotion(indicator.context)) {
            indicator.translationX = targetX
            indicator.alpha = 1f
            return
        }
        if (indicator.alpha == 0f) indicator.translationX = targetX
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(indicator, View.TRANSLATION_X, indicator.translationX, targetX),
                ObjectAnimator.ofFloat(indicator, View.ALPHA, indicator.alpha, 1f),
            )
            duration = MotionTokens.StateMs
            interpolator = MotionTokens.EaseInOut
        }
        start(indicator, set)
    }

    fun hideTopBarFocusIndicator(indicator: View) {
        cancel(indicator)
        if (reducedMotion(indicator.context) || indicator.visibility != View.VISIBLE) {
            indicator.alpha = 0f
            indicator.visibility = View.GONE
            return
        }
        val set = AnimatorSet().apply {
            playTogether(ObjectAnimator.ofFloat(indicator, View.ALPHA, indicator.alpha, 0f))
            duration = MotionTokens.DmsShorterMs
            interpolator = MotionTokens.DmsEmphasizedAccel
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) indicator.visibility = View.GONE
                }
            })
        }
        start(indicator, set)
    }

    fun showTopBarPanel(view: View) {
        cancel(view)
        view.visibility = View.VISIBLE
        view.translationY = 0f
        if (reducedMotion(view.context)) {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.alpha = 0f
        view.scaleX = 0.97f
        view.scaleY = 0.97f
        start(view, AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, 0.97f, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, 0.97f, 1f),
            )
            duration = MotionTokens.DmsShortMs
            interpolator = MotionTokens.DmsEmphasizedDecel
        })
    }

    fun hideTopBarPanel(view: View, onHidden: () -> Unit) {
        cancel(view)
        if (reducedMotion(view.context)) {
            onHidden()
            return
        }
        start(view, AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 0f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 0.97f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 0.97f),
            )
            duration = MotionTokens.ExitMs
            interpolator = MotionTokens.EaseOut
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) onHidden() }
            })
        })
    }

    fun showPopover(view: View, fromBottomStart: Boolean = true, durationMs: Int = MotionTokens.PopoverMs.toInt()) {
        cancel(view)
        if (reducedMotion(view.context)) {
            view.visibility = View.VISIBLE
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
            return
        }
        val entering = view.visibility != View.VISIBLE
        view.visibility = View.VISIBLE
        if (fromBottomStart) {
            view.pivotX = 0f
            view.pivotY = view.height.toFloat().coerceAtLeast(1f)
        }
        if (entering) {
            view.alpha = 0f
            view.scaleX = MotionTokens.PopoverEnterScale
            view.scaleY = MotionTokens.PopoverEnterScale
            view.translationY = dp(view, 8).toFloat()
        }
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 1f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, 0f)
            )
            duration = durationMs.toLong()
            interpolator = MotionTokens.EaseOut
        }
        start(view, set)
    }

    fun hidePopover(view: View, onHidden: () -> Unit) {
        cancel(view)
        if (reducedMotion(view.context)) {
            view.alpha = 0f
            view.visibility = View.GONE
            onHidden()
            return
        }
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 0f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, MotionTokens.PopoverEnterScale),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, MotionTokens.PopoverEnterScale),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, dp(view, 6).toFloat())
            )
            duration = MotionTokens.ExitMs
            interpolator = MotionTokens.EaseOut
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    view.visibility = View.GONE
                    onHidden()
                }
            })
        }
        start(view, set)
    }

    fun showLaunchpad(view: View) {
        cancel(view)
        if (reducedMotion(view.context)) {
            view.visibility = View.VISIBLE
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
            return
        }
        val entering = view.visibility != View.VISIBLE
        view.visibility = View.VISIBLE
        if (entering) {
            view.alpha = 0f
            view.scaleX = 1.035f
            view.scaleY = 1.035f
            view.translationY = dp(view, 10).toFloat()
        }
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 1f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, 0f)
            )
            duration = MotionTokens.LaunchpadEnterMs
            interpolator = MotionTokens.DmsEmphasizedDecel
        }
        start(view, set)
    }

    fun hideLaunchpad(view: View, onCancelled: () -> Unit = {}, onHidden: () -> Unit) {
        cancel(view)
        if (reducedMotion(view.context)) {
            view.alpha = 0f
            view.visibility = View.GONE
            onHidden()
            return
        }
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 0f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1.025f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 1.025f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, dp(view, 7).toFloat())
            )
            duration = MotionTokens.LaunchpadExitMs
            interpolator = MotionTokens.DmsEmphasizedAccel
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) {
                        onCancelled()
                        return
                    }
                    view.visibility = View.GONE
                    onHidden()
                }
            })
        }
        start(view, set)
    }

    fun showModal(view: View) {
        cancel(view)
        if (reducedMotion(view.context)) {
            view.visibility = View.VISIBLE
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        val entering = view.visibility != View.VISIBLE
        view.visibility = View.VISIBLE
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        if (entering) {
            view.alpha = 0f
            view.scaleX = MotionTokens.SurfaceEnterScale
            view.scaleY = MotionTokens.SurfaceEnterScale
        }
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, 1f)
            )
            duration = MotionTokens.ModalMs
            interpolator = MotionTokens.EaseOut
        }
        start(view, set)
    }

    fun hideModal(view: View, onHidden: () -> Unit) {
        cancel(view)
        if (reducedMotion(view.context)) {
            view.alpha = 0f
            view.visibility = View.GONE
            onHidden()
            return
        }
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 0f),
                ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, MotionTokens.SurfaceEnterScale),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, MotionTokens.SurfaceEnterScale)
            )
            duration = MotionTokens.ExitMs
            interpolator = MotionTokens.EaseOut
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    view.visibility = View.GONE
                    onHidden()
                }
            })
        }
        start(view, set)
    }

    fun swapContent(container: ViewGroup, newView: View, direction: Int = 1) {
        cancel(container)
        if (container.childCount == 1 && container.getChildAt(0) === newView) return
        (newView.parent as? ViewGroup)?.removeView(newView)
        while (container.childCount > 1) container.removeViewAt(0)
        val oldView = container.getChildAt(0)
        if (oldView === newView) return
        if (reducedMotion(container.context) || oldView == null) {
            container.removeAllViews()
            newView.alpha = 1f
            newView.translationX = 0f
            container.addView(newView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            return
        }

        val enterOffset = dp(container, 16).toFloat() * if (direction >= 0) 1f else -1f
        val exitOffset = -dp(container, 10).toFloat() * if (direction >= 0) 1f else -1f
        newView.alpha = 0f
        newView.translationX = enterOffset
        container.addView(newView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(oldView, View.ALPHA, oldView.alpha, 0f).apply {
                    interpolator = MotionTokens.EaseOut
                },
                ObjectAnimator.ofFloat(oldView, View.TRANSLATION_X, oldView.translationX, exitOffset).apply {
                    interpolator = MotionTokens.Underdamped
                },
                ObjectAnimator.ofFloat(newView, View.ALPHA, 0f, 1f).apply {
                    interpolator = MotionTokens.EaseOut
                },
                ObjectAnimator.ofFloat(newView, View.TRANSLATION_X, enterOffset, 0f).apply {
                    interpolator = MotionTokens.Underdamped
                },
            )
            duration = MotionTokens.ContentSwitchMs
            addListener(object : AnimatorListenerAdapter() {
                private var finished = false
                private fun finish() {
                    if (finished) return
                    finished = true
                    container.removeView(oldView)
                    newView.alpha = 1f
                    newView.translationX = 0f
                }
                override fun onAnimationEnd(animation: Animator) = finish()
                override fun onAnimationCancel(animation: Animator) = finish()
            })
        }
        start(container, set)
    }
    fun settlePulse(view: View) {
        cancel(view)
        if (reducedMotion(view.context)) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        val downX = ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, MotionTokens.PressScale)
        val downY = ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleY, MotionTokens.PressScale)
        val down = AnimatorSet().apply {
            playTogether(downX, downY)
            duration = MotionTokens.PressMs
            interpolator = MotionTokens.EaseOut
        }
        val up = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, MotionTokens.PressScale, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, MotionTokens.PressScale, 1f)
            )
            duration = 260L
            interpolator = MotionTokens.Underdamped
        }
        val sequence = AnimatorSet().apply { playSequentially(down, up) }
        start(view, sequence)
    }

    fun cancel(view: View) {
        running.remove(view)?.cancel()
        view.animate().cancel()
    }

    fun isRunning(view: View): Boolean = running.containsKey(view)

    fun start(view: View, animator: Animator) {
        cancel(view)
        running[view] = animator
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (running[view] === animation) running.remove(view)
            }
            override fun onAnimationCancel(animation: Animator) {
                if (running[view] === animation) running.remove(view)
            }
        })
        animator.start()
    }

    private fun animateScale(view: View, target: Float, normalMs: Long) {
        if (reducedMotion(view.context)) {
            view.scaleX = target
            view.scaleY = target
            return
        }
        view.animate().cancel()
        view.animate()
            .scaleX(target)
            .scaleY(target)
            .setDuration(normalMs)
            .setInterpolator(MotionTokens.EaseOut)
            .withLayer()
            .start()
    }

    private fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density).toInt()
}
