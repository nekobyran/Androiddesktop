package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Windows offered by authenticated desktop clients, available to the Android desktop UI. */
object RemoteHostWindows {
    data class Window(val id: String, val title: String, val width: Int, val height: Int, val bitmap: Bitmap?)

    private val sessions = ConcurrentHashMap<String, Session>()
    private val observers = mutableMapOf<String, MutableSet<() -> Unit>>()
    private val offerObservers = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun list(): List<Window> = sessions.values.map { it.window }.sortedBy { it.title }
    fun get(id: String): Window? = sessions[id]?.window
    internal fun session(id: String): Session? = sessions[id]
    internal fun sessionIdentity(id: String): Any? = sessions[id]

    fun observe(id: String, listener: () -> Unit) { observers.getOrPut(id) { mutableSetOf() }.add(listener) }
    fun removeObserver(id: String, listener: () -> Unit) {
        observers[id]?.let { if (it.remove(listener) && it.isEmpty()) observers.remove(id) }
    }
    fun observeOffers(listener: () -> Unit) { offerObservers.add(listener) }
    fun removeOfferObserver(listener: () -> Unit) { offerObservers.remove(listener) }

    fun resize(id: String, width: Int, height: Int): Boolean {
        if (width !in 1..8192 || height !in 1..8192) return false
        return send(id, "resize|$width|$height")
    }

    /** Queue a pointer, scroll, keyboard or resize protocol event for the desktop client. */
    fun send(id: String, command: String): Boolean {
        if ('\n' in command || '\r' in command || command.substringBefore('|') !in setOf("resize", "pointer", "scroll", "keyboard", "rate")) return false
        val session = sessions[id] ?: return false
        return if (command.startsWith("rate|")) {
            val fps = command.substringAfter('|').toIntOrNull()?.takeIf { it in 0..60 } ?: return false
            session.setRate(fps, if (fps == 0) 0 else 100)
        } else session.enqueue(command)
    }

    internal fun setRate(id: String, fps: Int, cpuPercent: Int): Boolean {
        val session = sessions[id] ?: return false
        return session.setRate(fps, cpuPercent)
    }

    internal class Session(initial: Window, val owner: String) {
        @Volatile var window = initial
            private set
        private val lock = Object()
        private class Batch(val commands: List<String>, val deadline: Long, val sender: Thread?) {
            var next = 0
        }
        private val queue = ArrayDeque<Batch>()
        private data class Rate(val fps: Int, val cpuPercent: Int)
        private var uiRate = Rate(0, 0)
        private var effectiveRate = uiRate
        private var pendingRate: Rate? = uiRate
        private var captures = 0
        private var startedFrame = 0L
        private var publishedFrame = 0L
        private val frameBudget = FrameCpuBudget().apply { setPercent(0) }
        private val notificationPending = AtomicBoolean(false)

        private fun connected() = sessions[window.id] === this

        private fun checkWorker() {
            check(Looper.myLooper() != Looper.getMainLooper()) { "共享窗口操作须在工作线程执行" }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            check(connected()) { "共享窗口已断开" }
        }

        fun disconnect(): Boolean = synchronized(lock) {
            if (!sessions.remove(window.id, this)) return false
            queue.clear()
            pendingRate = null
            lock.notifyAll()
            true
        }

        fun setRate(fps: Int, cpuPercent: Int): Boolean = synchronized(lock) {
            if (!connected()) return false
            uiRate = Rate(fps, cpuPercent)
            updateRate()
            true
        }

        private fun updateRate() {
            val next = if (captures > 0 && (uiRate.fps == 0 || uiRate.cpuPercent == 0)) Rate(1, 100) else uiRate
            if (effectiveRate == next) return
            effectiveRate = next
            frameBudget.setPercent(next.cpuPercent)
            pendingRate = next
        }

