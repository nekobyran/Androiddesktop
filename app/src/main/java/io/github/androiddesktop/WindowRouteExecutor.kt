package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect

/** Platform executor for Rust-owned desktop window-route plans. */
class WindowRouteExecutor(context: Context) {
    enum class Backend {
        Adb,
        Shizuku,
        ActivityOptions,
    }

    data class LaunchResult(
        val success: Boolean,
        val taskId: Int?,
        val backend: Backend?,
        val message: String,
    )

    data class CommandResult(
        val success: Boolean,
        val message: String,
    )

    private val appContext = context.applicationContext
    private val adbBridge = AndroidAdbBridge.get(appContext)
    private val shizukuBridge = ShizukuCoreBridge.get(appContext)
    private val activityLauncher = MultiWindowLauncher(context)

    fun launch(route: DesktopWindowRoute, packageName: String, bounds: Rect): LaunchResult {
        val routeLabel = DesktopCoreNative.windowRouteLabelNative(route.ordinal)
        val failures = ArrayList<String>()
        DesktopCoreNative.windowRouteLaunchPlan(route.ordinal).forEach { backendId ->
            val result = when (backendId) {
                BACKEND_ADB -> launchViaAdb(packageName, bounds)
                BACKEND_SHIZUKU -> launchViaShizuku(packageName, bounds)
                BACKEND_ACTIVITY_OPTIONS -> launchViaActivityOptions(packageName, bounds)
                BACKEND_EMBEDDED -> return LaunchResult(
                    success = false,
                    taskId = null,
                    backend = null,
                    message = "$routeLabel 必须由 EmbeddedAppSurfaceView 执行",
                )
                else -> error("Rust returned unknown window backend id: $backendId")
            }
            if (result.success) {
                return result.copy(message = "$routeLabel · ${result.message}")
            }
            failures += "${result.backend?.name ?: backendId.toString()}=${result.message.take(260)}"
        }
        return LaunchResult(false, null, null, "$routeLabel 启动失败 · ${failures.joinToString(" · ")}")
    }

    fun resize(backend: Backend, taskId: Int, bounds: Rect): CommandResult = when (backend) {
        Backend.Adb -> adbBridge.resizeTask(taskId, bounds).let { CommandResult(it.success, it.output) }
        Backend.Shizuku -> {
            val safe = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)
            val result = shizukuBridge.runShellCommand(
                DesktopCoreNative.adbResizeTaskCommand(taskId, safe.left, safe.top, safe.right, safe.bottom),
                4_000L,
            )
            CommandResult(result.success, result.message)
        }
        Backend.ActivityOptions -> CommandResult(false, "ActivityOptions 后端不支持持续 task resize")
    }

    fun remove(backend: Backend, taskId: Int): CommandResult = when (backend) {
        Backend.Adb -> adbBridge.removeTask(taskId).let { CommandResult(it.success, it.output) }
        Backend.Shizuku -> shizukuBridge.runShellCommand(
            DesktopCoreNative.adbRemoveTaskCommand(taskId),
            4_000L,
        ).let { CommandResult(it.success, it.message) }
        Backend.ActivityOptions -> CommandResult(false, "ActivityOptions 后端没有可移除的特权 task")
    }

    private fun launchViaAdb(packageName: String, bounds: Rect): LaunchResult {
        val result = adbBridge.launchFreeform(packageName, Rect(bounds))
        return LaunchResult(result.success, result.taskId, Backend.Adb, result.output)
    }

    private fun launchViaActivityOptions(packageName: String, bounds: Rect): LaunchResult {
        val result = activityLauncher.launchPackage(packageName, Rect(bounds))
        return LaunchResult(result.success, null, Backend.ActivityOptions, result.message)
    }

    private fun launchViaShizuku(packageName: String, bounds: Rect): LaunchResult {
        val safePackage = packageName.trim().takeIf(DesktopCoreNative::adbValidPackage)
            ?: return LaunchResult(false, null, Backend.Shizuku, "目标包名无效")
        val component = resolveLauncherComponent(safePackage)
            ?: return LaunchResult(false, null, Backend.Shizuku, "未解析到 $safePackage 的 LAUNCHER Activity")
        val safeBounds = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)

        val status = shizukuBridge.status()
        if (!status.privileged) {
            return LaunchResult(false, null, Backend.Shizuku, status.message)
        }
        DesktopCoreNative.adbFreeformPreparationCommands().lineSequence()
            .filter(String::isNotBlank)
            .forEach { shizukuBridge.runShellCommand(it, 2_000L) }

        val launch = shizukuBridge.runShellCommand(
            DesktopCoreNative.adbLaunchFreeformCommand(component),
            10_000L,
        )
        if (!launch.success) return LaunchResult(false, null, Backend.Shizuku, launch.message)

        val taskId = findTaskId(safePackage, launch.output)
            ?: return LaunchResult(false, null, Backend.Shizuku, "${launch.message} · freeform 已启动，但未解析到 taskId")
        val resize = shizukuBridge.runShellCommand(
            DesktopCoreNative.adbResizeTaskCommand(
                taskId,
                safeBounds.left,
                safeBounds.top,
                safeBounds.right,
                safeBounds.bottom,
            ),
            4_000L,
        )
        if (!resize.success) {
            return LaunchResult(false, taskId, Backend.Shizuku, "${launch.message} · taskId=$taskId · resize 失败：${resize.message}")
        }
        return LaunchResult(
            true,
            taskId,
            Backend.Shizuku,
            "${launch.message} · taskId=$taskId · bounds=$safeBounds · Shizuku uid=${launch.uid ?: status.uid ?: "?"}",
        )
    }

    private fun findTaskId(packageName: String, launchOutput: String): Int? {
        DesktopCoreNative.adbParseTaskId(packageName, launchOutput, "").takeIf { it > 0 }?.let { return it }
        val dump = shizukuBridge.runShellCommand(
            DesktopCoreNative.adbTaskDumpCommand(packageName),
            4_000L,
        )
        if (!dump.success) return null
        return DesktopCoreNative.adbParseTaskId(packageName, launchOutput, dump.output).takeIf { it > 0 }
    }

    private fun resolveLauncherComponent(packageName: String): String? =
        appContext.packageManager.getLaunchIntentForPackage(packageName)
            ?.component
            ?.flattenToShortString()
            ?.trim()
            ?.takeIf(DesktopCoreNative::adbValidComponent)

    private companion object {
        const val BACKEND_ADB = 0
        const val BACKEND_SHIZUKU = 1
        const val BACKEND_ACTIVITY_OPTIONS = 2
        const val BACKEND_EMBEDDED = 3
    }
}
