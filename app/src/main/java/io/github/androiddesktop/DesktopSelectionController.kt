package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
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
        active = true
        desktop.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        overlay.invalidateSelf()
    }
    private val slop = ViewConfiguration.get(desktop.context).scaledTouchSlop

    private var overlayInstalled = false

    fun install(onPointer: (Float, Float) -> Unit = { _, _ -> }) {
        if (!overlayInstalled) {
        overlayInstalled = true
        desktop.overlay.add(overlay)
        desktop.addOnLayoutChangeListener { _, _, _, right, bottom, _, _, _, _ -> overlay.setBounds(0, 0, right - desktop.left, bottom - desktop.top) }
        overlay.setBounds(0, 0, desktop.width, desktop.height)
        }
        desktop.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP) onPointer(event.x, event.y)
            if (!enabled() || event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    anchorX = event.x; anchorY = event.y; active = false
                    box.set(anchorX, anchorY, anchorX, anchorY)
                    desktop.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!active && (abs(event.x - anchorX) > slop || abs(event.y - anchorY) > slop)) desktop.removeCallbacks(longPress)
                    if (active) {
                        box.set(min(anchorX, event.x), min(anchorY, event.y), max(anchorX, event.x), max(anchorY, event.y))
                        updateSelection()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    desktop.removeCallbacks(longPress)
                    if (!active && event.actionMasked == MotionEvent.ACTION_UP) { selected.clear(); onSelectionChanged(emptySet()); desktop.performClick() }
                    active = false; overlay.invalidateSelf(); true
                }
                else -> true
            }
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
