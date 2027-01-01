package io.github.androiddesktop

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.util.IdentityHashMap

private const val CHANNEL = "hegimi_active_turns"
private const val STOP = "io.github.androiddesktop.HEGIMI_STOP_TURNS"

/** 仅在用户发起的轮次期间持有前台服务。面板仍负责请求和工具的取消。 */
internal object HegimiBackground {
    private val turns = IdentityHashMap<Any, () -> Unit>()
    private var sequence = 0
    internal var requestId = 0
        private set

    private fun preferences(context: Context) =
        context.getSharedPreferences("hegimi_background", Context.MODE_PRIVATE)

    fun isEnabled(context: Context) = preferences(context).getBoolean("enabled", true)

    @MainThread
    fun setEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean("enabled", enabled).apply()
        if (enabled) start(context) else stop(context)
    }

    @MainThread
    fun begin(context: Context, session: Any, cancel: () -> Unit) {
        turns[session] = cancel
        if (isEnabled(context)) start(context)
    }

    @MainThread
    fun end(context: Context, session: Any) {
        turns.remove(session)
        if (turns.isEmpty()) stop(context)
    }

    private fun start(context: Context) {
        if (requestId != 0 || turns.isEmpty()) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        ) {
            Toast.makeText(context, "请允许 Hegimi 对话通知，以便在后台停止请求", Toast.LENGTH_LONG).show()
        }
        try {
            val intent = Intent(context, HegimiBackgroundService::class.java).putExtra("request", ++sequence)
            ContextCompat.startForegroundService(context, intent)
            requestId = sequence
        } catch (error: RuntimeException) {
            failed(context, error)
        }
    }

    private fun stop(context: Context) {
        if (requestId == 0) return
        requestId = 0
        context.stopService(Intent(context, HegimiBackgroundService::class.java))
    }

    internal fun cancelTurns(context: Context) {
        val callbacks = turns.values.toList()
        turns.clear()
        stop(context)
        callbacks.forEach { it() }
    }

    internal fun failed(context: Context, error: RuntimeException) {
        requestId = 0
        Log.e("HegimiBackground", "无法启动对话前台服务", error)
        Toast.makeText(context, "系统未允许 Hegimi 后台运行", Toast.LENGTH_LONG).show()
    }

    internal fun destroyed(id: Int) {
        if (id == requestId) requestId = 0
    }
}

internal class HegimiBackgroundService : Service() {
    private var activeId = 0

    override fun onDestroy() {
        HegimiBackground.destroyed(activeId)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getIntExtra("request", 0) ?: 0
        if (HegimiBackground.requestId == 0) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (id != HegimiBackground.requestId) return START_NOT_STICKY
        if (intent?.action == STOP) {
            HegimiBackground.cancelTurns(this)
            return START_NOT_STICKY
        }
        activeId = id
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Hegimi 对话", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val stop = PendingIntent.getService(
            this, id, Intent(this, HegimiBackgroundService::class.java).setAction(STOP).putExtra("request", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_auto_awesome_24)
            .setContentTitle("Hegimi 正在处理对话")
            .setContentText("所有请求结束后将自动停止后台运行")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_stop_24, "停止全部请求", stop)
            .build()
        try {
            startForeground(8208, notification)
        } catch (error: RuntimeException) {
            HegimiBackground.failed(this, error)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }
}
