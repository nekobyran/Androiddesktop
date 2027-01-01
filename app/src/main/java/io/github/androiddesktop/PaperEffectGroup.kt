package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import io.github.androiddesktop.Material3Tokens as M3
import java.nio.IntBuffer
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        buttons.forEach { it.refreshFontWidth() }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private inner class Segment(val effect: T, val first: Boolean, val last: Boolean) :
        androidx.appcompat.widget.AppCompatTextView(context) {
        private val painter = SettingsCornerPainter(context.assets)
        private val box = object : GradientDrawable() {
            private val edgePaint = Paint().apply { isFilterBitmap = false }
            private val area = Rect()
            private var backgroundFrame: Bitmap? = null

            override fun draw(canvas: Canvas) {
                if (bounds.isEmpty) return
                val radii = requireNotNull(cornerRadii)
                val fill = requireNotNull(color).defaultColor
                if (scaleX != 1f) {
                    val pixels = DesktopCoreNative.segmentPixels(
                        bounds.width(), bounds.height(), radii[0], radii[2], scaleX, fill
                    )
                    area.set(bounds)
                    area.inset(-1, -1)
                    val frame = backgroundFrame?.takeIf { it.width == area.width() && it.height == area.height() }
                        ?: Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
                            .also { backgroundFrame = it }
                    frame.copyPixelsFromBuffer(IntBuffer.wrap(pixels))
                    // The raster already includes the spring. Cancel only the View scale for
                    // this background; the label and touch target still follow the View.
                    val save = canvas.save()
                    canvas.scale(1f / scaleX, 1f / scaleY, bounds.exactCenterX(), bounds.exactCenterY())
                    canvas.drawBitmap(frame, null, area, edgePaint)
                    canvas.restoreToCount(save)
                    return
                }
                backgroundFrame = null
                fun paintSide(radius: Float) =
                    painter.draw(canvas, bounds, radius, radius, 0f, fill, 0, 0)
                if (radii[0] == radii[2]) {
                    if (!paintSide(radii[0])) super.draw(canvas)
                    return
                }
                val mid = bounds.centerX()
                for (left in listOf(true, false)) {
                    val save = canvas.save()
                    canvas.clipRect(if (left) bounds.left else mid, bounds.top,
                        if (left) mid else bounds.right, bounds.bottom)
                    if (!paintSide(if (left) radii[0] else radii[2])) super.draw(canvas)
                    canvas.restoreToCount(save)
                }
            }
        }
        private val corners = SegmentMotion(curves.elementResize, 2.0, ::segmentNumber) { radius ->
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
            invalidate()
        }
        private val backgroundMotion = SegmentMotion(curves.effects, 0, ::segmentColor, box::setColor)
        private val textMotion = SegmentMotion(curves.effects, 0, ::segmentColor, ::setTextColor)
        private var ready = false
        private var measuredFace: android.graphics.Typeface? = null
        val baseWidth get() = widthMotion.value.roundToInt()

        fun refreshFontWidth() {
            if (measuredFace !== typeface) measureLabel(false)
        }

        private fun measureLabel(animate: Boolean) {
            measuredFace = typeface
            val textWidth = ceil(paint.measureText(text.toString()).toDouble())
            // Interpolate the full logical expansion before snapping the resulting geometry.
            widthMotion.move(textWidth + dp(24) + if (isPressed) 10.0 * density else 0.0, animate)
        }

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
            DesktopTypography.bind(this, weight = if (active) 500 else 400)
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
            corners.move(if (active || isPressed) 20.0 else 2.0, animateNow)
            measureLabel(animateNow)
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
