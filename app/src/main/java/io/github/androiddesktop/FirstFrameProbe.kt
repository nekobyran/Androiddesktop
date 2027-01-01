package io.github.androiddesktop

import android.os.Handler

/** One check per output generation, woken immediately by the first decoded buffer. */
internal class FirstFrameProbe(private val handler: Handler) {
    private var decoder = -1L
    private var rendering = -1L
    private var pending: Runnable? = null

    fun begin(decoderEpoch: Long, renderEpoch: Long, outputReady: Boolean): Boolean {
        if (decoder == decoderEpoch && rendering == renderEpoch && (pending == null || !outputReady)) {
            return false
        }
        reset()
        decoder = decoderEpoch
        rendering = renderEpoch
        return true
    }

    fun awaitOutput(timeoutMs: Long, onTimeout: () -> Unit) {
        val timeout = Runnable {
            pending = null
            onTimeout()
        }
        pending = timeout
        handler.postDelayed(timeout, timeoutMs)
    }

    fun reset() {
        pending?.let(handler::removeCallbacks)
        pending = null
        decoder = -1L
    }
}
