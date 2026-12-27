package io.github.androiddesktop

import android.os.Handler
import android.os.Looper

/**
 * Limit overlapping cold application starts, not the number of live windows.
 * Android accepts a launch well before that app has finished its first draw.
 * Waiting for that draw here leaves the I/O workers free for existing windows.
 * All queue mutations are on the UI thread.
 */
internal class LocalWindowStart(resuming: Boolean = false) {
    private val lane = if (resuming) attachments else launches
    private var pending: ((Boolean) -> Unit)? = null
    private var running = false
    private val timeout = Runnable { finish() }

    fun submit(start: (Boolean) -> Unit) {
        pending = start
        lane.waiting.addLast(this)
        lane.advance()
    }

    fun finish() {
        if (pending != null) {
            lane.waiting.remove(this)
            pending = null
        }
        if (!running) return
        handler.removeCallbacks(timeout)
        running = false
        lane.active--
        lane.advance()
    }

    // A press is never queued behind unrelated background surfaces.
    fun prioritize() {
        val start = pending ?: return
        lane.waiting.remove(this)
        pending = null
        start(true)
    }

    private companion object {
        val handler = Handler(Looper.getMainLooper())
        // A slow launcher must not consume a return slot, or vice versa.
        val launches = Lane(5_000L)
        val attachments = Lane(800L)
    }

    private class Lane(val timeoutMs: Long) {
        val waiting = ArrayDeque<LocalWindowStart>()
        var active = 0

        fun advance() {
            while (active < 2 && waiting.isNotEmpty()) {
                val slot = waiting.removeFirst()
                val start = checkNotNull(slot.pending)
                slot.pending = null
                slot.running = true
                active++
                handler.postDelayed(slot.timeout, timeoutMs)
                start(false)
            }
        }
    }
}
