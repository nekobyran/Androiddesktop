package io.github.androiddesktop

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded shared dispatcher for privileged-core socket I/O.
 * Avoids creating one Java Thread for every tap/session request.
 */
object CoreIoDispatcher {
    private val sequence = AtomicInteger(1)
    private val executor: ExecutorService = Executors.newFixedThreadPool(
        2,
        ThreadFactory { runnable ->
            Thread(runnable, "Androiddesktop-core-io-${sequence.getAndIncrement()}").apply {
                priority = Thread.NORM_PRIORITY
                isDaemon = true
            }
        },
    )
    private val displayExecutor: ExecutorService = Executors.newSingleThreadExecutor(
        ThreadFactory { runnable ->
            Thread(runnable, "Androiddesktop-core-display").apply {
                priority = Thread.NORM_PRIORITY
                isDaemon = true
            }
        },
    )
    internal val windowStartWorkers = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 5)
    private val windowStartExecutor: ExecutorService = Executors.newFixedThreadPool(
        windowStartWorkers,
        ThreadFactory { runnable ->
            Thread(runnable, "Androiddesktop-core-window-${sequence.getAndIncrement()}").apply {
                priority = Thread.NORM_PRIORITY
                isDaemon = true
            }
        },
    )
    // Independent four-finger streams use the same lanes as their socket writers.
    internal const val INPUT_LANE_COUNT = 4
    internal fun inputLane(displayId: Int) = displayId and (INPUT_LANE_COUNT - 1)

    private val inputLanes = Array(INPUT_LANE_COUNT) { lane ->
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "Androiddesktop-core-input-$lane").apply {
                priority = Thread.NORM_PRIORITY + 1
                isDaemon = true
            }
        }
    }

    fun execute(block: () -> Unit) {
        executor.execute(block)
    }

    fun executeDisplay(block: () -> Unit) {
        displayExecutor.execute(block)
    }

    /**
     * Starts one window on its own worker. Session creation includes core authentication and
     * VirtualDisplay setup, so it must not wait behind another window's resize or release.
     */
    fun executeWindowStart(urgent: Boolean = false, block: () -> Unit) {
        if (urgent) WindowFrameLimitDispatcher.execute(true, block)
        else windowStartExecutor.execute(block)
    }

    fun continueInputAfter(displayId: Int, delayMs: Long, block: () -> Unit) {
        inputLanes[inputLane(displayId)].schedule(Runnable(block), delayMs, TimeUnit.MILLISECONDS)
    }

    fun executeInput(displayId: Int, block: () -> Unit) {
        inputLanes[inputLane(displayId)].execute(block)
    }
}
