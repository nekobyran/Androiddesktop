package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup

/**
 * Builds an on-demand desktop frame from application-owned Views and each managed
 * window's virtual-display capture. It never reads the physical display.
 */
internal object DesktopCompositeCapture {
    private const val TAG = "DesktopCompositeCapture"
    private const val CAPTURE_TIMEOUT_MS = 15_000L

    data class Layer(
        val frame: BorderlessDesktopWindow,
        val surface: EmbeddedAppSurfaceView?,
    )

    private data class Overlay(val depth: Int, val index: Int, val view: View)

    fun capture(
        root: View,
        windowLayer: View,
        layers: List<Layer>,
        done: (Bitmap?) -> Unit,
    ) {
        val handler = Handler(Looper.getMainLooper())
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { capture(root, windowLayer, layers, done) }
            return
        }
        Session(root, windowLayer, layers, done).start()
    }

    private class Session(
        private val root: View,
        private val windowLayer: View,
        private val layers: List<Layer>,
        private val done: (Bitmap?) -> Unit,
    ) {
        private val handler = Handler(Looper.getMainLooper())
        private val frames = arrayOfNulls<Bitmap>(layers.size)
        private val timeout = Runnable { finish("timeout") }
        private var index = 0
        private var finished = false

        fun start() {
            if (root.width <= 0 || root.height <= 0 || !root.isAttachedToWindow) {
                finish("desktop view unavailable")
                return
            }
            handler.postDelayed(timeout, CAPTURE_TIMEOUT_MS)
            captureNext()
        }

        private fun captureNext() {
            if (finished) return
            while (index < layers.size) {
                val layer = layers[index]
                val surface = layer.surface
                if (!visible(layer.frame) || surface == null || !visible(surface)) {
                    index++
                    continue
                }
                try {
                    surface.captureAutomationFrame { bitmap, _ ->
                        if (finished) {
                            bitmap?.recycle()
                        } else if (bitmap == null) {
                            Log.w(TAG, "Virtual-display frame unavailable")
                            finish("virtual-display frame unavailable")
                        } else {
                            frames[index] = bitmap
                            index++
                            captureNext()
                        }
                    }
                    return
                } catch (error: RuntimeException) {
                    Log.w(TAG, "Unable to request virtual-display frame", error)
                    index++
                }
            }
            finish("complete")
        }

        private fun finish(reason: String) {
            if (finished) return
            finished = true
            handler.removeCallbacks(timeout)
            val missingFrame = layers.indices.any { index ->
                val layer = layers[index]
                val surface = layer.surface
                surface != null && visible(surface) && visible(layer.frame) && frames[index] == null
            }
            if (missingFrame) {
                Log.w(TAG, "Desktop composition refused: an embedded virtual-display frame is missing")
                recycleFrames()
                done(null)
                return
            }
            val output = compose()
            recycleFrames()
            if (output == null) {
                if (reason != "complete") Log.w(TAG, "Desktop composition ended without a frame: $reason")
                done(null)
            } else {
                done(output)
            }
        }

        private fun compose(): Bitmap? {
            val bitmap = try {
                Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            } catch (error: RuntimeException) {
                Log.w(TAG, "Unable to allocate desktop composition bitmap", error)
                return null
            } catch (error: OutOfMemoryError) {
                Log.w(TAG, "Desktop composition bitmap exceeds available memory", error)
                return null
            }
            try {
                bitmap.eraseColor(Color.TRANSPARENT)
                val canvas = Canvas(bitmap)
                root.draw(canvas)
                for (i in layers.indices) {
                    drawLayer(canvas, layers[i], frames[i])
                }
                drawOverlaysAboveWindows(canvas)
                return bitmap
            } catch (error: RuntimeException) {
                Log.w(TAG, "Unable to compose desktop frame", error)
                bitmap.recycle()
                return null
            } catch (error: OutOfMemoryError) {
                Log.w(TAG, "Desktop composition exceeded available memory", error)
                bitmap.recycle()
                return null
            }
        }

        private fun drawLayer(canvas: Canvas, layer: Layer, captured: Bitmap?) {
            val frame = layer.frame
            if (!visible(frame)) return
            val frameBounds = boundsInRoot(frame) ?: return
            if (frameBounds.isEmpty) return
            canvas.save()
            canvas.clipRect(frameBounds)
            canvas.save()
            canvas.translate(frameBounds.left.toFloat(), frameBounds.top.toFloat())
            canvas.clipRect(0f, 0f, frame.width.toFloat(), frame.height.toFloat())
            frame.draw(canvas)
            canvas.restore()

            val surface = layer.surface ?: run {
                canvas.restore()
                return
            }
            if (!visible(surface)) {
                canvas.restore()
                return
            }
            val surfaceBounds = boundsInRoot(surface)?.let { bounds ->
                bounds.inset(surface.paddingLeft, surface.paddingTop, surface.paddingRight, surface.paddingBottom)
                bounds.takeUnless { it.isEmpty }
            }
            if (surfaceBounds != null) {
                if (captured != null && !captured.isRecycled) {
                    canvas.drawBitmap(
                        captured,
                        null,
                        RectF(surfaceBounds),
                        Paint(Paint.FILTER_BITMAP_FLAG),
                    )
                }
                drawFollowingSiblings(canvas, frame, surface)
            }
            canvas.restore()
        }

        private fun drawFollowingSiblings(canvas: Canvas, frame: View, surface: View) {
            val fromSurface = ArrayList<View>()
            var cursor: View? = surface
            while (cursor != null && cursor !== frame) {
                fromSurface.add(cursor)
                cursor = cursor.parent as? View
            }
            if (cursor !== frame) return
            fromSurface.add(frame)
            fromSurface.reverse()
            for (i in 0 until fromSurface.size - 1) {
                val parent = fromSurface[i] as? ViewGroup ?: continue
                val child = fromSurface[i + 1]
                val childIndex = parent.indexOfChild(child)
                if (childIndex < 0) continue
                for (siblingIndex in childIndex + 1 until parent.childCount) {
                    drawViewAt(canvas, parent.getChildAt(siblingIndex))
                }
            }
        }

        private fun drawOverlaysAboveWindows(canvas: Canvas) {
            val path = ArrayList<View>()
            var cursor: View? = windowLayer
            while (cursor != null && cursor !== root) {
                path.add(cursor)
                cursor = cursor.parent as? View
            }
            if (cursor !== root) return
            path.add(root)
            val overlays = ArrayList<Overlay>()
            for (depth in 0 until path.size - 1) {
                val parent = path[depth + 1] as? ViewGroup ?: continue
                val child = path[depth]
                val childIndex = parent.indexOfChild(child)
                if (childIndex < 0) continue
                for (index in childIndex + 1 until parent.childCount) {
                    overlays.add(Overlay(depth, index, parent.getChildAt(index)))
                }
            }
            overlays.sortWith(compareByDescending<Overlay> { it.depth }.thenBy { it.index })
            overlays.forEach { drawViewAt(canvas, it.view) }
        }

        private fun drawViewAt(canvas: Canvas, view: View) {
            if (!visible(view)) return
            val bounds = boundsInRoot(view) ?: return
            if (bounds.isEmpty) return
            canvas.save()
            canvas.clipRect(bounds)
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            view.draw(canvas)
            canvas.restore()
        }

        private fun boundsInRoot(view: View): Rect? {
            if (view === root) return Rect(0, 0, root.width, root.height)
            val rootGroup = root as? ViewGroup ?: return null
            return try {
                Rect(0, 0, view.width, view.height).also {
                    rootGroup.offsetDescendantRectToMyCoords(view, it)
                }
            } catch (error: IllegalArgumentException) {
                Log.w(TAG, "Unable to resolve View bounds", error)
                null
            }
        }

        private fun visible(view: View): Boolean =
            view.width > 0 && view.height > 0 && view.visibility == View.VISIBLE &&
                view.alpha > 0f && view.parent != null

        private fun recycleFrames() {
            frames.forEachIndexed { index, bitmap ->
                if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                frames[index] = null
            }
        }
    }
}
