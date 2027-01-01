package io.github.androiddesktop

import android.os.Handler
import android.view.View
import android.widget.ImageView

/** 启动和拖动共用同一张缓存画面，拖动期间不启动超时。 */
internal class EmbeddedResizeOverlay(
    private val mainHandler: Handler,
    private val launchPlaceholder: View,
    private val snapshotView: ImageView,
    private val launchIconView: ImageView,
    private val frameCache: WindowFrameCache.Session,
    private val confirmed: () -> Boolean,
    private val cancelFrame: () -> Unit,
) {
    var dragging = false
        private set
    var shown = false
        private set
    var coreDone = false
    private val timeout = Runnable { hide() }

    fun begin(showPreview: Boolean) {
        dragging = true
        mainHandler.removeCallbacks(timeout)
        cancelFrame()
        coreDone = false
        if (showPreview) show()
    }

    fun end() {
        dragging = false
        if (shown) armTimeout()
    }

    fun show() {
        if (shown || !confirmed() || (!dragging && frameCache.latestFrame() == null)) return
        launchPlaceholder.animate().cancel()
        launchPlaceholder.alpha = 1f
        launchPlaceholder.visibility = View.VISIBLE
        frameCache.bind(snapshotView, launchIconView)
        snapshotView.scaleType = ImageView.ScaleType.CENTER_CROP
        launchPlaceholder.invalidate()
        shown = true
        coreDone = false
        if (!dragging) armTimeout()
    }

    private fun armTimeout() {
        mainHandler.removeCallbacks(timeout)
        mainHandler.postDelayed(timeout, 1_000L)
    }

    fun clear() {
        dragging = false
        shown = false
        coreDone = false
        mainHandler.removeCallbacks(timeout)
        cancelFrame()
    }

    fun hide() {
        if (!shown || dragging) return
        clear()
        if (!confirmed()) return
        launchPlaceholder.animate().cancel()
        launchPlaceholder.animate()
            .alpha(0f)
            .setDuration(90L)
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction {
                if (!shown && confirmed()) {
                    launchPlaceholder.visibility = View.GONE
                    frameCache.unbind(snapshotView)
                    launchPlaceholder.alpha = 1f
                }
            }
            .start()
    }

}
