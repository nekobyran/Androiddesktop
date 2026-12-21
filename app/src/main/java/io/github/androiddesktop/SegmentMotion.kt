package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Color
import kotlin.math.roundToInt

// Each Qt Behavior only reacts to changes of its own target. A release can
// collapse a button while its corners continue the original selection motion.
internal class SegmentMotion<T>(
    private val curve: SettingsCurve,
    initial: T,
    private val interpolate: (T, T, Double) -> T,
    private val apply: (T) -> Unit,
) {
    private var target: T? = null
    var value = initial
        private set
    var animator: ValueAnimator? = null
        private set

    fun move(next: T, animate: Boolean) {
        if (animate && target == next) return
        animator?.cancel()
        animator = null
        target = next
        val start = value
        if (!animate || start == next) {
            value = next
            apply(next)
        } else {
            animator = curve.animate { progress ->
                value = interpolate(start, next, progress)
                apply(value)
            }
        }
    }

    fun finish() {
        animator?.end()
        animator = null
    }
}

internal fun segmentNumber(from: Double, to: Double, t: Double) = from + (to - from) * t

// Qt.rgba rounds mixed state colors. QtGui's QColor animator instead
// truncates each interpolated channel toward zero.
internal fun segmentColor(from: Int, to: Int, t: Double): Int = channels(from, to, t) { it.toInt() }

internal fun segmentMix(from: Int, to: Int, t: Double): Int = channels(from, to, t) { it.roundToInt() }

private fun channels(from: Int, to: Int, t: Double, quantize: (Double) -> Int): Int {
    fun channel(shift: Int): Int {
        val a = (from ushr shift) and 255
        val b = (to ushr shift) and 255
        return quantize(a + (b - a) * t)
    }
    return Color.argb(channel(24), channel(16), channel(8), channel(0))
}
