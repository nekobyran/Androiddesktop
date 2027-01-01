package io.github.androiddesktop

import kotlin.math.abs

internal data class FolderSpan(val width: Int = 1, val height: Int = 1) {
    val area get() = width * height
    val large get() = area > 1
    fun fit(columns: Int, rows: Int) = FolderSpan(width.coerceIn(1, columns), height.coerceIn(1, rows))
}

/** Reserve the complete folder rectangle before assigning displaced icons to the nearest free cell. */
internal class FolderPacking(private val columns: Int, private val rows: Int) {
    private val occupied = BooleanArray(columns * rows)

    fun place(col: Int, row: Int, span: FolderSpan): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        var cost = Int.MAX_VALUE
        search@ for (y in 0..rows - span.height) {
            for (x in 0..columns - span.width) {
                val distance = abs(x - col) + abs(y - row)
                if (distance >= cost) continue
                if ((y until y + span.height).any { r ->
                        (x until x + span.width).any { c -> occupied[r * columns + c] }
                    }) continue
                best = x to y
                cost = distance
                if (cost == 0) break@search
            }
        }
        val (x, y) = best ?: return null
        for (r in y until y + span.height) occupied.fill(true, r * columns + x, r * columns + x + span.width)
        return x to y
    }
}

internal class MobileBlurTransition(private val applyRadius: (Float) -> Unit) {
    private var animation: android.animation.ValueAnimator? = null
    private var radius = 0f

    fun animate(context: android.content.Context, target: Float, time: Long) {
        animation?.cancel()
        if (target == radius) return
        if (time == 0L || AppMotion.reducedMotion(context)) {
            radius = target
            applyRadius(radius)
            return
        }
        animation = android.animation.ValueAnimator.ofFloat(radius, target).apply {
            duration = time
            interpolator = MotionTokens.EaseOut
            addUpdateListener {
                radius = it.animatedValue as Float
                applyRadius(radius)
            }
            start()
        }
    }
}
