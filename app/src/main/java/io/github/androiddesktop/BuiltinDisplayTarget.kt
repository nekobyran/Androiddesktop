package io.github.androiddesktop

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView

/** A managed app owns its presentation; changing the window size does not change its mode. */
interface BuiltinDisplayTarget {
    fun applyBuiltinMode(mode: DesktopDisplayMode)
    fun handleMobileBack(): Boolean = false
}

/** Stop at the first owner. It can also update tabs or editors that are currently detached. */
internal fun View.applyBuiltinDisplayMode(mode: DesktopDisplayMode) {
    if (this is BuiltinDisplayTarget) {
        applyBuiltinMode(mode)
    } else if (this is ViewGroup && this !is WebView) {
        for (i in 0 until childCount) getChildAt(i).applyBuiltinDisplayMode(mode)
    }
}

internal fun View.consumeBuiltinBack(): Boolean {
    if (visibility != View.VISIBLE) return false
    if (this is BuiltinDisplayTarget) return handleMobileBack()
    if (this is ViewGroup && this !is WebView) {
        for (i in childCount - 1 downTo 0) {
            if (getChildAt(i).consumeBuiltinBack()) return true
        }
    }
    return false
}
