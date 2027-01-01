package cn.paperfly.workbench;

import android.content.Context;
import android.os.IBinder;
import android.os.RemoteException;
import java.util.UUID;
import java.util.function.Consumer;

/** Stage owns the live Binder. Only the desktop may start or recover its transport. */
public final class StageBridge {
    private StageBridge() {}

    public interface Host {
        void connectStage(Consumer<Boolean> result);
    }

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

    public static boolean beginRoot(UUID request) { return BridgeState.beginRoot(request); }
    public static IBinder rootCandidate(UUID request) { return BridgeState.rootCandidate(request); }
    public static boolean confirmRoot(UUID request, IBinder candidate) throws RemoteException {
        return BridgeState.confirmRoot(request, candidate);
    }
    public static void cancelRoot(UUID request) { BridgeState.cancelRoot(request); }
}
