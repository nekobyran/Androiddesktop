package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import android.view.View
import android.view.Gravity
import android.widget.LinearLayout

private fun View.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

// Nyxuri 31d080c, NexusPageBase and ConnectedRect. Hidden rows do not break groups.
internal class PreferenceList(context: Context, private val nested: Boolean = false) : LinearLayout(context) {
    init { orientation = VERTICAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val extra = (MeasureSpec.getSize(widthMeasureSpec) - dp(800)) / 2
        val inset = maxOf(dp(28), extra)
        if (nested) setPadding(0, dp(6), 0, dp(6)) else setPadding(inset, dp(12), inset, dp(16))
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
    private var actionTitle: TextView? = null
    private var summary: TextView? = null
    private var trailing: ImageView? = null

    fun showAction(name: String, detail: String, icon: Int) {
        actionTitle?.text = name
        summary?.text = detail
        trailing?.setImageResource(icon)
        contentDescription = "$name · $detail"
    }

    fun showStatus(detail: String) {
        summary?.text = detail
    }
    private fun actionText(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value
        textSize = size
        includeFontPadding = false
        setTextColor(color)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    fun action(name: String, supportingText: String, icon: Int, onClick: () -> Unit): View =
        apply {
            actionFeedback = true
            minimumHeight = 0
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = if (supportingText.isBlank()) name else "$name · $supportingText"
            isFocusable = true
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(dp(24), dp(24)))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(actionText(name, 14f, ink).also { actionTitle = it })
                if (supportingText.isNotBlank()) {
                    addView(actionText(supportingText, 11f, Material3Tokens.Outline).also { summary = it })
                }
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_right_24)
                trailing = this
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(dp(24), dp(24)))
            setOnClickListener { onClick() }
        }

    fun toggle(
        resetControl: (String, Boolean, () -> Unit) -> View,
        name: String, supportingText: String?, checked: Boolean, default: Boolean? = null, bind: (MaterialSwitch) -> Unit,
    ): View =
        apply {
            minimumHeight = 0
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(actionText(name, 14f, ink))
                if (!supportingText.isNullOrBlank()) {
                    addView(actionText(supportingText, 11f, Material3Tokens.Outline).apply {
                        maxLines = Int.MAX_VALUE
                        summary = this
                    })
                }
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val toggle = SettingsSwitch(context).apply {
                isChecked = checked
                contentDescription = name
                bind(this)
            }
            if (default != null) {
                val reset = resetControl(name, checked != default) { toggle.isChecked = default }
                addView(reset)
                toggle.onStateApplied = { applied ->
                    reset.visibility = if (applied == default) View.GONE else View.VISIBLE
                }
            }
            attachSwitch(toggle)
            addView(toggle, LayoutParams(dp(39), dp(24)).apply { marginStart = dp(8) })
            setOnClickListener { if (toggle.isEnabled) toggle.performClick() }
        }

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
        minimumHeight = 0
        setPadding(dp(20), 0, dp(20), 0)
        val field = DesktopDropdownField(context).apply {
            setHint(name)
            contentDescription = name
            choices = { values.map(labeler) }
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
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private var shape = -1
    private var actionFeedback = false
    private var enabledMotion: android.animation.ValueAnimator? = null
    private val surface = SettingsRowSurface(context, ink)
    private var toggle: SettingsSwitch? = null
    internal val hasSwitch get() = toggle != null
    internal val settingLabel get() = actionTitle?.text?.toString()

    init {
        minimumHeight = dp(56)
        setPadding(dp(20), dp(12), dp(20), dp(12))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun setLast(last: Boolean) {
        val next = (if (first) 1 else 0) + (if (last) 2 else 0)
        if (shape == next) return
        val animate = shape != -1 && isLaidOut && isShown && !AppMotion.reducedMotion(context)
        shape = next
        (layoutParams as LayoutParams).topMargin = if (first) 0 else dp(2)
        surface.style(appearance(), first, last, animate, minOf(width, height))
        if (background !== surface.drawable) background = surface.drawable
    }

    fun applyStyle(style: PanelAppearance) {
        surface.style(style, first, shape and 2 != 0, false, minOf(width, height))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (shape != -1) applyStyle(appearance())
    }

    private fun attachSwitch(control: SettingsSwitch) {
        toggle = control
        control.onInteractionChanged = ::updateInteraction
    }

    override fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        super.setEnabled(enabled)
        toggle?.isEnabled = enabled
        if (!actionFeedback) return
        enabledMotion?.cancel()
        val from = alpha
        val target = if (enabled) 1f else 0.5f
        if (!isLaidOut || !isShown || AppMotion.reducedMotion(context)) {
            alpha = target
            return
        }
        enabledMotion = SettingsCurves.load(context).fastEffects.animate { progress ->
            alpha = (from + (target - from) * progress).toFloat()
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (isClickable && background is android.graphics.drawable.LayerDrawable) updateInteraction()
    }

    private fun updateInteraction() {
        val control = toggle
        surface.interact(
            isEnabled && control?.isEnabled != false,
            isPressed || control?.isPressed == true,
            isHovered || control?.isHovered == true,
            isFocused || control?.isFocused == true,
            isLaidOut && isShown && !AppMotion.reducedMotion(context),
        )
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        enabledMotion?.end()
        enabledMotion = null
        surface.interact(false, false, false, false, false)
        surface.finish()
    }
}
