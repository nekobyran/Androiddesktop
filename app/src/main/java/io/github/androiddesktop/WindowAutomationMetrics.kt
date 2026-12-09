package io.github.androiddesktop

import org.json.JSONObject
import java.util.ArrayDeque
import kotlin.math.round

/**
 * 电脑操作耗时的真实样本统计（最近 128 次/操作）。
 *
 * 只记录调用方上报的毫秒耗时，不依赖 Android，可在任意线程安全调用。
 * 百分位用排序后的最近窗口按最近秩（nearest-rank）计算，输出精度 0.01ms。
 */
object WindowAutomationMetrics {
    const val WINDOW = 128

    /** 已知操作名，即使没有样本也会出现在 snapshot 中且 count=0。 */
    private val KNOWN_OPERATIONS = listOf("observe", "text", "key", "tap", "swipe", "browser", "screenshot", "computer_action")

    private val samples = LinkedHashMap<String, ArrayDeque<Double>>()

    @Synchronized
    fun record(operation: String, elapsedMs: Double) {
        val key = operation.trim().lowercase()
        if (key.isEmpty() || elapsedMs.isNaN() || elapsedMs < 0) return
        val window = samples.getOrPut(key) { ArrayDeque() }
        window.addLast(elapsedMs)
        while (window.size > WINDOW) window.removeFirst()
    }

    @Synchronized
    fun reset() {
        samples.clear()
    }

    @Synchronized
    fun snapshot(): JSONObject {
        val all = ArrayList<Double>()
        val operations = JSONObject()
        val ordered = LinkedHashSet<String>(KNOWN_OPERATIONS)
        ordered.addAll(samples.keys)
        for (name in ordered) {
            val values = samples[name]?.toList().orEmpty()
            all.addAll(values)
            operations.put(name, stats(values))
        }
        return JSONObject()
            .put("window", WINDOW)
            .put("operations", operations)
            .put("overall", stats(all))
    }

    private fun stats(values: List<Double>): JSONObject {
        if (values.isEmpty()) {
            return JSONObject()
                .put("count", 0)
                .put("p50", 0.0)
                .put("p95", 0.0)
                .put("max", 0.0)
                .put("last", 0.0)
        }
        val sorted = values.sorted()
        return JSONObject()
            .put("count", values.size)
            .put("p50", percentile(sorted, 50.0))
            .put("p95", percentile(sorted, 95.0))
            .put("max", round2(sorted.last()))
            .put("last", round2(values.last()))
    }

    private fun percentile(sorted: List<Double>, percent: Double): Double {
        val rank = Math.ceil(percent / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
        return round2(sorted[rank - 1])
    }

    private fun round2(value: Double): Double = round(value * 100.0) / 100.0
}
