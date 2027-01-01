package cn.paperfly.workbench.activation;

import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;

import rikka.shizuku.ShizukuProvider;

/** The official Shizuku handshake, limited to the installed manager's privileged service. */
public final class WorkbenchShizukuProvider extends ShizukuProvider {
    @Override public boolean onCreate() {
        if (!ShizukuAccess.canInitializeSui(Build.VERSION.SDK_INT, ShizukuActivation.primaryUser())) {
            disableAutomaticSuiInitialization();
        }
        return super.onCreate();
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        // ContentProvider.call does not apply the ordinary read/write permission checks.
        if ((METHOD_SEND_BINDER.equals(method) && (uid == 2000 || uid == 0))
                || (METHOD_GET_BINDER.equals(method) && uid == Process.myUid())) {
            return super.call(method, arg, extras);
        }
        throw new SecurityException("Unexpected Shizuku handshake caller");
    }
}
