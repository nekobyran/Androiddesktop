package io.github.androiddesktop

import android.util.Log

/** Serialize encoder changes per display and discard superseded requests. */
internal class WindowFrameLimits(private val core: PrivilegedCoreClient) {
    private var display = -1
    private var applied = -1
    private var cpu = 100

    fun apply(id: Int, initial: Int, limit: Int, percent: Int, interactive: Boolean, current: () -> Boolean) {
        WindowFrameLimitDispatcher.execute(interactive) {
            synchronized(this) {
                if (!current()) return@synchronized
                if (display != id) {
                    display = id
                    applied = initial
                    cpu = 100
                }
                if (applied == limit && cpu == percent) return@synchronized
                val result = core.setDisplayFrameLimit(id, limit, percent)
                if (result.success) {
                    applied = limit
                    cpu = percent
                    Log.i("AndroiddesktopRender", "frameLimit display=$id fps=$limit input=$interactive")
                } else {
                    Log.w("AndroiddesktopRender", result.response)
                }
            }
        }
    }
}
