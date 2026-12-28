package io.github.androiddesktop

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.View
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

data class WindowResizeTrigger(
    val widthDp: Int = 28,
    val visible: Boolean = false,
    val blur: Boolean = false,
) {
    fun write(editor: SharedPreferences.Editor) {
        editor.putInt(WIDTH, widthDp.coerceIn(MIN_DP, MAX_DP))
            .putBoolean(VISIBLE, visible)
            .putBoolean(BLUR, blur)
    }

    companion object {
        const val MIN_DP = 4
        const val MAX_DP = 48
        private const val WIDTH = "window_resize_trigger_dp"
        private const val VISIBLE = "window_resize_trigger_visible"
        private const val BLUR = "window_resize_trigger_blur"

        fun read(prefs: SharedPreferences): WindowResizeTrigger {
            val defaults = WindowResizeTrigger()
            return WindowResizeTrigger(
                prefs.getInt(WIDTH, defaults.widthDp).coerceIn(MIN_DP, MAX_DP),
                prefs.getBoolean(VISIBLE, defaults.visible),
                prefs.getBoolean(BLUR, defaults.blur),
            )
        }
    }
}

/** Only the frame's alpha is softened. No application pixels are captured or filtered. */
internal class ResizeTriggerFrame(private val density: Float) {
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val destination = Rect()
    private var mask: Bitmap? = null
    private var cachedWidth = 0

    // Blur the corner as one continuous L. Its last column is far enough
    // from the turn to stretch across any straight edge without a seam.
    private fun softCorner(width: Int): Bitmap {
        mask?.let { if (cachedWidth == width) return it }
        val radius = minOf(5f * density, width * 0.4f)
        val pad = (radius * 3).roundToInt().coerceAtLeast(1).toFloat()
        val size = width + pad.toInt() + 1
        val result = Bitmap.createBitmap(size, width, Bitmap.Config.ALPHA_8)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
        val corner = Path().apply {
            moveTo(-pad, -pad)
            lineTo(size + pad, -pad)
            lineTo(size + pad, width - radius)
            lineTo(width - radius, width - radius)
            lineTo(width - radius, width + pad)
            lineTo(-pad, width + pad)
            close()
        }
        Canvas(result).drawPath(corner, paint)
        cachedWidth = width
        mask = result
        return result
    }

    private fun band(canvas: Canvas, length: Int, width: Int, blur: Boolean) {
        if (!blur) {
            destination.set(0, 0, length - width, width)
            canvas.drawRect(destination, tint)
            return
        }
        val corner = softCorner(width)
        source.set(0, 0, width, width)
        canvas.drawBitmap(corner, source, source, tint)
        source.set(corner.width - 1, 0, corner.width, width)
        destination.set(width, 0, length - width, width)
        canvas.drawBitmap(corner, source, destination, tint)
    }

    fun draw(canvas: Canvas, w: Int, h: Int, edge: Int, blur: Boolean, handleHalf: Int, handleHeight: Int) {
        if (edge <= 0) return
        tint.color = ColorUtils.setAlphaComponent(Material3Tokens.Primary, if (blur) 66 else 42)
        val saved = canvas.save()
        val gap = minOf(handleHalf, w / 2 - edge)
        if (gap > 0) canvas.clipOutHandle(w / 2 - gap, w / 2 + gap, minOf(edge, handleHeight))
        band(canvas, w, edge, blur)
        canvas.restoreToCount(saved)
        val sides = canvas.save()
        canvas.translate(w.toFloat(), 0f)
        canvas.rotate(90f)
        band(canvas, h, edge, blur)
        canvas.translate(h.toFloat(), 0f)
        canvas.rotate(90f)
        band(canvas, w, edge, blur)
        canvas.translate(w.toFloat(), 0f)
        canvas.rotate(90f)
        band(canvas, h, edge, blur)
        canvas.restoreToCount(sides)
    }

    @Suppress("DEPRECATION")
    private fun Canvas.clipOutHandle(left: Int, right: Int, bottom: Int) {
        if (android.os.Build.VERSION.SDK_INT >= 26) clipOutRect(left, 0, right, bottom)
        else clipRect(left.toFloat(), 0f, right.toFloat(), bottom.toFloat(), android.graphics.Region.Op.DIFFERENCE)
    }
}

internal fun DesktopSettingsPanel.addResizeTriggerSettings(parent: LinearLayout, initial: WindowResizeTrigger) {
    val defaults = WindowResizeTrigger()
    parent.addView(sectionHeader(ui("窗口拉伸")))
    parent.addView(sliderRow(ui("拉伸触发范围"), initial.widthDp, WindowResizeTrigger.MIN_DP,
        WindowResizeTrigger.MAX_DP, " dp", defaults.widthDp) { width ->
        update { copy(resizeTrigger = resizeTrigger.copy(widthDp = width)) }
    })
    val blurRow = toggleRow(ui("模糊拉伸触发框"), ui("柔化触发框的内边缘，不模糊应用内容。"),
        initial.blur, defaults.blur) { enabled ->
        update { copy(resizeTrigger = resizeTrigger.copy(blur = enabled)) }
    }
    blurRow.visibility = if (initial.visible) View.VISIBLE else View.GONE
    parent.addView(toggleRow(ui("显示拉伸触发框"), ui("标出自由窗口四边和四角的拉伸区域。隐藏后仍可拖动。"),
        initial.visible, defaults.visible) { enabled ->
        update { copy(resizeTrigger = resizeTrigger.copy(visible = enabled)) }
        animateSettingsRowVisibility(blurRow, enabled)
    })
    parent.addView(blurRow)
}
