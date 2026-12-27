package io.github.androiddesktop

import android.os.Handler
import android.util.Log

/** Per-display CPU measurement. There is no timer for each unfocused tile. */
internal class DirectIdleSampler(
    private val mainHandler: Handler,
    private val coreClient: PrivilegedCoreClient,
    private val targetPackage: String,
    private val targetUserId: Int,
    private val debugLogging: Boolean,
) {
    private var baseline: TaskCpuSample? = null
    val hasSample get() = baseline != null
    var retryDelayMs = WindowFreezeController.CAPTURE_RETRY_DELAY_MS

    fun reset() {
        baseline = null
        retryDelayMs = WindowFreezeController.CAPTURE_RETRY_DELAY_MS
    }

    fun check(
        displayId: Int,
        focused: Boolean,
        parked: Boolean,
        current: () -> Boolean,
        onBusy: (Boolean?) -> Unit,
    ) {
        fun sample(done: (TaskCpuSample?) -> Unit) {
            CoreIoDispatcher.execute {
                val measured = coreClient.taskCpuSample(displayId, targetPackage, targetUserId)
                mainHandler.post {
                    if (current()) done(measured) else onBusy(null)
                }
            }
        }
        fun compare(first: TaskCpuSample, last: TaskCpuSample?) {
            val busy = when {
                last == null -> true
                parked -> last.warrantsSleepSince(first)
                else -> last.busySince(first)
            }
            baseline = last
            if (debugLogging) {
                Log.i("AndroiddesktopRender", "idle check display=" + displayId + " busy=" + busy +
                    " cpuMs=" + last?.let { it.cpuMs - first.cpuMs })
            }
            onBusy(busy)
        }
        val previous = baseline.takeUnless { focused }
        sample { first ->
            when {
                first == null -> {
                    baseline = null
                    onBusy(true)
                }
                previous != null -> compare(previous, first)
                !focused -> {
                    // Wait off the PixelCopy queue. All eligible windows can
                    // measure the same interval without concurrent frame copies.
                    baseline = first
                    retryDelayMs = 1_250L
                    onBusy(null)
                }
                else -> mainHandler.postDelayed({
                    if (current()) sample { last -> compare(first, last) } else onBusy(null)
                }, 1250L)
            }
        }
    }
}
