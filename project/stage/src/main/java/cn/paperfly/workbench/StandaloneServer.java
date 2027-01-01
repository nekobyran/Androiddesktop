package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Loaded from the installed APK by an authorized ADB shell or Root manager. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
public final class StandaloneServer {
    private static final String APP = BuildConfig.APPLICATION_ID;
    private static final String ROOT_TAG = "WorkbenchRoot";
    private static final long ROOT_ATTACH_LIMIT_MS = 35000;
    public static void main(String[] args) {
        int uid = android.os.Process.myUid();
        boolean root = uid == 0;
        try {
            if (uid != 2000 && !root) throw new SecurityException("Start this helper from an authorized session");
            if (root && (Build.VERSION.SDK_INT < 34 || args.length != 1))
                throw new SecurityException("Root helper requires Android 14 and an in-app activation request");
            String request = root ? UUID.fromString(args[0]).toString() : null;
            long rootDeadline = SystemClock.elapsedRealtime() + ROOT_ATTACH_LIMIT_MS;
            // Leave the bootstrap shell's session before starting the helper's worker threads.
            try { android.system.Os.setsid(); }
            catch(android.system.ErrnoException alreadyLeader) { System.out.println("Session detach: "+alreadyLeader.errno); }
            android.os.Process.class.getMethod("setArgV0", String.class)
                    .invoke(null, root ? "paperfly_workbench_root" : "androiddesktop_stage_server");
            Looper.prepareMainLooper();
            Context context = PrivilegedServiceContext.create(true);
            if (!root) ServerValidation.attach(context);
            PackageInfo initial = context.getPackageManager().getPackageInfo(APP, 0);
            ApplicationInfo info = initial.applicationInfo;
            WorkbenchService service = new WorkbenchService(info.uid, context, !root);
            service.recoverLocal();
            String started = "OpenWorkbench " + BuildConfig.VERSION_NAME + " helper UID=" + uid;
            if (root) Log.i(ROOT_TAG, started); else System.out.println(started);
            Runtime.getRuntime().addShutdownHook(new Thread(service::cleanupLocal));
            new Thread(() -> watch(context, service, info.uid, initial.lastUpdateTime, uid, request, rootDeadline),
                    "workbench-client-watch").start();
            Looper.loop();
        } catch (Throwable error) {
            if (root) Log.e(ROOT_TAG, "Root helper startup failed", error); else error.printStackTrace();
            System.exit(1);
        }
    }

    /** Wake the existing watch on process death without shortening its idle polling interval. */
    private static final class ClientLifetime implements IBinder.DeathRecipient {
        private final IBinder token;
        private final CountDownLatch exit = new CountDownLatch(1);

        ClientLifetime(IBinder token) {
            this.token = token;
            try { token.linkToDeath(this, 0); }
            catch (RemoteException alreadyGone) { binderDied(); }
        }

        @Override public void binderDied() { exit.countDown(); }

        void release() {
            try { token.unlinkToDeath(this, 0); }
            catch (java.util.NoSuchElementException alreadyGone) { /* Client exited while attaching. */ }
        }
    }

    /** Wakes a detached watch loop immediately when the default display turns back on. */
    private static final class DisplayWake implements DisplayManager.DisplayListener {
        record Snapshot(long epoch, boolean displayOn) {}

        private final DisplayManager displays;
        private final Object lock = new Object();
        private int lastState = Display.STATE_UNKNOWN;
        private long wakeEpoch;
        private boolean registered;

        DisplayWake(Context context) {
            DisplayManager manager = null;
            try { manager = context.getSystemService(DisplayManager.class); }
            catch (RuntimeException | LinkageError ignored) {}
            displays = manager;
            if (displays != null) {
                try {
                    lastState = currentDefaultState();
                    displays.registerDisplayListener(this, new Handler(Looper.getMainLooper()));
                    registered = true;
                } catch (RuntimeException | LinkageError ignored) {
                    registered = false;
                }
            }
        }

        private int currentDefaultState() {
            Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
            return display == null ? Display.STATE_UNKNOWN : display.getState();
        }

        Snapshot snapshot() {
            synchronized (lock) {
                return new Snapshot(wakeEpoch, registered && lastState == Display.STATE_ON);
            }
        }

        void await(long delayMs, long expectedEpoch) throws InterruptedException {
            if (delayMs <= 0L) return;
            if (!registered) {
                Thread.sleep(delayMs);
                return;
            }
            long deadline = SystemClock.elapsedRealtime() + delayMs;
            synchronized (lock) {
                while (wakeEpoch == expectedEpoch) {
                    long remaining = deadline - SystemClock.elapsedRealtime();
                    if (remaining <= 0L) break;
                    lock.wait(remaining);
                }
            }
        }

