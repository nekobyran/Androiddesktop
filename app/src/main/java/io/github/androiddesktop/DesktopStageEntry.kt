package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import cn.paperfly.workbench.ActivationHost
import cn.paperfly.workbench.activation.RootActivation
import cn.paperfly.workbench.activation.ShizukuActivation

/** The desktop owns authorization. Stage still owns its typed window service and live tasks. */
internal class DesktopStageEntry : DefaultLifecycleObserver {
    private val main = Handler(Looper.getMainLooper())
    private var waiting: DesktopApp? = null
    private var connected: Runnable? = null
    private var timeout: Runnable? = null

    fun cancelPending() {
        waiting = null
    }

    fun resumePending(host: MainActivity.DesktopHost) {
        val app = waiting ?: return
        waiting = null
        host.toggleWirelessGuide(false)
        open(host, app, null, offerSetup = false)
    }

    override fun onStop(owner: LifecycleOwner) {
        clearConnection(owner)
    }

    private fun clearConnection(owner: LifecycleOwner) {
        owner.lifecycle.removeObserver(this)
        connected?.let(ActivationHost::unobserve)
        timeout?.let(main::removeCallbacks)
        connected = null
        timeout = null
    }

    fun open(host: MainActivity.DesktopHost, app: DesktopApp, anchor: View?, offerSetup: Boolean = true) {
        if (connected != null) return
        val activity = host.hostActivity
        val channel = host.customization.privilegeChannel
        waiting = null
        fun enter() {
            clearConnection(activity)
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                host.launchAndroidApp(app, anchor?.takeIf { it.isShown }, pseudoDirect = false)
            }
        }
        if (ActivationHost.ready()) return enter()

        val listener = object : Runnable {
            override fun run() {
                if (connected === this && ActivationHost.ready()) enter()
            }
        }
        connected = listener
        activity.lifecycle.addObserver(this)
        ActivationHost.observe(listener)
        fun failed(reason: String, needsGrant: Boolean) {
            if (connected !== listener) return
            if (ActivationHost.ready()) return enter()
            clearConnection(activity)
            Log.w("DesktopStage", reason)
            if (needsGrant && offerSetup) {
                waiting = app
                host.showWirelessDebugGuide()
            } else {
                DesktopFeedback.show(host.rootLayer, "台前调度无法连接窗口服务，请重试")
            }
        }
        fun awaitBridge(timeoutMs: Long = 10000L) {
            if (connected !== listener) return
            if (ActivationHost.ready()) return enter()
            timeout = Runnable { failed("Stage binder did not connect", false) }
                .also { main.postDelayed(it, timeoutMs) }
        }

        // Use the desktop's existing socket even after a wireless debugging session has ended.
        CoreIoDispatcher.execute {
            val result = runCatching {
                val client = PrivilegedCoreClient(activity)
                val ping = client.ping()
                if (ping.success && ping.response.contains("shellUid=2000 ")) client.startStage()
                else null
            }
            main.post {
                if (connected !== listener) return@post
                if (ActivationHost.ready()) return@post enter()
                if (result.getOrNull()?.success == true) return@post awaitBridge()
                val shizuku = channel != DesktopPrivilegeChannel.Root && channel != DesktopPrivilegeChannel.WirelessAdb
                if (shizuku && ShizukuActivation.get(activity).connectAuthorizedDesktop()) {
                    return@post awaitBridge()
                }
                if ((channel == DesktopPrivilegeChannel.Auto || channel == DesktopPrivilegeChannel.Root) &&
                    RootCoreBridge.isAuthorized(activity) && RootActivation.get(activity).activate()) {
                    return@post awaitBridge(28000L)
                }
                if (channel != DesktopPrivilegeChannel.Auto && channel != DesktopPrivilegeChannel.WirelessAdb) {
                    return@post failed(result.exceptionOrNull()?.message ?: "No authorized window channel", true)
                }
                CoreIoDispatcher.execute {
                    val launch = runCatching {
                        val adb = AndroidAdbBridge.get(activity)
                        if (!adb.probeShell().shellReady) return@runCatching null
                        val apk = DesktopCoreNative.adbShellQuote(activity.applicationInfo.sourceDir)
                        adb.runShellChecked(
                            "CLASSPATH=$apk nohup /system/bin/app_process /system/bin " +
                                "cn.paperfly.workbench.StandaloneServer </dev/null >/dev/null 2>&1 &\n",
                            6000L,
                        )
                    }
                    main.post ready@{
                        if (connected !== listener) return@ready
                        val response = launch.getOrNull()
                        if (response?.success == true) awaitBridge()
                        else failed(launch.exceptionOrNull()?.message ?: response?.output ?: "Window permission required", response == null)
                    }
                }
            }
        }
    }
}
