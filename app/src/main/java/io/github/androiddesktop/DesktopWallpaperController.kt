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
    private var renderSettings = WallpaperRenderSettings.Default
    private var resumed = false
    internal var overviewChanged: (() -> Unit)? = null
    /** 视频/HTML 壁纸是独立展示层，与图片层互斥，切走时立即释放解码器或 WebView 时钟。 */
    private var videoWallpaper: DesktopVideoWallpaperView? = null
    private var htmlWallpaper: DesktopHtmlWallpaperView? = null
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "AndroiddesktopWallpaper").apply { isDaemon = true }
    }
            private val requestGeneration = AtomicLong(0L)
    private var motion: android.animation.ValueAnimator? = null
    private var pending: Drawable? = null
    private val remoteCache = File(context.filesDir, "wallpaper/remote-last.img")
    /** 数据包壁纸覆盖来源：filesDir/datapacks/versions/<version>/wallpaper/default.*。 */
    private val dataPacks = DataPackUpdater(context)
    /** 已解码的数据包壁纸位图缓存，key 由文件路径 + 大小 + mtime 组成，版本切换后自动失效。 */
    private var packWallpaperKey: String? = null
    private var packWallpaperBitmap: Bitmap? = null
    private var packWallpaperLoadingKey: String? = null
    /** 解码失败过的 key：同一坏图不重复排队解码，直到文件变化（key 变化）。 */
    private var packWallpaperFailedKey: String? = null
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

    /**
     * 应用壁纸配置。[renderSettings] 由调用方从 DesktopCustomization 组装；
     * 缺省时沿用默认渲染参数，保证旧调用点（只传 customization）继续编译。
     */
    fun apply(
        customization: DesktopCustomization,
        renderSettings: WallpaperRenderSettings = WallpaperRenderSettings.Default,
    ) {
        state = customization
        this.renderSettings = renderSettings.sanitized()
        host.removeCallbacks(remoteRefreshRunnable)
        host.removeCallbacks(localRotationRunnable)
        val generation = requestGeneration.incrementAndGet()
        when (customization.wallpaperMode) {
            DesktopWallpaperMode.BuiltIn -> {
                releaseRichWallpaper()
                showDrawable(builtInWallpaper(), customization.wallpaperCrossfadeMs)
            }
            DesktopWallpaperMode.Local -> {
                loadLocalSelection(generation)
                scheduleLocalRotation()
            }
            DesktopWallpaperMode.Remote -> {
                releaseRichWallpaper()
                loadRemoteCache(generation)
                loadRemote(generation)
            }
        }
    }

    fun dispose() {
        stopTransition()
        host.removeCallbacks(remoteRefreshRunnable)
        host.removeCallbacks(localRotationRunnable)
        requestGeneration.incrementAndGet()
        releaseRichWallpaper()
        executor.shutdownNow()
    }

    /** 渲染参数变更时全量下发：图片层直接重套，视频/HTML 走各自 setRenderSettings。 */
    fun setRenderSettings(renderSettings: WallpaperRenderSettings) {
        val normalized = renderSettings.sanitized()
        if (normalized == this.renderSettings) return
        this.renderSettings = normalized
        normalized.applyToView(front)
        normalized.applyToView(back)
        videoWallpaper?.setRenderSettings(normalized)
        htmlWallpaper?.setRenderSettings(normalized)
        overviewChanged?.invoke()
    }

    /** 桌面可见时恢复视频/HTML 壁纸（图片壁纸无需 resume）。 */
    fun onResume() {
        resumed = true
        videoWallpaper?.play()
        htmlWallpaper?.play()
    }

    /** 桌面不可见（切换应用、锁屏、Activity onPause）时立即释放解码器与 WebView 时钟。 */
    fun onPause() {
        resumed = false
        videoWallpaper?.pause()
        htmlWallpaper?.pause()
    }

    private fun hideImageLayers() {
        stopTransition()
        front.alpha = 0f
        back.alpha = 0f
        front.setImageDrawable(null)
        back.setImageDrawable(null)
    }

    private fun releaseVideoWallpaper() {
        val video = videoWallpaper ?: return
        videoWallpaper = null
        video.pause()
        video.dispose()
        host.removeView(video)
    }

    private fun releaseHtmlWallpaper() {
        val html = htmlWallpaper ?: return
        htmlWallpaper = null
        html.pause()
        html.dispose()
        host.removeView(html)
    }

    /** 切到图片/内置/远程壁纸或退出时统一清掉视频与 HTML 层。 */
    private fun releaseRichWallpaper() {
        releaseVideoWallpaper()
        releaseHtmlWallpaper()
        front.alpha = 1f
    }

    private fun wallpaperView(): ImageView = WallpaperImageView(context).apply {
        observeWallpaperClock()
        scaleType = ImageView.ScaleType.CENTER_CROP
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * 内置壁纸入口：数据包提供覆盖图时优先使用，否则回退 主题波浪。
     * 解码放在单线程 executor 上，命中缓存时直接返回，避免主线程读大图。
     */
    private fun builtInWallpaper(): Drawable =
        packagedWallpaper() ?: DesktopWallpaperDrawable()

    /**
     * 读取数据包壁纸覆盖 wallpaper/default.png|jpg|webp。
     * 首次未命中缓存时返回 null（调用方先回退内置壁纸）并在后台解码，
     * 解码完成后若仍处内置壁纸模式则立即用新图做一次交叉淡入。
     */
    private fun packagedWallpaper(): Drawable? {
        val file = packWallpaperFile() ?: return null
        val key = packWallpaperKeyOf(file) ?: return null
        // 每次新建 BitmapDrawable，避免同一 Drawable 实例被两张 ImageView（交叉淡入）共享。
        if (packWallpaperKey == key) return packWallpaperBitmap?.let { BitmapDrawable(context.resources, it) }
        if (packWallpaperFailedKey == key) return null
        if (packWallpaperLoadingKey != key) {
            packWallpaperLoadingKey = key
            executor.execute {
                val bitmap = runCatching { decodePackBitmap(file) }
                    .onFailure { Log.w(TAG, "Data pack wallpaper decode failed: ${file.absolutePath}", it) }
                    .getOrNull()
                val drawable = bitmap?.let { BitmapDrawable(context.resources, it) }
                // 在后台线程校验覆盖文件是否已被切版本替换，避免主线程做文件 IO。
                val stillCurrent = drawable != null && packWallpaperKeyOf(packWallpaperFile()) == key
                host.post {
                    // 成功才写位图缓存；失败记 failedKey，同一坏图不反复重试（文件变化后 key 变化会重试）。
                    if (drawable != null) {
                        packWallpaperKey = key
                        packWallpaperBitmap = bitmap
                        packWallpaperFailedKey = null
                    } else {
                        packWallpaperFailedKey = key
                    }
                    if (packWallpaperLoadingKey == key) packWallpaperLoadingKey = null
                    // 用“当前生效覆盖文件是否仍是这张图”替代 generation 判断：切版本后旧图不会误显示。
                    if (stillCurrent && drawable != null) {
                        when {
                            state.wallpaperMode == DesktopWallpaperMode.BuiltIn ->
                                showDrawable(drawable, state.wallpaperCrossfadeMs)
                            state.wallpaperMode == DesktopWallpaperMode.Local && localSelectionIsBuiltIn() ->
                                showDrawable(drawable, state.wallpaperCrossfadeMs)
                        }
                    }
                }
            }
        }
        return null
    }

    /** 当前生效版本里存在的壁纸覆盖文件（png 优先，其次 jpg / webp）。 */
    private fun packWallpaperFile(): File? =
        PACK_WALLPAPER_PATHS.firstNotNullOfOrNull { dataPacks.activeOverrideFor(it) }

    /** 缓存 key：路径 + 大小 + mtime，切版本或替换同名文件都会失效。 */
    private fun packWallpaperKeyOf(file: File?): String? =
        file?.let { "${it.absolutePath}:${it.length()}:${it.lastModified()}" }

    /** 数据包壁纸解码：先探尺寸再按 2 的幂降采样到 2560px 以内，避免超大图在主界面 OOM。 */
    private fun decodePackBitmap(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_PACK_WALLPAPER_EDGE) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** 本地壁纸当前轮次是否选中的是内置壁纸（此时才应被数据包覆盖图替换）。 */
    private fun localSelectionIsBuiltIn(): Boolean {
        val (candidates, _) = currentLocalCandidates()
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
        return candidates[index.coerceIn(0, candidates.lastIndex)] == BUILT_IN_WALLPAPER_ID
    }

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
                releaseRichWallpaper()
                showDrawable(builtInWallpaper(), state.wallpaperCrossfadeMs)
            }
            return
        }
        val uri = Uri.parse(selectedId)
        // SAF 返回的 content:// 往往没有扩展名，必须优先用 MIME 判定，否则视频 / HTML 会被当成图片。
        val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        when (WallpaperSourceKind.of(selectedId, mimeType)) {
            WallpaperSourceKind.Video -> {
                showVideoWallpaper(selectedId, uri, generation)
                return
            }
            WallpaperSourceKind.Html -> {
                showHtmlWallpaper(selectedId, uri, generation)
                return
            }
            WallpaperSourceKind.Image -> Unit
        }
        releaseRichWallpaper()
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

    /** 视频壁纸：建立/复用 TextureView 播放器，立即释放图片层。 */
    private fun showVideoWallpaper(selectedId: String, uri: Uri, generation: Long) {
        if (generation != requestGeneration.get() || state.wallpaperMode != DesktopWallpaperMode.Local) return
        hideImageLayers()
        releaseHtmlWallpaper()
        val video = videoWallpaper ?: DesktopVideoWallpaperView(context).also { created ->
            host.addView(
                created,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            videoWallpaper = created
        }
        video.visibility = View.VISIBLE
        video.setSource(uri, renderSettings, muted = true)
        if (resumed) video.play() else video.pause()
        overviewChanged?.invoke()
        Log.i(TAG, "video wallpaper selected id=$selectedId")
    }

    /** HTML 壁纸：透明 WebView 铺满，暂停视频与图片层。 */
    private fun showHtmlWallpaper(selectedId: String, uri: Uri, generation: Long) {
        if (generation != requestGeneration.get() || state.wallpaperMode != DesktopWallpaperMode.Local) return
        releaseVideoWallpaper()
        hideImageLayers()
        val html = htmlWallpaper ?: DesktopHtmlWallpaperView(context).also { created ->
            host.addView(
                created,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            htmlWallpaper = created
        }
        html.visibility = View.VISIBLE
        html.setSource(uri)
        html.setRenderSettings(renderSettings)
        if (resumed) html.play() else html.pause()
        overviewChanged?.invoke()
        Log.i(TAG, "html wallpaper selected id=$selectedId")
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

    internal fun overviewImage(scale: WallpaperScaleMode): Drawable {
        // Preserve independent still-image framing when it differs from the desktop.
        if (videoWallpaper == null && htmlWallpaper == null &&
            (scale != renderSettings.scaleMode || renderSettings.blurRadiusDp != 0)) {
            return front.drawable?.constantState?.newDrawable(context.resources)?.mutate()
                ?: DesktopWallpaperDrawable()
        }
        val target = host.parent as eightbitlab.com.blurview.BlurTarget
        return eightbitlab.com.blurview.WallpaperLayerDrawable(target)
    }

    fun currentImageSeed(): Int? {
        if (videoWallpaper != null || htmlWallpaper != null) return null
        val drawable = front.drawable ?: return null
        if (drawable is DesktopWallpaperDrawable) return null
        return sampleMonetSeed(drawable)
    }

    private fun sampleMonetSeed(drawable: Drawable): Int {
        val bitmap = Bitmap.createBitmap(MONET_SAMPLE_SIZE, MONET_SAMPLE_SIZE, Bitmap.Config.ARGB_8888)
        val oldBounds = Rect(drawable.bounds)
        drawable.setBounds(0, 0, MONET_SAMPLE_SIZE, MONET_SAMPLE_SIZE)
        drawable.draw(Canvas(bitmap))
        drawable.setBounds(oldBounds)
        val pixels = IntArray(MONET_SAMPLE_SIZE * MONET_SAMPLE_SIZE)
        bitmap.getPixels(pixels, 0, MONET_SAMPLE_SIZE, 0, 0, MONET_SAMPLE_SIZE, MONET_SAMPLE_SIZE)
        bitmap.recycle()
        return DesktopCoreNative.monetSeedFromPixels(pixels)
    }

    internal fun updateTransitions(value: DesktopCustomization) {
        state = state.copy(wallpaperTransitions = value.wallpaperTransitions,
            wallpaperCrossfadeMs = value.wallpaperCrossfadeMs)
        if (value.wallpaperCrossfadeMs == 0 || value.wallpaperTransitions.effect == PaperEffect.None) {
            motion?.end()
        }
    }

    private fun stopTransition() {
        pending = null
        motion?.removeAllListeners()
        motion?.cancel()
        motion = null
        front.alpha = 1f
        back.alpha = 0f
        back.setImageDrawable(null)
        renderSettings.applyToView(front)
        renderSettings.applyToView(back)
    }

    private fun showDrawable(drawable: Drawable, durationMs: Int) {
        if (motion != null) {
            pending = drawable
            return
        }
        host.visibility = View.VISIBLE
        host.alpha = 1f
        if (videoWallpaper != null) releaseVideoWallpaper()
        if (htmlWallpaper != null) releaseHtmlWallpaper()
        val config = state.wallpaperTransitions
        val effect = config.pick()
        val immediate = front.drawable == null || durationMs <= 0 || effect == PaperEffect.None ||
            AppMotion.reducedMotion(context)
        if (immediate) {
            front.setImageDrawable(drawable)
            renderSettings.applyToView(front)
            front.alpha = 1f
        } else {
            val outgoing = front
            val incoming = back
            incoming.setImageDrawable(drawable)
            incoming.bringToFront()
            renderSettings.applyToView(incoming)
            outgoing.alpha = 1f
            incoming.alpha = 0f
            front = incoming
            back = outgoing
            val shader = if (Build.VERSION.SDK_INT >= 33 && effect != PaperEffect.Fade && host.isHardwareAccelerated)
                WallpaperMask(incoming, outgoing, effect, renderSettings) else null
            val animation = android.animation.ValueAnimator.ofFloat(0f, 1f)
            motion = animation
            animation.duration = durationMs.toLong()
            animation.interpolator = android.view.animation.LinearInterpolator()
            animation.addUpdateListener {
                val elapsed = kotlin.math.round(it.animatedFraction.toDouble() * durationMs)
                val p = config.easing.sample(context, elapsed / durationMs).toFloat()
                if (Build.VERSION.SDK_INT >= 33 && shader != null) {
                    shader.render(p)
                    incoming.alpha = 1f
                } else incoming.alpha = p
            }
            animation.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    val next = pending
                    stopTransition()
                    if (next != null) showDrawable(next, state.wallpaperCrossfadeMs)
                }
            })
            animation.start()
        }

        overviewChanged?.invoke()
        // The generated palette already depends on the theme. Never feed it back into Monet.
        if (drawable is DesktopWallpaperDrawable) return
        runCatching { onMonetSeedChanged(sampleMonetSeed(drawable)) }
            .onFailure { Log.w(TAG, "Wallpaper color seed extraction failed", it) }
    }

        private companion object {
        const val TAG = "AndroiddesktopWallpaper"
                const val MAX_REMOTE_BYTES = 24 * 1024 * 1024
        const val MONET_SAMPLE_SIZE = 48
        const val MILLIS_PER_MINUTE = 60_000L
        const val MAX_PACK_WALLPAPER_EDGE = 2560
        val PACK_WALLPAPER_PATHS = listOf(
            "wallpaper/default.png",
            "wallpaper/default.jpg",
            "wallpaper/default.webp",
        )
    }
}

