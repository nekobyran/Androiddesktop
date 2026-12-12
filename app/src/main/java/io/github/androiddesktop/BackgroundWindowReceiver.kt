package io.github.androiddesktop

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Process
import android.view.View
import androidx.core.content.ContextCompat

/** Only the active, unlocked desktop accepts requests. No fallback to a physical display. */
internal fun MainActivity.DesktopHost.openBackgroundWindow(app: DesktopApp): Int? = with(hostActivity) {
    if (workspaceStarted || !DesktopSessionService.requested || windowAccessError() != null ||
        isFinishing || isDestroyed || customization.displayMode != DesktopDisplayMode.Desktop ||
        !isWindowLayerInitialized || windowLayer.width <= 0 || windowLayer.height <= 0 ||
        app.userId != Process.myUid() / 100_000 || app.packageName == packageName ||
        isHostedToolApp(app) || packageManager.getLaunchIntentForPackage(app.packageName) == null
    ) return null

    val existing = windowApps.entries.firstOrNull { it.value.instanceKey == app.instanceKey }
    if (existing != null) {
        return existing.key.takeIf { it !in closingWindowIds && embeddedSessions.containsKey(it) }
    }
    val id = windowSeq
    openAppInDesktopWindow(app, null, builtIn = false)
    val embedded = embeddedSessions[id] ?: return null
    // Stopped activities have no scheduled traversal. Lay out the app-owned layer
    // so the virtual display, input coordinates and desktop capture agree.
    val layer = windowLayer
    layer.measure(
        View.MeasureSpec.makeMeasureSpec(layer.width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(layer.height, View.MeasureSpec.EXACTLY),
    )
    layer.layout(layer.left, layer.top, layer.right, layer.bottom)
    if (embedded.startInBackground(embedded.width, embedded.height)) return id
    removeColumnImmediate(id)
    null
}

/**
 * Paired debugging clients may request a window and check readiness. The
 * receiver cannot start an activity or service, run commands or return pixels.
 */
internal class BackgroundWindowReceiver(private val host: MainActivity.DesktopHost) : BroadcastReceiver() {
    private val action = "io.github.androiddesktop.BACKGROUND_WINDOW"

    fun register(context: Context) {
        ContextCompat.registerReceiver(
            context, this, IntentFilter(action), android.Manifest.permission.DUMP,
            null, ContextCompat.RECEIVER_EXPORTED,
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != action || intent.`package` != context.packageName || !isOrderedBroadcast) return
        setResult(Activity.RESULT_CANCELED, "inactive", null)
        if (host.workspaceStarted || !DesktopSessionService.requested || host.windowAccessError() != null) return
        val target = intent.getStringExtra("app") ?: return
        val identity = DesktopCoreNative.desktopAppIdentity(target, Process.myUid() / 100_000)
        val app = host.resolveAppIdentity(identity) ?: return
        if (app.packageName != target) return
        when (intent.getStringExtra("operation")) {
            "open" -> {
                val id = host.openBackgroundWindow(app)
                if (id == null) setResult(Activity.RESULT_CANCELED, "unavailable", null)
                else setResult(Activity.RESULT_OK, "accepted window=$id", null)
            }
            "status" -> {
                val id = host.windowApps.entries.firstOrNull { it.value.instanceKey == identity }?.key
                val state = id?.let { host.embeddedSessions[it]?.currentState }
                if (id == null || state == null || state.terminalFailure) {
                    setResult(Activity.RESULT_CANCELED, "unavailable", null)
                    return
                }
                val summary = "window=$id display=${state.displayId}"
                if (!state.launched || state.displayId == null) {
                    setResult(Activity.RESULT_OK, "$summary ready=false", null)
                    return
                }
                val pending = goAsync()
                host.captureWindowForCommand(id) { frame ->
                    try {
                        val ready = frame != null && WindowFrameCache.isVisibleFrame(frame)
                        pending.resultCode = Activity.RESULT_OK
                        pending.resultData = "$summary ready=$ready"
                    } finally {
                        frame?.recycle()
                        pending.finish()
                    }
                }
            }
        }
    }
}
