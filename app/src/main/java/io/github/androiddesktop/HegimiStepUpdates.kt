package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.view.Choreographer

/** Coalesce transcript persistence and UI publication without delaying model I/O. */
internal class HegimiStepUpdates(private val publish: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var pending = false
    private val frame = Choreographer.FrameCallback { flush() }
    private val fallback = Runnable { flush() }

    fun request() {
        if (pending) return
        pending = true
        Choreographer.getInstance().postFrameCallback(frame)
        main.postDelayed(fallback,100)
    }

    fun cancel() {
        if (!pending) return
        pending = false
        main.removeCallbacks(fallback)
        Choreographer.getInstance().removeFrameCallback(frame)
    }

    fun flush() {
        if (!pending) return
        cancel()
        publish()
    }
}
