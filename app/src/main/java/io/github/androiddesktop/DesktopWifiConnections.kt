package io.github.androiddesktop

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.net.wifi.SupplicantState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Locale
import java.util.UUID

internal data class DesktopNetworkDetails(
    val type: String,
    val interfaceName: String?,
    val addresses: List<String>,
    val gateways: List<String>,
    val dns: List<String>,
    val mac: String?,
    val security: String?,
    val frequencyMhz: Int?,
    val linkSpeedMbps: Int?,
)

/** The settings window owns the system approval result. Wi-Fi connectivity is read separately. */
internal class DesktopWifiConnections(
    private val context: Context,
    private val onChanged: () -> Unit,
    private val offerSystemSettings: (String) -> Unit,
) {
    enum class Security(val label: String, val needsPassword: Boolean = false) {
        Open("开放"), Owe("增强型开放"), Psk("WPA/WPA2", true), Sae("WPA3", true), System("系统认证")
    }

    val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val supportsSae by lazy { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && manager?.isWpa3SaeSupported == true }
    private val supportsOwe by lazy { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && manager?.isEnhancedOpenSupported == true }
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val resultKey = "desktop-wifi-" + UUID.randomUUID()
    private var approval: ActivityResultLauncher<Intent>? = null
    private var submittedSsid: String? = null
    private var observing = false
    private val networkHandler = Handler(Looper.getMainLooper())
    private var networkCallbackRegistered = false
    private var lastNetworkDetails: DesktopNetworkDetails? = null
    var notice: String? = null
        private set
    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (observing) {
                lastNetworkDetails = activeDetails()
                onChanged()
            }
        }
    }
    private val networkChanges = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = notifyDefaultNetworkChanged()
        override fun onLost(network: Network) = notifyDefaultNetworkChanged()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            notifyDefaultNetworkChanged()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            notifyDefaultNetworkChanged()
    }

    private fun notifyDefaultNetworkChanged() {
        networkHandler.post {
            if (!observing) return@post
            val details = activeDetails()
            if (details == lastNetworkDetails) return@post
            lastNetworkDetails = details
            onChanged()
        }
    }

    fun observe() {
        if (observing) return
        val filter = IntentFilter(WifiManager.NETWORK_STATE_CHANGED_ACTION).apply {
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, changes, filter, ContextCompat.RECEIVER_EXPORTED)
        observing = true
        lastNetworkDetails = activeDetails()
        try {
            connectivity.registerDefaultNetworkCallback(networkChanges)
            networkCallbackRegistered = true
        } catch (_: SecurityException) {
            networkCallbackRegistered = false
            android.util.Log.w("DesktopWifi", "系统拒绝监听默认网络变化，改用广播刷新")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && submittedSsid != null) approvalLauncher()
    }

    fun detach() {
        val wasObserving = observing
        observing = false
        networkHandler.removeCallbacksAndMessages(null)
        if (networkCallbackRegistered) {
            networkCallbackRegistered = false
            try {
                connectivity.unregisterNetworkCallback(networkChanges)
            } catch (_: SecurityException) {
                android.util.Log.w("DesktopWifi", "系统拒绝注销默认网络监听")
            }
        }
        if (wasObserving) context.unregisterReceiver(changes)
        lastNetworkDetails = null
        approval?.unregister()
        approval = null
    }

    fun activeDetails(): DesktopNetworkDetails? {
        return try {
            val network = connectivity.activeNetwork ?: return null
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
            val type = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "wired"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                else -> "other"
            }
            val link = connectivity.getLinkProperties(network)
            val wifi = if (type == "wifi") currentWifiInfo(capabilities) else null
            val interfaceName = link?.interfaceName?.takeIf { it.isNotBlank() }
            val rawMac = when (type) {
                "wifi" -> wifi?.macAddress
                "wired" -> interfaceMac(interfaceName)
                else -> null
            }
            DesktopNetworkDetails(
                type = type,
                interfaceName = interfaceName,
                addresses = cleanNetworkValues(link?.linkAddresses.orEmpty().map { it.address?.hostAddress }),
                gateways = cleanNetworkValues(
                    link?.routes.orEmpty()
                        .filter { it.isDefaultRoute }
                        .map { route -> route.gateway?.takeUnless { it.isAnyLocalAddress }?.hostAddress },
                ),
                dns = cleanNetworkValues(link?.dnsServers.orEmpty().map { it.hostAddress }),
                mac = maskedMac(rawMac),
                security = if (type == "wifi") wifiSecurity(wifi) else null,
                frequencyMhz = if (type == "wifi") wifi?.frequency?.takeIf { it > 0 } else null,
                linkSpeedMbps = if (type == "wifi") wifi?.linkSpeed?.takeIf { it > 0 } else null,
            )
        } catch (_: SecurityException) {
            null
        }
    }

    private fun cleanNetworkValues(values: Iterable<String?>): List<String> =
        values.mapNotNull { value -> value?.trim()?.takeIf { it.isNotEmpty() } }.distinct()

    @Suppress("DEPRECATION")
    private fun currentWifiInfo(capabilities: NetworkCapabilities): WifiInfo? {
        val direct = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                capabilities.transportInfo as? WifiInfo
            } catch (_: SecurityException) {
                null
            }
        } else null
        return direct ?: try {
            manager?.connectionInfo
        } catch (_: SecurityException) {
            null
        }
    }

    private fun wifiSecurity(info: WifiInfo?): String? {
        if (info == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val security = info.currentSecurityType
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && security == WifiInfo.SECURITY_TYPE_DPP) {
            return "dpp"
        }
        return when (security) {
            WifiInfo.SECURITY_TYPE_OPEN -> "open"
            WifiInfo.SECURITY_TYPE_WEP -> "wep"
            WifiInfo.SECURITY_TYPE_PSK -> "wpa/wpa2"
            WifiInfo.SECURITY_TYPE_EAP -> "wpa/wpa2-enterprise"
            WifiInfo.SECURITY_TYPE_SAE -> "wpa3"
            WifiInfo.SECURITY_TYPE_OWE -> "owe"
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE -> "wpa3-enterprise"
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "wpa3-enterprise-192"
            WifiInfo.SECURITY_TYPE_OSEN -> "osen"
            WifiInfo.SECURITY_TYPE_WAPI_PSK -> "wapi-psk"
            WifiInfo.SECURITY_TYPE_WAPI_CERT -> "wapi-cert"
            WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2 -> "passpoint-r1-r2"
            WifiInfo.SECURITY_TYPE_PASSPOINT_R3 -> "passpoint-r3"
            WifiInfo.SECURITY_TYPE_UNKNOWN -> null
            else -> null
        }
    }

    private fun interfaceMac(interfaceName: String?): String? {
        if (interfaceName == null) return null
        return try {
            NetworkInterface.getByName(interfaceName)?.hardwareAddress
                ?.takeIf { it.size == 6 }
                ?.joinToString(":") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
        } catch (_: SocketException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun maskedMac(value: String?): String? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = text.split(':', '-')
        if (parts.size != 6 || parts.any { it.length != 2 || it.toIntOrNull(16) == null }) return null
        val bytes = parts.map { it.toInt(16) }
        if (bytes.all { it == 0 } || bytes.all { it == 0xFF } ||
            bytes == listOf(0x02, 0, 0, 0, 0, 0) || (bytes[0] and 1) == 1) return null
        return bytes.take(3).joinToString(":") {
            it.toString(16).padStart(2, '0').uppercase()
        } + ":XX:XX:XX"
    }

    private fun quotedWifiValue(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    @Suppress("DEPRECATION")
    fun accountNetwork(): Pair<String, String> {
        val caps = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        return when {
            caps == null -> context.desktopText("网络") to context.desktopText("未连接")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> context.desktopText("以太网") to context.desktopText("有线连接")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN" to context.desktopText("虚拟专用网络")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> context.desktopText("移动网络") to context.desktopText("蜂窝数据")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                val info = if (Build.VERSION.SDK_INT >= 31) caps.transportInfo as? WifiInfo else null
                val name = networkName(info) ?: networkName(manager?.connectionInfo) ?: context.desktopText("无线局域网")
                val detail = if (Build.VERSION.SDK_INT >= 31 && info != null) {
                    when (info.currentSecurityType) {
                        WifiInfo.SECURITY_TYPE_OPEN -> context.desktopText("开放网络")
                        WifiInfo.SECURITY_TYPE_UNKNOWN -> context.desktopText("Wi-Fi 已连接")
                        else -> context.desktopText("加密网络")
                    }
                } else context.desktopText("Wi-Fi 已连接")
                name to detail
            }
            else -> context.desktopText("网络") to context.desktopText("已连接")
        }
    }

    private fun networkName(info: WifiInfo?) =
        info?.ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }

    @Suppress("DEPRECATION")
    fun currentNetwork(): String = try {
        val wifi = connectivity.allNetworks.asSequence().mapNotNull(connectivity::getNetworkCapabilities).firstOrNull {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
        val transport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) wifi?.transportInfo as? WifiInfo else null
        val link = try { manager?.connectionInfo } catch (_: SecurityException) { null }
        val ssid = networkName(transport) ?: networkName(link)
        if (wifi != null) ssid ?: context.desktopText("已连接，系统未提供网络名称") else when (link?.supplicantState) {
            SupplicantState.COMPLETED -> (ssid ?: "Wi-Fi") + context.desktopText(" 已关联，尚未确认网络可用")
            SupplicantState.ASSOCIATING, SupplicantState.ASSOCIATED, SupplicantState.AUTHENTICATING,
            SupplicantState.FOUR_WAY_HANDSHAKE, SupplicantState.GROUP_HANDSHAKE -> context.desktopText("正在连接")
            SupplicantState.INVALID, SupplicantState.UNINITIALIZED, null -> context.desktopText("系统暂未提供连接状态")
            else -> context.desktopText("未连接")
        }
    } catch (_: SecurityException) {
        context.desktopText("系统拒绝读取当前 Wi-Fi 连接状态")
    }

    fun security(scan: ScanResult): Security {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val types = try {
                scan.securityTypes
            } catch (_: NullPointerException) {
                // Some vendor results omit the field that Android's security-type parser reads.
                return Security.System
            }
            if (types.isEmpty()) return Security.System
            if (types.all { it == WifiInfo.SECURITY_TYPE_PSK || it == WifiInfo.SECURITY_TYPE_SAE }) {
                return when {
                    WifiInfo.SECURITY_TYPE_SAE in types && supportsSae -> Security.Sae
                    WifiInfo.SECURITY_TYPE_PSK in types -> Security.Psk
                    else -> Security.System
                }
            }
            if (types.all { it == WifiInfo.SECURITY_TYPE_OPEN || it == WifiInfo.SECURITY_TYPE_OWE }) {
                return when {
                    WifiInfo.SECURITY_TYPE_OWE in types && supportsOwe -> Security.Owe
                    WifiInfo.SECURITY_TYPE_OPEN in types -> Security.Open
                    else -> Security.System
                }
            }
            return Security.System
        }
        val caps = scan.capabilities.orEmpty().uppercase(Locale.ROOT)
        return when {
            caps.isBlank() || '?' in caps || listOf("EAP", "WEP", "WAPI", "DPP", "OSEN").any(caps::contains) -> Security.System
            "SAE" in caps && supportsSae -> Security.Sae
            "PSK" in caps -> Security.Psk
            "OWE" in caps && supportsOwe -> Security.Owe
            "OWE_TRANSITION" in caps -> Security.Open
            listOf("SAE", "OWE", "WPA", "RSN").any(caps::contains) -> Security.System
            else -> Security.Open
        }
    }

    @Suppress("DEPRECATION")
    fun connect(ssid: String, security: Security, password: String, hidden: Boolean = false) {
        val manager = manager ?: return report(context.desktopText("系统未提供 Wi-Fi 服务。"))
        if (security == Security.System) {
            systemSettings(context.desktopText("此网络的认证方式需要在系统 Wi-Fi 设置中配置。"))
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val builder = WifiNetworkSuggestion.Builder().setSsid(ssid).setIsHiddenSsid(hidden)
                when (security) {
                    Security.Sae -> builder.setWpa3Passphrase(password)
                    Security.Psk -> builder.setWpa2Passphrase(password)
                    Security.Owe -> builder.setIsEnhancedOpen(true)
                    else -> Unit
                }
                val suggestion = builder.build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    requestApproval(ssid, suggestion)
                } else {
                    val result = manager.addNetworkSuggestions(listOf(suggestion))
                    report(if (result == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) "已为 $ssid 提交网络建议，系统决定是否连接。"
                        else "系统未接受 $ssid 的网络建议（状态码 $result）。")
                }
            } else {
                val config = WifiConfiguration().apply {
                    SSID = quotedWifiValue(ssid)
                    hiddenSSID = hidden
                    if (security == Security.Psk) {
                        allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
                        preSharedKey = quotedWifiValue(password)
                    } else allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                }
                val id = manager.addNetwork(config)
                report(if (id >= 0 && manager.enableNetwork(id, true)) "已请求连接 $ssid。"
                    else "系统未接受 $ssid 的连接请求。")
            }
        } catch (_: IllegalArgumentException) {
            report(context.desktopText("系统不接受此网络名称、认证方式或密码格式。"))
        } catch (_: SecurityException) {
            systemSettings(context.desktopText("系统拒绝本应用发起这次 Wi-Fi 连接。"))
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun approvalLauncher(): ActivityResultLauncher<Intent>? {
        approval?.let { return it }
        val registry = (context as? ActivityResultRegistryOwner)?.activityResultRegistry ?: return null
        return registry.register(resultKey, ActivityResultContracts.StartActivityForResult()) { result ->
            val target = submittedSsid ?: return@register
            submittedSsid = null
            val message = when (result.resultCode) {
                Activity.RESULT_CANCELED -> "已取消保存 $target。"
                Activity.RESULT_OK -> when (result.data?.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST)?.singleOrNull()) {
                    Settings.ADD_WIFI_RESULT_SUCCESS -> "系统已保存 $target。"
                    Settings.ADD_WIFI_RESULT_ALREADY_EXISTS -> "系统已保存过 $target。"
                    Settings.ADD_WIFI_RESULT_ADD_OR_UPDATE_FAILED -> "系统未能保存 $target。"
                    else -> "系统未返回 $target 的保存结果。"
                }
                else -> "系统未返回 $target 的确认结果。"
            }
            report(message)
        }.also { approval = it }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun requestApproval(ssid: String, suggestion: WifiNetworkSuggestion) {
        val launcher = approvalLauncher()
        if (launcher == null) {
            systemSettings(context.desktopText("此窗口无法接收系统的 Wi-Fi 确认结果。"))
            return
        }
        submittedSsid?.let { report("请先完成 $it 的系统确认。"); return }
        val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
        val handler = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY)
            .firstOrNull { it.activityInfo.exported }?.activityInfo
        if (handler == null) {
            systemSettings(context.desktopText("此设备没有向应用提供可确认添加 Wi-Fi 网络的系统界面。"))
            return
        }
        intent.component = ComponentName(handler.packageName, handler.name)
        submittedSsid = ssid
        report("等待系统确认 $ssid。")
        try {
            // AOSP Settings AddAppNetworksFragment requests connection after saving a single network.
            launcher.launch(intent.putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(suggestion)))
        } catch (_: ActivityNotFoundException) {
            submittedSsid = null
            systemSettings(context.desktopText("此设备没有用于确认添加 Wi-Fi 网络的系统界面。"))
        } catch (_: SecurityException) {
            submittedSsid = null
            systemSettings(context.desktopText("系统拒绝打开 Wi-Fi 网络确认界面。"))
        }
    }

    private fun report(message: String) {
        notice = message
        onChanged()
    }

    private fun systemSettings(reason: String) {
        report(reason)
        offerSystemSettings(reason)
    }
}
