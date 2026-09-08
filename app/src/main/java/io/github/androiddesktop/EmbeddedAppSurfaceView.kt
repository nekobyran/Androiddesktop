package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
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
import kotlin.math.roundToInt

/**
 * Hosts an arbitrary third-party app through a shell-owned trusted VirtualDisplay.
 *
 * Androiddesktop itself must not own the VirtualDisplay: app-owned displays are untrusted and
 * Android does not allow arbitrary other-package activities on them. The uid=2000 shell core owns
 * the display and AVC encoder; this view only decodes the loopback stream into its SurfaceView.
 */
class EmbeddedAppSurfaceView(
    context: Context,
        private val targetPackage: String,
        private val windowRoute: DesktopWindowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
    private val privilegeChannel: DesktopPrivilegeChannel = DesktopPrivilegeChannel.Auto,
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
    private val sessionDensityDpi = GlobalUiScale.effectiveDensityDpi(context)
    private val surfaceView = SurfaceView(context)
    private val loadingOverlay = FrameLayout(context)

    @Volatile private var released = false
    @Volatile private var startInFlight = false
    private var sessionInfo: PrivilegedCoreClient.TrustedDisplayInfo? = null
    private var decoder: TrustedDisplayDecoder? = null
    private var sessionStartNanos = 0L
        private var lastDisplayCreateMs: Double? = null
    private var launchAccepted = false
        private var decodedFrameSeen = false
    private var lastViewWidth = 0
    private var lastViewHeight = 0
    private var resizeRunnable: Runnable? = null
            private val touchQueueLock = Any()
    private val touchQueue = ArrayDeque<TouchInput>()
    private var touchDrainScheduled = false





    @Volatile
    var currentState: State = State(null, false, false, "等待 Surface")
        private set

    init {
        setBackgroundColor(Material3Tokens.SurfaceContainerHigh)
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

        val appIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = runCatching {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(targetPackage, 0),
                ).toString()
            }.getOrDefault(targetPackage)
            setImageDrawable(
                runCatching { context.packageManager.getApplicationIcon(targetPackage) }
                    .getOrElse { context.getDrawable(R.drawable.ic_material_apps_24) },
            )
        }
        loadingOverlay.apply {
            setBackgroundColor(Material3Tokens.SurfaceContainerHigh)
            isClickable = true
            isFocusable = false
            addView(
                appIcon,
                LayoutParams(dp(76), dp(76), Gravity.CENTER),
            )
        }
        addView(
            loadingOverlay,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        lastViewWidth = w
        lastViewHeight = h
        sessionInfo?.let { scheduleDisplayResize(it, w, h) }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        sessionStartNanos = SystemClock.elapsedRealtimeNanos()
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
        if (existing == null) {
            if (!startInFlight) startTrustedSession(lastViewWidth, lastViewHeight)
        } else {
            if (decoder == null) startDecoder(existing, "reused display after Surface recreation")
            scheduleDisplayResize(existing, lastViewWidth, lastViewHeight)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        resizeRunnable?.let(mainHandler::removeCallbacks)
        resizeRunnable = null
        detachDecoderForSurfaceLoss()
    }


        fun releaseSession() {
        if (released) return
        released = true
        surfaceView.holder.removeCallback(this)
        stopActiveSession(permanent = true)
    }


    private fun scheduleDisplayResize(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        viewWidth: Int,
        viewHeight: Int,
    ) {
        val width = alignEven(viewWidth.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val height = alignEven(viewHeight.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        if (width == info.width && height == info.height && info.densityDpi == sessionDensityDpi) return

        resizeRunnable?.let(mainHandler::removeCallbacks)
        val runnable = Runnable {
            resizeRunnable = null
            val active = sessionInfo
            if (released || active?.displayId != info.displayId || !surfaceView.holder.surface.isValid) return@Runnable
            CoreIoDispatcher.execute {
                val started = SystemClock.elapsedRealtimeNanos()
                val result = coreClient.resizeDisplay(info.displayId, width, height, sessionDensityDpi)
                val elapsedMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - started)
                post {
                    val current = sessionInfo
                    if (released || current?.displayId != info.displayId) return@post
                    if (result.success) {
                        sessionInfo = current.copy(width = width, height = height, densityDpi = sessionDensityDpi)
                        Log.i(
                            "AndroiddesktopPerf",
                            "displayResize display=${info.displayId} logical=${width}x$height density=$sessionDensityDpi roundTripMs=${"%.2f".format(elapsedMs)}",
                        )
                    } else {
                        Log.w(
                            "AndroiddesktopEmbed",
                            "display resize failed id=${info.displayId} requested=${width}x$height density=$sessionDensityDpi: ${result.response}",
                        )
                    }
                }
            }
        }
        resizeRunnable = runnable
        mainHandler.postDelayed(runnable, DISPLAY_RESIZE_SETTLE_MS)
    }

    private fun startTrustedSession(viewWidth: Int, viewHeight: Int) {
        if (released || startInFlight || !surfaceView.holder.surface.isValid) return
        startInFlight = true
        launchAccepted = false
        decodedFrameSeen = false
        if (sessionStartNanos == 0L) sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        publish(State(null, false, false, "正在验证 uid=2000 shell core…"))

        val requestedWidth = alignEven(viewWidth.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedHeight = alignEven(viewHeight.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedFps = (display?.refreshRate ?: DEFAULT_FPS.toFloat())
            .roundToInt()
            .coerceIn(MIN_FPS, MAX_FPS)

        CoreIoDispatcher.execute {
            val coreStatus = ensureShellCore()
            if (!coreStatus.ready) {
                postTerminal("可信显示无法启动：${coreStatus.detail}", coreConnected = false)
                return@execute
            }
            if (released) {
                startInFlight = false
                return@execute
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
                return@execute
            }
            val createMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - createStart)
            val info = created.info
            if (!created.success || info == null) {
                postTerminal(
                    "shell core 可信 VirtualDisplay 创建失败：${created.response} · ${coreStatus.detail}",
                    coreConnected = true,
                )
                return@execute
            }

            post {
                if (released || !surfaceView.holder.surface.isValid) {
                    startInFlight = false
                    CoreIoDispatcher.execute { coreClient.releaseTrustedDisplay(info.displayId) }
                    return@post
                }
                sessionInfo = info
                lastDisplayCreateMs = createMs
                publish(
                    State(
                        displayId = info.displayId,
                        coreConnected = true,
                        launched = false,
                        message = "${displayTier(info)} display=${info.displayId} · ${info.width}×${info.height}@${info.fps} · 正在连接 AVC 流…",
                        displayCreateMs = createMs,
                    ),
                )
                startDecoder(info, coreStatus.detail)
            }
        }
    }

        private data class CoreStatus(val ready: Boolean, val detail: String)

        private fun ensureShellCore(): CoreStatus = synchronized(CORE_RECOVERY_LOCK) {
        val initial = coreClient.ping(500)
        if (initial.success) {
            return@synchronized CoreStatus(
                true,
                "CORE=${initial.response} · route=${DesktopCoreNative.windowRouteLabelNative(windowRoute.ordinal)} · privilege=${DesktopCoreNative.privilegeChannelLabelNative(privilegeChannel.ordinal)}",
            )
        }

        val token = CoreAuthTokenStore(context).ensureToken()
        val routePolicy = DesktopCoreNative.windowRoutePolicy(windowRoute.ordinal)
        if (!routePolicy.requiresTrustedCore) {
            return@synchronized CoreStatus(false, "路线 $windowRoute 不使用可信显示 CORE")
        }

        when (privilegeChannel) {
            DesktopPrivilegeChannel.ShizukuSui -> recoverCoreViaShizuku(token)
            DesktopPrivilegeChannel.WirelessAdb -> recoverCoreViaWirelessAdb(token, initial.response, shizukuDetail = "channel-skip")
            DesktopPrivilegeChannel.Stellar -> CoreStatus(
                false,
                "Stellar 特权通道尚未接入 Androiddesktop，未启动 VirtualDisplay CORE",
            )
            DesktopPrivilegeChannel.Auto -> {
                val shizuku = recoverCoreViaShizuku(token)
                if (shizuku.ready) {
                    shizuku
                } else {
                    val adb = recoverCoreViaWirelessAdb(token, initial.response, shizuku.detail)
                    if (adb.ready) adb else CoreStatus(false, "${adb.detail} · Stellar=尚未接入")
                }
            }
        }
    }

    private fun recoverCoreViaShizuku(token: String): CoreStatus {
        val shizuku = ShizukuCoreBridge.get(context).bootstrapCore(token, 4_000L)
        if (!shizuku.coreStarted) {
            val reason = if (shizuku.permissionRequired) {
                "Shizuku/Sui 正在运行但 Androiddesktop 尚未获得授权：${shizuku.message}"
            } else {
                "Shizuku/Sui CORE 启动失败：${shizuku.message}"
            }
            return CoreStatus(false, reason)
        }
        val recovered = coreClient.ping(700)
        return CoreStatus(
            recovered.success,
            if (recovered.success) {
                "CORE recovered via Shizuku/Sui · route=${DesktopCoreNative.windowRouteLabelNative(windowRoute.ordinal)} · ${shizuku.message}"
            } else {
                "Shizuku/Sui reported CORE_READY but authenticated ping failed：${shizuku.message} · ${recovered.response}"
            },
        )
    }


    private fun recoverCoreViaWirelessAdb(token: String, initialResponse: String, shizukuDetail: String): CoreStatus {
        val bridge = AndroidAdbBridge.get(context)
        val bootstrap = bridge.bootstrapCore(context.packageName, token)
        val recovered = coreClient.ping(1_000)
        if (!bootstrap.coreStarted || !recovered.success) {
            val prefix = if (bootstrap.connected) {
                "ADB shell uid=2000 已验证，但 CORE 恢复失败"
            } else {
                "Wireless ADB CORE 恢复失败"
            }
            return CoreStatus(
                false,
                "$prefix：${bootstrap.message} · ping=${recovered.response} · Shizuku=$shizukuDetail · initialCORE=$initialResponse",
            )
        }
        return CoreStatus(true, "CORE recovered via Wireless ADB · route=$windowRoute · ${bootstrap.message} · ${recovered.response}")
    }
    private fun startDecoder(info: PrivilegedCoreClient.TrustedDisplayInfo, coreDetail: String) {
        val surface = surfaceView.holder.surface
        if (!surface.isValid) {
            terminalAndRelease("${displayTier(info)} display=${info.displayId} 已创建，但解码 Surface 无效", true)
            return
        }
        val activeDecoder = TrustedDisplayDecoder(
            streamPort = info.streamPort,
            surface = surface,
                        onConnected = {
                post {
                    if (released || sessionInfo?.displayId != info.displayId) return@post
                    if (launchAccepted) {
                        publish(
                            State(
                                info.displayId,
                                true,
                                false,
                                "${displayTier(info)} display=${info.displayId} · AVC 已重连，复用现有应用会话…",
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
                                "${displayTier(info)} display=${info.displayId} · AVC 已连接，正在启动 $targetPackage…",
                                lastDisplayCreateMs,
                            ),
                        )
                        launchOnTrustedDisplay(info, coreDetail)
                    }
                }
            },

            onFirstFrame = {
                post {
                    if (released || sessionInfo?.displayId != info.displayId) return@post
                    decodedFrameSeen = true
                    if (!launchAccepted) {
                        publish(
                            State(
                                info.displayId,
                                true,
                                false,
                                "${displayTier(info)} display=${info.displayId} · AVC 解码通道已出帧，等待应用启动…",
                                lastDisplayCreateMs,
                            ),
                        )
                    }
                }
            },
                        onError = { error ->
                handleDecoderFailure(info, error)
            },
        )
        decoder = activeDecoder
        runCatching { activeDecoder.start() }
            .onFailure { error ->
                terminalAndRelease(
                    "${displayTier(info)} display=${info.displayId} 解码器启动失败：${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                    coreConnected = true,
                )
            }
    }

        private fun handleDecoderFailure(info: PrivilegedCoreClient.TrustedDisplayInfo, error: String) {
        CoreIoDispatcher.execute {
            val coreProbe = coreClient.ping(500)
            post {
                if (released || sessionInfo?.displayId != info.displayId) return@post
                if (coreProbe.success) {
                    terminalAndRelease(
                        "${displayTier(info)} display=${info.displayId} 视频流失败：$error",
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
                if (surfaceView.holder.surface.isValid && lastViewWidth > 0 && lastViewHeight > 0) {
            startTrustedSession(info.width, info.height)
        }
    }

    private fun launchOnTrustedDisplay(info: PrivilegedCoreClient.TrustedDisplayInfo, coreDetail: String) {
        CoreIoDispatcher.execute {
            val launchStarted = SystemClock.elapsedRealtimeNanos()
            val launch = coreClient.launch(info.displayId, targetPackage)
            val launchMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - launchStarted)
            post {
                if (released || sessionInfo?.displayId != info.displayId) return@post
                if (!launch.success) {
                    terminalAndRelease(
                        "${displayTier(info)} display=${info.displayId} 已创建，但 $targetPackage 启动失败：${launch.response} · launchMs=${"%.1f".format(launchMs)} · $coreDetail",
                        coreConnected = true,
                    )
                    return@post
                }
                launchAccepted = true
                startInFlight = false
                Log.i(
                    "AndroiddesktopEmbed",
                    "launch accepted display=${info.displayId} target=$targetPackage response=${launch.response} launchMs=${"%.2f".format(launchMs)}",
                )
                publish(
                    State(
                        info.displayId,
                        true,
                        false,
                        "CORE ✓ · $targetPackage → ${displayTier(info)} display=${info.displayId} · 等待可见首帧…",
                        lastDisplayCreateMs,
                    ),
                )
                verifyFirstFrame(info, attempt = 0)
            }
        }
    }

    private fun verifyFirstFrame(info: PrivilegedCoreClient.TrustedDisplayInfo, attempt: Int) {
        if (released || sessionInfo?.displayId != info.displayId || !launchAccepted) return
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
                    if (released || sessionInfo?.displayId != info.displayId) {
                        bitmap.recycle()
                        return@request
                    }
                    val rendered = result == PixelCopy.SUCCESS && looksRendered(bitmap)
                    bitmap.recycle()
                    if (rendered) {
                        val readyMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - sessionStartNanos)
                        publish(
                            State(
                                info.displayId,
                                true,
                                true,
                                "CORE ✓ · $targetPackage → ${displayTier(info)} display=${info.displayId} · 首帧 ✓",
                                lastDisplayCreateMs,
                                readyMs,
                            ),
                        )
                    } else {
                        retryFirstFrame(info, attempt, "PixelCopy=$result decodedFrame=$decodedFrameSeen")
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

    private fun retryFirstFrame(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        attempt: Int,
        diagnostic: String,
    ) {
        if (released || sessionInfo?.displayId != info.displayId) return
        if (attempt < FRAME_PROBE_RETRIES) {
            mainHandler.postDelayed(
                { verifyFirstFrame(info, attempt + 1) },
                FRAME_PROBE_DELAY_MS,
            )
            return
        }
        terminalAndRelease(
            "启动命令已接受且 AVC=${if (decodedFrameSeen) "有帧" else "无帧"}，但 ${displayTier(info)} display=${info.displayId} 仍无可见应用首帧（$diagnostic）",
            coreConnected = true,
        )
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


    private fun displayTier(info: PrivilegedCoreClient.TrustedDisplayInfo): String =
        if (info.trusted) "TRUSTED" else "SHELL"
    private fun terminalAndRelease(message: String, coreConnected: Boolean) {
        val displayId = sessionInfo?.displayId
        startInFlight = false
        released = true
        surfaceView.holder.removeCallback(this)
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
        resizeRunnable?.let(mainHandler::removeCallbacks)
        resizeRunnable = null
        startInFlight = false
        launchAccepted = false
        decodedFrameSeen = false
                decoder?.stop()
        decoder = null
        synchronized(touchQueueLock) { touchQueue.clear() }
        releaseCurrentDisplay()
        lastViewWidth = 0

        lastViewHeight = 0
        sessionStartNanos = 0L
        lastDisplayCreateMs = null
    }

    private fun releaseCurrentDisplay() {

        decoder?.stop()
        decoder = null
        val info = sessionInfo
        sessionInfo = null
        if (info != null) {
            CoreIoDispatcher.execute {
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
                "sessionReadyMs=${state.sessionReadyMs?.let { "%.2f".format(it) }} message=${state.message}",
        )
        if (state.launched) {
            hideLoadingOverlay()
        }
        onState(state)
    }

    private fun hideLoadingOverlay() {
        if (loadingOverlay.visibility != VISIBLE) return
        loadingOverlay.animate().cancel()
        if (AppMotion.reducedMotion(context)) {
            loadingOverlay.visibility = GONE
            loadingOverlay.alpha = 0f
            return
        }
        loadingOverlay.animate()
            .alpha(0f)
            .setDuration(160L)
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction { loadingOverlay.visibility = GONE }
            .start()
    }
    override fun onDetachedFromWindow() {
        releaseSession()
        super.onDetachedFromWindow()
    }

    private fun alignEven(value: Int): Int = if (value and 1 == 0) value else value - 1
    private fun nanosToMs(nanos: Long): Double = nanos / 1_000_000.0
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        val CORE_RECOVERY_LOCK = Any()
        const val MIN_DISPLAY_EDGE = 320
        const val MAX_DISPLAY_EDGE = 4096
        const val DEFAULT_FPS = 60
        const val DISPLAY_RESIZE_SETTLE_MS = 90L
        const val MIN_FPS = 30
        const val MAX_FPS = 60
        const val FRAME_PROBE_SIZE = 48
        const val FRAME_PROBE_RETRIES = 16
                const val FRAME_PROBE_DELAY_MS = 220L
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
