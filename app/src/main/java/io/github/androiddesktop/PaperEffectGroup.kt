package io.github.androiddesktop

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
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
        private val corners = SegmentMotion(curves.elementResize, 6.0, ::segmentNumber) { radius ->
            val l = ((if (first) 20.0 else radius) * density).toFloat()
            val r = ((if (last) 20.0 else radius) * density).toFloat()
            box.cornerRadii = floatArrayOf(l, l, r, r, r, r, l, l)
        }
        private val widthMotion = SegmentMotion(curves.elementResize, 0.0, ::segmentNumber) { width ->
            layoutParams?.let {
                val pixels = width.roundToInt()
                if (it.width != pixels) {
                    it.width = pixels
                    requestLayout()
                }
            }
        }
        private val bounce = SegmentMotion(curves.clickBounce, 1.0, ::segmentNumber) {
            scaleX = it.toFloat()
            scaleY = scaleX
        }
        private val backgroundMotion = SegmentMotion(curves.effects, 0, ::segmentColor, box::setColor)
        private val textMotion = SegmentMotion(curves.effects, 0, ::segmentColor, ::setTextColor)
        private var ready = false
        val baseWidth get() = widthMotion.value.roundToInt()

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
                if (animate) return
            }
            val animateNow = animate && isLaidOut && isShown && !AppMotion.reducedMotion(context)
            typeface = android.graphics.Typeface.create(if (active) "sans-serif-medium" else "sans-serif", android.graphics.Typeface.NORMAL)
            val base = if (active) M3.Primary else M3.SecondaryContainer
            val ink = if (active) M3.OnPrimary else M3.OnSecondaryContainer
            val overlay = if (active) segmentMix(M3.SurfaceContainer, M3.OnSurfaceVariant, if (isPressed) .15 else .08) else ink
            val nextFill = segmentMix(base, overlay, when {
                isPressed -> if (active) .30 else .46
                isHovered || isFocused -> if (active) .13 else .10
                else -> 0.0
            })
            backgroundMotion.move(nextFill, animateNow)
            textMotion.move(ink, animateNow)
            corners.move(if (active || isPressed) 20.0 else 6.0, animateNow)
            val textWidth = ceil(paint.measureText(text.toString()).toDouble())
            widthMotion.move(textWidth + dp(24) + if (isPressed) dp(10) else 0, animateNow)
            bounce.move(if (isPressed) .97 else 1.0, animateNow)
        }

        override fun onDetachedFromWindow() {
            corners.finish()
            bounce.finish()
            widthMotion.finish()
            backgroundMotion.finish()
            textMotion.finish()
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
