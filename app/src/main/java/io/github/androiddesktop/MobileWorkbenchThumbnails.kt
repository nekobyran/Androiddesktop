package io.github.androiddesktop

import android.graphics.Bitmap
import android.view.View
import androidx.core.view.doOnNextLayout

/** Both workbenches share one capture per window until its preview is invalidated. */
internal class MobileWorkbenchThumbnails {
    class Preview(val bitmap: Bitmap? = null, val pending: Boolean = false)

    private val previews = mutableMapOf<Int, Preview>()

    operator fun get(windowId: Int): Bitmap? = previews[windowId]?.bitmap

    fun request(windowId: Int, frame: View?): Preview? {
        previews[windowId]?.let { return it }
        if (frame == null) return null

        if (frame.width <= 0 || frame.height <= 0) {
            val waitingForLayout = Preview()
            previews[windowId] = waitingForLayout
            frame.doOnNextLayout {
                if (previews[windowId] === waitingForLayout) {
                    previews.remove(windowId)
                    if (frame.width > 0 && frame.height > 0) WorkbenchBridge.windowsChanged()
                }
            }
            return waitingForLayout
        }

        val pending = Preview(pending = true)
        previews[windowId] = pending
        WorkbenchThumbnailCapture.capture(frame, frame.width / 2, frame.height / 2) { bitmap ->
            if (previews[windowId] === pending) {
                previews[windowId] = Preview(bitmap)
                WorkbenchBridge.windowsChanged()
            }
        }
        return previews[windowId]
    }

    fun remove(windowId: Int) {
        previews.remove(windowId)
        WorkbenchBridge.windowsChanged()
    }

    fun clear() {
        previews.clear()
    }
}
