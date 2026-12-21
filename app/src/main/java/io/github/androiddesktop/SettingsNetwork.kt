package io.github.androiddesktop

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopWifiConnections.Security
import kotlin.math.roundToInt

internal fun networkFields(network: DesktopNetworkDetails?): List<Pair<String, String>> = buildList {
    fun values(items: List<String>) = items.joinToString(", ").ifEmpty { "—" }
    add("接口" to (network?.interfaceName ?: "—"))
    add("IP 地址" to values(network?.addresses.orEmpty()))
    add("网关" to values(network?.gateways.orEmpty()))
    add("DNS" to values(network?.dns.orEmpty()))
    add("MAC" to (network?.mac ?: "—"))
    if (network?.type == "wifi") {
        val security = when (network.security) {
            null -> "未知"
            "open" -> "开放"
            "owe" -> "增强型开放"
            else -> network.security.uppercase()
        }
        add("安全类型" to security)
        add("频率" to (network.frequencyMhz?.let { "$it MHz" } ?: "—"))
    }
    if (network?.type == "wired") {
        add("链路速度" to (network.linkSpeedMbps?.let { "$it Mbps" } ?: "—"))
    }
}

internal fun openWifiSettings(context: Context, panel: Boolean = false, allNetworks: Boolean = false) {
    val action = when {
        allNetworks -> Settings.ACTION_WIRELESS_SETTINGS
        panel && Build.VERSION.SDK_INT >= 29 -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
        else -> Settings.ACTION_WIFI_SETTINGS
    }
    for (candidate in listOf(action, Settings.ACTION_WIFI_SETTINGS).distinct()) {
        try {
            context.startActivity(Intent(candidate))
            return
        } catch (_: ActivityNotFoundException) {
            continue
        }
    }
    Toast.makeText(context, context.desktopText("设备未提供网络设置入口"), Toast.LENGTH_SHORT).show()
}

private fun Context.px(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

// NetworkPage.qml at 31d080c. Two 12 dp paddings, 14 + 11 dp labels and a 4 dp gap.
@Suppress("DEPRECATION")
internal fun nearbyWifiList(
    context: Context,
    manager: WifiManager,
    connections: DesktopWifiConnections,
    surfaces: () -> PanelAppearance,
): View {
    val networks = try {
        manager.scanResults.filter { it.SSID.isNotBlank() }
            .sortedByDescending { it.level }.map { it to connections.security(it) }
            .distinctBy { it.first.SSID to it.second }
    } catch (_: SecurityException) {
        null
    }
    val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val rowHeight = context.px(53)
    val spacing = context.px(2)
    val viewport = rowHeight * 5 + spacing * 4
    if (networks.isNullOrEmpty()) {
        list.addView(TextView(context).apply {
            text = if (networks == null) context.desktopText("无法读取扫描结果，请检查位置权限和位置服务") else context.desktopText("未找到附近网络")
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Material3Tokens.OnSurfaceVariant)
        }, LayoutParams(-1, viewport))
    }
    networks?.forEachIndexed { index, (scan, security) ->
        val ssid = scan.SSID
        val strength = WifiManager.calculateSignalLevel(scan.level, 101)
        val row = PreferenceRow(context, surfaces, Material3Tokens.OnSurface).apply {
            first = index == 0
            minimumHeight = rowHeight
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.px(20), 0, context.px(20), 0)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_wifi_24)
                imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            }, LayoutParams(context.px(24), context.px(24)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = ssid
                    textSize = 14f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setTextColor(Material3Tokens.OnSurface)
                })
                addView(TextView(context).apply {
                    text = "信号 $strength% · ${security.label}"
                    textSize = 11f
                    includeFontPadding = false
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                }, LayoutParams(-1, -2).apply { topMargin = context.px(4) })
            }, LayoutParams(0, -2, 1f).apply { marginStart = context.px(12) })
            if (security.needsPassword || security == Security.System) {
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_lock_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                }, LayoutParams(context.px(18), context.px(18)))
            }
            isFocusable = true
            setOnClickListener {
                if (security == Security.System) connections.connect(ssid, security, "")
                else showNetworkEditor(context, connections, ssid, security)
            }
        }
        list.addView(row, LayoutParams(-1, rowHeight))
        row.setLast(index == networks.lastIndex)
    }
    return object : ScrollView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1))) {
                parent.requestDisallowInterceptTouchEvent(true)
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        layoutParams = LayoutParams(-1, viewport)
        addView(list)
    }
}

internal fun showNetworkEditor(
    context: Context,
    connections: DesktopWifiConnections,
    ssid: String? = null,
    initial: Security = Security.Psk,
) {
    val form = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.px(24), context.px(8), context.px(24), context.px(8))
    }
    fun field(title: String, password: Boolean = false) = TextInputLayout(context).apply {
        hint = title
        addView(TextInputEditText(context).apply {
            isSaveEnabled = false
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }, LayoutParams(-1, -2))
        if (password) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        form.addView(this, LayoutParams(-1, -2).apply { topMargin = context.px(8) })
    }
    val name = if (ssid == null) field("SSID") else null
    val hidden = SettingsSwitch(context)
    var security = initial
    val types = listOf(Security.Psk, Security.Open)
    fun title(type: Security) = if (type == Security.Psk) context.desktopText("WPA/WPA2 个人") else context.desktopText("无 / 开放")
    val selector = DesktopDropdownField(context)
    if (ssid == null) {
        form.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = context.desktopText("隐藏网络")
                textSize = 14f
                setTextColor(Material3Tokens.OnSurface)
            }, LayoutParams(0, -2, 1f))
            hidden.contentDescription = context.desktopText("隐藏网络")
            addView(hidden, LayoutParams(context.px(39), context.px(24)))
            setOnClickListener { hidden.performClick() }
        }, LayoutParams(-1, context.px(56)))
        selector.setHint(context.desktopText("安全类型"))
        selector.setValue(title(security))
        selector.setOnClickListener { DesktopDropdown.show(selector, types, security, ::title) }
        form.addView(selector, LayoutParams(-1, context.px(48)))
    }
    val password = field(context.desktopText("密码"), true)
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(if (ssid == null) context.desktopText("添加网络") else "连接 $ssid")
        .setView(ScrollView(context).apply { addView(form) })
        .setNegativeButton(context.desktopText("取消"), null)
        .setPositiveButton(if (ssid == null) context.desktopText("连接并添加") else context.desktopText("连接")) { _, _ ->
            connections.connect(ssid ?: name?.editText?.text.toString(), security,
                if (security.needsPassword) password.editText?.text.toString() else "", hidden.isChecked)
        }.create()
    fun validate() {
        val bytes = (ssid ?: name?.editText?.text.toString()).toByteArray(Charsets.UTF_8).size
        name?.error = if (bytes > 32) context.desktopText("网络名称最多 32 个 UTF-8 字节") else null
        val length = password.editText?.length() ?: 0
        val valid = !security.needsPassword || length in 8..63
        password.visibility = if (security.needsPassword) View.VISIBLE else View.GONE
        password.error = if (!valid && length > 0) context.desktopText("请输入 8 至 63 个字符的密码") else null
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.isEnabled = bytes in 1..32 && valid
    }
    selector.onItemSelected = { index ->
        security = types[index]
        selector.setValue(title(security))
        validate()
    }
    name?.editText?.doAfterTextChanged { validate() }
    password.editText?.doAfterTextChanged { validate() }
    dialog.setOnShowListener { validate() }
    dialog.show()
}
