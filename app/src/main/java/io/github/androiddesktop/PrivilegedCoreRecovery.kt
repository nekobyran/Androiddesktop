package io.github.androiddesktop

import android.content.Context
import android.util.Log

/**
 * Executes the Rust-owned privilege-channel plan.
 *
 * Rust decides backend order through DesktopCoreNative.privilegeChannelPlan(). Kotlin only invokes
 * the Android transport implementations and reports their observed outcome.
 */
object PrivilegedCoreRecovery {
    private const val TAG = "AndroiddesktopCoreRecovery"
        const val BACKEND_SHIZUKU_SUI = 0
    const val BACKEND_WIRELESS_ADB = 1
    const val BACKEND_STELLAR = 2
    const val BACKEND_ROOT = 3


    data class Result(
        val coreStarted: Boolean,
        val directShellReady: Boolean,
        val channel: String,
        val permissionRequired: Boolean,
        val message: String,
    )

    @Synchronized
    fun recover(
        context: Context,
        privilegeChannel: DesktopPrivilegeChannel,
        reason: String,
        shizukuTimeoutMs: Long = 4_000L,
    ): Result {
        val appContext = context.applicationContext
        val token = runCatching { CoreAuthTokenStore(appContext).ensureToken() }.getOrElse { error ->
            return Result(
                coreStarted = false,
                directShellReady = false,
                channel = "NONE",
                permissionRequired = false,
                message = "无法创建本机 core token：${error.javaClass.simpleName}: ${error.message}",
            ).also { logOutcome(reason, "token", it) }
        }
        val plan = runCatching { DesktopCoreNative.privilegeChannelPlan(privilegeChannel.ordinal).toList() }
            .getOrElse { error ->
                return Result(
                    coreStarted = false,
                    directShellReady = false,
                    channel = "NONE",
                    permissionRequired = false,
                    message = "特权通道策略不可用：${error.javaClass.simpleName}: ${error.message}",
                ).also { logOutcome(reason, "plan", it) }
            }

        val attempts = mutableListOf<String>()
        var degradedAdb: Result? = null
        var permissionRequired = false
        var requiredChannel = "NONE"

        plan.forEach { backend ->
            when (backend) {
                BACKEND_SHIZUKU_SUI -> {
                    val shizukuBridge = ShizukuCoreBridge.get(appContext)
                    if (shizukuBridge.coreStartPending()) {
                        return Result(
                            coreStarted = false,
                            directShellReady = false,
                            channel = "SHIZUKU",
                            permissionRequired = false,
                            message = "Shizuku CORE 启动仍在继续；等待 UserService 认证就绪后广播 core-ready。",
                        ).also { logOutcome(reason, "shizuku-pending", it) }
                    }
                    val shizuku = shizukuBridge.bootstrapCore(token, shizukuTimeoutMs)
                    permissionRequired = permissionRequired || shizuku.permissionRequired
                    if (shizuku.permissionRequired) requiredChannel = "SHIZUKU"
                    val result = Result(
                        coreStarted = shizuku.coreStarted,
                        directShellReady = false,
                        channel = "SHIZUKU",
                        permissionRequired = shizuku.permissionRequired,
                        message = shizuku.message,
                    )
                    logOutcome(reason, "shizuku", result)
                    if (result.coreStarted) return result
                    if (shizukuBridge.coreStartPending()) {
                        return result.copy(
                            message = "Shizuku CORE 启动仍在继续；认证就绪后会广播 core-ready。${shizuku.message}",
                        )
                    }
                    attempts += "Shizuku=${shizuku.message}"
                }

                BACKEND_WIRELESS_ADB -> {
                    val bridge = AndroidAdbBridge.get(appContext)
                    val adb = bridge.bootstrapCore(appContext.packageName, token)
                    val result = Result(
                        coreStarted = adb.coreStarted,
                        directShellReady = adb.connected && !adb.coreStarted &&
                            bridge.probeShell(2_500L).shellReady,
                        channel = "ADB",
                        permissionRequired = false,
                        message = adb.message,
                    )
                    logOutcome(reason, "wireless-adb", result)
                    if (result.coreStarted) return result
                    if (result.directShellReady && degradedAdb == null) degradedAdb = result
                    attempts += "WirelessADB=${adb.message}"
                }

                BACKEND_ROOT -> {
                    val root = RootCoreBridge.bootstrapAuthorized(appContext)
                    val requiresRoot = privilegeChannel == DesktopPrivilegeChannel.Root && !root.authorized
                    val result = Result(root.coreStarted, false, "ROOT", requiresRoot, root.message)
                    permissionRequired = permissionRequired || result.permissionRequired
                    if (result.permissionRequired) requiredChannel = "ROOT"
                    logOutcome(reason, "root", result)
                    if (result.coreStarted) return result
                    attempts += "Root=${root.message}"
                }

                BACKEND_STELLAR -> {
                    attempts += "Stellar=尚未接入"
                    Log.i(TAG, "reason=$reason backend=stellar available=false")
                }

                else -> {
                    attempts += "backend#$backend=未知"
                    Log.w(TAG, "reason=$reason backend=$backend unknown")
                }
            }
        }

        val detail = attempts.joinToString(" · ").ifBlank { "没有可执行的特权通道" }
        return degradedAdb?.copy(
            permissionRequired = permissionRequired,
            message = detail,
        ) ?: Result(
            coreStarted = false,
            directShellReady = false,
            channel = requiredChannel,
            permissionRequired = permissionRequired,
            message = detail,
        ).also { logOutcome(reason, "exhausted", it) }
    }

    private fun logOutcome(reason: String, backend: String, result: Result) {
        Log.i(
            TAG,
            "reason=$reason backend=$backend coreStarted=${result.coreStarted} shellReady=${result.directShellReady} permissionRequired=${result.permissionRequired} detail=${result.message.take(420)}",
        )
    }
}
