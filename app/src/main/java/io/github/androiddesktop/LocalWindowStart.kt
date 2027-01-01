package io.github.androiddesktop

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.androiddesktop.browser.BrowserDropRouting

/**
 * A slot follows the first usable frame, rather than the launch acknowledgement.
 * All queue mutations are on the UI thread. No I/O worker waits for a slot.
 */
internal class LocalWindowStart(private val packageName: String = "", resuming: Boolean = false) {
    private val lane = if (resuming) attachments else launches
    private var pending: ((Boolean) -> Unit)? = null
    private var running = false
    private var awaitingFrame = false
    private var browserSlot = false
    private val timeout = Runnable { finish() }

    fun submit(context: Context? = null, start: (Boolean) -> Unit) {
        pending = start
        lane.waiting.addLast(this)
        if (context != null && lane.waiting.size >= 4 && !lane.lookupPending) {
            // Discover browser handlers once per burst, never on the input thread.
            val app = context.applicationContext
            val batch = lane.batch
            lane.lookupPending = true
            CoreIoDispatcher.execute {
                val browsers = BrowserDropRouting.httpClaimants(app).mapTo(HashSet()) { it.packageName }
                handler.post { if (batch == lane.batch) lane.browsers = browsers }
            }
        }
        lane.advance()
    }

    // Overlap display setup with the previous app drawing its first frame.
    // Keep just one extra codec pair in flight on the encoded path.
    fun onLaunchAccepted(direct: Boolean) {
        if (!running || awaitingFrame) return
        if (!direct && lane.drawing > 0) return
        awaitingFrame = true
        lane.drawing++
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
        if (awaitingFrame) {
            awaitingFrame = false
            lane.drawing--
        }
        lane.active--
        if (browserSlot) lane.browserSlots--
        lane.advance()
    }

    // A press is never queued behind unrelated background surfaces.
    fun prioritize() {
        if (pending == null) return
        lane.waiting.remove(this)
        lane.begin(this, true)
    }

    // During startup Android can reclaim a just-powered-off task as cached.
    // Quiet surfaces can already park, but defer that stronger demotion until
    // the new applications have had time to finish initialization.
    fun sleepDeadline(now: Long): Long =
        if (launches.active != 0) now + 15_000L else launches.settledAt + 30_000L

    fun queueGridResize(task: Runnable) {
        gridChanges[this] = task
        dispatchGridChanges()
    }

    fun cancelGridResize() {
        gridChanges.remove(this)
    }

    private companion object {
        val handler = Handler(Looper.getMainLooper())
        val launches = Lane(5_000L)
        val attachments = Lane(800L)
        // One shared callback, even when a column change affects every window.
        // Launch completion (including slot timeout) restarts the queue.
        val gridChanges = LinkedHashMap<LocalWindowStart, Runnable>()
        var scheduled = false
        fun dispatchGridChanges() {
            if (scheduled || launches.active != 0 || gridChanges.isEmpty()) return
            scheduled = true
            handler.postDelayed({
                scheduled = false
                if (launches.active != 0 || gridChanges.isEmpty()) return@postDelayed
                val first = gridChanges.keys.first()
                gridChanges.remove(first)?.run()
                dispatchGridChanges()
            }, 64L)
        }
    }

    private class Lane(val timeoutMs: Long) {
        val waiting = ArrayDeque<LocalWindowStart>()
        var active = 0
        var drawing = 0
        var browserSlots = 0
        var batch = 0
        var lookupPending = false
        var browsers: Set<String> = emptySet()
        var settledAt = 0L

        fun begin(slot: LocalWindowStart, urgent: Boolean) {
            val start = checkNotNull(slot.pending)
            slot.pending = null
            slot.running = true
            slot.browserSlot = slot.packageName in browsers
            if (slot.browserSlot) browserSlots++
            active++
            handler.postDelayed(slot.timeout, timeoutMs)
            start(urgent)
        }

        fun advance() {
            while (active - drawing < 2 && active < 5 && waiting.isNotEmpty()) {
                // A browser waiting for its GPU channel should not start only
                // after dozens of other renderers have filled graphics memory.
                // At most one lane overtakes FIFO, without changing the grid.
                val preferred = if (browsers.isEmpty() || waiting.size < 3) -1
                    else waiting.indexOfFirst { (it.packageName in browsers) == (browserSlots == 0) }
                val slot = if (preferred > 0) waiting.removeAt(preferred) else waiting.removeFirst()
                begin(slot, false)
            }
            if (active == 0 && waiting.isEmpty()) {
                settledAt = SystemClock.uptimeMillis()
                batch++
                lookupPending = false
                browsers = emptySet()
                if (this === launches) dispatchGridChanges()
            }
        }
    }
}
