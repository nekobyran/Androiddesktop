package io.github.androiddesktop

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Startup lifecycle shared by the Shizuku UserService and the bridge.
 *
 * A UI timeout only ends the caller's observation window. It never ends a start that is still
 * owned by the UserService, and every waiter is released when the core reaches READY or TERMINAL.
 */
internal class CoreStartLease {
    enum class Phase {
        IDLE,
        STARTING,
        READY,
        TERMINAL,
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    @Volatile
    private var current = Phase.IDLE

    fun beginRequest(): Boolean {
        lock.lock()
        try {
            if (current == Phase.STARTING) return false
            current = Phase.STARTING
            changed.signalAll()
            return true
        } finally {
            lock.unlock()
        }
    }

    fun markReady(): Boolean {
        lock.lock()
        try {
            val transitioned = current != Phase.READY
            current = Phase.READY
            changed.signalAll()
            return transitioned
        } finally {
            lock.unlock()
        }
    }

    fun markTerminal(): Boolean {
        lock.lock()
        try {
            if (current == Phase.TERMINAL) return false
            current = Phase.TERMINAL
            changed.signalAll()
            return true
        } finally {
            lock.unlock()
        }
    }

    fun phase(): Phase = current

    fun resetAllowed(force: Boolean): Boolean {
        if (force) return true
        return phase() != Phase.STARTING
    }

    fun awaitSettled(timeoutMs: Int): Phase {
        var remaining = TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceIn(0, 30_000).toLong())
        lock.lock()
        try {
            while (current != Phase.READY && current != Phase.TERMINAL && remaining > 0L) {
                remaining = changed.awaitNanos(remaining)
            }
            return current
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            return current
        } finally {
            lock.unlock()
        }
    }
}
