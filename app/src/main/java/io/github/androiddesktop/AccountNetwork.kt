package io.github.androiddesktop

import android.content.Context
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.DrawableRes

internal data class AccountNetwork(
    @DrawableRes val icon: Int,
    val title: String,
    val detail: String = "",
) {
    companion object {
        // NetworkService.qml uses strict greater-than thresholds, including at exactly 83%.
        fun strengthIcon(percent: Int) = when {
            percent > 83 -> R.drawable.ic_signal_wifi_4_bar_24
            percent > 67 -> R.drawable.ic_network_wifi_24
            percent > 50 -> R.drawable.ic_network_wifi_3_bar_24
            percent > 33 -> R.drawable.ic_network_wifi_2_bar_24
            percent > 17 -> R.drawable.ic_network_wifi_1_bar_24
            else -> R.drawable.ic_signal_wifi_0_bar_24
        }

        fun idle(context: Context, enabled: Boolean, state: SupplicantState?, ssid: String?): AccountNetwork {
            if (!enabled) return AccountNetwork(R.drawable.ic_signal_wifi_off_24, context.desktopText("未连接"))
            return when (state) {
                SupplicantState.ASSOCIATING, SupplicantState.ASSOCIATED, SupplicantState.AUTHENTICATING,
                SupplicantState.FOUR_WAY_HANDSHAKE, SupplicantState.GROUP_HANDSHAKE -> {
                    val connecting = context.desktopText("正在连接")
                    AccountNetwork(R.drawable.ic_signal_wifi_statusbar_not_connected_24,
                        ssid ?: connecting, if (ssid == null) "" else connecting)
                }
                else -> AccountNetwork(R.drawable.ic_wifi_find_24, context.desktopText("未连接"))
            }
        }

        @Suppress("DEPRECATION")
        fun connected(context: Context, caps: NetworkCapabilities, info: WifiInfo?, ssid: String?): AccountNetwork {
            fun label(text: String) = context.desktopText(text)
            val issue = when {
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> label("需要登录网络")
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> label("无法确认互联网连接")
                else -> null
            }
            return when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ->
                    AccountNetwork(R.drawable.ic_vpn_lock_24, "VPN", issue ?: label("虚拟专用网络"))
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    AccountNetwork(R.drawable.ic_lan_24, label("以太网"), issue ?: label("已连接，有线网络"))
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                    val name = ssid ?: label("无线局域网")
                    if (issue != null) return AccountNetwork(R.drawable.ic_signal_wifi_bad_24, name, issue)
                    val strength = info?.rssi?.let { WifiManager.calculateSignalLevel(it, 101) } ?: 0
                    val security = if (Build.VERSION.SDK_INT >= 31) info?.currentSecurityType else null
                    val detail = when (security) {
                        null, WifiInfo.SECURITY_TYPE_UNKNOWN -> label("Wi-Fi 已连接")
                        WifiInfo.SECURITY_TYPE_OPEN -> label("已连接，开放网络")
                        else -> label("已连接，加密网络")
                    }
                    AccountNetwork(strengthIcon(strength), name, detail)
                }
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    AccountNetwork(R.drawable.ic_signal_cellular_alt_24, label("移动网络"), issue ?: label("蜂窝数据"))
                else -> AccountNetwork(R.drawable.ic_public_24, label("网络"), issue ?: label("已连接"))
            }
        }
    }
}
