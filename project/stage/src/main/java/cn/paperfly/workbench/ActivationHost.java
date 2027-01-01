package cn.paperfly.workbench;

import android.content.Context;
import android.os.IBinder;
import android.os.RemoteException;
import java.io.IOException;
import java.util.UUID;

/** Fixed launch and typed Binder boundary for local activation. */
public final class ActivationHost {
    private ActivationHost(){}

    public static android.content.Intent stageIntent(Context context) {
        android.content.Intent intent = new android.content.Intent(context, StageActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        if (StageActivity.hasRetained()) {
            StageActivity.cancelDeferredBackgroundHandoff();
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT |
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (android.os.Build.VERSION.SDK_INT == 36) intent.putExtra("workbench_resume_live_session", true);
        }
        return intent;
    }
    public static boolean ready(){return BridgeState.service()!=null;}
    public static void observe(Runnable observer){BridgeState.add(observer);}
    public static void unobserve(Runnable observer){BridgeState.remove(observer);}
    public static String usbCommand() { return Activation.COMMAND; }
    public static String windowsUsbCommand() { return Activation.WINDOWS_COMMAND; }
    public static String startupCommand(Context context) throws IOException { return Activation.scriptBody(context); }
    public static boolean rootReady() { return BridgeState.readyFrom(BridgeSource.ROOT); }
    public static boolean shellReady() { return BridgeState.readyFrom(BridgeSource.SHELL); }
    public static boolean shizukuReady() { return BridgeState.readyFrom(BridgeSource.SHIZUKU); }
    public static boolean beginShizuku(UUID request) { return BridgeState.beginShizuku(request); }
    public static boolean attachShizuku(UUID request, IBinder binder) throws RemoteException {
        return BridgeState.attachShizuku(request, binder);
    }
    public static void cancelShizuku(UUID request) { BridgeState.cancelShizuku(request); }
    public static IBinder connectedHelper() {
        IWorkbenchService service = BridgeState.service();
        return service == null ? null : service.asBinder();
    }
    public static void stopHelper(IBinder binder) throws RemoteException {
        if (binder == connectedHelper()) IWorkbenchService.Stub.asInterface(binder).destroy();
    }
    public static String rootStartupCommand(UUID request) { return Activation.rootScriptBody(request); }
    public static boolean beginRoot(UUID request) { return BridgeState.beginRoot(request); }
    public static IBinder rootCandidate(UUID request) { return BridgeState.rootCandidate(request); }
    public static boolean confirmRoot(UUID request, IBinder candidate) throws RemoteException {
        return BridgeState.confirmRoot(request, candidate);
    }
    public static void cancelRoot(UUID request) { BridgeState.cancelRoot(request); }
}
