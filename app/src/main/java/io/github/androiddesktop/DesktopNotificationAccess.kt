package io.github.androiddesktop

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

internal object DesktopNotificationAccess {
    enum class State { Denied, Connecting, Connected }

    private fun component(context: Context) = ComponentName(context, DesktopNotificationListenerService::class.java)

    fun granted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 27) {
            return context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return manager.isNotificationListenerAccessGranted(component(context))
    }

    private var nextBind = 0L

    fun state(context: Context): State {
        if (!granted(context)) {
            nextBind = 0L
            return State.Denied
        }
        if (DesktopNotificationRepository.dismiss != null) return State.Connected
        return State.Connecting
    }

    fun reconnect(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextBind || state(context) != State.Connecting) return
        nextBind = now + 15_000L
        NotificationListenerService.requestRebind(component(context))
    }

    fun open(context: Context) {
        if (Build.VERSION.SDK_INT >= 30) {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())
            try {
                context.startActivity(detail)
                return
            } catch (_: ActivityNotFoundException) {
                // Some manufacturer builds only expose the listener list.
            }
        }
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
}
