package io.github.androiddesktop

import android.graphics.Bitmap
import android.util.LruCache

/** Small real frames survive window transitions; Views retain their own bitmap references. */
object WindowFrameCache {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val frames = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun get(identity: String): Bitmap? = frames.get(identity)
    fun put(identity: String, frame: Bitmap) { frames.put(identity, frame) }
    fun trim() { frames.trimToSize(MAX_BYTES / 2) }
    fun clear() { frames.evictAll() }
}
