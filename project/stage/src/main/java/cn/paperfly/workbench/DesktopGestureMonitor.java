package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.DisplayMetrics;
import android.view.Display;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.DesktopGestures;

import java.io.FileDescriptor;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/** Standalone shell helper only. All live state is confined to its looper. */
@android.annotation.TargetApi(33)
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class DesktopGestureMonitor extends Binder implements DisplayManager.DisplayListener, IBinder.DeathRecipient {
    enum HotReturnResult {
        HANDLED,
        FALLBACK_UNMOVED,
        FALLBACK_MOVED
    }
    private static final String TASKS = "android.app.ITaskStackListener";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean queued = new AtomicBoolean();
    // KeyguardManager requires application shared memory absent from some Android 17 shell processes.
    private final Object wm, lockEndpoint;
    private final Class<?> lockType;
    private final java.lang.reflect.Method isLocked;
    private final Binder lock = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == FIRST_CALL_TRANSACTION) { refresh(); return true; }
            return super.onTransact(code, data, reply, flags);
        }
    };
    private final DisplayManager displays;
    private final Context context;
    private final GestureEntry entry = new GestureEntry();
    private final IBinder owner;
    private final DesktopGestures enabled;
    private final DesktopTouchPanel panel;
    private final LiveTaskCompat tasks;
    private final Class<?> listener;
    private final Object endpoint;
    private final int focusChanged, moved;
    private final ByteBuffer buffer = ByteBuffer.allocate(24 * 128).order(ByteOrder.nativeOrder());
    private FileDescriptor fd;
    private DesktopGesture gesture;
    private CornerEntryPolicy.Target target;
    private CornerWindowGuard guard, pendingDetach;
    private CornerWindowGuard.Window armedWindow;
    private int rotation, width, height, dpi;
    private volatile boolean started, closed;
    private boolean launching;
    private final Consumer<DesktopGestureMonitor> ownerDied;
    private final Function<CornerEntryPolicy.Target, HotReturnResult> hotReturn;
    private int displayState = Display.STATE_UNKNOWN;
    private final DisplayMetrics metrics = new DisplayMetrics();

    DesktopGestureMonitor(Context context, IBinder owner, DesktopGestures enabled,
                          Consumer<DesktopGestureMonitor> ownerDied,
                          Function<CornerEntryPolicy.Target, HotReturnResult> hotReturn) throws Exception {
        this.ownerDied = ownerDied;
        this.context = context;
        this.hotReturn = hotReturn;
        this.owner = owner;
        this.enabled = enabled;
        displays = context.getSystemService(DisplayManager.class);
        wm = LiveWindowEngine.windowManager();
        isLocked = wm.getClass().getMethod("isKeyguardLocked");
        lockType = Class.forName("com.android.internal.policy.IKeyguardLockedStateListener");
        lockEndpoint = Class.forName(lockType.getName() + "$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, lock);
        tasks = LiveTaskCompat.connect();
        listener = Class.forName(TASKS);
        Class<?> stub = Class.forName(TASKS + "$Stub");
        endpoint = stub.getMethod("asInterface", IBinder.class).invoke(null, this);
        focusChanged = transaction(stub, "onTaskFocusChanged");
        moved = transaction(stub, "onTaskMovedToFront");
        WorkbenchService.CommandResult caps = WorkbenchService.runWithTimeout(2, "/system/bin/getevent", "-p");
        panel = caps.ok() ? DesktopTouchPanel.find(caps.output, "ranchu".equals(Build.HARDWARE)) : null;
        if (panel == null) throw new IllegalStateException("No unique direct touchscreen");
        if (enabled.pinch && panel.slots < 4) throw new IllegalStateException("Four contacts required");
    }

    private static int transaction(Class<?> stub, String name) throws Exception {
        Field f = stub.getDeclaredField("TRANSACTION_" + name);
        f.setAccessible(true);
        return f.getInt(null);
    }

    synchronized void start() throws Exception {
        if (enabled.hasGlobal()) watchWindows();
        owner.linkToDeath(this, 0);
        tasks.manager().getClass().getMethod("registerTaskStackListener", listener).invoke(tasks.manager(), endpoint);
        displays.registerDisplayListener(this, handler);
        wm.getClass().getMethod("addKeyguardLockedStateListener", lockType).invoke(wm, lockEndpoint);
        started = true;
        refresh();
    }

    synchronized void close() {
        if (closed) return;
        closed = true;
        handler.post(() -> {
            suspend();
            try { owner.unlinkToDeath(this, 0); } catch (RuntimeException ignored) {}
            try { displays.unregisterDisplayListener(this); } catch (RuntimeException ignored) {}
            try { wm.getClass().getMethod("removeKeyguardLockedStateListener", lockType).invoke(wm, lockEndpoint); }
            catch (Exception ignored) {}
            try {
                tasks.manager().getClass().getMethod("unregisterTaskStackListener", listener)
                        .invoke(tasks.manager(), endpoint);
            } catch (Exception ignored) {}
        });
    }

    @Override public void binderDied() {
        close();
        ownerDied.accept(this);
    }
    @Override public void onDisplayAdded(int id) { if (id == 0) refresh(); }
    @Override public void onDisplayRemoved(int id) { if (id == 0) suspend(); }
    @Override public void onDisplayChanged(int id) {
        if (id != 0 || closed) return;
        Display display = displays.getDisplay(0);
        if (display == null || display.getState() != displayState) { refresh(); return; }
        // Ignore brightness and refresh-rate changes, especially while running other apps.
        if (fd == null) return;
        display.getRealMetrics(metrics);
        if (display.getRotation() != rotation || width != metrics.widthPixels
                || height != metrics.heightPixels || dpi != metrics.densityDpi) refresh();
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == focusChanged || code == moved) refresh();
        if (code >= FIRST_CALL_TRANSACTION && code <= LAST_CALL_TRANSACTION) return true;
        return super.onTransact(code, data, reply, flags);
    }

    private void refresh() {
        if (started && !closed && queued.compareAndSet(false, true)) handler.post(() -> {
            queued.set(false);
            reconcile();
        });
    }

    private CornerEntryPolicy.Target foreground(Display display) throws ReflectiveOperationException {
        if (closed || !owner.isBinderAlive() || display == null || display.getState() != Display.STATE_ON
                || (boolean) isLocked.invoke(wm)) return null;
        // focusedRoot() is authoritative even if the old child is still marked focused after Home.
        LiveTaskCompat.Root root = tasks.focusedRoot();
        if (root == null || root.topActivity == null) return null;
        int type = root.activityType();
        return CornerEntryPolicy.target(enabled, root.id, root.displayId, root.userId, root.visible,
                type, type == 1 && enabled.hasGlobal() ? root.windowingMode() : 0,
                root.topActivity.getPackageName());
    }

    private void watchWindows() throws ReflectiveOperationException {
        if (pendingDetach != null) {
            if (!pendingDetach.close()) throw new IllegalStateException("Previous window listener still registered");
            pendingDetach = null;
        }
        CornerWindowGuard next = new CornerWindowGuard(this::refresh);
        next.attach();
        guard = next;
    }

    private void reconcile() {
        if (launching || closed) return;
        try {
            Display display = displays.getDisplay(0);
            displayState = display == null ? Display.STATE_UNKNOWN : display.getState();
            CornerEntryPolicy.Target next = foreground(display);
            if (next == null) { suspend(); return; }
            CornerWindowGuard.Window window = null;
            if (enabled.hasGlobal()) {
                if (guard == null) watchWindows();
                window = guard.current();
                if (window == null || !window.packageName().equals(next.packageName())) {
                    detach();
                    return;
                }
            }
            DisplayMetrics m = metrics;
            display.getRealMetrics(m);
            int r = display.getRotation();
            if (fd != null && rotation == r && width == m.widthPixels && height == m.heightPixels
                    && dpi == m.densityDpi && next.equals(target) && armedWindow == window) return;
            detach();
            rotation = r;
            width = m.widthPixels;
            height = m.heightPixels;
            dpi = m.densityDpi;
            target = next;
            armedWindow = window;
            gesture = new DesktopGesture(next.gestures(), panel, rotation,
                    width / m.density, height / m.density, !next.desktop());
            fd = Os.open(panel.path, OsConstants.O_RDONLY | OsConstants.O_CLOEXEC
                    | OsConstants.O_NONBLOCK | OsConstants.O_NOFOLLOW, 0);
            Looper.myQueue().addOnFileDescriptorEventListener(fd,
                    MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT, this::read);
        } catch (Exception | LinkageError error) {
            suspend();
        }
    }

    private void suspend() {
        detach();
        if (guard != null) {
            pendingDetach = guard;
            guard = null;
        }
        if (pendingDetach != null && pendingDetach.close()) pendingDetach = null;
    }

    private void detach() {
        target = null;
        armedWindow = null;
        gesture = null;
        if (fd == null) return;
        Looper.myQueue().removeOnFileDescriptorEventListener(fd);
        try { Os.close(fd); } catch (ErrnoException ignored) {}
        fd = null;
        java.util.Arrays.fill(buffer.array(), (byte) 0);
    }

    private int read(FileDescriptor input, int events) {
        if (input != fd) return 0;
        if (closed || (guard != null && guard.current() != armedWindow)
                || (events & MessageQueue.OnFileDescriptorEventListener.EVENT_ERROR) != 0) {
            detach();
            return 0;
        }
        try {
            int n = Os.read(input, buffer.array(), 0, buffer.capacity());
            if (n <= 0 || n % 24 != 0) { detach(); return 0; }
            long now = SystemClock.uptimeMillis();
            for (int offset = 16; offset < n; offset += 24) {
                int type = buffer.getShort(offset);
                int code = buffer.getShort(offset + 2);
                if (type == 0 && code == 3) { detach(); refresh(); return 0; }
                if (gesture.event(type, code, buffer.getInt(offset + 4), now)) { enter(); return 0; }
            }
            if (enabled.hasGlobal()) java.util.Arrays.fill(buffer.array(), 0, n, (byte) 0);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.EAGAIN) { detach(); return 0; }
        } catch (java.io.InterruptedIOException e) {
            detach();
            return 0;
        }
        return MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT;
    }

    String takeEntry(String ticket, IBinder caller) {
        if (closed || !owner.equals(caller)) return null;
        AppTarget target = entry.take(ticket, SystemClock.elapsedRealtime());
        return target == null ? null : target.component;
    }

    private String launchComponent(CornerEntryPolicy.Target expected) {
        if (expected.desktop()) return null;
        try {
            String pkg = expected.packageName();
            for (ResolveInfo match : context.getPackageManager().queryIntentActivities(
                    AppLaunchEntries.launcherIntent().setPackage(pkg), 0)) {
                if (AppLaunchEntries.isPublicEntry(match.activityInfo) && pkg.equals(match.activityInfo.packageName)) {
                    return AppLaunchEntries.component(match.activityInfo).flattenToString();
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // Apps without an accessible launcher keep the normal entry route.
        }
        return null;
    }

    private void enter() {
        CornerEntryPolicy.Target expected = target;
        CornerWindowGuard observer = guard;
        CornerWindowGuard.Window window = armedWindow;
        detach();
        if (launching || closed) return;
        launching = true;
        int expectedRotation = rotation;
        new Thread(() -> {
            try {
                Display display = displays.getDisplay(0);
                if (expected.equals(foreground(display)) && display.getRotation() == expectedRotation
                        && (observer == null || observer.current() == window) && !closed) {
                    HotReturnResult outcome = hotReturn != null
                            ? hotReturn.apply(expected)
                            : HotReturnResult.FALLBACK_UNMOVED;
                    if (outcome == HotReturnResult.HANDLED) return;
                    String component = launchComponent(expected);
                    Display currentDisplay = displays.getDisplay(0);
                    if (outcome == HotReturnResult.FALLBACK_MOVED) {
                        if (closed || currentDisplay == null
                                || currentDisplay.getState() != Display.STATE_ON
                                || (boolean) isLocked.invoke(wm)) {
                            return;
                        }
                    } else if (!expected.equals(foreground(currentDisplay))
                            || currentDisplay.getRotation() != expectedRotation
                            || (observer != null && observer.current() != window)
                            || closed) {
                        return;
                    }
                    ArrayList<String> command = new ArrayList<>(Arrays.asList(
                            "/system/bin/am", "start", "--user", "0",
                            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                            "--ez", MainActivity.EXTRA_DESKTOP_GESTURE, "true",
                            "-n", BuildConfig.APPLICATION_ID + "/cn.paperfly.workbench.MainActivity"));
                    // The owner may be frozen until am start. Let it pull this entry once awake.
                    String ticket = entry.prepare(component, SystemClock.elapsedRealtime());
                    if (ticket != null) Collections.addAll(command, "-f",
                            Integer.toString(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                            "--es", MainActivity.EXTRA_GESTURE_TICKET, ticket);
                    WorkbenchService.runWithTimeout(2, command.toArray(new String[0]));
                }
            } catch (Exception ignored) {
                // A failed launch must not leave the next desktop visit disabled.
            } finally {
                handler.post(() -> {
                    launching = false;
                    reconcile();
                });
            }
        }, "desktop-entry").start();
    }
}
