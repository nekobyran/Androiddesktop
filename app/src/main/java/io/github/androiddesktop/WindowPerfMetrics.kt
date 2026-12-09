package io.github.androiddesktop

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Rolling latency samples for the embedded window resize and preview paths.
 *
 * Every recorder is safe from any thread: resize timings come from the display dispatcher and
 * the main thread, preview captures from PixelCopy callbacks. Each metric keeps the last 64
 * samples and [snapshot] exposes p50/p95/max/count as compact JSON for host logs and adb tooling.
 */
object WindowPerfMetrics {
    private const val CAPACITY = 64
    private val lock = Any()
    private val resizeRequest = ArrayDeque<Double>()
    private val resizeCore = ArrayDeque<Double>()
    private val resizeVisual = ArrayDeque<Double>()
    private val resizeSnapshot = ArrayDeque<Double>()
    private val previewCapture = ArrayDeque<Double>()

    /** Time from the size-change request until the core resize call is dispatched. */
    @JvmStatic
    fun recordResizeRequestMs(ms: Double) = add(resizeRequest, ms)

    /** Core round trip of one resize request. */
    @JvmStatic
    fun recordResizeCoreMs(ms: Double) = add(resizeCore, ms)

    /** Time from the size-change request until the next layout of the accepted size. */
    @JvmStatic
    fun recordResizeVisualMs(ms: Double) = add(resizeVisual, ms)

    /** Time from the size-change request until the cached-frame overlay is drawn (perceived). */
    @JvmStatic
    fun recordResizeSnapshotMs(ms: Double) = add(resizeSnapshot, ms)

    /** Time from a preview capture call until its callback delivers a frame. */
    @JvmStatic
    fun recordPreviewCaptureMs(ms: Double) = add(previewCapture, ms)

    /** `{"resizeRequestMs":{"count":n,"p50":ms,"p95":ms,"max":ms}, ...}` */
    @JvmStatic
    fun snapshot(): String = synchronized(lock) {
        listOf(
            "resizeRequestMs" to resizeRequest,
            "resizeCoreMs" to resizeCore,
            "resizeVisualMs" to resizeVisual,
            "resizeSnapshotMs" to resizeSnapshot,
            "previewCaptureMs" to previewCapture,
        ).joinToString(prefix = "{", postfix = "}") { (name, samples) ->
            "\"$name\":${metricJson(samples)}"
        }
    }

    @JvmStatic
    fun reset() = synchronized(lock) {
        resizeRequest.clear()
        resizeCore.clear()
        resizeVisual.clear()
        resizeSnapshot.clear()
        previewCapture.clear()
    }

    private fun add(samples: ArrayDeque<Double>, ms: Double) {
        if (ms.isNaN() || ms < 0.0) return
        synchronized(lock) {
            if (samples.size >= CAPACITY) samples.removeFirst()
            samples.addLast(ms)
        }
    }

    private fun metricJson(samples: ArrayDeque<Double>): String {
        if (samples.isEmpty()) return "{\"count\":0,\"p50\":0,\"p95\":0,\"max\":0}"
        val sorted = samples.sorted()
        fun at(percentile: Double): Double {
            val index = ((sorted.size - 1) * percentile).roundToInt().coerceIn(0, sorted.size - 1)
            return sorted[index]
        }
        return "{\"count\":${sorted.size},\"p50\":${format(at(0.5))}," +
            "\"p95\":${format(at(0.95))},\"max\":${format(sorted.last())}}"
    }

    private fun format(value: Double): String = String.format(Locale.US, "%.2f", value)
}
