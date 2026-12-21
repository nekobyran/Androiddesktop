package io.github.androiddesktop

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** A settings window may stop only a discovery it successfully requested. */
internal class SettingsDiscovery(private val context: Context) {
    private val nearby = linkedMapOf<String, BluetoothDevice>()
    val devices get() = nearby.values
    private var owned: BluetoothAdapter? = null
    private var bonding: String? = null
    var message = context.desktopText("点按搜索以查找附近的蓝牙设备")
        private set
    val scanning get() = owned != null

    fun permissions() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun permitted() = permissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun start(adapter: BluetoothAdapter) {
        if (scanning) return
        message = try {
            when {
                adapter.isDiscovering -> context.desktopText("其他应用正在搜索，请稍后重试")
                !adapter.startDiscovery() -> context.desktopText("搜索未启动，请检查蓝牙状态")
                else -> {
                    nearby.clear()
                    owned = adapter
                    context.desktopText("正在搜索附近设备")
                }
            }
        } catch (_: SecurityException) {
            context.desktopText("系统拒绝了蓝牙搜索，请检查附近设备权限")
        }
    }

    fun found(device: BluetoothDevice): Boolean {
        if (!scanning || !permitted()) return false
        return try {
            if (device.bondState == BluetoothDevice.BOND_BONDED) false
            else nearby.put(device.address, device) == null
        } catch (_: SecurityException) {
            message = context.desktopText("读取设备信息需要附近设备权限")
            true
        }
    }

    fun finished() {
        if (!scanning) return
        owned = null
        message = if (nearby.isEmpty()) context.desktopText("未找到附近设备") else "搜索完成，找到 ${nearby.size} 台设备"
    }

    fun stop() {
        val adapter = owned ?: return
        owned = null
        message = try {
            if (!adapter.isDiscovering || adapter.cancelDiscovery()) context.desktopText("已停止搜索")
            else context.desktopText("未能停止搜索，请检查系统蓝牙状态")
        } catch (_: SecurityException) {
            context.desktopText("停止搜索需要附近设备权限")
        }
    }

    fun beginPairing(device: BluetoothDevice) {
        stop()
        message = try {
            if (device.createBond()) {
                bonding = device.address
                context.desktopText("正在配对，请确认系统提示")
            } else context.desktopText("无法发起配对，请使用系统蓝牙设置")
        } catch (_: SecurityException) {
            context.desktopText("配对需要附近设备权限")
        }
    }

    fun bondChanged(device: BluetoothDevice, state: Int) {
        if (state == BluetoothDevice.BOND_BONDED) nearby.remove(device.address)
        if (device.address != bonding) return
        message = when (state) {
            BluetoothDevice.BOND_BONDED -> context.desktopText("配对成功，设备已加入已配对列表")
            BluetoothDevice.BOND_NONE -> context.desktopText("未完成配对，可重新选择设备")
            else -> return
        }
        bonding = null
    }

    fun leave() {
        stop()
        nearby.clear()
        bonding = null
        message = context.desktopText("点按搜索以查找附近的蓝牙设备")
    }
}
