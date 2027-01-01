package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;

import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

/**
 * Routes cold launches through IActivityTaskManager.startActivityAsUser on OEM ROMs (Lenovo ZUI
 * and vivo/iQOO OriginOS) that otherwise intercept explicit --user am starts with a dual-app
 * resolver dialog on the owner profile.
 */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class CloneDirectLaunch {
    enum Target {
        NONE,
        LENOVO_ZUI,
        VIVO_ORIGINOS
    }

    private CloneDirectLaunch() {}

    // Only call after the engine has validated the requested user and public entry.
    static Target routeFor(String manufacturer, String brand, int owner, int target, BooleanSupplier hasClone) {
        if (target < 0 || owner < 0) return Target.NONE;
        Target oem = oemTarget(manufacturer, brand);
        if (oem == Target.NONE) return Target.NONE;
        return (target != owner || hasClone.getAsBoolean()) ? oem : Target.NONE;
    }

    private static Target oemTarget(String manufacturer, String brand) {
        if ("lenovo".equalsIgnoreCase(manufacturer)) return Target.LENOVO_ZUI;
        if ("vivo".equalsIgnoreCase(manufacturer) || "iqoo".equalsIgnoreCase(manufacturer)
                || "vivo".equalsIgnoreCase(brand) || "iqoo".equalsIgnoreCase(brand)) {
            return Target.VIVO_ORIGINOS;
        }
        return Target.NONE;
    }

    // Marks the Intent so the OEM's clone interceptor treats the user choice as already resolved.
    // Neither am start -f nor Intent.toUri carries these hidden OEM Intent fields.
    static void markUserSelected(Target route, Object intent, int user) throws ReflectiveOperationException {
        Class<?> type = intent.getClass();
        if (route == Target.LENOVO_ZUI) {
            int flag = type.getField("ZUI_FLAG_NO_NEED_CHECK_CLONE").getInt(null);
            type.getMethod("addZuiFlags", int.class).invoke(intent, flag);
            return;
        }
        if (route == Target.VIVO_ORIGINOS) {
            type.getMethod("setTargetUserId", int.class).invoke(intent, user);
            Object applied = type.getMethod("getTargetUserId").invoke(intent);
            if (!(applied instanceof Integer) || (Integer) applied != user) {
                throw new NoSuchMethodException("Intent.setTargetUserId did not persist userId=" + user);
            }
            return;
        }
        throw new IllegalArgumentException("Unsupported direct clone launch route: " + route);
    }

    static String callingPackage(int uid, String contextPackage) {
        // The root helper uses a system Context, whose package belongs to UID 1000.
        return uid == 0 ? "root" : contextPackage;
    }

    interface StartCall {
        int submit() throws ReflectiveOperationException;
    }

    /** Only a missing API before dispatch permits am fallback. Binder exceptions are wrapped in
     * InvocationTargetException and must propagate, as a start may already have been submitted. */
    static boolean tryStart(StartCall call) throws ReflectiveOperationException {
        int status;
        try {
            status = call.submit();
        } catch (NoSuchFieldException | NoSuchMethodException | ClassNotFoundException | IllegalAccessException missing) {
            return false;
        }
        // START_SUCCESS, START_TASK_TO_FRONT and START_DELIVERED_TO_TOP still need root verification.
        if (status == 0 || status == 2 || status == 3) return true;
        throw new IllegalStateException("系统未接受应用启动请求 (" + status + ")");
    }

    static int submit(Target route, Object manager, String contextPackage, ComponentName launcher,
            int user, int display, boolean additional) throws ReflectiveOperationException {
        Intent intent = Intent.makeMainActivity(launcher).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (additional) intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        markUserSelected(route, intent, user);
        ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(display);
        ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class)
                .invoke(options, LiveLaunchPolicy.WINDOWING_MODE_FULLSCREEN);
        Method start = manager.getClass().getMethod("startActivityAsUser",
                Class.forName("android.app.IApplicationThread"), String.class, String.class,
                Intent.class, String.class, IBinder.class, String.class, int.class, int.class,
                Class.forName("android.app.ProfilerInfo"), Bundle.class, int.class);
        String caller = callingPackage(Process.myUid(), contextPackage);
        return (int) start.invoke(manager, null, caller, null, intent, null, null, null,
                0, 0, null, options.toBundle(), user);
    }
}
