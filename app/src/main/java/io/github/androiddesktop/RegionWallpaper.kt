package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.graphics.ColorUtils
import eightbitlab.com.blurview.RenderScriptBlur
import kotlin.math.roundToInt

internal fun View.regionLook(area: SurfaceArea, state: DesktopCustomization): WindowLook =
    WindowAppearanceStore(context).region(area, state)

internal fun View.wallpaperLayer(look: WindowLook, tint: Int, blur: Boolean, corner: Int = 0): Drawable {
    val paper = RegionWallpaper(this, look, blur)
    val overlay = Material3Tokens.surface(ColorUtils.setAlphaComponent(tint, android.graphics.Color.alpha(tint).coerceAtMost(155)), corner)
    return android.graphics.drawable.LayerDrawable(arrayOf(paper, overlay))
}

/** Only the wallpaper pixels are filtered. Controls and their shadows stay outside this drawable. */
internal class RegionWallpaper(
    private val host: View, look: WindowLook, blur: Boolean,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val crop = Rect()
    private var frame: Bitmap? = null

    private data class Key(val id: String, val edge: Int, val pixels: Float, val tone: Int, val accent: Int)

    private companion object {
        val images = object : android.util.LruCache<Key, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
        }
        val loading = mutableMapOf<Key, MutableList<RegionWallpaper>>()
    }

    init {
        val id = requireNotNull(look.image)
        val metrics = host.resources.displayMetrics
        val edge = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtMost(if (blur) 640 else 1600)
        val app = host.context.applicationContext
        val radius = if (blur) look.radiusDp * metrics.density else 0f
        val key = Key(id, edge, radius / maxOf(metrics.widthPixels, metrics.heightPixels),
            Material3Tokens.Background, Material3Tokens.Primary)
        frame = images.get(key)
        if (frame == null) {
            val pending = loading.getOrPut(key) { mutableListOf() }
            pending.add(this)
            if (pending.size == 1) load(key, app)
        }
    }

    private fun load(key: Key, app: android.content.Context) {
        CoreIoDispatcher.execute {
            val edge = key.edge
            fun prepare(source: Bitmap?) {
                if (source == null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        loading.remove(key)
                        DesktopFeedback.show(host, host.context.desktopText("无法加载区域壁纸"))
                    }
                    return
                }
                val result = if (key.pixels > 0f) {
                    val filter = RenderScriptBlur(app)
                    try {
                        val pixels = key.pixels * maxOf(source.width, source.height)
                        filter.blur(source.copy(Bitmap.Config.ARGB_8888, true), pixels.coerceIn(.1f, 25f))
                    } finally {
                        filter.destroy()
                    }
                } else source
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    images.put(key, result)
                    loading.remove(key)?.forEach { layer ->
                        layer.frame = result
                        layer.invalidateSelf()
                        layer.host.invalidate()
                    }
                }
            }
            if (key.id == BUILT_IN_WALLPAPER_ID) {
                val image = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
                DesktopWallpaperDrawable().apply {
                    setBounds(0, 0, edge, edge)
                    draw(Canvas(image))
                }
                prepare(image)
            } else decodeWallpaperFrame(app, key.id, edge) { bitmap, _ -> prepare(bitmap) }
        }
    }

    override fun draw(canvas: Canvas) {
        val bitmap = frame ?: return
        if (bounds.isEmpty) return
        val scale = maxOf(bounds.width().toFloat() / bitmap.width, bounds.height().toFloat() / bitmap.height)
        val w = (bounds.width() / scale).roundToInt().coerceAtLeast(1)
        val h = (bounds.height() / scale).roundToInt().coerceAtLeast(1)
        val x = (bitmap.width - w) / 2
        val y = (bitmap.height - h) / 2
        crop.set(x, y, x + w, y + h)
        canvas.drawBitmap(bitmap, crop, bounds, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
