package io.github.androiddesktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

/** 底栏信息入口与附着卡片；状态来自 Android 系统，随视图挂载注册和释放。 */
internal class BottomBarInfo(
    context: Context,
    private val host: FrameLayout,
    private val direction: DesktopBarDirection,
    showClock: Boolean,
    showSystemInfo: Boolean,
    private val commandTray: ((TextView) -> View)? = null,
    private val batteryText: () -> String,
    private val barForAnchor: (View) -> View,
) : LinearLayout(context) {
    private var statusView: TextView? = null
    private var detailView: TextView? = null
    private var clockView: TextView? = null
    private var clockCardView: TextView? = null
    private var overlay: FrameLayout? = null
    private var receiverRegistered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_TIME_TICK, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> updateClock()
                else -> refreshStatus()
            }
        }
    }

    init {
        orientation = if (direction.vertical) VERTICAL else HORIZONTAL
        gravity = Gravity.CENTER
        if (showClock) {
            clockView = TextView(context).apply {
                text = DesktopClockFormat.time(context, System.currentTimeMillis())
                textSize = if (commandTray != null) 9f else 12f
                setTextColor(Material3Tokens.OnSurface)
                gravity = Gravity.CENTER
                contentDescription = context.getString(R.string.bottom_bar_clock_description)
                background = Material3Tokens.ripple(Material3Tokens.SurfaceContainerHighest, dp(10))
                setPadding(dp(6), 0, dp(6), 0)
                setOnClickListener { showCard(this, clock = true) }
                minimumWidth = dp(56)
                minimumHeight = dp(48)
            }.also(::addEntry)
        }
        if (showSystemInfo) {
            statusView = TextView(context).apply {
                textSize = 10f
                setTextColor(Material3Tokens.OnSurface)
                gravity = Gravity.CENTER
                maxLines = 2
                contentDescription = context.getString(R.string.bottom_bar_system_description)
                background = Material3Tokens.ripple(Material3Tokens.SurfaceContainerHighest, dp(10))
                setPadding(dp(5), 0, dp(5), 0)
                minimumWidth = dp(58)
                minimumHeight = dp(48)
                setOnClickListener { showCard(this, clock = false) }
            }.also(::addEntry)
        }
    }

    private fun addEntry(entry: TextView) {
        if (commandTray == null) {
            addView(entry, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        } else {
            addView(commandTray.invoke(entry))
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (clockView == null && statusView == null) return
        val filter = IntentFilter()
        if (clockView != null) {
            filter.addAction(Intent.ACTION_TIME_TICK)
            filter.addAction(Intent.ACTION_TIME_CHANGED)
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED)
            updateClock()
        }
        if (statusView != null) {
            filter.addAction(Intent.ACTION_BATTERY_CHANGED)
            @Suppress("DEPRECATION")
            filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            refreshStatus()
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        receiverRegistered = true
    }

    override fun onDetachedFromWindow() {
        dismiss()
        if (receiverRegistered) {
            context.unregisterReceiver(receiver)
            receiverRegistered = false
        }
        super.onDetachedFromWindow()
    }

    fun dismiss() {
        overlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        overlay = null
        detailView = null
        clockCardView = null
    }

    private fun updateClock() {
        val millis = System.currentTimeMillis()
        clockView?.text = DesktopClockFormat.time(context, millis)
        clockCardView?.text = "${DesktopClockFormat.date(context, millis)}  ${DesktopClockFormat.time(context, millis)}"
    }

    private fun refreshStatus() {
        val battery = batteryText()
        val network = networkText()
        statusView?.text = context.getString(R.string.bottom_bar_status_format, battery.removePrefix("电量 "), network)
        detailView?.text = context.getString(R.string.bottom_bar_status_format, battery, network)
    }

    private fun networkText(): String {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return context.getString(R.string.bottom_bar_network_disconnected)
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> context.getString(R.string.bottom_bar_network_wifi)
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> context.getString(R.string.bottom_bar_network_cellular)
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> context.getString(R.string.bottom_bar_network_ethernet)
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> context.getString(R.string.bottom_bar_network_vpn)
            else -> context.getString(R.string.bottom_bar_network_connected)
        }
    }

    private fun showCard(anchor: View, clock: Boolean) {
        if (overlay != null) {
            dismiss()
            return
        }
        val root = FrameLayout(context).apply {
            isClickable = true
            setOnClickListener { dismiss() }
            elevation = dp(24).toFloat()
        }
        val card = AttachedBarCard(context)
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(TextView(context).apply {
                text = context.getString(if (clock) R.string.bottom_bar_date_time else R.string.bottom_bar_system_info)
                textSize = 16f
                setTextColor(Material3Tokens.OnSurface)
            })
            if (clock) {
                val now = System.currentTimeMillis()
                clockCardView = TextView(context).apply {
                    text = "${DesktopClockFormat.date(context, now)}  ${DesktopClockFormat.time(context, now)}"
                    textSize = 14f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                }.also { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }) }
            } else {
                detailView = TextView(context).apply {
                    textSize = 14f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                }.also { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }) }
            }
            addView(MaterialButton(context).apply {
                text = context.getString(if (clock) R.string.bottom_bar_date_time_settings else R.string.bottom_bar_network_settings)
                setOnClickListener {
                    dismiss()
                    context.startActivity(Intent(if (clock) Settings.ACTION_DATE_SETTINGS else Settings.ACTION_WIFI_SETTINGS))
                }
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        val scroll = ScrollView(context).apply { addView(content) }
        card.addView(scroll, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        root.addView(card)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, oldR, oldB ->
            if ((r - l != oldR - ol || b - t != oldB - ot) && anchor.isAttachedToWindow) {
                card.attach(root, barForAnchor(anchor), anchor, direction, dp(250), dp(154))
            }
        }
        host.addView(root, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        overlay = root
        if (!clock) refreshStatus()
        root.post {
            if (overlay !== root || !anchor.isAttachedToWindow) return@post
            card.attach(root, barForAnchor(anchor), anchor, direction, dp(250), dp(154))
            if (!AppMotion.reducedMotion(context)) {
                card.alpha = 0f
                card.animate().alpha(1f).setDuration(150L).start()
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
