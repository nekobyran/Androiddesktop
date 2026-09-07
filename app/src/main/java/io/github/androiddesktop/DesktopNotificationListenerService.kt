package io.github.androiddesktop

import android.app.PendingIntent
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong


object DesktopNotificationRepository {
    data class Entry(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val text: String,
                        val postedAtMs: Long,
        val updatedAtMs: Long,
        val revision: Long,

        val contentIntent: PendingIntent?,

    )

        private val entries = ConcurrentHashMap<String, Entry>()
    private val revisionCounter = AtomicLong(0L)


        fun replaceAll(values: Array<StatusBarNotification>, packageManager: PackageManager) {
        entries.clear()
        values.forEach { posted(it, packageManager, updatedAtMs = it.postTime) }
    }

    fun posted(
        value: StatusBarNotification,
        packageManager: PackageManager,
        updatedAtMs: Long = System.currentTimeMillis(),
    ) {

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
                        updatedAtMs = updatedAtMs,

            revision = revisionCounter.incrementAndGet(),

            contentIntent = notification.contentIntent,

        )
    }

    fun removed(key: String) {
        entries.remove(key)
    }

        fun snapshot(): List<Entry> = entries.values.sortedByDescending { it.revision }

}

class DesktopNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        DesktopNotificationRepository.replaceAll(activeNotifications ?: emptyArray(), packageManager)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) {
            DesktopNotificationRepository.posted(sbn, packageManager)
            Log.i("AndroiddesktopNotif", "posted package=${sbn.packageName} key=${sbn.key}")
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) DesktopNotificationRepository.removed(sbn.key)
    }
}
