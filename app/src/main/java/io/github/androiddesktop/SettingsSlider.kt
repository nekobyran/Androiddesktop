package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import com.google.android.material.slider.Slider
import kotlin.math.abs
import kotlin.math.roundToInt

/** A 28 dp strip around the native Material slider. Only deliberate taps seek absolutely. */
internal class SettingsSlider(
    context: Context,
    name: String,
    initial: Int,
    private val low: Int,
    private val high: Int,
    private val step: Int,
    private val display: (Int) -> Unit,
    private val preview: ((Int) -> Unit)?,
    private val commit: (Int) -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val curves = SettingsCurves.load(context)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var committed = initial.coerceIn(low, high)
    private var shown = committed
    private var downX = 0f
    private var downY = 0f
    private var pointer = -1
    private var dragging = false
    private var heightMotion: ValueAnimator? = null
    private var positionMotion: ValueAnimator? = null
    private val slider = Slider(context)

    init {
        contentDescription = name
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        DesktopCapsuleControls.styleCapsuleSlider(slider)
        slider.apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            valueFrom = low.toFloat()
            valueTo = high.toFloat()
            // Keep values saved before the step changed, such as 420 ms, until the next edit.
            stepSize = if ((committed - low) % step == 0) step.toFloat() else 0f
            value = committed.toFloat()
            isTickVisible = false
            trackHeight = dp(12f)
            trackCornerSize = dp(6f)
            trackInsideCornerSize = dp(2f)
            thumbWidth = dp(4f)
            thumbHeight = dp(15f)
            thumbTrackGapSize = dp(6f)
            trackInactiveTintList = ColorStateList.valueOf(Material3Tokens.SecondaryContainer)
            tickInactiveTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            refreshDrawableState()
            addOnChangeListener { _, next, user ->
                if (user) {
                    positionMotion?.cancel()
                    val target = snap(next)
                    setPosition(target.toFloat(), true)
                    accept(target)
                }
            }
        }
        // BaseSlider enforces its own minimum height. Center it inside the narrower input strip.
        addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL).apply {
            marginStart = dp(6f) - slider.trackSidePadding
            marginEnd = dp(6f) - slider.trackSidePadding
        })
        setPosition(committed.toFloat(), true)
    }

    private fun dp(value: Float) = (density * value).roundToInt()
    private fun snap(raw: Float) = (low + ((raw - low) / step).roundToInt() * step).coerceIn(low, high)

    private fun setPosition(raw: Float, settled: Boolean) {
        slider.stepSize = if (settled && (raw - low) % step == 0f) step.toFloat() else 0f
        slider.value = raw.coerceIn(low.toFloat(), high.toFloat())
        val remaining = (1f - (slider.value - low) / (high - low)) * slider.trackWidth - dp(4f)
        slider.trackStopIndicatorSize = dp(4 * (remaining / (12 * density)).coerceIn(0f, 1f))
    }

    private fun accept(next: Int) {
        committed = next
        shown = next
        display(next)
        commit(next)
    }

    fun select(next: Int) {
        positionMotion?.cancel()
        val target = next.coerceIn(low, high)
        if (!isLaidOut || AppMotion.reducedMotion(context) || slider.value == target.toFloat()) {
            setPosition(target.toFloat(), true)
        } else {
            val start = slider.value
            positionMotion = curves.fastEffects.animate { fraction ->
                setPosition((start + (target - start) * fraction).toFloat(), fraction == 1.0)
            }
        }
        accept(target)
    }

    private fun press(active: Boolean) {
        heightMotion?.cancel()
        val end = dp(if (active) 19.2f else 15f)
        if (!isLaidOut || AppMotion.reducedMotion(context)) {
            slider.thumbHeight = end
            return
        }
        val start = slider.thumbHeight
        val from = if (start == dp(19.2f)) 19.2 * density else start.toDouble()
        val to = (if (active) 19.2 else 15.0) * density
        heightMotion = curves.spatial.animate { fraction ->
            slider.thumbHeight = (from + (to - from) * fraction).roundToInt()
            slider.invalidate()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed && pointer == -1 && positionMotion?.isRunning != true) setPosition(committed.toFloat(), true)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) finishPosition()
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            return slider.dispatchKeyEvent(event)
        }
        return super.dispatchKeyEvent(event)
    }

    // The native thumb extends outside the visible strip. Announce the committed step,
    // never a transient animation value or two separate accessibility targets.
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.SeekBar::class.java.name
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, low.toFloat(), high.toFloat(), committed.toFloat(),
        )
        info.isScrollable = true
        if (committed < high) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (committed > low) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val next = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> committed + step
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> committed - step
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val key = AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE
                if (arguments?.containsKey(key) != true) return false
                snap(arguments.getFloat(key))
            }
            else -> return super.performAccessibilityAction(action, arguments)
        }
        if (!isEnabled || next !in low..high || next == committed) return false
        select(next)
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED)
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL && pointer == -1 && slider.isEnabled) {
            val delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (delta != 0f) {
                val next = (committed + if (delta > 0) step else -step).coerceIn(low, high)
                if (next != committed) select(next)
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = slider.isEnabled

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!slider.isEnabled || width == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishPosition()
                pointer = event.getPointerId(0)
                downX = event.x
                downY = event.y
                dragging = false
                press(true)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelDrag()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointer) cancelDrag()
                return true
            }
        }
        val index = event.findPointerIndex(pointer)
        if (index < 0) return false
        val x = event.getX(index)
        val dx = x - downX
        val dy = event.getY(index) - downY
        if (!dragging && abs(dy) > slop && abs(dy) > abs(dx)) {
            cancelDrag()
            return false
        }
        if (!dragging && abs(dx) > slop) {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val raw = if (dragging) committed + (if (rtl) -dx else dx) / width * (high - low)
            else low + (if (rtl) width - x else x) / width * (high - low)
        val next = snap(raw)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            pointer = -1
            press(false)
            if (dragging) {
                parent?.requestDisallowInterceptTouchEvent(false)
                setPosition(next.toFloat(), true)
                accept(next)
            } else {
                performClick()
                select(next)
            }
        } else if (dragging && event.actionMasked == MotionEvent.ACTION_MOVE) {
            setPosition(raw, false)
            if (shown != next) {
                shown = next
                display(next)
                preview?.invoke(next)
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun cancelDrag() {
        if (pointer == -1) return
        pointer = -1
        parent?.requestDisallowInterceptTouchEvent(false)
        press(false)
        setPosition(committed.toFloat(), true)
        if (shown != committed) {
            shown = committed
            display(committed)
            preview?.invoke(committed)
        }
    }

    private fun finishPosition() {
        positionMotion?.takeIf { it.isStarted }?.end()
        positionMotion = null
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        heightMotion?.end()
        finishPosition()
        super.onDetachedFromWindow()
    }
}
