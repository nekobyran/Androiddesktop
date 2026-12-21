package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.roundToInt

/** Nyxuri PreferenceInput, constrained to half of the enclosing card. */
internal class SettingsSourceField(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).roundToInt()
    private val curves = SettingsCurves.load(context)
    private val box = GradientDrawable().apply {
        cornerRadius = dp(8).toFloat()
        setColor(M3.SurfaceContainerHigh)
    }
    private var stroke = density
    private var tint = M3.OutlineVariant
    private var focusMotion: ValueAnimator? = null
    private var fade: ValueAnimator? = null
    private var invalid = false

    val input = AppCompatEditText(context).apply {
        background = null
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        isSingleLine = true
        gravity = Gravity.CENTER_VERTICAL
        hint = "https://github.com/…"
        contentDescription = context.desktopText("插件来源")
        setTextColor(M3.OnSurface)
        setHintTextColor(M3.OnSurfaceVariant)
        highlightColor = ColorUtils.setAlphaComponent(M3.Primary, 102)
        textSize = 14f
        setPaddingRelative(dp(8), 0, dp(8), 0)
    }
    private val clear = ImageView(context).apply {
        setImageResource(R.drawable.ic_close_24)
        imageTintList = ColorStateList.valueOf(M3.OnSurfaceVariant)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = M3.ripple(android.graphics.Color.TRANSPARENT, dp(18))
        contentDescription = context.desktopText("清除输入")
        alpha = 0f
        visibility = INVISIBLE
        isFocusable = true
        setOnClickListener {
            input.setText("")
            input.requestFocus()
        }
    }

    init {
        box.setStroke(stroke.roundToInt(), tint)
        background = box
        addView(input, LayoutParams(-1, dp(34), Gravity.CENTER_VERTICAL))
        addView(clear, LayoutParams(dp(36), dp(36), Gravity.CENTER_VERTICAL or Gravity.END).apply {
            marginEnd = dp(4)
        })
        input.setOnFocusChangeListener { _, _ -> border() }
        input.doAfterTextChanged {
            if (invalid) markError(false)
            updateClear()
        }
    }

    fun editable(value: Boolean) {
        input.isEnabled = value
        updateClear()
    }

    fun markError(value: Boolean) {
        invalid = value
        border()
    }

    private fun border() {
        focusMotion?.cancel()
        val from = stroke
        val color = tint
        val end = density * if (input.hasFocus()) 2 else 1
        val to = when {
            invalid -> M3.Error
            input.hasFocus() -> M3.Primary
            else -> M3.OutlineVariant
        }
        fun applyFrame(t: Float) {
            stroke = from + (end - from) * t
            tint = ColorUtils.blendARGB(color, to, t)
            box.setStroke(stroke.roundToInt(), tint)
        }
        if (!isShown || AppMotion.reducedMotion(context)) applyFrame(1f)
        else focusMotion = curves.effects.animate { applyFrame(it.toFloat()) }
    }

    private fun updateClear() {
        val show = !input.text.isNullOrEmpty() && input.isEnabled
        if (show == (clear.visibility == VISIBLE)) return
        fade?.cancel()
        input.setPaddingRelative(dp(8), 0, dp(if (show) 44 else 8), 0)
        clear.visibility = if (show) VISIBLE else INVISIBLE
        if (!show || !isShown || AppMotion.reducedMotion(context)) clear.alpha = if (show) 1f else 0f
        else fade = curves.fastEffects.animate { clear.alpha = it.toFloat() }
    }

    override fun onDetachedFromWindow() {
        focusMotion?.cancel()
        fade?.cancel()
        super.onDetachedFromWindow()
    }
}
