package io.github.androiddesktop

import kotlin.math.abs
import kotlin.math.roundToInt

internal class EmbeddedDisplayResolution {
    private var fixed: IntArray? = null
    private var restoringWindow = false
    val locked get() = fixed != null

    private var orientation: WindowAppOrientation? = null
    val legacyLayout get() = orientation == null && !locked
    val fixedBuffer get() = locked || orientation == WindowAppOrientation.Portrait ||
        orientation == WindowAppOrientation.Landscape

    fun adapt(enabled: Boolean, freeform: Boolean, declared: WindowAppOrientation): Boolean {
        val next = when {
            enabled -> declared
            !freeform && declared == WindowAppOrientation.Landscape -> declared
            else -> WindowAppOrientation.Auto
        }
        if (orientation == next) return false
        orientation = next
        if (locked) return false
        restoringWindow = true
        return true
    }

    fun set(width: Int, height: Int): Boolean {
        val next = when {
            width == 0 && height == 0 -> null
            width > 0 && height > 0 -> intArrayOf(
                width.coerceIn(MIN_EDGE, MAX_EDGE),
                height.coerceIn(MIN_EDGE, MAX_EDGE),
            )
            else -> return false
        }
        if (fixed.contentEquals(next)) return false
        fixed = next
        restoringWindow = next == null
        return true
    }

    fun requestedSize(width: Int, height: Int, compact: Boolean, portrait: Boolean): IntArray {
        fixed?.let { return it }
        if (!compact) return oriented(width, height)
        val scale = minOf(COMPACT_LOGICAL_HEIGHT.toFloat() / height, MAX_EDGE.toFloat() / width)
        val w = (width * scale).roundToInt()
        val h = (height * scale).roundToInt()
        return if (portrait && legacyLayout) intArrayOf(h, w) else oriented(w, h)
    }

    private fun oriented(width: Int, height: Int): IntArray {
        val portrait = when (orientation) {
            WindowAppOrientation.Portrait -> true
            WindowAppOrientation.Landscape -> false
            else -> return intArrayOf(width, height)
        }
        val short = minOf(width, height)
        val long = maxOf(width, height)
        if (short == long && short > 0) {
            val edge = short.coerceIn(MIN_EDGE, MAX_EDGE - 2) and -2
            return if (portrait) intArrayOf(edge, edge + 2) else intArrayOf(edge + 2, edge)
        }
        return if (portrait) intArrayOf(short, long) else intArrayOf(long, short)
    }

    fun target(width: Int, height: Int): IntArray = fixed ?: oriented(
        width.coerceIn(MIN_EDGE, MAX_EDGE) and -2,
        height.coerceIn(MIN_EDGE, MAX_EDGE) and -2,
    )

    fun plan(info: PrivilegedCoreClient.TrustedDisplayInfo, width: Int, height: Int): IntArray =
        if (fixedBuffer) target(width, height) else DesktopCoreNative.resizePlan(
            info.width,
            info.height,
            width,
            height,
            MIN_EDGE,
            MAX_EDGE,
            evenOnly = true,
        )

    fun requiresResize(info: PrivilegedCoreClient.TrustedDisplayInfo, width: Int, height: Int): Boolean {
        if (width == info.width && height == info.height) {
            restoringWindow = false
            return false
        }
        if (locked || restoringWindow) return true
        if (fixedBuffer && width.compareTo(height) != info.width.compareTo(info.height)) return true
        val widthDelta = abs(width - info.width).toFloat() / info.width
        val heightDelta = abs(height - info.height).toFloat() / info.height
        return maxOf(widthDelta, heightDelta) >= DISPLAY_RESIZE_RATIO_THRESHOLD
    }

    companion object {
        private const val COMPACT_LOGICAL_HEIGHT = 360
        private const val MIN_EDGE = 160
        const val MAX_EDGE = 4096
        private const val DISPLAY_RESIZE_RATIO_THRESHOLD = 0.06f
    }
}
