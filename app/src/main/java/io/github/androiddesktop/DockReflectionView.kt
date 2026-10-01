package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.graphics.ColorUtils

/**
 * Mirrored, faded copy of a Dock icon drawn next to it on the shelf.
 *
 * The source drawable is rendered at its full icon size, mirrored across the edge shared with the
 * icon, clipped to the reserved length and masked by a ramp that starts at the shared edge. Both
 * the mirror axis and the fade direction follow the Dock direction, so a bottom Dock reflects
 * downward while a left Dock reflects to the right.
 *
 * Nothing is allocated while drawing: the mask shader is rebuilt only when the bound drawable, the
 * icon size, the fade strength or the view size changes.
 */
class DockReflectionView(context: Context) : View(context) {

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var source: Drawable? = null
    private var iconSizePx = 0f
    private var strength = 0f
    private var mirrorAlongY = true
    private var fadeFromStart = true

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
    }

    /**
     * @param drawable icon artwork to mirror; the reflection is skipped when it has no constant state
     * @param iconSizePx full icon edge in pixels, used to keep the mirrored copy at its real size
     * @param strength peak alpha of the ramp at the edge shared with the icon
     * @param mirrorAlongY true for top/bottom Docks, false for left/right Docks
     * @param fadeFromStart true when the shared edge is at the view's start (bottom and left Docks)
     */
    fun bind(
        drawable: Drawable?,
        iconSizePx: Int,
        strength: Float,
        mirrorAlongY: Boolean,
        fadeFromStart: Boolean,
    ) {
        this.iconSizePx = iconSizePx.toFloat()
        this.strength = strength.coerceIn(0f, 1f)
        this.mirrorAlongY = mirrorAlongY
        this.fadeFromStart = fadeFromStart
        this.source = drawable?.constantState?.newDrawable(resources)?.mutate()
        rebuildMask()
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        rebuildMask()
    }

    private fun rebuildMask() {
        val start = if (mirrorAlongY) height.toFloat() else width.toFloat()
        maskPaint.shader = if (start > 0f && strength > 0f) {
            val peak = ColorUtils.setAlphaComponent(Color.WHITE, (255 * strength).toInt().coerceIn(0, 255))
            val mid = ColorUtils.setAlphaComponent(Color.WHITE, (255 * strength * 0.34f).toInt().coerceIn(0, 255))
            val colors = intArrayOf(peak, mid, Color.TRANSPARENT)
            val positions = floatArrayOf(0f, 0.46f, 1f)
            if (mirrorAlongY) {
                if (fadeFromStart) {
                    LinearGradient(0f, 0f, 0f, start, colors, positions, Shader.TileMode.CLAMP)
                } else {
                    LinearGradient(0f, start, 0f, 0f, colors, positions, Shader.TileMode.CLAMP)
                }
            } else {
                if (fadeFromStart) {
                    LinearGradient(0f, 0f, start, 0f, colors, positions, Shader.TileMode.CLAMP)
                } else {
                    LinearGradient(start, 0f, 0f, 0f, colors, positions, Shader.TileMode.CLAMP)
                }
            }
        } else {
            null
        }
    }

    override fun onDraw(canvas: Canvas) {
        val drawable = source ?: return
        if (width <= 0 || height <= 0 || iconSizePx <= 0f || strength <= 0f) return
        val right = width.toFloat()
        val bottom = height.toFloat()
        val pivot = if (fadeFromStart) iconSizePx * 0.5f else if (mirrorAlongY) bottom * 0.5f else right * 0.5f
        val checkpoint = canvas.save()
        canvas.clipRect(0f, 0f, right, bottom)
        val layer = canvas.saveLayer(0f, 0f, right, bottom, null)
        if (mirrorAlongY) {
            canvas.scale(1f, -1f, 0f, pivot)
        } else {
            canvas.scale(-1f, 1f, pivot, 0f)
        }
        val edge = iconSizePx.toInt()
        drawable.setBounds(0, 0, edge, edge)
        drawable.draw(canvas)
        canvas.restoreToCount(layer)
        canvas.drawRect(0f, 0f, right, bottom, maskPaint)
        canvas.restoreToCount(checkpoint)
    }
}
