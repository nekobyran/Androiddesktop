package io.github.androiddesktop

import android.view.View

/** Pointer dwell, dismissal and live refresh share the lifetime of the displayed Dock preview. */
internal class DockPreviewTimers(private val host: View) {
    private var pendingId = -1
    private var pendingAnchor: View? = null
    private var pendingShow: Runnable? = null
    private var pendingHide: Runnable? = null
    private var refresh: (() -> Boolean)? = null

    fun select(windowId: Int, anchor: View, displayedId: Int, displayedAnchor: View?, delayMs: Long, show: () -> Unit) {
        cancelHide()
        if (windowId == displayedId) {
            cancelShow()
            if (anchor !== displayedAnchor) show()
            return
        }
        if (pendingId == windowId && pendingAnchor === anchor) return
        cancelShow()
        pendingId = windowId
        pendingAnchor = anchor
        val task = Runnable {
            pendingId = -1
            pendingAnchor = null
            pendingShow = null
            show()
        }
        pendingShow = task
        host.postDelayed(task, delayMs)
    }

    fun cancelShow() {
        pendingShow?.let(host::removeCallbacks)
        pendingShow = null
        pendingId = -1
        pendingAnchor = null
    }

    fun hideAfter(delayMs: Long, hide: () -> Unit) {
        cancelShow()
        cancelHide()
        val task = Runnable {
            pendingHide = null
            hide()
        }
        pendingHide = task
        host.postDelayed(task, delayMs)
    }

    fun cancelHide() {
        pendingHide?.let(host::removeCallbacks)
        pendingHide = null
    }

    private val refreshTask = object : Runnable {
        override fun run() {
            val current = refresh ?: return
            if (current() && refresh === current) host.postDelayed(this, 700L)
            else if (refresh === current) refresh = null
        }
    }

    fun setLiveRefresh(callback: (() -> Boolean)?) {
        host.removeCallbacks(refreshTask)
        refresh = callback
        if (callback != null) host.postDelayed(refreshTask, 700L)
    }

    fun clear() {
        cancelShow()
        cancelHide()
        setLiveRefresh(null)
    }
}
