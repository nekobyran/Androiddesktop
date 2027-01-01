package io.github.androiddesktop

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import org.json.JSONObject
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
    private val initialLaunch: ((Int) -> PrivilegedCoreClient.Result)? = null,
    private val onDirectResize: (() -> Unit)? = null,
    private val onState: (State) -> Unit,

) : FrameLayout(context) {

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

    private var needsLargerViewport = false
    private var portraitLauncher = false
    private val resolution = EmbeddedDisplayResolution()

    internal fun keymapResolution(): Pair<Int, Int> =
        sessionInfo?.let { it.width to it.height } ?: (0 to 0)

    /** 输出子视图在本容器内的像素边界，首次布局前为空。 */
    internal fun keymapViewport(out: android.graphics.Rect) {
        output.view.getHitRect(out)
    }

    internal fun setKeymapResolution(width: Int, height: Int) {
        if (resolution.set(width, height)) applyResolutionChange()
    }

    internal fun setWindowAdaptation(
        enabled: Boolean,
        freeform: Boolean,
        orientation: WindowAppOrientation,
    ) {
        if (resolution.adapt(enabled, freeform, orientation)) applyResolutionChange()
    }

    private fun applyResolutionChange() {
        gridRevision++
        requestLayout()
        sessionInfo?.let(::updateOutputBufferSize)
        val size = requestedSize()
        if (size[0] > 0 && size[1] > 0) scheduleTrustedResize(size[0], size[1])
    }

    private val portraitTile get() = resolution.legacyLayout && portraitLauncher && compactViewport && !output.sameLayer

    // An app can draw its old page for several seconds during a configuration
    // change. On three-row grids use a usable layout from the outset instead
    // of assuming the first nonblack buffer belongs to the new configuration.
    private val compactViewport get() = !resolution.locked && outerWidth >= outerHeight && outerHeight in 1 until COMPACT_HEIGHT &&
        (needsLargerViewport || (outerHeight < SMALL_TILE_HEIGHT && !output.sameLayer))
    private fun fittedDensity(width: Int, height: Int): Int {
        val shortEdge = minOf(width, height)
        // Keep controls usable after compositor downscaling, without making a
        // tablet layout out of a small tile.
        val targetDp = if (compactViewport) 480 else 360
        return minOf(sessionDensityDpi, shortEdge * 160 / targetDp).coerceIn(80, 1000)
    }

    private val output = EmbeddedDisplayOutput.create(
        context,
        object : EmbeddedDisplayOutput.Listener {
            override fun onOutputReady(width: Int, height: Int) {
                this@EmbeddedAppSurfaceView.onOutputReady(width, height)
            }

            override fun onOutputLost() {
                this@EmbeddedAppSurfaceView.detachDecoderForSurfaceLoss()
            }
        },
    )
    private val launchPlaceholder = EmbeddedStartupLayer(context)
    private val launchIconView = ImageView(context)
    private val snapshotView = ImageView(context)
    private val frameCache = WindowFrameCache.session(DesktopCoreNative.desktopAppIdentity(targetPackage, targetUserId))
    private var sessionFrameCaptured = false
    private var sessionFirstFrameConfirmed = false
    private var frameCacheCaptureInFlight = false
    @Volatile private var foregroundRequested = true
    @Volatile private var renderingGeneration = 0L
    private var renderingSuspended = false
    private var restoreFailed = false
    private var backgroundSuspendRunnable: Runnable? = null
    private var unfocusedRunnable: Runnable? = null
    private var windowFocused = true
    private var unfocusedFps = 15
    private var unfocusedDelayMs = 30_000L
    private var sharedFrameBudgetFps = -1
    private var workerCpuPercent = 100
    @Volatile private var resourcePolicyGeneration = 0L
    private val frameLimitLock = Any()
    private var appliedDisplay = -1
    private var appliedLimit = -1
    private var appliedCpu = -1
    private var lastInteractionMs = 0L
    private val idleSampler = DirectIdleSampler(mainHandler, coreClient, targetPackage, targetUserId,
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    internal val idleRetryDelayMs get() = idleSampler.retryDelayMs
    @Volatile private var idleOutputRequested = false
    private val displayVisibilityLock = Any()
    private var minimizedReleaseDelayMs = 8_000L
    private var unfocusedSinceMs = SystemClock.uptimeMillis()
    /** 需求 01：失焦冻结是独立维度，不覆盖最小化（foregroundRequested）与失焦限帧状态。 */
    @Volatile private var frozen = false
    private val freezeResumeCallbacks = mutableListOf<() -> Unit>()

        @Volatile private var released = false
    @Volatile private var startInFlight = false
    @Volatile private var resizeInFlight = false
    private var resizeRunnable: Runnable? = null
    /** Size-change request time that the latency metrics measure from. */
    private var resizeRequestNanos = 0L
    /** 50 ms fast path: cached frame shown over the surface until the resize lands. */
    private var resizeSnapshotShown = false
    private var resizeSnapshotCoreDone = false
    private var resizeSnapshotTimeout: Runnable? = null
    @Volatile private var coreRecoveryAttempted = false
    private var sessionInfo: PrivilegedCoreClient.TrustedDisplayInfo? = null

    private var decoder: TrustedDisplayDecoder? = null
    private var directAttached = false
    private var awaitingTouchTarget = false
    private val outputAttached get() = directAttached || decoder != null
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
    private var pendingLaunchDisplay: Int? = null
    private var launchAccepted = false
    private var lastLaunchResponse = ""
    private var decodedFrameSeen = false
    private var probingDecoder = -1L
    private var probingRender = -1L
    private var awaitingDecoderOutput: Runnable? = null
    private var firstFrameDecoderRecoveryAttempts = 0
    private var firstFrameRelaunchAttempts = 0
    private var firstFrameRelaunchEvents = 0
    private var coreRetryAttempts = 0
    private var coreRetryRunnable: Runnable? = null
    private var outerWidth = 0
    private var outerHeight = 0
    /** Actual fitted Surface size. Touch events arrive in this coordinate space. */
    private var lastViewWidth = 0
    private var lastViewHeight = 0
    private val touches = WindowTouchQueue(coreClient, targetPackage, debugLogging) { display ->
        mainHandler.post { handleMissingTouchTarget(display) }
    }
    private var requireFreshTouch = false
    private var lastTouchX = -1
    private var lastTouchY = -1





    @Volatile
    var currentState: State = State(null, false, false, "等待 Surface")
        private set

    init {
        applyLaunchSurfaceColors()
        clipChildren = true
        isFocusable = true
        isFocusableInTouchMode = true
        output.view.setOnTouchListener { _, event ->
            forwardTouch(event)
            true
        }
        addView(output.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))

        launchPlaceholder.apply {
            alpha = 1f
            visibility = View.VISIBLE
            contentDescription = "androiddesktop-startup-placeholder"
            isClickable = false
            isFocusable = false
        }
        launchIconView.apply {
            setImageDrawable(
                runCatching { DesktopAppearance.icon(context.packageManager.getApplicationIcon(targetPackage)) }.getOrNull()
                    ?: DefaultAppIconDrawable(targetPackage.substringAfterLast('.'), "◆", targetPackage),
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

    private fun onOutputReady(width: Int, height: Int) {
        if (released) return
        // A fixed-size buffer can be larger than the view receiving MotionEvents.
        lastViewWidth = output.view.width.takeIf { it > 0 } ?: width.coerceAtLeast(1)
        lastViewHeight = output.view.height.takeIf { it > 0 } ?: height.coerceAtLeast(1)
        val existing = sessionInfo
        when {
            existing == null && !startInFlight -> {
                val requested = requestedSize()
                startTrustedSession(requested[0], requested[1])
            }
            existing != null -> {
                updateOutputBufferSize(existing)
                val size = requestedSize()
                scheduleTrustedResize(size[0], size[1])
                if (!outputAttached && !frozen && !renderingSuspended &&
                    (foregroundRequested || !launchAccepted)
                ) startDecoder(existing, "reused display after output recreation")
            }
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        outerWidth = width
        outerHeight = height
        lastViewWidth = width
        lastViewHeight = height
        output.view.requestLayout()
        if (launchAccepted && sessionInfo != null) {
            val size = requestedSize()
            scheduleTrustedResize(size[0], size[1])
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = measuredWidth - paddingLeft - paddingRight
        val h = measuredHeight - paddingTop - paddingBottom
        if (resolution.legacyLayout && portraitLauncher && !output.sameLayer && w > h && h in 1 until COMPACT_HEIGHT &&
            (needsLargerViewport || h < SMALL_TILE_HEIGHT)
        ) {
            // Use the same centered fit as Android's rotated display, without
            // an orientation change interrupting the first gesture on focus.
            output.view.measure(MeasureSpec.makeMeasureSpec((h.toFloat() * h / w).roundToInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        lastViewWidth = output.view.width
        lastViewHeight = output.view.height
    }

    // Only ordinary direct-display windows can rejoin a surviving service.
    // Never replay a file, share intent or the gesture preceding process death.
    internal fun displayPointToContent(x: Int, y: Int): android.graphics.Point? {
        val info = sessionInfo ?: return null
        return android.graphics.Point((x.toFloat() * lastViewWidth / info.width).roundToInt(),
            (y.toFloat() * lastViewHeight / info.height).roundToInt())
    }

    internal fun retainedSurface() = sessionInfo?.takeIf {
        !released && initialLaunch == null && it.codec == "surface" && it.instanceNanos > 0L &&
            sessionFirstFrameConfirmed && launchAccepted
    }
    internal val portraitOnLaunch get() = portraitLauncher

    internal fun handOffSurface(displayId: Int, instance: Long): RestoredSurface? {
        val info = retainedSurface() ?: return null
        if (info.displayId != displayId || info.instanceNanos != instance) return null
        // The configuration successor now owns the display. Tear down only this view's output.
        sessionInfo = null
        releaseSession()
        return RestoredSurface(info, portraitLauncher, null)
    }

    internal fun adoptSurface(info: PrivilegedCoreClient.TrustedDisplayInfo, portrait: Boolean) {
        check(sessionInfo == null && !isAttachedToWindow && info.codec == "surface")
        sessionInfo = info
        portraitLauncher = portrait
        launchAccepted = true
        sessionFirstFrameConfirmed = true
        sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        foregroundResumeStartNanos = sessionStartNanos
        currentState = State(info.displayId, true, false, "正在接回原应用窗口")
    }

    fun releaseSession() {
        if (released) return
        released = true
        resizeSnapshotTimeout?.let(mainHandler::removeCallbacks)
        resizeSnapshotTimeout = null
        resizeSnapshotShown = false
        frameCache.unbind(snapshotView)
        stopActiveSession(permanent = true)
        output.release()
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
        if (!output.isReady || requested[0] <= 0 || requested[1] <= 0) {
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

    /**
     * Starts this app on a managed virtual display while the host has no usable Surface.
     *
     * The background session only creates the display and launches the task. No decoder is
     * attached, so automation uses the core's on-demand display capture and hidden input paths.
     * A foreground resume moves through the normal visibility/decoder path.
     */
    fun startInBackground(width: Int, height: Int): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startInBackground(width, height) }
            return true
        }
        if (released) return false
        val active = sessionInfo
        if (active != null) return launchAccepted
        if (startInFlight || decoder != null || launchAccepted) return false
        if (width <= 0 || height <= 0) {
            publish(State(null, false, false, "后台窗口尺寸无效", terminalFailure = true))
            return false
        }
        if (!DesktopSessionService.requested) {
            publish(State(null, false, false, "后台会话已停止，禁止新开 $targetPackage", terminalFailure = true))
            return false
        }
        if (deviceLocked()) {
            publish(State(null, false, false, "设备已锁定，禁止后台新开 $targetPackage", terminalFailure = true))
            return false
        }
        if (!hostIsBackground()) return false

        val (requestedWidth, requestedHeight) = resolution.target(width, height)
        if (requestedWidth <= 0 || requestedHeight <= 0) return false
        val requestedFps = (display?.refreshRate ?: DEFAULT_FPS.toFloat())
            .roundToInt()
            .coerceIn(MIN_FPS, MAX_FPS)
        // The view may not be laid out yet; keep automation coordinates aligned with the display.
        lastViewWidth = requestedWidth
        lastViewHeight = requestedHeight

        coreRetryRunnable?.let(mainHandler::removeCallbacks)
        coreRetryRunnable = null
        startInFlight = true
        setForeground(false, immediate = true)
        showLaunchPlaceholder()
        launchAccepted = false
        lastLaunchResponse = ""
        sessionFrameCaptured = false
        sessionFirstFrameConfirmed = false
        decodedFrameSeen = false
        firstFrameDecoderRecoveryAttempts = 0
        firstFrameRelaunchAttempts = 0
        sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        initialReadyMs = null
        foregroundResumeStartNanos = 0L
        lastForegroundResumeMs = null
        publish(State(null, false, false, "后台会话：使用现有 CORE 在虚显启动 $targetPackage…"))

        CoreIoDispatcher.executeWindowStart {
            if (!backgroundStartAllowed()) {
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                false,
                                false,
                                "后台会话未启动：后台会话已结束或设备已锁定",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }
            val ping = coreClient.ping(500)
            if (!ping.success) {
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                false,
                                false,
                                "后台会话未启动：现有 CORE 不可用 · ${ping.response}",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }

            val createStart = SystemClock.elapsedRealtimeNanos()
            val created = runCatching {
                coreClient.createTrustedDisplay(
                    requestedWidth,
                    requestedHeight,
                    fittedDensity(requestedWidth, requestedHeight),
                    requestedFps,
                )
            }.getOrElse { error ->
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                true,
                                false,
                                "后台虚显创建异常：${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }
            val createMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - createStart)
            val info = created.info
            if (!created.success || info == null) {
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                true,
                                false,
                                "后台虚显创建失败：${created.response}",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }

            val profile = coreClient.setDisplayProfile(info.displayId, info.densityDpi, sessionFontScale)
            if (!profile.success) {
                releaseBackgroundDisplay(info.displayId)
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                true,
                                false,
                                "后台显示 DPI/文字配置失败：${profile.response}",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }
            if (!backgroundStartAllowed()) {
                releaseBackgroundDisplay(info.displayId)
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                true,
                                false,
                                "后台会话已结束或设备已锁定，取消启动 $targetPackage",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }

            val launch = runCatching {
                coreClient.launchBackground(info.displayId, targetPackage, targetUserId)
            }.getOrElse { error ->
                releaseBackgroundDisplay(info.displayId)
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                true,
                                false,
                                "后台启动异常：${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }
            if (!launch.success) {
                releaseBackgroundDisplay(info.displayId)
                post {
                    startInFlight = false
                    if (!released) {
                        publish(
                            State(
                                null,
                                true,
                                false,
                                "后台启动失败：${launch.response}",
                                terminalFailure = true,
                            ),
                        )
                    }
                }
                return@executeWindowStart
            }

            post {
                startInFlight = false
                if (released) {
                    releaseBackgroundDisplay(info.displayId)
                    return@post
                }
                val current = sessionInfo
                if (current != null) {
                    if (current.displayId != info.displayId) releaseBackgroundDisplay(info.displayId)
                    return@post
                }
                if (!DesktopSessionService.requested || deviceLocked()) {
                    releaseBackgroundDisplay(info.displayId)
                    publish(
                        State(
                            null,
                            true,
                            false,
                            "后台会话已结束或设备已锁定，未保留 $targetPackage",
                            terminalFailure = true,
                        ),
                    )
                    return@post
                }

                sessionInfo = info
                updateOutputBufferSize(info)
                lastDisplayCreateMs = createMs
                lastLaunchResponse = launch.response
                launchAccepted = true
                sessionFirstFrameConfirmed = false
                decodedFrameSeen = false
                publish(
                    State(
                        info.displayId,
                        true,
                        true,
                        "后台会话 ✓ · $targetPackage → ${displayLabel(info)} · ${launch.response} · 按需捕获",
                        createMs,
                    ),
                )
                if (foregroundRequested && !hostIsBackground()) {
                    foregroundResumeStartNanos = SystemClock.elapsedRealtimeNanos()
                    applyRenderingPolicy()
                } else if (foregroundRequested) {
                    // The host is still backgrounded; keep the session decoder-free.
                    setForeground(false, immediate = true)
                }
            }
        }
        return true
    }

    fun onCoreStartupFailed(detail: String) {
        if (released || sessionInfo != null || currentState.coreConnected || currentState.launched) return
        publish(
            State(
                displayId = null,
                coreConnected = false,
                launched = false,
                message = "CORE 尚未就绪，窗口保持等待并自动重试 · $detail",
                terminalFailure = false,
            ),
        )
        scheduleCoreRetry()
    }

    /**
     * CORE 未就绪时的自动重试。每 3 秒探测一次，最多 20 次（约 1 分钟）；
     * 授权完成后 [retryAfterCoreReady] 仍会立即补一次，不依赖这条定时器。
     */
    private fun scheduleCoreRetry() {
        if (released || coreRetryAttempts >= 20) return
        coreRetryRunnable?.let(mainHandler::removeCallbacks)
        coreRetryAttempts++
        val runnable = Runnable {
            coreRetryRunnable = null
            if (released || startInFlight || sessionInfo != null || currentState.launched) return@Runnable
            val requested = requestedSize()
            if (!output.isReady || requested[0] <= 0 || requested[1] <= 0) {
                scheduleCoreRetry()
                return@Runnable
            }
            startTrustedSession(requested[0], requested[1])
        }
        coreRetryRunnable = runnable
        mainHandler.postDelayed(runnable, 3_000L)
    }

    private val coldStart = LocalWindowStart(targetPackage)
    private val warmStart = LocalWindowStart(resuming = true)
    private var attachingGeneration = -1L
    private var startWhenVisible = false

    private fun startTrustedSession(viewWidth: Int, viewHeight: Int) {
        if (released || startInFlight || !output.isReady) return
        startInFlight = true
        showLaunchPlaceholder()
        launchAccepted = false
        lastLaunchResponse = ""
        sessionFrameCaptured = false
        sessionFirstFrameConfirmed = false
        decodedFrameSeen = false
        firstFrameDecoderRecoveryAttempts = 0
        firstFrameRelaunchAttempts = 0
        sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        initialReadyMs = null
        foregroundResumeStartNanos = 0L
        lastForegroundResumeMs = null
        publish(State(null, false, false, "正在验证 uid=2000 shell core…"))

        startWhenVisible = false
        coldStart.finish()
        coldStart.submit(context) { urgent ->
            if (released || !output.isReady || !foregroundRequested) {
                startWhenVisible = !released
                startInFlight = false
                coldStart.finish()
            } else {
                // A burst may have changed the grid before this app got its turn.
                val size = requestedSize()
                createWindowDisplay(
                    size[0].takeIf { it > 0 } ?: viewWidth,
                    size[1].takeIf { it > 0 } ?: viewHeight,
                    urgent,
                )
            }
        }
    }

    private fun createWindowDisplay(viewWidth: Int, viewHeight: Int, urgent: Boolean) {
        val (requestedWidth, requestedHeight) = resolution.target(viewWidth, viewHeight)
        val requestedFps = (sharedFrameBudgetFps.takeIf { it > 0 }
            ?: display?.refreshRate?.roundToInt() ?: DEFAULT_FPS).coerceIn(15, MAX_FPS)

        val detectPortrait = resolution.legacyLayout && !output.sameLayer
        val compact = compactViewport
        CoreIoDispatcher.executeWindowStart(urgent) {
            val coreStatus = ensureShellCore()
            if (!coreStatus.ready) {
                val bridge = ShizukuCoreBridge.get(context)
                if (bridge.coreStartPending()) {
                    post {
                        startInFlight = false
                        if (released) return@post
                        coldStart.finish()
                        publish(State(null, false, false, "CORE 启动仍在继续 · ${coreStatus.detail}"))
                        // Settlement may arrive while this UI commit is queued. Do not lose its
                        // retry edge merely because startInFlight was true when it was delivered.
                        if (!bridge.coreStartPending()) retryAfterCoreReady()
                    }
                    return@executeWindowStart
                }
                post {
                    startInFlight = false
                    if (released) return@post
                    coldStart.finish()
                    // CORE 未就绪不是窗口的终态：保留窗口与占位图，等授权/Shizuku 起来后
                    // 自动重试。此前这里直接 terminal，第三方窗口会一直停在应用图标。
                    publish(
                        State(
                            displayId = null,
                            coreConnected = false,
                            launched = false,
                            message = "CORE 尚未就绪，窗口保持等待并自动重试 · ${coreStatus.detail}",
                            terminalFailure = false,
                        ),
                    )
                    scheduleCoreRetry()
                }
                return@executeWindowStart
            }
            coreRetryAttempts = 0
            if (released) {
                startInFlight = false
                return@executeWindowStart
            }

            val portrait = detectPortrait &&
                WindowAppOrientation.detect(context, targetPackage, targetUserId) == WindowAppOrientation.Portrait
            val swap = portrait && compact && requestedWidth > requestedHeight
            val createStart = SystemClock.elapsedRealtimeNanos()
            val created = runCatching {
                coreClient.createTrustedDisplay(
                    if (swap) requestedHeight else requestedWidth,
                    if (swap) requestedWidth else requestedHeight,
                    fittedDensity(requestedWidth, requestedHeight),
                    requestedFps,
                    localSurface = !output.sameLayer,
                )
            }.getOrElse { error ->
                postTerminal(
                    "shell core 可信 VirtualDisplay 创建异常：${error.javaClass.simpleName}: ${error.message.orEmpty()} · ${coreStatus.detail}",
                    coreConnected = true,
                )
                return@executeWindowStart
            }
            val createMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - createStart)
            val info = created.info
            if (!created.success || info == null) {
                postTerminal(
                    "shell core 可信 VirtualDisplay 创建失败：${created.response} · ${coreStatus.detail}",
                    coreConnected = true,
                )
                return@executeWindowStart
            }

            val profile = coreClient.setDisplayProfile(info.displayId, info.densityDpi, sessionFontScale)
            if (!profile.success) {
                coreClient.releaseTrustedDisplay(info.displayId)
                postTerminal("显示 DPI/文字配置失败：${profile.response}", coreConnected = true)
                return@executeWindowStart
            }

            post {
                if (released || !output.isReady) {
                    startInFlight = false
                    coldStart.finish()
                    CoreIoDispatcher.executeDisplay { coreClient.releaseTrustedDisplay(info.displayId) }
                    return@post
                }
                sessionInfo = info
                updateOutputBufferSize(info)
                scheduleWindowResourcePolicy()
                portraitLauncher = portrait
                if (info.codec != "surface" || portraitTile) requestLayout()
                lastDisplayCreateMs = createMs
                publish(
                    State(
                        displayId = info.displayId,
                        coreConnected = true,
                        launched = false,
                        message = if (info.codec == "surface") "${displayLabel(info)} · 正在连接窗口画面…"
                            else "${displayLabel(info)} · ${info.width}×${info.height}@${info.fps} · 正在连接 AVC 流…",
                        displayCreateMs = createMs,
                    ),
                )
                startDecoder(info, coreStatus.detail)
            }
        }
    }

    private var gridResizeAfter = 0L
    private var idleCheckAfterMs = 0L
    @Volatile private var gridRevision = 0

    // The view follows the open animation immediately. Collapse consecutive
    // grid changes into a single VirtualDisplay configuration for older tiles.
    internal fun deferGridResize() {
        if (sessionInfo?.codec != "surface") return
        gridRevision++
        coldStart.cancelGridResize()
        // Under pressure Android can deliver successive opens half a second
        // apart. Reconfiguring between them can tear down an app mid-launch.
        gridResizeAfter = SystemClock.uptimeMillis() + 680L
        resizeRunnable?.let(output.view::removeCallbacks)
        resizeRunnable = null
    }

    private fun scheduleTrustedResize(viewWidth: Int, viewHeight: Int) {
        if (renderingSuspended || resizeRunnable != null || resizeInFlight) return
        val info = sessionInfo ?: return
        if (released || !launchAccepted || !foregroundRequested) return
        val (requestedWidth, requestedHeight) = resolution.plan(info, viewWidth, viewHeight)
        if (!resolution.requiresResize(info, requestedWidth, requestedHeight)) return
        if (resizeRequestNanos == 0L) resizeRequestNanos = SystemClock.elapsedRealtimeNanos()
        val task = Runnable {
            resizeRunnable = null
            if (released || renderingSuspended || sessionInfo?.displayId != info.displayId) return@Runnable
            gridResizeAfter = 0L
            val latest = requestedSize()
            val latestPlan = resolution.plan(info, latest[0], latest[1])
            resizeTrustedSession(latestPlan[0], latestPlan[1])
        }
        val wait = gridResizeAfter - SystemClock.uptimeMillis()
        if (wait > 0L) {
            val enqueue = Runnable { coldStart.queueGridResize(task) }
            resizeRunnable = enqueue
            output.view.postOnAnimationDelayed(enqueue, wait)
        } else {
            resizeRunnable = task
            output.view.postOnAnimation(task)
        }
    }

    private fun resizeTrustedSession(requestedWidth: Int, requestedHeight: Int) {
        val previous = sessionInfo ?: return
        if (released || resizeInFlight || !foregroundRequested || renderingSuspended ||
            !launchAccepted || !output.isReady) return
        if (!resolution.requiresResize(previous, requestedWidth, requestedHeight)) return
        resumeIdleOutput()
        resizeInFlight = true
        performTrustedResize(previous, requestedWidth, requestedHeight)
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
        val requestNanos = resizeRequestNanos.also { resizeRequestNanos = 0L }
        if (requestNanos > 0L) {
            WindowPerfMetrics.recordResizeRequestMs(nanosToMs(resizeStart - requestNanos))
        }
        // 50 ms perceived resize: the last confirmed frame already covers the new bounds, so the
        // window never flashes stale-size or black content while the core rebuilds the encoder.
        if (!directAttached) showResizeSnapshot()
        if (requestNanos > 0L) {
            // Perceived resize ends when the cached-frame overlay is presented, not when the
            // encoder finishes: the vsync timestamp of the next frame is the honest measure.
            android.view.Choreographer.getInstance().postFrameCallback { frameNanos ->
                if (!released && resizeSnapshotShown) {
                    val snapshotMs = nanosToMs(frameNanos - requestNanos)
                    WindowPerfMetrics.recordResizeSnapshotMs(snapshotMs)
                    Log.i("AndroiddesktopPerf", "resizeSnapshotFrameMs=${"%.2f".format(snapshotMs)}")
                }
            }
        }
        val revision = gridRevision
        CoreIoDispatcher.executeDisplay {
            if (revision != gridRevision) {
                post {
                    resizeInFlight = false
                    val latest = requestedSize()
                    scheduleTrustedResize(latest[0], latest[1])
                }
                return@executeDisplay
            }
            val resized = runCatching {
                coreClient.resizeTrustedDisplay(
                    displayId = previous.displayId,
                    packageName = targetPackage,
                    width = requestedWidth,
                    height = requestedHeight,
                    densityDpi = fittedDensity(requestedWidth, requestedHeight),
                    fps = requestedFps,
                    live = true,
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
                    hideResizeSnapshot()
                    return@post
                }
                if (!resized.success || next == null) {
                    hideResizeSnapshot()
                    WindowPerfMetrics.recordResizeCoreMs(elapsedMs)
                    Log.i(
                        "AndroiddesktopPerf",
                        "resizeLatency coreMs=${"%.2f".format(elapsedMs)} failed=true",
                    )
                    if (!foregroundRequested) {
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
                        val (latestWidth, latestHeight) = resolution.target(requested[0], requested[1])
                        if ((latestWidth != requestedWidth || latestHeight != requestedHeight) &&
                            resolution.requiresResize(previous, latestWidth, latestHeight)
                        ) {
                            scheduleTrustedResize(latestWidth, latestHeight)
                        }
                    }
                    return@post
                }

                sessionInfo = next
                // A configuration change wakes even a parked output. Do not grant
                // a fresh launch grace period to every old tile on each grid step.
                idleCheckAfterMs = maxOf(idleCheckAfterMs, SystemClock.uptimeMillis() + 2_500L)
                idleSampler.reset()
                updateOutputBufferSize(next)
                WindowPerfMetrics.recordResizeCoreMs(elapsedMs)
                val visualMs = if (requestNanos > 0L) {
                    nanosToMs(SystemClock.elapsedRealtimeNanos() - requestNanos)
                } else {
                    elapsedMs
                }
                WindowPerfMetrics.recordResizeVisualMs(visualMs)
                Log.i(
                    "AndroiddesktopPerf",
                    "resizeLatency coreMs=${"%.2f".format(elapsedMs)} visualMs=${"%.2f".format(visualMs)}",
                )
                resizeSnapshotCoreDone = true
                if (directAttached) {
                    hideResizeSnapshot()
                    onDirectResize?.invoke()
                    if (sessionFirstFrameConfirmed) checkCompactContent(next)
                } else requestLayout()
                lastDisplayCreateMs = elapsedMs
                publish(
                    currentState.copy(
                        displayId = next.displayId,
                        coreConnected = true,
                        message = "${displayLabel(next)} 原位调整为 ${next.width}×${next.height}@${next.fps}",
                        displayCreateMs = elapsedMs,
                        terminalFailure = false,
                    ),
                )
                if (!foregroundRequested) {
                    suspendBackgroundRendering(next, renderingGeneration)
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

    private fun checkCompactContent(info: PrivilegedCoreClient.TrustedDisplayInfo, settled: Boolean = false) {
        if (compactViewport || info.height >= COMPACT_HEIGHT || info.width < info.height) return
        // Only retry small, blank, still-current surfaces. Most tiles need no extra
        // graphics memory. Do not reconfigure a window in the middle of a gesture.
        val render = renderingGeneration
        val gesture = lastInteractionMs
        fun current() = !released && sessionInfo === info && render == renderingGeneration &&
            gesture == lastInteractionMs && directAttached && !resizeInFlight && foregroundRequested && !frozen
        mainHandler.postDelayed({
            if (!current() || compactViewport) return@postDelayed
            val sample = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            output.copyFrame(sample) { copied ->
                val blank = copied && current() && !WindowFrameCache.isVisibleFrame(sample)
                sample.recycle()
                if (blank) expandCompactViewport()
                else if (!settled && current()) checkCompactContent(info, settled = true)
            }
        }, if (settled) 7_500L else 850L)
    }

    private fun expandCompactViewport() {
        if (compactViewport || outerHeight !in 1 until COMPACT_HEIGHT || outerWidth < outerHeight) return
        needsLargerViewport = true
        val size = requestedSize()
        scheduleTrustedResize(size[0], size[1])
    }

    private fun displayLabel(info: PrivilegedCoreClient.TrustedDisplayInfo): String =
        if (info.trusted) "TRUSTED display=${info.displayId}" else "PUBLIC display=${info.displayId} (non-trusted)"

    private data class CoreStatus(val ready: Boolean, val detail: String)


    private fun ensureShellCore(): CoreStatus {
        val initial = coreClient.ping(500)
        if (initial.success) {
            return CoreStatus(
                true,
                "CORE=${initial.response} · route=${DesktopCoreNative.windowRouteLabelNative(windowRoute.ordinal)} · privilege=${DesktopCoreNative.privilegeChannelLabelNative(privilegeChannel.ordinal)}",
            )
        }

        if (coreRecoveryAttempted) {
            return CoreStatus(
                false,
                "桌面服务尚未就绪，正在等待连接 · ${initial.response}",
            )
        }
        coreRecoveryAttempted = true

        val recovery = PrivilegedCoreRecovery.recover(
            context = context,
            privilegeChannel = privilegeChannel,
            reason = "window:$targetPackage",
        )
        if (!recovery.coreStarted) {
            return CoreStatus(false, recovery.message)
        }
        val recovered = coreClient.ping(1_000)
        return CoreStatus(
            recovered.success,
            if (recovered.success) {
                "CORE recovered via ${recovery.channel} · route=${DesktopCoreNative.windowRouteLabelNative(windowRoute.ordinal)} · ${recovery.message}"
            } else {
                "${recovery.channel} reported CORE_READY but authenticated ping failed：${recovery.message} · ${recovered.response}"
            },
        )
    }
    private fun startDecoder(info: PrivilegedCoreClient.TrustedDisplayInfo, coreDetail: String) {
        if ((!foregroundRequested || frozen) && launchAccepted) {
            if (debugLogging) {
                Log.d(
                    "AndroiddesktopEmbedRecovery",
                    "target=$targetPackage displayId=${info.displayId} startDecoderDeferred",
                )
            }
            return
        }
        if (info.codec == "surface" && attachingGeneration == renderingGeneration) return
        val decoderEpoch = ++decoderGeneration
        decodedFrameSeen = false
        updateOutputBufferSize(info)
        val surface = output.surface
        if (surface == null || !surface.isValid) {
            terminalAndRelease("${displayLabel(info)} 已创建，但解码 Surface 无效", true)
            return
        }
        if (info.codec == "surface") {
            val generation = renderingGeneration
            attachingGeneration = generation
            fun attach(urgent: Boolean) {
                dispatchVisibility(urgent, generation, attaching = true) {
                    val attached = try {
                        coreClient.bindSurface(info.displayId, surface)
                    } catch (e: Exception) {
                        Log.w("AndroiddesktopRender", "Surface attach failed", e)
                        false
                    }
                    post {
                        if (released || decoderEpoch != decoderGeneration || generation != renderingGeneration) return@post
                        attachingGeneration = -1L
                        if (!attached) {
                            terminalAndRelease("虚拟显示无法绑定窗口画面", true)
                            return@post
                        }
                        directAttached = true
                        // setSurface returns before Android has restored the application's
                        // input window. Wait for a frame from this attachment, not the old snapshot.
                        awaitingTouchTarget = launchAccepted
                        if (launchAccepted) verifyFirstFrame(info, 0) else launchOnTrustedDisplay(info, coreDetail)
                    }
                }
            }
            // An activity returning with dozens of windows can otherwise
            // block the pressed window behind every other rebind and probe.
            if (launchAccepted && foregroundResumeStartNanos != 0L &&
                !windowFocused && !touches.hasPendingGesture()
            ) warmStart.submit { urgent -> attach(urgent || windowFocused || touches.hasPendingGesture()) }
            else attach(windowFocused || touches.hasPendingGesture())
            return
        }
        val physicalSize = android.graphics.Point().also { display?.getRealSize(it) }
        val activeDecoder = TrustedDisplayDecoder(
            streamName = info.streamName,
            connectStream = { coreClient.openDisplayStream(info.streamName, 0) },
            width = info.width,
            height = info.height,
            fps = info.fps,
            maxWidth = maxOf(physicalSize.x, info.width).coerceAtMost(MAX_DISPLAY_EDGE),
            maxHeight = maxOf(physicalSize.y, info.height).coerceAtMost(MAX_DISPLAY_EDGE),
            surface = surface,
            codecOwnership = codecOwnership,
            recoverBlackFrame = !sessionFirstFrameConfirmed && firstFrameDecoderRecoveryAttempts > 0,
            onConnected = {
                post {
                    if (decoderEpoch != decoderGeneration) return@post
                    if (released || sessionInfo?.displayId != info.displayId) return@post
                    if (launchAccepted) verifyFirstFrame(info, attempt = 0)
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
                    if (!released && decoderEpoch == decoderGeneration && launchAccepted) {
                        // 静态界面在启动后可能不再出新帧；只要解码通道已经出过帧，
                        // 首帧确认就交给输出帧检查真实内容，
                        // 不能要求“启动之后再来一帧”，否则静态应用会永远停在占位图。
                        decodedFrameSeen = true
                        if (confirmedDecoderGeneration == decoderGeneration &&
                            confirmedRenderingGeneration == renderingGeneration
                        ) {
                            if (windowFocused && SystemClock.uptimeMillis() - lastInteractionMs in 250L..2500L) {
                                cacheConfirmedSurfaceFrame()
                            }
                        } else verifyFirstFrame(info, 0)
                        if (resizeSnapshotShown && resizeSnapshotCoreDone) hideResizeSnapshot()
                    }
                }
            },
                        onError = { error ->
                post { if (decoderEpoch == decoderGeneration) handleDecoderFailure(info, error) }
            },
        )
        decoder = activeDecoder
        activeDecoder.setWorkerCpuPercent(workerCpuPercent)
        // The encoder is already publishing on the owned display. Start the app
        // while MediaCodec configures its surface, not after the decoder connects.
        runCatching { activeDecoder.start() }
            .onSuccess { if (!launchAccepted) launchOnTrustedDisplay(info, coreDetail) }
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
        touches.clear()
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
        if (output.isReady && requested[0] > 0 && requested[1] > 0) {
            startTrustedSession(requested[0], requested[1])
        }
    }

    internal fun launchBrowserUrl(intent: Intent, onResult: (Boolean) -> Unit) {
        val displayId = sessionInfo?.displayId
        if (displayId == null || released || !launchAccepted || intent.component?.packageName != targetPackage) {
            onResult(false)
            return
        }
        CoreIoDispatcher.execute {
            val result = coreClient.launchBrowserOnDisplay(displayId, targetPackage, targetUserId, intent)
            Log.i("AndroiddesktopBrowserDrop", "package=$targetPackage display=$displayId ${result.response}")
            mainHandler.post {
                onResult(result.success && !released && sessionInfo?.displayId == displayId)
            }
        }
    }

    private fun launchTarget(displayId: Int): PrivilegedCoreClient.Result =
        initialLaunch?.invoke(displayId) ?: coreClient.launch(displayId, targetPackage, targetUserId)

    private fun launchOnTrustedDisplay(info: PrivilegedCoreClient.TrustedDisplayInfo, coreDetail: String) {
        // A layout pass can reattach a Surface while the launch intent is in flight.
        if (pendingLaunchDisplay == info.displayId) return
        pendingLaunchDisplay = info.displayId
        CoreIoDispatcher.executeWindowStart {
            val launchStarted = SystemClock.elapsedRealtimeNanos()
            val launch = launchTarget(info.displayId)
            val launchMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - launchStarted)
            post {
                if (released || sessionInfo?.displayId != info.displayId) return@post
                pendingLaunchDisplay = null
                if (!launch.success) {
                    terminalAndRelease(
                        "${displayLabel(info)} 已创建，但 $targetPackage 启动失败：${launch.response} · launchMs=${"%.1f".format(launchMs)} · $coreDetail",
                        coreConnected = true,
                    )
                    return@post
                }
                lastLaunchResponse = launch.response
                Log.i("AndroiddesktopPerf", "launchAccepted display=${info.displayId} launchMs=${launchMs.toInt()}")
                launchAccepted = true
                if (directAttached) coldStart.onDirectLaunchAccepted()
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
                if (!foregroundRequested || frozen) applyRenderingPolicy() else verifyFirstFrame(info, attempt = 0)
            }
        }
    }

    private fun verifyFirstFrame(info: PrivilegedCoreClient.TrustedDisplayInfo, attempt: Int) {
        if (renderingSuspended || !outputAttached) return
        if (released || sessionInfo?.displayId != info.displayId || !launchAccepted) return
        if (hasConfirmedSurface()) return
        val probeEpoch = decoderGeneration
        val renderEpoch = renderingGeneration
        // 启动回执、解码输出与上屏回调可能同时到达，同一代只启动一条检查链。
        if (attempt == 0) {
            if (probingDecoder == probeEpoch && probingRender == renderEpoch &&
                (awaitingDecoderOutput == null || !decodedFrameSeen)) return
            awaitingDecoderOutput?.let(mainHandler::removeCallbacks)
            awaitingDecoderOutput = null
            probingDecoder = probeEpoch
            probingRender = renderEpoch
        }
        if (!directAttached && !decodedFrameSeen) {
            // No PixelCopy can confirm a decoder that has not emitted a buffer.
            // Its first output cancels this watchdog and probes immediately.
            val watchdog = Runnable {
                awaitingDecoderOutput = null
                if (!released && probeEpoch == decoderGeneration && renderEpoch == renderingGeneration) {
                    retryFirstFrame(info, FRAME_PROBE_RETRIES, "等待解码器输出超时")
                }
            }
            awaitingDecoderOutput = watchdog
            mainHandler.postDelayed(watchdog, FRAME_PROBE_DELAY_MS * (FRAME_PROBE_RETRIES - 5) + 5 * 32L)
            return
        }
        if (!output.isReady) {
            retryFirstFrame(info, attempt, "Surface 无效")
            return
        }
        // Portrait-only apps can be letterboxed into a small strip on wide tiles.
        val probeSize = if (directAttached && attempt >= 6) 128 else FRAME_PROBE_SIZE
        val bitmap = Bitmap.createBitmap(probeSize, probeSize, Bitmap.Config.ARGB_8888)
        output.copyFrame(bitmap) { copied ->
            if (released || probeEpoch != decoderGeneration || renderEpoch != renderingGeneration ||
                sessionInfo?.displayId != info.displayId
            ) {
                bitmap.recycle()
                return@copyFrame
            }
            val visible = copied && WindowFrameCache.isVisibleFrame(bitmap)
            bitmap.recycle()
            val diagnostic = "copy=$copied visible=$visible decodedFrame=$decodedFrameSeen"
            if (visible) {
                confirmFirstFrameTask(info, attempt, diagnostic)
            } else {
                retryFirstFrame(info, attempt, diagnostic)
            }
        }
    }

    private fun completeFirstFrame(info: PrivilegedCoreClient.TrustedDisplayInfo, detail: String? = null) {
        if (renderingSuspended || !outputAttached) return
        if (released || sessionInfo?.displayId != info.displayId || !launchAccepted) return
        if (confirmedDecoderGeneration == decoderGeneration && confirmedRenderingGeneration == renderingGeneration) return
        confirmedDecoderGeneration = decoderGeneration
        confirmedRenderingGeneration = renderingGeneration
        if (!sessionFirstFrameConfirmed) idleCheckAfterMs = SystemClock.uptimeMillis() + 12_000L
        sessionFirstFrameConfirmed = true
        coldStart.finish()
        warmStart.finish()
        if (directAttached) {
            decodedFrameSeen = true
            resumeTouchTarget(info.displayId)
            checkCompactContent(info)
        }
        cacheConfirmedSurfaceFrame()
        firstFrameDecoderRecoveryAttempts = 0
        firstFrameRelaunchAttempts = 0
        val now = SystemClock.elapsedRealtimeNanos()
        if (initialReadyMs == null) initialReadyMs = nanosToMs(now - sessionStartNanos)
        if (foregroundResumeStartNanos != 0L) {
            lastForegroundResumeMs = nanosToMs(now - foregroundResumeStartNanos)
            foregroundResumeStartNanos = 0L
        }
        hideLaunchPlaceholder()
        // 冻结解冻后的首帧已真实上屏，此时宿主才能安全撤掉静态覆盖层。
        flushFreezeResumeCallbacks()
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
        if (!foregroundRequested || frozen) applyRenderingPolicy()
    }

    private fun confirmFirstFrameTask(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        attempt: Int,
        diagnostic: String,
    ) {
        if (renderingSuspended || !outputAttached) return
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
                    completeFirstFrame(info, "task-confirmed rendered frame")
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
        if (renderingSuspended || !outputAttached) return
        if (released || sessionInfo?.displayId != info.displayId) return
        // A cold external app may take several seconds at high window counts.
        // Continue short probes after the task check instead of losing two seconds
        // between the app's first draw and our first confirmation.
        val lateProbe = directAttached && attempt in (FRAME_PROBE_RETRIES + 1) until DIRECT_PROBE_LIMIT
        val resumingApp = directAttached && foregroundResumeStartNanos != 0L && sessionFirstFrameConfirmed &&
            firstFrameRelaunchAttempts == 0 && initialLaunch == null
        val checkResume = resumingApp && attempt == 6
        if (!checkResume && (attempt < FRAME_PROBE_RETRIES || lateProbe)) {
            val probeEpoch = decoderGeneration
            val renderEpoch = renderingGeneration
            val delay = when {
                directAttached && attempt < 10 -> 24L
                (directAttached || decodedFrameSeen) && attempt < 20 -> 48L
                attempt < 5 -> 32L
                lateProbe && attempt < 32 -> 90L
                lateProbe -> 200L
                else -> FRAME_PROBE_DELAY_MS
            }
            mainHandler.postDelayed(
                { if (probeEpoch == decoderGeneration && renderEpoch == renderingGeneration) verifyFirstFrame(info, attempt + 1) },
                delay,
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
                if (renderingSuspended || !outputAttached) return@post
                when {
                    resumingApp && !taskStillPresent && taskStatus.response.startsWith("ERR task-status package=") -> {
                        restoreReclaimedTask(info, attempt, diagnostic)
                    }
                    checkResume -> retryFirstFrame(info, attempt + 1, diagnostic)
                    taskStillPresent && directAttached -> {
                        if (sessionFirstFrameConfirmed || attempt >= DIRECT_PROBE_LIMIT) expandCompactViewport()
                        // No decoder callback exists on this path. Leave the live surface
                        // exposed even for an all-black app, without reporting a false first frame.
                        if (launchPlaceholder.visibility == VISIBLE) hideLaunchPlaceholder()
                        // An intentionally black app must still accept input.
                        resumeTouchTarget(info.displayId)
                        mainHandler.postDelayed({
                            if (probeEpoch == decoderGeneration && renderEpoch == renderingGeneration) {
                                verifyFirstFrame(info, (attempt + 1).coerceAtMost(DIRECT_PROBE_LIMIT))
                            }
                        }, if (attempt == FRAME_PROBE_RETRIES) 64L else 2000L)
                    }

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
                        val restartEpoch = ++decoderGeneration
                        decoder?.stop()
                        decoder = null
                        mainHandler.postDelayed(
                            {
                                if (!released && decoderGeneration == restartEpoch && sessionInfo?.displayId == info.displayId) {
                                    startDecoder(
                                        info,
                                        "first-frame decoder recovery after $diagnostic",
                                    )
                                }
                            },
                            FIRST_FRAME_DECODER_RESTART_DELAY_MS,
                        )
                    }

                    !taskStillPresent && sessionFirstFrameConfirmed &&
                        taskStatus.response.startsWith("ERR task-status package=") -> {
                        terminalAndRelease("应用任务已离开此窗口，未向其他屏幕发送操作", coreConnected = true)
                    }
                    taskStillPresent || sessionFirstFrameConfirmed -> {
                        // 允许慢启动应用在后续上屏通知时继续确认，不把任务存在当成画面就绪。
                        probingDecoder = -1L
                        publish(currentState.copy(launched = sessionFirstFrameConfirmed,
                            message = "${displayLabel(info)} 等待现有应用会话的可见帧（$diagnostic）"))
                    }

                    firstFrameRelaunchAttempts < MAX_FIRST_FRAME_RELAUNCH_ATTEMPTS -> {
                        firstFrameRelaunchAttempts += 1
                        firstFrameRelaunchEvents += 1
                        val relaunchAttempt = firstFrameRelaunchAttempts
                        startInFlight = true
                        launchAccepted = false
                        probingDecoder = -1L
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
                            val relaunch = launchTarget(info.displayId)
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
                                if (!foregroundRequested || frozen) applyRenderingPolicy() else verifyFirstFrame(info, attempt = 0)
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

    private fun handleMissingTouchTarget(display: Int) {
        val info = sessionInfo ?: return
        if (released || !directAttached || !foregroundRequested || frozen || info.displayId != display ||
            !hasConfirmedSurface() || firstFrameRelaunchAttempts != 0 || initialLaunch != null) return
        // A visible application can also disappear between two interactions.
        // A fresh task must never receive a gesture aimed at the old one.
        requireFreshTouch = true
        confirmedDecoderGeneration = -1L
        showLaunchPlaceholder()
        restoreReclaimedTask(info, 0, "task ended before touch")
    }

    private fun restoreReclaimedTask(info: PrivilegedCoreClient.TrustedDisplayInfo, attempt: Int, diagnostic: String) {
        val generation = renderingGeneration
        val attachment = decoderGeneration
        firstFrameRelaunchAttempts++
        CoreIoDispatcher.executeWindowStart {
            if (released || generation != renderingGeneration || !foregroundRequested || frozen) return@executeWindowStart
            val result = coreClient.restoreTask(info.displayId, targetPackage, targetUserId)
            post {
                if (released || attachment != decoderGeneration || generation != renderingGeneration ||
                    sessionInfo?.displayId != info.displayId) return@post
                if (result.success) {
                    // A fresh task may have different controls. Never replay an old
                    // gesture against it or label a cold start as a warm resume.
                    touches.clear()
                    requireFreshTouch = true
                    foregroundResumeStartNanos = 0L
                    lastForegroundResumeMs = null
                    firstFrameRelaunchEvents++
                    probingDecoder = -1L
                    Log.i("AndroiddesktopEmbedRecovery", "target=$targetPackage displayId=${info.displayId} coldTaskRestart")
                    verifyFirstFrame(info, 0)
                } else {
                    Log.w("AndroiddesktopEmbedRecovery", "displayId=${info.displayId} recovery: ${result.response}")
                    retryFirstFrame(info, attempt + 1, diagnostic)
                }
            }
        }
    }

    /** Cache only confirmed pixels from this session while the source Surface still exists. */
    private fun cacheConfirmedSurfaceFrame() {
        if (released || !foregroundRequested || frozen || renderingSuspended || frameCacheCaptureInFlight ||
            confirmedDecoderGeneration != decoderGeneration || confirmedRenderingGeneration != renderingGeneration ||
            lastViewWidth <= 0 || lastViewHeight <= 0
        ) return
        val info = sessionInfo ?: return
        if (!output.isReady) return
        val size = previewSize(lastViewWidth, lastViewHeight)
        val frame = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
        val renderEpoch = renderingGeneration
        val decoderEpoch = decoderGeneration
        frameCacheCaptureInFlight = true
        output.copyFrame(frame) { copied ->
            frameCacheCaptureInFlight = false
            val sameSource = decoderEpoch == decoderGeneration ||
                (decoder == null && decoderEpoch + 1 == decoderGeneration)
            if (copied && !released && renderEpoch == renderingGeneration &&
                sessionInfo?.displayId == info.displayId && sameSource
            ) {
                if (frameCache.put(frame)) {
                    sessionFrameCaptured = true
                    if (!outputAttached && foregroundRequested && !frozen) showLaunchPlaceholder()
                } else frame.recycle()
            } else frame.recycle()
        }
    }

    internal fun configureStartup(host: MainActivity.DesktopHost, id: Int, app: DesktopApp) {
        launchIconView.setImageDrawable(host.resolveAppIcon(app))
        launchPlaceholder.configure(host, id)
    }

    internal fun isStarting() = launchPlaceholder.visibility == VISIBLE

    internal fun updateStartupBlur(enabled: Boolean) = launchPlaceholder.setBlurred(enabled)

    private fun showLaunchPlaceholder() {
        applyLaunchSurfaceColors()
        frameCache.bind(snapshotView, launchIconView)
        launchPlaceholder.animate().cancel()
        launchPlaceholder.alpha = 1f
        launchPlaceholder.visibility = View.VISIBLE
    }

    private fun hideLaunchPlaceholder() {
        launchPlaceholder.animate().cancel()
        if (directAttached) {
            launchPlaceholder.visibility = GONE
            launchPlaceholder.alpha = 1f
            frameCache.unbind(snapshotView)
            return
        }
        launchPlaceholder.animate()
            .alpha(0f)
            .setDuration(180L)
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction {
                if (!released) {
                    if (resizeSnapshotShown) {
                        // The resize fast path owns the same overlay; keep it until that ends.
                        launchPlaceholder.alpha = 1f
                    } else {
                        launchPlaceholder.visibility = View.GONE
                        frameCache.unbind(snapshotView)
                        launchPlaceholder.alpha = 1f
                    }
                }
            }
            .start()
    }

    /**
     * 50 ms resize fast path: the last confirmed frame is already in [WindowFrameCache], so stretch
     * it over the new bounds immediately. The bitmap stays owned by the cache (never recycled here).
     */
    private fun showResizeSnapshot() {
        if (released || resizeSnapshotShown || !hasConfirmedSurface()) return
        if (frameCache.latestFrame() == null) return
        launchPlaceholder.animate().cancel()
        launchPlaceholder.alpha = 1f
        launchPlaceholder.visibility = View.VISIBLE
        frameCache.bind(snapshotView, launchIconView)
        snapshotView.scaleType = ImageView.ScaleType.CENTER_CROP
        resizeSnapshotShown = true
        resizeSnapshotCoreDone = false
        resizeSnapshotTimeout?.let(mainHandler::removeCallbacks)
        val timeout = Runnable {
            resizeSnapshotTimeout = null
            hideResizeSnapshot()
        }
        resizeSnapshotTimeout = timeout
        mainHandler.postDelayed(timeout, RESIZE_SNAPSHOT_MAX_MS)
    }

    /** Restores the live surface once the new size produced a frame, or when the fast path times out. */
    private fun hideResizeSnapshot() {
        if (!resizeSnapshotShown) return
        resizeSnapshotShown = false
        resizeSnapshotCoreDone = false
        resizeSnapshotTimeout?.let(mainHandler::removeCallbacks)
        resizeSnapshotTimeout = null
        if (!hasConfirmedSurface()) return
        launchPlaceholder.animate().cancel()
        launchPlaceholder.animate()
            .alpha(0f)
            .setDuration(90L)
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction {
                if (!released && !resizeSnapshotShown) {
                    launchPlaceholder.visibility = View.GONE
                    frameCache.unbind(snapshotView)
                    launchPlaceholder.alpha = 1f
                }
            }
            .start()
    }

    private var elevatedSurface = false

    internal fun setOverlapSurface(above: Boolean) {
        val view = output.view as? SurfaceView ?: return
        if (elevatedSurface == above || released) return
        elevatedSurface = above
        // Media overlays stay below desktop controls but above ordinary SurfaceViews.
        // Android reads this flag on attachment. Rebind just this output; the app's
        // display and task stay alive throughout the transition.
        removeView(view)
        view.setZOrderMediaOverlay(above)
        addView(view, 0)
    }

    internal fun updateTiledFocus(focused: Boolean) {
        setWindowResourcePolicy(focused, unfocusedFps, unfocusedDelayMs, minimizedReleaseDelayMs,
            sharedFrameBudgetFps, workerCpuPercent)
    }

    fun setWindowResourcePolicy(
        focused: Boolean,
        unfocusedFps: Int,
        unfocusedDelayMs: Long,
        minimizedReleaseDelayMs: Long,
        sharedFrameBudgetFps: Int = -1,
        workerCpuPercent: Int = 100,
    ) {
        val nextFps = unfocusedFps.coerceIn(1, MAX_FPS)
        val nextDelay = unfocusedDelayMs.coerceAtLeast(0L)
        val nextRelease = minimizedReleaseDelayMs.coerceAtLeast(0L)
        val nextBudget = sharedFrameBudgetFps.coerceIn(-1, MAX_FPS)
        if (windowFocused == focused && this.unfocusedFps == nextFps &&
            this.unfocusedDelayMs == nextDelay && this.minimizedReleaseDelayMs == nextRelease &&
            this.sharedFrameBudgetFps == nextBudget && this.workerCpuPercent == workerCpuPercent
        ) return
        val releaseDelayChanged = this.minimizedReleaseDelayMs != nextRelease
        val focusChanged = windowFocused != focused
        if (focusChanged) {
            if (focused) resumeIdleOutput()
            unfocusedSinceMs = if (focused) 0L else SystemClock.uptimeMillis()
            idleSampler.reset()
        }
        windowFocused = focused
        this.unfocusedFps = nextFps
        this.unfocusedDelayMs = nextDelay
        this.minimizedReleaseDelayMs = nextRelease
        this.sharedFrameBudgetFps = nextBudget
        this.workerCpuPercent = workerCpuPercent
        decoder?.setWorkerCpuPercent(workerCpuPercent)
        // A sibling freezing redistributes the encoder budget. It must not
        // wake an idle direct display or restart its five-minute timer.
        if (focusChanged || sessionInfo?.codec != "surface") scheduleWindowResourcePolicy()
        if (focused && restoreFailed && foregroundRequested && !frozen) applyRenderingPolicy()
        val info = sessionInfo
        if (releaseDelayChanged && info != null && renderingSuspended && !foregroundRequested && !frozen) {
            val generation = renderingGeneration
            val delay = this.minimizedReleaseDelayMs
            dispatchVisibility(false, generation) {
                if (generation == renderingGeneration && !foregroundRequested && !frozen) {
                    coreClient.setDisplayVisible(info.displayId, false, delay)
                }
            }
        }
    }

    private fun scheduleWindowResourcePolicy() {
        val policyGeneration = ++resourcePolicyGeneration
        unfocusedRunnable?.let(mainHandler::removeCallbacks)
        unfocusedRunnable = null
        if (frozen || !foregroundRequested || sharedFrameBudgetFps == 0) return
        val info = sessionInfo ?: return
        if (released) return
        if (info.codec == "surface") {
            if (windowFocused && !idleOutputRequested) {
                val task = Runnable {
                    unfocusedRunnable = null
                    if (policyGeneration == resourcePolicyGeneration) checkFocusedIdle()
                }
                unfocusedRunnable = task
                mainHandler.postDelayed(task, WindowFreezeController.DEFAULT_IDLE_TIMEOUT_MS)
            }
            return
        }
        val elapsed = if (windowFocused) 0L else SystemClock.uptimeMillis() - unfocusedSinceMs
        // Rapid switches stay on the same codec. A genuinely idle tile honours
        // the configured ceiling without displacing other windows' allocations.
        val activeLimit = sharedFrameBudgetFps.takeIf { it > 0 } ?: info.fps
        val limit = if (!windowFocused && elapsed >= unfocusedDelayMs) {
            minOf(activeLimit, unfocusedFps)
        } else activeLimit
        val focused = windowFocused
        val cpuPercent = workerCpuPercent
        val delayMs = unfocusedDelayMs
        WindowFrameLimitDispatcher.execute(focused) {
            synchronized(frameLimitLock) {
                if (policyGeneration != resourcePolicyGeneration || released || !foregroundRequested || frozen) return@synchronized
                if (appliedDisplay == info.displayId && appliedLimit == limit && appliedCpu == cpuPercent) {
                    return@synchronized
                }
                val result = coreClient.setDisplayFrameLimit(info.displayId, limit, cpuPercent)
                if (result.success) {
                    appliedDisplay = info.displayId
                    appliedLimit = limit
                    appliedCpu = cpuPercent
                    Log.i(
                        "AndroiddesktopRender",
                        "frameLimit display=${info.displayId} fps=$limit workerCpuPercent=$cpuPercent focused=$focused " +
                            "delayMs=$delayMs response=${result.response}",
                    )
                } else {
                    Log.w("AndroiddesktopRender", result.response)
                }
            }
        }
        if (activeLimit > unfocusedFps && !windowFocused && elapsed < unfocusedDelayMs) {
            val task = Runnable { unfocusedRunnable = null; scheduleWindowResourcePolicy() }
            unfocusedRunnable = task
            mainHandler.postDelayed(task, unfocusedDelayMs - elapsed)
        }
    }

    /**
     * 需求 01：失焦 5 分钟后的静态帧冻结。冻结时立即停止 AVC 解码并让 trusted display
     * 停止编码/上屏（releaseDelayMs=0）；解冻时按当前前台状态恢复，不改变最小化结果。
     *
     * [onResumedFrame] 只在真实首帧确认后回调，宿主据此撤掉冻结覆盖层，避免提前露出黑帧。
     */
    fun setFrozen(frozen: Boolean, onResumedFrame: (() -> Unit)? = null) {
        if (this.frozen == frozen) {
            if (!frozen && onResumedFrame != null) {
                if (!launchAccepted || !renderingSuspended) onResumedFrame()
                else freezeResumeCallbacks += onResumedFrame
            }
            return
        }
        this.frozen = frozen
        if (frozen) warmStart.finish()
        idleOutputRequested = false
        idleSampler.reset()
        if (frozen) {
            // 进入冻结说明上一轮解冻不会再产生首帧：回调必须被执行而非丢弃，
            // 否则宿主手里的定格位图无人回收、覆盖层也可能滞留。宿主自身比对句柄，
            // 因此这里执行旧回调不会误清掉刚建立的新覆盖层。
            flushFreezeResumeCallbacks()
            // 让仍在途的前台恢复回调失效；随后由本代 suspend 直接停编码/解码。
            renderingGeneration++
            resourcePolicyGeneration++
            unfocusedRunnable?.let(mainHandler::removeCallbacks)
            unfocusedRunnable = null
            backgroundSuspendRunnable?.let(mainHandler::removeCallbacks)
            backgroundSuspendRunnable = null
            val info = sessionInfo
            if (info != null) suspendBackgroundRendering(info, renderingGeneration, releaseDelayMs = 0L)
            Log.i(
                "AndroiddesktopRender",
                "freeze enter display=${info?.displayId} launched=$launchAccepted foreground=$foregroundRequested " +
                    "decoder=${decoder != null} suspended=$renderingSuspended",
            )
        } else {
            renderingGeneration++
            if (foregroundRequested) {
                foregroundResumeStartNanos = SystemClock.elapsedRealtimeNanos()
            }
            if (onResumedFrame != null) freezeResumeCallbacks += onResumedFrame
            Log.i(
                "AndroiddesktopRender",
                "freeze exit display=${sessionInfo?.displayId} foreground=$foregroundRequested " +
                    "suspended=$renderingSuspended",
            )
            applyRenderingPolicy()
            scheduleWindowResourcePolicy()
            if (!launchAccepted || released) flushFreezeResumeCallbacks()
        }
    }

    private fun flushFreezeResumeCallbacks() {
        if (freezeResumeCallbacks.isEmpty()) return
        val callbacks = freezeResumeCallbacks.toList()
        freezeResumeCallbacks.clear()
        callbacks.forEach { runCatching(it) }
    }

    fun setForeground(foreground: Boolean, immediate: Boolean = false) {
        if (foregroundRequested == foreground && (!immediate ||
                (!foreground && renderingSuspended && backgroundSuspendRunnable == null))) return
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
        if (foreground && !windowFocused) unfocusedSinceMs = SystemClock.uptimeMillis()
        if (!foreground) warmStart.finish()
        idleSampler.reset()
        renderingGeneration++
        if (foreground && startWhenVisible && sessionInfo == null && output.isReady) {
            val size = requestedSize()
            startTrustedSession(size[0], size[1])
            return
        }
        if (foreground) {
            resumeIdleOutput()
            scheduleWindowResourcePolicy()
        } else {
            resourcePolicyGeneration++
            unfocusedRunnable?.let(mainHandler::removeCallbacks)
            unfocusedRunnable = null
        }
        if (foreground && decoder?.isRunning == false) {
            decoderGeneration++
            decoder = null
        }
        if (foreground && !frozen && !renderingSuspended && outputAttached && currentState.launched) {
            confirmedRenderingGeneration = renderingGeneration
            foregroundResumeStartNanos = 0L
            val requested = requestedSize()
            scheduleTrustedResize(requested[0], requested[1])
            return
        }
        foregroundResumeStartNanos = if (foreground && launchAccepted) SystemClock.elapsedRealtimeNanos() else 0L
        if (!foreground && !frozen && !immediate && launchAccepted && currentState.launched && !renderingSuspended) {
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

    internal fun prioritizeInteraction() {
        coldStart.prioritize()
        resumeIdleOutput()
    }

    internal fun resumeIdleOutput() {
        warmStart.prioritize()
        if (!idleOutputRequested) return
        requestIdleOutput(false)
        if (windowFocused) scheduleWindowResourcePolicy()
    }

    // A visible, focused video, recording or changing view must stay live. Compare
    // two tiny samples only after a full idle period, never during normal input.
    private fun checkFocusedIdle() {
        if (!windowFocused || !foregroundRequested || released || frozen) return
        val timeout = WindowFreezeController.DEFAULT_IDLE_TIMEOUT_MS
        val elapsed = SystemClock.uptimeMillis() - lastInteractionMs
        if (elapsed < timeout) {
            val later = Runnable { unfocusedRunnable = null; checkFocusedIdle() }
            unfocusedRunnable = later
            mainHandler.postDelayed(later, timeout - elapsed)
            return
        }
        var owner = parent
        while (owner != null && owner !is BorderlessDesktopWindow) owner = owner.parent
        val frame = owner as? BorderlessDesktopWindow ?: return
        val interaction = lastInteractionMs
        val generation = resourcePolicyGeneration
        fun available() = generation == resourcePolicyGeneration && !released && windowFocused &&
            foregroundRequested && !frozen && directAttached && hasConfirmedSurface() && output.isReady &&
            lastInteractionMs == interaction && !frame.fullscreen && !DesktopCapturePanel.isRecording(frame.windowId) &&
            context.getSystemService(android.media.AudioManager::class.java)?.isMusicActive == false
        fun retry() {
            if (generation == resourcePolicyGeneration && !released) scheduleWindowResourcePolicy()
        }
        if (!available()) return retry()
        val first = Bitmap.createBitmap(FRAME_PROBE_SIZE, FRAME_PROBE_SIZE, Bitmap.Config.ARGB_8888)
        output.copyFrame(first) { copied ->
            if (!copied || !available()) {
                first.recycle()
                retry()
                return@copyFrame
            }
            checkIdleOutput(focused = true) { busy ->
                if (busy != false || !available()) {
                    first.recycle()
                    retry()
                    return@checkIdleOutput
                }
                val last = Bitmap.createBitmap(first.width, first.height, Bitmap.Config.ARGB_8888)
                output.copyFrame(last) { success ->
                    val quiet = success && available() && WindowFrameCache.isVisibleFrame(first) && first.sameAs(last)
                    first.recycle()
                    last.recycle()
                    if (quiet) requestIdleOutput(true) else retry()
                }
            }
        }
    }

    private fun requestIdleOutput(idle: Boolean) {
        val info = sessionInfo ?: return
        if (idleOutputRequested == idle || info.codec != "surface") return
        idleOutputRequested = idle
        val generation = renderingGeneration
        dispatchVisibility(!idle, generation) {
            if (idleOutputRequested != idle || frozen || !foregroundRequested) return@dispatchVisibility
            val result = coreClient.setDisplayIdleOutput(info.displayId, idle)
            if (!result.success) {
                Log.w("AndroiddesktopRender", "display=${info.displayId} idle=$idle ${result.response}")
                mainHandler.post {
                    if (generation == renderingGeneration && idleOutputRequested == idle && sessionInfo === info) {
                        idleOutputRequested = !idle
                    }
                }
            } else if (debugLogging) {
                Log.i("AndroiddesktopRender", "idle output display=${info.displayId} parked=$idle")
            }
        }
    }

    // Power cycling a quiet display may move controls under the first tap.
    // Measure actual work, not identical pixels:
    // a stationary sensor dial can still consume most of a core.
    private fun checkIdleOutput(focused: Boolean, onBusy: (Boolean?) -> Unit) {
        val info = sessionInfo
        if (!directAttached || info == null) {
            onBusy(true)
            return
        }
        var parentView = parent
        while (parentView != null && parentView !is BorderlessDesktopWindow) parentView = parentView.parent
        val ownerId = (parentView as? BorderlessDesktopWindow)?.windowId
        val attachment = decoderGeneration
        val rendering = renderingGeneration
        val interaction = lastInteractionMs
        fun current() = sessionInfo === info && !resizeInFlight && (ownerId == null || !DesktopCapturePanel.isRecording(ownerId)) &&
            context.getSystemService(android.media.AudioManager::class.java)?.isMusicActive == false &&
            !released && attachment == decoderGeneration && rendering == renderingGeneration &&
            lastInteractionMs == interaction && windowFocused == focused && foregroundRequested && directAttached && output.isReady
        if (!current() || (interaction > 0L && SystemClock.uptimeMillis() - interaction < WindowFreezeController.DEFAULT_IDLE_TIMEOUT_MS)) {
            onBusy(null)
            return
        }
        idleSampler.check(info.displayId, focused, idleOutputRequested, ::current, onBusy)
    }

    // A detached producer is no longer a reliable PixelCopy source. Take a
    // valid current sample first and keep it until the second CPU decision.
    internal fun captureIdleFrame(done: (Bitmap?) -> Unit, capture: ((Bitmap?) -> Unit) -> Unit) {
        idleSampler.retryDelayMs = WindowFreezeController.CAPTURE_RETRY_DELAY_MS
        if (!directAttached) return capture(done)
        val info = sessionInfo
        val gesture = lastInteractionMs
        val epoch = renderingGeneration
        val attached = decoderGeneration
        fun current() = !released && info === sessionInfo && epoch == renderingGeneration &&
            attached == decoderGeneration && directAttached && hasConfirmedSurface() && !windowFocused &&
            gesture == lastInteractionMs && foregroundRequested && !frozen && !resizeInFlight &&
            context.getSystemService(android.media.AudioManager::class.java)?.isMusicActive == false
        if (!current()) return done(null)
        val now = SystemClock.uptimeMillis()
        val quietAfter = maxOf(idleCheckAfterMs,
            if (gesture > 0L) gesture + WindowFreezeController.DEFAULT_IDLE_TIMEOUT_MS else 0L)
        if (now < quietAfter) {
            idleSampler.retryDelayMs = quietAfter - now
            return done(null)
        }
        val sleepAfter = maxOf(unfocusedSinceMs + unfocusedDelayMs.coerceAtLeast(15_000L), coldStart.sleepDeadline(now))
        checkIdleOutput(focused = false) { busy ->
            if (busy == null || !current()) return@checkIdleOutput done(null)
            if (idleOutputRequested) {
                if (!busy || now < sleepAfter) {
                    idleSampler.retryDelayMs = if (busy) sleepAfter - now else 120_000L
                    return@checkIdleOutput done(null)
                }
                // Never transfer cache ownership to an overlay that recycles its image.
                val frame = frameCache.get()
                if (frame == null) resumeIdleOutput()
                return@checkIdleOutput done(frame?.copy(Bitmap.Config.ARGB_8888, false))
            }
            capture captured@{ frame ->
                if (frame == null) return@captured done(null)
                if (!current()) {
                    frame.recycle()
                    return@captured done(null)
                }
                if (!idleSampler.hasSample && now >= sleepAfter) return@captured done(frame)
                if (frameCache.put(frame)) {
                    sessionFrameCaptured = true
                    requestIdleOutput(true)
                    idleSampler.retryDelayMs = if (busy) maxOf(1_250L, sleepAfter - now) else 120_000L
                } else frame.recycle()
                done(null)
            }
        }
    }

    /** Captured Surface pixels are private; cached placeholder pixels remain owned by WindowFrameCache. */
    internal data class PreviewPixels(val bitmap: Bitmap, val callerOwned: Boolean)

    internal fun canCheckEarly() = directAttached && hasConfirmedSurface() && !resizeInFlight &&
        context.getSystemService(android.media.AudioManager::class.java)?.isMusicActive == false

    internal fun hasConfirmedSurface(): Boolean = currentState.launched &&
        confirmedDecoderGeneration == decoderGeneration && confirmedRenderingGeneration == renderingGeneration

    /** Rolling resize/preview percentiles (JSON) for host logs and adb tooling. */
    fun performanceSnapshot(): String = WindowPerfMetrics.snapshot()

    /** Same foreground and confirmed-frame boundary as preview capture; never resumes the decoder. */
    internal fun titleBarCaptureSurface(): SurfaceView? {
        if (output.sameLayer) return null
        val surfaceView = output.view as? SurfaceView ?: return null
        return surfaceView.takeIf {
            !released && foregroundRequested && !frozen && !renderingSuspended &&
                hasConfirmedSurface() && launchPlaceholder.visibility != View.VISIBLE &&
                it.isShown && output.isReady
        }
    }

    /** TextureView output is already part of the window display list; do not copy it again. */
    internal fun titleBarUsesViewLayer(): Boolean = output.sameLayer

    /** Copy this app's output rather than the Activity window, which may contain overlapping apps. */
    internal fun capturePreviewPixels(
        width: Int,
        height: Int,
        fullResolution: Boolean = false,
        liveOnly: Boolean = false,
        onCaptured: (PreviewPixels?) -> Unit,
    ) {
        val startedNanos = SystemClock.elapsedRealtimeNanos()
        val deliver: (PreviewPixels?) -> Unit = { pixels ->
            WindowPerfMetrics.recordPreviewCaptureMs(nanosToMs(SystemClock.elapsedRealtimeNanos() - startedNanos))
            onCaptured(pixels)
        }
        if (released) {
            deliver(null)
            return
        }
        if ((!foregroundRequested && backgroundSuspendRunnable == null) || renderingSuspended ||
            (launchPlaceholder.visibility == View.VISIBLE && !hasConfirmedSurface()) ||
            !output.isReady || Build.VERSION.SDK_INT < Build.VERSION_CODES.O
        ) {
            if (fullResolution || liveOnly) {
                deliver(null)
                return
            }
            val cached = if (sessionFrameCaptured) frameCache.get() else null
            val frame = cached?.let { compositePreview(it, width, height) }
            deliver(frame?.let { PreviewPixels(it, callerOwned = it !== cached) })
            return
        }
        val target = if (fullResolution) intArrayOf(width.coerceAtLeast(1), height.coerceAtLeast(1)) else previewSize(width, height)
        val contentSize = previewContentSize(
            target[0],
            target[1],
            lastViewWidth.takeIf { it > 0 } ?: sessionInfo?.width ?: 1,
            lastViewHeight.takeIf { it > 0 } ?: sessionInfo?.height ?: 1,
        )
        val copied = Bitmap.createBitmap(contentSize[0], contentSize[1], Bitmap.Config.ARGB_8888)
        val generation = renderingGeneration
        val captureDecoderGeneration = decoderGeneration
        val onCopyFailure = {
            copied.recycle()
            if (fullResolution || liveOnly) {
                deliver(null)
            } else {
                val cached = if (sessionFrameCaptured) frameCache.get() else null
                val frame = cached?.let { compositePreview(it, target[0], target[1]) }
                deliver(frame?.let { PreviewPixels(it, callerOwned = it !== cached) })
            }
        }
        output.copyFrame(copied) { copiedSuccessfully ->
            if (copiedSuccessfully && !released && generation == renderingGeneration &&
                captureDecoderGeneration == decoderGeneration && (foregroundRequested || backgroundSuspendRunnable != null) &&
                WindowFrameCache.isVisibleFrame(copied)
            ) {
                val frame = compositePreview(copied, target[0], target[1], fullResolution)
                if (frame !== copied) copied.recycle()
                deliver(PreviewPixels(frame, callerOwned = true))
            } else {
                onCopyFailure()
            }
        }
    }

    private fun previewSize(width: Int, height: Int): IntArray {
        val rawWidth = width.coerceAtLeast(1).toFloat()
        val rawHeight = height.coerceAtLeast(1).toFloat()
        // Title-bar/Dock thumbnails are small; 480 px keeps captures cheap and still crisp.
        val scale = minOf(1f, PREVIEW_MAX_EDGE_PX.toFloat() / maxOf(rawWidth, rawHeight))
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

    private fun updateOutputBufferSize(info: PrivilegedCoreClient.TrustedDisplayInfo) {
        if (decoder != null) return
        if (output.sameLayer || (info.codec == "surface" && (resolution.fixedBuffer || compactViewport))) {
            output.setBufferSize(info.width, info.height)
        } else {
            output.setBufferSize(0, 0)
        }
    }

    private fun compositePreview(source: Bitmap, width: Int, height: Int, fullResolution: Boolean = false): Bitmap {
        val target = if (fullResolution) intArrayOf(width.coerceAtLeast(1), height.coerceAtLeast(1)) else previewSize(width, height)
        val content = previewContentSize(target[0], target[1], source.width, source.height)
        if (content[0] == source.width && content[1] == source.height &&
            target[0] == source.width && target[1] == source.height
        ) {
            return source
        }
        val frame = Bitmap.createBitmap(target[0], target[1], Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(frame)
        canvas.drawColor(Material3Tokens.SurfaceContainerLow)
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
        val fitted = fittedDensity(info.width, info.height)
        CoreIoDispatcher.executeDisplay {
            val result = coreClient.setDisplayProfile(info.displayId, fitted, fontScale)
            post {
                val currentInfo = sessionInfo ?: return@post
                if (released || currentInfo.displayId != info.displayId ||
                    sessionDensityDpi != densityDpi || sessionFontScale != fontScale) return@post
                if (result.success) {
                    sessionInfo = currentInfo.copy(densityDpi = fitted)
                    Log.i("AndroiddesktopScale", "displayProfile display=${info.displayId} density=$densityDpi fontScale=$fontScale taskRetained=true")
                } else publish(currentState.copy(message = "显示配置更新失败：${result.response}"))
            }
        }
    }

    private fun dispatchVisibility(focused: Boolean, generation: Long, attaching: Boolean = false, work: () -> Unit) {
        val current: () -> Unit = {
            synchronized(displayVisibilityLock) {
                if (!released && generation == renderingGeneration) work()
            }
        }
        // New display attachments must not queue behind every existing tile's resize.
        if (attaching && !focused) CoreIoDispatcher.executeWindowStart(block = current)
        else WindowFrameLimitDispatcher.execute(focused, current)
    }

    private fun applyRenderingPolicy() {
        val info = sessionInfo ?: return
        if (released || !launchAccepted) return
        val shouldRender = foregroundRequested && !frozen
        if (!shouldRender && backgroundSuspendRunnable != null) return
        val generation = renderingGeneration
        if (shouldRender) {
            restoreFailed = false
            val requested = requestedSize()
            val (requestedWidth, requestedHeight) = resolution.target(requested[0], requested[1])
            val resize = requested[0] > 0 && requested[1] > 0 &&
                resolution.requiresResize(info, requestedWidth, requestedHeight)
            if (info.codec == "surface" && !resize) {
                // No visibility IPC is required before attaching the real surface.
                renderingSuspended = false
                if (outputAttached) verifyFirstFrame(info, 0)
                else if (output.isReady) startDecoder(info, "foreground restore")
                return
            }
            dispatchVisibility(windowFocused, generation) {
                if (!foregroundRequested || frozen) return@dispatchVisibility
                val resized = if (resize) {
                    coreClient.resizeTrustedDisplay(info.displayId, targetPackage,
                        requestedWidth, requestedHeight, fittedDensity(requestedWidth, requestedHeight), info.fps)
                        .takeIf { it.success }?.info
                } else null
                val result = if (info.codec == "surface") PrivilegedCoreClient.Result(true, "attach on output ready")
                    else coreClient.setDisplayVisible(info.displayId, true)
                post {
                    val currentInfo = sessionInfo ?: return@post
                    if (released || generation != renderingGeneration || currentInfo.displayId != info.displayId) return@post
                    if (!result.success) {
                        restoreFailed = true
                        Log.w("AndroiddesktopRender", result.response)
                        publish(currentState.copy(message = "窗口画面恢复失败：${result.response}"))
                        return@post
                    }
                    renderingSuspended = false
                    val resumedInfo = resized ?: currentInfo
                    sessionInfo = resumedInfo
                    updateOutputBufferSize(resumedInfo)
                    requestLayout()
                    if (resized != null && (resized.width != currentInfo.width || resized.height != currentInfo.height)) {
                        decoder?.stop()
                        decoder = null
                        decodedFrameSeen = false
                    }
                    showLaunchPlaceholder()
                    if (!outputAttached && output.isReady) startDecoder(resumedInfo, "foreground restore")
                    else if (outputAttached) verifyFirstFrame(resumedInfo, 0)
                    val latest = requestedSize()
                    scheduleTrustedResize(latest[0], latest[1])
                }
            }
            return
        }
        if (renderingSuspended) {
            // A previous foreground request may already be running on the display queue.
            // Queue the final hidden state after it, even though the decoder is already stopped.
            suspendBackgroundRendering(info, generation)
            return
        }
        if (!currentState.launched || confirmedDecoderGeneration != decoderGeneration) {
            // 首帧尚未确认时没有可保存的真实画面；最小化直接停流，不截启动占位图。
            suspendBackgroundRendering(info, generation)
            return
        }
        if (!output.isReady) {
            suspendBackgroundRendering(info, generation)
            return
        }
        val longest = maxOf(lastViewWidth, lastViewHeight).coerceAtLeast(1)
        val ratio = minOf(1f, 640f / longest)
        val bitmap = Bitmap.createBitmap((lastViewWidth * ratio).roundToInt().coerceAtLeast(1), (lastViewHeight * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val captureDecoderGeneration = decoderGeneration
        output.copyFrame(bitmap) { copied ->
            if (copied && !released && generation == renderingGeneration &&
                captureDecoderGeneration == decoderGeneration && sessionInfo?.displayId == info.displayId) {
                if (frameCache.put(bitmap)) sessionFrameCaptured = true else bitmap.recycle()
            }
            else bitmap.recycle()
            if ((foregroundRequested && !frozen) || generation != renderingGeneration || captureDecoderGeneration != decoderGeneration) return@copyFrame
            suspendBackgroundRendering(info, generation)
        }
    }

    private fun suspendBackgroundRendering(
        info: PrivilegedCoreClient.TrustedDisplayInfo,
        generation: Long,
        releaseDelayMs: Long = minimizedReleaseDelayMs,
    ) {
            if (released || (foregroundRequested && !frozen) || generation != renderingGeneration) return
            showLaunchPlaceholder()
            decoderGeneration++
            idleOutputRequested = false
            directAttached = false
            touches.clear()
            decoder?.stop()
            decoder = null
            renderingSuspended = true
            dispatchVisibility(false, generation) {
                if (foregroundRequested && !frozen) return@dispatchVisibility
                val keepWarm = if (frozen && info.codec == "surface") 0L else releaseDelayMs
                val paused = coreClient.setDisplayVisible(info.displayId, false, keepWarm)
                post {
                    if (released || generation != renderingGeneration || sessionInfo?.displayId != info.displayId) return@post
                    if (paused.success) {
                        renderingSuspended = true
                        val snapshot = frameCache.get()
                        Log.i(
                            "AndroiddesktopRender",
                            "background snapshot=${snapshot?.width}x${snapshot?.height} display=${info.displayId} " +
                                "frozen=$frozen releaseDelayMs=$releaseDelayMs response=${paused.response}",
                        )
                    } else {
                        renderingSuspended = false
                        Log.w("AndroiddesktopRender", paused.response)
                    }
                }
            }
    }

    private fun forwardTouch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) coldStart.prioritize()
        val info = sessionInfo ?: return
        val action = event.actionMasked
        if (action !in SUPPORTED_TOUCH_ACTIONS) return
        if (requireFreshTouch) {
            if (action != MotionEvent.ACTION_DOWN || !hasConfirmedSurface()) return
            requireFreshTouch = false
        }
        lastInteractionMs = event.eventTime
        idleSampler.reset()
        var keepFocus = false
        if (action == MotionEvent.ACTION_DOWN) {
            resumeIdleOutput()
            var ancestor = parent
            while (ancestor != null && ancestor !is NiriWindowLayer) ancestor = ancestor.parent
            keepFocus = ancestor is NiriWindowLayer && !ancestor.ownsFocusGesture(event)
            if (!keepFocus) requestFocus()
        }

        val viewWidth = lastViewWidth.coerceAtLeast(1)
        val viewHeight = lastViewHeight.coerceAtLeast(1)
        fun forward(sampleX: Float, sampleY: Float, time: Long) {
            val x = (sampleX / viewWidth * info.width).roundToInt().coerceIn(0, info.width - 1)
            val y = (sampleY / viewHeight * info.height).roundToInt().coerceIn(0, info.height - 1)
            // Split pointer events produce a MOVE in every sibling, including
            // fingers that have not changed position. Do not send empty moves.
            if (action == MotionEvent.ACTION_MOVE && x == lastTouchX && y == lastTouchY) return
            lastTouchX = x
            lastTouchY = y
            touches.enqueue(
                WindowTouch(
                    displayId = info.displayId,
                    action = action,
                    x = x,
                    y = y,
                    downTimeMs = event.downTime,
                    eventTimeMs = time.coerceAtLeast(event.downTime),
                    keepFocus = keepFocus,
                    localSurface = info.codec == "surface",
                ),
                waiting = info.codec == "surface" && (!directAttached || awaitingTouchTarget),
            )
        }
        // A restore can batch the entire swipe into one MOVE. Preserve its path
        // across touch slop without sending the entire stale history.
        if (action == MotionEvent.ACTION_MOVE && event.historySize > 0 &&
            event.eventTime - event.getHistoricalEventTime(0) >= 16L
        ) {
            val middle = event.historySize / 2
            forward(event.getHistoricalX(middle), event.getHistoricalY(middle), event.getHistoricalEventTime(middle))
        }
        forward(event.x, event.y, event.eventTime)
    }

    /** 返回实际核心统计与该虚拟显示的系统无障碍树，不更改窗口焦点或最小化状态。 */
    fun observeAutomation(done: (ShellCommandResult) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { observeAutomation(done) }
            return
        }
        val info = sessionInfo
        if (released || info == null || !launchAccepted) {
            done(ShellCommandResult(false, "错误：目标 Android 窗口没有可用的显示会话"))
            return
        }
        val state = JSONObject()
            .put("display_id", info.displayId)
            .put("display_width_px", info.width)
            .put("display_height_px", info.height)
            .put("content_width_px", lastViewWidth)
            .put("content_height_px", lastViewHeight)
            .put("package", targetPackage)
            .put("focused", windowFocused)
            .put("foreground_requested", foregroundRequested)
            .put("frozen", frozen)
            .put("rendering_suspended", renderingSuspended)
            .put("direct_surface_attached", directAttached)
            .put("decoder_reference_attached", decoder != null)
            .put("decoder_running", decoder?.isRunning == true)
            .put("decoder_native_release", "unverified")
            .put("decoded_frame_seen", decodedFrameSeen)
            .put("configured_unfocused_fps", unfocusedFps)
            .put("unfocused_delay_ms", unfocusedDelayMs)
        CoreIoDispatcher.execute {
            val stats = coreClient.displayStats(info.displayId)
            val accessibility = if (Build.VERSION.SDK_INT >= 36) {
                DesktopWindowAccessibilityService.observe(context.applicationContext, info.displayId)
            } else {
                val tree = coreClient.displayAccessibility(info.displayId)
                if (tree.success) {
                    runCatching { JSONObject(tree.response.removePrefix("OK ")) }.getOrNull()
                        ?: JSONObject().put("available", false).put("reason", "invalid core response")
                } else JSONObject().put("available", false).put("reason", tree.response)
            }
            val output = JSONObject().put("state", state)
            if (stats.success) {
                val values = JSONObject()
                stats.response.split(' ').drop(2).forEach { part ->
                    val split = part.indexOf('=')
                    if (split <= 0) return@forEach
                    val key = part.substring(0, split)
                    val raw = part.substring(split + 1)
                    val value: Any = when (raw) {
                        "true" -> true
                        "false" -> false
                        else -> raw.toLongOrNull() ?: raw
                    }
                    values.put(key, value)
                }
                output.put("resources", values)
            } else output.put("resources_error", stats.response)
            output.put("accessibility", accessibility)
            mainHandler.post {
                if (released || sessionInfo?.displayId != info.displayId) done(ShellCommandResult(false, "错误：窗口会话已关闭"))
                else done(ShellCommandResult(stats.success, output.toString()))
            }
        }
    }

    /** 截取当前真实 display；成功时位图所有权转交调用方。 */
    fun captureAutomationFrame(done: (Bitmap?, String) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { captureAutomationFrame(done) }
            return
        }
        val info = sessionInfo
        if (released || info == null || !launchAccepted) {
            done(null, "目标 Android 窗口没有可用的显示会话")
            return
        }
        CoreIoDispatcher.execute {
            val capture = coreClient.captureDisplay(info.displayId)
            mainHandler.post {
                if (released || sessionInfo?.displayId != info.displayId) {
                    capture.bitmap?.recycle()
                    done(null, "窗口会话已关闭")
                } else done(capture.bitmap, capture.response)
            }
        }
    }

    /** 坐标相对本内容视图；结果为核心输入接口的确认，不改变桌面焦点。 */
    fun performAutomation(action: String, args: JSONObject, done: (ShellCommandResult) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { performAutomation(action, args, done) }
            return
        }
        val info = sessionInfo
        if (released || info == null || !launchAccepted) {
            done(ShellCommandResult(false, "错误：目标 Android 窗口没有可用的显示会话"))
            return
        }
        lastInteractionMs = SystemClock.uptimeMillis()
        idleSampler.reset()
        resumeIdleOutput()
        val viewWidth = lastViewWidth
        val viewHeight = lastViewHeight
        val useDisplayCoordinates = args.optString("coordinate_space") == "display"
        val coordinateWidth = if (useDisplayCoordinates) info.width else viewWidth
        val coordinateHeight = if (useDisplayCoordinates) info.height else viewHeight
        fun point(xKey: String, yKey: String): Pair<Int, Int>? {
            if (coordinateWidth <= 0 || coordinateHeight <= 0) return null
            val x = args.optDouble(xKey, Double.NaN)
            val y = args.optDouble(yKey, Double.NaN)
            if (!x.isFinite() || !y.isFinite() || x < 0 || y < 0 || x >= coordinateWidth || y >= coordinateHeight) return null
            if (useDisplayCoordinates) return x.toInt() to y.toInt()
            return (x * info.width / coordinateWidth).toInt() to (y * info.height / coordinateHeight).toInt()
        }
        val operation: (() -> PrivilegedCoreClient.Result) = when (action.lowercase()) {
            "tap", "click" -> {
                val (x, y) = point("x", "y") ?: run {
                    done(ShellCommandResult(false, "错误：点击坐标不在窗口内容范围内")); return
                }
                val send: () -> PrivilegedCoreClient.Result = { coreClient.tap(info.displayId, x, y) }
                send
            }
            "key" -> {
                val raw = args.optString("key").trim()
                val code = raw.toIntOrNull() ?: KeyEvent.keyCodeFromString(
                    if (raw.startsWith("KEYCODE_", ignoreCase = true)) raw.uppercase() else "KEYCODE_${raw.uppercase()}",
                )
                if (code <= KeyEvent.KEYCODE_UNKNOWN) {
                    done(ShellCommandResult(false, "错误：无效的 Android 按键 $raw")); return
                }
                if ((!foregroundRequested || !isShown) && !isWindowKey(code)) {
                    done(ShellCommandResult(false, "后台窗口只能接收应用内导航和编辑按键"))
                    return
                }
                val send: () -> PrivilegedCoreClient.Result = { coreClient.key(info.displayId, code) }
                send
            }
            "text" -> {
                val value = args.optString("text")
                val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(value.toCharArray())
                if (value.isEmpty() || events.isNullOrEmpty()) {
                    done(ShellCommandResult(false, "错误：文字为空或无法由 Android 虚拟键盘输入")); return
                }
                val send: () -> PrivilegedCoreClient.Result = {
                    var result = coreClient.keyboard(info.displayId, events[0].action, events[0].keyCode, events[0].metaState, events[0].repeatCount)
                    for (event in events.drop(1)) {
                        if (!result.success) break
                        result = coreClient.keyboard(info.displayId, event.action, event.keyCode, event.metaState, event.repeatCount)
                    }
                    result
                }
                send
            }
            "swipe" -> {
                val start = point("x", "y")
                val end = point("end_x", "end_y")
                if (start == null || end == null) {
                    done(ShellCommandResult(false, "错误：滑动坐标不在窗口内容范围内")); return
                }
                val duration = args.optLong("duration_ms", 300L).coerceIn(50L, 5_000L)
                val send: () -> PrivilegedCoreClient.Result = {
                    val down = SystemClock.uptimeMillis()
                    var result = coreClient.touch(info.displayId, MotionEvent.ACTION_DOWN, start.first, start.second, down, down)
                    val steps = (duration / 32L).toInt().coerceAtLeast(1)
                    for (step in 1..steps) {
                        if (!result.success) break
                        val target = down + duration * step / steps
                        val delay = target - SystemClock.uptimeMillis()
                        if (delay > 0) Thread.sleep(delay)
                        val x = start.first + (end.first - start.first) * step / steps
                        val y = start.second + (end.second - start.second) * step / steps
                        result = coreClient.touch(info.displayId, if (step == steps) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE, x, y, down, SystemClock.uptimeMillis())
                    }
                    if (!result.success) coreClient.touch(info.displayId, MotionEvent.ACTION_CANCEL, start.first, start.second, down, SystemClock.uptimeMillis())
                    result
                }
                send
            }
            else -> {
                done(ShellCommandResult(false, "错误：Android 窗口不支持操作 $action")); return
            }
        }
        CoreIoDispatcher.executeInput(info.displayId) {
            val result = runCatching(operation)
            mainHandler.post {
                done(result.fold(
                    { ShellCommandResult(it.success, if (it.success) "核心已确认输入：${it.response}" else "错误：核心拒绝输入：${it.response}") },
                    { ShellCommandResult(false, "错误：窗口输入失败：${it.message ?: it.javaClass.simpleName}") },
                ))
            }
        }
    }

    // 电源、音量、主屏等系统键即使附带显示 ID，也可能被系统全局处理。
    private fun isWindowKey(code: Int): Boolean = when (code) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9,
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z,
        in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN -> true
        else -> false
    }

    private fun resumeTouchTarget(displayId: Int) {
        awaitingTouchTarget = false
        touches.drainTouches(displayId)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val info = sessionInfo
        if (info == null || event.action !in SUPPORTED_KEY_ACTIONS) {
            return super.dispatchKeyEvent(event)
        }
        lastInteractionMs = event.eventTime
        idleSampler.reset()
        resumeIdleOutput()
        val action = event.action
        val keyCode = event.keyCode
        val downTime = event.downTime
        val eventTime = event.eventTime.coerceAtLeast(downTime)
        val metaState = event.metaState
        val repeatCount = event.repeatCount
        CoreIoDispatcher.executeInput(info.displayId) {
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
        warmStart.finish()
        coldStart.finish()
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
        attachingGeneration = -1L
        warmStart.finish()
        idleOutputRequested = false
        idleSampler.reset()
        if (!released && foregroundRequested && !frozen && sessionFrameCaptured && frameCache.get() != null) {
            showLaunchPlaceholder()
        }
        decoderGeneration++
        directAttached = false
        coldStart.cancelGridResize()
        resizeRunnable?.let(output.view::removeCallbacks)
        resizeRunnable = null
        decoder?.stop()

        decoder = null
        decodedFrameSeen = false
        if (sessionInfo != null && !released) {
            publish(
                currentState.copy(
                    launched = sessionFirstFrameConfirmed,
                    message = "Surface 暂时不可用；保留 trusted display 会话等待重连",
                    terminalFailure = false,
                ),
            )
        }
    }

    private fun stopActiveSession(permanent: Boolean) {
        if (permanent) released = true
        coldStart.finish()
        coreRetryRunnable?.let(mainHandler::removeCallbacks)
        coreRetryRunnable = null
        coreRetryAttempts = 0
        // 会话结束时没有首帧可等，待执行的解冻回调同样改为立即执行，避免定格位图泄漏。
        flushFreezeResumeCallbacks()
        backgroundSuspendRunnable?.let(mainHandler::removeCallbacks)
        backgroundSuspendRunnable = null
        unfocusedRunnable?.let(mainHandler::removeCallbacks)
        unfocusedRunnable = null
        coldStart.cancelGridResize()
        resizeRunnable?.let(output.view::removeCallbacks)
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

        touches.clear()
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
        attachingGeneration = -1L
        warmStart.finish()
        directAttached = false
        awaitingTouchTarget = false
        touches.clear()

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
            "target=$targetPackage displayId=${state.displayId} densityDpi=${sessionInfo?.densityDpi ?: sessionDensityDpi} core=${state.coreConnected} launched=${state.launched} " +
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

    private fun applyLaunchSurfaceColors() {
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        // The SurfaceView owns a separate compositor layer. An opaque View background paints
        // over that layer and leaves a black window even when decoded frames reach the Surface.
        // TextureView rejects a background, so only the legacy output gets the transparent fill.
        if (output.view is SurfaceView) output.view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        launchPlaceholder.updateColor()
    }

    private fun hostIsBackground(): Boolean {
        val activity = findHostActivity() ?: return true
        if (activity.isFinishing || activity.isDestroyed) return true
        return !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }

    private fun findHostActivity(): ComponentActivity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is ComponentActivity) return current
            current = current.baseContext
        }
        return null
    }

    private fun deviceLocked(): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true

    /** The background window must not wake a permission flow or target the main display. */
    private fun backgroundStartAllowed(): Boolean =
        !released && DesktopSessionService.requested && !deviceLocked()

    private fun releaseBackgroundDisplay(displayId: Int) {
        CoreIoDispatcher.executeDisplay {
            val release = coreClient.releaseTrustedDisplay(displayId)
            if (!release.success) {
                Log.w("AndroiddesktopEmbed", "background display release failed id=$displayId: ${release.response}")
            }
        }
    }

    private fun requestedSize(): IntArray {
        val width = outerWidth.takeIf { it > 0 } ?: lastViewWidth
        val height = outerHeight.takeIf { it > 0 } ?: lastViewHeight
        return resolution.requestedSize(width, height, compactViewport, portraitTile)
    }

    private fun nanosToMs(nanos: Long): Double = nanos / 1_000_000.0
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val SMALL_TILE_HEIGHT = 224
        const val COMPACT_HEIGHT = 320
        const val MAX_DISPLAY_EDGE = EmbeddedDisplayResolution.MAX_EDGE
        const val DEFAULT_FPS = 60
        const val MIN_FPS = 30
        const val MAX_FPS = 120
        const val FRAME_PROBE_SIZE = 48
        const val FRAME_PROBE_RETRIES = 20
        const val DIRECT_PROBE_LIMIT = 64
        const val FRAME_PROBE_DELAY_MS = 220L
        const val MAX_FIRST_FRAME_DECODER_RECOVERY_ATTEMPTS = 1
        const val MAX_FIRST_FRAME_RELAUNCH_ATTEMPTS = 1
        const val FIRST_FRAME_DECODER_RESTART_DELAY_MS = 120L
        /** Upper bound for the resize snapshot overlay; a static app may never render a new notice. */
        const val RESIZE_SNAPSHOT_MAX_MS = 1_000L
        /** Preview thumbnails stay at or below this edge; full-resolution captures bypass it. */
        const val PREVIEW_MAX_EDGE_PX = 480

        /**
         * 窗口内容密度：160dpi = Android 基准 mdpi，1dp 恰好等于 1px，
         * 也就是「电脑显示器 100% 缩放」的比例，App 在窗口里按大屏排版。
         */
        const val DESKTOP_CONTENT_DENSITY_DPI = 160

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
