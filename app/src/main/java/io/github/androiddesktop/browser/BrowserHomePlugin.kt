package io.github.androiddesktop.browser

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import io.github.androiddesktop.DesktopVideoWallpaperView
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.WallpaperRenderSettings
import io.github.androiddesktop.WallpaperScaleMode
import java.util.concurrent.Executors

internal class BrowserHomePlugin(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val status: (String) -> Unit,
) {
    val layer = FrameLayout(context).apply { visibility = View.GONE }
    private val shade = View(context)
    private var video: DesktopVideoWallpaperView? = null
    private var photo: ImageView? = null
    private var loaded: String? = null
    private var running = false
    private var appearance: WallpaperRenderSettings? = null
    private val worker = Executors.newSingleThreadExecutor()
    val hasMedia get() = loaded != null

    fun update(visible: Boolean, playing: Boolean, enabled: Boolean) {
        val source = if (enabled) prefs.getString("plugin.media", null) else null
        if (source != loaded) clear()
        layer.visibility = if (visible && source != null) View.VISIBLE else View.GONE
        if (source == null || !visible) {
            if (running) video?.pause()
            running = false
            return
        }
        val fit = prefs.getBoolean("plugin.fit", false)
        val settings = WallpaperRenderSettings(
            videoNativeRate = true,
            blurRadiusDp = prefs.getInt("plugin.blur", 0),
            scaleMode = if (fit) WallpaperScaleMode.Fit else WallpaperScaleMode.Crop,
        )
        if (loaded == null) {
            loaded = source
            val uri = Uri.parse(source)
            if (prefs.getBoolean("plugin.video", false)) {
                val player = DesktopVideoWallpaperView(context)
                video = player
                layer.addView(player, -1, -1)
                player.setSource(uri, settings, muted = true)
            } else {
                val image = ImageView(context)
                photo = image
                layer.addView(image, -1, -1)
                worker.execute {
                    val bitmap = runCatching {
                        val resolver = context.contentResolver
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                        options.inJustDecodeBounds = false
                        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2560) {
                            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                        }
                        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    }.getOrNull()
                    layer.post {
                        if (photo === image) {
                            if (bitmap != null) image.setImageBitmap(bitmap)
                            else status("主页图片不可用，请重新选择")
                        }
                    }
                }
            }
            layer.addView(shade, -1, -1)
        }
        if (appearance != settings) {
            appearance = settings
            photo?.let {
                it.scaleType = settings.imageScaleType()
                settings.applyToView(it)
            }
            video?.setRenderSettings(settings)
        }
        if (playing != running) {
            running = playing
            if (playing) video?.play() else video?.pause()
        }
        shade.setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.Surface,
            prefs.getInt("plugin.shade", 40) * 255 / 100))
    }

    private fun clear() {
        video?.dispose()
        video = null
        photo = null
        loaded = null
        appearance = null
        running = false
        layer.removeAllViews()
    }

    fun dispose() {
        clear()
        worker.shutdownNow()
    }
}
