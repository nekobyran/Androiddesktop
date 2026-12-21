package io.github.androiddesktop

import android.os.SystemClock
import android.view.View
import kotlin.math.roundToInt

/** Time-based edge motion. Per-axis fractional pixels survive frame boundaries. */
internal class OverviewEdgeScroll(
    private val delay: Int,
    private val horizontal: Boolean,
    private val moved: () -> Unit,
) : Runnable {
    private var target: View? = null
    private var speed = 0f
    private var last = 0L
    private var fraction = 0f

    fun update(view: View?, velocity: Float) {
        if (view == null || velocity == 0f || !canScroll(view, velocity)) {
            stop()
            return
        }
        if (view !== target || speed * velocity < 0f) {
            stop()
            target = view
            last = SystemClock.uptimeMillis() + delay
            view.postDelayed(this, delay.toLong())
        }
        speed = velocity
    }

    fun stop() {
        target?.removeCallbacks(this)
        target = null
        fraction = 0f
        speed = 0f
    }

    private fun canScroll(view: View, velocity: Float): Boolean {
        val sign = if (velocity > 0f) 1 else -1
        return if (horizontal) view.canScrollHorizontally(sign) else view.canScrollVertically(sign)
    }

    override fun run() {
        val view = target ?: return
        if (!view.isAttachedToWindow || !canScroll(view, speed)) {
            stop()
            return
        }
        val now = SystemClock.uptimeMillis()
        val travel = fraction + speed * (now - last).coerceAtLeast(0) / 1000f
        last = now
        val delta = travel.roundToInt()
        fraction = travel - delta
        if (delta != 0) {
            if (horizontal) view.scrollBy(delta, 0) else view.scrollBy(0, delta)
            moved()
        }
        if (target === view) view.postOnAnimation(this)
    }

    companion object {
        fun factor(position: Float, span: Int, trigger: Int): Float {
            val edge = minOf(trigger.toFloat(), span / 2f)
            if (edge < 0.01f) return 0f
            val p = position.coerceIn(0f, span.toFloat())
            return when {
                p < edge -> (p - edge) / edge
                p > span - edge -> (p + edge - span) / edge
                else -> 0f
            }
        }
    }
}
