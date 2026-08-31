package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Android platform adapter for wallpaper IO; presentation is two ImageViews with crossfade. */
class DesktopWallpaperController(
    private val context: Context,
    private val host: FrameLayout,
    private val onMonetSeedChanged: (Int) -> Unit,
) {
    private val primary = wallpaperView()
    private val secondary = wallpaperView().apply { alpha = 0f }
    private var front = primary
    private var back = secondary
    private var state = DesktopCustomization.Default
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "AndroiddesktopWallpaper").apply { isDaemon = true }
    }
    private val requestGeneration = AtomicLong(0L)
    private val remoteCache = File(context.filesDir, "wallpaper/remote-last.img")
        private val refreshRunnable = Runnable {
        loadRemote(requestGeneration.incrementAndGet())
    }

    init {
        host.addView(primary, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        host.addView(secondary, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

        fun apply(customization: DesktopCustomization) {
        state = customization
        host.removeCallbacks(refreshRunnable)
        val generation = requestGeneration.incrementAndGet()
        when (customization.wallpaperMode) {
            DesktopWallpaperMode.BuiltIn -> showDrawable(builtInWallpaper(), customization.wallpaperCrossfadeMs)
            DesktopWallpaperMode.Local -> loadLocal(customization.wallpaperUri, generation)

            DesktopWallpaperMode.Remote -> {
                loadRemoteCache(generation)
                loadRemote(generation)
            }
        }
    }

    fun dispose() {
        host.removeCallbacks(refreshRunnable)
        requestGeneration.incrementAndGet()
        executor.shutdownNow()
    }

        private fun wallpaperView(): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun builtInWallpaper(): Drawable = requireNotNull(context.getDrawable(R.drawable.default_wallpaper))

            private fun loadLocal(uriText: String, generation: Long) {
        if (uriText.isBlank()) {
            showDrawable(builtInWallpaper(), state.wallpaperCrossfadeMs)
            return
        }

        executor.execute {
            val drawable = runCatching { decodeUri(Uri.parse(uriText)) }
                .onFailure { Log.w(TAG, "Local wallpaper decode failed", it) }
                .getOrNull()
            host.post {
                if (generation == requestGeneration.get()) {
                    showDrawable(drawable ?: builtInWallpaper(), state.wallpaperCrossfadeMs)
                }
            }
        }
    }

        private fun loadRemoteCache(generation: Long) {
        if (!remoteCache.isFile) return
        executor.execute {
            val bitmap = BitmapFactory.decodeFile(remoteCache.absolutePath)
            val drawable = bitmap?.let { BitmapDrawable(context.resources, it) }
            host.post {
                if (generation == requestGeneration.get() && drawable != null && state.wallpaperMode == DesktopWallpaperMode.Remote) {
                    showDrawable(drawable, state.wallpaperCrossfadeMs)
                }
            }
        }
    }

            private fun loadRemote(generation: Long) {
        host.removeCallbacks(refreshRunnable)
        val url = state.wallpaperUrl.trim()
        val parsed = runCatching { URI(url) }.getOrNull()
        if (url.isBlank() || parsed == null || (parsed.scheme != "https" && parsed.scheme != "http")) {
            if (!remoteCache.isFile) showDrawable(builtInWallpaper(), state.wallpaperCrossfadeMs)
            return
        }
        executor.execute {
            val bytes = runCatching { download(url) }
                .onFailure { Log.w(TAG, "Remote wallpaper refresh failed", it) }
                .getOrNull()
            if (bytes != null) {
                remoteCache.parentFile?.mkdirs()
                runCatching { remoteCache.writeBytes(bytes) }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val drawable = bitmap?.let { BitmapDrawable(context.resources, it) }
                host.post {
                    if (generation == requestGeneration.get() && state.wallpaperMode == DesktopWallpaperMode.Remote) {
                        showDrawable(drawable ?: builtInWallpaper(), state.wallpaperCrossfadeMs)
                    }
                    scheduleRemoteRefresh()
                }
            } else {
                host.post {
                    if (generation == requestGeneration.get() && state.wallpaperMode == DesktopWallpaperMode.Remote && !remoteCache.isFile) {
                        showDrawable(builtInWallpaper(), state.wallpaperCrossfadeMs)
                    }
                    scheduleRemoteRefresh()
                }
            }
        }
    }

    private fun scheduleRemoteRefresh() {
        host.removeCallbacks(refreshRunnable)
        if (state.wallpaperMode != DesktopWallpaperMode.Remote || state.wallpaperUrl.isBlank()) return
        host.postDelayed(refreshRunnable, state.wallpaperRefreshMinutes.coerceIn(1, 1440) * 60_000L)
    }

    private fun download(url: String): ByteArray {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 14_000
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val declared = connection.contentLengthLong
            require(declared <= MAX_REMOTE_BYTES || declared < 0) { "Remote wallpaper exceeds ${MAX_REMOTE_BYTES / 1024 / 1024} MiB" }
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(if (declared in 1..Int.MAX_VALUE) declared.toInt() else 512 * 1024)
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= MAX_REMOTE_BYTES) { "Remote wallpaper exceeds ${MAX_REMOTE_BYTES / 1024 / 1024} MiB" }
                    output.write(buffer, 0, read)
                }
                return output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun decodeUri(uri: Uri): Drawable? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri))
    } else {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream)?.let { BitmapDrawable(context.resources, it) }
        }
    }

        private fun publishMonetSeed(drawable: Drawable) {
        val bitmap = Bitmap.createBitmap(MONET_SAMPLE_SIZE, MONET_SAMPLE_SIZE, Bitmap.Config.ARGB_8888)
        val oldBounds = Rect(drawable.bounds)
        drawable.setBounds(0, 0, MONET_SAMPLE_SIZE, MONET_SAMPLE_SIZE)
        drawable.draw(Canvas(bitmap))
        drawable.setBounds(oldBounds)
        val pixels = IntArray(MONET_SAMPLE_SIZE * MONET_SAMPLE_SIZE)
        bitmap.getPixels(pixels, 0, MONET_SAMPLE_SIZE, 0, 0, MONET_SAMPLE_SIZE, MONET_SAMPLE_SIZE)
        bitmap.recycle()
        val seed = DesktopCoreNative.monetSeedFromPixels(pixels)
        onMonetSeedChanged(seed)
    }

        private fun showDrawable(drawable: Drawable, durationMs: Int) {
        host.visibility = View.VISIBLE
        host.alpha = 1f
        back.animate().cancel()
        front.animate().cancel()

        if (front.drawable == null) {
            front.setImageDrawable(drawable)
            front.alpha = 1f
            back.setImageDrawable(null)
            back.alpha = 0f
        } else {
            back.setImageDrawable(drawable)
            back.alpha = 0f
            val duration = if (AppMotion.reducedMotion(context)) 0L else durationMs.coerceIn(120, 1500).toLong()
            back.animate().alpha(1f).setDuration(duration).start()
            front.animate().alpha(0f).setDuration(duration).withEndAction { front.setImageDrawable(null) }.start()
            val oldFront = front
            front = back
            back = oldFront
        }

        runCatching { publishMonetSeed(drawable) }
            .onFailure { Log.w(TAG, "Wallpaper color seed extraction failed", it) }
    }

        private companion object {
        const val TAG = "AndroiddesktopWallpaper"
        const val MAX_REMOTE_BYTES = 24 * 1024 * 1024
        const val MONET_SAMPLE_SIZE = 48
    }
}
