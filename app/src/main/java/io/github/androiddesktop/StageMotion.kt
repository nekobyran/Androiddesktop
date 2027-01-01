package io.github.androiddesktop

import android.graphics.Rect
import android.view.Choreographer
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.exp

/** StageMotion v2.3.0, businiaoyo, MITNC-1.0. Preserve velocity on every retarget. */
internal class StageMotion(private val view: View) : Choreographer.FrameCallback {
    private class Axis {
        var value = 0.0
        var target = 0.0
        var velocity = 0.0
        fun snap() {
            value = target
            velocity = 0.0
        }

        fun advance(dt: Double, decay: Double): Boolean {
            if (value == target && velocity == 0.0) return false
            val error = value - target
            val temp = (velocity + 26 * error) * dt
            value = target + (error + temp) * decay
            velocity = (velocity - 26 * temp) * decay
            if (abs(value - target) < 0.2 && abs(velocity) < 3) {
                snap()
                return false
            }
            return true
        }
    }

    private val axes = Array(6) { Axis() }
    private val clock = Choreographer.getInstance()
    private var last = 0L
    private var running = false
    private var initialized = false
    private var bufferWidth = 1
    private var bufferHeight = 1

    init {
        view.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (initialized && (r - l != oldR - oldL || b - t != oldB - oldT)) draw()
        }
    }

    fun place(rect: Rect, tiltX: Float, tiltY: Float, animate: Boolean, interactive: Boolean) {
        val x = rect.left.toDouble()
        val y = rect.top.toDouble()
        val w = rect.width().toDouble()
        val h = rect.height().toDouble()
        axes[0].target = x
        axes[1].target = y
        axes[2].target = w
        axes[3].target = h
        axes[4].target = tiltX.toDouble()
        axes[5].target = tiltY.toDouble()
        if (!initialized) {
            initialized = true
            view.pivotX = 0f
            view.pivotY = 0f
            axes.forEach { it.snap() }
            commitSize()
            if (animate) {
                axes[0].value += w * 0.04
                axes[1].value += h * 0.04
                axes[2].value *= 0.92
                axes[3].value *= 0.92
            }
        }
        if (!animate) {
            stop()
            axes.forEach { it.snap() }
            if (!interactive) commitSize()
            draw()
        } else if (!running) {
            running = true
            last = 0L
            draw()
            clock.postFrameCallback(this)
        }
    }

    private fun commitSize() {
        val width = axes[2].target.toInt().coerceAtLeast(1)
        val height = axes[3].target.toInt().coerceAtLeast(1)
        if (bufferWidth == width && bufferHeight == height) return
        bufferWidth = width
        bufferHeight = height
        view.layoutParams = FrameLayout.LayoutParams(width, height)
    }

    override fun doFrame(frameTimeNanos: Long) {
        val dt = if (last == 0L) 0.0 else ((frameTimeNanos - last) / 1e9).coerceIn(0.0, 0.05)
        last = frameTimeNanos
        val decay = exp(-26 * dt)
        var moving = false
        for (axis in axes) moving = axis.advance(dt, decay) || moving
        running = moving
        if (moving) clock.postFrameCallback(this) else commitSize()
        draw()
    }

    private fun draw() {
        view.translationX = axes[0].value.toFloat()
        view.translationY = axes[1].value.toFloat()
        // A requested layout may still be one traversal ahead of the attached surface.
        val width = view.width.takeIf { it > 1 } ?: bufferWidth
        val height = view.height.takeIf { it > 1 } ?: bufferHeight
        view.scaleX = (axes[2].value / width).toFloat()
        view.scaleY = (axes[3].value / height).toFloat()
        view.rotationX = axes[4].value.toFloat()
        view.rotationY = axes[5].value.toFloat()
    }

    fun stop() {
        if (running) clock.removeFrameCallback(this)
        running = false
    }
}
