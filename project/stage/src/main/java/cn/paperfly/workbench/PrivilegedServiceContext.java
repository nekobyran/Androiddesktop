package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;

/** Supplies the identity used by system services in the privileged helper process. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class PrivilegedServiceContext {
    private PrivilegedServiceContext() {}

    static Context create(boolean initializeActivityThread) throws ReflectiveOperationException,
            PackageManager.NameNotFoundException {
        int uid = Process.myUid();
        if (uid != 2000 && uid != 0) {
            throw new SecurityException("A privileged helper process is required");
        }
        Class<?> threadClass = Class.forName("android.app.ActivityThread");
        String method = initializeActivityThread ? "systemMain" : "currentActivityThread";
        Object thread = threadClass.getMethod(method).invoke(null);
        if (thread == null) throw new IllegalStateException("Missing helper ActivityThread");
        Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
        return uid == 0 ? system : system.createPackageContext("com.android.shell", 0);
    }
}
