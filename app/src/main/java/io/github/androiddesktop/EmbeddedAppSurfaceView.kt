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
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Hosts an arbitrary third-party app through a shell-owned VirtualDisplay.
 *
 * The uid=2000 shell core owns the display and AVC encoder. The architecture is strict-trusted:
 * if the OEM does not grant the selected privileged identity ADD_TRUSTED_DISPLAY, display creation
 * fails explicitly with a capability diagnostic. No non-trusted VirtualDisplay is substituted or
 * reported as success.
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
    private val launchPlaceholder = FrameLayout(context)
    private val launchIconView = ImageView(context)
    private val statusView = TextView(context)

        @Volatile private var released = false
    @Volatile private var startInFlight = false
    @Volatile private var resizeInFlight = false
    private var resizeRunnable: Runnable? = null
    @Volatile private var coreRecoveryAttempted = false
    private var sessionInfo: PrivilegedCoreClient.TrustedDisplayInfo? = null

    private var decoder: TrustedDisplayDecoder? = null
    private var sessionStartNanos = 0L
        private var lastDisplayCreateMs: Double? = null
    private var launchAccepted = false
    private var lastLaunchResponse = ""
    private var decodedFrameSeen = false
    private var firstFrameDecoderRecoveryAttempts = 0
        private var firstFrameRelaunchAttempts = 0
    private var firstFrameRelaunchEvents = 0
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
        addView(launchPlaceholder, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        statusView.apply {
            text = "正在建立应用显示会话…"
            textSize = 10f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(176, 8, 16, 28))
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        addView(
            statusView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                leftMargin = dp(8)
                topMargin = dp(8)
            },
        )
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
        when {
            existing == null && !startInFlight -> startTrustedSession(lastViewWidth, lastViewHeight)
            existing != null -> {
                if (decoder == null) startDecoder(existing, "reused display after Surface recreation")
                if (launchAccepted) scheduleTrustedResize(lastViewWidth, lastViewHeight)
            }
        }

    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        detachDecoderForSurfaceLoss()
    }


        fun releaseSession() {
        if (released) return
        released = true
        surfaceView.holder.removeCallback(this)
        stopActiveSession(permanent = true)
    }

    fun setStatusBadgeVisible(visible: Boolean) {
        statusView.visibility = if (visible) View.VISIBLE else View.GONE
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
        if (!state.terminalFailure || state.coreConnected) return false

        if (!surfaceView.holder.surface.isValid || lastViewWidth <= 0 || lastViewHeight <= 0) {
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

        startTrustedSession(lastViewWidth, lastViewHeight)
        return true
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
        if (sessionStartNanos == 0L) sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        publish(State(null, false, false, "正在验证 uid=2000 shell core…"))

        val requestedWidth = alignEven(viewWidth.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedHeight = alignEven(viewHeight.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedFps = (display?.refreshRate ?: DEFAULT_FPS.toFloat())
            .roundToInt()
            .coerceIn(MIN_FPS, MAX_FPS)

        CoreIoDispatcher.executeDisplay {
            val coreStatus = ensureShellCore()
            if (!coreStatus.ready) {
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

            post {
                if (released || !surfaceView.holder.surface.isValid) {
                    startInFlight = false
                    CoreIoDispatcher.executeDisplay { coreClient.releaseTrustedDisplay(info.displayId) }
                    return@post
                }
                sessionInfo = info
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
        val info = sessionInfo ?: return
        if (released || !launchAccepted) return
        val requestedWidth = alignEven(viewWidth.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        val requestedHeight = alignEven(viewHeight.coerceIn(MIN_DISPLAY_EDGE, MAX_DISPLAY_EDGE))
        if (requestedWidth == info.width && requestedHeight == info.height) return
        resizeRunnable?.let(mainHandler::removeCallbacks)
        val task = Runnable {
            resizeRunnable = null
            resizeTrustedSession(requestedWidth, requestedHeight)
        }
        resizeRunnable = task
        mainHandler.postDelayed(task, DISPLAY_RESIZE_DEBOUNCE_MS)
    }

    private fun resizeTrustedSession(requestedWidth: Int, requestedHeight: Int) {
        val previous = sessionInfo ?: return
        if (released || resizeInFlight || !launchAccepted || !surfaceView.holder.surface.isValid) return
        if (requestedWidth == previous.width && requestedHeight == previous.height) return
        resizeInFlight = true
        showLaunchPlaceholder()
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
                if (released || sessionInfo?.displayId != previous.displayId) {
                    if (resized.success && next != null) {
                        CoreIoDispatcher.executeDisplay { coreClient.releaseTrustedDisplay(next.displayId) }
                    }
                    return@post
                }
                if (!resized.success || next == null) {
                    publish(
                        currentState.copy(
                            message = "${displayLabel(previous)} 保持运行；尺寸 ${requestedWidth}×${requestedHeight} 更新失败：${resized.response}",
                            terminalFailure = false,
                        ),
                    )
                                        return@post

                }

                resizeRunnable?.let(mainHandler::removeCallbacks)
                resizeRunnable = null
                decoder?.stop()
                decoder = null
                synchronized(touchQueueLock) { touchQueue.clear() }
                sessionInfo = next
                decodedFrameSeen = false
                firstFrameDecoderRecoveryAttempts = 0
                firstFrameRelaunchAttempts = 0
                lastDisplayCreateMs = elapsedMs
                publish(
                    State(
                        displayId = next.displayId,
                        coreConnected = true,
                        launched = false,
                        message = "${displayLabel(previous)} → ${displayLabel(next)} · ${next.width}×${next.height} · Task 已原位迁移，等待新尺寸首帧…",
                        displayCreateMs = elapsedMs,
                    ),
                )
                startDecoder(next, "resized trusted display with task migration")
                if (lastViewWidth > 0 && lastViewHeight > 0) {
                    scheduleTrustedResize(lastViewWidth, lastViewHeight)
                }
            }
        }
    }

    private fun displayLabel(info: PrivilegedCoreClient.TrustedDisplayInfo): String =
        if (info.trusted) "TRUSTED display=${info.displayId}" else "COMPAT display=${info.displayId} (non-trusted)"

    private data class CoreStatus(val ready: Boolean, val detail: String)


        private fun ensureShellCore(): CoreStatus = synchronized(CORE_RECOVERY_LOCK) {
        val initial = coreClient.ping(500)
        if (initial.success) {
            return@synchronized CoreStatus(
                true,
                "CORE=${initial.response} · route=${DesktopCoreNative.windowRouteLabelNative(windowRoute.ordinal)} · privilege=${DesktopCoreNative.privilegeChannelLabelNative(privilegeChannel.ordinal)}",
            )
        }

        val routePolicy = DesktopCoreNative.windowRoutePolicy(windowRoute.ordinal)
        if (!routePolicy.requiresTrustedCore) {
            return@synchronized CoreStatus(false, "路线 $windowRoute 不使用可信显示 CORE")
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
        val surface = surfaceView.holder.surface
        if (!surface.isValid) {
            terminalAndRelease("${displayLabel(info)} 已创建，但解码 Surface 无效", true)
            return
        }
                val activeDecoder = TrustedDisplayDecoder(
            streamPort = info.streamPort,
            width = info.width,
            height = info.height,
            fps = info.fps,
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
                                "${displayLabel(info)} · AVC 解码通道已出帧，等待应用启动…",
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
                    "${displayLabel(info)} 解码器启动失败：${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                    coreConnected = true,
                )
            }
    }

            private fun handleDecoderFailure(info: PrivilegedCoreClient.TrustedDisplayInfo, error: String) {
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
                    val copySucceeded = result == PixelCopy.SUCCESS
                    val rendered = copySucceeded && looksRendered(bitmap)
                    bitmap.recycle()
                    when {
                        rendered ->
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
        if (released || sessionInfo?.displayId != info.displayId || !launchAccepted) return
        firstFrameDecoderRecoveryAttempts = 0
        firstFrameRelaunchAttempts = 0
        val readyMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - sessionStartNanos)
        hideLaunchPlaceholder()
        val detailSuffix = detail?.let { " · $it" }.orEmpty()
        publish(
            State(
                info.displayId,
                true,
                true,
                "CORE ✓ · $targetPackage → ${displayLabel(info)} · 首帧 ✓ · $lastLaunchResponse$detailSuffix",
                lastDisplayCreateMs,
                readyMs,
            ),
        )
        if (lastViewWidth > 0 && lastViewHeight > 0) {
            scheduleTrustedResize(lastViewWidth, lastViewHeight)
        }
    }

    private fun confirmFirstFrameTask(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        attempt: Int,
        diagnostic: String,
        completionDetail: String,
    ) {
        CoreIoDispatcher.execute {
            val status = coreClient.taskStatus(info.displayId, targetPackage)
            post {
                if (released || sessionInfo?.displayId != info.displayId || !launchAccepted) return@post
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
        if (released || sessionInfo?.displayId != info.displayId) return
        if (attempt < FRAME_PROBE_RETRIES) {
            mainHandler.postDelayed(
                { verifyFirstFrame(info, attempt + 1) },
                FRAME_PROBE_DELAY_MS,
            )
            return
        }

        CoreIoDispatcher.execute {
            val taskStatus = coreClient.taskStatus(info.displayId, targetPackage)
            post {
                if (released || sessionInfo?.displayId != info.displayId) return@post
                val taskStillPresent = taskStatus.success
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
                            val relaunch = coreClient.launch(info.displayId, targetPackage)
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
                    launchPlaceholder.alpha = 1f
                }
            }
            .start()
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
                "sessionReadyMs=${state.sessionReadyMs?.let { "%.2f".format(it) }} message=${state.message}",
        )
        statusView.text = state.message
        statusView.visibility = if (state.launched) GONE else VISIBLE
        onState(state)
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
        const val MIN_FPS = 30
        const val MAX_FPS = 60
                const val FRAME_PROBE_SIZE = 48
        const val FRAME_PROBE_RETRIES = 16
                const val FRAME_PROBE_DELAY_MS = 220L
        const val UNIFORM_FRAME_TASK_CONFIRM_AFTER_ATTEMPT = 3
        const val MAX_FIRST_FRAME_DECODER_RECOVERY_ATTEMPTS = 1
        const val MAX_FIRST_FRAME_RELAUNCH_ATTEMPTS = 1
        const val FIRST_FRAME_DECODER_RESTART_DELAY_MS = 120L
        const val DISPLAY_RESIZE_DEBOUNCE_MS = 160L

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
