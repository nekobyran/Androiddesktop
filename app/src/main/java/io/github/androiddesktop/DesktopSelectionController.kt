package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Handles selection only on empty desktop space; icon and context-click handling stay with their views. */
class DesktopSelectionController(
    private val desktop: View,
    private val items: () -> Map<String, View>,
    private val enabled: () -> Boolean,
    private val onSelectionChanged: (Set<String>) -> Unit,
) {
    private val selected = linkedSetOf<String>()
    private var anchorX = 0f
    private var anchorY = 0f
    private var active = false
    /** 本次按下是否来自鼠标左键；用于让鼠标「按下即可框选」而不必长按。 */
    private var mouseMarquee = false
    private val box = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(48, 75, 150, 255) }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(75, 150, 255); style = Paint.Style.STROKE; strokeWidth = desktop.resources.displayMetrics.density }
    private val overlay = object : Drawable() {
        override fun draw(canvas: Canvas) {
            if (!enabled()) return
            if (active) { canvas.drawRect(box, fill); canvas.drawRect(box, stroke) }
            val base = IntArray(2); desktop.getLocationOnScreen(base)
            for ((id, view) in items()) {
                if (id !in selected || !view.isShown) continue
                val origin = IntArray(2); view.getLocationOnScreen(origin)
                val rect = RectF((origin[0] - base[0]).toFloat(), (origin[1] - base[1]).toFloat(),
                    (origin[0] - base[0] + view.width).toFloat(), (origin[1] - base[1] + view.height).toFloat())
                canvas.drawRoundRect(rect, 10f, 10f, fill)
                canvas.drawRoundRect(rect, 10f, 10f, stroke)
            }
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Android") override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
    private val longPress = Runnable {
        // 空白处长按到 500ms 立即弹菜单；落在图标上的长按交给图标自己的手势。
        if (!enabled()) return@Runnable
        if (!hitsItem(anchorX, anchorY)) {
            contextShown = true
            desktop.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onEmptyLongPress?.invoke(anchorX, anchorY)
            return@Runnable
        }
        active = true
        desktop.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        overlay.invalidateSelf()
    }
    private val slop = ViewConfiguration.get(desktop.context).scaledTouchSlop
    /** 空白处长按后抬手时回调（桌面右键菜单）。 */
    var onEmptyLongPress: ((Float, Float) -> Unit)? = null
    /** 鼠标右键（BUTTON_SECONDARY）落在空白处时回调（桌面上下文菜单）。 */
    var onEmptyContextClick: ((Float, Float) -> Unit)? = null

    private var overlayInstalled = false
    /** 本次按下是否已经弹出过长按菜单，抬手时不再重复弹。 */
    private var contextShown = false

    fun install(onPointer: (Float, Float) -> Unit = { _, _ -> }) {
        if (!overlayInstalled) {
        overlayInstalled = true
        desktop.overlay.add(overlay)
        desktop.addOnLayoutChangeListener { _, _, _, right, bottom, _, _, _, _ -> overlay.setBounds(0, 0, right - desktop.left, bottom - desktop.top) }
        overlay.setBounds(0, 0, desktop.width, desktop.height)
        }
        desktop.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP) onPointer(event.x, event.y)
            if (!enabled()) return@setOnTouchListener false
            // 鼠标右键按下：桌面空白处直接弹上下文菜单；落在图标上时由图标自己的
            // OnContextClickListener 处理，这里只吞掉事件避免误触框选。
            if (event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                if (event.actionMasked == MotionEvent.ACTION_DOWN && !hitsItem(event.x, event.y)) {
                    onEmptyContextClick?.invoke(event.x, event.y)
                }
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    anchorX = event.x; anchorY = event.y; active = false; contextShown = false
                    box.set(anchorX, anchorY, anchorX, anchorY)
                    // 需求 05：鼠标框选应当「按下后拖动即选」，不再要求先长按；否则鼠标一移动
                    // 超过 slop 就会取消长按，永远无法进入框选，批量拖入回收站失效。
                    // 仅按下不动（单击）仍按原逻辑当作点击，不会误弹右键菜单。
                    mouseMarquee = event.isFromSource(InputDevice.SOURCE_MOUSE) &&
                        (event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0
                    // 鼠标左键走框选/右键菜单，长按菜单只针对触摸。
                    if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                        desktop.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = abs(event.x - anchorX) > slop || abs(event.y - anchorY) > slop
                    if (!active && mouseMarquee && moved) {
                        // 鼠标按下后一开始拖动就进入框选，无需长按。
                        desktop.removeCallbacks(longPress)
                        active = true
                    }
                    if (!active && !mouseMarquee && moved) desktop.removeCallbacks(longPress)
                    if (active) {
                        box.set(min(anchorX, event.x), min(anchorY, event.y), max(anchorX, event.x), max(anchorY, event.y))
                        updateSelection()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    desktop.removeCallbacks(longPress)
                    val emptyLongPress = active && event.actionMasked == MotionEvent.ACTION_UP &&
                        !contextShown && box.width() < slop && box.height() < slop && !hitsItem(anchorX, anchorY)
                    if (!active && !contextShown && event.actionMasked == MotionEvent.ACTION_UP) {
                        selected.clear(); onSelectionChanged(emptySet()); desktop.performClick()
                    }
                    active = false
                    mouseMarquee = false
                    contextShown = false
                    overlay.invalidateSelf()
                    if (emptyLongPress) onEmptyLongPress?.invoke(anchorX, anchorY)
                    true
                }
                else -> true
            }
        }
        // 右键通常以 ACTION_BUTTON_PRESS 的 generic motion 到达，不会走 onTouch。
        desktop.setOnGenericMotionListener { _, event ->
            if (!enabled() || event.actionMasked != MotionEvent.ACTION_BUTTON_PRESS) return@setOnGenericMotionListener false
            if (event.buttonState and MotionEvent.BUTTON_SECONDARY == 0) return@setOnGenericMotionListener false
            onPointer(event.x, event.y)
            if (!hitsItem(event.x, event.y)) onEmptyContextClick?.invoke(event.x, event.y)
            true
        }
    }

    /** 长按点是否落在某个桌面项目上。 */
    private fun hitsItem(x: Float, y: Float): Boolean {
        val base = IntArray(2); desktop.getLocationOnScreen(base)
        return items().any { (_, view) ->
            val origin = IntArray(2); view.getLocationOnScreen(origin)
            x >= origin[0] - base[0] && x <= origin[0] - base[0] + view.width &&
                y >= origin[1] - base[1] && y <= origin[1] - base[1] + view.height
        }
    }

    private fun updateSelection() {
        val base = IntArray(2); desktop.getLocationOnScreen(base)
        selected.clear()
        items().forEach { (id, view) ->
            val origin = IntArray(2); view.getLocationOnScreen(origin)
            val item = RectF((origin[0] - base[0]).toFloat(), (origin[1] - base[1]).toFloat(),
                (origin[0] - base[0] + view.width).toFloat(), (origin[1] - base[1] + view.height).toFloat())
            if (view.isShown && RectF.intersects(box, item)) selected.add(id)
        }
        onSelectionChanged(selected.toSet())
        overlay.invalidateSelf()
    }
}
