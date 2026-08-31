package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Controller surface for routes that intentionally hand rendering to Android's system window layer.
 * NativeFreeformAdb keeps a task id and mirrors Androiddesktop frame changes through `am task resize`.
 * ActivityOptions is the no-privilege compatibility baseline and therefore cannot guarantee live resize.
 */
class SystemWindowRouteView(
    context: Context,
    private val targetPackage: String,
    private val route: DesktopWindowRoute,
    private val onState: (State) -> Unit,
) : LinearLayout(context) {

    data class State(
        val route: DesktopWindowRoute,
        val launched: Boolean,
        val taskId: Int?,
        val message: String,
    )

    private val adbBridge = AndroidAdbBridge.get(context)
    private val activityLauncher = MultiWindowLauncher(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val statusView = TextView(context)

    @Volatile private var released = false
    @Volatile private var launchInFlight = false
    @Volatile private var taskId: Int? = null
    private var lastBounds = Rect()
    private var pendingResize: Runnable? = null

    var currentState: State = State(route, false, null, "等待窗口边界")
        private set

    init {
        require(route == DesktopWindowRoute.NativeFreeformAdb || route == DesktopWindowRoute.ActivityOptions) {
            "SystemWindowRouteView only supports system-window routes: $route"
        }
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(24), dp(28), dp(24))
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(18))

        addView(TextView(context).apply {
            text = when (route) {
                DesktopWindowRoute.NativeFreeformAdb -> "Android 原生自由窗"
                else -> "ActivityOptions 兼容窗口"
            }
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
            text = when (route) {
                DesktopWindowRoute.NativeFreeformAdb -> "此路线使用系统 display 0；拖动或缩放此控制框会同步 am task resize。应用画面由 Android 原生自由窗显示，不伪装成 App 内嵌入。"
                else -> "此路线只使用公开 ActivityOptions.launchBounds。ROM 可能忽略边界，且启动后没有特权 task resize。"
            }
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
        when (route) {
            DesktopWindowRoute.ActivityOptions -> {
                val result = activityLauncher.launchPackage(targetPackage, Rect(lastBounds))
                launchInFlight = false
                publish(State(route, result.success, null, result.message))
            }
            DesktopWindowRoute.NativeFreeformAdb -> CoreIoDispatcher.execute {
                val result = adbBridge.launchFreeform(targetPackage, Rect(lastBounds))
                post {
                    if (released) return@post
                    launchInFlight = false
                    taskId = result.taskId
                    publish(State(route, result.success, result.taskId, result.output))
                }
            }
            else -> error("Unsupported system window route: $route")
        }
    }

    fun updateBounds(bounds: Rect) {
        if (released) return
        lastBounds = Rect(bounds)
        if (route != DesktopWindowRoute.NativeFreeformAdb) return
        val activeTask = taskId ?: return
        pendingResize?.let(mainHandler::removeCallbacks)
        val request = Runnable {
            if (released || taskId != activeTask) return@Runnable
            val requested = Rect(lastBounds)
            CoreIoDispatcher.execute {
                val result = adbBridge.resizeTask(activeTask, requested)
                post {
                    if (!released && taskId == activeTask && !result.success) {
                        publish(State(route, true, activeTask, "task resize 失败：${result.output}"))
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
        taskId = null
        if (closeTask && route == DesktopWindowRoute.NativeFreeformAdb && activeTask != null) {
            CoreIoDispatcher.execute { adbBridge.removeTask(activeTask) }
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
