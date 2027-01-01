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

        fun installPressFeedback(view: View, animated: () -> Boolean = { true }) {
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> pressScale(target, MotionTokens.PressScale, MotionTokens.PressMs, animated())
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pressScale(target, 1f, MotionTokens.PressMs, animated())
            }
            false
        }
    }

    fun installTopBarStructureMotion(host: ViewGroup) {
        if (reducedMotion(host.context) || host.layoutTransition != null) return
        host.layoutTransition = android.animation.LayoutTransition().apply {
            setAnimateParentHierarchy(false)
            for (type in intArrayOf(android.animation.LayoutTransition.APPEARING, android.animation.LayoutTransition.DISAPPEARING)) {
                setStartDelay(type, 0)
                setDuration(type, DesktopCapsuleControls.STATE_LAYER_MS)
                setInterpolator(type, DesktopCapsuleControls.FastEffectsEase)
            }
            for (type in intArrayOf(android.animation.LayoutTransition.CHANGE_APPEARING, android.animation.LayoutTransition.CHANGE_DISAPPEARING)) {
                setStartDelay(type, 0)
                setDuration(type, NyxuriBarMotion.FAST_MS)
                setInterpolator(type, NyxuriBarMotion.fast)
            }
        }
    }

    fun moveTopBarFocusIndicator(indicator: View, targetX: Float, animated: Boolean = true) {
        indicator.animate().cancel()
        val entering = indicator.visibility != View.VISIBLE || indicator.alpha == 0f
        indicator.visibility = View.VISIBLE
        if (!animated || reducedMotion(indicator.context)) {
            indicator.translationX = targetX
            indicator.alpha = 1f
        } else if (entering) {
            indicator.translationX = targetX
            indicator.animate().alpha(1f).setDuration(DesktopCapsuleControls.STATE_LAYER_MS)
                .setInterpolator(DesktopCapsuleControls.FastEffectsEase).start()
        } else {
            indicator.alpha = 1f
            indicator.animate().translationX(targetX).setDuration(NyxuriBarMotion.FAST_MS)
                .setInterpolator(NyxuriBarMotion.standardFast).start()
        }
    }

    fun hideTopBarFocusIndicator(indicator: View, animated: Boolean = true) {
        indicator.animate().cancel()
        if (!animated || reducedMotion(indicator.context) || indicator.visibility != View.VISIBLE) {
            indicator.alpha = 0f
            indicator.visibility = View.GONE
            return
        }
        indicator.animate().alpha(0f).setDuration(DesktopCapsuleControls.STATE_LAYER_MS)
            .setInterpolator(DesktopCapsuleControls.FastEffectsEase)
            .withEndAction { indicator.visibility = View.GONE }
            .start()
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

    private class Reveal(visible: Boolean, val fullscreen: Boolean) {
        val opacity = SpringState(if (visible) 1f else 0f)
        val width = SpringState(if (visible) 1f else .5f)
        val height = SpringState(if (visible) 1f else .72f)

        fun draw(view: View, offset: Float) {
            val fraction = opacity.position.coerceIn(0f, 1f)
            if (fullscreen) {
                val remaining = 1f - fraction
                val travel = remaining * (.6f + remaining * .4f)
                view.scaleX = 1f - travel * .058f
                view.scaleY = view.scaleX
                view.translationY = travel * minOf(view.height / 40f, dp(view, 16).toFloat())
                view.alpha = fraction
            } else {
                view.scaleX = width.position.coerceIn(.05f, 1.06f)
                view.scaleY = height.position.coerceIn(.05f, 1.06f)
                view.alpha = minOf(1f, 1.6f * fraction)
                view.translationY = offset
                view.invalidate()
            }
        }
    }

    private val launchMotion = WeakHashMap<View, Reveal>()

    fun showLaunchpad(view: View, fullscreen: Boolean, transparent: Boolean = false) =
        revealLaunchpad(view, fullscreen, true, {}, {}, transparent)

    fun hideLaunchpad(view: View, fullscreen: Boolean, onCancelled: () -> Unit, onHidden: () -> Unit) =
        revealLaunchpad(view, fullscreen, false, onCancelled, onHidden)

    private fun revealLaunchpad(
        view: View, fullscreen: Boolean, opening: Boolean, cancelled: () -> Unit, hidden: () -> Unit,
        transparent: Boolean = false,
    ) {
        cancel(view)
        val state = launchMotion.getOrPut(view) { Reveal(view.visibility == View.VISIBLE, fullscreen) }
        val target = if (opening) 1f else 0f
        val travel = dp(view, 12).toFloat()
        val origin = if (view.visibility == View.VISIBLE) view.translationY else travel
        if (fullscreen) {
            state.opacity.velocity = if (opening) maxOf(0f, state.opacity.velocity) else minOf(0f, state.opacity.velocity)
        } else if (!opening) {
            state.width.velocity = minOf(0f, state.width.velocity)
            state.height.velocity = minOf(0f, state.height.velocity)
        } else if (transparent && view.visibility != View.VISIBLE) {
            state.width.position = 1f
            state.height.position = 1f
        }
        val startWidth = state.width.position
        val sizeGoal = if (opening) 1f else minOf(.92f, minOf(startWidth, state.height.position) - .04f)
        val destination = if (opening) 0f else travel
        fun render() {
            val range = sizeGoal - startWidth
            val progress = if (range == 0f) 1f else ((state.width.position - startWidth) / range).coerceIn(0f, 1f)
            state.draw(view, origin + progress * (destination - origin))
        }
        view.visibility = View.VISIBLE
        fun finish() {
            launchMotion.remove(view)
            view.alpha = target
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
            view.invalidate()
            if (!opening) {
                view.visibility = View.GONE
                hidden()
            }
        }
        if (reducedMotion(view.context)) return finish()
        render()
        var previous = 0L
        val fadeRate = when {
            !fullscreen && opening -> 17.32f
            !fullscreen -> 30f
            opening -> 22f
            else -> 26f
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val dt = ((it.currentPlayTime - previous) * .001f).coerceIn(.0005f, .05f)
                previous = it.currentPlayTime
                var moving = state.opacity.advance(target, dt, fadeRate, if (opening) .98f else .9f, .002f)
                if (!fullscreen) {
                    val rate = if (opening) 17f else 30f
                    val damping = if (opening) .97f else .9f
                    val tolerance = if (opening) .001f else .002f
                    val wide = state.width.advance(sizeGoal, dt, rate, damping, tolerance)
                    val tall = state.height.advance(sizeGoal, dt, rate, damping, tolerance)
                    if (opening) moving = moving || wide || tall
                }
                render()
                val faded = fullscreen && !opening && state.opacity.position < .02f
                if ((!moving || faded) && it.animatedFraction < 1f) it.end()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var interrupted = false
                override fun onAnimationCancel(animation: Animator) { interrupted = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (interrupted) cancelled() else finish()
                }
            })
        }
        start(view, animator)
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

    private fun pressScale(view: View, target: Float, normalMs: Long, animated: Boolean) {
        if (animated) {
            animateScale(view, target, normalMs)
            return
        }
        if (view.scaleX == 1f && view.scaleY == 1f) return
        view.animate().cancel()
        view.scaleX = 1f
        view.scaleY = 1f
    }

    private fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density).toInt()
}
