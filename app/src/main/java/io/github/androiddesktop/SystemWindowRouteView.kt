package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** Controller surface for routes that intentionally render through Android's system window layer. */
class SystemWindowRouteView(
    context: Context,
        private val targetPackage: String,
    private val route: DesktopWindowRoute,
    private val privilegeChannel: DesktopPrivilegeChannel,
    private val onState: (State) -> Unit,

) : LinearLayout(context) {

    data class State(
        val route: DesktopWindowRoute,
        val launched: Boolean,
        val taskId: Int?,
        val message: String,
    )

    private val executor = WindowRouteExecutor(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val statusView = TextView(context)

    @Volatile private var released = false
    @Volatile private var launchInFlight = false
    @Volatile private var taskId: Int? = null
    @Volatile private var backend: WindowRouteExecutor.Backend? = null
    private var lastBounds = Rect()
    private var pendingResize: Runnable? = null

    var currentState: State = State(route, false, null, "等待窗口边界")
        private set

    init {
        require(DesktopCoreNative.windowRoutePolicy(route.ordinal).usesSystemWindow) {
            "SystemWindowRouteView only supports system-window routes: $route"
        }
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(24), dp(28), dp(24))
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(18))

        addView(TextView(context).apply {
            text = DesktopCoreNative.windowRouteLabelNative(route.ordinal)
            textSize = 18f
            setTextColor(Material3Tokens.OnSurface)
            gravity = Gravity.CENTER
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(statusView.apply {
            textSize = 12f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
            text = "等待启动 $targetPackage"
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(TextView(context).apply {
            text = DesktopCoreNative.windowRouteSummaryNative(route.ordinal)
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun launch(bounds: Rect) {
        if (released || launchInFlight || currentState.launched) return
        lastBounds = Rect(bounds)
        launchInFlight = true
        publish(State(route, false, null, "正在启动 $targetPackage · bounds=$lastBounds"))
        CoreIoDispatcher.execute {
                        val result = executor.launch(route, privilegeChannel, targetPackage, Rect(lastBounds))
            post {
                if (released) return@post
                launchInFlight = false
                taskId = result.taskId
                backend = result.backend
                publish(State(route, result.success, result.taskId, result.message))
            }
        }
    }

    fun updateBounds(bounds: Rect) {
        if (released) return
        lastBounds = Rect(bounds)
        val activeTask = taskId ?: return
        val activeBackend = backend ?: return
        pendingResize?.let(mainHandler::removeCallbacks)
        val request = Runnable {
            if (released || taskId != activeTask || backend != activeBackend) return@Runnable
            val requested = Rect(lastBounds)
            CoreIoDispatcher.execute {
                val result = executor.resize(activeBackend, activeTask, requested)
                post {
                    if (!released && taskId == activeTask && backend == activeBackend && !result.success) {
                        publish(State(route, true, activeTask, "task resize 失败：${result.message}"))
                    }
                }
            }
        }
        pendingResize = request
        mainHandler.postDelayed(request, RESIZE_DEBOUNCE_MS)
    }

    fun releaseSession(closeTask: Boolean = true) {
        if (released) return
        released = true
        pendingResize?.let(mainHandler::removeCallbacks)
        pendingResize = null
        val activeTask = taskId
        val activeBackend = backend
        taskId = null
        backend = null
        if (closeTask && activeTask != null && activeBackend != null) {
            CoreIoDispatcher.execute { executor.remove(activeBackend, activeTask) }
        }
    }

    private fun publish(state: State) {
        currentState = state
        statusView.text = state.message
        onState(state)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        const val RESIZE_DEBOUNCE_MS = 90L
    }
}
