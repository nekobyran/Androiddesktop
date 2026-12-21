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
import java.util.Set;
import java.util.TreeSet;

/** Authenticated CORE operation for a single device already bonded to this system. */
final class CoreBluetoothConnection {
    private static final String OP_CONNECT = "bluetooth-connect";
    private static final String OP_DISCONNECT = "bluetooth-disconnect";
    private static final String OP_FORGET = "bluetooth-forget";
    private static final String OP_CONNECTED = "bluetooth-connected";
    private static final String[] CONNECT_PERMISSIONS = {
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_PRIVILEGED,
            Manifest.permission.MODIFY_PHONE_STATE,
    };
    private static final String[] DISCONNECT_PERMISSIONS = {
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_PRIVILEGED,
    };
    private static final String[] BOND_PERMISSIONS = {
            Manifest.permission.BLUETOOTH_CONNECT,
    };

    private static BluetoothAdapter processAdapter;
    private CoreBluetoothConnection() {}

    private static final class Prepared {
        final BluetoothAdapter adapter;
        final String error;

        private Prepared(BluetoothAdapter adapter, String error) {
            this.adapter = adapter;
            this.error = error;
        }
    }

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

    private static boolean validAddress(String address) {
        return address != null && BluetoothAdapter.checkBluetoothAddress(address);
    }

    private static Prepared prepare(
            Context context,
            String operation,
            String[] permissions,
            String unsupportedMessage,
            String reflectionMessage
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return failure(operation, unsupportedMessage);
        final int uid = Process.myUid();
        if (uid != Process.SHELL_UID && uid != Process.SYSTEM_UID) {
            return failure(operation, "当前 CORE 身份没有系统蓝牙连接权限");
        }
        try {
            final AttributionSource caller = context.getAttributionSource();
            if (caller == null || caller.getUid() != uid || !context.getPackageName().equals(caller.getPackageName())
                    || context.getPackageManager().getPackageUid(context.getPackageName(), 0) != uid) {
                return failure(operation, "系统无法确认当前 CORE 的蓝牙调用身份");
            }
            for (String permission : permissions) {
                if (context.checkPermission(permission, Process.myPid(), uid) != PackageManager.PERMISSION_GRANTED) {
                    return failure(
                            operation,
                            "当前 CORE 缺少 " + permission.substring(permission.lastIndexOf('.') + 1) + " 权限"
                    );
                }
            }
            // AOSP BluetoothAdapter.getDefaultAdapter() uses this factory. The bonded devices
            // returned by this adapter carry the CORE process's own AttributionSource.
            final String setupIssue = prepareMainlineBluetooth();
            final BluetoothAdapter adapter = adapterFor(caller);
            if (adapter == null) {
                return failure(
                        operation,
                        setupIssue != null ? setupIssue : "当前 CORE 未取得系统蓝牙管理服务"
                );
            }
            if (!adapter.isEnabled()) return failure(operation, "系统蓝牙适配器未报告已开启");
            return new Prepared(adapter, null);
        } catch (PackageManager.NameNotFoundException e) {
            return failure(operation, "系统未找到当前 CORE 的归属包");
        } catch (ReflectiveOperationException e) {
            return failure(operation, reflectionMessage);
        } catch (SecurityException e) {
            return failure(operation, "系统拒绝当前 CORE 访问已配对设备或连接接口");
        } catch (RuntimeException e) {
            return failure(operation, "系统蓝牙服务不可用（" + e.getClass().getSimpleName() + "）");
        }
    }

