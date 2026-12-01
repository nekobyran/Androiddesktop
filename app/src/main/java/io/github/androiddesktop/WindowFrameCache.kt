package io.github.androiddesktop

import android.graphics.Bitmap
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
    private val store = WindowFrameStore(MAX_BYTES)

    private val latest = mutableMapOf<String, String>()
    private var nextFrame = 0L
    private var nextSession = 0L

    class Session internal constructor(private val identity: String) {
        private val emptyKey = "empty:${++WindowFrameCache.nextSession}"
        private var frameKey: String? = WindowFrameCache.latest[identity]?.takeIf { WindowFrameCache.store.get(it) != null }
        private var image: ImageView? = null
        private var empty: View? = null

        fun get(): Bitmap? = frameKey?.let(WindowFrameCache.store::get)
        fun put(frame: Bitmap) {
            val key = "frame:${++WindowFrameCache.nextFrame}"
            WindowFrameCache.store.put(key, frame)
            frameKey = key
            WindowFrameCache.latest[identity] = key
            image?.let { WindowFrameCache.store.bind(key, it, empty) }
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

    fun session(identity: String): Session = Session(identity)
    fun trim() { store.trim() }
    fun clear() { store.clear(); latest.clear() }
}