        /** The returned immutable frame is shared with the window. Do not recycle it. */
        fun capture(): Bitmap = synchronized(lock) {
            checkWorker()
            val after = startedFrame
            val deadline = SystemClock.elapsedRealtime() + 5_000
            captures++
            try {
                updateRate()
                while (publishedFrame <= after) {
                    checkWorker()
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) throw TimeoutException("等待共享窗口新画面超时")
                    lock.wait(remaining)
                }
                checkWorker()
                checkNotNull(window.bitmap)
            } finally {
                captures--
                if (connected()) updateRate()
            }
        }

        fun enqueue(command: String): Boolean = synchronized(lock) {
            if (!connected()) return false
            queue.addLast(Batch(listOf(command), Long.MAX_VALUE, null))
            true
        }

        /** Completion only acknowledges poll consumption, not desktop execution. */
        fun sendBatch(events: List<String>) {
            val commands = events.toList()
            require(commands.isNotEmpty() && commands.all {
                '\n' !in it && '\r' !in it && (it.startsWith("pointer|") ||
                    it.startsWith("scroll|") || it.startsWith("keyboard|"))
            }) { "共享窗口输入格式无效" }
            // One event per desktop poll. Account for long key sequences, including modifiers.
            val deadline = SystemClock.elapsedRealtime() + 5_000L + commands.size * 50L
            val batch = Batch(commands, deadline, Thread.currentThread())
            synchronized(lock) {
                checkWorker()
                queue.addLast(batch)
                try {
                    while (batch.next < commands.size) {
                        checkWorker()
                        val remaining = deadline - SystemClock.elapsedRealtime()
                        if (remaining <= 0) throw TimeoutException("共享窗口输入超时，已取走 ${batch.next}/${commands.size} 条")
                        lock.wait(remaining)
                    }
                    checkWorker()
                } finally {
                    if (batch.next < commands.size) queue.remove(batch)
                }
            }
        }

        fun poll(includeCpu: Boolean = false): String = synchronized(lock) {
            if (!connected()) return "idle"
            pendingRate?.let { rate ->
                pendingRate = null
                return if (includeCpu) "rate|${rate.fps}|${rate.cpuPercent}" else "rate|${rate.fps}"
            }
            while (queue.isNotEmpty()) {
                val batch = queue.first()
                if (batch.sender?.isInterrupted == true || SystemClock.elapsedRealtime() >= batch.deadline) {
                    queue.removeFirst()
                    lock.notifyAll()
                    continue
                }
                val event = batch.commands[batch.next++]
                if (batch.next == batch.commands.size) {
                    queue.removeFirst()
                    if (batch.sender != null) lock.notifyAll()
                }
                return event
            }
            "idle"
        }

        @Synchronized fun updateImage(width: Int, height: Int, bytes: ByteArray): Boolean {
            val sequence = synchronized(lock) {
                if (!connected()) return false
                if (frameBudget.percent() == 0 || frameBudget.remainingNanos() > 0) return true
                ++startedFrame
            }
            frameBudget.beginWork()
            val bitmap = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } finally {
                frameBudget.finishWork()
            } ?: return false
            synchronized(lock) {
                if (!connected() || bitmap.width != width || bitmap.height != height) {
                    bitmap.recycle()
                    return false
                }
                window = window.copy(width = width, height = height, bitmap = bitmap)
                publishedFrame = sequence
                if (captures > 0) lock.notifyAll()
            }
            notifyObservers()
            return true
        }

        fun notifyObservers() {
            if (!notificationPending.compareAndSet(false, true)) return
            main.post {
                notificationPending.set(false)
                observers[window.id]?.forEach { it() }
            }
        }
    }

    internal fun register(id: String, title: String, width: Int, height: Int, owner: String): Session? {
        val session = Session(Window(id, title, width, height, null), owner)
        if (sessions.putIfAbsent(id, session) != null) return null
        session.notifyObservers()
        main.post { offerObservers.forEach { it() } }
        return session
    }

    internal fun unregister(session: Session) {
        if (session.disconnect()) {
            session.notifyObservers()
            main.post { offerObservers.forEach { it() } }
        }
    }
}
