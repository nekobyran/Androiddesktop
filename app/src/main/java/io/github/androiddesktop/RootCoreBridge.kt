package io.github.androiddesktop

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Explicit Android root authorization and the already-authorized recovery transport.
 *
 * Core startup can be requested concurrently: [requestAuthorization] and
 * [bootstrapAuthorized] both run [startAuthorizedCore] on core IO workers, and a process-start
 * probe can race the authorized bootstrap. [startAuthorizedCore] is serialized on this object so
 * the second caller re-checks the control port and reuses the core the first caller started.
 */
object RootCoreBridge {
    data class Result(val authorized: Boolean, val coreStarted: Boolean, val message: String)
    private const val PREFERENCES = "androiddesktop.root"
    private const val AUTHORIZED = "authorized"
    private const val CORE_PROCESS_NAME = "adesktop_core"

    fun isAuthorized(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(AUTHORIZED, false)

    fun requestAuthorization(context: Context, onResult: (Result) -> Unit) {
        val app = context.applicationContext
        CoreIoDispatcher.execute {
            val result = runCatching {
                val grant = runSu("id -u", 60)
                if (grant.first != 0 || grant.second != "0") {
                    rememberAuthorization(app, false)
                    Result(false, false, "Root 授权未完成，请在设备的 Root 管理器中允许此应用")
                } else {
                    rememberAuthorization(app, true)
                    startAuthorizedCore(app)
                }
            }.getOrElse {
                rememberAuthorization(app, false)
                Result(false, false, "设备未提供可用的 su 授权入口：${it.javaClass.simpleName}")
            }
            Handler(Looper.getMainLooper()).post { onResult(result) }
        }
    }

    fun revokeAuthorization(context: Context) {
        rememberAuthorization(context.applicationContext, false)
    }

    /** Called on core IO workers. It never initiates a first-time root permission prompt. */
    fun bootstrapAuthorized(context: Context): Result {
        if (!isAuthorized(context)) return Result(false, false, "请先在设置中明确授予 Root")
        return runCatching { startAuthorizedCore(context.applicationContext) }.getOrElse {
            rememberAuthorization(context, false)
            Result(false, false, "Root 通道不可用，请重新授权：${it.javaClass.simpleName}")
        }
    }

    @Synchronized
    private fun startAuthorizedCore(context: Context): Result {
        val tokenStore = CoreAuthTokenStore(context)
        tokenStore.ensureToken()
        val client = PrivilegedCoreClient(context)
        val existing = client.ping(600)
        if (existing.success && existing.response.contains("trustedDisplayAllowed=true")) {
            return Result(true, true, "Root 已授权，现有窗口核心可继续使用")
        }
        if (existing.response == "ERR auth") {
            return Result(true, false, "控制端口属于另一安装实例，无法替换其核心")
        }
        val existingPid = Regex("pid=(\\d+)").find(existing.response)?.groupValues?.get(1)?.toInt()
        // app_process --nice-name 只改 argv/cmdline，内核 comm 仍是 main，所以身份检查用 ps 的 NAME。
        val stop = existingPid?.let {
            "case \"\$(ps -p $it -o NAME | tail -n 1)\" in $CORE_PROCESS_NAME) kill $it ;; *) exit 73 ;; esac; "
        }.orEmpty()
        val apk = DesktopCoreNative.adbShellQuote(context.applicationInfo.sourceDir)
        val tokenFile = DesktopCoreNative.adbShellQuote(tokenStore.tokenFile().absolutePath)
        val logFile = DesktopCoreNative.adbShellQuote(File(context.filesDir, "root-core.log").absolutePath)
        val command = stop + "CLASSPATH=$apk /system/bin/app_process /system/bin --nice-name=$CORE_PROCESS_NAME " +
            "io.github.androiddesktop.ShellCoreMain --token-file $tokenFile > $logFile 2>&1 < /dev/null &"
        val started = runSu(command, 10)
        if (started.first != 0) {
            rememberAuthorization(context, false)
            return Result(false, false, "Root 核心启动未完成（退出码 ${started.first}）")
        }
        val deadline = SystemClock.elapsedRealtime() + 6_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val ping = client.ping(500)
            if (ping.success && ping.response.contains("trustedDisplayAllowed=true")) {
                return Result(true, true, "Root 已授权，受信窗口核心已就绪")
            }
            Thread.sleep(120)
        }
        return Result(true, false, "Root 已授权，但窗口核心尚未就绪；可在设置中重新连接")
    }

    internal fun startStage(context: Context, request: java.util.UUID): Boolean {
        if (!isAuthorized(context)) return false
        return runSu(stageServerCommand(context, request), 10).first == 0
    }

    private fun rememberAuthorization(context: Context, granted: Boolean) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(AUTHORIZED, granted).apply()
    }

    private fun runSu(command: String, seconds: Long): Pair<Int, String> {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        if (!CoreProcessLifecycle.waitForExit(process, seconds, TimeUnit.SECONDS)) {
            process.destroy()
            error("Root authorization timed out")
        }
        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        return process.exitValue() to output
    }
}
