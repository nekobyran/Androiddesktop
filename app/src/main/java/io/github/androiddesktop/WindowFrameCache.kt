package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.widget.ImageView
import android.view.View

/**
 * Real app frames that survive window transitions, such as the embedded-launch placeholder.
 *
 * Frames are charged by their real byte size against a fixed 8 MiB budget shared by all app
 * identities. Each session binds an immutable frame key; the latest key for an app only seeds a
 * newly created session. Eviction and clear update every ImageView bound to that frame.
 */
object WindowFrameCache {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MIN_OPAQUE_PIXELS_DIVISOR = 3
    private const val NEAR_BLACK_MAX_LUMA = 24
    private const val MIN_AVERAGE_LUMA = 5.0
    private const val MIN_LUMA_SPREAD = 8
    private val store = WindowFrameStore(MAX_BYTES)

    private val latest = mutableMapOf<String, String>()
    private var nextFrame = 0L
    private var nextSession = 0L

    class Session internal constructor(private val identity: String) {
        private val emptyKey = "empty:${++WindowFrameCache.nextSession}"
        private var frameKey: String? = WindowFrameCache.latest[identity]?.takeIf { key ->
            WindowFrameCache.store.get(key)?.let(WindowFrameCache::isVisibleFrame) == true
        }
        private var image: ImageView? = null
        private var empty: View? = null

        fun get(): Bitmap? {
            val key = frameKey ?: return null
            val frame = WindowFrameCache.store.get(key) ?: return null
            if (WindowFrameCache.isVisibleFrame(frame)) return frame
            WindowFrameCache.store.remove(key)
            if (WindowFrameCache.latest[identity] == key) WindowFrameCache.latest.remove(identity)
            frameKey = null
            return null
        }

        fun put(frame: Bitmap): Boolean {
            if (!WindowFrameCache.isVisibleFrame(frame)) return false
            val key = "frame:${++WindowFrameCache.nextFrame}"
            WindowFrameCache.store.put(key, frame)
            frameKey = key
            WindowFrameCache.latest[identity] = key
            image?.let { WindowFrameCache.store.bind(key, it, empty) }
            return true
        }
        fun bind(view: ImageView, empty: View) {
            image = view
            this.empty = empty
            WindowFrameCache.store.bind(frameKey ?: emptyKey, view, empty)
        }
        fun unbind(view: ImageView) {
            WindowFrameCache.store.dropBinding(view)
            if (image === view) { image = null; empty = null }
        }
    }

    /**
     * One visibility gate for first-frame confirmation, placeholder caching and preview captures.
     * A near-black surface without visible content is still an empty launch frame, not app output.
     */
    fun isVisibleFrame(frame: Bitmap): Boolean {
        if (frame.isRecycled || frame.width <= 0 || frame.height <= 0) return false
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        var visible = 0
        var minLuma = 255
        var maxLuma = 0
        var lumaSum = 0L
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 16) continue
            visible++
            val luma = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
            minLuma = minOf(minLuma, luma)
            maxLuma = maxOf(maxLuma, luma)
            lumaSum += luma
        }
        if (visible < pixels.size / MIN_OPAQUE_PIXELS_DIVISOR) return false
        if (maxLuma <= NEAR_BLACK_MAX_LUMA) return false
        val average = lumaSum.toDouble() / visible.coerceAtLeast(1)
        return average >= MIN_AVERAGE_LUMA || maxLuma - minLuma >= MIN_LUMA_SPREAD
    }

    fun session(identity: String): Session = Session(identity)
    fun trim() { store.trim() }
    fun clear() { store.clear(); latest.clear() }
}
