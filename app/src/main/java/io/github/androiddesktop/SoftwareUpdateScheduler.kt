package io.github.androiddesktop

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat

object SoftwareUpdateSchedule {
    private const val PREFS = "androiddesktop.software-updates"
    private const val JOB_ID = 0xAD47A
    const val KEY_ENABLED = "enabled"
    const val KEY_INTERVAL = "interval"
    const val KEY_TEST = "test_channel"
    const val KEY_CHANNEL_REVISION = "channel_revision"
    const val UPDATE_NOTIFICATION_ID = 0xAD47A
    const val KEY_CHECKED_AT = "checked_at"
    const val KEY_PACK_STATUS = "pack_status"
    const val KEY_APK_STATUS = "apk_status"
    const val DEFAULT_INTERVAL = 24L * 60 * 60 * 1000
    val INTERVALS = longArrayOf(6L * 60 * 60 * 1000, 12L * 60 * 60 * 1000, DEFAULT_INTERVAL, 7L * DEFAULT_INTERVAL)
    val INTERVAL_LABELS = arrayOf("6 小时", "12 小时", "24 小时", "7 天")

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isTestChannel(context: Context): Boolean = preferences(context).getBoolean(KEY_TEST, false)

    fun configure(context: Context, enabled: Boolean, interval: Long) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (enabled) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, SoftwareUpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(interval)
                .setPersisted(true)
                .build()
            check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "系统未接受检查任务" }
        } else {
            scheduler.cancel(JOB_ID)
        }
        preferences(context).edit().putBoolean(KEY_ENABLED, enabled).putLong(KEY_INTERVAL, interval).apply()
    }
}

class SoftwareUpdateJob : JobService() {
    private var worker: Thread? = null
    @Volatile private var running: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = params
        worker = Thread {
            val updater = DataPackUpdater(applicationContext)
            val packResult = runCatching { updater.check() }
            if (running !== params) return@Thread
            val prefs = SoftwareUpdateSchedule.preferences(applicationContext)
            val channel = prefs.all
            val revision = channel[SoftwareUpdateSchedule.KEY_CHANNEL_REVISION] as? Long ?: 0L
            val testChannel = channel[SoftwareUpdateSchedule.KEY_TEST] as? Boolean ?: false
            val apkResult = runCatching { updater.apkUpdateAvailable(testChannel) }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (running !== params) return@post
                val currentChannel = prefs.getLong(SoftwareUpdateSchedule.KEY_CHANNEL_REVISION, 0L) == revision
                val pack = packResult.getOrNull()
                val apk = if (currentChannel) apkResult.getOrNull() else null
                val packStatus = packResult.fold(
                    onSuccess = { if (it == null) "已是最新版本" else "发现数据包 ${it.version}" },
                    onFailure = { "检查失败：${it.message}" },
                )
                val apkStatus = if (!currentChannel) "通道已切换，请重新检查" else apkResult.fold(
                    onSuccess = { it.message },
                    onFailure = { "检查失败：${it.message}" },
                )
                prefs.edit()
                    .putString(SoftwareUpdateSchedule.KEY_PACK_STATUS, packStatus)
                    .putString(SoftwareUpdateSchedule.KEY_APK_STATUS, apkStatus)
                    .putLong(SoftwareUpdateSchedule.KEY_CHECKED_AT, System.currentTimeMillis())
                    .apply()
                if (pack != null || apk?.update != null) notifyUpdates(packStatus, apkStatus)
                running = null
                jobFinished(params, false)
            }
        }.also { it.name = "Androiddesktop-update-check"; it.start() }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running = null
        worker?.interrupt()
        return true
    }

    private fun notifyUpdates(packStatus: String, apkStatus: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = "software-updates"
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channel, "软件更新", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val builder = NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_update_24)
            .setContentTitle("Androiddesktop 发现更新")
            .setContentText("$packStatus · $apkStatus")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$packStatus\n$apkStatus"))
            .setAutoCancel(true)
        packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
            val pending = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.setContentIntent(pending)
        }
        manager.notify(SoftwareUpdateSchedule.UPDATE_NOTIFICATION_ID, builder.build())
    }
}
