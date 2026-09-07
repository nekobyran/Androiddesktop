package io.github.androiddesktop

import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-level Shizuku recovery hook.
 *
 * Shizuku persists app authorization in its manager. When its server comes back, the provider
 * delivers a fresh binder even if MainActivity is not resumed. This hook turns that binder event
 * into a daemon UserService/Core restart so VirtualDisplay support is ready before a window opens.
 */
object ShizukuCoreAutostart {
    private const val TAG = "AndroiddesktopShizuku"

    private val installed = AtomicBoolean(false)
    private val scheduled = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Androiddesktop-shizuku-autostart").apply { isDaemon = true }
    }

    @Volatile
    private lateinit var appContext: Context

    private val availabilityListener = ShizukuCoreBridge.AvailabilityListener { reason ->
        if (reason == "binder-received" || reason == "listener-attached" || reason == "permission-granted") {
            schedule(reason)
        }
    }

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        appContext = context.applicationContext
        ShizukuCoreBridge.get(appContext).addAvailabilityListener(availabilityListener)
    }

    private fun schedule(reason: String) {
        if (!::appContext.isInitialized || !scheduled.compareAndSet(false, true)) return
        executor.execute {
            try {
                val customization = DesktopCustomizationStore(appContext).load()
                if (customization.privilegeChannel != DesktopPrivilegeChannel.Auto &&
                    customization.privilegeChannel != DesktopPrivilegeChannel.ShizukuSui
                ) {
                    return@execute
                }
                val bridge = ShizukuCoreBridge.get(appContext)
                val state = bridge.status()
                if (!state.binderAlive || !state.permissionGranted || !state.privileged) {
                    Log.i(
                        TAG,
                        "autostart skipped reason=$reason binder=${state.binderAlive} permission=${state.permissionGranted} uid=${state.uid ?: -1}",
                    )
                    return@execute
                }
                val token = CoreAuthTokenStore(appContext).ensureToken()
                val result = bridge.bootstrapCore(token, 6_000L)
                Log.i(
                    TAG,
                    "autostart reason=$reason coreStarted=${result.coreStarted} uid=${result.uid ?: -1} message=${result.message.take(480)}",
                )
            } finally {
                scheduled.set(false)
            }
        }
    }
}
