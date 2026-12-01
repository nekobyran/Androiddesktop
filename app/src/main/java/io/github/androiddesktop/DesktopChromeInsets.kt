package io.github.androiddesktop

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt

/** The space occupied by resting desktop bars within a layer. */
internal object DesktopChromeInsets {
    fun edgeMargin(params: ViewGroup.MarginLayoutParams, direction: DesktopBarDirection): Int = when (direction) {
        DesktopBarDirection.Top -> params.topMargin
        DesktopBarDirection.Bottom -> params.bottomMargin
        DesktopBarDirection.Left -> params.leftMargin
        DesktopBarDirection.Right -> params.rightMargin
    }

    fun dockMargin(
        direction: DesktopBarDirection,
        baseMargin: Int,
        dockThickness: Int,
        taskbar: View?,
        spacing: Int,
    ): Int {
        if (taskbar == null) return baseMargin
        val params = taskbar.layoutParams as? ViewGroup.MarginLayoutParams ?: return baseMargin
        val thickness = if (direction.vertical) taskbar.width else taskbar.height
        val outerMargin = edgeMargin(params, direction)
        if (thickness == 0 || baseMargin + dockThickness + spacing <= outerMargin) return baseMargin
        return maxOf(baseMargin, outerMargin + thickness + spacing)
    }

    fun measure(layer: View, bars: List<Pair<View, DesktopBarDirection>>): Rect {
        val location = IntArray(2).also(layer::getLocationOnScreen)
        val left = location[0]
        val top = location[1]
        val right = left + layer.width
        val bottom = top + layer.height
        val insets = Rect()
        for ((bar, direction) in bars) {
            if (!bar.isAttachedToWindow || bar.width <= 0 || bar.height <= 0) continue
            bar.getLocationOnScreen(location)
            val barLeft = location[0] - bar.translationX.roundToInt()
            val barTop = location[1] - bar.translationY.roundToInt()
            val barRight = barLeft + bar.width
            val barBottom = barTop + bar.height
            if (barRight <= left || barLeft >= right || barBottom <= top || barTop >= bottom) continue
            when (direction) {
                DesktopBarDirection.Top -> insets.top = maxOf(insets.top, barBottom - top)
                DesktopBarDirection.Bottom -> insets.bottom = maxOf(insets.bottom, bottom - barTop)
                DesktopBarDirection.Left -> insets.left = maxOf(insets.left, barRight - left)
                DesktopBarDirection.Right -> insets.right = maxOf(insets.right, right - barLeft)
            }
        }
        insets.left = insets.left.coerceAtMost(layer.width / 2)
        insets.top = insets.top.coerceAtMost(layer.height / 2)
        insets.right = insets.right.coerceAtMost(layer.width - insets.left)
        insets.bottom = insets.bottom.coerceAtMost(layer.height - insets.top)
        return insets
    }
}