/** 本地壁纸源类型：按 URI 扩展名（或 MIME 片段）判定，远程图片仍走图片分支。 */
enum class WallpaperSourceKind {
    Image,
    Video,
    Html,
    ;

    companion object {
        private val VIDEO_EXT = setOf("mp4", "webm", "mkv", "mov", "m4v", "3gp", "avi")
        private val HTML_EXT = setOf("html", "htm", "xhtml")

        /**
         * 判定壁纸来源。
         *
         * SAF(OpenMultipleDocuments) 选出的 `content://.../document/video:123` 这类 URI 通常没有文件扩展名，
         * 仅靠扩展名会一律落到 Image 分支，导致视频 / HTML 壁纸「选了但不动」。因此优先用
         * ContentResolver 提供的 MIME 类型判定，MIME 缺失时才回退扩展名。
         */
        fun of(uri: String, mimeType: String? = null): WallpaperSourceKind {
            val mime = mimeType?.lowercase(java.util.Locale.ROOT).orEmpty()
            if (mime.startsWith("video/")) return Video
            if (mime.startsWith("text/html") || mime.startsWith("application/xhtml")) return Html
            val path = uri.substringBefore('#').substringBefore('?')
            val extension = path.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
            return when {
                extension in VIDEO_EXT -> Video
                extension in HTML_EXT -> Html
                else -> Image
            }
        }
    }
}
