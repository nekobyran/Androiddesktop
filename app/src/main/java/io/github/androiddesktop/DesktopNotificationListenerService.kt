package io.github.androiddesktop

import android.app.Notification
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong


object DesktopNotificationRepository {
    private val observers = mutableSetOf<() -> Unit>()

    fun observe(callback: () -> Unit) {
        observers.add(callback)
    }

    fun stopObserving(callback: () -> Unit) {
        observers.remove(callback)
    }

    internal fun notifyChanged() = observers.toList().forEach { it() }

    internal fun clear() {
        entries.clear()
        notifyChanged()
    }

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

        val subText: String = "",
        val bigText: String = "",
        val groupKey: String? = null,
        val isGroupSummary: Boolean = false,
        val progressMax: Int = 0,
        val progress: Int = 0,
        val progressIndeterminate: Boolean = false,
        val largeIcon: Icon? = null,
        val actions: List<Notification.Action> = emptyList(),
        val isOngoing: Boolean = false,
        val isMediaNotification: Boolean = false,
        val clearable: Boolean = true,
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private val revisionCounter = AtomicLong(0L)
    internal var dismiss: ((Array<String>) -> Unit)? = null
    internal var readThrough = 0L
        private set

    internal fun markRead(snapshot: List<Entry>) {
        readThrough = maxOf(readThrough, snapshot.maxOfOrNull { it.revision } ?: 0L)
    }

    internal fun dismissVisible(values: List<Entry>): Boolean {
        val cancel = dismiss ?: return false
        val keys = values.filter { it.clearable && !it.isOngoing && entries[it.key]?.revision == it.revision }
            .map { it.key }.toTypedArray()
        if (keys.isEmpty()) return false
        return try {
            cancel(keys)
            true
        } catch (_: SecurityException) {
            false
        }
    }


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
        val bigText = extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val progressMax = extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX, 0)
        val progress = extras.getInt(android.app.Notification.EXTRA_PROGRESS, 0)
        val progressIndeterminate =
            extras.getBoolean(android.app.Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val largeIcon = notification.getLargeIcon()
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

            subText = subText,
            bigText = bigText,
            groupKey = value.groupKey ?: notification.group?.let { "${value.packageName}|$it" },
            isGroupSummary = (notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0,
            progressMax = progressMax,
            progress = progress,
            progressIndeterminate = progressIndeterminate,
            largeIcon = largeIcon,
            actions = notification.actions?.toList().orEmpty(),
            clearable = value.isClearable,
            isOngoing = (notification.flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0,
            isMediaNotification = notification.category == Notification.CATEGORY_TRANSPORT ||
                extras.containsKey(Notification.EXTRA_MEDIA_SESSION),
        )
    }

    fun removed(key: String) {
        entries.remove(key)
    }

    fun snapshot(): List<Entry> = entries.values.sortedByDescending { it.revision }

}

class DesktopNotificationListenerService : NotificationListenerService() {
    private val removeVisible: (Array<String>) -> Unit = { cancelNotifications(it) }
    private val handler = Handler(Looper.getMainLooper())
    private val sync = Runnable { syncActive() }
    private var connected = false

    override fun onListenerConnected() {
        connected = true
        handler.removeCallbacks(sync)
        syncActive()
    }

    private fun syncActive() {
        if (!connected) return
        val values = activeNotifications
        if (values == null) {
            handler.postDelayed(sync, 2500L)
            return
        }
        DesktopNotificationRepository.replaceAll(values.sortedBy { it.postTime }.toTypedArray(), packageManager)
        DesktopNotificationRepository.dismiss = removeVisible
        DesktopNotificationRepository.notifyChanged()
    }

    private fun releaseListener() {
        connected = false
        handler.removeCallbacks(sync)
        if (DesktopNotificationRepository.dismiss === removeVisible) {
            DesktopNotificationRepository.dismiss = null
            DesktopNotificationRepository.clear()
        }
    }

    override fun onListenerDisconnected() {
        releaseListener()
        DesktopNotificationAccess.reconnect(this)
    }

    override fun onDestroy() {
        releaseListener()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (connected && sbn != null) {
            DesktopNotificationRepository.posted(sbn, packageManager)
            DesktopNotificationRepository.notifyChanged()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) {
            DesktopNotificationRepository.removed(sbn.key)
            DesktopNotificationRepository.notifyChanged()
        }
    }
}
