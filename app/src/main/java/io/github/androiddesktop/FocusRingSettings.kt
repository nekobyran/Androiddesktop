package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale
import kotlin.math.roundToInt

internal fun DesktopSettingsPanel.addFocusRingSettings(parent: LinearLayout, initial: FocusRingStyle) {
    val defaults = FocusRingStyle()
    val preview = FocusRingPreview(context, initial)
    fun save(change: FocusRingStyle.() -> FocusRingStyle) {
        update {
            val next = focusRing.change()
            preview.style = next
            copy(focusRing = next)
        }
    }
    parent.addView(sectionHeader(ui("窗口焦点环")))
    parent.addView(preferenceRow().apply {
        gravity = Gravity.CENTER
        addView(preview, LinearLayout.LayoutParams(-1, (96 * resources.displayMetrics.density).roundToInt()))
    })
    parent.addView(toggleRow(ui("显示焦点环"), ui("在焦点窗口外侧绘制轮廓，全屏时隐藏。"),
        initial.enabled, defaults.enabled) { save { copy(enabled = it) } })
    parent.addView(sliderRow(ui("焦点环宽度"), initial.width, 1, 16, " dp", defaults.width,
        preview = { preview.style = preview.style.copy(width = it) }) { width -> save { copy(width = width) } })
    parent.addView(choiceRow(ui("焦点环配色"), FocusRingPalette.entries, initial.palette,
        { ui(it.label) }, defaults.palette) { palette -> save { copy(palette = palette) } })
    parent.addView(actionRow(ui("自定义焦点颜色"), ui("设置活动、非活动和渐变终点颜色"), R.drawable.ic_palette_24) {
        editRingColors(preview.style) { active, inactive, end ->
            save { copy(palette = FocusRingPalette.Custom, active = active, inactive = inactive, end = end) }
            refreshFromStore()
        }
    })
    parent.addView(toggleRow(ui("渐变焦点环"), null, initial.gradient, defaults.gradient) { enabled ->
        save { copy(gradient = enabled) }
    })
    parent.addView(sliderRow(ui("渐变角度"), initial.angle, 0, 360, "°", defaults.angle,
        preview = { preview.style = preview.style.copy(angle = it) }) { angle -> save { copy(angle = angle) } })
    parent.addView(toggleRow(ui("相对工作区渐变"), ui("开启后渐变固定在工作区，关闭时随窗口移动。"),
        initial.workspace, defaults.workspace) { enabled -> save { copy(workspace = enabled) } })
}

internal class FocusRingPreview(context: Context, initial: FocusRingStyle) : View(context) {
    var style = initial
        set(value) {
            field = value
            invalidate()
        }
    private val painter = FocusRingPainter()
    private val viewport = RectF()
    private val tile = RectF()
    private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12f * resources.displayMetrics.scaledDensity
    }
    private val focused = context.desktopText("活动窗口")
    private val unfocused = context.desktopText("非活动窗口")

    init {
        contentDescription = "$focused · $unfocused"
    }

    override fun onDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val padding = 18 * density
        val radius = DesktopShape.px(context).toFloat()
        viewport.set(0f, 0f, width.toFloat(), height.toFloat())
        for (index in 0..1) {
            val active = index == 0
            val half = width / 2f
            tile.set(index * half + padding, padding, (index + 1) * half - padding, height - padding)
            if (tile.isEmpty) continue
            painter.draw(canvas, tile, viewport, radius, density, style, active, 1f)
            paint.color = Material3Tokens.SurfaceContainerHigh
            canvas.drawRoundRect(tile, radius, radius, paint)
            paint.color = Material3Tokens.OnSurface
            val label = android.text.TextUtils.ellipsize(if (active) focused else unfocused,
                paint, tile.width(), android.text.TextUtils.TruncateAt.END)
            canvas.drawText(label.toString(), tile.centerX(), tile.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
        }
    }
}

private fun DesktopSettingsPanel.editRingColors(
    initial: FocusRingStyle,
    save: (Int, Int, Int) -> Unit,
) {
    val form = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val side = (20 * resources.displayMetrics.density).roundToInt()
        setPadding(side, 0, side, 0)
    }
    fun field(label: String, value: Int): TextInputEditText {
        val layout = TextInputLayout(context).apply { hint = ui(label) }
        val input = TextInputEditText(context).apply {
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(7))
            setText(String.format(Locale.ROOT, "#%06X", value and 0xffffff))
            setSelectAllOnFocus(true)
        }
        layout.addView(input, LinearLayout.LayoutParams(-1, -2))
        form.addView(layout, LinearLayout.LayoutParams(-1, -2))
        return input
    }
    val fields = listOf(field("活动颜色", initial.active), field("非活动颜色", initial.inactive),
        field("渐变终点颜色", initial.end))
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(ui("自定义焦点颜色"))
        .setView(ScrollView(context).apply { addView(form) })
        .setNegativeButton(android.R.string.cancel, null)
        .setNeutralButton(ui("重置")) { _, _ ->
            save(FocusRingStyle.ACTIVE, FocusRingStyle.INACTIVE, FocusRingStyle.END)
        }
        .setPositiveButton(ui("保存"), null)
        .show()
    dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val colors = fields.map { input ->
            val hex = input.text.toString().trim().removePrefix("#")
            if (!hex.matches(Regex("[0-9a-fA-F]{6}"))) {
                input.error = ui("请输入六位十六进制颜色")
                input.requestFocus()
                return@setOnClickListener
            }
            hex.toInt(16) or (0xff shl 24)
        }
        save(colors[0], colors[1], colors[2])
        dialog.dismiss()
    }
}
