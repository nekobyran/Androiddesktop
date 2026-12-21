package io.github.androiddesktop

import android.graphics.Bitmap
import android.util.LruCache
import android.widget.ImageView
import android.view.View
import java.lang.ref.WeakReference

/** Main-thread owner of bounded frames and every weak View binding that displays them. */
internal class WindowFrameStore(private val budgetBytes: Int) {
    data class IconFallback(
        val bitmap: Bitmap?,
        val insetPx: Int,
        val frameScale: ImageView.ScaleType = ImageView.ScaleType.CENTER_CROP,
    )

    private data class Binding(
        val image: WeakReference<ImageView>,
        val empty: WeakReference<View>?,
        val fallback: IconFallback?,
    )
    private val bindings = mutableMapOf<String, MutableList<Binding>>()
    private val frames = object : LruCache<String, Bitmap>(budgetBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (oldValue !== newValue) updateViews(key, newValue)
        }
    }

    fun get(identity: String): Bitmap? = frames.get(identity)
    fun put(identity: String, frame: Bitmap) {
        frames.put(identity, frame)
        updateViews(identity, frames.get(identity))
    }
    fun bind(identity: String, view: ImageView, empty: View? = null, fallback: IconFallback? = null) {
        dropBinding(view)
        val binding = Binding(WeakReference(view), empty?.let(::WeakReference), fallback)
        bindings.getOrPut(identity) { mutableListOf() }.add(binding)
        display(binding, frames.get(identity))
    }
    fun dropBinding(view: ImageView) {
        val iterator = bindings.iterator()
        while (iterator.hasNext()) {
            val views = iterator.next().value
            views.removeAll {
                val image = it.image.get()
                if (image === view) display(it, null)
                image == null || image === view
            }
            if (views.isEmpty()) iterator.remove()
        }
        view.setImageDrawable(null)
    }
    fun remove(identity: String): Bitmap? {
        val removed = frames.remove(identity)
        updateViews(identity, null)
        bindings.remove(identity)
        return removed
    }
    fun trim() { frames.trimToSize(budgetBytes / 2) }
    fun clear() {
        frames.evictAll()
        bindings.values.forEach { views -> views.forEach { display(it, null) } }
        bindings.clear()
    }
    fun byteCount(): Int = frames.size()
    fun frameCount(): Int = frames.snapshot().size

    private fun display(binding: Binding, frame: Bitmap?) {
        val view = binding.image.get() ?: return
        val fallback = binding.fallback
        if (fallback != null) {
            val inset = if (frame == null) fallback.insetPx else 0
            view.scaleType = if (frame == null) ImageView.ScaleType.FIT_CENTER else fallback.frameScale
            view.setPadding(inset, inset, inset, inset)
            view.setImageBitmap(frame ?: fallback.bitmap)
        } else if (frame == null) {
            view.setImageDrawable(null)
        } else {
            view.setImageBitmap(frame)
        }
        binding.empty?.get()?.let { empty ->
            view.visibility = if (frame == null) View.GONE else View.VISIBLE
            empty.visibility = if (frame == null) View.VISIBLE else View.GONE
        }
    }

    private fun updateViews(identity: String, frame: Bitmap?) {
        val views = bindings[identity] ?: return
        views.removeAll { reference ->
            display(reference, frame)
            reference.image.get() == null
        }
        if (views.isEmpty()) bindings.remove(identity)
    }
}
