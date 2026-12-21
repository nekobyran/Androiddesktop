package io.github.androiddesktop

import kotlin.math.abs
import kotlin.math.sqrt

/** Unit endpoints are fixed. Handles may extend outside the plot if the curve stays inside. */
data class WallpaperBezier(
    val x1: Double = 0.43, val y1: Double = 1.19,
    val x2: Double = 1.0, val y2: Double = 0.4,
) {
    private fun component(a: Double, b: Double, t: Double): Double {
        val u = 1 - t
        return t * (3 * u * (u * a + t * b) + t * t)
    }

    private fun validAxis(first: Double, second: Double, horizontal: Boolean): Boolean {
        val a = 1 + 3 * (first - second)
        val b = 2 * (second - 2 * first)
        if (!a.isFinite() || !b.isFinite()) return false
        if (horizontal) {
            if (first < -EPS || second > 1 + EPS) return false
            if (a > 0) {
                val t = -b / (2 * a)
                if (t in EPS..1-EPS && (a * t + b) * t + first < -EPS) return false
            }
        }
        fun inside(t: Double) = t !in EPS..1-EPS ||
            component(first, second, t) in -EPS..1+EPS
        if (abs(a) < 1e-6) return abs(b) < 1e-6 || inside(-first / b)
        val discriminant = b * b - 4 * a * first
        if (!discriminant.isFinite()) return false
        if (discriminant < -EPS) return true
        val d = sqrt(maxOf(0.0, discriminant))
        return inside((-b + d) / (2 * a)) && inside((-b - d) / (2 * a))
    }

    fun valid() = validAxis(x1, x2, true) && validAxis(y1, y2, false)
    internal fun pointX(t: Double) = component(x1, x2, t)
    internal fun pointY(t: Double) = component(y1, y2, t)

    internal fun moveHandle(index: Int, x: Double, y: Double): WallpaperBezier {
        fun limit(a: Double, b: Double, target: Double, horizontal: Boolean): Double {
            fun accepts(v: Double) = if (index == 0) validAxis(v, b, horizontal) else validAxis(a, v, horizontal)
            var low = if (index == 0) a else b
            if (!target.isFinite()) return low
            if (accepts(target)) return target
            var high = target
            repeat(24) {
                val trial = (low + high) / 2
                if (accepts(trial)) low = trial else high = trial
            }
            return low
        }
        val nextX = limit(x1, x2, x, true)
        val nextY = limit(y1, y2, y, false)
        return if (index == 0) copy(x1 = nextX, y1 = nextY) else copy(x2 = nextX, y2 = nextY)
    }
    fun flipped() = WallpaperBezier(1-x2, 1-y2, 1-x1, 1-y1)
    fun values() = listOf(x1, y1, x2, y2)
    fun encode() = values().joinToString(",")
    fun caption() = values().joinToString(", ") {
        java.math.BigDecimal.valueOf(it).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

    fun valueAt(x: Double): Double {
        if (x <= 0 || x >= 1) return x
        val t = parameter(x)
        val u = 1 - t
        return (3 * (u*u) * t * y1 + 3 * u * (t*t) * y2 + t*t*t).coerceIn(0.0, 1.0)
    }

    // Qt 6.10.2 QEasingCurve BezierSpline uses Cardano with approximate roots.
    // Keep its numerical conventions for edited curves, not just the default preset.
    private fun parameter(x: Double): Double {
        val cubic = 1 + 3*x1 - 3*x2
        val square = 3*x2 - 6*x1
        val linear = 3*x1
        if (abs(cubic) < .001) {
            if (abs(square) < .001) return x / linear
            val root = sqrt(maxOf(0.0, linear*linear + 4*square*x))
            return (root-linear) / (2*square)
        }
        val a = square / cubic
        val b = linear / cubic
        val c = -x / cubic
        if (abs(c) < 1e-6) return 0.0
        val shift = a / 3
        val p = b - a*shift
        val half = -(2*(a*a*a)/27 - a*b/3 + c) / 2
        val discriminant = half*half + p*p*p/27
        if (discriminant >= 0) {
            val d = sqrt(discriminant)
            val first = cubeRoot(half+d)
            val solution = first + cubeRoot(half-d) - shift
            return if (solution in -0.01..1.01) solution else -first - shift
        }
        // Three real roots. Evaluate the two symmetric branches with the same fit.
        val r = sqrt(-p)
        val span = sqrt(4.0/3) * r
        val z = (half * (-3 * sqrt(3.0) / (r*p))).coerceIn(-1.0, 1.0)
        val left = sqrt(1-z)
        val right = sqrt(1+z)
        val middle = span * (0.401644 * (left-right) + 0.0686804*z) - shift
        if (middle in -0.01..1.01) return middle
        val base = .463614 + .00218245*z*z
        val upper = span * (base + .402421*right - .0347815*z) - shift
        return if (upper in -0.01..1.01) upper else -span * (base + .402421*left + .0347815*z) - shift
    }

    private fun cubeRoot(value: Double): Double {
        val magnitude = abs(value)
        val exponentSeed = ((magnitude.toRawBits() ushr 32) / 3 + 715094163L) shl 32
        val estimate = Double.fromBits(exponentSeed)
        val cube = estimate * estimate * estimate
        val denominator = 2 * cube + magnitude
        val result = if (denominator == 0.0) estimate else {
            estimate * (cube + magnitude + magnitude) / denominator
        }
        return if (value < 0) -result else result
    }

    companion object {
        private const val EPS = 0.0001
        val Default = WallpaperBezier()
        fun parse(text: String?): WallpaperBezier? {
            val coordinates = text?.trim()?.removePrefix("cubic-bezier(")?.removeSuffix(")")
                ?.removeSurrounding("[", "]")?.split(Regex("[,，\\s]+")) ?: return null
            val p = coordinates.map { it.toDoubleOrNull() ?: return null }
            if (p.size != 4 && !(p.size == 6 && p[4] == 1.0 && p[5] == 1.0)) return null
            return WallpaperBezier(p[0], p[1], p[2], p[3]).takeIf { it.valid() }
        }
    }
}
