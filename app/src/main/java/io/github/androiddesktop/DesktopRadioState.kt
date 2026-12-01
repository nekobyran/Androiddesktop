package io.github.androiddesktop

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat

internal enum class DesktopRadioState(val label: String, val checked: Boolean? = null) {
    On("已开启", true),
    Off("已关闭", false),
    TurningOn("正在开启"),
    TurningOff("正在关闭"),
    NearbyPermission("需要附近设备权限"),
    NoBluetooth("设备不支持蓝牙"),
    Unknown("状态未知");

    companion object {
        fun bluetooth(context: Context): DesktopRadioState {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) return NearbyPermission
            return try {
                val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return NoBluetooth
                when (adapter.state) {
                    BluetoothAdapter.STATE_ON -> On
                    BluetoothAdapter.STATE_OFF -> Off
                    BluetoothAdapter.STATE_TURNING_ON -> TurningOn
                    BluetoothAdapter.STATE_TURNING_OFF -> TurningOff
                    else -> Unknown
                }
            } catch (_: SecurityException) {
                NearbyPermission
            }
        }

        fun wifi(manager: WifiManager): DesktopRadioState = when (manager.wifiState) {
            WifiManager.WIFI_STATE_ENABLED -> On
            WifiManager.WIFI_STATE_DISABLED -> Off
            WifiManager.WIFI_STATE_ENABLING -> TurningOn
            WifiManager.WIFI_STATE_DISABLING -> TurningOff
            else -> Unknown
        }
    }
}
