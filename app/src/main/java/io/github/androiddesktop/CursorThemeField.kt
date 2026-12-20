package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** Nyxuri SearchSelectMenuField uses a flat selection field, unlike the split preference button. */
internal class CursorThemeField(
    context: Context,
    private var selected: CursorStyle,
    private val commit: (CursorStyle) -> Unit,
) : FrameLayout(context) {
    private val curves = SettingsCurves.load(context)
    private var menu: DesktopDropdown.DropdownPopupWindow? = null
    private val caption = text(selected.label)
    private val arrow = image(R.drawable.ic_expand_more_24)
    private val indicator = View(context)

    init {
        isFocusable = true
        addView(caption, LayoutParams(-1, -1).apply {
            marginStart = dp(14)
            marginEnd = dp(42)
        })
        addView(arrow, LayoutParams(dp(20), dp(20), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(12)
        })
        addView(indicator, LayoutParams(-1, dp(1), Gravity.BOTTOM))
        setOnClickListener { if (menu == null) open() else menu?.dismiss() }
        setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_DPAD_DOWN || event.action != KeyEvent.ACTION_DOWN) false
            else {
                if (menu == null) open()
                true
            }
        }
        display(false)
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()

    private fun text(value: String) = TextView(context).apply {
        text = value
        setTextColor(Material3Tokens.OnSurface)
        textSize = 14f
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        DesktopTypography.bind(this)
    }

    private fun image(resource: Int) = ImageView(context).apply {
        setImageResource(resource)
        setColorFilter(Material3Tokens.OnSurfaceVariant)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun display(open: Boolean) {
        caption.text = selected.label
        contentDescription = "光标主题，${selected.label}"
        background = Material3Tokens.ripple(
            if (open) Material3Tokens.SurfaceContainerHighest else Material3Tokens.SurfaceContainerHigh, 0)
        indicator.layoutParams = LayoutParams(-1, dp(if (open) 2 else 1), Gravity.BOTTOM)
        indicator.setBackgroundColor(if (open) Material3Tokens.Primary else Material3Tokens.Outline)
        arrow.animate().cancel()
        val angle = if (open) 180f else 0f
        if (AppMotion.reducedMotion(context) || !isAttachedToWindow) arrow.rotation = angle
        else arrow.animate().rotation(angle).setDuration(curves.spatial.duration).setInterpolator(curves.spatial).start()
    }

    private fun open() {
        val available = Rect()
        getWindowVisibleDisplayFrame(available)
        val point = IntArray(2)
        getLocationOnScreen(point)
        val box = bounds(available, Rect(point[0], point[1], point[0]+width, point[1]+height),
            CursorStyle.entries.size, resources.displayMetrics.density)
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = object : ScrollView(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (event.action == KeyEvent.ACTION_UP) menu?.dismiss()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(16))
            clipToOutline = true
            setPadding(dp(6), dp(6), dp(6), dp(6))
            addView(rows, LayoutParams(-1, -2))
        }
        fun sync() {
            for (theme in CursorStyle.entries) {
                val row = rows.getChildAt(theme.ordinal) as LinearLayout
                val checked = selected == theme
                row.isSelected = checked
                row.contentDescription = if (checked) "${theme.label}，已选中" else theme.label
                row.background = Material3Tokens.ripple(
                    if (checked) Material3Tokens.PrimaryContainer else Color.TRANSPARENT, dp(8))
                row.getChildAt(0).visibility = if (checked) VISIBLE else INVISIBLE
                (row.getChildAt(1) as TextView).setTextColor(
                    if (checked) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurface)
            }
        }
        for (theme in CursorStyle.entries) {
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(12), 0)
                isFocusable = true
                addView(image(R.drawable.ic_check_24).apply { setColorFilter(Material3Tokens.OnPrimaryContainer) },
                    LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(10) })
                addView(text(theme.label), LinearLayout.LayoutParams(0, -1, 1f))
                setOnClickListener {
                    if (selected != theme) {
                        selected = theme
                        commit(theme)
                        display(true)
                        sync()
                    }
                }
            }
            rows.addView(row, LinearLayout.LayoutParams(-1, dp(40)))
        }
        sync()
        val popup = DesktopDropdown.DropdownPopupWindow(scroll, box.width(), box.height(), true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.animationStyle = 0
        popup.elevation = dp(8).toFloat()
        popup.onCloseRequested = {
            display(false)
            scroll.animate().cancel()
            if (AppMotion.reducedMotion(context) || !isAttachedToWindow) popup.finishDismiss()
            else scroll.animate().alpha(0f).translationY(-dp(4).toFloat())
                .setDuration(curves.fastEffects.duration).setInterpolator(curves.fastEffects)
                .withEndAction { popup.finishDismiss() }.start()
        }
        popup.setOnDismissListener { menu = null }
        menu = popup
        display(true)
        val animate = !AppMotion.reducedMotion(context)
        if (animate) {
            scroll.alpha = 0f
            scroll.translationY = -dp(4).toFloat()
        }
        popup.showAtLocation(this, Gravity.TOP or Gravity.LEFT, box.left, box.top)
        rows.getChildAt(selected.ordinal).requestFocusFromTouch()
        if (animate) scroll.animate().alpha(1f).translationY(0f)
            .setDuration(curves.standardDecel.duration).setInterpolator(curves.standardDecel).start()
    }

    override fun onDetachedFromWindow() {
        menu?.finishDismiss()
        arrow.animate().cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        fun bounds(viewport: Rect, field: Rect, count: Int, density: Float): Rect {
            fun dp(n: Int) = (n * density).roundToInt()
            val safe = Rect(viewport).apply { inset(dp(12), dp(12)) }
            val width = minOf(field.width(), safe.width().coerceAtLeast(1))
            val height = minOf(dp(12) + dp(40) * count.coerceIn(1, 10), safe.height().coerceAtLeast(1))
            val left = field.left.coerceIn(safe.left, maxOf(safe.left, safe.right - width))
            val below = field.bottom + dp(6)
            val above = field.top - height - dp(6)
            val top = when {
                below + height <= safe.bottom -> below
                above >= safe.top -> above
                else -> below.coerceIn(safe.top, maxOf(safe.top, safe.bottom - height))
            }
            return Rect(left, top, left + width, top + height)
        }
    }
}
