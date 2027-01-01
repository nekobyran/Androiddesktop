package io.github.androiddesktop

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import java.util.concurrent.Executors

internal class KeymapTouchSender(
    context: Context,
    private val displayId: () -> Int?,
    private val onError: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val application = context.applicationContext
    private val client by lazy { PrivilegedCoreClient(application) }
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "KeymapTouch") }
    private var closed = false

    // Only the worker mutates the gesture. Pointer IDs survive index changes.
    private data class Finger(val key: Int, val id: Int, var x: Int, var y: Int)
    private val fingers = mutableListOf<Finger>()
    private var target = -1
    private var downTime = 0L

    fun send(pointerId: Int, action: Int, x: Int, y: Int) {
        if (Looper.myLooper() != main.looper) {
            main.post { send(pointerId, action, x, y) }
            return
        }
        if (closed) return
        val display = displayId()
        val now = SystemClock.uptimeMillis()
        worker.execute {
            if (display != target) cancel(now)
            if (display == null) {
                if (action == MotionEvent.ACTION_DOWN) report("窗口显示已断开")
                return@execute
            }
            var index = fingers.indexOfFirst { it.key == pointerId }
            if (action == MotionEvent.ACTION_DOWN) {
                if (index >= 0) return@execute
                val id = (0 until 16).firstOrNull { slot -> fingers.none { it.id == slot } }
                if (id == null) {
                    report("同时触摸不能超过 16 个点")
                    return@execute
                }
                if (fingers.isEmpty()) {
                    target = display
                    downTime = now
                }
                index = fingers.size
                fingers.add(Finger(pointerId, id, x, y))
            } else {
                if (index < 0) return@execute
                fingers[index].x = x
                fingers[index].y = y
            }
            val offset = index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            val event = when (action) {
                MotionEvent.ACTION_DOWN -> if (index == 0) action else MotionEvent.ACTION_POINTER_DOWN or offset
                MotionEvent.ACTION_MOVE -> action
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (fingers.size == 1) action else MotionEvent.ACTION_POINTER_UP or offset
                else -> return@execute
            }
            if (!inject(event, now)) {
                cancel(now)
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                fingers.removeAt(index)
            }
        }
    }

    private fun inject(action: Int, now: Long): Boolean {
        val points = fingers.joinToString("|") { "${it.id}|${it.x}|${it.y}" }
        return try {
            val result = client.keymapTouch(target, action, downTime, now, points)
            if (!result.success) report(result.response)
            result.success
        } catch (error: Exception) {
            report(error.message ?: error.javaClass.simpleName)
            false
        }
    }

    private fun report(message: String) {
        main.post { onError(message) }
    }

    private fun cancel(now: Long) {
        if (fingers.isEmpty()) return
        inject(MotionEvent.ACTION_CANCEL, now)
        fingers.clear()
    }

    fun close() {
        if (Looper.myLooper() != main.looper) {
            main.post { close() }
            return
        }
        if (closed) return
        closed = true
        worker.execute { cancel(SystemClock.uptimeMillis()) }
        worker.shutdown()
    }
}
