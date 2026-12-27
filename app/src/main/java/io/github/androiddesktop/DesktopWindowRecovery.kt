package io.github.androiddesktop

import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.View

internal data class RestoredSurface(
    val info: PrivilegedCoreClient.TrustedDisplayInfo,
    val portrait: Boolean,
    val floatingBounds: Rect?,
)

/**
 * Android may reclaim the Activity process while the shell service still owns
 * every display. Keep only the handles and layout in the system's task state.
 * An explicit exit or a new task has no hand-off and does not reopen apps.
 */
internal class DesktopWindowRecovery(private val host: MainActivity.DesktopHost) {
    private var pending = emptyList<Bundle>()
    private var checking = false
    private var recheck = false
    var waitingForService = false
        private set
    private var deadlinePosted = false
    private val fallback = Runnable {
        waitingForService = false
        if (pending.isNotEmpty() && host.workspaceStarted && !host.hostActivity.isDestroyed) {
            host.probeCoreOnly()
        }
    }

    fun save(state: Bundle) = with(host) {
        val layout = niriManager.snapshot()
        val positions = layout.windows.associateBy { it.windowId }
        val records = ArrayList(pending)
        for ((id, view) in embeddedSessions) {
            if (id in closingWindowIds) continue
            val info = view.retainedSurface() ?: continue
            val app = windowApps[id] ?: continue
            val position = positions[id] ?: continue
            records.add(Bundle().apply {
                putInt("display", info.displayId)
                putLong("instance", info.instanceNanos)
                putString("package", app.packageName)
                putInt("user", app.userId)
                putString("label", app.label)
                putString("glyph", app.glyph)
                putBoolean("portrait", view.portraitOnLaunch)
                putBoolean("minimized", id in minimizedWindowIds)
                putBoolean("focused", id == layout.focusedWindowId)
                if (position.floating) putParcelable("bounds", Rect(position.bounds))
            })
        }
        if (records.isNotEmpty()) {
            state.putInt(HOST_PID, Process.myPid())
            state.putParcelableArrayList(WINDOWS, records)
        }
    }

    @Suppress("DEPRECATION")
    fun prepare(state: Bundle?) {
        if (state == null || state.getInt(HOST_PID) == Process.myPid()) return
        pending = state.getParcelableArrayList<Bundle>(WINDOWS) ?: return
        waitingForService = pending.isNotEmpty()
        // A simultaneous new window must not release displays that have yet
        // to be checked by the reconnect worker.
        PrivilegedCoreClient.reserveSurfaces(pending.map { "${it.getInt("display")}:${it.getLong("instance")}" })
    }

    fun reconnect() {
        if (pending.isEmpty() || !host.workspaceStarted || !host.desktopWindowModeActive()) return
        if (waitingForService && !deadlinePosted) {
            // On process restart Shizuku's Binder arrives after Application.onCreate.
            // Keep a normal fallback, but don't race it against reattaching live displays.
            deadlinePosted = true
            host.rootLayer.postDelayed(fallback, 2_000L)
        }
        if (checking) {
            recheck = true
            return
        }
        checking = true
        val app = host.hostActivity.applicationContext
        CoreIoDispatcher.executeWindowStart {
            val owned = PrivilegedCoreClient(app).retainedSurfaces()
            host.hostActivity.runOnUiThread {
                checking = false
                val retry = recheck
                recheck = false
                if (host.hostActivity.isDestroyed || host.hostActivity.isFinishing || !host.workspaceStarted) return@runOnUiThread
                if (owned == null) {
                    if (retry) reconnect()
                    return@runOnUiThread
                }
                if (host.desktopWindowModeActive()) {
                    host.rootLayer.removeCallbacks(fallback)
                    waitingForService = false
                    attach(owned)
                    host.markCoreReady("已接回本机显示服务", "SHIZUKU")
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun attach(owned: Map<Int, PrivilegedCoreClient.RetainedSurface>) = with(host) {
        val records = pending
        pending = emptyList()
        val focusedBefore = niriManager.focusedId
        var focused = -1
        val minimized = mutableListOf<Int>()
        var count = 0
        for (row in records) {
            val target = owned[row.getInt("display")] ?: continue
            if (target.info.instanceNanos != row.getLong("instance") ||
                target.pkg != row.getString("package") || target.user != row.getInt("user")) continue
            val app = DesktopApp(row.getString("label") ?: target.pkg, target.pkg,
                row.getString("glyph").orEmpty(), target.pkg, target.user)
            val id = windowSeq
            addWindow(app, DisplayMode.PrivilegedVirtualDisplay, "接回原应用任务", allowDuplicate = true,
                restored = RestoredSurface(target.info, row.getBoolean("portrait"), row.getParcelable<Rect>("bounds")))
            if (row.getBoolean("minimized")) minimized.add(id)
            else if (row.getBoolean("focused")) focused = id
            count++
        }
        Log.i("AndroiddesktopRecovery", "matched local displays=$count saved=${records.size}")
        if (count == 0) return@with
        for (id in minimized) {
            minimizedWindowIds.add(id)
            columnViews[id]?.visibility = View.INVISIBLE
        }
        val select = if (focusedBefore >= 0) focusedBefore else focused
        if (select >= 0) niriManager.focusWindow(select)
        // All surfaces receive their final tile geometry on the first layout.
        applyWorkspaceState(niriManager.snapshot(), animateLayout = false)
    }

    private companion object {
        const val HOST_PID = "desktop.session.pid"
        const val WINDOWS = "desktop.session.windows"
    }
}
