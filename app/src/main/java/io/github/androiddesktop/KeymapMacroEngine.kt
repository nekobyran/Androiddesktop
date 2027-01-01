package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_UP
import kotlin.math.roundToInt

/** Call from the main thread. Each pointer owns its delayed commands. */
class KeymapMacroEngine(private val send: (Int, Int, Int, Int) -> Unit) {
    companion object {
        private const val WAIT = 3
        private const val SLIDE = 4

        fun validate(commands: String, width: Int, height: Int): String? {
            if (width <= 0 || height <= 0) return "请先绑定宏使用的分辨率"
            return try {
                DesktopCoreNative.keymapCompile(commands, width, height)
                null
            } catch (error: IllegalArgumentException) {
                error.message ?: "宏命令无效"
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val active = mutableMapOf<Int, Stream>()

    fun press(id: Int, key: KeymapControl, x: Int, y: Int) {
        active[id]?.stop()
        val code = when (key.type) {
            KeymapControl.TYPE_MACRO ->
                DesktopCoreNative.keymapCompile(key.commands, Int.MAX_VALUE, Int.MAX_VALUE)
            KeymapControl.TYPE_REPEAT, KeymapControl.TYPE_MULTI, KeymapControl.TYPE_TAP ->
                intArrayOf(ACTION_DOWN, x, y, ACTION_UP)
            else -> intArrayOf(ACTION_DOWN, x, y)
        }
        val stream = Stream(id, key, code)
        active[id] = stream
        stream.run()
    }

    fun move(id: Int, x: Int, y: Int) {
        val stream = active[id] ?: return
        if (stream.dragging) stream.touch(ACTION_MOVE, x, y)
    }

    fun release(id: Int) {
        val stream = active[id] ?: return
        if (stream.dragging || stream.key.type == KeymapControl.TYPE_REPEAT) stream.stop()
    }

    fun cancelAll() {
        active.values.toList().forEach { it.stop() }
    }

    private inner class Stream(
        val id: Int,
        val key: KeymapControl,
        val code: IntArray,
    ) : Runnable {
        private var pc = 0
        private var remaining = key.count
        private var held = false
        private var x = 0
        private var y = 0
        private var slideStart = 0L
        private var startX = 0
        private var startY = 0
        private var sliding = false
        val dragging get() = held && key.type != KeymapControl.TYPE_MACRO && pc == code.size

        fun touch(action: Int, px: Int = x, py: Int = y) {
            held = action != ACTION_UP
            x = px
            y = py
            send(id, action, x, y)
        }

        fun stop() {
            handler.removeCallbacks(this)
            active.remove(id)
            if (held) touch(ACTION_UP)
        }

        override fun run() {
            while (active[id] === this) {
                if (pc == code.size) {
                    if (dragging) return
                    if (key.type == KeymapControl.TYPE_REPEAT ||
                        (key.type == KeymapControl.TYPE_MULTI && --remaining > 0)
                    ) {
                        pc = 0
                        handler.postDelayed(this, key.intervalMs.coerceAtLeast(1).toLong())
                    } else {
                        stop()
                    }
                    return
                }
                when (val action = code[pc++]) {
                    ACTION_DOWN, ACTION_MOVE -> touch(action, code[pc++], code[pc++])
                    ACTION_UP -> touch(action)
                    WAIT -> {
                        handler.postDelayed(this, code[pc++].toLong())
                        return
                    }
                    SLIDE -> if (!slide()) return
                    else -> error("未知宏指令 $action")
                }
            }
        }

        private fun slide(): Boolean {
            val now = SystemClock.uptimeMillis()
            if (!sliding) {
                startX = x
                startY = y
                slideStart = now
                sliding = true
            }
            val tx = code[pc]
            val ty = code[pc + 1]
            val duration = code[pc + 2].toLong()
            val elapsed = now - slideStart
            if (elapsed >= duration) {
                sliding = false
                pc += 3
                touch(ACTION_MOVE, tx, ty)
                return true
            }
            pc--
            handler.postDelayed(this, minOf(16L, duration - elapsed))
            if (elapsed > 0) {
                val progress = elapsed.toDouble() / duration
                touch(
                    ACTION_MOVE,
                    (startX + (tx - startX) * progress).roundToInt(),
                    (startY + (ty - startY) * progress).roundToInt(),
                )
            }
            return false
        }
    }
}
