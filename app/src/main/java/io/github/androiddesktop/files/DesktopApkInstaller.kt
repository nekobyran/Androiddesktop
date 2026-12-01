package io.github.androiddesktop.files

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import io.github.androiddesktop.DesktopAppPackageEvents
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHandle
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.MainActivity
import io.github.androiddesktop.R
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * Uses Android's installer sessions; only the platform may approve a pending installation.
 * Status records remain available when the desktop is recreated.
 */
internal object DesktopApkInstallState {
    private const val PREFS = "desktop_apk_installs"
    private const val ACTION_CHANGED = "io.github.androiddesktop.APK_INSTALL_CHANGED"
    private const val ACTION_CONFIRM = "io.github.androiddesktop.APK_INSTALL_CONFIRM"
    private const val CHANNEL = "desktop_apk_installs"
    private val activeWrites = ConcurrentHashMap.newKeySet<Int>()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun record(context: Context, id: Int): JSONObject? =
        prefs(context).getString(id.toString(), null)?.let(::JSONObject)

    fun write(context: Context, id: Int, record: JSONObject): Boolean =
        prefs(context).edit().putString(id.toString(), record.toString()).commit()

    fun remove(context: Context, id: Int) {
        prefs(context).edit().remove(id.toString()).apply()
        context.getSystemService(NotificationManager::class.java).cancel(id)
        confirmation(context, id, PendingIntent.FLAG_NO_CREATE)?.cancel()
    }

    fun records(context: Context): List<Pair<Int, JSONObject>> =
        prefs(context).all.keys.mapNotNull { key ->
            val id = key.toIntOrNull() ?: return@mapNotNull null
            record(context, id)?.let { id to it }
        }.sortedBy { it.first }

    fun changed(context: Context) {
        context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
    }

    fun writing(id: Int) { activeWrites.add(id) }
    fun finishedWriting(id: Int) { activeWrites.remove(id) }

    fun reconcile(context: Context) {
        val installer = context.packageManager.packageInstaller
        records(context).forEach { (id, value) ->
            val phase = value.optString("phase")
            if (id in activeWrites || phase !in setOf("preparing", "committing", "waiting")) return@forEach
            val session = installer.getSessionInfo(id)
            val definitelyUncommitted = phase == "preparing" ||
                (phase == "committing" && Build.VERSION.SDK_INT >= 26 && session != null && !session.isSealed)
            if (definitelyUncommitted) {
                if (session != null) runCatching { installer.abandonSession(id) }
                update(context, id, "failed", "安装准备中断，请重新安装。")
            } else {
                val message = if (session?.isActive == true) "系统正在处理安装，稍后将显示结果。"
                    else "暂未收到系统安装结果，请检查应用或稍后重试。"
                update(context, id, "unknown", message)
            }
        }
    }

    fun filter() = IntentFilter(ACTION_CHANGED)

    private fun confirmIntent(context: Context, id: Int) =
        Intent(context, DesktopApkConfirmationActivity::class.java)
            .setAction(ACTION_CONFIRM)
            .setData(Uri.parse("androiddesktop-install:$id"))

    fun confirmation(context: Context, id: Int, flags: Int): PendingIntent? =
        PendingIntent.getActivity(context, id, confirmIntent(context, id), flags or PendingIntent.FLAG_IMMUTABLE)

