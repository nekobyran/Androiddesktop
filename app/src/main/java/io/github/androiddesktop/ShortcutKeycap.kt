package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

private fun Context.keyDp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

internal val SuperKeyStyle.caption get() = if (this == SuperKeyStyle.Command) "⌘" else "Super"

// Corresponding Android hardware keys for Nyxuri ShortcutKeySymbols.js.
private fun keyIcon(code: Int) = when (code) {
    KeyEvent.KEYCODE_VOLUME_UP -> R.drawable.ic_volume_up_24
    KeyEvent.KEYCODE_VOLUME_MUTE -> R.drawable.ic_volume_off_24
    KeyEvent.KEYCODE_MEDIA_PLAY -> R.drawable.ic_play_arrow_24
    KeyEvent.KEYCODE_MEDIA_PAUSE -> R.drawable.ic_pause_24
    KeyEvent.KEYCODE_MEDIA_STOP -> R.drawable.ic_stop_24
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> R.drawable.ic_skip_previous_24
    KeyEvent.KEYCODE_MEDIA_NEXT -> R.drawable.ic_skip_next_24
    KeyEvent.KEYCODE_SLEEP -> R.drawable.ic_night_light_24
    else -> null
}

internal fun shortcutKeycap(context: Context, text: String, code: Int? = null): View {
    fun dp(value: Int) = context.keyDp(value)
    val icon = code?.let(::keyIcon)
    val key = if (icon != null) {
        ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurface)
            minimumWidth = dp(32)
            adjustViewBounds = true
            maxWidth = dp(32)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(5), dp(6), dp(7))
        }
    } else {
        TextView(context).apply {
            this.text = text
            textSize = 16f
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.CENTER
            minimumWidth = dp(30)
            setTextColor(Material3Tokens.OnSurface)
            val horizontal = dp(14)
            setPadding(dp(7), dp(1), horizontal - dp(7), dp(3))
            DesktopTypography.bind(this, DesktopFontRole.Mono)
        }
    }
    key.contentDescription = if (text == "⌘") "Super" else text
    key.background = LayerDrawable(arrayOf(
        Material3Tokens.surface(Material3Tokens.OnSurface, dp(5)),
        Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(4)),
    )).apply { setLayerInset(1, dp(1), dp(1), dp(1), dp(3)) }
    return key
}

/** ThemePage.qml, superKeyFlow. Wrap at two 84 dp choices and the 8 dp gap. */
internal class SuperKeyChoices(
    context: Context,
    private var selected: SuperKeyStyle,
    private val change: (SuperKeyStyle) -> Unit,
) : LinearLayout(context) {
    private val buttons = SuperKeyStyle.entries.map { style ->
        KeyChoice(context, style).apply {
            isSelected = style == selected
            setOnClickListener {
                if (selected == style) return@setOnClickListener
                select(style)
            }
        }
    }

    init {
        for (button in buttons) addView(button, LayoutParams(context.keyDp(84), context.keyDp(56)))
    }

    private fun select(style: SuperKeyStyle) {
        selected = style
        buttons.forEach { it.isSelected = it.style == style }
        change(style)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val gap = context.keyDp(8)
        val vertical = MeasureSpec.getSize(widthMeasureSpec) < context.keyDp(84) * 2 + gap
        orientation = if (vertical) VERTICAL else HORIZONTAL
        (buttons.last().layoutParams as LayoutParams).apply {
            val rtl = this@SuperKeyChoices.layoutDirection == View.LAYOUT_DIRECTION_RTL
            setMargins(
                if (!vertical && !rtl) gap else 0,
                if (vertical) gap else 0,
                if (!vertical && rtl) gap else 0,
                0,
            )
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

private class KeyChoice(context: Context, val style: SuperKeyStyle) : FrameLayout(context) {
    private val radius = context.keyDp(8)
    private val fill = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, radius)
    private var hover = 0f
    private var motion: ValueAnimator? = null

    init {
        val label = if (style == SuperKeyStyle.Text) "Super" else "⌘ Command"
        contentDescription = label
        TooltipCompat.setTooltipText(this, label)
        isFocusable = true
        isClickable = true
        background = fill
        foreground = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 31)),
            null, Material3Tokens.surface(Color.WHITE, radius),
        )
        addView(shortcutKeycap(context, style.caption).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(-2, context.keyDp(32), Gravity.CENTER))
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = RadioButton::class.java.name
        info.isCheckable = true
        info.isChecked = isSelected
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (background == null) return
        val target = when {
            isHovered -> 0.08f
            isFocused -> 0.12f
            else -> 0f
        }
        motion?.cancel()
        if (hover == target || !isLaidOut || !isShown || AppMotion.reducedMotion(context)) {
            showLayer(target)
            return
        }
        val from = hover
        motion = SettingsCurves.load(context).fastEffects.animate { amount ->
            showLayer((from + (target - from) * amount).toFloat())
        }
    }

    private fun showLayer(amount: Float) {
        hover = amount
        val color = if (isSelected) Material3Tokens.SecondaryContainer else Material3Tokens.SurfaceContainerHigh
        fill.setColor(ColorUtils.blendARGB(color, Material3Tokens.OnSurface, amount))
    }

    override fun onDetachedFromWindow() {
        motion?.cancel()
        super.onDetachedFromWindow()
    }
}
