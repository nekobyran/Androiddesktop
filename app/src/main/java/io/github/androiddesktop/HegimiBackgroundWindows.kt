package io.github.androiddesktop

import android.app.KeyguardManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject

internal class HegimiBackgroundWindows(context: Context) {
    private val app = context.applicationContext
    private val core by lazy { PrivilegedCoreClient(app) }
    private val userId = Process.myUid() / 100_000

    // Lifecycle calls invalidate the owner immediately, without waiting for blocking CORE calls.
    private class Owner {
        @Volatile var cancelled = false
    }

    private class Window(val owner: Owner, val id: Int, val pkg: String, val width: Int, val height: Int) {
        var releaseError: String? = null

        fun json() = JSONObject().put("display_id", id).put("package", pkg).put("width", width).put("height", height)
    }

    private val owners = mutableMapOf<String, Owner>()
    private var disposed = false
    private val operations = Any()
    private val windows = java.util.concurrent.ConcurrentHashMap<Int, Window>()

    fun tabs(session: String): org.json.JSONArray {
        val owner = synchronized(owners) { owners[session] }
        return org.json.JSONArray(windows.values.filter { it.owner === owner && !it.owner.cancelled }.map { it.json() })
    }

    fun preview(session: String, displayId: Int): android.graphics.Bitmap {
        val owner = synchronized(owners) { owners[session] } ?: error("后台会话已关闭")
        val window = windows[displayId]?.takeIf { it.owner === owner } ?: error("后台窗口已关闭")
        checkTarget(window)
        val capture = core.captureDisplay(displayId)
        val bitmap = capture.bitmap ?: error(capture.response)
        return try {
            check(windows[displayId] === window) { "后台窗口已切换" }
            checkTarget(window)
            bitmap
        } catch (error: Exception) {
            bitmap.recycle()
            throw error
        }
    }

    fun invoke(session: String, name: String, args: JSONObject): JSONObject {
        if (session.isBlank()) return failure("缺少会话")
        val owner = synchronized(owners) {
            if (disposed) return failure("后台窗口服务已关闭")
            owners.getOrPut(session) { Owner() }
        }
        return synchronized(operations) {
            try {
                checkActive(owner)
                if (name == "window_background_list" && windows.values.none { it.owner === owner }) {
                    return list(owner)
                }
                check(PrivilegedCoreClient.pingExisting(app) == true) { "CORE 未授权或未就绪" }
                checkActive(owner)
                when (name) {
                    "window_background_create" -> create(owner, args)
                    "window_background_list" -> list(owner)
                    "window_background_observe" -> observe(owned(owner, args))
                    "window_background_tap" -> tap(owned(owner, args), args)
                    "window_background_close" -> {
                        val window = owned(owner, args)
                        val error = release(window)
                        if (error != null) failure(error).put("display_id", window.id)
                        else window.json().put("ok", true).put("status", "closed")
                    }
                    else -> failure("未知后台窗口操作")
                }
            } catch (error: Exception) {
                failure(message(error))
            }
        }
    }

    private fun integer(args: JSONObject, key: String): Int {
        val value = args.opt(key) as? Number ?: error("需要整数参数 $key")
        require(value.toDouble() == value.toInt().toDouble()) { "需要整数参数 $key" }
        return value.toInt()
    }

    private fun owned(owner: Owner, args: JSONObject): Window =
        windows[integer(args, "display_id")]?.takeIf { it.owner === owner }
            ?: error("当前会话没有该后台窗口")

    private fun checkTarget(window: Window) {
        checkActive(window.owner)
        check(window.releaseError == null) { "窗口释放未完成" }
        val task = core.taskStatus(window.id, window.pkg, userId)
        check(task.success) { task.response }
        check(task.response.endsWith(" redirected=false")) { "窗口已切换到其他应用" }
        checkActive(window.owner)
    }

    private fun observe(window: Window): JSONObject {
        checkTarget(window)
        val result = core.displayAccessibility(window.id)
        check(result.success) { result.response }
        val tree = JSONObject(result.response.removePrefix("OK "))
        check(tree.getInt("display_id") == window.id) { "可访问性树显示不匹配" }
        checkTarget(window)
        return window.json().put("ok", true).put("accessibility", tree)
    }

