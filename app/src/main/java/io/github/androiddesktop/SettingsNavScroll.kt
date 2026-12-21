package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.widget.ScrollView
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Nyxuri VerticalFadeFlickable masks the content, never the underlying panel. */
internal class SettingsNavScroll(context: Context) : ScrollView(context) {
    private val mask = Paint().apply {
        isFilterBitmap = false
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private inner class Edge {
        private var pixels = IntArray(0)
        private lateinit var strip: Bitmap
        private val area = Rect()
        private var lastAmount = -1f
        private var lastHeight = -1
        var amount = 0f
        var target = 0f
        var animator: ValueAnimator? = null

        fun draw(canvas: Canvas, y: Int, reverse: Boolean) {
            if (amount == 0f) return
            val depth = height * 0.2f
            val size = ceil(depth).toInt()
            if (pixels.size != size) {
                pixels = IntArray(size)
                strip = Bitmap.createBitmap(1, size, Bitmap.Config.ARGB_8888)
            }
            if (lastHeight != height || lastAmount != amount) {
                // Qt quantizes the gradient stops and the intermediate mask to 8 bits.
                // MultiEffect then applies smoothstep to that mask.
                val stop = (amount * 255).roundToInt()
                for (i in pixels.indices) {
                    val maskAlpha = (stop * (1f - (i + 0.5f) / depth)).roundToInt().coerceIn(0, 255)
                    val a = maskAlpha / 255f
                    val opacity = a * a * (3f - 2f * a)
                    pixels[if (reverse) size - 1 - i else i] = (255 * opacity).roundToInt() shl 24
                }
                strip.setPixels(pixels, 0, 1, 0, 0, 1, size)
                lastHeight = height
                lastAmount = amount
            }
            area.set(0, y, width, y + size)
            canvas.drawBitmap(strip, null, area, mask)
        }

        fun update(visible: Boolean, immediate: Boolean) {
            val next = if (visible) 1f else 0f
            if (target == next && !immediate) return
            target = next
            animator?.cancel()
            animator = null
            val start = amount
            if (immediate || start == next || AppMotion.reducedMotion(context)) {
                amount = next
                invalidate()
            } else {
                animator = SettingsCurves.load(context).slowEffects.animate {
                    amount = (start + (next - start) * it).toFloat()
                    invalidate()
                }
            }
        }
    }

    private val upper = Edge()
    private val lower = Edge()
    var fadeEdges = false
        set(value) {
            if (field == value) return
            field = value
            updateEdges()
        }

    init {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    private fun updateEdges() {
        val above = fadeEdges && canScrollVertically(-1)
        val below = fadeEdges && canScrollVertically(1)
        val fits = !above && !below
        upper.update(above, fits)
        lower.update(below, fits)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        updateEdges()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        updateEdges()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (height <= 0 || upper.amount == 0f && lower.amount == 0f) {
            super.dispatchDraw(canvas)
            return
        }
        val y = scrollY.toFloat()
        val w = width.toFloat()
        val layer = canvas.saveLayer(0f, y, w, y + height, null)
        super.dispatchDraw(canvas)
        upper.draw(canvas, scrollY, false)
        lower.draw(canvas, scrollY + height - ceil(height * 0.2f).toInt(), true)
        canvas.restoreToCount(layer)
    }

    override fun onDetachedFromWindow() {
        upper.update(false, true)
        lower.update(false, true)
        super.onDetachedFromWindow()
    }
}