    fun saveConfirmation(context: Context, id: Int, confirm: Intent) {
        PendingIntent.getActivity(
            context, id, confirmIntent(context, id).putExtra(Intent.EXTRA_INTENT, confirm),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun notify(context: Context, id: Int, record: JSONObject) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "安装状态", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = if (record.optString("phase") == "pending") {
            confirmation(context, id, PendingIntent.FLAG_NO_CREATE)
        } else {
            PendingIntent.getActivity(
                context, id, Intent(context, MainActivity::class.java)
                    .setAction("io.github.androiddesktop.APK_INSTALL_RESULT")
                    .setData(Uri.parse("androiddesktop-install:$id"))
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_material_apps_24)
            .setContentTitle(record.optString("title"))
            .setContentText(if (record.optString("phase") == "pending") "点击继续系统确认" else record.optString("message"))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(id, notification)
    }

    @Synchronized
    fun dismissUnknown(context: Context, id: Int) {
        val record = record(context, id) ?: return
        if (record.optString("phase") == "unknown") {
            record.put("dismissed", true)
            write(context, id, record)
        }
    }

    @Synchronized
    fun update(context: Context, id: Int, phase: String, message: String) {
        val record = record(context, id) ?: return
        if (record.optString("phase") in setOf("success", "failed") &&
            phase !in setOf("success", "failed")) return
        record.put("phase", phase).put("message", message).remove("dismissed")
        write(context, id, record)
        if (phase == "waiting") context.getSystemService(NotificationManager::class.java).cancel(id)
        else notify(context, id, record)
        changed(context)
    }
}

class DesktopApkInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val record = DesktopApkInstallState.record(context, id) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION &&
            record.optString("phase") in setOf("success", "failed")) return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) {
                    DesktopApkInstallState.update(context, id, "unknown", "系统没有提供安装确认界面，请检查应用或重试。")
                } else {
                    DesktopApkInstallState.saveConfirmation(context, id, confirm)
                    DesktopApkInstallState.update(context, id, "pending", "需要系统确认才能继续安装。")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                if (record.optString("phase") != "success") {
                    DesktopApkInstallState.update(context, id, "success", "安装成功。")
                    DesktopAppPackageEvents.notifyInstallSucceeded(
                        context,
                        intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME),
                    )
                }
            }
            Int.MIN_VALUE ->
                DesktopApkInstallState.update(context, id, "unknown", "系统未返回安装状态，请检查应用或重试。")
            else -> DesktopApkInstallState.update(
                context, id, "failed",
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "安装未完成。",
            )
        }
    }
}

/** Resumes the exact platform-provided confirmation only after the user's tap. */
class DesktopApkConfirmationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.data?.schemeSpecificPart?.toIntOrNull() ?: -1
        if (DesktopApkInstallState.record(this, id)?.optString("phase") != "pending") {
            finish()
            return
        }
        @Suppress("DEPRECATION")
        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        if (confirm != null) {
            DesktopApkInstallState.update(this, id, "waiting", "等待系统安装结果。")
            try {
                startActivity(confirm)
            } catch (error: Exception) {
                DesktopApkInstallState.update(this, id, "unknown", error.message ?: "无法打开系统确认界面，请重试。")
            }
        } else {
            DesktopApkInstallState.update(this, id, "unknown", "安装确认已失效，请检查应用或重新安装。")
        }
        finish()
    }
}

