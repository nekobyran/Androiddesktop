package io.github.androiddesktop;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothStatusCodes;
import android.content.AttributionSource;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Authenticated CORE operation for a single device already bonded to this system. */
final class CoreBluetoothConnection {
    private static BluetoothAdapter processAdapter;
    private CoreBluetoothConnection() {}

    private static synchronized String prepareMainlineBluetooth() {
        if (processAdapter != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null;
        try {
            // ActivityThread.main initializes this per-process slot. The standalone CORE enters via app_process.
            final Class<?> initializer = Class.forName("android.bluetooth.BluetoothFrameworkInitializer");
            final Method getter = initializer.getMethod("getBluetoothServiceManager");
            if (getter.invoke(null) == null) {
                final Class<?> manager = Class.forName("android.os.BluetoothServiceManager");
                final Method setter = initializer.getMethod("setBluetoothServiceManager", manager);
                setter.invoke(null, manager.getConstructor().newInstance());
            }
            return null;
        } catch (ReflectiveOperationException | SecurityException failure) {
            final Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
            return "当前 CORE 无法初始化系统蓝牙客户端（" + cause.getClass().getSimpleName() + "）";
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private static synchronized BluetoothAdapter adapterFor(AttributionSource caller) throws ReflectiveOperationException {
        if (processAdapter == null) {
            // AOSP's adapter registers a Bluetooth manager callback. Share it for the CORE process lifetime.
            final Method factory = BluetoothAdapter.class.getMethod("createAdapter", AttributionSource.class);
            processAdapter = (BluetoothAdapter) factory.invoke(null, caller);
        }
        return processAdapter;
    }

    static String connect(Context context, String address) {
        if (!BluetoothAdapter.checkBluetoothAddress(address)) return error("蓝牙设备地址无效");
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return error("此系统未提供可归属到 CORE 的蓝牙连接接口");
        final int uid = Process.myUid();
        if (uid != Process.SHELL_UID && uid != Process.SYSTEM_UID) return error("当前 CORE 身份没有系统蓝牙连接权限");
        try {
            final AttributionSource caller = context.getAttributionSource();
            if (caller == null || caller.getUid() != uid || !context.getPackageName().equals(caller.getPackageName())
                    || context.getPackageManager().getPackageUid(context.getPackageName(), 0) != uid) {
                return error("系统无法确认当前 CORE 的蓝牙调用身份");
            }
            for (String permission : new String[] {
                    Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_PRIVILEGED,
                    Manifest.permission.MODIFY_PHONE_STATE }) {
                if (context.checkPermission(permission, Process.myPid(), uid) != PackageManager.PERMISSION_GRANTED) {
                    return error("当前 CORE 缺少 " + permission.substring(permission.lastIndexOf('.') + 1) + " 权限");
                }
            }
            // AOSP BluetoothAdapter.getDefaultAdapter() uses this factory. The bonded devices
            // returned by this adapter carry the CORE process's own AttributionSource.
            final String setupIssue = prepareMainlineBluetooth();
            final BluetoothAdapter adapter = adapterFor(caller);
            if (adapter == null) return error(setupIssue != null ? setupIssue : "当前 CORE 未取得系统蓝牙管理服务");
            if (!adapter.isEnabled()) return error("系统蓝牙适配器未报告已开启");
            final Method connect = BluetoothDevice.class.getMethod("connect");
            if (connect.getReturnType() != int.class) return error("此系统的蓝牙连接接口不兼容");
            for (BluetoothDevice device : adapter.getBondedDevices()) {
                if (address.equals(device.getAddress()) && device.getBondState() == BluetoothDevice.BOND_BONDED) {
                    // @SystemApi BluetoothDevice.connect() returns BluetoothStatusCodes, not a link state.
                    final int status = (Integer) connect.invoke(device);
                    switch (status) {
                        case BluetoothStatusCodes.SUCCESS: return "OK bluetooth-connect";
                        case BluetoothStatusCodes.ERROR_BLUETOOTH_NOT_ENABLED: return error("蓝牙尚未开启");
                        case BluetoothStatusCodes.ERROR_BLUETOOTH_NOT_ALLOWED: return error("系统策略不允许连接蓝牙");
                        case BluetoothStatusCodes.ERROR_DEVICE_NOT_BONDED: return error("设备已取消配对");
                        case BluetoothStatusCodes.ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION: return error("系统拒绝 CORE 的附近设备权限");
                        default: return error("系统未受理连接，蓝牙状态码 " + status);
                    }
                }
            }
            return error("设备不在当前系统的已配对列表中");
        } catch (InvocationTargetException e) {
            return e.getCause() instanceof SecurityException ? error("系统拒绝当前 CORE 的蓝牙连接权限")
                    : error("系统蓝牙接口调用失败");
        } catch (ReflectiveOperationException e) {
            return error("此系统未向当前 CORE 提供蓝牙连接接口");
        } catch (PackageManager.NameNotFoundException e) {
            return error("系统未找到当前 CORE 的归属包");
        } catch (SecurityException e) {
            return error("系统拒绝当前 CORE 访问已配对设备或连接接口");
        } catch (RuntimeException e) {
            return error("系统蓝牙服务不可用（" + e.getClass().getSimpleName() + "）");
        }
    }

    private static String error(String reason) {
        return "ERR bluetooth-connect " + reason;
    }
}
