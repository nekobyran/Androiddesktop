package io.github.androiddesktop

import android.view.View
import com.google.android.material.snackbar.Snackbar
import java.lang.ref.WeakReference

/**
 * Transient desktop feedback shown as a Material Snackbar inside the anchor's own window.
 *
 * A Snackbar is positioned by the anchor's host window and uses that window's density and font
 * scale, so feedback stays readable and on-screen regardless of desktop DPI. Repeated feedback in
 * the same window reuses the live Snackbar: its text updates and its dismissal deadline resets, so
 * rapid feedback never stacks up into a queue that keeps covering the desktop.
 *
 * The class keeps only weak references, so it never pins an Activity, window or View after the host
 * goes away. Material owns the enter/exit animation, duration clock and accessibility behavior.
 */
object DesktopFeedback {
    private var hostRef: WeakReference<View>? = null
    private var snackbarRef: WeakReference<Snackbar>? = null

    fun show(anchor: View, message: CharSequence, longDuration: Boolean = false) {
        // A window can close between an async callback completing and its feedback running, leaving a
        // detached anchor with no window to host a Snackbar; drop feedback for a closed window.
        if (!anchor.isAttachedToWindow) return
        val host = anchor.rootView
        val duration = if (longDuration) Snackbar.LENGTH_LONG else Snackbar.LENGTH_SHORT
        val current = snackbarRef?.get()
        if (current != null && hostRef?.get() === host) {
            current.setText(message)
            current.setDuration(duration)
            current.show()
            return
        }
        val snackbar = Snackbar.make(anchor, message, duration)
        snackbar.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                // Release the static handle on dismissal so the next feedback starts a fresh bar that
                // picks up the current window density instead of reusing a stale one.
                if (snackbarRef?.get() === snackbar) {
                    snackbarRef = null
                    hostRef = null
                }
            }
        })
        hostRef = WeakReference(host)
        snackbarRef = WeakReference(snackbar)
        snackbar.show()
    }

    fun show(anchor: View, messageResId: Int, longDuration: Boolean = false) {
        show(anchor, anchor.context.getText(messageResId), longDuration)
    }
}
