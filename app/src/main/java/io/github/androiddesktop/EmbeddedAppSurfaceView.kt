package io.github.androiddesktop

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hosts an arbitrary third-party app through a shell-owned VirtualDisplay.
 *
 * The privileged core owns the real display and AVC encoder. Display flags follow its actual
 * permissions: trusted displays use independent focus/group features; shell identities without
 * ADD_TRUSTED_DISPLAY create public own-content displays and report trusted=false. Launch is
 * accepted only after the requested task and a rendered frame are observed on that display.
 */
class EmbeddedAppSurfaceView(
    context: Context,
        private val targetPackage: String,
        private val windowRoute: DesktopWindowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
    private val privilegeChannel: DesktopPrivilegeChannel = DesktopPrivilegeChannel.Auto,
    private val targetUserId: Int = android.os.Process.myUid() / 100_000,
    initialDensityDpi: Int = DESKTOP_CONTENT_DENSITY_DPI,
    initialFontScale: Float = 1f,
    private val onState: (State) -> Unit,

) : FrameLayout(context), SurfaceHolder.Callback {

        data class State(
        val displayId: Int?,
        val coreConnected: Boolean,
        val launched: Boolean,
        val message: String,
        val displayCreateMs: Double? = null,
        val sessionReadyMs: Double? = null,
        val terminalFailure: Boolean = false,
        val foregroundResumeMs: Double? = null,
    )

    private data class TouchInput(
        val displayId: Int,
        val action: Int,
        val x: Int,
        val y: Int,
        val downTimeMs: Long,
        val eventTimeMs: Long,
    )

    private val coreClient = PrivilegedCoreClient(context)

    private val mainHandler = Handler(Looper.getMainLooper())
    /**
     * 内嵌窗口的虚拟显示器密度，也就是窗口里的「内容 DPI」。
     *
     * 这里刻意不跟随本机密度，也不跟随 App 自身的 UI 缩放：手机密度普遍 400~600dpi，
     * 同样的像素在 416dpi 下只有 468×383dp，App 会按小屏手机排版，字和控件都巨大。
     * 桌面窗口要模仿电脑显示器——160dpi 下 1dp = 1px，1218×996 的窗口就是
     * 1218×996dp 的逻辑桌面，App 走大屏/平板排版，内容比例和 PC 一致。
     */
    private var sessionDensityDpi = initialDensityDpi
    private var sessionFontScale = initialFontScale
    private val surfaceView = SurfaceView(context)
    private val launchPlaceholder = FrameLayout(context)
    private val launchIconView = ImageView(context)
    private val snapshotView = ImageView(context)
    private val frameCache = WindowFrameCache.session(DesktopCoreNative.desktopAppIdentity(targetPackage, targetUserId))
    @Volatile private var foregroundRequested = true
    @Volatile private var renderingGeneration = 0L
    private var renderingSuspended = false
    private var backgroundSuspendRunnable: Runnable? = null

        @Volatile private var released = false
    @Volatile private var startInFlight = false
    @Volatile private var resizeInFlight = false
    private var resizeRunnable: Runnable? = null
    @Volatile private var coreRecoveryAttempted = false
    private var sessionInfo: PrivilegedCoreClient.TrustedDisplayInfo? = null

    private var decoder: TrustedDisplayDecoder? = null
    private var decoderGeneration = 0L
    private val codecOwnership = Any()
    private val debugLogging = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private var confirmedDecoderGeneration = -1L
    private var confirmedRenderingGeneration = -1L
    private var sessionStartNanos = 0L
    private var initialReadyMs: Double? = null
    private var foregroundResumeStartNanos = 0L
    private var lastForegroundResumeMs: Double? = null
        private var lastDisplayCreateMs: Double? = null
    private var launchAccepted = false
    private var lastLaunchResponse = ""
    private var decodedFrameSeen = false
    private var firstFrameDecoderRecoveryAttempts = 0
        private var firstFrameRelaunchAttempts = 0
    private var firstFrameRelaunchEvents = 0
    private var outerWidth = 0
    private var outerHeight = 0
    /** Actual fitted Surface size. Touch events arrive in this coordinate space. */
    private var lastViewWidth = 0
    private var lastViewHeight = 0
            private val touchQueueLock = Any()
    private val touchQueue = ArrayDeque<TouchInput>()
    private var touchDrainScheduled = false





    @Volatile
    var currentState: State = State(null, false, false, "等待 Surface")
        private set

    init {
                setBackgroundColor(Color.BLACK)
        clipChildren = true
        isFocusable = true
        isFocusableInTouchMode = true
        surfaceView.setZOrderOnTop(false)
        surfaceView.holder.setFormat(PixelFormat.RGBA_8888)
        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { _, event ->
            forwardTouch(event)
            true
        }
        addView(surfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        launchPlaceholder.apply {
            val nightMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            setBackgroundColor(if (nightMode == android.content.res.Configuration.UI_MODE_NIGHT_YES) Color.BLACK else Color.WHITE)
            alpha = 1f
            visibility = View.VISIBLE
            contentDescription = "androiddesktop-startup-placeholder"
            isClickable = false
            isFocusable = false
        }
        launchIconView.apply {
            setImageDrawable(
                runCatching { context.packageManager.getApplicationIcon(targetPackage) }.getOrNull()
                    ?: context.getDrawable(android.R.drawable.sym_def_app_icon),
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "androiddesktop-startup-icon-$targetPackage"
        }
        launchPlaceholder.addView(
            launchIconView,
            LayoutParams(dp(72), dp(72), Gravity.CENTER),
        )
        snapshotView.scaleType = ImageView.ScaleType.FIT_CENTER
        launchPlaceholder.addView(snapshotView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(launchPlaceholder, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (sessionInfo == null) sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        if (Build.VERSION.SDK_INT >= 30) {
            val hostRefreshRate = display?.refreshRate ?: 0f
            if (hostRefreshRate > 0f) {
                runCatching { holder.surface.setFrameRate(hostRefreshRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) }
            }
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        lastViewWidth = width.coerceAtLeast(1)
        lastViewHeight = height.coerceAtLeast(1)
        if (sessionStartNanos == 0L) sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        val existing = sessionInfo
        when {
            existing == null && !startInFlight -> {
                val requested = requestedSize()
                startTrustedSession(requested[0], requested[1])
            }
            existing != null -> {
                if (decoder == null && !renderingSuspended && (foregroundRequested || !launchAccepted)) startDecoder(existing, "reused display after Surface recreation")
            }
        }

    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        outerWidth = width
        outerHeight = height
        surfaceView.requestLayout()
        if (launchAccepted && sessionInfo != null) scheduleTrustedResize(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val info = sessionInfo ?: return
        val areaLeft = paddingLeft
        val areaTop = paddingTop
        val areaWidth = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        val areaHeight = (height - paddingTop - paddingBottom).coerceAtLeast(1)
        val fit = minOf(
            areaWidth.toFloat() / info.width.coerceAtLeast(1),
            areaHeight.toFloat() / info.height.coerceAtLeast(1),
        )
        val fittedWidth = (info.width * fit).roundToInt().coerceIn(1, areaWidth)
        val fittedHeight = (info.height * fit).roundToInt().coerceIn(1, areaHeight)
        val fittedLeft = areaLeft + (areaWidth - fittedWidth) / 2
        val fittedTop = areaTop + (areaHeight - fittedHeight) / 2
        surfaceView.layout(fittedLeft, fittedTop, fittedLeft + fittedWidth, fittedTop + fittedHeight)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        detachDecoderForSurfaceLoss()
    }


    fun releaseSession() {
        if (released) return
        released = true
        frameCache.unbind(snapshotView)
        surfaceView.holder.removeCallback(this)
        stopActiveSession(permanent = true)
    }

    /**
     * Resume a window that was created before the privileged CORE became available.
     *
     * Authorization may complete after this SurfaceView already reported a non-core terminal
     * state. SurfaceHolder does not necessarily emit another surfaceChanged callback, so the
     * pending app window needs one explicit retry edge when the CORE becomes ready.
     */
    fun retryAfterCoreReady(): Boolean {
        if (released || startInFlight || sessionInfo != null) return false
        val state = currentState
        if (state.launched || state.coreConnected) return false

        val requested = requestedSize()
        if (!surfaceView.holder.surface.isValid || requested[0] <= 0 || requested[1] <= 0) {
            publish(
                State(
                    displayId = null,
                    coreConnected = true,
                    launched = false,
                    message = "特权 CORE 已就绪，等待显示 Surface 恢复后继续启动 $targetPackage…",
                ),
            )
            return false
        }

        startTrustedSession(requested[0], requested[1])
        return true
    }

    fun onCoreStartupFailed(detail: String) {
        if (released || sessionInfo != null || currentState.coreConnected || currentState.launched) return
        postTerminal(detail, coreConnected = false)
    }

    private fun startTrustedSession(viewWidth: Int, viewHeight: Int) {
        if (released || startInFlight || !surfaceView.holder.surface.isValid) return
        startInFlight = true
        showLaunchPlaceholder()
        launchAccepted = false
        lastLaunchResponse = ""
        decodedFrameSeen = false
        firstFrameDecoderRecoveryAttempts = 0
        firstFrameRelaunchAttempts = 0
        sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        initialReadyMs = null
        foregroundResumeStartNanos = 0L
        lastForegroundResumeMs = null
        publish(State(null, false, false, "正在验证 uid=2000 shell core…"))

        val requestedWidth = alignEven(viewWidth.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedHeight = alignEven(viewHeight.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedFps = (display?.refreshRate ?: DEFAULT_FPS.toFloat())
            .roundToInt()
            .coerceIn(MIN_FPS, MAX_FPS)

        CoreIoDispatcher.executeDisplay {
            val coreStatus = ensureShellCore()
            if (!coreStatus.ready) {
                val bridge = ShizukuCoreBridge.get(context)
                if (bridge.coreStartPending()) {
                    post {
                        startInFlight = false
                        if (released) return@post
                        publish(State(null, false, false, "CORE 启动仍在继续 · ${coreStatus.detail}"))
                        // Settlement may arrive while this UI commit is queued. Do not lose its
                        // retry edge merely because startInFlight was true when it was delivered.
                        if (!bridge.coreStartPending()) retryAfterCoreReady()
                    }
                    return@executeDisplay
                }
                postTerminal("可信显示无法启动：${coreStatus.detail}", coreConnected = false)
                return@executeDisplay
            }
            if (released) {
                startInFlight = false
                return@executeDisplay
            }

            val createStart = SystemClock.elapsedRealtimeNanos()
            val created = runCatching {
                coreClient.createTrustedDisplay(
                    requestedWidth,
                    requestedHeight,
                    sessionDensityDpi.coerceIn(80, 1000),
                    requestedFps,
                )
            }.getOrElse { error ->
                postTerminal(
                    "shell core 可信 VirtualDisplay 创建异常：${error.javaClass.simpleName}: ${error.message.orEmpty()} · ${coreStatus.detail}",
                    coreConnected = true,
                )
                return@executeDisplay
            }
            val createMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - createStart)
            val info = created.info
            if (!created.success || info == null) {
                postTerminal(
                    "shell core 可信 VirtualDisplay 创建失败：${created.response} · ${coreStatus.detail}",
                    coreConnected = true,
                )
                return@executeDisplay
            }

            val profile = coreClient.setDisplayProfile(info.displayId, sessionDensityDpi, sessionFontScale)
            if (!profile.success) {
                coreClient.releaseTrustedDisplay(info.displayId)
                postTerminal("显示 DPI/文字配置失败：${profile.response}", coreConnected = true)
                return@executeDisplay
            }

            post {
                if (released || !surfaceView.holder.surface.isValid) {
                    startInFlight = false
                    CoreIoDispatcher.executeDisplay { coreClient.releaseTrustedDisplay(info.displayId) }
                    return@post
                }
                sessionInfo = info
                requestLayout()
                lastDisplayCreateMs = createMs
                publish(
                    State(
                        displayId = info.displayId,
                        coreConnected = true,
                        launched = false,
                        message = "${displayLabel(info)} · ${info.width}×${info.height}@${info.fps} · 正在连接 AVC 流…",
                        displayCreateMs = createMs,
                    ),
                )
                startDecoder(info, coreStatus.detail)
            }
        }
        }

    private fun scheduleTrustedResize(viewWidth: Int, viewHeight: Int) {
        resizeRunnable?.let(mainHandler::removeCallbacks)
        resizeRunnable = null
        if (renderingSuspended) return
        val info = sessionInfo ?: return
        if (released || !launchAccepted) return
        val requestedWidth = alignEven(viewWidth.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedHeight = alignEven(viewHeight.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        if (!requiresDisplayResize(info, requestedWidth, requestedHeight)) return
        val task = Runnable {
            resizeRunnable = null
            resizeTrustedSession(requestedWidth, requestedHeight)
        }
        resizeRunnable = task
        mainHandler.postDelayed(task, DISPLAY_RESIZE_DEBOUNCE_MS)
    }

    private fun resizeTrustedSession(requestedWidth: Int, requestedHeight: Int) {
        val previous = sessionInfo ?: return
        if (released || resizeInFlight || !foregroundRequested || renderingSuspended ||
            !launchAccepted || !surfaceView.holder.surface.isValid) return
        if (!requiresDisplayResize(previous, requestedWidth, requestedHeight)) return
        resizeInFlight = true
        val requested = requestedSize()
        val longest = maxOf(requested[0], requested[1]).coerceAtLeast(1)
        val previewRatio = minOf(1f, 640f / longest)
        capturePreviewPixels(
            (requested[0] * previewRatio).roundToInt(),
            (requested[1] * previewRatio).roundToInt(),
        ) { pixels ->
            if (released || sessionInfo?.displayId != previous.displayId || !foregroundRequested ||
                renderingSuspended || !surfaceView.holder.surface.isValid) {
                if (pixels?.callerOwned == true) pixels.bitmap.recycle()
                resizeInFlight = false
                if (!released && foregroundRequested) {
                    val requested = requestedSize()
                    scheduleTrustedResize(requested[0], requested[1])
                }
                return@capturePreviewPixels
            }
            if (pixels?.callerOwned == true) frameCache.put(pixels.bitmap)
            showLaunchPlaceholder()
            // Retire old callbacks before CORE closes the old encoder's stream.
            decoderGeneration++
            decoder?.stop()
            decoder = null
            decodedFrameSeen = false
            performTrustedResize(previous, requestedWidth, requestedHeight)
        }
    }

    private fun performTrustedResize(
        previous: PrivilegedCoreClient.TrustedDisplayInfo,
        requestedWidth: Int,
        requestedHeight: Int,
    ) {
        val requestedFps = (display?.refreshRate ?: previous.fps.toFloat())
            .roundToInt()
            .coerceIn(MIN_FPS, MAX_FPS)
        val resizeStart = SystemClock.elapsedRealtimeNanos()
        CoreIoDispatcher.executeDisplay {
            val resized = runCatching {
                coreClient.resizeTrustedDisplay(
                    displayId = previous.displayId,
                    packageName = targetPackage,
                    width = requestedWidth,
                    height = requestedHeight,
                    densityDpi = sessionDensityDpi.coerceIn(80, 1000),
                    fps = requestedFps,
                )
            }.getOrElse { error ->
                PrivilegedCoreClient.TrustedDisplayCreateResult(
                    success = false,
                    info = null,
                    response = "display resize exception ${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                )
            }
            val elapsedMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - resizeStart)
            post {
                resizeInFlight = false
                val next = resized.info
                if (released || sessionInfo?.displayId != previous.displayId) return@post
                if (!resized.success || next == null) {
                    if (foregroundRequested && !renderingSuspended && surfaceView.holder.surface.isValid) {
                        startDecoder(previous, "display resize failed; restore previous stream")
                    } else if (!foregroundRequested) {
                        suspendBackgroundRendering(previous, renderingGeneration)
                    }
                    publish(
                        currentState.copy(
                            message = "${displayLabel(previous)} 保持运行；尺寸 ${requestedWidth}×${requestedHeight} 更新失败：${resized.response}",
                            terminalFailure = false,
                        ),
                    )
                    val requested = requestedSize()
                    if (requested[0] > 0 && requested[1] > 0) {
                        val latestWidth = alignEven(requested[0].coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
                        val latestHeight = alignEven(requested[1].coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
                        if ((latestWidth != requestedWidth || latestHeight != requestedHeight) &&
                            requiresDisplayResize(previous, latestWidth, latestHeight)
                        ) {
                            scheduleTrustedResize(latestWidth, latestHeight)
                        }
                    }
                    return@post
                }

                sessionInfo = next
                requestLayout()
                lastDisplayCreateMs = elapsedMs
                decoder?.stop()
                decoder = null
                decodedFrameSeen = false
                publish(
                    currentState.copy(
                        displayId = next.displayId,
                        coreConnected = true,
                        launched = false,
                        message = "${displayLabel(next)} 原位调整为 ${next.width}×${next.height}@${next.fps} · 正在重连 AVC 并确认新尺寸首帧",
                        displayCreateMs = elapsedMs,
                        terminalFailure = false,
                    ),
                )
                if (!foregroundRequested) {
                    suspendBackgroundRendering(next, renderingGeneration)
                } else if (!renderingSuspended && surfaceView.holder.surface.isValid) {
                    startDecoder(next, "display resize to ${next.width}x${next.height}")
                }
                Log.i(
                    "AndroiddesktopPerf",
                    "displayResize display=${next.displayId} logical=${next.width}x${next.height} density=${next.densityDpi} roundTripMs=${"%.2f".format(elapsedMs)}",
                )
                val requested = requestedSize()
                if (requested[0] > 0 && requested[1] > 0) scheduleTrustedResize(requested[0], requested[1])
            }
        }
    }

    private fun requiresDisplayResize(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        requestedWidth: Int,
        requestedHeight: Int,
    ): Boolean {
        val widthDelta = abs(requestedWidth - info.width).toFloat() / info.width.coerceAtLeast(1)
        val heightDelta = abs(requestedHeight - info.height).toFloat() / info.height.coerceAtLeast(1)
        return maxOf(widthDelta, heightDelta) >= DISPLAY_RESIZE_RATIO_THRESHOLD
    }

    private fun displayLabel(info: PrivilegedCoreClient.TrustedDisplayInfo): String =
        if (info.trusted) "TRUSTED display=${info.displayId}" else "PUBLIC display=${info.displayId} (non-trusted)"

    private data class CoreStatus(val ready: Boolean, val detail: String)


    private fun ensureShellCore(): CoreStatus = synchronized(CORE_RECOVERY_LOCK) {
        val initial = coreClient.ping(500)
        if (initial.success) {
            return@synchronized CoreStatus(
                true,
                "CORE=${initial.response} · route=${DesktopCoreNative.windowRouteLabelNative(windowRoute.ordinal)} · privilege=${DesktopCoreNative.privilegeChannelLabelNative(privilegeChannel.ordinal)}",
            )
        }

        if (coreRecoveryAttempted) {
            return@synchronized CoreStatus(
                false,
                "CORE 仍不可用；本窗口已完成唯一一次 bounded recovery，拒绝重复恢复 · ${initial.response}",
            )
        }
        coreRecoveryAttempted = true

        val recovery = PrivilegedCoreRecovery.recover(
            context = context,
            privilegeChannel = privilegeChannel,
            reason = "window:$targetPackage",
        )
        if (!recovery.coreStarted) {
            return@synchronized CoreStatus(false, recovery.message)
        }
        val recovered = coreClient.ping(1_000)
        CoreStatus(
            recovered.success,
            if (recovered.success) {
                "CORE recovered via ${recovery.channel} · route=${DesktopCoreNative.windowRouteLabelNative(windowRoute.ordinal)} · ${recovery.message}"
            } else {
                "${recovery.channel} reported CORE_READY but authenticated ping failed：${recovery.message} · ${recovered.response}"
            },
        )
    }
    private fun startDecoder(info: PrivilegedCoreClient.TrustedDisplayInfo, coreDetail: String) {
        if (!foregroundRequested && launchAccepted) {
            if (debugLogging) {
                Log.d(
                    "AndroiddesktopEmbedRecovery",
                    "target=$targetPackage displayId=${info.displayId} startDecoderDeferred",
                )
            }
            return
        }
        val decoderEpoch = ++decoderGeneration
        decodedFrameSeen = false
        val surface = surfaceView.holder.surface
        if (!surface.isValid) {
            terminalAndRelease("${displayLabel(info)} 已创建，但解码 Surface 无效", true)
            return
        }
                val activeDecoder = TrustedDisplayDecoder(
            streamName = info.streamName,
            connectStream = { coreClient.openDisplayStream(info.streamName, 0) },
            width = info.width,
            height = info.height,
            fps = info.fps,
            surface = surface,
            codecOwnership = codecOwnership,
                        onConnected = {
                post {
                    if (decoderEpoch != decoderGeneration) return@post
                    if (released || sessionInfo?.displayId != info.displayId) return@post
                    if (launchAccepted) {
                        publish(
                            State(
                                info.displayId,
                                true,
                                false,
                                "${displayLabel(info)} · AVC 已重连，复用现有应用会话…",
                                lastDisplayCreateMs,
                            ),
                        )
                        verifyFirstFrame(info, attempt = 0)
                    } else {
                        publish(
                            State(
                                info.displayId,
                                true,
                                false,
                                "${displayLabel(info)} · AVC 已连接，正在启动 $targetPackage…",
                                lastDisplayCreateMs,
                            ),
                        )
                        launchOnTrustedDisplay(info, coreDetail)
                    }
                }
            },

            onOutputAvailable = {
                post {
                    if (decoderEpoch != decoderGeneration) return@post
                    if (released || sessionInfo?.displayId != info.displayId) return@post
                    decodedFrameSeen = true
                    if (!launchAccepted) {
                        publish(
                            State(
                                info.displayId,
                                true,
                                false,
                                "${displayLabel(info)} · AVC 解码通道已出帧，等待应用启动…",
                                lastDisplayCreateMs,
                            ),
                        )
                    } else {
                        verifyFirstFrame(info, 0)
                    }
                }
            },
            onFrameRendered = {
                post {
                    if (!released && decoderEpoch == decoderGeneration && launchAccepted) verifyFirstFrame(info, 0)
                }
            },
                        onError = { error ->
                post { if (decoderEpoch == decoderGeneration) handleDecoderFailure(info, error) }
            },
        )
        decoder = activeDecoder
        runCatching { activeDecoder.start() }
            .onFailure { error ->
                terminalAndRelease(
                    "${displayLabel(info)} 解码器启动失败：${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                    coreConnected = true,
                )
            }
    }

    private fun handleDecoderFailure(info: PrivilegedCoreClient.TrustedDisplayInfo, error: String) {
        if (!foregroundRequested || renderingSuspended) return
        if (resizeInFlight || sessionInfo?.displayId != info.displayId) return
        CoreIoDispatcher.execute {

            val coreProbe = coreClient.ping(500)
            post {
                if (released || sessionInfo?.displayId != info.displayId) return@post
                if (coreProbe.success) {
                    terminalAndRelease(
                        "${displayLabel(info)} 视频流失败：$error",
                        coreConnected = true,
                    )
                    return@post
                }
                recoverAfterCoreLoss(info, error, coreProbe.response)
            }
        }
    }

    private fun recoverAfterCoreLoss(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        decoderError: String,
        coreProbe: String,
    ) {
        decoder?.stop()
        decoder = null
        sessionInfo = null
        startInFlight = false
        launchAccepted = false
        lastLaunchResponse = ""
        decodedFrameSeen = false
        synchronized(touchQueueLock) { touchQueue.clear() }
        sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        lastDisplayCreateMs = null
        publish(
            State(
                displayId = null,
                coreConnected = false,
                launched = false,
                message = "CORE 中断，正在恢复 $targetPackage · previousDisplay=${info.displayId} · decoder=$decoderError · probe=$coreProbe",
                terminalFailure = false,
            ),
        )
        val requested = requestedSize()
        if (surfaceView.holder.surface.isValid && requested[0] > 0 && requested[1] > 0) {
            startTrustedSession(requested[0], requested[1])
        }
    }

    private fun launchOnTrustedDisplay(info: PrivilegedCoreClient.TrustedDisplayInfo, coreDetail: String) {
        CoreIoDispatcher.execute {
            val launchStarted = SystemClock.elapsedRealtimeNanos()
            val launch = coreClient.launch(info.displayId, targetPackage, targetUserId)
            val launchMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - launchStarted)
            post {
                if (released || sessionInfo?.displayId != info.displayId) return@post
                if (!launch.success) {
                    terminalAndRelease(
                        "${displayLabel(info)} 已创建，但 $targetPackage 启动失败：${launch.response} · launchMs=${"%.1f".format(launchMs)} · $coreDetail",
                        coreConnected = true,
                    )
                    return@post
                }
                lastLaunchResponse = launch.response
                launchAccepted = true
                startInFlight = false
                publish(
                    State(
                        info.displayId,
                        true,
                        false,
                        "CORE ✓ · $targetPackage → ${displayLabel(info)} · ${launch.response} · 等待可见首帧…",
                        lastDisplayCreateMs,
                    ),
                )
                verifyFirstFrame(info, attempt = 0)
            }
        }
    }

    private fun verifyFirstFrame(info: PrivilegedCoreClient.TrustedDisplayInfo, attempt: Int) {
        if (renderingSuspended || decoder == null) return
        if (released || sessionInfo?.displayId != info.displayId || !launchAccepted) return
        val probeEpoch = decoderGeneration
        val renderEpoch = renderingGeneration
        val surface = surfaceView.holder.surface
        if (!surface.isValid) {
            retryFirstFrame(info, attempt, "Surface 无效")
            return
        }
        val bitmap = Bitmap.createBitmap(FRAME_PROBE_SIZE, FRAME_PROBE_SIZE, Bitmap.Config.ARGB_8888)
        val requested = runCatching {
            PixelCopy.request(
                surface,
                bitmap,
                { result ->
                    if (released || probeEpoch != decoderGeneration || renderEpoch != renderingGeneration || sessionInfo?.displayId != info.displayId) {
                        bitmap.recycle()
                        return@request
                    }
                    val copySucceeded = result == PixelCopy.SUCCESS
                    val rendered = copySucceeded && looksRendered(bitmap)
                    bitmap.recycle()
                    when {
                        rendered && decodedFrameSeen ->
                            confirmFirstFrameTask(
                                info,
                                attempt,
                                "PixelCopy=$result rendered=true decodedFrame=$decodedFrameSeen",
                                "task-confirmed rendered frame",
                            )
                        copySucceeded && decodedFrameSeen && attempt >= UNIFORM_FRAME_TASK_CONFIRM_AFTER_ATTEMPT ->
                            confirmFirstFrameTask(
                                info,
                                attempt,
                                "PixelCopy=$result rendered=false decodedFrame=$decodedFrameSeen",
                                "task-confirmed uniform frame",
                            )
                        else -> retryFirstFrame(info, attempt, "PixelCopy=$result decodedFrame=$decodedFrameSeen")
                    }
                },
                mainHandler,
            )
        }.isSuccess
        if (!requested) {
            bitmap.recycle()
            retryFirstFrame(info, attempt, "PixelCopy 请求失败 decodedFrame=$decodedFrameSeen")
        }
    }

    private fun completeFirstFrame(info: PrivilegedCoreClient.TrustedDisplayInfo, detail: String? = null) {
        if (renderingSuspended || decoder == null) return
        if (released || sessionInfo?.displayId != info.displayId || !launchAccepted) return
        if (confirmedDecoderGeneration == decoderGeneration && confirmedRenderingGeneration == renderingGeneration) return
        confirmedDecoderGeneration = decoderGeneration
        confirmedRenderingGeneration = renderingGeneration
        firstFrameDecoderRecoveryAttempts = 0
        firstFrameRelaunchAttempts = 0
        val now = SystemClock.elapsedRealtimeNanos()
        if (initialReadyMs == null) initialReadyMs = nanosToMs(now - sessionStartNanos)
        if (foregroundResumeStartNanos != 0L) {
            lastForegroundResumeMs = nanosToMs(now - foregroundResumeStartNanos)
            foregroundResumeStartNanos = 0L
        }
        hideLaunchPlaceholder()
        val detailSuffix = detail?.let { " · $it" }.orEmpty()
        publish(
            State(
                info.displayId,
                true,
                true,
                "CORE ✓ · $targetPackage → ${displayLabel(info)} · 首帧 ✓ · $lastLaunchResponse$detailSuffix",
                lastDisplayCreateMs,
                initialReadyMs,
                foregroundResumeMs = lastForegroundResumeMs,
            ),
        )
        val requested = requestedSize()
        if (requested[0] > 0 && requested[1] > 0) scheduleTrustedResize(requested[0], requested[1])
        if (!foregroundRequested) applyRenderingPolicy()
    }

    private fun confirmFirstFrameTask(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        attempt: Int,
        diagnostic: String,
        completionDetail: String,
    ) {
        if (renderingSuspended || decoder == null) return
        val probeEpoch = decoderGeneration
        val renderEpoch = renderingGeneration
        CoreIoDispatcher.execute {
            val status = coreClient.taskStatus(info.displayId, targetPackage, targetUserId)
            post {
                if (released || probeEpoch != decoderGeneration || renderEpoch != renderingGeneration || sessionInfo?.displayId != info.displayId || !launchAccepted) return@post
                if (status.success) {
                    Log.i(
                        "AndroiddesktopEmbedRecovery",
                        "target=$targetPackage displayId=${info.displayId} firstFrameTaskConfirmed attempt=$attempt status=${status.response}",
                    )
                    completeFirstFrame(info, completionDetail)
                } else {
                    retryFirstFrame(info, attempt, "$diagnostic taskStatus=${status.response}")
                }
            }
        }
    }
    private fun retryFirstFrame(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        attempt: Int,
        diagnostic: String,
    ) {
        if (renderingSuspended || decoder == null) return
        if (released || sessionInfo?.displayId != info.displayId) return
        if (attempt < FRAME_PROBE_RETRIES) {
            val probeEpoch = decoderGeneration
            val renderEpoch = renderingGeneration
            mainHandler.postDelayed(
                { if (probeEpoch == decoderGeneration && renderEpoch == renderingGeneration) verifyFirstFrame(info, attempt + 1) },
                FRAME_PROBE_DELAY_MS,
            )
            return
        }

        val probeEpoch = decoderGeneration
        val renderEpoch = renderingGeneration
        CoreIoDispatcher.execute {
            val taskStatus = coreClient.taskStatus(info.displayId, targetPackage, targetUserId)
            post {
                if (released || probeEpoch != decoderGeneration || renderEpoch != renderingGeneration ||
                    sessionInfo?.displayId != info.displayId
                ) {
                    if (debugLogging) {
                        Log.d(
                            "AndroiddesktopEmbedRecovery",
                            "target=$targetPackage displayId=${info.displayId} dropStaleTaskStatus " +
                                "probe=$probeEpoch render=$renderEpoch " +
                                "decoder=$decoderGeneration rendering=$renderingGeneration",
                        )
                    }
                    return@post
                }
                val taskStillPresent = taskStatus.success
                if (renderingSuspended || decoder == null) return@post
                when {
                    taskStillPresent &&
                        firstFrameDecoderRecoveryAttempts < MAX_FIRST_FRAME_DECODER_RECOVERY_ATTEMPTS -> {
                        firstFrameDecoderRecoveryAttempts += 1
                        val recoveryAttempt = firstFrameDecoderRecoveryAttempts
                        startInFlight = false
                        launchAccepted = true
                        decodedFrameSeen = false
                        Log.i(
                            "AndroiddesktopEmbedRecovery",
                            "target=$targetPackage displayId=${info.displayId} decoderRecovery=$recoveryAttempt/$MAX_FIRST_FRAME_DECODER_RECOVERY_ATTEMPTS status=${taskStatus.response} diagnostic=$diagnostic",
                        )
                        publish(
                            State(
                                info.displayId,
                                true,
                                false,
                                "${displayLabel(info)} 应用仍在目标 display，正在重连 AVC（$recoveryAttempt/$MAX_FIRST_FRAME_DECODER_RECOVERY_ATTEMPTS）…",
                                lastDisplayCreateMs,
                            ),
                        )
                        if (debugLogging) {
                            Log.d(
                                "AndroiddesktopEmbedRecovery",
                                "target=$targetPackage displayId=${info.displayId} recoveryStopsDecoder " +
                                    "attempt=$recoveryAttempt foreground=$foregroundRequested",
                            )
                        }
                        decoder?.stop()
                        decoder = null
                        mainHandler.postDelayed(
                            {
                                if (!released && sessionInfo?.displayId == info.displayId) {
                                    startDecoder(
                                        info,
                                        "first-frame decoder recovery after $diagnostic",
                                    )
                                }
                            },
                            FIRST_FRAME_DECODER_RESTART_DELAY_MS,
                        )
                    }

                    firstFrameRelaunchAttempts < MAX_FIRST_FRAME_RELAUNCH_ATTEMPTS -> {
                        firstFrameRelaunchAttempts += 1
                        firstFrameRelaunchEvents += 1
                        val relaunchAttempt = firstFrameRelaunchAttempts
                        startInFlight = true
                        launchAccepted = false
                        decodedFrameSeen = false
                        Log.i(
                            "AndroiddesktopEmbedRecovery",
                            "target=$targetPackage displayId=${info.displayId} relaunch=$relaunchAttempt/$MAX_FIRST_FRAME_RELAUNCH_ATTEMPTS taskStillPresent=$taskStillPresent status=${taskStatus.response} diagnostic=$diagnostic",
                        )
                        publish(
                            State(
                                info.displayId,
                                true,
                                false,
                                "${displayLabel(info)} 首帧仍未稳定，正在同 display 重启 $targetPackage（$relaunchAttempt/$MAX_FIRST_FRAME_RELAUNCH_ATTEMPTS）…",
                                lastDisplayCreateMs,
                            ),
                        )
                        CoreIoDispatcher.execute {
                            val relaunch = coreClient.launch(info.displayId, targetPackage, targetUserId)
                            post {
                                if (released || sessionInfo?.displayId != info.displayId) return@post
                                startInFlight = false
                                if (!relaunch.success) {
                                    terminalAndRelease(
                                        "${displayLabel(info)} 同 display 重启 $targetPackage 失败：${relaunch.response}",
                                        coreConnected = true,
                                    )
                                    return@post
                                }
                                lastLaunchResponse = relaunch.response
                                launchAccepted = true
                                verifyFirstFrame(info, attempt = 0)
                            }
                        }
                    }

                    else -> terminalAndRelease(
                        "启动命令已接受且 AVC=${if (decodedFrameSeen) "有帧" else "无帧"}，但 ${displayLabel(info)} 仍无可见应用首帧（$diagnostic）",
                        coreConnected = true,
                    )
                }
            }
        }
    }

    private fun showLaunchPlaceholder() {
        frameCache.bind(snapshotView, launchIconView)
        launchPlaceholder.animate().cancel()
        launchPlaceholder.alpha = 1f
        launchPlaceholder.visibility = View.VISIBLE
    }

    private fun hideLaunchPlaceholder() {
        launchPlaceholder.animate().cancel()
        launchPlaceholder.animate()
            .alpha(0f)
            .setDuration(180L)
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction {
                if (!released) {
                    launchPlaceholder.visibility = View.GONE
                    frameCache.unbind(snapshotView)
                    launchPlaceholder.alpha = 1f
                }
            }
            .start()
    }

    fun setForeground(foreground: Boolean, immediate: Boolean = false) {
        if (foregroundRequested == foreground && !immediate) return
        if (foregroundRequested != foreground && debugLogging) {
            Log.d(
                "AndroiddesktopEmbedForeground",
                "target=$targetPackage displayId=${sessionInfo?.displayId} foreground=$foreground immediate=$immediate " +
                    "launched=${currentState.launched} suspended=$renderingSuspended decoder=${decoder != null}",
            )
        }
        backgroundSuspendRunnable?.let(mainHandler::removeCallbacks)
        backgroundSuspendRunnable = null
        foregroundRequested = foreground
        renderingGeneration++
        if (foreground && decoder?.isRunning == false) {
            decoderGeneration++
            decoder = null
        }
        if (foreground && !renderingSuspended && decoder != null && currentState.launched) {
            confirmedRenderingGeneration = renderingGeneration
            foregroundResumeStartNanos = 0L
            val requested = requestedSize()
            scheduleTrustedResize(requested[0], requested[1])
            return
        }
        foregroundResumeStartNanos = if (foreground && launchAccepted) SystemClock.elapsedRealtimeNanos() else 0L
        if (!foreground && !immediate && launchAccepted && currentState.launched && !renderingSuspended) {
            val task = Runnable {
                backgroundSuspendRunnable = null
                applyRenderingPolicy()
            }
            backgroundSuspendRunnable = task
            mainHandler.postDelayed(task, 750L)
            return
        }
        applyRenderingPolicy()
    }

    /** Captured Surface pixels are private; cached placeholder pixels remain owned by WindowFrameCache. */
    internal data class PreviewPixels(val bitmap: Bitmap, val callerOwned: Boolean)

    private fun hasConfirmedSurface(): Boolean = currentState.launched &&
        confirmedDecoderGeneration == decoderGeneration && confirmedRenderingGeneration == renderingGeneration

    internal fun hasVisibleUnconfirmedLaunchPlaceholder(): Boolean =
        !hasConfirmedSurface() && launchPlaceholder.visibility == View.VISIBLE && launchPlaceholder.alpha > 0f

    /** Copy this app's Surface rather than the Activity window, which may contain overlapping apps. */
    internal fun capturePreviewPixels(width: Int, height: Int, onCaptured: (PreviewPixels?) -> Unit) {
        if (released) {
            onCaptured(null)
            return
        }
        val surface = surfaceView.holder.surface
        if ((!foregroundRequested && backgroundSuspendRunnable == null) || renderingSuspended ||
            (launchPlaceholder.visibility == View.VISIBLE && !hasConfirmedSurface()) ||
            !surface.isValid || Build.VERSION.SDK_INT < Build.VERSION_CODES.O
        ) {
            val cached = frameCache.get()
            val frame = cached?.let { compositePreview(it, width, height) }
            onCaptured(frame?.let { PreviewPixels(it, callerOwned = it !== cached) })
            return
        }
        val target = previewSize(width, height)
        val contentSize = previewContentSize(
            target[0],
            target[1],
            lastViewWidth.takeIf { it > 0 } ?: sessionInfo?.width ?: 1,
            lastViewHeight.takeIf { it > 0 } ?: sessionInfo?.height ?: 1,
        )
        val copied = Bitmap.createBitmap(contentSize[0], contentSize[1], Bitmap.Config.ARGB_8888)
        val generation = renderingGeneration
        val captureDecoderGeneration = decoderGeneration
        PixelCopy.request(surface, copied, { status ->
            if (status == PixelCopy.SUCCESS && !released && generation == renderingGeneration &&
                captureDecoderGeneration == decoderGeneration && (foregroundRequested || backgroundSuspendRunnable != null)) {
                val frame = compositePreview(copied, target[0], target[1])
                if (frame !== copied) copied.recycle()
                onCaptured(PreviewPixels(frame, callerOwned = true))
            } else {
                copied.recycle()
                val cached = frameCache.get()
                val frame = cached?.let { compositePreview(it, target[0], target[1]) }
                onCaptured(frame?.let { PreviewPixels(it, callerOwned = it !== cached) })
            }
        }, mainHandler)
    }

    private fun previewSize(width: Int, height: Int): IntArray {
        val rawWidth = width.coerceAtLeast(1).toFloat()
        val rawHeight = height.coerceAtLeast(1).toFloat()
        val scale = minOf(1f, 640f / maxOf(rawWidth, rawHeight))
        return intArrayOf(
            (rawWidth * scale).roundToInt().coerceAtLeast(1),
            (rawHeight * scale).roundToInt().coerceAtLeast(1),
        )
    }

    private fun previewContentSize(
        targetWidth: Int,
        targetHeight: Int,
        sourceWidth: Int,
        sourceHeight: Int,
    ): IntArray {
        val scale = minOf(
            targetWidth.toFloat() / sourceWidth,
            targetHeight.toFloat() / sourceHeight,
        )
        return intArrayOf(
            (sourceWidth * scale).roundToInt().coerceIn(1, targetWidth),
            (sourceHeight * scale).roundToInt().coerceIn(1, targetHeight),
        )
    }

    private fun compositePreview(source: Bitmap, width: Int, height: Int): Bitmap {
        val target = previewSize(width, height)
        val content = previewContentSize(target[0], target[1], source.width, source.height)
        if (content[0] == source.width && content[1] == source.height &&
            target[0] == source.width && target[1] == source.height
        ) {
            return source
        }
        val frame = Bitmap.createBitmap(target[0], target[1], Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(frame)
        canvas.drawColor(Color.BLACK)
        val left = (target[0] - content[0]) / 2f
        val top = (target[1] - content[1]) / 2f
        canvas.drawBitmap(
            source,
            null,
            android.graphics.RectF(left, top, left + content[0], top + content[1]),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        return frame
    }

    fun updateDisplayProfile(densityDpi: Int, fontScale: Float) {
        if (sessionDensityDpi == densityDpi && sessionFontScale == fontScale) return
        sessionDensityDpi = densityDpi
        sessionFontScale = fontScale
        val info = sessionInfo ?: return
        CoreIoDispatcher.executeDisplay {
            val result = coreClient.setDisplayProfile(info.displayId, densityDpi, fontScale)
            post {
                val currentInfo = sessionInfo ?: return@post
                if (released || currentInfo.displayId != info.displayId ||
                    sessionDensityDpi != densityDpi || sessionFontScale != fontScale) return@post
                if (result.success) {
                    sessionInfo = currentInfo.copy(densityDpi = densityDpi)
                    Log.i("AndroiddesktopScale", "displayProfile display=${info.displayId} density=$densityDpi fontScale=$fontScale taskRetained=true")
                } else publish(currentState.copy(message = "显示配置更新失败：${result.response}"))
            }
        }
    }

    private fun applyRenderingPolicy() {
        val info = sessionInfo ?: return
        if (released || !launchAccepted) return
        if (!foregroundRequested && backgroundSuspendRunnable != null) return
        val generation = renderingGeneration
        if (foregroundRequested) {
            CoreIoDispatcher.executeDisplay {
                val requested = requestedSize()
                val requestedWidth = alignEven(requested[0].coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
                val requestedHeight = alignEven(requested[1].coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
                val resized = if (requested[0] > 0 && requested[1] > 0 &&
                    requiresDisplayResize(info, requestedWidth, requestedHeight)
                ) {
                    coreClient.resizeTrustedDisplay(info.displayId, targetPackage,
                        requestedWidth, requestedHeight, sessionDensityDpi, info.fps)
                        .takeIf { it.success }?.info
                } else null
                val result = coreClient.setDisplayVisible(info.displayId, true)
                post {
                    val currentInfo = sessionInfo ?: return@post
                    if (released || generation != renderingGeneration || currentInfo.displayId != info.displayId) return@post
                    if (!result.success) { Log.w("AndroiddesktopRender", result.response); return@post }
                    renderingSuspended = false
                    val resumedInfo = resized ?: currentInfo
                    sessionInfo = resumedInfo
                    requestLayout()
                    if (resized != null && (resized.width != currentInfo.width || resized.height != currentInfo.height)) {
                        decoder?.stop()
                        decoder = null
                        decodedFrameSeen = false
                    }
                    showLaunchPlaceholder()
                    if (decoder == null && surfaceView.holder.surface.isValid) startDecoder(resumedInfo, "foreground restore")
                    else if (decoder != null) verifyFirstFrame(resumedInfo, 0)
                    scheduleTrustedResize(requested[0], requested[1])
                }
            }
            return
        }
        if (renderingSuspended) return
        if (!currentState.launched) {
            if (decodedFrameSeen && decoder != null) verifyFirstFrame(info, 0)
            return
        }
        if (!surfaceView.holder.surface.isValid) {
            suspendBackgroundRendering(info, generation)
            return
        }
        val longest = maxOf(lastViewWidth, lastViewHeight).coerceAtLeast(1)
        val ratio = minOf(1f, 640f / longest)
        val bitmap = Bitmap.createBitmap((lastViewWidth * ratio).roundToInt().coerceAtLeast(1), (lastViewHeight * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val captureDecoderGeneration = decoderGeneration
        PixelCopy.request(surfaceView.holder.surface, bitmap, { result ->
            if (result == PixelCopy.SUCCESS && !released && generation == renderingGeneration &&
                captureDecoderGeneration == decoderGeneration && sessionInfo?.displayId == info.displayId) frameCache.put(bitmap)
            else bitmap.recycle()
            if (foregroundRequested || generation != renderingGeneration || captureDecoderGeneration != decoderGeneration) return@request
            suspendBackgroundRendering(info, generation)
        }, mainHandler)
    }

    private fun suspendBackgroundRendering(info: PrivilegedCoreClient.TrustedDisplayInfo, generation: Long) {
            if (released || foregroundRequested || generation != renderingGeneration) return
            showLaunchPlaceholder()
            decoderGeneration++
            decoder?.stop()
            decoder = null
            renderingSuspended = true
            CoreIoDispatcher.executeDisplay {
                if (generation != renderingGeneration || foregroundRequested) return@executeDisplay
                val paused = coreClient.setDisplayVisible(info.displayId, false)
                post {
                    if (released || generation != renderingGeneration || sessionInfo?.displayId != info.displayId) return@post
                    if (paused.success) {
                        renderingSuspended = true
                        val snapshot = frameCache.get()
                        Log.i("AndroiddesktopRender", "background snapshot=${snapshot?.width}x${snapshot?.height} display=${info.displayId}")
                    } else {
                        renderingSuspended = false
                        Log.w("AndroiddesktopRender", paused.response)
                    }
                }
            }
    }

    private fun looksRendered(bitmap: Bitmap): Boolean {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var minLuma = 255
        var maxLuma = 0
        var lumaSum = 0L
        var visible = 0
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 16) continue
            visible++
            val luma = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
            minLuma = minOf(minLuma, luma)
            maxLuma = maxOf(maxLuma, luma)
            lumaSum += luma
        }
        if (visible < pixels.size / 3) return false
        val average = lumaSum.toDouble() / visible.coerceAtLeast(1)
        return average >= FRAME_MIN_AVERAGE_LUMA || maxLuma - minLuma >= FRAME_MIN_LUMA_SPREAD
    }

    private fun forwardTouch(event: MotionEvent) {
        val info = sessionInfo ?: return
        val action = event.actionMasked
        if (action !in SUPPORTED_TOUCH_ACTIONS) return
        if (action == MotionEvent.ACTION_DOWN) requestFocus()

        val viewWidth = lastViewWidth.coerceAtLeast(1)
        val viewHeight = lastViewHeight.coerceAtLeast(1)
        enqueueTouch(
            TouchInput(
                displayId = info.displayId,
                action = action,
                x = (event.x / viewWidth * info.width).roundToInt().coerceIn(0, info.width - 1),
                y = (event.y / viewHeight * info.height).roundToInt().coerceIn(0, info.height - 1),
                downTimeMs = event.downTime,
                eventTimeMs = event.eventTime.coerceAtLeast(event.downTime),
            ),
        )
    }

    private fun enqueueTouch(input: TouchInput) {
        val scheduleDrain = synchronized(touchQueueLock) {
            if (input.action == MotionEvent.ACTION_MOVE && touchQueue.lastOrNull()?.action == MotionEvent.ACTION_MOVE) {
                touchQueue.removeLast()
            }
            touchQueue.addLast(input)
            if (touchDrainScheduled) {
                false
            } else {
                touchDrainScheduled = true
                true
            }
        }
        if (!scheduleDrain) return
        CoreIoDispatcher.executeInput {
            while (true) {
                val next = synchronized(touchQueueLock) {
                    if (touchQueue.isEmpty()) {
                        touchDrainScheduled = false
                        null
                    } else {
                        touchQueue.removeFirst()
                    }
                } ?: break
                sendTouch(next)
            }
        }
    }


    private fun sendTouch(input: TouchInput) {
        val started = SystemClock.elapsedRealtimeNanos()
        val result = coreClient.touch(
            input.displayId,
            input.action,
            input.x,
            input.y,
            input.downTimeMs,
            input.eventTimeMs,
        )
        val elapsedMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - started)
        if (!result.success) {
            Log.w(
                "AndroiddesktopEmbed",
                "touch failed display=${input.displayId} action=${input.action}: ${result.response}",
            )
        }
        if (elapsedMs >= 8.0) {
            Log.d(
                "AndroiddesktopPerf",
                "input display=${input.displayId} target=$targetPackage action=${input.action} roundTripMs=${"%.2f".format(elapsedMs)}",
            )
        }
    }


    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val info = sessionInfo
        if (info == null || event.action !in SUPPORTED_KEY_ACTIONS) {
            return super.dispatchKeyEvent(event)
        }
        val action = event.action
        val keyCode = event.keyCode
        val downTime = event.downTime
        val eventTime = event.eventTime.coerceAtLeast(downTime)
        val metaState = event.metaState
        val repeatCount = event.repeatCount
        CoreIoDispatcher.executeInput {
            val result = coreClient.keyEvent(
                info.displayId,
                action,
                keyCode,
                downTime,
                eventTime,
                metaState,
                repeatCount,
            )
            if (!result.success) {
                Log.w("AndroiddesktopEmbed", "key failed display=${info.displayId} action=$action keyCode=$keyCode: ${result.response}")
            }
        }
        return true
    }


    private fun terminalAndRelease(message: String, coreConnected: Boolean) {
        val displayId = sessionInfo?.displayId
        startInFlight = false
        publish(
            State(
                displayId = displayId,
                coreConnected = coreConnected,
                launched = false,
                message = message,
                displayCreateMs = lastDisplayCreateMs,
                terminalFailure = true,
            ),
        )
        releaseCurrentDisplay()
    }

    private fun postTerminal(message: String, coreConnected: Boolean) {
        post {
            if (released) {
                startInFlight = false
                return@post
            }
            terminalAndRelease(message, coreConnected)
        }
    }

    private fun detachDecoderForSurfaceLoss() {
        resizeRunnable?.let(mainHandler::removeCallbacks)
        resizeRunnable = null
        decoder?.stop()

        decoder = null
        decodedFrameSeen = false
        if (sessionInfo != null && !released) {
            publish(
                currentState.copy(
                    launched = launchAccepted,
                    message = "Surface 暂时不可用；保留 trusted display 会话等待重连",
                    terminalFailure = false,
                ),
            )
        }
    }

    private fun stopActiveSession(permanent: Boolean) {
        if (permanent) released = true
        backgroundSuspendRunnable?.let(mainHandler::removeCallbacks)
        backgroundSuspendRunnable = null
        resizeRunnable?.let(mainHandler::removeCallbacks)
        resizeRunnable = null
        resizeInFlight = false
        startInFlight = false
        launchAccepted = false
        lastLaunchResponse = ""
        firstFrameDecoderRecoveryAttempts = 0
        firstFrameRelaunchAttempts = 0

                decodedFrameSeen = false
        decoder?.stop()
        decoder = null

        synchronized(touchQueueLock) { touchQueue.clear() }
        releaseCurrentDisplay()
        lastViewWidth = 0

        lastViewHeight = 0
        sessionStartNanos = 0L
        initialReadyMs = null
        foregroundResumeStartNanos = 0L
        lastForegroundResumeMs = null
        lastDisplayCreateMs = null
    }

    private fun releaseCurrentDisplay() {

        decoder?.stop()
        decoder = null
        val info = sessionInfo
        sessionInfo = null
        if (info != null) {
            CoreIoDispatcher.executeDisplay {
                val release = coreClient.releaseTrustedDisplay(info.displayId)
                if (!release.success) {
                    Log.w("AndroiddesktopEmbed", "display release failed id=${info.displayId}: ${release.response}")
                }
            }
        }
    }

    private fun publish(state: State) {
        currentState = state
        Log.i(
            "AndroiddesktopEmbed",
            "target=$targetPackage displayId=${state.displayId} densityDpi=$sessionDensityDpi core=${state.coreConnected} launched=${state.launched} " +
                "terminal=${state.terminalFailure} displayCreateMs=${state.displayCreateMs?.let { "%.2f".format(it) }} " +
                "sessionReadyMs=${state.sessionReadyMs?.let { "%.2f".format(it) }} " +
                "foregroundResumeMs=${state.foregroundResumeMs?.let { "%.2f".format(it) }} message=${state.message}",
        )
        onState(state)
    }

    override fun onDetachedFromWindow() {
        releaseSession()
        super.onDetachedFromWindow()
    }

    private fun alignEven(value: Int): Int = if (value and 1 == 0) value else value - 1
    private fun requestedSize(): IntArray {
        val width = outerWidth.takeIf { it > 0 } ?: lastViewWidth
        val height = outerHeight.takeIf { it > 0 } ?: lastViewHeight
        return intArrayOf(width, height)
    }
    private fun nanosToMs(nanos: Long): Double = nanos / 1_000_000.0
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        val CORE_RECOVERY_LOCK = Any()
        const val MIN_DISPLAY_EDGE = 160
        const val MAX_DISPLAY_EDGE = 4096
        const val DEFAULT_FPS = 60
        const val MIN_FPS = 30
        const val MAX_FPS = 120
                const val FRAME_PROBE_SIZE = 48
        const val FRAME_PROBE_RETRIES = 16
                const val FRAME_PROBE_DELAY_MS = 220L
        const val UNIFORM_FRAME_TASK_CONFIRM_AFTER_ATTEMPT = 3
        const val MAX_FIRST_FRAME_DECODER_RECOVERY_ATTEMPTS = 1
        const val MAX_FIRST_FRAME_RELAUNCH_ATTEMPTS = 1
        const val FIRST_FRAME_DECODER_RESTART_DELAY_MS = 120L
        const val DISPLAY_RESIZE_DEBOUNCE_MS = 160L
        /** Sub-6% edge changes remain a SurfaceView scale; repeated drag changes compare to the committed size. */
        const val DISPLAY_RESIZE_RATIO_THRESHOLD = 0.06f

        /**
         * 窗口内容密度：160dpi = Android 基准 mdpi，1dp 恰好等于 1px，
         * 也就是「电脑显示器 100% 缩放」的比例，App 在窗口里按大屏排版。
         */
        const val DESKTOP_CONTENT_DENSITY_DPI = 160

        const val FRAME_MIN_AVERAGE_LUMA = 5.0
                const val FRAME_MIN_LUMA_SPREAD = 8

                val SUPPORTED_TOUCH_ACTIONS = intArrayOf(

            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
        )
        val SUPPORTED_KEY_ACTIONS = intArrayOf(
            KeyEvent.ACTION_DOWN,
            KeyEvent.ACTION_UP,
        )

    }
}
