package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.graphics.Rect

/** Executes Rust-owned technical window strategies through an independently selected privilege channel. */
class WindowRouteExecutor(context: Context) {
    enum class Backend {
        SystemServiceCore,
        BinderFreeform,
        WirelessAdbShell,
        ShizukuShell,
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
    private val coreClient = PrivilegedCoreClient(appContext)
    private val binderController = BinderFreeformController(context)


    fun launch(
        route: DesktopWindowRoute,
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): LaunchResult {
        val routeLabel = DesktopCoreNative.windowRouteLabelNative(route.ordinal)
        val channelLabel = DesktopCoreNative.privilegeChannelLabelNative(privilegeChannel.ordinal)
        val failures = ArrayList<String>()
        DesktopCoreNative.windowRouteLaunchPlan(route.ordinal).forEach { strategyId ->
            val result = when (strategyId) {
                                STRATEGY_SHELL_TASK -> launchShellTask(privilegeChannel, packageName, bounds)
                                STRATEGY_SYSTEM_SERVICE -> launchSystemService(privilegeChannel, packageName, bounds)
                STRATEGY_BINDER_FREEFORM -> launchBinderFreeform(privilegeChannel, packageName, bounds)
                STRATEGY_VIRTUAL_DISPLAY -> return LaunchResult(
                    success = false,
                    taskId = null,
                    backend = null,
                    message = "$routeLabel 必须由 VirtualDisplay 桌面容器执行；特权通道=$channelLabel",
                )
                else -> error("Rust returned unknown technical window strategy id: $strategyId")
            }
            if (result.success) {
                return result.copy(message = "$routeLabel · 特权通道=$channelLabel · ${result.message}")
            }
            failures += result.message.take(320)
        }
        return LaunchResult(
            false,
            null,
            null,
            "$routeLabel 启动失败 · 特权通道=$channelLabel · ${failures.joinToString(" · ")}",
        )
    }

        fun resize(backend: Backend, taskId: Int, bounds: Rect): CommandResult = when (backend) {
        Backend.SystemServiceCore -> coreClient.resizeTask(taskId, bounds).let { CommandResult(it.success, it.response) }
        Backend.BinderFreeform -> binderController.resize(taskId, bounds).let { CommandResult(it.success, it.message) }
        Backend.WirelessAdbShell -> adbBridge.resizeTask(taskId, bounds).let { CommandResult(it.success, it.output) }
                Backend.ShizukuShell -> {
            val safe = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)
            val result = shizukuBridge.runShellCommand(
                DesktopCoreNative.adbResizeTaskCommand(taskId, safe.left, safe.top, safe.right, safe.bottom),
                4_000L,
            )
            CommandResult(result.success, result.message)
        }
    }

    fun remove(backend: Backend, taskId: Int): CommandResult = when (backend) {
        Backend.SystemServiceCore -> coreClient.removeTask(taskId).let { CommandResult(it.success, it.response) }
        Backend.BinderFreeform -> binderController.remove(taskId).let { CommandResult(it.success, it.message) }
        Backend.WirelessAdbShell -> adbBridge.removeTask(taskId).let { CommandResult(it.success, it.output) }
                Backend.ShizukuShell -> shizukuBridge.runShellCommand(
            DesktopCoreNative.adbRemoveTaskCommand(taskId),
            4_000L,
        ).let { CommandResult(it.success, it.message) }
    }


    private fun launchShellTask(
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): LaunchResult {
        val failures = ArrayList<String>()
        DesktopCoreNative.privilegeChannelPlan(privilegeChannel.ordinal).forEach { privilegeBackend ->
            val result = when (privilegeBackend) {
                PRIVILEGE_SHIZUKU_SUI -> launchViaShizukuShell(packageName, bounds)
                PRIVILEGE_WIRELESS_ADB -> launchViaAdbShell(packageName, bounds)
                PRIVILEGE_STELLAR -> LaunchResult(
                    false,
                    null,
                    null,
                    "Stellar 特权通道尚未接入 Androiddesktop；未执行 Shell Task 路线",
                )
                else -> error("Rust returned unknown privilege backend id: $privilegeBackend")
            }
            if (result.success) return result
            failures += result.message.take(280)
        }
        return LaunchResult(false, null, null, "Shell Task 自由窗：${failures.joinToString(" · ")}")
    }

