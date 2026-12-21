package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.Gravity
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils

private fun View.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

// Nyxuri 31d080c, NexusPageBase and ConnectedRect. Hidden rows do not break groups.
internal class PreferenceList(context: Context) : LinearLayout(context) {
    init { orientation = VERTICAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val extra = (MeasureSpec.getSize(widthMeasureSpec) - dp(800)) / 2
        val inset = maxOf(dp(28), extra)
        setPadding(inset, dp(12), inset, dp(16))
        var previous: PreferenceRow? = null
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val row = child as? PreferenceRow
            previous?.setLast(row == null)
            row?.first = previous == null
            previous = row
        }
        previous?.setLast(true)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

internal open class PreferenceRow(
    context: Context,
    private val appearance: () -> PanelAppearance,
    private val ink: Int,
) : LinearLayout(context) {
    var first = true
    fun <T> choice(
        resetControl: (String, Boolean, () -> Unit) -> View,
        name: String,
        values: List<T>,
        selected: T,
        labeler: (T) -> String,
        default: T? = null,
        icon: Int? = null,
        description: String = "",
        searchable: Boolean = false,
        onSelected: (T) -> Unit,
    ): View = apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        var current = selected
        val field = DesktopDropdownField(context).apply {
            setHint(name)
            setValue(labeler(current))
            setInset(true)
            if (description.isNotEmpty()) {
                minimumHeight = dp(36)
                addDescription(icon, description)
            }
        }
        val reset = default?.let { initial ->
            resetControl(name, current != initial) {
                current = initial
                field.setValue(labeler(initial))
                onSelected(initial)
            }
        }
        field.onItemSelected = { index ->
            val next = values[index]
            current = next
            field.setValue(labeler(next))
            reset?.visibility = if (next != default) View.VISIBLE else View.GONE
            onSelected(next)
        }
        field.setOnClickListener {
            DesktopDropdown.show(field, values, current, labeler, searchable)
        }
        if (reset != null) field.insertReset(reset)
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, if (description.isEmpty()) dp(36) else LayoutParams.WRAP_CONTENT))
    }

    private var shape = -1

    init {
        minimumHeight = dp(56)
        setPadding(dp(20), dp(12), dp(20), dp(12))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun setLast(last: Boolean) {
        val next = (if (first) 1 else 0) + (if (last) 2 else 0)
        if (shape == next) return
        shape = next
        (layoutParams as LayoutParams).topMargin = if (first) 0 else dp(2)
        applyStyle(appearance())
    }

    fun applyStyle(style: PanelAppearance) {
        val top = dp(if (first) 28 else 4) * style.roundness / 100f
        val bottom = dp(if (shape and 2 != 0) 28 else 4) * style.roundness / 100f
        val fill = GradientDrawable().apply {
            cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
            Material3Tokens.stylePanel(this, style)
        }
        background = if (isClickable) android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 31)), fill, null
        ) else fill
    }
}
