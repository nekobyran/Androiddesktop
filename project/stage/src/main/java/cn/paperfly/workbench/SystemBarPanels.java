package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.os.IBinder;
import android.util.Log;

/** Helper-only access to SystemUI. No notification data or caller-supplied tile IDs. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class SystemBarPanels {
    private static final String SERVICE = "com.android.internal.statusbar.IStatusBarService";

    private SystemBarPanels() {}

    static boolean expand(boolean quickSettings) {
        try {
            Object binder = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "statusbar");
            Object bar = Class.forName(SERVICE + "$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, binder);
            if (bar == null) return false;
            expand(Class.forName(SERVICE), bar, quickSettings);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w("WorkbenchLive", "Cannot expand system panel", unavailable);
            return false;
        }
    }

    static void expand(Class<?> api, Object bar, boolean quickSettings) throws ReflectiveOperationException {
        if (quickSettings) {
            api.getMethod("expandSettingsPanel", String.class).invoke(bar, (String) null);
        } else {
            api.getMethod("expandNotificationsPanel").invoke(bar);
        }
    }
}
