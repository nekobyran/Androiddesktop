package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import kotlin.math.roundToInt

/** Local old-content layer for niri's resize mix. Never sample the screen or another surface. */
internal class NiriResizeLayer private constructor(
    private val drawable: BitmapDrawable,
    private val size: Int,
) {
    fun attach(view: View, width: Int, height: Int) {
        drawable.setBounds(0, 0, width, height)
        view.overlay.add(drawable)
        liveBytes += size
    }

    fun fade(remaining: Double) {
        drawable.alpha = (remaining * 255).roundToInt()
    }

    fun remove(view: View) {
        view.overlay.remove(drawable)
        liveBytes -= size
    }

    companion object {
        private var liveBytes = 0L

        private fun hasExternalContent(view: View): Boolean {
            if (view.visibility != View.VISIBLE) return false
            if (view is EmbeddedAppSurfaceView || view is SurfaceView || view is TextureView || view is WebView) return true
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    if (hasExternalContent(view.getChildAt(index))) return true
                }
            }
            return false
        }

        fun capture(view: View): NiriResizeLayer? {
            val bytes = view.width.toLong() * view.height * 4
            if (bytes == 0L || liveBytes + bytes > NiriWindowMotion.PREVIEW_BUDGET_BYTES ||
                view.visibility != View.VISIBLE || hasExternalContent(view)) return null
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
            } catch (error: IllegalArgumentException) {
                // A hardware-only bitmap cannot be read by an Android software canvas.
                if (error.message?.contains("hardware bitmap", ignoreCase = true) != true) throw error
                android.util.Log.w("NiriResize", "Hardware bitmap requires geometry-only resize", error)
                return null
            }
            val image = BitmapDrawable(view.resources, bitmap).apply { isFilterBitmap = true }
            return NiriResizeLayer(image, bitmap.allocationByteCount)
        }
    }
}