        private fun launchSystemService(
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): LaunchResult {
        val safePackage = packageName.trim().takeIf(DesktopCoreNative::adbValidPackage)
            ?: return LaunchResult(false, null, Backend.SystemServiceCore, "系统服务窗口控制：目标包名无效")
        val core = ensurePrivilegedCore(privilegeChannel)
        if (!core.ready) {
            return LaunchResult(false, null, Backend.SystemServiceCore, "系统服务窗口控制：${core.message}")
        }

                val submitted = submitActivityTask(safePackage)
        if (!submitted.success) {
            return LaunchResult(false, null, Backend.SystemServiceCore, "系统服务窗口控制启动 Activity 失败：${submitted.message}")
        }


        var taskId: Int? = null
        var lastProbe = ""
        val deadline = System.nanoTime() + 3_500_000_000L
        while (taskId == null && System.nanoTime() < deadline) {
            val probe = coreClient.findTask(safePackage)
            lastProbe = probe.response
            if (probe.success) taskId = coreClient.parseTaskId(probe.response)
            if (taskId == null) Thread.sleep(70L)
        }
        val activeTask = taskId
            ?: return LaunchResult(false, null, Backend.SystemServiceCore, "系统服务窗口控制：未找到 $safePackage 的 Task · $lastProbe")

        val configured = coreClient.setTaskFreeform(activeTask, Rect(bounds))
        if (!configured.success) {
            return LaunchResult(false, activeTask, Backend.SystemServiceCore, "系统服务窗口控制：taskId=$activeTask · ${configured.response}")
        }
        return LaunchResult(
            true,
            activeTask,
            Backend.SystemServiceCore,
            "ActivityTaskManager 直接系统接口 · taskId=$activeTask · ${configured.response} · ${core.message}",
        )
    }

    private fun launchBinderFreeform(
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): LaunchResult {
        val failures = ArrayList<String>()
        DesktopCoreNative.privilegeChannelPlan(privilegeChannel.ordinal).forEach { privilegeBackend ->
            val result = when (privilegeBackend) {
                PRIVILEGE_SHIZUKU_SUI -> binderController.launch(packageName, Rect(bounds)).let { binder ->
                    LaunchResult(binder.success, binder.taskId, Backend.BinderFreeform, binder.message)
                }
                PRIVILEGE_WIRELESS_ADB -> launchViaAdbShell(packageName, bounds).let { adb ->
                    adb.copy(message = "Binder Freeform 的 ADB Shell fallback · ${adb.message}")
                }
                PRIVILEGE_STELLAR -> LaunchResult(
                    false,
                    null,
                    null,
                    "Stellar 特权通道尚未接入 Binder Freeform 控制",
                )
                else -> error("Rust returned unknown privilege backend id: $privilegeBackend")
            }
            if (result.success) return result
            failures += result.message.take(320)
        }
        return LaunchResult(false, null, null, "Binder Freeform 控制：${failures.joinToString(" · ")}")
    }

    private data class CoreAccess(val ready: Boolean, val message: String)

