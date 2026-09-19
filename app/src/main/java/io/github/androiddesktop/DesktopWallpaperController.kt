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
import java.util.Calendar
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
    private val renderGeneration = AtomicLong(0L)
    private val remoteCache = File(context.filesDir, "wallpaper/remote-last.img")
    private val remoteRefreshRunnable = Runnable {
        loadRemote(requestGeneration.incrementAndGet())
    }
    private val localRotationRunnable = Runnable {
        val generation = requestGeneration.incrementAndGet()
        loadLocalSelection(generation)
        scheduleLocalRotation()
    }

    init {
        host.addView(primary, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        host.addView(secondary, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

            fun apply(customization: DesktopCustomization) {
        state = customization
        host.removeCallbacks(remoteRefreshRunnable)
        host.removeCallbacks(localRotationRunnable)
        val generation = requestGeneration.incrementAndGet()
        when (customization.wallpaperMode) {
            DesktopWallpaperMode.BuiltIn -> showDrawable(builtInWallpaper(), customization.wallpaperCrossfadeMs)
            DesktopWallpaperMode.Local -> {
                loadLocalSelection(generation)
                scheduleLocalRotation()
            }
            DesktopWallpaperMode.Remote -> {
                loadRemoteCache(generation)
                loadRemote(generation)
            }
        }
    }

    fun dispose() {
        host.removeCallbacks(remoteRefreshRunnable)
        host.removeCallbacks(localRotationRunnable)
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
    private fun loadLocalSelection(generation: Long) {
        val (candidates, period) = currentLocalCandidates()
        val epochMinute = System.currentTimeMillis() / MILLIS_PER_MINUTE
        val index = if (state.wallpaperRotationEnabled && candidates.size > 1) {
            DesktopCoreNative.wallpaperRotationIndex(
                itemCount = candidates.size,
                intervalMinutes = state.wallpaperRefreshMinutes,
                epochMinute = epochMinute,
            )
        } else {
            0
        }
        val selectedId = candidates[index.coerceIn(0, candidates.lastIndex)]
        Log.i(
            TAG,
            "selection id=$selectedId period=$period candidates=${candidates.size} rotation=${state.wallpaperRotationEnabled}",
        )
        if (selectedId == BUILT_IN_WALLPAPER_ID) {
            if (generation == requestGeneration.get() && state.wallpaperMode == DesktopWallpaperMode.Local) {
                showDrawable(builtInWallpaper(), state.wallpaperCrossfadeMs)
            }
            return
        }
        val uri = Uri.parse(selectedId)
        executor.execute {
            val drawable = runCatching { decodeUri(uri) }
                .onFailure { Log.w(TAG, "Local wallpaper decode failed", it) }
                .getOrNull()
            host.post {
                if (generation == requestGeneration.get() && state.wallpaperMode == DesktopWallpaperMode.Local) {
                    showDrawable(drawable ?: builtInWallpaper(), state.wallpaperCrossfadeMs)
                }
            }
        }
    }

    private fun currentLocalCandidates(): Pair<List<String>, Int> {
        val all = (listOf(BUILT_IN_WALLPAPER_ID) + state.wallpaperUris).distinct()
        fun subset(value: List<String>): List<String> = value.filter { it in all }.distinct()
        val active = state.wallpaperActiveUri.takeIf { it in all }
            ?: state.wallpaperUris.firstOrNull()
            ?: BUILT_IN_WALLPAPER_ID
        val period = if (state.wallpaperDayNightEnabled) {
            DesktopCoreNative.wallpaperDayPeriodId(
                state.wallpaperDayStartHour,
                state.wallpaperNightStartHour,
                Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            )
        } else {
            -1
        }
        val periodItems = when (period) {
            0 -> subset(state.wallpaperDayUris)
            1 -> subset(state.wallpaperNightUris)
            else -> emptyList()
        }
        val rotationItems = subset(state.wallpaperRotationUris)
        val candidates = when {
            state.wallpaperDayNightEnabled && periodItems.isNotEmpty() -> periodItems
            state.wallpaperRotationEnabled && rotationItems.isNotEmpty() -> rotationItems
            else -> listOf(active)
        }
        return candidates.ifEmpty { listOf(BUILT_IN_WALLPAPER_ID) } to period
    }

    private fun scheduleLocalRotation() {
        host.removeCallbacks(localRotationRunnable)
        if (state.wallpaperMode != DesktopWallpaperMode.Local) return
        val delays = mutableListOf<Long>()
        val candidates = currentLocalCandidates().first
        if (state.wallpaperRotationEnabled && candidates.size > 1) {
            val intervalMs = state.wallpaperRefreshMinutes.toLong() * MILLIS_PER_MINUTE
            val now = System.currentTimeMillis()
            delays += intervalMs - (now % intervalMs)
        }
        if (state.wallpaperDayNightEnabled) {
            delays += millisUntilNextDayNightBoundary()
        }
        val delay = delays.minOrNull() ?: return
        host.postDelayed(localRotationRunnable, delay.coerceAtLeast(1_000L))
    }

    private fun millisUntilNextDayNightBoundary(): Long {
        val now = Calendar.getInstance()
        fun untilHour(hour: Int): Long {
            val target = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
            }
            return (target.timeInMillis - now.timeInMillis).coerceAtLeast(1_000L)
        }
        return minOf(untilHour(state.wallpaperDayStartHour), untilHour(state.wallpaperNightStartHour))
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
                host.removeCallbacks(remoteRefreshRunnable)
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
                host.removeCallbacks(remoteRefreshRunnable)
        if (state.wallpaperMode != DesktopWallpaperMode.Remote || state.wallpaperUrl.isBlank()) return
                host.postDelayed(remoteRefreshRunnable, state.wallpaperRefreshMinutes.toLong() * MILLIS_PER_MINUTE)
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
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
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
        val transition = renderGeneration.incrementAndGet()
        back.animate().cancel()
        front.animate().cancel()

        if (front.drawable == null) {
            front.setImageDrawable(drawable)
            front.alpha = 1f
            back.setImageDrawable(null)
            back.alpha = 0f
        } else {
            val outgoing = front
            val incoming = back
            incoming.setImageDrawable(drawable)
            incoming.alpha = 0f
            val duration = if (AppMotion.reducedMotion(context)) 0L else durationMs.coerceIn(120, 1500).toLong()
            incoming.animate().alpha(1f).setDuration(duration).start()
            outgoing.animate()
                .alpha(0f)
                .setDuration(duration)
                .withEndAction {
                    if (transition == renderGeneration.get() && back === outgoing) {
                        outgoing.setImageDrawable(null)
                        outgoing.alpha = 0f
                    }
                }
                .start()
            front = incoming
            back = outgoing
        }

        runCatching { publishMonetSeed(drawable) }
            .onFailure { Log.w(TAG, "Wallpaper color seed extraction failed", it) }
    }

        private companion object {
        const val TAG = "AndroiddesktopWallpaper"
                const val MAX_REMOTE_BYTES = 24 * 1024 * 1024
        const val MONET_SAMPLE_SIZE = 48
        const val MILLIS_PER_MINUTE = 60_000L
    }
}
