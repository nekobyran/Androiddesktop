package cn.paperfly.workbench;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;

/** A Shizuku v13+ UserService that hosts the existing live-window Binder. */
public final class ShizukuWorkbenchService extends WorkbenchService {
    // Shizuku creates this package Context after preparing the main Looper and ActivityThread.
    public ShizukuWorkbenchService(Context ownerContext)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        super(ownerUid(ownerContext), PrivilegedServiceContext.create(false), false);
        // Shizuku's starter calls System.exit when its manager Binder dies.
        Runtime.getRuntime().addShutdownHook(new Thread(this::cleanupLocal, "workbench-shizuku-cleanup"));
    }

    private static int ownerUid(Context context) {
        if (!BuildConfig.APPLICATION_ID.equals(context.getPackageName())) {
            throw new SecurityException("Unexpected Workbench package");
        }
        int uid = context.getApplicationInfo().uid;
        if (!UserHandle.getUserHandleForUid(uid).equals(Process.myUserHandle())) {
            throw new SecurityException("Shizuku activation requires the primary Android user");
        }
        if (Process.myUid() == 0 && Build.VERSION.SDK_INT < 34) {
            throw new SecurityException("Root activation requires Android 14 or later");
        }
        return uid;
    }

    @Override
    public void destroy() {
        // Shizuku calls the reserved AIDL transaction under its own privileged UID.
        if (Binder.getCallingUid() == Process.myUid()) stopLocal();
        else super.destroy();
    }
}