    private static BluetoothDevice findBondedDevice(BluetoothAdapter adapter, String address) {
        final Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null) return null;
        for (BluetoothDevice device : bonded) {
            if (address.equals(device.getAddress()) && device.getBondState() == BluetoothDevice.BOND_BONDED) {
                return device;
            }
        }
        return null;
    }

    static String connect(Context context, String address) {
        final String operation = OP_CONNECT;
        if (!validAddress(address)) return error("蓝牙设备地址无效");
        final Prepared prepared = prepare(
                context,
                operation,
                CONNECT_PERMISSIONS,
                "此系统未提供可归属到 CORE 的蓝牙连接接口",
                "此系统未向当前 CORE 提供蓝牙连接接口"
        );
        if (prepared.error != null) return prepared.error;
        try {
            final Method connect = BluetoothDevice.class.getMethod("connect");
            if (connect.getReturnType() != int.class) return error("此系统的蓝牙连接接口不兼容");
            for (BluetoothDevice device : prepared.adapter.getBondedDevices()) {
                if (address.equals(device.getAddress()) && device.getBondState() == BluetoothDevice.BOND_BONDED) {
                    // @SystemApi BluetoothDevice.connect() returns BluetoothStatusCodes, not a link state.
                    final int status = (Integer) connect.invoke(device);
                    switch (status) {
                        case BluetoothStatusCodes.SUCCESS: return "OK " + operation;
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
        } catch (SecurityException e) {
            return error("系统拒绝当前 CORE 访问已配对设备或连接接口");
        } catch (RuntimeException e) {
            return error("系统蓝牙服务不可用（" + e.getClass().getSimpleName() + "）");
        }
    }

    static String disconnect(Context context, String address) {
        final String operation = OP_DISCONNECT;
        if (!validAddress(address)) return error(operation, "蓝牙设备地址无效");
        final Prepared prepared = prepare(
                context,
                operation,
                DISCONNECT_PERMISSIONS,
                "此系统未提供可归属到 CORE 的蓝牙设备管理接口",
                "此系统未向当前 CORE 提供蓝牙断开接口"
        );
        if (prepared.error != null) return prepared.error;
        try {
            final Method disconnect = BluetoothDevice.class.getMethod("disconnect");
            if (disconnect.getReturnType() != int.class) return error(operation, "此系统的蓝牙断开接口不兼容");
            final BluetoothDevice device = findBondedDevice(prepared.adapter, address);
            if (device == null) return error(operation, "设备不在当前系统的已配对列表中");
            final int status = (Integer) disconnect.invoke(device);
            switch (status) {
                case BluetoothStatusCodes.SUCCESS: return "OK " + operation;
                case BluetoothStatusCodes.ERROR_BLUETOOTH_NOT_ENABLED: return error(operation, "蓝牙尚未开启");
                case BluetoothStatusCodes.ERROR_BLUETOOTH_NOT_ALLOWED: return error(operation, "系统策略不允许断开蓝牙");
                case BluetoothStatusCodes.ERROR_DEVICE_NOT_BONDED: return error(operation, "设备已取消配对");
                case BluetoothStatusCodes.ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION:
                    return error(operation, "系统拒绝 CORE 的附近设备权限");
                default: return error(operation, "系统未受理断开，蓝牙状态码 " + status);
            }
        } catch (InvocationTargetException e) {
            return e.getCause() instanceof SecurityException ? error(operation, "系统拒绝当前 CORE 的蓝牙断开权限")
                    : error(operation, "系统蓝牙接口调用失败");
        } catch (ReflectiveOperationException e) {
            return error(operation, "此系统未向当前 CORE 提供蓝牙断开接口");
        } catch (SecurityException e) {
            return error(operation, "系统拒绝当前 CORE 访问已配对设备或蓝牙断开接口");
        } catch (RuntimeException e) {
            return error(operation, "系统蓝牙服务不可用（" + e.getClass().getSimpleName() + "）");
        }
    }

    static String forget(Context context, String address) {
        final String operation = OP_FORGET;
        if (!validAddress(address)) return error(operation, "蓝牙设备地址无效");
        final Prepared prepared = prepare(
                context,
                operation,
                BOND_PERMISSIONS,
                "此系统未提供可归属到 CORE 的蓝牙设备管理接口",
                "此系统未向当前 CORE 提供取消配对接口"
        );
        if (prepared.error != null) return prepared.error;
        try {
            final Method removeBond = BluetoothDevice.class.getMethod("removeBond");
            if (removeBond.getReturnType() != boolean.class) {
                return error(operation, "此系统的取消配对接口不兼容");
            }
            final BluetoothDevice device = findBondedDevice(prepared.adapter, address);
            if (device == null) return error(operation, "设备不在当前系统的已配对列表中");
            if (!((Boolean) removeBond.invoke(device))) return error(operation, "系统未受理取消配对请求");
            return "OK " + operation;
        } catch (InvocationTargetException e) {
            return e.getCause() instanceof SecurityException ? error(operation, "系统拒绝当前 CORE 的取消配对权限")
                    : error(operation, "系统蓝牙接口调用失败");
        } catch (ReflectiveOperationException e) {
            return error(operation, "此系统未向当前 CORE 提供取消配对接口");
        } catch (SecurityException e) {
            return error(operation, "系统拒绝当前 CORE 访问已配对设备或取消配对接口");
        } catch (RuntimeException e) {
            return error(operation, "系统蓝牙服务不可用（" + e.getClass().getSimpleName() + "）");
        }
    }

    static String connected(Context context) {
        final String operation = OP_CONNECTED;
        final Prepared prepared = prepare(
                context,
                operation,
                BOND_PERMISSIONS,
                "此系统未提供可归属到 CORE 的蓝牙设备管理接口",
                "此系统未向当前 CORE 提供蓝牙连接状态查询接口"
        );
        if (prepared.error != null) return prepared.error;
        try {
            final Method isConnected = BluetoothDevice.class.getMethod("isConnected");
            if (isConnected.getReturnType() != boolean.class) {
                return error(operation, "此系统的蓝牙连接状态接口不兼容");
            }
            final Set<BluetoothDevice> bonded = prepared.adapter.getBondedDevices();
            if (bonded == null) return error(operation, "系统未提供已配对设备列表");
            final Set<String> addresses = new TreeSet<>();
            for (BluetoothDevice device : bonded) {
                if (device.getBondState() != BluetoothDevice.BOND_BONDED) continue;
                if (!((Boolean) isConnected.invoke(device))) continue;
                final String address = device.getAddress();
                if (!validAddress(address)) return error(operation, "系统返回了无效的蓝牙设备地址");
                addresses.add(address);
            }
            final StringBuilder response = new StringBuilder("OK ").append(operation);
            if (!addresses.isEmpty()) {
                response.append(' ');
                boolean first = true;
                for (String address : addresses) {
                    if (!first) response.append(',');
                    response.append(address);
                    first = false;
                }
            }
            return response.toString();
        } catch (InvocationTargetException e) {
            return e.getCause() instanceof SecurityException
                    ? error(operation, "系统拒绝当前 CORE 读取蓝牙连接状态")
                    : error(operation, "系统蓝牙接口调用失败");
        } catch (ReflectiveOperationException e) {
            return error(operation, "此系统未向当前 CORE 提供蓝牙连接状态查询接口");
        } catch (SecurityException e) {
            return error(operation, "系统拒绝当前 CORE 访问已配对设备或连接状态");
        } catch (RuntimeException e) {
            return error(operation, "系统蓝牙服务不可用（" + e.getClass().getSimpleName() + "）");
        }
    }

    private static String error(String reason) {
        return error(OP_CONNECT, reason);
    }

    private static String error(String operation, String reason) {
        return "ERR " + operation + " " + reason;
    }

    private static Prepared failure(String operation, String reason) {
        return new Prepared(null, error(operation, reason));
    }
}
