package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Display;
import java.nio.file.Paths;

/** Shell helper only. Exposes no setting key, custom value, user or command to the client. */
final class TrackpadGestureGuard {
    private final Context context;
    private final WorkbenchService owner;
    private final ThreeFingerLease lease;
    private final Handler handler = new Handler(Looper.getMainLooper());
    // A callback already dequeued on the helper looper must not release a new session.
    private final Runnable retry = this::retryIfPending;
    private int attempts;

    TrackpadGestureGuard(Context context, WorkbenchService owner) {
        this.context = context;
        this.owner = owner;
        lease = new ThreeFingerLease(new StandaloneServer.GestureSettings(),
                new ThreeFingerJournal(Paths.get("/data/local/tmp/" + BuildConfig.APPLICATION_ID + "-workbench-three-gesture")));
    }

    synchronized void recover() {
        if (!lease.recover()) retryRestore();
    }

    synchronized int request(int displayId, IBinder session) {
        if (displayId != ThreeFingerLease.INSPECT && !owner.ownsSession(session)) {
            return ThreeFingerLease.UNAVAILABLE;
        }
        long identity = Binder.clearCallingIdentity();
        try {
            if (displayId == ThreeFingerLease.INSPECT) return lease.inspect();
            if (displayId == ThreeFingerLease.RELEASE) {
                return release() ? ThreeFingerLease.ENABLED : ThreeFingerLease.RESTORE_PENDING;
            }
            if (!validTarget(displayId)) return ThreeFingerLease.UNAVAILABLE;
            if (attempts != 0 && !release()) return ThreeFingerLease.RESTORE_PENDING;
            int state = lease.pause();
            if (state == ThreeFingerLease.RESTORE_PENDING) retryRestore();
            return state;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    private boolean validTarget(int id) {
        if (id <= Display.DEFAULT_DISPLAY) return false;
        try {
            DisplayManager manager = context.getSystemService(DisplayManager.class);
            Display display = manager == null ? null : manager.getDisplay(id);
            if (display == null || display.getState() != Display.STATE_ON || !display.isValid()
                    || (display.getFlags() & (Display.FLAG_PRESENTATION | Display.FLAG_PRIVATE))
                    != Display.FLAG_PRESENTATION) return false;
            int type = (int) Display.class.getMethod("getType").invoke(display);
            return type != Display.class.getField("TYPE_VIRTUAL").getInt(null)
                    && (int) android.app.ActivityManager.class.getMethod("getCurrentUser").invoke(null) == 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    synchronized boolean release() {
        handler.removeCallbacks(retry);
        long identity = Binder.clearCallingIdentity();
        try {
            if (!lease.restore()) {
                retryRestore();
                return false;
            }
            attempts = 0;
            return true;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private synchronized void retryIfPending() {
        if (attempts != 0) release();
    }

    private void retryRestore() {
        android.util.Log.w("WorkbenchLive", "System three-finger gesture restoration pending");
        if (++attempts <= 3) {
            handler.postDelayed(retry, attempts == 1 ? 1000L : attempts == 2 ? 4000L : 16000L);
        }
    }
}