    private fun tap(window: Window, args: JSONObject): JSONObject {
        val x = integer(args, "x")
        val y = integer(args, "y")
        require(x in 0 until window.width && y in 0 until window.height) { "坐标超出后台显示范围" }
        checkTarget(window)
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int) = core.touch(
            window.id, action, x, y, downTime, SystemClock.uptimeMillis(), keepFocus = true,
        )
        try {
            val down = send(MotionEvent.ACTION_DOWN)
            check(down.success) { down.response }
            checkActive(window.owner)
            val up = send(MotionEvent.ACTION_UP)
            check(up.success) { up.response }
        } catch (error: Exception) {
            val cancel = send(MotionEvent.ACTION_CANCEL)
            val result = failure(message(error))
            if (!cancel.success) result.put("cancel_error", cancel.response)
            return result
        }
        return window.json().put("ok", true).put("status", "injected")
    }

    private fun checkActive(owner: Owner) {
        check(!owner.cancelled && !Thread.currentThread().isInterrupted) { "操作已取消" }
        val keyguard = checkNotNull(app.getSystemService(KeyguardManager::class.java))
        check(!keyguard.isKeyguardLocked && !keyguard.isDeviceLocked) { "设备已锁定" }
    }

    private fun create(owner: Owner, args: JSONObject): JSONObject {
        val pkg = (args.opt("package") as? String)?.trim().orEmpty()
        require(pkg.isNotEmpty() && pkg != app.packageName && DesktopCoreNative.adbValidPackage(pkg)) {
            "需要有效的外部应用包名"
        }
        check(android.os.Build.VERSION.SDK_INT >= 34) { "外部应用后台窗口需要 Android 14 及以上的焦点隔离支持" }
        check(windows.values.none { it.pkg == pkg }) { "该应用已有后台窗口" }
        // Use the encoder-backed display without attaching a frontend, decoder or mirror.
        val created = core.createTrustedDisplay(720, 1280, 320, 30)
        val info = created.info ?: return failure(created.response)
        check(info.displayId > 0) { "CORE 未返回独立显示" }
        val window = Window(owner, info.displayId, pkg, info.width, info.height)
        windows[window.id] = window
        try {
            check(created.success && info.trusted && !info.mirror) { "CORE 未提供可信独立显示" }
            val displays = checkNotNull(app.getSystemService(DisplayManager::class.java))
            // taskStatus updates task ownership. Only use it on our own display.
            for (display in displays.displays) {
                if (display.displayId == window.id) continue
                checkActive(owner)
                val existing = core.taskConfiguration(display.displayId, pkg, userId)
                check(!existing.success) { "目标应用已在其他显示上运行" }
                check(existing.response == "ERR task missing") { existing.response }
            }
            checkActive(owner)
            val launch = core.launchBackground(window.id, pkg, userId)
            check(launch.success) { launch.response }
            checkActive(owner)
            val status = core.taskStatus(window.id, pkg, userId)
            check(status.success) { status.response }
            checkActive(owner)
            return window.json().put("ok", true).put("status", "present").put("task", status.response)
        } catch (error: Exception) {
            val result = failure(message(error))
            release(window)?.let {
                result.put("display_id", window.id).put("release_error", it)
            }
            return result
        }
    }

    private fun list(owner: Owner): JSONObject {
        val items = JSONArray()
        for (window in windows.values) {
            if (window.owner !== owner) continue
            checkActive(owner)
            val task = core.taskStatus(window.id, window.pkg, userId)
            val state = when {
                task.success -> "present"
                task.response == "ERR task-status package=${window.pkg} not present on display=${window.id}" -> "missing"
                else -> "unknown"
            }
            items.put(window.json().put("status", state).put("task", task.response)
                .put("release_error", window.releaseError))
        }
        checkActive(owner)
        return JSONObject().put("ok", true).put("windows", items)
    }

    private fun release(window: Window): String? {
        val error = try {
            val result = core.releaseTrustedDisplay(window.id)
            if (result.success) null else result.response
        } catch (error: Exception) {
            message(error)
        }
        if (error == null) windows.remove(window.id)
        else window.releaseError = error
        return error
    }

    fun remove(session: String) {
        synchronized(owners) {
            val owner = owners.remove(session) ?: return
            owner.cancelled = true
        }
        releaseCancelled()
    }

    fun clear() = clearOwners(permanent = false)

    fun dispose() = clearOwners(permanent = true)

    private fun clearOwners(permanent: Boolean) {
        synchronized(owners) {
            if (permanent) disposed = true
            owners.values.forEach { it.cancelled = true }
            owners.clear()
        }
        releaseCancelled()
    }

    private fun releaseCancelled() {
        CoreIoDispatcher.executeDisplay {
            synchronized(operations) {
                for (window in windows.values.filter { it.owner.cancelled }) {
                    release(window)?.let {
                        Log.e("HegimiBackground", "无法释放后台显示 ${window.id}，$it")
                    }
                }
            }
        }
    }

    private fun message(error: Exception): String {
        if (error is InterruptedException) Thread.currentThread().interrupt()
        return error.message ?: error.javaClass.simpleName
    }

    private fun failure(reason: String) = JSONObject().put("ok", false).put("error", reason)
}
