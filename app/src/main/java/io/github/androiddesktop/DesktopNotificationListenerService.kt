package io.github.androiddesktop

import android.app.PendingIntent
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

object DesktopNotificationRepository {
    data class Entry(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val postedAtMs: Long,
        val contentIntent: PendingIntent?,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun replaceAll(values: Array<StatusBarNotification>, packageManager: PackageManager) {
        entries.clear()
        values.forEach { posted(it, packageManager) }
    }

    fun posted(value: StatusBarNotification, packageManager: PackageManager) {
        val notification = value.notification
        val extras = notification.extras
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val appLabel = runCatching {
            val info = packageManager.getApplicationInfo(value.packageName, 0)
            packageManager.getApplicationLabel(info).toString().trim()
        }.getOrElse { value.packageName }
        entries[value.key] = Entry(
            key = value.key,
            packageName = value.packageName,
            appLabel = appLabel,
            title = title.ifBlank { appLabel },
            text = text,
            postedAtMs = value.postTime,
            contentIntent = notification.contentIntent,
        )
    }

    fun removed(key: String) {
        entries.remove(key)
    }

    fun snapshot(): List<Entry> = entries.values.sortedByDescending { it.postedAtMs }
}

class DesktopNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        DesktopNotificationRepository.replaceAll(activeNotifications ?: emptyArray(), packageManager)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) DesktopNotificationRepository.posted(sbn, packageManager)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) DesktopNotificationRepository.removed(sbn.key)
    }
}
