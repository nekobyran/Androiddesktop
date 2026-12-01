package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Windows offered by authenticated desktop clients, available to the Android desktop UI. */
object RemoteHostWindows {
    data class Window(val id: String, val title: String, val width: Int, val height: Int, val bitmap: Bitmap?)

    private val sessions = ConcurrentHashMap<String, Session>()
    private val observers = mutableMapOf<String, MutableSet<() -> Unit>>()
    private val offerObservers = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun list(): List<Window> = sessions.values.map { it.window }.sortedBy { it.title }
    fun get(id: String): Window? = sessions[id]?.window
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
        if (command.startsWith("rate|")) {
            val fps = command.substringAfter('|').toIntOrNull()?.takeIf { it in 0..60 } ?: return false
            session.setRate(fps, if (fps == 0) 0 else 100)
        } else session.events.add(command)
        return true
    }

    internal fun setRate(id: String, fps: Int, cpuPercent: Int): Boolean {
        val session = sessions[id] ?: return false
        session.setRate(fps, cpuPercent)
        return true
    }

    internal class Session(initial: Window, val owner: String) {
        @Volatile var window = initial
        val events = ConcurrentLinkedQueue<String>()
        private data class Rate(val fps: Int, val cpuPercent: Int)
        private val pendingRate = AtomicReference<Rate?>(Rate(0, 0))
        private val frameBudget = FrameCpuBudget().apply { setPercent(0) }
        private val notificationPending = AtomicBoolean(false)

        fun setRate(fps: Int, cpuPercent: Int) {
            frameBudget.setPercent(cpuPercent)
            pendingRate.set(Rate(fps, cpuPercent))
        }

        fun poll(includeCpu: Boolean = false): String {
            val rate = pendingRate.getAndSet(null) ?: return events.poll() ?: "idle"
            return if (includeCpu) "rate|${rate.fps}|${rate.cpuPercent}" else "rate|${rate.fps}"
        }

        fun updateImage(width: Int, height: Int, bytes: ByteArray): Boolean {
            // The gateway can acknowledge an early JPEG and keep polling input immediately.
            if (frameBudget.percent() == 0 || frameBudget.remainingNanos() > 0) return true
            frameBudget.beginWork()
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            frameBudget.finishWork()
            if (bitmap == null) return false
            if (bitmap.width != width || bitmap.height != height) return false
            window = window.copy(width = width, height = height, bitmap = bitmap)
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
        if (sessions.remove(session.window.id, session)) {
            session.notifyObservers()
            main.post { offerObservers.forEach { it() } }
        }
    }
}
