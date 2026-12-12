package io.github.androiddesktop

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Home-to-all-apps gesture; long-pressed icons retain ownership of a drag. */
internal data class MobileDrawerDrag(val app: DesktopApp)

internal class MobileHomeGestureLayout(
    context: Context,
    private val enabled: () -> Boolean,
    private val onSelect: () -> Unit,
    private val onStart: () -> Unit,
    private val onProgress: (Float) -> Unit,
    private val onEnd: (Float, Float, Boolean) -> Unit,
) : FrameLayout(context) {
    private val config = ViewConfiguration.get(context)
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var tracking = false
    private var progress = 0f
    private var velocity: VelocityTracker? = null
    private val selectIcons = Runnable {
        if (hasWindowFocus() && enabled()) {
            onSelect()
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                tracking = false
                progress = 0f
                downX = event.x
                downY = event.y
                downTime = event.eventTime
            }
            MotionEvent.ACTION_MOVE -> {
                if (startIfSwipe(event)) return true
                velocity?.addMovement(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.recycle()
                velocity = null
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Only blank space delivers DOWN here. Child icons own their long press.
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (isClickable) {
                if (enabled()) postDelayed(selectIcons, ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (dx * dx + dy * dy > config.scaledTouchSlop * config.scaledTouchSlop) {
                    removeCallbacks(selectIcons)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                removeCallbacks(selectIcons)
        }
        if (!tracking) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE && startIfSwipe(event)) return true
            return super.onTouchEvent(event)
        }
        velocity?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> update(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                val speed = velocity?.yVelocity ?: 0f
                val canceled = event.actionMasked == MotionEvent.ACTION_CANCEL
                val open = !canceled && when {
                    speed < -resources.displayMetrics.density * 1000f -> true
                    speed > resources.displayMetrics.density * 1000f -> false
                    else -> progress > 0.4f
                }
                tracking = false
                velocity?.recycle()
                velocity = null
                onEnd(progress, speed, open)
            }
        }
        return true
    }

    private fun startIfSwipe(event: MotionEvent): Boolean {
        val dx = event.x - downX
        val dy = event.y - downY
        if (!enabled() || event.eventTime - downTime >= ViewConfiguration.getLongPressTimeout() ||
            dy >= -config.scaledTouchSlop || abs(dy) <= abs(dx)) return false
        tracking = true
        onStart()
        update(event)
        return true
    }

    private fun update(event: MotionEvent) {
        progress = ((downY - event.y) / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        onProgress(progress)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(selectIcons)
        velocity?.recycle()
        velocity = null
        super.onDetachedFromWindow()
    }
}