        private void onDefaultDisplayEvent() {
            if (displays == null) return;
            int nextState;
            try { nextState = currentDefaultState(); }
            catch (RuntimeException | LinkageError ignored) { return; }
            synchronized (lock) {
                int previous = lastState;
                lastState = nextState;
                if (StandaloneWatchPolicy.isScreenOnTransition(previous, nextState, Display.STATE_ON)) {
                    wakeEpoch++;
                    lock.notifyAll();
                }
            }
        }

        @Override public void onDisplayAdded(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY) onDefaultDisplayEvent();
        }

        @Override public void onDisplayRemoved(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                synchronized (lock) { lastState = Display.STATE_UNKNOWN; }
            }
        }

        @Override public void onDisplayChanged(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY) onDefaultDisplayEvent();
        }

        void close() {
            if (registered && displays != null) {
                registered = false;
                try { displays.unregisterDisplayListener(this); }
                catch (RuntimeException | LinkageError ignored) {}
            }
        }
    }

    private static void watch(Context context, WorkbenchService service, int ownerUid, long installedAt,
                              int uid, String request, long rootDeadline) {
        int deliveredPid = -1;
        ClientLifetime client = null;
        StandaloneWatchPolicy policy = new StandaloneWatchPolicy();
        java.lang.reflect.Method getPidsMethod = null;
        android.os.PowerManager powerManager = context.getSystemService(android.os.PowerManager.class);
        DisplayWake displayWake = new DisplayWake(context);
        try {
            while (true) {
                if (request != null && SystemClock.elapsedRealtime() >= rootDeadline) System.exit(0);
                long delayMs;
                DisplayWake.Snapshot wake = displayWake.snapshot();
                try {
                    if (client != null && client.exit.getCount() == 0) {
                        client = null;
                        deliveredPid = -1;
                        service.cleanupLocal();
                    }
                    PackageInfo pkg = context.getPackageManager().getPackageInfo(APP, 0);
                    if (pkg.getLongVersionCode() != BuildConfig.VERSION_CODE || pkg.applicationInfo.uid != ownerUid
                            || pkg.lastUpdateTime != installedAt) {
                        service.cleanupLocal();
                        System.out.println("APK updated; activation is required for the new version.");
                        System.exit(0);
                    }
                    int pid;
                    // Some ROMs restrict /proc after attachment. A death-linked Binder
                    // belongs to the exact process we delivered to, even on PID reuse.
                    if (deliveredPid >= 0 && (client != null || isOwnerProcessAlive(deliveredPid, ownerUid))) {
                        pid = deliveredPid;
                    } else {
                        if (getPidsMethod == null) {
                            getPidsMethod = android.os.Process.class.getMethod("getPidsForCommands", String[].class);
                        }
                        int[] pids = (int[]) getPidsMethod.invoke(null, (Object) new String[]{APP});
                        pid = resolveOwnerPid(pids, ownerUid);
                    }
                    if (pid < 0) {
                        if (deliveredPid >= 0) service.cleanupLocal();
                        deliveredPid = -1;
                    } else if (pid != deliveredPid && (pkg.applicationInfo.flags & ApplicationInfo.FLAG_STOPPED) == 0) {
                        Bundle extras = new Bundle();
                        extras.putInt("version", BuildConfig.VERSION_CODE);
                        extras.putBinder("service", service.asBinder());
                        if (uid == 2000) extras.putBinder("canvas", new ExternalCanvasCalibration(context, service));
                        if (request != null) extras.putString("root_request", request);
                        Bundle response = deliver(extras, uid, ownerUid / 100000);
                        if (response != null && response.getBoolean("attached")) {
                            deliveredPid = pid;
                            request = null;
                            IBinder token = response.getBinder("clientLifetime");
                            if (token != null) client = new ClientLifetime(token);
                            if (uid == 0) Log.i(ROOT_TAG, "Attached to app process " + pid);
                            else System.out.println("Attached to app process " + pid);
                        } else if (response != null && response.getBoolean("in_use")) {
                            System.out.println("Another workbench helper is already attached.");
                            System.exit(0);
                        } else if (request != null && response != null && !response.getBoolean("pending")) {
                            System.exit(0);
                        }
                    }
                    wake = displayWake.snapshot();
                    boolean interactive = true;
                    if (powerManager != null) {
                        try { interactive = powerManager.isInteractive(); } catch (RuntimeException ignored) {}
                    }
                    delayMs = policy.onSuccess(pid >= 0 && pid == deliveredPid, interactive || wake.displayOn());
                } catch (PackageManager.NameNotFoundException removed) {
                    System.exit(0);
                    return;
                } catch (Throwable error) {
                    delayMs = policy.onFailure();
                    if (policy.shouldLogFailure(android.os.SystemClock.elapsedRealtime())) {
                        if (uid == 0) Log.w(ROOT_TAG, "Waiting for app", error);
                        else System.err.println("Waiting for app: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                    }
                }
                if (request != null) delayMs = Math.min(delayMs, Math.max(1, rootDeadline - SystemClock.elapsedRealtime()));
                try {
                    if (client == null) displayWake.await(delayMs, wake.epoch());
                    else client.exit.await(delayMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException stopped) {
                    if (client != null) client.release();
                    return;
                }
            }
        } finally {
            displayWake.close();
        }
    }

    private static boolean isOwnerProcessAlive(int pid, int ownerUid) {
        try {
            if (android.system.Os.stat("/proc/" + pid).st_uid != ownerUid) return false;
            try (java.io.FileInputStream in = new java.io.FileInputStream("/proc/" + pid + "/cmdline")) {
                byte[] buf = new byte[APP.length() + 1];
                int read = in.read(buf);
                if (read < APP.length()) return false;
                for (int i = 0; i < APP.length(); i++) {
                    if (buf[i] != APP.charAt(i)) return false;
                }
                return read == APP.length() || buf[APP.length()] == 0;
            }
        } catch (android.system.ErrnoException | java.io.IOException ignored) {
            return false;
        }
    }

    private static int resolveOwnerPid(int[] pids, int ownerUid) {
        if (pids == null || pids.length == 0) return -1;
        if (pids.length == 1) return pids[0];
        int match = -1;
        for (int candidate : pids) {
            try {
                if (android.system.Os.stat("/proc/" + candidate).st_uid == ownerUid) {
                    if (match >= 0) return -1;
                    match = candidate;
                }
            } catch (android.system.ErrnoException ignored) { }
        }
        return match;
    }

    private static Bundle deliver(Bundle extras, int uid, int user) throws Exception {
        return callProvider(APP + ".bridge", "attach", null, extras, uid, user);
    }

    // The system context's ContentResolver attributes a standalone process to "android".
    // Use the same explicit shell attribution as activation. No setting parameters cross Binder.
    static final class GestureSettings implements ThreeFingerLease.Switch {
        @Override public String read(String key) {
            try {
                Bundle result = callProvider("settings", "GET_system", key, new Bundle(), 2000, 0);
                if (result != null) return result.getString("value");
            } catch (Exception | LinkageError unavailable) {
                throw new IllegalStateException(unavailable);
            }
            throw new IllegalStateException("Settings provider unavailable");
        }

        @Override public void writeMaster(String value) {
            Bundle data = new Bundle();
            data.putString("value", value);
            try {
                callProvider("settings", "PUT_system", ThreeFingerLease.MASTER, data, 2000, 0);
            } catch (Exception | LinkageError unavailable) {
                throw new IllegalStateException(unavailable);
            }
        }
    }

    /** Same external-provider acquisition as Android's shell `content` command. */
    private static Bundle callProvider(String authority, String method, String argument,
                                       Bundle extras, int uid, int user) throws Exception {
        Object manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        android.os.IBinder token = new android.os.Binder();
        Object holder;
        try {
            holder = manager.getClass().getMethod("getContentProviderExternal", String.class,
                    int.class, android.os.IBinder.class, String.class)
                    .invoke(manager, authority, user, token, "workbench-activation");
        } catch (NoSuchMethodException legacySignature) {
            holder = manager.getClass().getMethod("getContentProviderExternal", String.class,
                    int.class, android.os.IBinder.class)
                    .invoke(manager, authority, user, token);
        }
        if (holder == null) return null;
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                // Match the system content command's attribution for privileged callers.
                android.content.AttributionSource source = new android.content.AttributionSource.Builder(uid)
                        .setPackageName(uid == 0 ? "root" : "com.android.shell").build();
                return (Bundle) provider.getClass().getMethod("call", android.content.AttributionSource.class,
                        String.class, String.class, String.class, Bundle.class)
                        .invoke(provider, source, authority, method, argument, extras);
            }
            if (PlatformCapabilities.supportsProviderAttributionTag(android.os.Build.VERSION.SDK_INT)) {
                return (Bundle) provider.getClass().getMethod("call", String.class, String.class,
                        String.class, String.class, String.class, Bundle.class)
                        .invoke(provider, "com.android.shell", null, authority, method, argument, extras);
            }
            return (Bundle) provider.getClass().getMethod("call", String.class,
                    String.class, String.class, String.class, Bundle.class)
                    .invoke(provider, "com.android.shell", authority, method, argument, extras);
        } finally {
            try {
                manager.getClass().getMethod("removeContentProviderExternalAsUser", String.class,
                        android.os.IBinder.class, int.class).invoke(manager, authority, token, user);
            } catch (NoSuchMethodException legacyRemove) {
                manager.getClass().getMethod("removeContentProviderExternal", String.class,
                        android.os.IBinder.class).invoke(manager, authority, token);
            }
        }
    }
}
