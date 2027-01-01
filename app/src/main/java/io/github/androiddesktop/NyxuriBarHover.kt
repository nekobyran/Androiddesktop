package io.github.androiddesktop

import android.animation.ValueAnimator
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.roundToInt

/** BarHoverPill reveals the measured text through a clip, without stretching its glyphs. */
internal class NyxuriBarHover(private val button: FrameLayout, private val mode: BarReadout = BarReadout.Hover) {
    private val context = button.context
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private val compact = button.layoutParams.width
    private val clip = FrameLayout(context)
    private val label = TextView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setTextColor(Material3Tokens.OnSurface)
        DesktopTypography.bind(this, DesktopFontRole.Ui, 500)
        textSize = 12f
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private var width = 0
    private var target = 0
    private var motion: ValueAnimator? = null

    init {
        val icon = button.getChildAt(0)
        val inset = (compact - icon.layoutParams.width) / 2
        (icon.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            marginStart = inset
        }
        clip.addView(label, FrameLayout.LayoutParams(0, compact))
        button.addView(clip, FrameLayout.LayoutParams(0, compact, Gravity.START or Gravity.CENTER_VERTICAL))
        button.setOnHoverListener { _, event ->
            reveal(event.actionMasked != android.view.MotionEvent.ACTION_HOVER_EXIT || button.isFocused)
            false
        }
        button.setOnFocusChangeListener { _, focused -> reveal(focused || button.isHovered) }
        button.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = reveal(false)
            override fun onViewDetachedFromWindow(v: View) {
                motion?.cancel()
                target = 0
                applyWidth(0)
            }
        })
    }

    fun update(value: String) {
        if (label.text == value) return
        label.text = value
        if (mode == BarReadout.Always || button.isHovered || button.isFocused) reveal(true)
    }

    private fun reveal(hovered: Boolean) {
        val open = mode == BarReadout.Always || (mode == BarReadout.Hover && hovered)
        val span = if (open) ceil(label.paint.measureText(label.text.toString())).toInt().coerceAtMost(dp(76)) else 0
        if (target == span) return
        target = span
        if (open) label.layoutParams = label.layoutParams.apply { width = span }
        motion?.cancel()
        if (!button.isShown || AppMotion.reducedMotion(context)) {
            applyWidth(span)
            return
        }
        motion = ValueAnimator.ofInt(width, span).apply {
            duration = NyxuriBarMotion.FAST_MS
            interpolator = NyxuriBarMotion.standardFast
            addUpdateListener { applyWidth(it.animatedValue as Int) }
            start()
        }
    }

    private fun applyWidth(next: Int) {
        if (next == width) return
        width = next
        val gap = minOf(dp(4), (width + 1) / 2)
        val inset = (compact - button.getChildAt(0).layoutParams.width) / 2
        val params = clip.layoutParams as FrameLayout.LayoutParams
        params.marginStart = compact - inset + gap
        params.width = width
        clip.alpha = (width.toFloat() / maxOf(dp(12), target)).coerceIn(0f, 1f)
        clip.layoutParams = params
        val slot = button.layoutParams as LinearLayout.LayoutParams
        slot.width = compact + gap + width
        button.layoutParams = slot
    }
}
