package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton

internal class SoftwareUpdateView(context: Context) : LinearLayout(context) {
    private val hostContext = context.applicationContext
    private val updater = ApkUpdater(hostContext)
    private val apkStateView = TextView(context)
    private val apkButton = actionButton("一键更新 APK") { updateApp() }
    private val autoResultView = TextView(context)
    private var observedChannelRevision = channelRevision()
    private lateinit var channelButton: MaterialButton

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(20))
        setPadding(dp(16), dp(12), dp(16), dp(14))
        addSoftwareDetails()
    }

    private fun addSoftwareDetails() {
        addView(android.widget.ImageView(context).apply {
            setImageDrawable(context.packageManager.getApplicationIcon(context.applicationInfo))
            contentDescription = "Androiddesktop 软件图标"
        }, LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(TextView(context).apply {
            text = "Androiddesktop"
            gravity = Gravity.CENTER
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            setPadding(0, dp(8), 0, dp(4))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        addDetailText("APK 版本号", installed.versionName.orEmpty())

        apkStateView.apply {
            text = "通过已配对的本机无线调试直接安装。更新时应用会退出，数据保留。"
            textSize = 12f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(4), 0, dp(10))
        }
        addView(apkStateView)
        addView(apkButton, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)).apply {
            bottomMargin = dp(10)
        })
        channelButton = actionButton("", secondary = true) {}
        updateChannelLabel()
        channelButton.setOnClickListener {
            val selected = if (SoftwareUpdateSchedule.isTestChannel(hostContext)) 1 else 0
            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle("更新通道")
                .setSingleChoiceItems(arrayOf("稳定", "测试（含 alpha、beta）"), selected) { dialog, which ->
                    val prefs = SoftwareUpdateSchedule.preferences(hostContext)
                    val testChannel = which == 1
                    if (SoftwareUpdateSchedule.isTestChannel(hostContext) != testChannel) {
                        prefs.edit()
                            .putBoolean(SoftwareUpdateSchedule.KEY_TEST, testChannel)
                            .putLong(SoftwareUpdateSchedule.KEY_CHANNEL_REVISION, channelRevision() + 1)
                            .putLong(SoftwareUpdateSchedule.KEY_CHECKED_AT, 0L)
                            .apply()
                        (hostContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                            .cancel(SoftwareUpdateSchedule.UPDATE_NOTIFICATION_ID)
                        syncApkChannel()
                    }
                    updateChannelLabel()
                    dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        addView(channelButton)

        val prefs = SoftwareUpdateSchedule.preferences(hostContext)
        val autoSwitch = com.google.android.material.materialswitch.MaterialSwitch(context).apply {
            text = "自动检查更新"
            setTextColor(Material3Tokens.OnSurface)
            isChecked = prefs.getBoolean(SoftwareUpdateSchedule.KEY_ENABLED, false)
        }
        addView(autoSwitch)
        val intervalButton = actionButton("", secondary = true) {}
        fun updateIntervalLabel() {
            val interval = prefs.getLong(SoftwareUpdateSchedule.KEY_INTERVAL, SoftwareUpdateSchedule.DEFAULT_INTERVAL)
            val index = SoftwareUpdateSchedule.INTERVALS.indexOf(interval).coerceAtLeast(0)
            intervalButton.text = "检查周期：" + SoftwareUpdateSchedule.INTERVAL_LABELS[index]
        }
        updateIntervalLabel()
        intervalButton.setOnClickListener {
            val current = SoftwareUpdateSchedule.INTERVALS.indexOf(
                prefs.getLong(SoftwareUpdateSchedule.KEY_INTERVAL, SoftwareUpdateSchedule.DEFAULT_INTERVAL),
            ).coerceAtLeast(0)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle("检查周期")
                .setSingleChoiceItems(SoftwareUpdateSchedule.INTERVAL_LABELS, current) { dialog, which ->
                    runCatching {
                        SoftwareUpdateSchedule.configure(hostContext, autoSwitch.isChecked, SoftwareUpdateSchedule.INTERVALS[which])
                    }.onSuccess { updateIntervalLabel() }
                        .onFailure { onMessage("无法设置自动检查：${it.message}") }
                    dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        addView(intervalButton)
        autoSwitch.setOnCheckedChangeListener { _, enabled ->
            val interval = prefs.getLong(SoftwareUpdateSchedule.KEY_INTERVAL, SoftwareUpdateSchedule.DEFAULT_INTERVAL)
            runCatching { SoftwareUpdateSchedule.configure(hostContext, enabled, interval) }
                .onFailure {
                    onMessage("无法设置自动检查：${it.message}")
                    if (autoSwitch.isChecked) autoSwitch.isChecked = false
                }
        }
        autoResultView.apply {
            textSize = 11f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(4), 0, dp(8))
        }
        addView(autoResultView)
        refreshAutoResult()

        addView(actionButton("GitHub 仓库", secondary = true) {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/nekobyran/Androiddesktop"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { hostContext.startActivity(intent) }
                .onFailure { onMessage("无法打开仓库：${it.message}") }
        })
        addDetailText("作者", "nekobyran")
        addDetailText("赞助码", "感谢支持")
        addView(android.widget.ImageView(context).apply {
            setImageResource(R.drawable.sponsor)
            contentDescription = "作者赞助二维码"
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }, LayoutParams(dp(200), dp(200)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        })
    }

    private fun onMessage(message: String) {
        DesktopFeedback.show(this, message)
    }

    private fun addDetailText(title: String, value: String) {
        addView(TextView(context).apply {
            text = "$title：$value"
            textSize = 13f
            setTextColor(Material3Tokens.OnSurface)
            setPadding(0, dp(8), 0, dp(4))
        })
    }

    private fun refreshAutoResult() {
        val prefs = SoftwareUpdateSchedule.preferences(hostContext)
        val checked = prefs.getLong(SoftwareUpdateSchedule.KEY_CHECKED_AT, 0L)
        autoResultView.text = if (checked == 0L) "尚无自动检查记录" else {
            val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(checked))
            "上次自动检查：$date\n安装包：${prefs.getString(SoftwareUpdateSchedule.KEY_APK_STATUS, "")}"
        }
    }

    private val scheduleListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            SoftwareUpdateSchedule.KEY_CHECKED_AT -> post { if (isAttachedToWindow) refreshAutoResult() }
            SoftwareUpdateSchedule.KEY_CHANNEL_REVISION -> post { if (isAttachedToWindow) syncApkChannel() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        SoftwareUpdateSchedule.preferences(hostContext).registerOnSharedPreferenceChangeListener(scheduleListener)
        syncApkChannel()
        refreshAutoResult()
    }

    override fun onDetachedFromWindow() {
        SoftwareUpdateSchedule.preferences(hostContext).unregisterOnSharedPreferenceChangeListener(scheduleListener)
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------- 安装包更新

    private fun updateChannelLabel() {
        channelButton.text = if (SoftwareUpdateSchedule.isTestChannel(hostContext)) "更新通道：测试（含 alpha）" else "更新通道：稳定"
    }

    private fun channelRevision(): Long =
        SoftwareUpdateSchedule.preferences(hostContext).getLong(SoftwareUpdateSchedule.KEY_CHANNEL_REVISION, 0L)

    private fun syncApkChannel() {
        val revision = channelRevision()
        if (revision == observedChannelRevision) return
        observedChannelRevision = revision
        updateChannelLabel()
        apkStateView.text = "已切换更新通道"
    }

    private fun updateApp() {
        val revision = channelRevision()
        apkButton.isEnabled = false
        channelButton.isEnabled = false
        apkStateView.text = "正在检查安装包更新…"
        Thread {
            val message = runCatching {
                updater.update(revision) { status -> post { apkStateView.text = status } }
            }.getOrElse { "更新失败，${it.message ?: it.javaClass.simpleName}" }
            post {
                apkButton.isEnabled = true
                channelButton.isEnabled = true
                apkStateView.text = message
            }
        }.apply { name = "Androiddesktop-apk-update" }.start()
    }

    private fun actionButton(text: String, secondary: Boolean = false, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            this.text = text
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(42)
            cornerRadius = dp(14)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(14), 0, dp(14), 0)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (secondary) ColorUtils.setAlphaComponent(Material3Tokens.SecondaryContainer, 220)
                else Material3Tokens.PrimaryContainer,
            )
            setTextColor(if (secondary) Material3Tokens.OnSurface else Material3Tokens.OnPrimaryContainer)
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
