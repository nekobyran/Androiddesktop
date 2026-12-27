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
    val waking: Boolean = false,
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
    private var firstMove: WindowTouch? = null
    private var followingMove: WindowTouch? = null
    private var yieldMs = 0L
    private var eventOffset = 0L
    private var targetEnded = false

    fun clear() = synchronized(touchQueueLock) {
        touchQueue.clear()
        waitForAttachment = false
    }

    fun hasPendingGesture() = synchronized(touchQueueLock) { touchQueue.isNotEmpty() }

    fun enqueue(input: WindowTouch, waiting: Boolean) {
        synchronized(touchQueueLock) {
            if (waiting) waitForAttachment = true
            // Keep real movement samples for a suspended target, bounded even
            // when a user keeps dragging during a long resume.
            if (input.action == MotionEvent.ACTION_MOVE) {
                val keep = if (waiting) 12 else 4
                val first = touchQueue.size - keep
                if (first >= 0 && touchQueue[first].action == MotionEvent.ACTION_MOVE &&
                    touchQueue[first].downTimeMs == input.downTimeMs
                ) touchQueue.removeAt(first + 1)
            }
            touchQueue.addLast(if (waiting && input.action == MotionEvent.ACTION_DOWN) input.copy(waking = true) else input)
        }
        if (!waiting) drainTouches(input.displayId)
    }

    fun drainTouches(displayId: Int) {
        synchronized(touchQueueLock) {
            waitForAttachment = false
            if (touchDrainScheduled || touchQueue.isEmpty()) return
            touchDrainScheduled = true
        }
        CoreIoDispatcher.executeInput(displayId, ::drainReady)
    }

    private fun beginGesture(down: WindowTouch) {
        eventOffset = 0L
        firstMove = null
        followingMove = null
        if (!down.waking) return
        var moves = 0
        var lastTime = down.eventTimeMs
        for (i in 1 until touchQueue.size) {
            val sample = touchQueue[i]
            if (sample.action == MotionEvent.ACTION_DOWN) break
            lastTime = sample.eventTimeMs
            if (sample.action != MotionEvent.ACTION_MOVE) break
            moves++
        }
        eventOffset = (SystemClock.uptimeMillis() - lastTime).coerceAtLeast(0L)
        if (moves < 2) return
        // ViewRoot can combine a whole backlog into one MOVE. RecyclerView
        // may consume that MOVE just to start scrolling. Cross the threshold
        // early, leaving enough of the real drag to page a horizontally swiped view.
        val early = touchQueue[(moves + 3) / 4]
        firstMove = early
        if (moves >= 4) followingMove = touchQueue[(moves * 2 + 2) / 3]
        val remaining = touchQueue[moves].eventTimeMs - early.eventTimeMs
        yieldMs = (remaining / if (followingMove == null) 1 else 2).coerceIn(16L, 32L)
        if (debugLogging) Log.d("AndroiddesktopPerf",
            "resume drag display=${down.displayId} samples=$moves separationMs=$yieldMs")
    }

    private fun drainReady() {
        while (true) {
            val next = synchronized(touchQueueLock) {
                if (waitForAttachment || touchQueue.isEmpty()) {
                    touchDrainScheduled = false
                    return
                }
                val first = touchQueue.first()
                if (first.action == MotionEvent.ACTION_DOWN) beginGesture(first)
                touchQueue.removeFirst()
            }
            sendTouch(next)
            if ((next === firstMove || next === followingMove) && !targetEnded) {
                if (next === firstMove) firstMove = null else followingMove = null
                CoreIoDispatcher.continueInputAfter(next.displayId, yieldMs, ::drainReady)
                return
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
