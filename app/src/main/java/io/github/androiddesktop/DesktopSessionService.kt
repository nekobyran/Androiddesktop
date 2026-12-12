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
import android.view.View
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch

/** 只维持用户开启的本次桌面会话。窗口观察、截图和输入仍由原有窗口接口按需处理。 */
internal class DesktopSessionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != START || !requested) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "后台桌面会话", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, DesktopSessionService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_desktop_24)
            .setContentTitle("后台桌面会话正在运行")
            .setContentText("已打开的桌面窗口可按需读取和操作")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "结束会话", stop)
            .build()
        try {
            startForeground(NOTIFICATION_ID, notification)
        } catch (error: RuntimeException) {
            reportFailure(this, error)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        requested = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "desktop_session"
        private const val NOTIFICATION_ID = 8207
        private const val START = "io.github.androiddesktop.SESSION_START"
        private const val STOP = "io.github.androiddesktop.SESSION_STOP"
        private val switches = mutableSetOf<MaterialSwitch>()
        var requested = false
            private set(value) {
                field = value
                switches.forEach { it.isChecked = value }
            }

        fun bind(toggle: MaterialSwitch) {
            toggle.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    switches.add(toggle)
                    toggle.isChecked = requested
                }

                override fun onViewDetachedFromWindow(view: View) {
                    switches.remove(toggle)
                }
            })
            toggle.setOnCheckedChangeListener { _, enabled ->
                if (requested == enabled) return@setOnCheckedChangeListener
                val context = toggle.context
                if (!enabled) {
                    stop(context)
                    return@setOnCheckedChangeListener
                }
                if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                    Toast.makeText(context, "请先允许通知，以便随时结束后台桌面会话", Toast.LENGTH_LONG).show()
                    toggle.isChecked = false
                    return@setOnCheckedChangeListener
                }
                requested = true
                try {
                    ContextCompat.startForegroundService(
                        context, Intent(context, DesktopSessionService::class.java).setAction(START),
                    )
                } catch (error: RuntimeException) {
                    reportFailure(context, error)
                }
            }
        }

        fun stop(context: Context) {
            if (!requested) return
            requested = false
            context.stopService(Intent(context, DesktopSessionService::class.java))
        }

        private fun reportFailure(context: Context, error: RuntimeException) {
            requested = false
            Log.e("DesktopSession", "无法保持后台桌面会话", error)
            Toast.makeText(context, "系统未允许启动后台桌面会话", Toast.LENGTH_LONG).show()
        }
    }
}
