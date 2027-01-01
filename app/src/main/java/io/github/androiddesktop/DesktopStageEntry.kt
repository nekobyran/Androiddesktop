package io.github.androiddesktop

import android.view.View
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import cn.paperfly.workbench.StageBridge

internal class DesktopStageEntry : DefaultLifecycleObserver {
    private var waiting: DesktopApp? = null
    private var attempt: Any? = null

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
        attempt = null
        owner.lifecycle.removeObserver(this)
    }

    fun open(host: MainActivity.DesktopHost, app: DesktopApp, anchor: View?, offerSetup: Boolean = true) {
        if (attempt != null) return
        waiting = null
        val activity = host.hostActivity
        val token = Any()
        attempt = token
        activity.lifecycle.addObserver(this)
        (activity.application as StageBridge.Host).connectStage { ready ->
            if (attempt !== token) return@connectStage
            attempt = null
            activity.lifecycle.removeObserver(this)
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@connectStage
            if (ready) {
                host.launchAndroidApp(app, anchor?.takeIf { it.isShown }, pseudoDirect = false)
            } else if (offerSetup) {
                waiting = app
                host.showWirelessDebugGuide()
            } else {
                DesktopFeedback.show(host.rootLayer, "台前调度无法连接窗口服务，请重试")
            }
        }
    }
}
