package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat


import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface

import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import android.widget.TextView

class EmbeddedAppSurfaceView(
    context: Context,
    private val targetPackage: String,
    private val onState: (State) -> Unit
) : FrameLayout(context), SurfaceHolder.Callback {


    data class State(
        val displayId: Int?,
        val coreConnected: Boolean,
        val launched: Boolean,
        val message: String,
        val displayCreateMs: Double? = null,
        val sessionReadyMs: Double? = null
    )

            private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val coreClient = PrivilegedCoreClient(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionDensityDpi = GlobalUiScale.effectiveDensityDpi(context)


    private val surfaceView = SurfaceView(context)
    private val statusView = TextView(context)
    private var virtualDisplay: VirtualDisplay? = null
    private var lastWidth = 0
    private var lastHeight = 0
    private var sessionStartNanos = 0L
    private var lastDisplayCreateMs: Double? = null
    @Volatile private var released = false
    @Volatile var currentState: State = State(null, false, false, "等待 Surface")
        private set

    init {
        setBackgroundColor(Color.BLACK)
        clipChildren = true
        surfaceView.setZOrderOnTop(false)
        surfaceView.holder.setFormat(PixelFormat.RGBA_8888)
        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { _, event ->
            forwardTouch(event)
            true
        }
        addView(surfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        statusView.apply {
            text = "正在创建应用显示会话…"
            textSize = 10f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(176, 8, 16, 28))
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        addView(statusView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(8)
            topMargin = dp(8)
        })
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
        if (sessionStartNanos == 0L) sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        ensureDisplay(width.coerceAtLeast(1), height.coerceAtLeast(1))

    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        releaseDisplay()
    }

    fun releaseSession() {
        released = true
        surfaceView.holder.removeCallback(this)
        releaseDisplay()
    }

    private fun ensureDisplay(width: Int, height: Int) {
        if (released || !surfaceView.holder.surface.isValid) return
        val existing = virtualDisplay
        if (existing != null) {
                        if (width != lastWidth || height != lastHeight) {
                existing.resize(width, height, sessionDensityDpi)
                lastWidth = width
                lastHeight = height
            }

            return
        }

        if (sessionStartNanos == 0L) sessionStartNanos = SystemClock.elapsedRealtimeNanos()
        val createStart = SystemClock.elapsedRealtimeNanos()
                val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION

        val created = displayManager.createVirtualDisplay(
            "Androiddesktop-${targetPackage.replace('.', '-')}-${hashCode()}",
            width,
            height,
                        sessionDensityDpi,

            surfaceView.holder.surface,
            flags
        )
        val createMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - createStart)
        lastDisplayCreateMs = createMs
        if (created == null) {
            publish(State(null, false, false, "VirtualDisplay 创建失败", createMs, null))
            return
        }
        virtualDisplay = created
        lastWidth = width
        lastHeight = height
        publish(
            State(
                created.display.displayId,
                false,
                false,
                "display=${created.display.displayId} 已创建，正在连接特权核心…",
                createMs,
                null
            )
        )
        launchTarget(created.display.displayId, width, height)
    }

    private fun launchTarget(displayId: Int, width: Int, height: Int) {
        CoreIoDispatcher.execute {
            val ping = coreClient.ping(350)
            if (released) return@execute

            val launchSuccess: Boolean
            val privilegedReady: Boolean
            val message: String
            if (ping.success) {
                val launch = coreClient.launch(displayId, targetPackage)
                launchSuccess = launch.success
                privilegedReady = true
                message = if (launch.success) {
                    "CORE ✓ · $targetPackage → display=$displayId"
                } else {
                    "CORE 已连接，但目标启动失败：${launch.response}"
                }
            } else {
                val adbLaunch = AndroidAdbBridge.get(context).launchOnDisplay(displayId, targetPackage)
                launchSuccess = adbLaunch.success
                privilegedReady = false
                message = if (adbLaunch.success) {
                    "ADB ✓ · $targetPackage → display=$displayId"
                } else {
                    "display=$displayId 已创建，但启动失败；CORE=${ping.response} · ADB=${adbLaunch.output}"
                }
            }

            val readyMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - sessionStartNanos)
            post {
                if (released) return@post
                if (!launchSuccess) {
                    publish(State(displayId, privilegedReady, false, message, lastDisplayCreateMs, null))
                    return@post
                }
                publish(State(displayId, privilegedReady, false, "$message · 等待应用首帧…", lastDisplayCreateMs, null))
                verifyFirstFrame(displayId, privilegedReady, message, readyMs, attempt = 0)
            }
        }
    }

    private fun verifyFirstFrame(
        displayId: Int,
        privilegedReady: Boolean,
        launchMessage: String,
        readyMs: Double,
        attempt: Int,
    ) {
        if (released) return
        val surface = surfaceView.holder.surface
        if (!surface.isValid) {
            retryFirstFrame(displayId, privilegedReady, launchMessage, readyMs, attempt, "Surface 无效")
            return
        }
        val bitmap = Bitmap.createBitmap(FRAME_PROBE_SIZE, FRAME_PROBE_SIZE, Bitmap.Config.ARGB_8888)
        val requested = runCatching {
            PixelCopy.request(surface, bitmap, { result ->
                if (released) {
                    bitmap.recycle()
                    return@request
                }
                val rendered = result == PixelCopy.SUCCESS && looksRendered(bitmap)
                bitmap.recycle()
                if (rendered) {
                    publish(
                        State(
                            displayId,
                            privilegedReady,
                            true,
                            "$launchMessage · 首帧 ✓",
                            lastDisplayCreateMs,
                            readyMs,
                        )
                    )
                } else {
                    retryFirstFrame(
                        displayId,
                        privilegedReady,
                        launchMessage,
                        readyMs,
                        attempt,
                        "PixelCopy=$result",
                    )
                }
            }, mainHandler)
        }.isSuccess
        if (!requested) {
            bitmap.recycle()
            retryFirstFrame(displayId, privilegedReady, launchMessage, readyMs, attempt, "PixelCopy 请求失败")
        }
    }

    private fun retryFirstFrame(
        displayId: Int,
        privilegedReady: Boolean,
        launchMessage: String,
        readyMs: Double,
        attempt: Int,
        diagnostic: String,
    ) {
        if (released) return
        if (attempt < FRAME_PROBE_RETRIES) {
            mainHandler.postDelayed(
                { verifyFirstFrame(displayId, privilegedReady, launchMessage, readyMs, attempt + 1) },
                FRAME_PROBE_DELAY_MS,
            )
            return
        }
        publish(
            State(
                displayId,
                privilegedReady,
                false,
                "$launchMessage · 启动命令已接受，但 display=$displayId 首帧仍为黑屏/无内容（$diagnostic）",
                lastDisplayCreateMs,
                null,
            )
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
        val displayId = virtualDisplay?.display?.displayId ?: return
        if (event.actionMasked != MotionEvent.ACTION_UP) return
        val x = event.x.toInt().coerceIn(0, lastWidth.coerceAtLeast(1) - 1)
                val y = event.y.toInt().coerceIn(0, lastHeight.coerceAtLeast(1) - 1)
        CoreIoDispatcher.execute {
            val started = SystemClock.elapsedRealtimeNanos()
            val coreTap = coreClient.tap(displayId, x, y)
            if (!coreTap.success) {
                AndroidAdbBridge.get(context).tapOnDisplay(displayId, x, y)
            }
            val elapsedMs = nanosToMs(SystemClock.elapsedRealtimeNanos() - started)
            if (elapsedMs >= 16.0) {
                Log.d("AndroiddesktopPerf", "input display=$displayId target=$targetPackage roundTripMs=${"%.2f".format(elapsedMs)}")
            }
        }

    }

    private fun publish(state: State) {
        currentState = state
        Log.i(
            "AndroiddesktopEmbed",
                        "target=$targetPackage displayId=${state.displayId} densityDpi=$sessionDensityDpi core=${state.coreConnected} launched=${state.launched} " +
                "displayCreateMs=${state.displayCreateMs?.let { "%.2f".format(it) }} sessionReadyMs=${state.sessionReadyMs?.let { "%.2f".format(it) }} message=${state.message}"

        )
        statusView.text = state.message
        statusView.visibility = if (state.launched) GONE else VISIBLE
        onState(state)
    }

    private fun releaseDisplay() {
        virtualDisplay?.release()
        virtualDisplay = null
        lastWidth = 0
        lastHeight = 0
        sessionStartNanos = 0L
        lastDisplayCreateMs = null
    }

    override fun onDetachedFromWindow() {
        releaseSession()
        super.onDetachedFromWindow()
    }

    private fun nanosToMs(nanos: Long): Double = nanos / 1_000_000.0
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val FRAME_PROBE_SIZE = 48
        const val FRAME_PROBE_RETRIES = 5
        const val FRAME_PROBE_DELAY_MS = 240L
        const val FRAME_MIN_AVERAGE_LUMA = 6.0
        const val FRAME_MIN_LUMA_SPREAD = 10
    }
}
