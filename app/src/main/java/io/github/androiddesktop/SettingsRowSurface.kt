package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import kotlin.math.roundToInt

/** Nyxuri ConnectedRect and StateLayer, revision 31d080c. */
internal class SettingsRowSurface(context: Context, private val ink: Int) {
    private val curves = SettingsCurves.load(context)
    private val density = context.resources.displayMetrics.density
    private val panel = GradientDrawable()
    private val state = GradientDrawable()
    private var base = Color.TRANSPARENT
    private var bordered = false
    // Qt Quick's software rectangle node draws cached corner pixmaps and
    // solid spans separately. Only the spans use QPainter's solid-fill alpha.
    private val spans = object : ColorDrawable() {
        private val paint = Paint()

        override fun draw(canvas: Canvas) {
            if (color == Color.TRANSPARENT) return
            val left = bounds.left.toFloat()
            val top = bounds.top.toFloat()
            val right = bounds.right.toFloat()
            val bottom = bounds.bottom.toFloat()
            val radius = minOf(this@SettingsRowSurface.state.cornerRadius, bounds.width() / 2f, bounds.height() / 2f)
            paint.color = color
            canvas.drawRect(left + radius, top, right - radius, bottom, paint)
            canvas.drawRect(left, top + radius, left + radius, bottom - radius, paint)
            canvas.drawRect(right - radius, top + radius, right, bottom - radius, paint)
        }
    }
    private val painter = SettingsCornerPainter(context.assets)
    val drawable: LayerDrawable = object : LayerDrawable(arrayOf(panel, state, spans)) {
        override fun draw(canvas: Canvas) {
            val level = (opacityValue * 256).toInt()
            if (!bordered && alpha == 255 && Color.alpha(base) == 255 && Color.alpha(ink) == 255 &&
                painter.draw(canvas, bounds, top, bottom, this@SettingsRowSurface.state.cornerRadius,
                    base, ink, level)) return
            super.draw(canvas)
        }
    }
    private val radii = FloatArray(8)
    private var top = 0f
    private var bottom = 0f
    private var targetTop = 0f
    private var targetBottom = 0f
    private var opacityValue = 0f
    val stateAlpha get() = (opacityValue * 255).roundToInt()
    private var targetOpacity = 0f
    var corners: ValueAnimator? = null
        private set
    var effects: ValueAnimator? = null
        private set

    fun style(
        appearance: PanelAppearance,
        first: Boolean,
        last: Boolean,
        animate: Boolean,
        shortEdge: Int = minOf(drawable.bounds.width(), drawable.bounds.height()),
    ) {
        panel.setStroke(0, 0)
        Material3Tokens.stylePanel(panel, appearance)
        base = requireNotNull(panel.color).defaultColor
        bordered = appearance.borders
        val scale = appearance.roundness / 100f
        val inner = DesktopShape.RADIUS_DP * density * scale
        val outer = if (shortEdge > 64 * density) inner else shortEdge / 2f * scale
        targetTop = if (first) outer else inner
        targetBottom = if (last) outer else inner
        state.cornerRadius = maxOf(targetTop, targetBottom)
        corners?.cancel()
        if (!animate || top == targetTop && bottom == targetBottom) {
            setCorners(targetTop, targetBottom)
            return
        }
        val fromTop = top
        val fromBottom = bottom
        corners = curves.defaultSpatial.animate { progress ->
            setCorners(
                (fromTop + (targetTop - fromTop) * progress).toFloat(),
                (fromBottom + (targetBottom - fromBottom) * progress).toFloat(),
            )
        }
    }

    private fun setCorners(upper: Float, lower: Float) {
        top = upper.coerceAtLeast(0f)
        bottom = lower.coerceAtLeast(0f)
        radii.fill(top, 0, 4)
        radii.fill(bottom, 4, 8)
        panel.cornerRadii = radii
        updateColors()
    }

    fun interact(enabled: Boolean, pressed: Boolean, hovered: Boolean, focused: Boolean, animate: Boolean) {
        val next = when {
            !enabled -> 0f
            pressed -> 0.10f
            hovered -> 0.08f
            focused -> 0.10f
            else -> 0f
        }
        if (next == targetOpacity) return
        targetOpacity = next
        effects?.cancel()
        val from = opacityValue
        if (!animate) {
            setOpacity(next)
            return
        }
        effects = curves.fastEffects.animate { progress ->
            setOpacity((from + (next - from) * progress).toFloat())
        }
    }

    private fun setOpacity(value: Float) {
        opacityValue = value
        updateColors()
    }

    private fun updateColors() {
        // Qt 6.10 raster paint engine converts painter opacity to a 0..256 integer
        // before premultiplying the source and attenuating the destination.
        val level = (opacityValue * 256).toInt()
        if (level == 0 || bordered || Color.alpha(base) != 255 || Color.alpha(ink) != 255) {
            spans.color = Color.TRANSPARENT
            panel.setColor(base)
            state.setColor(ink)
            state.alpha = if (level == 0) 0 else stateAlpha
            return
        }
        if (maxOf(top, bottom) > state.cornerRadius + 1f) {
            // A group is shrinking. Keep the moving outline intact.
            spans.color = Color.TRANSPARENT
            panel.setColor(settingsComposite(base, ink, level, pixmap = false))
            state.alpha = 0
            return
        }
        val solid = settingsComposite(base, ink, level, pixmap = false)
        val corners = settingsComposite(base, ink, level, pixmap = true)
        spans.color = if (solid != corners) solid else Color.TRANSPARENT
        // Preserve the small inner corners of a group. When the state layer
        // covers the entire fill, avoid rasterizing the same rounded edge twice.
        val covers = top >= state.cornerRadius && bottom >= state.cornerRadius
        panel.setColor(if (covers) corners else base)
        state.setColor(corners)
        state.alpha = if (covers) 0 else 255
    }

    fun finish() {
        corners?.cancel()
        effects?.cancel()
        corners = null
        effects = null
        setCorners(targetTop, targetBottom)
        setOpacity(targetOpacity)
    }
}

internal fun settingsComposite(base: Int, ink: Int, level: Int, pixmap: Boolean): Int {
    // Solid spans scale source channels at 8.8 precision before rounding destination coverage.
    val alpha = if (pixmap) level * 255 / 256 else (level * 255 + 127) / 256
    val source = if (pixmap) alpha else level
    val denominator = if (pixmap) 255 else 256
    fun channel(src: Int, dst: Int): Int =
        (src * source + 127) / denominator + (dst * (255 - alpha) + 127) / 255
    return Color.rgb(
        channel(Color.red(ink), Color.red(base)),
        channel(Color.green(ink), Color.green(base)),
        channel(Color.blue(ink), Color.blue(base)),
    )
}
