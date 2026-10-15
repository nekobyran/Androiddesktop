package io.github.androiddesktop

import android.graphics.Bitmap
import android.widget.ImageView
import android.view.View

/**
 * Real app frames that survive window transitions, such as the embedded-launch placeholder.
 *
 * Frames are charged by their real byte size against a fixed 8 MiB budget shared by all app
 * identities. A frame displayed in a placeholder ImageView is bound to that View so eviction,
 * replacement and clear keep the View from pinning a frame that is no longer owned.
 */
object WindowFrameCache {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val store = WindowFrameStore(MAX_BYTES)

    fun get(identity: String): Bitmap? = store.get(identity)
    fun put(identity: String, frame: Bitmap) { store.put(identity, frame) }
    fun bind(identity: String, view: ImageView, empty: View) { store.bind(identity, view, empty) }
    fun unbind(view: ImageView) { store.dropBinding(view) }
    fun remove(identity: String): Bitmap? = store.remove(identity)
    fun trim() { store.trim() }
    fun clear() { store.clear() }
}
