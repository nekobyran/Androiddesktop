package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Narrow windows scroll each row rather than truncating labels. */
internal class PaperEffectGroup(
    context: Context,
    name: String,
    selected: PaperEffect,
    changed: (PaperEffect) -> Unit,
) : SettingsSegmentGroup<PaperEffect>(
    context, name, selected, PaperEffect.available, PaperEffect::label, Gravity.CENTER, changed,
)

internal open class SettingsSegmentGroup<T>(
    context: Context,
    private val name: String,
    selected: T,
    items: List<T>,
    private val label: (T) -> String,
    alignment: Int,
    private val changed: (T) -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (density * n).roundToInt()
    private val curves = SettingsCurves.load(context)
    private val buttons = mutableListOf<Segment>()
    private var current = selected

    init {
        orientation = VERTICAL
        for ((index, effects) in items.chunked(5).withIndex()) {
            val strip = LinearLayout(context).apply {
                gravity = alignment or Gravity.CENTER_VERTICAL
                clipChildren = false
            }
            for ((i, effect) in effects.withIndex()) {
                val button = Segment(effect, i == 0, i == effects.lastIndex)
                buttons.add(button)
                strip.addView(button, LayoutParams(button.baseWidth, dp(40)).apply {
                    if (i != 0) marginStart = dp(4)
                })
            }
            addView(HorizontalScrollView(context).apply {
                isFillViewport = true
                isHorizontalScrollBarEnabled = false
                addView(strip, android.widget.FrameLayout.LayoutParams(-2, -2))
            }, LayoutParams(-1, dp(40)).apply { if (index != 0) topMargin = dp(4) })
        }
    }

    fun select(effect: T) {
        if (current == effect) return
        current = effect
        buttons.forEach { it.update() }
        changed(effect)
    }

    private inner class Segment(val effect: T, val first: Boolean, val last: Boolean) :
        androidx.appcompat.widget.AppCompatTextView(context) {
        private val box = GradientDrawable()
        private var sizeMotion: ValueAnimator? = null
        private var inkMotion: ValueAnimator? = null
        private var bounce: ValueAnimator? = null
        private var pressedBefore = false
        private var leftRadius = 0f
        private var rightRadius = 0f
        private var expansion = 0f
        private var fill = 0
        private var ready = false
        val baseWidth: Int

        init {
            text = context.desktopText(label(effect))
            contentDescription = "$name · $text"
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = false
            isFocusable = true
            background = box
            setOnClickListener { select(effect) }
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            baseWidth = ceil(paint.measureText(text.toString())).toInt() + dp(24)
            ready = true
            update(false)
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            if (ready) update()
        }

        fun update(animate: Boolean = true) {
            val active = effect == current
            if (isSelected != active) {
                isSelected = active
                return
            }
            val animateNow = animate && isLaidOut && isShown && !AppMotion.reducedMotion(context)
            typeface = android.graphics.Typeface.create(if (active) "sans-serif-medium" else "sans-serif", android.graphics.Typeface.NORMAL)
            val base = if (active) M3.Primary else M3.SecondaryContainer
            val ink = if (active) M3.OnPrimary else M3.OnSecondaryContainer
            val overlay = if (active) ColorUtils.blendARGB(M3.SurfaceContainer, M3.OnSurfaceVariant, if (isPressed) .15f else .08f) else ink
            val nextFill = ColorUtils.blendARGB(base, overlay, when {
                isPressed -> if (active) .30f else .46f
                isHovered || isFocused -> if (active) .13f else .10f
                else -> 0f
            })
            val fromFill = fill
            val fromInk = currentTextColor
            fun color(t: Float) {
                fill = ColorUtils.blendARGB(fromFill, nextFill, t)
                box.setColor(fill)
                setTextColor(ColorUtils.blendARGB(fromInk, ink, t))
            }
            inkMotion?.cancel()
            if (animateNow) inkMotion = curves.effects.animate { color(it.toFloat()) } else color(1f)

            val fromLeft = leftRadius
            val fromRight = rightRadius
            val fromExpansion = expansion
            val targetLeft = if (active || first || isPressed) 20f else 6f
            val targetRight = if (active || last || isPressed) 20f else 6f
            val targetExpansion = if (isPressed) 1f else 0f
            if (pressedBefore != isPressed) {
                pressedBefore = isPressed
                bounce?.cancel()
                val startScale = scaleX
                val endScale = if (isPressed) .97f else 1f
                fun scale(t: Float) {
                    scaleX = startScale + (endScale - startScale) * t
                    scaleY = scaleX
                }
                if (animateNow) {
                    bounce = curves.defaultSpatial.animate { scale(it.toFloat()) }.setDuration(400)
                } else scale(1f)
            }
            fun shape(t: Float) {
                leftRadius = fromLeft + (targetLeft - fromLeft) * t
                rightRadius = fromRight + (targetRight - fromRight) * t
                expansion = fromExpansion + (targetExpansion - fromExpansion) * t
                val l = leftRadius * density
                val r = rightRadius * density
                box.cornerRadii = floatArrayOf(l, l, r, r, r, r, l, l)
                val w = baseWidth + (dp(10) * expansion).roundToInt()
                layoutParams?.let {
                    if (it.width != w) {
                        it.width = w
                        requestLayout()
                    }
                }
            }
            sizeMotion?.cancel()
            if (animateNow) sizeMotion = curves.elementResize.animate { shape(it.toFloat()) } else shape(1f)
        }

        override fun onDetachedFromWindow() {
            bounce?.cancel()
            sizeMotion?.cancel()
            inkMotion?.cancel()
            super.onDetachedFromWindow()
        }
    }
}

internal fun LinearLayout.effectRows(
    title: String,
    effect: PaperEffect,
    row: () -> PreferenceRow,
    reset: (String, Boolean, () -> Unit) -> View,
    change: (PaperEffect) -> Unit,
) {
    val d = resources.displayMetrics.density
    val label = context.desktopText(title)
    lateinit var group: PaperEffectGroup
    val restore = reset(label, effect != PaperEffect.Fade) { group.select(PaperEffect.Fade) }
    addView(LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = label
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(M3.OnSurfaceVariant)
            setPadding((4*d).toInt(), (12*d).toInt(), (4*d).toInt(), (4*d).toInt())
        }, LayoutParams(0, -2, 1f))
        addView(restore)
    })
    group = PaperEffectGroup(context, label, effect) { next ->
        restore.visibility = if (next == PaperEffect.Fade) View.GONE else View.VISIBLE
        change(next)
    }
    addView(row().apply { addView(group, LayoutParams(-1, -2)) })
}