    private fun ensurePrivilegedCore(privilegeChannel: DesktopPrivilegeChannel): CoreAccess {
        val existing = coreClient.ping(450)
        if (existing.success) return CoreAccess(true, "existing CORE · ${existing.response}")

        val token = runCatching { CoreAuthTokenStore(appContext).ensureToken() }.getOrElse { error ->
            return CoreAccess(false, "无法创建 CORE token：${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
        val failures = ArrayList<String>()
        DesktopCoreNative.privilegeChannelPlan(privilegeChannel.ordinal).forEach { privilegeBackend ->
            when (privilegeBackend) {
                PRIVILEGE_SHIZUKU_SUI -> {
                    val result = shizukuBridge.bootstrapCore(token, 4_000L)
                    if (result.coreStarted) {
                        val ping = coreClient.ping(800)
                        if (ping.success) return CoreAccess(true, "Shizuku/Sui CORE · ${result.message} · ${ping.response}")
                    }
                    failures += "Shizuku/Sui=${result.message.take(260)}"
                }
                PRIVILEGE_WIRELESS_ADB -> {
                    val probe = adbBridge.probeShell(2_500L)
                    if (!probe.shellReady) {
                        failures += "Wireless ADB=${probe.message.take(260)}"
                    } else {
                        val bootstrap = adbBridge.bootstrapCore(appContext.packageName, token)
                        val ping = coreClient.ping(1_000)
                        if (bootstrap.coreStarted && ping.success) {
                            return CoreAccess(true, "Wireless ADB CORE · ${bootstrap.message} · ${ping.response}")
                        }
                        failures += "Wireless ADB=${bootstrap.message.take(220)} · ping=${ping.response.take(120)}"
                    }
                }
                PRIVILEGE_STELLAR -> failures += "Stellar=尚未接入 privileged CORE"
                else -> error("Rust returned unknown privilege backend id: $privilegeBackend")
            }
        }
        return CoreAccess(false, failures.joinToString(" · ").ifBlank { "没有可用特权通道" })
    }


        private fun submitActivityTask(packageName: String): CommandResult {
        val intent = appContext.packageManager.getLaunchIntentForPackage(packageName)
            ?: return CommandResult(false, "未找到可启动入口: $packageName")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            appContext.startActivity(intent)
            CommandResult(true, "已提交普通新 Task；未使用 Android 系统分屏")
        }.getOrElse { error ->
            CommandResult(false, "启动失败：${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
    }

    private fun launchViaAdbShell(packageName: String, bounds: Rect): LaunchResult {
        val result = adbBridge.launchFreeform(packageName, Rect(bounds))
        return LaunchResult(result.success, result.taskId, Backend.WirelessAdbShell, result.output)
    }







    private fun launchViaShizukuShell(packageName: String, bounds: Rect): LaunchResult {
        val safePackage = packageName.trim().takeIf(DesktopCoreNative::adbValidPackage)
            ?: return LaunchResult(false, null, Backend.ShizukuShell, "目标包名无效")
        val component = resolveLauncherComponent(safePackage)
            ?: return LaunchResult(false, null, Backend.ShizukuShell, "未解析到 $safePackage 的 LAUNCHER Activity")
        val safeBounds = DesktopCoreNative.adbNormalizeFreeformBounds(bounds)

        val status = shizukuBridge.status()
        if (!status.privileged) {
            return LaunchResult(false, null, Backend.ShizukuShell, status.message)
        }
        DesktopCoreNative.adbFreeformPreparationCommands().lineSequence()
            .filter(String::isNotBlank)
            .forEach { shizukuBridge.runShellCommand(it, 2_000L) }

        val launch = shizukuBridge.runShellCommand(
            DesktopCoreNative.adbLaunchFreeformCommand(component),
            10_000L,
        )
        if (!launch.success) return LaunchResult(false, null, Backend.ShizukuShell, launch.message)

        val taskId = findTaskId(safePackage, launch.output)
            ?: return LaunchResult(false, null, Backend.ShizukuShell, "${launch.message} · Freeform 已启动，但未解析到 taskId")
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
            return LaunchResult(false, taskId, Backend.ShizukuShell, "${launch.message} · taskId=$taskId · resize 失败：${resize.message}")
        }
        return LaunchResult(
            true,
            taskId,
            Backend.ShizukuShell,
            "Shell Task · taskId=$taskId · bounds=$safeBounds · Shizuku/Sui uid=${launch.uid ?: status.uid ?: "?"}",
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
                const val STRATEGY_SYSTEM_SERVICE = 0
        const val STRATEGY_BINDER_FREEFORM = 1
        const val STRATEGY_SHELL_TASK = 2
        const val STRATEGY_VIRTUAL_DISPLAY = 3


        const val PRIVILEGE_SHIZUKU_SUI = 0
        const val PRIVILEGE_WIRELESS_ADB = 1
        const val PRIVILEGE_STELLAR = 2
    }
}
