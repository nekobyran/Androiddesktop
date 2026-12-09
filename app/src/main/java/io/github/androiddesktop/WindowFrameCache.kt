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
    private const val MIN_OPAQUE_ALPHA = 16
    private const val NEAR_BLACK_MAX_LUMA = 24
    private const val MIN_AVERAGE_LUMA = 5.0
    private const val MIN_LUMA_SPREAD = 8
    private val store = WindowFrameStore(MAX_BYTES)

    /** Reused per-thread row buffer; the visibility check never allocates a full-frame IntArray. */
    private val sampleRow = ThreadLocal<IntArray>()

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
            // Frames enter the store only after isVisibleFrame() accepted them, and the
            // store owns the bitmap until eviction. Re-scanning every preview hit added a
            // full-frame pixel pass to every Dock/title capture; keep the put-time gate.
            val frame = WindowFrameCache.store.get(key) ?: run {
                frameKey = null
                null
            }
            return frame
        }

        /**
         * Last confirmed frame without a visibility re-check, for the resize snapshot fast path.
         * Returns null when nothing is cached or the bitmap was already recycled by its owner.
         */
        fun latestFrame(): Bitmap? {
            val key = frameKey ?: return null
            return WindowFrameCache.store.get(key)?.takeUnless { it.isRecycled }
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
     *
     * Rust supplies bounded row/column strides (fallback 4/4) so only ~4k-8k pixels are read:
     * one reused row IntArray per thread instead of a full-frame allocation. Ratios and luma
     * thresholds stay equivalent to the original full-frame scan.
     */
    fun isVisibleFrame(frame: Bitmap): Boolean {
        if (frame.isRecycled || frame.width <= 0 || frame.height <= 0) return false
        val width = frame.width
        val height = frame.height
        val strides = DesktopCoreNative.frameSampleStrides(width, height)
        val xStep = strides[0]
        val yStep = strides[1]
        var row = sampleRow.get()
        if (row == null || row.size < width) {
            row = IntArray(width)
            sampleRow.set(row)
        }
        var sampled = 0
        var visible = 0
        var minLuma = 255
        var maxLuma = 0
        var lumaSum = 0L
        var y = 0
        while (y < height) {
            frame.getPixels(row, 0, width, 0, y, width, 1)
            var x = 0
            while (x < width) {
                val pixel = row[x]
                sampled++
                if (Color.alpha(pixel) >= MIN_OPAQUE_ALPHA) {
                    visible++
                    val luma = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
                    if (luma < minLuma) minLuma = luma
                    if (luma > maxLuma) maxLuma = luma
                    lumaSum += luma
                }
                x += xStep
            }
            y += yStep
        }
        if (sampled <= 0) return false
        if (visible * MIN_OPAQUE_PIXELS_DIVISOR < sampled) return false
        if (maxLuma <= NEAR_BLACK_MAX_LUMA) return false
        val average = lumaSum.toDouble() / visible.coerceAtLeast(1)
        return average >= MIN_AVERAGE_LUMA || maxLuma - minLuma >= MIN_LUMA_SPREAD
    }

    fun session(identity: String): Session = Session(identity)
    fun trim() { store.trim() }
    fun clear() { store.clear(); latest.clear() }
}
