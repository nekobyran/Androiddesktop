package io.github.androiddesktop

import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-level privileged-core recovery hook.
 *
 * Shizuku binder lifecycle events are one recovery signal, while a process start also gives a
 * previously paired Wireless ADB transport a chance to restore CORE. Backend ordering remains
 * Rust-owned through DesktopCoreNative.privilegeChannelPlan().
 *
 * Root is also an already-authorized recovery source: a granted su channel restarts CORE through
 * RootCoreBridge.bootstrapAuthorized without a first-time prompt, so it takes part in the same
 * process-start recovery gate as Shizuku/Sui and Wireless ADB.
 */
object ShizukuCoreAutostart {
    private const val TAG = "AndroiddesktopCoreAutostart"

    private val installed = AtomicBoolean(false)
    private val scheduled = AtomicBoolean(false)
    private val rerunPending = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Androiddesktop-core-autostart").apply { isDaemon = true }
    }

    @Volatile
    private lateinit var appContext: Context

    private val availabilityListener = ShizukuCoreBridge.AvailabilityListener { reason ->
        if (
            reason == "binder-received" ||
            reason == "listener-attached" ||
            reason == "permission-granted" ||
            reason == "user-service-connected" ||
            reason == "binder-dead"
        ) {
            schedule("shizuku:$reason")
        }
    }

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        appContext = context.applicationContext
        ShizukuCoreBridge.get(appContext).addAvailabilityListener(availabilityListener)
        schedule("process-start")
    }

    private fun schedule(reason: String) {
        if (!::appContext.isInitialized) return
        if (!scheduled.compareAndSet(false, true)) {
            rerunPending.set(true)
            return
        }
        executor.execute {
            try {
                val customization = DesktopCustomizationStore(appContext).load()
                val plan = DesktopCoreNative.privilegeChannelPlan(customization.privilegeChannel.ordinal).toList()
                if (
                    PrivilegedCoreRecovery.BACKEND_SHIZUKU_SUI !in plan &&
                    PrivilegedCoreRecovery.BACKEND_WIRELESS_ADB !in plan &&
                    PrivilegedCoreRecovery.BACKEND_ROOT !in plan
                ) {
                    Log.i(TAG, "reason=$reason skipped plan=${plan.joinToString()}")
                    return@execute
                }

                val result = PrivilegedCoreRecovery.recover(
                    context = appContext,
                    privilegeChannel = customization.privilegeChannel,
                    reason = "autostart:$reason",
                    shizukuTimeoutMs = 6_000L,
                )
                Log.i(
                    TAG,
                    "reason=$reason plan=${plan.joinToString()} coreStarted=${result.coreStarted} shellReady=${result.directShellReady} channel=${result.channel} permissionRequired=${result.permissionRequired} detail=${result.message.take(480)}",
                )
            } finally {
                scheduled.set(false)
                if (rerunPending.getAndSet(false)) {
                    schedule("coalesced")
                }
            }
        }
    }
}
