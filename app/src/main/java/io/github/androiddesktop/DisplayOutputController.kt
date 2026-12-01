package io.github.androiddesktop

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.SurfaceHolder
import kotlin.math.roundToInt

/** Mirrors the current desktop to one presentation-capable display via the existing shell core. */
class DisplayOutputController(
    private val activity: Activity,
    private val onStatus: (String) -> Unit,
) {
    private val manager = activity.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val core = PrivilegedCoreClient(activity.applicationContext)
    private val codecOwnership = Any()
    private var presentation: DesktopDisplayPresentation? = null
    private var selectedDisplay = Display.INVALID_DISPLAY
    private var generation = 0
    private var session: PrivilegedCoreClient.TrustedDisplayInfo? = null
    private var decoder: TrustedDisplayDecoder? = null
    internal val activeMirrorDisplayId: Int? get() = session?.displayId
    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (Build.VERSION.SDK_INT > 30 || displayId != selectedDisplay) return
            val output = presentation ?: return
            val display = manager.getDisplay(displayId) ?: return
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getMetrics(metrics)
            // equalsPhysical is hidden; public equals also compares font-scaled density.
            if (metrics != output.context.resources.displayMetrics) start(displayId)
        }
        override fun onDisplayRemoved(displayId: Int) {
            if (displayId == selectedDisplay) {
                stop()
                onStatus("显示器已断开，桌面输出已停止")
            }
        }
    }

    init { manager.registerDisplayListener(listener, handler) }

    fun availableDisplays(): List<Display> = manager
        .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        .filter { display ->
            display.displayId != Display.DEFAULT_DISPLAY &&
                listOf("Androiddesktop-trusted-", "Androiddesktop-shell-", "Androiddesktop-mirror-")
                    .none(display.name::startsWith)
        }
        .toList()

    fun start(displayId: Int) {
        stop()
        val display = availableDisplays().firstOrNull { it.displayId == displayId }
        if (display == null) {
            onStatus("显示器不可用")
            return
        }
        selectedDisplay = displayId
        lateinit var output: DesktopDisplayPresentation
        output = DesktopDisplayPresentation(activity, display,
            { holder, width, height -> if (presentation === output) surfaceReady(holder, width, height) },
            { if (presentation === output) surfaceGone() },
        )
        presentation = output
        try {
            output.show()
            onStatus("正在连接显示器 ${display.name}")
        } catch (error: RuntimeException) {
            stop()
            onStatus("无法打开显示器：${error.message.orEmpty()}")
        }
    }

    private fun surfaceReady(holder: SurfaceHolder, width: Int, height: Int) {
        if (selectedDisplay == Display.INVALID_DISPLAY || width <= 0 || height <= 0) return
        val epoch = ++generation
        releaseSession()
        val outputWidth = width.coerceIn(320, 4096) and -2
        val outputHeight = height.coerceIn(320, 4096) and -2
        val fps = (manager.getDisplay(selectedDisplay)?.refreshRate ?: 60f).roundToInt().coerceIn(15, 60)
        onStatus("正在启动桌面镜像 ${outputWidth}×${outputHeight} @ ${fps}fps")
        CoreIoDispatcher.executeDisplay {
            val result = runCatching { core.createMirrorDisplay(outputWidth, outputHeight, fps) }
            handler.post {
                val info = result.getOrNull()?.info
                if (epoch != generation || !holder.surface.isValid) {
                    if (info != null) releaseDisplay(info.displayId)
                    return@post
                }
                if (info == null) {
                    stop()
                    onStatus("桌面镜像启动失败：${result.exceptionOrNull()?.message ?: result.getOrNull()?.response.orEmpty()}")
                    return@post
                }
                session = info
                var firstFrameReported = false
                decoder = TrustedDisplayDecoder(
                    streamName = info.streamName,
                    connectStream = { core.openDisplayStream(info.streamName, 0) },
                    width = info.width, height = info.height, fps = info.fps,
                    surface = holder.surface, codecOwnership = codecOwnership,
                    onConnected = {}, onOutputAvailable = {},
                    onFrameRendered = { handler.post { if (epoch == generation && !firstFrameReported) { firstFrameReported = true; onStatus("桌面正在输出到 ${displayName()}") } } },
                    onError = { error -> handler.post { if (epoch == generation) { stop(); onStatus("桌面输出失败：$error") } } },
                ).also { it.start() }
            }
        }
    }

    private fun displayName(): String = manager.getDisplay(selectedDisplay)?.name ?: "显示器"

    private fun surfaceGone() {
        ++generation
        releaseSession()
    }

    private fun releaseDisplay(id: Int) {
        CoreIoDispatcher.executeDisplay { core.releaseTrustedDisplay(id) }
    }

    private fun releaseSession() {
        val oldDecoder = decoder
        val oldSession = session
        decoder = null
        session = null
        if (oldDecoder != null || oldSession != null) {
            CoreIoDispatcher.executeDisplay {
                oldDecoder?.stop()
                oldSession?.let { core.releaseTrustedDisplay(it.displayId) }
            }
        }
    }

    fun stop() {
        ++generation
        selectedDisplay = Display.INVALID_DISPLAY
        releaseSession()
        val old = presentation
        presentation = null
        old?.dismiss()
    }

    fun dispose() {
        stop()
        manager.unregisterDisplayListener(listener)
    }
}





