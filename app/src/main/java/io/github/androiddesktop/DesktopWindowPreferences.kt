package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect
import android.util.Size
import kotlin.math.roundToInt

internal object DesktopWindowPreferences {
    private const val ADAPTIVE = "adaptive"

    private fun preferences(context: Context) =
        context.getSharedPreferences("androiddesktop.free-window.v1", Context.MODE_PRIVATE)

    fun adaptive(context: Context): Boolean = preferences(context).getBoolean(ADAPTIVE, true)

    fun setAdaptive(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(ADAPTIVE, enabled).apply()
    }

    fun remember(context: Context, app: DesktopApp, bounds: Rect) {
        if (bounds.isEmpty) return
        val size = Size(bounds.width(), bounds.height())
        preferences(context).edit().putString(app.instanceKey, size.toString()).apply()
    }

    fun clear(context: Context, app: DesktopApp) {
        preferences(context).edit().remove(app.instanceKey).apply()
    }

    fun hasSize(context: Context, app: DesktopApp): Boolean =
        preferences(context).contains(app.instanceKey)

    fun bounds(
        context: Context,
        app: DesktopApp,
        defaults: Rect,
        availableWidth: Int,
        availableHeight: Int,
        orientation: WindowAppOrientation,
    ): Rect {
        if (availableWidth <= 0 || availableHeight <= 0) return Rect()
        val saved = preferences(context).getString(app.instanceKey, null)?.let { Size.parseSize(it) }
        val width = saved?.width ?: defaults.width().coerceAtLeast(1)
        val height = saved?.height ?: defaults.height().coerceAtLeast(1)
        val rotate = saved == null && adaptive(context) && when (orientation) {
            WindowAppOrientation.Auto -> false
            WindowAppOrientation.Portrait -> width > height
            WindowAppOrientation.Landscape -> width < height
        }
        val w = if (rotate) height else width
        val h = if (rotate) width else height
        val scale = minOf(1.0, availableWidth.toDouble() / w, availableHeight.toDouble() / h)
        val fittedWidth = (w * scale).roundToInt().coerceAtLeast(1)
        val fittedHeight = (h * scale).roundToInt().coerceAtLeast(1)
        val left = (availableWidth - fittedWidth) / 2
        val top = (availableHeight - fittedHeight) / 2
        return Rect(left, top, left + fittedWidth, top + fittedHeight)
    }
}
