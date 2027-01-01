// SPDX-License-Identifier: Apache-2.0
package eightbitlab.com.blurview

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/** Quarter perimeter in dp. The shader uses arc length rather than polar angle
 * so that the rim lighting also travels uniformly along straight sections. */
internal class GlassOutline(width: Int, height: Int, corner: Float, private val density: Float) {
    private val x = width / (2.0 * density)
    private val y = height / (2.0 * density)
    private val radius = minOf(x, y, if (corner > 0f) corner.toDouble() / density
        else 22.0 * maxOf(1.0, minOf(x / 170, y / 180)))

    private class Join(val angle: Double) {
        val drop = if (angle < 1e-4) 0.0 else 1.0 - cos(angle)
        val tangent = if (drop == 0.0) 0.0 else drop / tan(angle)
        val handle = if (drop == 0.0) 0.0 else 1.5 * drop * drop / Math.pow(sin(angle), 3.0)
        val inset = if (drop == 0.0) 0.0 else 3 * handle + tangent - sin(angle)
        fun pack() = floatArrayOf(handle.toFloat(), tangent.toFloat(), drop.toFloat(), inset.toFloat())
        fun run(t: Double) = 3 * handle * t * (2 - t) + tangent * t * t * t
    }

    private fun join(half: Double): Join {
        val limit = half / radius - 1
        var high = PI / 4
        var low = 0.0
        if (Join(high).inset <= limit) return Join(high)
        repeat(32) {
            val mid = (low + high) / 2
            if (Join(mid).inset <= limit) low = mid else high = mid
        }
        return Join(if (low < 1e-4) 0.0 else low)
    }

    private data class Knot(val x: Double, val y: Double, val arc: Double)

    private fun sample(top: Join, right: Join): List<Knot> {
        val knots = arrayListOf(Knot(x, 0.0, 0.0))
        fun append(px: Double, py: Double) {
            val last = knots.last()
            val step = hypot(px - last.x, py - last.y)
            if (step > 1e-6) knots.add(Knot(px, py, last.arc + step))
        }
        for (i in 0..64) {
            val t = i / 64.0
            append(x - radius * right.drop * t * t * t,
                y + radius * (right.run(t) - right.inset - 1))
        }
        for (i in 1..64) {
            val angle = right.angle + (PI / 2 - right.angle - top.angle) * i / 64
            append(x + radius * (cos(angle) - 1), y + radius * (sin(angle) - 1))
        }
        for (i in 63 downTo 0) {
            val t = i / 64.0
            append(x + radius * (top.run(t) - top.inset - 1), y - radius * top.drop * t * t * t)
        }
        append(0.0, y)
        return knots
    }

    private fun simplify(path: List<Knot>): List<Knot> {
        val keep = sortedSetOf(0, path.lastIndex)
        data class Cut(val left: Int, val right: Int, val index: Int, val error: Double)
        val pending = java.util.PriorityQueue(compareByDescending<Cut> { it.error }.thenBy { it.left })
        fun measure(left: Int, right: Int) {
            val a = path[left]
            val b = path[right]
            var worst = 0.1
            var at = -1
            for (i in left + 1 until right) {
                val p = path[i]
                val t = (p.arc - a.arc) / (b.arc - a.arc)
                val deviation = hypot(p.x - a.x - t * (b.x - a.x), p.y - a.y - t * (b.y - a.y))
                if (deviation > worst) {
                    at = i
                    worst = deviation
                }
            }
            if (at >= 0) pending.add(Cut(left, right, at, worst))
        }
        measure(0, path.lastIndex)
        while (pending.isNotEmpty() && keep.size < 33) {
            val cut = pending.remove()
            keep.add(cut.index)
            measure(cut.left, cut.index)
            measure(cut.index, cut.right)
        }
        return keep.map { path[it] }
    }

    fun uniforms(): Map<String, FloatArray> {
        val top = join(x)
        val right = join(y)
        val points = simplify(sample(top, right))
        val length = points.last().arc
        val steps = points.lastIndex
        val buffer = FloatArray(steps * 16)
        for (i in 0 until steps * 4) {
            val quadrant = i / steps
            val reverse = quadrant % 2 != 0
            val p = points[if (reverse) steps - i % steps else i % steps]
            val fraction = p.arc / length
            buffer[4 * i] = (if (quadrant in 1..2) -p.x else p.x).toFloat()
            buffer[4 * i + 1] = (if (quadrant >= 2) -p.y else p.y).toFloat()
            buffer[4 * i + 2] = ((quadrant + if (reverse) 1 - fraction else fraction) / 4).toFloat()
            buffer[4 * i + 3] = (1.0 / length).toFloat()
        }
        return mapOf(
            "contourPoints" to buffer,
            "contourInfo" to floatArrayOf(steps * 4f, (radius * density).toFloat(), 0f, 0f),
            "cornerVertical" to right.pack(),
            "cornerHorizontal" to top.pack(),
        )
    }
}
