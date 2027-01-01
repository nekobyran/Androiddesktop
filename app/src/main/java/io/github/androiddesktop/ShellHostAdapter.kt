package io.github.androiddesktop

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import io.github.androiddesktop.files.AndroidFileManagerController
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** 将当前桌面实例的应用、窗口和系统操作接入命令总线。 */
class ShellHostAdapter(
    private val listAppsFn: () -> List<ShellAppEntry> = { emptyList() },
    private val launchAppFn: (String) -> Boolean = { false },
    private val listWindowsFn: () -> List<ShellWindowInfo> = { emptyList() },
    private val focusWindowFn: (Int) -> Boolean = { false },
    private val closeWindowFn: (Int) -> Boolean = { false },
    private val minimizeWindowFn: (Int) -> Boolean = { false },
    private val maximizeWindowFn: (Int) -> Boolean = { false },
    private val screenshotWindowFn: (Int, String) -> Boolean = { _, _ -> false },
    private val tapWindowFn: (Int, Int, Int) -> Boolean = { _, _, _ -> false },
    private val browserActionFn: (Int, String, String, String, (ShellCommandResult) -> Unit) -> Unit = { _, _, _, _, done ->
        done(ShellCommandResult(false, "没有内置浏览器宿主"))
    },
    private val windowActionFn: (Int, String, JSONObject, (ShellCommandResult) -> Unit) -> Unit = { _, _, _, done ->
        done(ShellCommandResult(false, "没有窗口操作宿主"))
    },
    private val filesActionFn: (String, String, String, (Result<AndroidFileManagerController.DirectoryListing>) -> Unit) -> Unit = { _, _, _, done ->
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    },
    private val createFolderFn: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, done ->
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    },
    private val copyFileFn: (String, String, (Result<String>) -> Unit) -> Unit = { _, _, done ->
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    },
    private val resolveInfoFileFn: (String, (Result<File>) -> Unit) -> Unit = { _, done ->
        done(Result.failure(IllegalStateException("文件管理器未接线")))
    },
    private val ideActionFn: (List<String>) -> ShellCommandResult = { ShellCommandResult(false, "没有 IDE 宿主") },
    private val systemFn: (String, List<String>) -> String = { op, _ -> "错误：系统操作 $op 未支持" },
    private val captureWindowFn: (Int, (Bitmap?) -> Unit) -> Unit = { _, done -> done(null) },
) : ShellHost {
    override fun captureWindow(windowId: Int, done: (Bitmap?) -> Unit) = captureWindowFn(windowId, done)
    override fun listApps(): List<ShellAppEntry> = listAppsFn()
    override fun launchApp(packageName: String): Boolean = launchAppFn(packageName)
    override fun listWindows(): List<ShellWindowInfo> = listWindowsFn()
    override fun focusWindow(windowId: Int): Boolean = focusWindowFn(windowId)
    override fun closeWindow(windowId: Int): Boolean = closeWindowFn(windowId)
    override fun minimizeWindow(windowId: Int): Boolean = minimizeWindowFn(windowId)
    override fun maximizeWindow(windowId: Int): Boolean = maximizeWindowFn(windowId)
    override fun screenshotWindow(windowId: Int, targetPath: String): Boolean = screenshotWindowFn(windowId, targetPath)
    override fun tapWindow(windowId: Int, x: Int, y: Int): Boolean = tapWindowFn(windowId, x, y)
    override fun browserAction(windowId: Int, action: String, selector: String, value: String, done: (ShellCommandResult) -> Unit) =
        browserActionFn(windowId, action, selector, value, done)
    override fun windowAction(windowId: Int, action: String, args: JSONObject, done: (ShellCommandResult) -> Unit) =
        windowActionFn(windowId, action, args, done)
    override fun filesAction(action: String, path: String, query: String, done: (Result<AndroidFileManagerController.DirectoryListing>) -> Unit) =
        filesActionFn(action, path, query, done)
    override fun createFolder(parentPath: String, name: String, done: (Result<Unit>) -> Unit) =
        createFolderFn(parentPath, name, done)
    override fun copyFile(source: String, destination: String, done: (Result<String>) -> Unit) =
        copyFileFn(source, destination, done)
    override fun resolveInfoFile(path: String, done: (Result<File>) -> Unit) = resolveInfoFileFn(path, done)
    override fun ideAction(args: List<String>): ShellCommandResult = ideActionFn(args)
    override fun systemOperation(op: String, args: List<String>): String = systemFn(op, args)
}

/** 把桌面窗口内容写成 PNG，供 `neko window screenshot` 使用。 */
object WindowCapture {
    private val failures = ConcurrentHashMap<Int, String>()

    fun clearFailure(windowId: Int) {
        failures.remove(windowId)
    }

    fun reportFailure(windowId: Int, message: String) {
        failures[windowId] = message
    }

    fun takeFailure(windowId: Int): String? = failures.remove(windowId)

    internal fun awaitFrame(capture: ((Bitmap?) -> Unit) -> Unit): Bitmap? {
        check(Looper.myLooper() != Looper.getMainLooper()) { "截图须在后台线程调用" }
        val frame = CompletableFuture<Bitmap?>()
        fun deliver(bitmap: Bitmap?) {
            if (!frame.complete(bitmap)) bitmap?.recycle()
        }
        Handler(Looper.getMainLooper()).post {
            if (!frame.isCancelled) {
                try {
                    capture(::deliver)
                } catch (error: Exception) {
                    frame.completeExceptionally(error)
                }
            }
        }
        return try {
            frame.get(18, TimeUnit.SECONDS)
        } catch (error: Exception) {
            if (!frame.cancel(false) && !frame.isCompletedExceptionally) frame.getNow(null)?.recycle()
            throw error
        }
    }

    fun captureToFile(targetPath: String, capture: ((Bitmap?) -> Unit) -> Unit): Boolean {
        val bitmap = runCatching { awaitFrame(capture) }.getOrNull() ?: return false
        return try {
            runCatching {
                val file = File(targetPath)
                file.parentFile?.mkdirs()
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }.getOrDefault(false)
        } finally {
            bitmap.recycle()
        }
    }
}