internal class DesktopApkInstaller(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val worker: Executor,
) {
    private var resumed = false
    private var showing = false
    private val deferred = mutableSetOf<Int>()
    private var currentId: Int? = null
    private var currentPhase: String? = null
    private var currentDialog: DesktopMaterialDialogHandle? = null
    private val main = Handler(Looper.getMainLooper())
    private val reconcile = Runnable {
        if (resumed) {
            DesktopApkInstallState.reconcile(activity)
            showNext()
        }
    }
    private val updates = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val phase = currentId?.let { DesktopApkInstallState.record(context, it)?.optString("phase") }
            if (currentId != null && phase != currentPhase) currentDialog?.dismiss()
            if (resumed) { showNext(); scheduleReconcile() }
        }
    }

    init {
        ContextCompat.registerReceiver(activity, updates, DesktopApkInstallState.filter(), ContextCompat.RECEIVER_NOT_EXPORTED)
        if ((activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true) {
            onResume()
        }
    }

    fun open(uri: Uri, title: String) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                title = "允许安装应用",
                message = "请在系统设置中允许 Androiddesktop 安装应用，然后重新打开安装包。",
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("settings", "打开设置") {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                },
            ))
            return
        }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "安装应用",
            message = "要安装 $title 吗？系统可能要求再次确认。",
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            positiveAction = DesktopMaterialDialogAction("install", "安装") { submit(uri, title) },
        ))
    }

    private fun submit(uri: Uri, title: String) {
        val app = activity.applicationContext
        worker.execute {
            val installer = app.packageManager.packageInstaller
            var id = -1
            var commitAttempted = false
            try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                id = installer.createSession(params)
                DesktopApkInstallState.writing(id)
                check(DesktopApkInstallState.write(app, id, JSONObject().put("title", title).put("phase", "preparing").put("message", "正在准备安装。"))) {
                    "无法保存安装会话状态"
                }
                installer.openSession(id).use { session ->
                    val input = app.contentResolver.openInputStream(uri) ?: error("无法读取安装包")
                    input.use { source ->
                        session.openWrite("base.apk", 0, -1).use { destination ->
                            source.copyTo(destination)
                            session.fsync(destination)
                        }
                    }
                    val callback = Intent(app, DesktopApkInstallReceiver::class.java)
                    val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val status = PendingIntent.getBroadcast(app, id, callback, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                    val record = requireNotNull(DesktopApkInstallState.record(app, id)).put("phase", "committing")
                    check(DesktopApkInstallState.write(app, id, record)) { "无法保存安装会话状态" }
                    commitAttempted = true
                    session.commit(status.intentSender)
                }
            } catch (error: Exception) {
                if (id >= 0 && DesktopApkInstallState.record(app, id) != null) {
                    if (!commitAttempted) runCatching { installer.abandonSession(id) }
                    val phase = if (commitAttempted) "unknown" else "failed"
                    val message = if (commitAttempted) "提交结果未确认，请检查应用或重试。" else error.message ?: "无法提交安装。"
                    DesktopApkInstallState.update(app, id, phase, message)
                } else {
                    if (id >= 0) runCatching { installer.abandonSession(id) }
                    main.post {
                        if (activity.isFinishing || activity.isDestroyed) return@post
                        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                            title = "安装失败", message = error.message ?: "无法创建安装会话。",
                            positiveAction = DesktopMaterialDialogAction("close", "关闭"),
                        ))
                    }
                }
            } finally {
                if (id >= 0) {
                    DesktopApkInstallState.finishedWriting(id)
                    DesktopApkInstallState.changed(app)
                }
            }
        }
    }

    private fun scheduleReconcile() {
        main.removeCallbacks(reconcile)
        main.postDelayed(reconcile, 2_000L)
    }

    fun onResume() { resumed = true; deferred.clear(); showNext(); scheduleReconcile() }
    fun onPause() { resumed = false; main.removeCallbacks(reconcile) }
    fun dispose() { onPause(); activity.unregisterReceiver(updates) }

    private fun showNext() {
        if (showing || activity.isFinishing || activity.isDestroyed) return
        val next = DesktopApkInstallState.records(activity).firstOrNull { (id, value) ->
            id !in deferred && !value.optBoolean("dismissed") &&
                value.optString("phase") in setOf("pending", "success", "failed", "unknown")
        } ?: return
        val (id, record) = next
        val pending = record.optString("phase") == "pending"
        showing = true
        currentId = id
        currentPhase = record.optString("phase")
        currentDialog = dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = record.optString("title"),
            message = record.optString("message"),
            negativeAction = if (pending) DesktopMaterialDialogAction("later", "稍后") else null,
            positiveAction = if (pending) DesktopMaterialDialogAction("confirm", "继续") {
                val confirmation = DesktopApkInstallState.confirmation(activity, id, PendingIntent.FLAG_NO_CREATE)
                if (confirmation == null) DesktopApkInstallState.update(activity, id, "unknown", "安装确认已失效，请检查应用或重新安装。")
                else runCatching { confirmation.send() }.onFailure {
                    DesktopApkInstallState.update(activity, id, "unknown", it.message ?: "安装确认已失效，请检查应用或重新安装。")
                }
            } else DesktopMaterialDialogAction("close", "关闭"),
            onDismiss = {
                showing = false
                currentId = null
                currentPhase = null
                currentDialog = null
                val actualPhase = DesktopApkInstallState.record(activity, id)?.optString("phase")
                when {
                    actualPhase != record.optString("phase") -> Unit
                    pending -> deferred.add(id)
                    actualPhase == "unknown" -> DesktopApkInstallState.dismissUnknown(activity, id)
                    else -> DesktopApkInstallState.remove(activity, id)
                }
                if (resumed) main.post { showNext() }
            },
        ))
    }
}
