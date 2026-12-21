package io.github.androiddesktop

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.view.View

internal enum class PairedAction(val label: String, val pending: String, val accepted: String) {
    Connect("连接", "正在连接", "连接请求已提交"),
    Disconnect("断开", "正在断开", "断开请求已提交"),
    Forget("取消配对", "正在取消配对", "取消配对请求已提交"),
}

internal class PairedBluetooth(
    private val owner: View,
    private val refresh: () -> Unit,
    private val failed: (String, String) -> Unit,
) {
    private val context: Context get() = owner.context
    private val links = mutableSetOf<String>()
    private val feedback = mutableMapOf<String, String>()
    val systemFeedback = mutableMapOf<String, String>()
    private var generation = 0
    private var queried = false
    private var pendingAddress: String? = null
    val busy get() = pendingAddress != null

    fun clear() {
        generation++
        queried = false
        links.clear()
        feedback.clear()
        systemFeedback.clear()
        pendingAddress = null
    }

    fun readInitialLinks() {
        if (queried || !owner.isAttachedToWindow) return
        queried = true
        val request = generation
        val app = context.applicationContext
        CoreIoDispatcher.execute {
            val connected = try {
                PrivilegedCoreClient(app).connectedBondedBluetooth()
            } catch (failure: java.io.IOException) {
                android.util.Log.w("PairedBluetooth", "无法读取蓝牙连接状态", failure)
                null
            } ?: return@execute
            owner.post {
                if (request != generation || !owner.isAttachedToWindow) return@post
                if (links != connected) {
                    links.clear()
                    links.addAll(connected)
                    refresh()
                }
            }
        }
    }

    fun action(address: String) = if (address in links) PairedAction.Disconnect else PairedAction.Connect

    fun status(address: String): String = feedback[address]
        ?: context.desktopText(if (address in links) "已连接" else "已配对")

    fun observe(address: String, intent: Intent) {
        val state = when (intent.action) {
            BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                if (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_NONE) {
                    links.remove(address)
                    feedback.remove(address)
                    systemFeedback.remove(address)
                }
                queried = false
                generation++
                return
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> BluetoothProfile.STATE_CONNECTED
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> BluetoothProfile.STATE_DISCONNECTED
            BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED -> intent.getIntExtra(BluetoothAdapter.EXTRA_CONNECTION_STATE, -1)
            else -> intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
        }
        val profile = when (intent.action) {
            android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> "媒体音频"
            android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> "通话音频"
            else -> "蓝牙配置"
        }
        val status = when (state) {
            BluetoothProfile.STATE_CONNECTED -> "已连接"
            BluetoothProfile.STATE_DISCONNECTED -> "已断开"
            BluetoothProfile.STATE_CONNECTING -> "正在连接"
            BluetoothProfile.STATE_DISCONNECTING -> "正在断开"
            else -> return
        }
        systemFeedback[address] = context.desktopText(profile) + " · " + context.desktopText(status)
        when (state) {
            BluetoothProfile.STATE_CONNECTED -> {
                links.add(address)
                feedback.remove(address)
            }
            BluetoothProfile.STATE_DISCONNECTED -> {
                // A single audio profile can disconnect while another profile is still active.
                if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED ||
                    intent.action == BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED) {
                    links.remove(address)
                    feedback.remove(address)
                } else {
                    feedback.remove(address)
                    queried = false
                }
            }
            BluetoothProfile.STATE_CONNECTING -> feedback[address] = context.desktopText("正在连接")
            BluetoothProfile.STATE_DISCONNECTING -> feedback[address] = context.desktopText("正在断开")
            else -> return
        }
        generation++
    }

    fun submit(name: String, address: String, operation: PairedAction) {
        if (busy) return
        systemFeedback.remove(address)
        val app = context.applicationContext
        pendingAddress = address
        val pending = context.desktopText(operation.pending)
        feedback[address] = pending
        refresh()
        CoreIoDispatcher.execute {
            val result = try {
                val client = PrivilegedCoreClient(app)
                when (operation) {
                    PairedAction.Connect -> client.connectBondedBluetooth(address)
                    PairedAction.Disconnect -> client.disconnectBondedBluetooth(address)
                    PairedAction.Forget -> client.forgetBondedBluetooth(address)
                }
            } catch (error: Exception) {
                PrivilegedCoreClient.Result(false,
                    context.desktopText("无法访问已授权的 CORE（%s）").format(error.javaClass.simpleName))
            }
            owner.post {
                if (pendingAddress != address) return@post
                pendingAddress = null
                if (feedback[address] == pending) {
                    if (result.success) feedback[address] = context.desktopText(operation.accepted)
                    else feedback.remove(address)
                }
                if (owner.isAttachedToWindow) {
                    refresh()
                    if (!result.success) failed(context.desktopText(operation.label) + " · " + name, result.response)
                }
            }
        }
    }
}
