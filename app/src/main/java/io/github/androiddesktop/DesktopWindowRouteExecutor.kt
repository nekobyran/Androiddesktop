package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect

/**
 * Executes the Rust-owned window-route policy.
 *
 * Window technology and privilege transport are independent:
 * - SystemServiceWindowControl talks to the authenticated privileged CORE, which calls
 *   IActivityTaskManager directly.
 * - BinderFreeformControl talks directly to the Shizuku UserService AIDL and never shells out.
 * - ShellTaskFreeform is the explicit shell-command fallback.
 * - VirtualDisplayWorkspace is handled by the embedded trusted-display session owner.
 *
 * Every system-window route verifies the resulting Task windowingMode/bounds before returning OK.
 */
object DesktopWindowRouteExecutor {
    private const val STRATEGY_SHELL_TASK_FREEFORM = 0
    private const val STRATEGY_SYSTEM_SERVICE_WINDOW_CONTROL = 1
    private const val STRATEGY_BINDER_FREEFORM_CONTROL = 2
    private const val STRATEGY_VIRTUAL_DISPLAY = 3

    data class Result(
        val success: Boolean,
        val route: DesktopWindowRoute,
        val channel: String,
        val message: String,
    )

    fun execute(
        context: Context,
        route: DesktopWindowRoute,
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): Result {
        if (!DesktopCoreNative.adbValidPackage(packageName)) {
            return Result(false, route, "NONE", "无效目标包名：$packageName")
        }
        val plan = runCatching { DesktopCoreNative.windowRouteLaunchPlan(route.ordinal).toList() }
            .getOrElse { error ->
                return Result(false, route, "NONE", "窗口路线规划失败：${error.message.orEmpty()}")
            }

        val failures = mutableListOf<String>()
        for (strategy in plan) {
            val attempt = when (strategy) {
                STRATEGY_SYSTEM_SERVICE_WINDOW_CONTROL ->
                    runSystemServiceFreeform(context, privilegeChannel, packageName, bounds)
                STRATEGY_BINDER_FREEFORM_CONTROL ->
                    runBinderFreeform(context, privilegeChannel, packageName, bounds)
                STRATEGY_SHELL_TASK_FREEFORM ->
                    runShellTaskFreeform(context, privilegeChannel, packageName, bounds)
                STRATEGY_VIRTUAL_DISPLAY -> Result(
                    success = false,
                    route = DesktopWindowRoute.VirtualDisplayWorkspace,
                    channel = "EMBEDDED",
                    message = "VirtualDisplay Workspace 由 Androiddesktop 内嵌 trusted-display 执行器处理",
                )
                else -> Result(false, route, "NONE", "未知窗口策略#$strategy")
            }
            if (attempt.success) return attempt.copy(route = route)
            failures += "${attempt.channel}=${attempt.message}"
        }
        return Result(
            success = false,
            route = route,
            channel = "NONE",
            message = failures.joinToString(" · ").ifBlank { "没有可执行的窗口路线" },
        )
    }

    private fun runSystemServiceFreeform(
        context: Context,
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): Result {
        val recovery = PrivilegedCoreRecovery.recover(
            context = context,
            privilegeChannel = privilegeChannel,
            reason = "window-system-service",
            shizukuTimeoutMs = 3_500L,
        )
        if (!recovery.coreStarted) {
            if (recovery.permissionRequired) {
                val bridge = ShizukuCoreBridge.get(context)
                val requested = bridge.status().binderAlive &&
                    !bridge.status().permissionDeniedPermanently &&
                    bridge.requestPermission()
                return Result(
                    false,
                    DesktopWindowRoute.SystemServiceWindowControl,
                    "SYSTEM_SERVICE/${recovery.channel}",
                    if (requested) "已请求 Shizuku 授权，请授权后重试" else recovery.message,
                )
            }
            return Result(
                false,
                DesktopWindowRoute.SystemServiceWindowControl,
                "SYSTEM_SERVICE/${recovery.channel}",
                recovery.message,
            )
        }

        val reply = PrivilegedCoreClient(context).systemWindowLaunch(packageName, bounds)
        return Result(
            success = reply.success,
            route = DesktopWindowRoute.SystemServiceWindowControl,
            channel = "SYSTEM_SERVICE/${recovery.channel}",
            message = reply.response,
        )
    }

    private fun runBinderFreeform(
        context: Context,
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): Result {
        if (privilegeChannel == DesktopPrivilegeChannel.WirelessAdb) {
            return Result(
                false,
                DesktopWindowRoute.BinderFreeformControl,
                "SHIZUKU_BINDER",
                "当前权限通道固定为 Wireless ADB；不能把 ADB 冒充 Shizuku Binder",
            )
        }
        if (privilegeChannel == DesktopPrivilegeChannel.Stellar) {
            return Result(
                false,
                DesktopWindowRoute.BinderFreeformControl,
                "SHIZUKU_BINDER",
                "当前权限通道固定为 Stellar；Binder 路线需要 Shizuku / Sui",
            )
        }

        val bridge = ShizukuCoreBridge.get(context)
        val status = bridge.status()
        if (!status.binderAlive) {
            return Result(false, DesktopWindowRoute.BinderFreeformControl, "SHIZUKU_BINDER", status.message)
        }
        if (!status.permissionGranted) {
            val requested = !status.permissionDeniedPermanently && bridge.requestPermission()
            return Result(
                false,
                DesktopWindowRoute.BinderFreeformControl,
                "SHIZUKU_BINDER",
                if (requested) "已请求 Shizuku 授权，请授权后重试" else status.message,
            )
        }
        val reply = bridge.runBinderFreeform(packageName, bounds)
        return Result(
            success = reply.success,
            route = DesktopWindowRoute.BinderFreeformControl,
            channel = "SHIZUKU_BINDER",
            message = reply.message,
        )
    }

