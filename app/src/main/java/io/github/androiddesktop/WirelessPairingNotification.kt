package io.github.androiddesktop

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Notification surface for Android's wireless-debugging pairing flow.
 *
 * Pairing codes are accepted only through RemoteInput and are never persisted or logged. The
 * notification carries the already-discovered local mDNS endpoint so the inline reply remains
 * usable even if Android recreates the receiving component.
 */
object WirelessPairingNotification {
    const val ACTION_CORE_STATE_CHANGED = "io.github.androiddesktop.action.CORE_STATE_CHANGED"
    const val EXTRA_CORE_READY = "core_ready"
    const val EXTRA_ADB_READY = "adb_ready"
    const val EXTRA_MESSAGE = "message"


    internal const val ACTION_INLINE_PAIR = "io.github.androiddesktop.action.INLINE_PAIR"
    internal const val EXTRA_ENDPOINT_HOST = "endpoint_host"
    internal const val EXTRA_ENDPOINT_PORT = "endpoint_port"
    internal const val REMOTE_INPUT_PAIRING_CODE = "pairing_code"

    private const val CHANNEL_ID = "wireless_pairing"
    private const val NOTIFICATION_ID = 41031

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun showPairingPrompt(
        context: Context,
        endpoint: AndroidAdbBridge.PairingEndpoint,
        detail: String? = null
    ): Boolean {
        if (!canPost(context)) return false
        val manager = notificationManager(context)
        ensureChannel(manager)

        val replyIntent = Intent(context, WirelessPairingReplyReceiver::class.java).apply {
            action = ACTION_INLINE_PAIR
            putExtra(EXTRA_ENDPOINT_HOST, endpoint.host)
            putExtra(EXTRA_ENDPOINT_PORT, endpoint.port)
        }
        val replyFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val replyPendingIntent = PendingIntent.getBroadcast(
            context,
            endpoint.port,
            replyIntent,
            replyFlags
        )
        val remoteInput = RemoteInput.Builder(REMOTE_INPUT_PAIRING_CODE)
            .setLabel("6 位配对码")
            .build()
        val replyAction = Notification.Action.Builder(
            R.drawable.ic_wireless_debug,
            "输入配对码",
            replyPendingIntent
        ).addRemoteInput(remoteInput).build()

        val openIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPendingIntent = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val text = detail?.takeIf { it.isNotBlank() }
            ?: "已检测到本机 ADB TLS 配对服务，直接回复系统显示的 6 位配对码。"
        val notification = builder(context)
            .setSmallIcon(R.drawable.ic_wireless_debug)
            .setContentTitle("无线调试配对服务已就绪")
            .setContentText(text)
            .setContentIntent(openPendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .addAction(replyAction)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        return true
    }

    fun showPairingProgress(context: Context) {
        if (!canPost(context)) return
        val manager = notificationManager(context)
        ensureChannel(manager)
        manager.notify(
            NOTIFICATION_ID,
            builder(context)
                .setSmallIcon(R.drawable.ic_wireless_debug)
                .setContentTitle("正在完成无线调试配对")
                .setContentText("正在连接本机 adbd 并启动 shell core…")
                .setOnlyAlertOnce(true)
                .setProgress(0, 0, true)
                .build()
        )
    }

    fun showResult(
        context: Context,
        ready: Boolean,
        message: String,
        endpoint: AndroidAdbBridge.PairingEndpoint?
    ) {
        if (!canPost(context)) return
        if (!ready && endpoint != null) {
            showPairingPrompt(context, endpoint, "配对/核心启动未完成：${message.take(120)}")
            return
        }
        val manager = notificationManager(context)
        ensureChannel(manager)
        val resultBuilder = builder(context)
            .setSmallIcon(R.drawable.ic_wireless_debug)
            .setContentTitle(if (ready) "Androiddesktop 核心已就绪" else "无线调试未完成")
            .setContentText(message.take(160))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
        if (ready && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            resultBuilder.setTimeoutAfter(2_500L)
        }
        manager.notify(NOTIFICATION_ID, resultBuilder.build())
    }

    fun cancel(context: Context) {
        notificationManager(context).cancel(NOTIFICATION_ID)
    }

        fun sendCoreState(context: Context, coreReady: Boolean, adbReady: Boolean, message: String) {
        context.sendBroadcast(
            Intent(ACTION_CORE_STATE_CHANGED).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_CORE_READY, coreReady)
                putExtra(EXTRA_ADB_READY, adbReady)
                putExtra(EXTRA_MESSAGE, message.take(240))
            }
        )
    }


    private fun builder(context: Context): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

    private fun notificationManager(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "无线调试配对",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "检测到本机 ADB TLS 配对服务时，可直接输入六位配对码。"
                setShowBadge(false)
            }
        )
    }
}

class WirelessPairingReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WirelessPairingNotification.ACTION_INLINE_PAIR) return
        val code = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(WirelessPairingNotification.REMOTE_INPUT_PAIRING_CODE)
            ?.toString()
            ?.trim()
            .orEmpty()
        val host = intent.getStringExtra(WirelessPairingNotification.EXTRA_ENDPOINT_HOST).orEmpty()
        val port = intent.getIntExtra(WirelessPairingNotification.EXTRA_ENDPOINT_PORT, -1)
        val endpoint = AndroidAdbBridge.PairingEndpoint(host, port)
        if (!DesktopCoreNative.adbValidPairingCode(code) || host.isBlank() || port !in 1..65535) {
            WirelessPairingNotification.showResult(context, false, "配对码或配对服务已失效，请重新检测。", endpoint.takeIf { port in 1..65535 && host.isNotBlank() })
            return
        }

        WirelessPairingNotification.showPairingProgress(context)
        val pendingResult = goAsync()
        CoreIoDispatcher.execute {
            try {
                val bridge = AndroidAdbBridge.get(context)
                val pairing = bridge.pair(code, endpoint)
                val bootstrap = if (pairing.paired) {
                    val token = runCatching { CoreAuthTokenStore(context).ensureToken() }.getOrNull()
                    token?.let { bridge.bootstrapCore(context.packageName, it) }
                } else {
                    null
                                }
                val persistentCoreReady = bootstrap?.coreStarted == true

                // A connected TLS transport is not shell readiness: bootstrap only
                // accepts uid=2000, so re-check that gate before claiming ADB-ready.
                val verifiedShell = if (!persistentCoreReady && bootstrap?.connected == true) {
                    runCatching { bridge.probeShell(2_500L) }.getOrNull()
                } else {
                    null
                }
                val adbShellReady = persistentCoreReady || verifiedShell?.shellReady == true
                val message = when {
                    persistentCoreReady -> bootstrap?.message ?: "shell core 已认证并运行"
                    adbShellReady -> "无线 ADB 已配对并连接，但持久 core 启动失败。${bootstrap?.message.orEmpty()}"
                    bootstrap != null -> bootstrap.message
                    else -> pairing.message
                }
                val onboardingEdit = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("core_setup_complete_v2", persistentCoreReady)
                if (pairing.paired || adbShellReady) {
                    onboardingEdit.putBoolean("wireless_pairing_complete_v1", true)
                }
                onboardingEdit.apply()
                WirelessPairingNotification.showResult(context, persistentCoreReady, message, endpoint)
                                WirelessPairingNotification.sendCoreState(context, persistentCoreReady, adbShellReady, message)


            } catch (error: Throwable) {
                context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
                    .edit().putBoolean("core_setup_complete_v2", false).apply()
                val message = "无线配对处理失败：${error.javaClass.simpleName}"
                WirelessPairingNotification.showResult(context, false, message, endpoint)
                                WirelessPairingNotification.sendCoreState(context, false, false, message)

            } finally {
                pendingResult.finish()
            }
        }
    }

    
}
