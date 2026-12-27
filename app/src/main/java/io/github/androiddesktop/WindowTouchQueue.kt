package io.github.androiddesktop

import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent

internal data class WindowTouch(
    val displayId: Int,
    val action: Int,
    val x: Int,
    val y: Int,
    val downTimeMs: Long,
    val eventTimeMs: Long,
    val keepFocus: Boolean,
    val localSurface: Boolean,
)

/** Only the input lane calls the service. A suspended display keeps its own pending gesture. */
internal class WindowTouchQueue(
    private val coreClient: PrivilegedCoreClient,
    private val targetPackage: String,
    private val debugLogging: Boolean,
    private val onTargetEnded: (Int) -> Unit,
) {
    private val touchQueueLock = Any()
    private val touchQueue = ArrayDeque<WindowTouch>()
    private var touchDrainScheduled = false
    private var waitForAttachment = false
    private var waitingGesture = false
    private var eventOffset = 0L
    private var targetEnded = false

    fun clear() = synchronized(touchQueueLock) {
        touchQueue.clear()
        waitForAttachment = false
        waitingGesture = false
    }

    fun hasPendingGesture() = synchronized(touchQueueLock) { touchQueue.isNotEmpty() }

    fun enqueue(input: WindowTouch, waiting: Boolean) {
        synchronized(touchQueueLock) {
            if (waiting) {
                waitForAttachment = true
                if (input.action == MotionEvent.ACTION_DOWN) waitingGesture = true
            }
            // Keep the opening motion while waking. A single coalesced MOVE at
            // the lift position may cross touch slop without ever scrolling.
            if (input.action == MotionEvent.ACTION_MOVE && touchQueue.lastOrNull()?.action == MotionEvent.ACTION_MOVE &&
                touchQueue.size >= 4
            ) {
                touchQueue.removeLast()
            }
            touchQueue.addLast(input)
        }
        // A waking direct display must get its real surface first. Sending DOWN
        // earlier would attach the hidden automation sink and block the rebind.
        if (!waiting) drainTouches(input.displayId)
    }

    fun drainTouches(displayId: Int) {
        synchronized(touchQueueLock) {
            waitForAttachment = false
            if (touchDrainScheduled || touchQueue.isEmpty()) return
            touchDrainScheduled = true
        }
        CoreIoDispatcher.executeInput(displayId) {
            while (true) {
                val next = synchronized(touchQueueLock) {
                    if (waitForAttachment || touchQueue.isEmpty()) {
                        touchDrainScheduled = false
                        null
                    } else {
                        val first = touchQueue.first()
                        if (first.action == MotionEvent.ACTION_DOWN) {
                            // The app did not see the gesture while it was suspended.
                            // Restore relative sample times, not the age of the backlog.
                            eventOffset = if (waitingGesture) {
                                (SystemClock.uptimeMillis() - touchQueue.last().eventTimeMs).coerceAtLeast(0L)
                            } else 0L
                            waitingGesture = false
                        }
                        touchQueue.removeFirst()
                    }
                } ?: break
                sendTouch(next)
            }
        }
    }

    private fun sendTouch(input: WindowTouch) {
        if (input.action == MotionEvent.ACTION_DOWN) targetEnded = false
        if (targetEnded) return
        val started = SystemClock.elapsedRealtimeNanos()
        val result = coreClient.touch(
            input.displayId,
            input.action,
            input.x,
            input.y,
            input.downTimeMs + eventOffset,
            if (eventOffset == 0L) input.eventTimeMs
            else minOf(SystemClock.uptimeMillis(), input.eventTimeMs + eventOffset),
            input.keepFocus,
            input.localSurface,
        )
        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
        if (result.response == "ERR task-ended") {
            targetEnded = true
            clear()
            onTargetEnded(input.displayId)
            return
        }
        if (!result.success) {
            Log.w(
                "AndroiddesktopEmbed",
                "touch failed display=${input.displayId} action=${input.action}: ${result.response}",
            )
        }
        if ((debugLogging && input.action == MotionEvent.ACTION_DOWN) || elapsedMs >= 8.0) {
            Log.d(
                "AndroiddesktopPerf",
                "input display=${input.displayId} target=$targetPackage action=${input.action} " +
                    "eventMs=${input.eventTimeMs} roundTripMs=${"%.2f".format(elapsedMs)} " +
                    "queuedMs=$eventOffset keepFocus=${input.keepFocus}",
            )
        }
    }
}
