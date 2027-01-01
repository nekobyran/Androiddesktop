package io.github.androiddesktop

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import io.github.androiddesktop.files.AndroidFileManagerController
import org.json.JSONObject

/** Permission and CORE readiness adapter for the onboarding host. Call on the UI thread. */
internal class DesktopOnboardingPermissions(
    private val activity: Activity,
    private val files: AndroidFileManagerController,
    private val channel: () -> DesktopPrivilegeChannel,
    private val openCoreSetup: () -> Unit,
    private val onChanged: (JSONObject) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val shizuku = ShizukuCoreBridge.get(activity.applicationContext)
    private var disposed = false
    private var generation = 0L
    private var notificationRequested = false
    private var filesRequested = false
    private var coreStatus = "checking"
    private var coreReason = "checking"

    private val coreListener = ShizukuCoreBridge.AvailabilityListener {
        main.post { if (!disposed) refresh() }
    }

    init {
        shizuku.addAvailabilityListener(coreListener)
    }

    fun snapshot(): JSONObject = JSONObject()
        .put("inbox", item(if (DesktopNotificationAccess.granted(activity)) "granted" else "denied"))
        .put("notifications", item(notificationStatus()))
        .put("files", item(filesStatus()))
        .put("core", item(coreStatus)
            .put("reason", coreReason)
            .put("channel", channelName(channel())))

    fun refresh() {
        if (disposed) return
        val current = ++generation
        coreStatus = "checking"
        coreReason = "checking"
        onChanged(snapshot())
        val context = activity.applicationContext
        CoreIoDispatcher.execute {
            val ping = runCatching { PrivilegedCoreClient(context).ping(500) }
            main.post {
                if (disposed || generation != current) return@post
                val unsupported = channel() == DesktopPrivilegeChannel.Stellar
                when {
                    ping.getOrNull()?.success == true -> {
                        coreStatus = "granted"
                        coreReason = "ready"
                    }
                    unsupported -> {
                        coreStatus = "unsupported"
                        coreReason = "unsupported_channel"
                    }
                    ping.isFailure -> {
                        coreStatus = "denied"
                        coreReason = "probe_failed"
                    }
                    else -> {
                        coreStatus = "denied"
                        coreReason = "not_ready"
                    }
                }
                onChanged(snapshot())
            }
        }
    }

    fun request(permission: String): Result<Unit> = runCatching {
        check(!disposed) { "权限引导已关闭" }
        when (permission) {
            "inbox" -> DesktopNotificationAccess.open(activity)
            "notifications" -> requestNotifications()
            "files" -> requestFiles()
            "core" -> openCoreSetup()
            else -> throw IllegalArgumentException("未知权限：$permission")
        }
    }

    fun onRequestPermissionsResult(requestCode: Int): Boolean {
        if (requestCode != NOTIFICATION_REQUEST_CODE &&
            requestCode != AndroidFileManagerController.REQUEST_SHARED_STORAGE_PERMISSION) return false
        refresh()
        return true
    }

    fun onResume() = refresh()

    fun dispose() {
        if (disposed) return
        disposed = true
        generation++
        shizuku.removeAvailabilityListener(coreListener)
    }

    private fun item(status: String): JSONObject = JSONObject()
        .put("status", status)
        .put("required", false)

    private fun notificationStatus(): String =
        if (NotificationManagerCompat.from(activity).areNotificationsEnabled()) "granted" else "denied"

    @Suppress("DEPRECATION")
    private fun filesStatus(): String {
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && !Environment.isExternalStorageLegacy()) {
            return "unsupported"
        }
        val writable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
            activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        return if (files.hasBroadStorageAccess() && writable) "granted" else "denied"
    }

    private fun requestNotifications() {
        if (notificationStatus() == "granted") {
            refresh()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            (!notificationRequested || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            notificationRequested = true
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST_CODE)
            return
        }
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            try {
                activity.startActivity(notificationSettings)
            } catch (_: ActivityNotFoundException) {
                activity.startActivity(details)
            } catch (_: SecurityException) {
                activity.startActivity(details)
            }
        } else {
            activity.startActivity(details)
        }
    }

    private fun requestFiles() {
        when (filesStatus()) {
            "granted" -> refresh()
            "unsupported" -> throw UnsupportedOperationException("当前系统的分区存储不支持授予全文件访问")
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${activity.packageName}"))
                try {
                    activity.startActivity(perApp)
                } catch (_: ActivityNotFoundException) {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: SecurityException) {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                val readDenied = activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                val writeDenied = activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                val permanentlyDenied =
                    (readDenied && !activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)) ||
                    (writeDenied && !activity.shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE))
                if (filesRequested && permanentlyDenied) {
                    activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${activity.packageName}")))
                } else {
                    filesRequested = true
                    files.requestBroadStorageAccess()
                }
            }
        }
    }

    private fun channelName(value: DesktopPrivilegeChannel): String = when (value) {
        DesktopPrivilegeChannel.Auto -> "auto"
        DesktopPrivilegeChannel.ShizukuSui -> "shizuku"
        DesktopPrivilegeChannel.WirelessAdb -> "wireless_adb"
        DesktopPrivilegeChannel.Root -> "root"
        DesktopPrivilegeChannel.Stellar -> "stellar"
    }

    companion object {
        const val NOTIFICATION_REQUEST_CODE = 0x46A2
    }
}
