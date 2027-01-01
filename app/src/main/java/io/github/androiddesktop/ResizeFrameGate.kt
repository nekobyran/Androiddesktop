package io.github.androiddesktop

/** PaperFly Stage v2.3.0 CanvasCommitQueue.fitNative and StageReenterPolicy.
 * A static producer may draw its sole frame inside the resize call. Require
 * both a post-request frame and a successful reply, in either order.
 */
internal class ResizeFrameGate(private val reveal: () -> Unit) {
    @Volatile private var startNanos = 0L
    private var frameSeen = false
    private var coreReady = false

    fun begin() {
        startNanos = System.nanoTime()
    }

    fun accepts(timestamp: Long): Boolean {
        val start = startNanos
        return start > 0L && timestamp >= start && timestamp - start < 60_000_000_000L
    }

    // Frame and completion callbacks run on the main thread.
    fun rendered(timestamp: Long): Boolean {
        if (!accepts(timestamp)) return false
        frameSeen = true
        if (coreReady) reveal()
        return true
    }

    fun committed() {
        coreReady = true
        if (frameSeen) reveal()
    }
}