    private fun runShellTaskFreeform(
        context: Context,
        privilegeChannel: DesktopPrivilegeChannel,
        packageName: String,
        bounds: Rect,
    ): Result {
        val command = shellTaskCommand(packageName, bounds)
        val plan = runCatching { DesktopCoreNative.privilegeChannelPlan(privilegeChannel.ordinal).toList() }
            .getOrElse { error ->
                return Result(false, DesktopWindowRoute.ShellTaskFreeform, "NONE", "特权通道规划失败：${error.message.orEmpty()}")
            }
        val attempts = mutableListOf<String>()
        for (backend in plan) {
            when (backend) {
                PrivilegedCoreRecovery.BACKEND_SHIZUKU_SUI -> {
                    val bridge = ShizukuCoreBridge.get(context)
                    val status = bridge.status()
                    if (!status.binderAlive) {
                        attempts += "Shizuku=${status.message}"
                        continue
                    }
                    if (!status.permissionGranted) {
                        val requested = !status.permissionDeniedPermanently && bridge.requestPermission()
                        attempts += if (requested) {
                            "Shizuku=已请求 Androiddesktop 授权，请授权后重试"
                        } else {
                            "Shizuku=${status.message}"
                        }
                        continue
                    }
                    val reply = bridge.runShellCommand(command, 6_000L)
                    if (reply.success) {
                        return Result(true, DesktopWindowRoute.ShellTaskFreeform, "SHIZUKU_SHELL", reply.message)
                    }
                    attempts += "Shizuku=${reply.message}"
                }

                PrivilegedCoreRecovery.BACKEND_WIRELESS_ADB -> {
                    val bridge = AndroidAdbBridge.get(context)
                    val probe = bridge.probeShell(1_500L)
                    if (!probe.shellReady) {
                        attempts += "WirelessADB=${probe.message}"
                    } else {
                        val reply = bridge.runShellChecked(command, 6_000L)
                        if (reply.success) {
                            return Result(
                                true,
                                DesktopWindowRoute.ShellTaskFreeform,
                                "WIRELESS_ADB_SHELL",
                                reply.output.ifBlank { "OK" },
                            )
                        }
                        attempts += "WirelessADB=${reply.output}"
                    }
                }

                PrivilegedCoreRecovery.BACKEND_STELLAR -> attempts += "Stellar=尚未接入 SDK"
                else -> attempts += "backend#$backend=未知"
            }
        }
        return Result(false, DesktopWindowRoute.ShellTaskFreeform, "NONE", attempts.joinToString(" · "))
    }

    private fun shellTaskCommand(packageName: String, bounds: Rect): String {
        val left = bounds.left.coerceAtLeast(0)
        val top = bounds.top.coerceAtLeast(0)
        val right = bounds.right.coerceAtLeast(left + 1)
        val bottom = bounds.bottom.coerceAtLeast(top + 1)
        return buildString {
            append("component=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN ")
            append("-c android.intent.category.LAUNCHER ")
            append(packageName)
            append(" | tail -n 1); ")
            append("case \"\$component\" in */*) ;; *) echo 'launcher component unavailable'; exit 3;; esac; ")
            append("start_out=\$(am start --windowingMode 5 -n \"\$component\" 2>&1); ")
            append("start_rc=\$?; echo \"\$start_out\"; [ \"\$start_rc\" -eq 0 ] || exit \"\$start_rc\"; ")
            append("task_id=\$(dumpsys activity activities | sed -n '/ActivityRecord{.* ")
            append(packageName)
            append("""\//s/.* t\([0-9][0-9]*\).*/\1/p' | head -n 1); """)
            append("[ -n \"\$task_id\" ] || { echo 'task id unavailable after freeform launch'; exit 4; }; ")
            append("am task resizeable \"\$task_id\" 2 >/dev/null 2>&1 || true; ")
            append("resize_out=\$(am task resize \"\$task_id\" ")
            append(left).append(' ').append(top).append(' ').append(right).append(' ').append(bottom)
            append(" 2>&1); resize_rc=\$?; echo \"\$resize_out\"; [ \"\$resize_rc\" -eq 0 ] || exit \"\$resize_rc\"; ")
            append("task_state=\$(dumpsys activity activities | grep -m 1 \"Task{.* #\$task_id \" 2>/dev/null); ")
            append("echo \"\$task_state\"; case \"\$task_state\" in *\"mode=freeform\"*) ;; *) echo 'freeform not honored by device/OEM'; exit 5;; esac; ")
            append("echo 'taskId='\"\$task_id\"' bounds=")
            append(left).append(' ').append(top).append(' ').append(right).append(' ').append(bottom)
            append("'")
        }
    }
}
