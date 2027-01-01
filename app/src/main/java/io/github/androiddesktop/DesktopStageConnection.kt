package io.github.androiddesktop

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import cn.paperfly.workbench.StageBridge
import java.util.UUID
import java.util.function.Consumer

/** Fixed server in the installed desktop APK. No command or path comes from an intent. */
internal fun stageServerCommand(context: Context, request: UUID? = null): String {
    val apk = DesktopCoreNative.adbShellQuote(context.applicationInfo.sourceDir)
    val argument = request?.let { " $it" }.orEmpty()
    return "CLASSPATH=$apk /system/bin/nohup /system/bin/app_process /system/bin " +
        "cn.paperfly.workbench.StandaloneServer$argument </dev/null >/dev/null 2>&1 &\n"
}

/** One desktop-owned connection for launches, shortcuts and recovery after Binder death. */
internal class DesktopStageConnection(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val pending = mutableListOf<Consumer<Boolean>>()
    private val ready = Runnable { if (StageBridge.ready()) complete() }
    private val timeout = Runnable { complete() }

    fun connect(result: Consumer<Boolean>) {
        if (StageBridge.ready()) {
            main.post { result.accept(StageBridge.ready()) }
            return
        }
        pending.add(result)
        if (pending.size != 1) return
        CoreIoDispatcher.execute {
            val started = runCatching { startAuthorizedService() }
                .onFailure { Log.w("DesktopStage", "Window service connection failed", it) }
                .getOrDefault(false)
            main.post {
                if (StageBridge.ready() || !started) complete()
                else {
                    StageBridge.observe(ready)
                    main.postDelayed(timeout, 10000L)
                }
            }
        }
    }

    private fun complete() {
        main.removeCallbacks(timeout)
        StageBridge.unobserve(ready)
        val connected = StageBridge.ready()
        val callbacks = pending.toList()
        pending.clear()
        callbacks.forEach { it.accept(connected) }
    }

    private fun startAuthorizedService(): Boolean {
        if (StageBridge.ready()) return true
        val client = PrivilegedCoreClient(context)
        val ping = client.ping()
        if (ping.success && ping.response.contains("shellUid=2000 ") && client.startStage().success) return true

        // Reuse the same channel ordering and grants as other desktop windows.
        val channel = DesktopCustomizationStore(context).privilegeChannel()
        for (backend in DesktopCoreNative.privilegeChannelPlan(channel.ordinal)) {
            if (StageBridge.ready()) return true
            when (backend) {
                PrivilegedCoreRecovery.BACKEND_SHIZUKU_SUI, PrivilegedCoreRecovery.BACKEND_STELLAR -> {
                    val bridge = ShizukuCoreBridge.get(context)
                    val status = bridge.status()
                    if (!status.privileged) continue
                    if (status.uid == 0) {
                        if (startRoot { bridge.runShellCommand(stageServerCommand(context, it)).success }) return true
                    } else if (bridge.runShellCommand(stageServerCommand(context)).success) return true
                }
                PrivilegedCoreRecovery.BACKEND_ROOT -> if (RootCoreBridge.isAuthorized(context) &&
                    startRoot { RootCoreBridge.startStage(context, it) }) return true
                PrivilegedCoreRecovery.BACKEND_WIRELESS_ADB -> {
                    val adb = AndroidAdbBridge.get(context)
                    if (adb.probeShell().shellReady && adb.runShellChecked(stageServerCommand(context)).success) return true
                }
            }
        }
        return false
    }

    // Keep the root Binder tied to this launch until the helper is stable.
    private fun startRoot(launch: (UUID) -> Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 34 || android.os.Process.myUid() / 100000 != 0) return false
        val request = UUID.randomUUID()
        if (!StageBridge.beginRoot(request)) return StageBridge.ready()
        try {
            if (!launch(request)) return false
            val deadline = SystemClock.elapsedRealtime() + 12000L
            var stableSince = 0L
            while (SystemClock.elapsedRealtime() < deadline && !StageBridge.ready()) {
                val binder = StageBridge.rootCandidate(request)
                if (binder != null && binder.pingBinder()) {
                    if (stableSince == 0L) stableSince = SystemClock.elapsedRealtime()
                    if (SystemClock.elapsedRealtime() - stableSince >= 600L) {
                        return StageBridge.confirmRoot(request, binder)
                    }
                } else stableSince = 0L
                Thread.sleep(100L)
            }
            return StageBridge.ready()
        } finally {
            StageBridge.cancelRoot(request)
        }
    }
}
