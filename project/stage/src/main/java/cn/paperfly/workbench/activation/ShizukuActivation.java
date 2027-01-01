package cn.paperfly.workbench.activation;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;
import android.os.UserHandle;
import android.widget.Toast;

import cn.paperfly.workbench.ActivationHost;
import cn.paperfly.workbench.BuildConfig;
import cn.paperfly.workbench.ShizukuWorkbenchService;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import rikka.shizuku.Shizuku;

/** Process-scoped Shizuku activation. All connection transitions run on the main thread. */
public final class ShizukuActivation {

    public enum State {
        NOT_DETECTED, NOT_RUNNING, UNSUPPORTED, NEEDS_PERMISSION, PERMISSION_DENIED,
        READY, CONNECTING, CONNECTED, FAILED, IN_USE
    }

    @SuppressLint("StaticFieldLeak") // The singleton holds only the application Context.
    private static ShizukuActivation instance;

    public static ShizukuActivation get(Context context) {
        if (instance == null) instance = new ShizukuActivation(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SharedPreferences preferences;
    private final ActivationDiagnostics diagnostics;
    private final Shizuku.UserServiceArgs serviceArgs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<Runnable> listeners = new LinkedHashSet<>();
    private final Runnable connectTimeout = () -> fail(State.FAILED, "timeout");
    private int nextPermissionRequest;
    private Binding binding;
    private Binding connected;
    private final ShizukuRecovery<IBinder> recovery = new ShizukuRecovery<>();
    private IBinder stopping;
    private boolean ownsStopSlot;
    private State failure;

    private ShizukuActivation(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("shizuku_activation", Context.MODE_PRIVATE);
        diagnostics = ActivationDiagnostics.get(context);
        // Non-daemon is tied to this App process. Home retention keeps the same process and Binder.
        serviceArgs = new Shizuku.UserServiceArgs(new ComponentName(context, ShizukuWorkbenchService.class))
                .daemon(false)
                .processNameSuffix("shizuku_workbench")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE);
        Shizuku.addBinderReceivedListenerSticky(this::managerChanged, main);
        Shizuku.addBinderDeadListener(this::managerChanged, main);
        Shizuku.addRequestPermissionResultListener(this::permissionResult, main);
        ActivationHost.observe(this::bridgeChanged);
    }

    private final class Binding implements ServiceConnection {
        final UUID request = UUID.randomUUID();
        final IBinder manager = Shizuku.getBinder();
        final int permissionRequest = ++nextPermissionRequest;
        boolean requestedBind;
        IBinder helper;
        Consumer<Boolean> recoveryResult;

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            main.post(() -> acceptHelper(this, binder));
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            main.post(() -> {
                if (this == binding) fail(State.FAILED, "service_disconnected");
                if (this == connected) bridgeChanged();
            });
        }
    }

    public void addListener(Runnable listener) { listeners.add(listener); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }
    public boolean isActivating() { return binding != null; }

    public boolean rootRequiresAndroid14() {
        try {
            return Shizuku.pingBinder() && Shizuku.getUid() == 0 && Build.VERSION.SDK_INT < 34;
        } catch (RuntimeException disconnected) {
            return false;
        }
    }

    public State state() {
        if (binding != null || stopping != null) return State.CONNECTING;
        if (ActivationHost.shizukuReady()) return State.CONNECTED;
        if (ActivationHost.ready()) return State.IN_USE;
        State available = availability();
        if (failure == State.FAILED && available == State.READY) return failure;
        return available;
    }

    private State availability() {
        boolean alive = binderAlive();
        // Compatible managers (for example Stellar) deliver the same binder through our provider.
        boolean knownManager = !alive && !installedManagers(context).isEmpty();
        if (!ShizukuAccess.detected(knownManager, alive)) return State.NOT_DETECTED;
        if (!primaryUser()) return State.UNSUPPORTED;
        try {
            if (!alive) return State.NOT_RUNNING;
            if (!ShizukuAccess.supported(Shizuku.getVersion(), Shizuku.getUid(),
                    Build.VERSION.SDK_INT, true)) return State.UNSUPPORTED;
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return State.READY;
            if (failure == State.PERMISSION_DENIED || Shizuku.shouldShowRequestPermissionRationale()) {
                return State.PERMISSION_DENIED;
            }
            return State.NEEDS_PERMISSION;
        } catch (RuntimeException disconnected) {
            return State.NOT_RUNNING;
        }
    }

    private static boolean binderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (RuntimeException disconnected) {
            return false;
        }
    }

    /** All installed known Shizuku-compatible managers, official Shizuku first. */
    public static java.util.List<String> installedManagers(Context context) {
        PackageManager packages = context.getPackageManager();
        java.util.List<String> installed = new ArrayList<>();
        for (String name : ShizukuAccess.MANAGER_PACKAGES) {
            try {
                packages.getPackageInfo(name, 0);
                installed.add(name);
            } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
                // An invisible or restricted package does not rule out a compatible service.
            }
        }
        return installed;
    }

    static boolean usingSui() {
        return rikka.sui.Sui.isSui();
    }

    static boolean primaryUser() {
        return Process.myUserHandle().equals(UserHandle.getUserHandleForUid(0));
    }

    public void activate() {
        State current = state();
        if (current == State.READY || current == State.FAILED || current == State.NEEDS_PERMISSION) {
            if (!start(current == State.NEEDS_PERMISSION)) {
                Toast.makeText(context, "已有激活操作正在处理，请稍候", Toast.LENGTH_SHORT).show();
            }
        }
    }

    /** Reuse the desktop's existing grant without starting any permission UI. */
    public boolean connectAuthorizedDesktop() {
        State current = state();
        return current == State.CONNECTING ||
                ((current == State.READY || current == State.FAILED) && start(false));
    }

    public boolean activateAutomatically() {
        return preferences.getBoolean("auto", true) && state() == State.READY && start(false);
    }

    private boolean start(boolean requestPermission) {
        return start(requestPermission, null, null);
    }

    /** Called only when the foreground stage has actually lost its original service. */
    public static boolean recoverInterrupted(IBinder lost, Consumer<Boolean> result) {
        ShizukuActivation self = instance;
        if (self == null || lost == null || lost.isBinderAlive() || result == null) return false;
        IBinder manager = Shizuku.getBinder();
        if (!self.recovery.claim(manager, lost) || !self.preferences.getBoolean("auto", false)
                || self.state() != State.READY) return false;
        // Death recipients and ServiceConnection callbacks need not arrive in the same order.
        if (self.connected != null && self.connected.helper == lost) self.bridgeChanged();
        return self.start(false, manager, result);
    }

    private boolean start(boolean requestPermission, IBinder owner, Consumer<Boolean> recoveryResult) {
        if (!ActivationAttempt.acquire()) return false;
        Binding next = new Binding();
        if (ActivationHost.ready() || (owner != null && owner != next.manager) || !binderAlive()) {
            ActivationAttempt.release();
            return false;
        }
        next.recoveryResult = recoveryResult;
        binding = next;
        failure = null;
        if (requestPermission) {
            main.postDelayed(connectTimeout, 60000);
            try {
                Shizuku.requestPermission(next.permissionRequest);
            } catch (RuntimeException error) {
                fail(State.FAILED, "permission_request_failed");
            }
        } else {
            bind(next);
        }
        publish();
        return true;
    }

    private void permissionResult(int request, int result) {
        Binding current = binding;
        if (current == null || current.permissionRequest != request || current.requestedBind) return;
        if (current.manager != Shizuku.getBinder()) {
            fail(State.FAILED, "manager_changed");
        } else if (result == PackageManager.PERMISSION_GRANTED) {
            bind(current);
        } else {
            fail(State.PERMISSION_DENIED, "permission_denied");
        }
    }

    private void bind(Binding current) {
        if (!ActivationHost.beginShizuku(current.request)) {
            fail(State.FAILED, "helper_already_active");
            return;
        }
        main.removeCallbacks(connectTimeout);
        main.postDelayed(connectTimeout, 10000);
        current.requestedBind = true;
        try {
            Shizuku.bindUserService(serviceArgs, current);
        } catch (RuntimeException error) {
            fail(State.FAILED, "bind_failed");
        }
    }

    private void acceptHelper(Binding current, IBinder helper) {
        if (binding != current || current.manager != Shizuku.getBinder()) return;
        int uid;
        try {
            uid = Shizuku.getUid();
            if (!ActivationHost.attachShizuku(current.request, helper)) {
                fail(State.FAILED, "attach_rejected");
                return;
            }
        } catch (RemoteException | RuntimeException error) {
            fail(State.FAILED, "attach_failed");
            return;
        }
        current.helper = helper;
        connected = current;
        recovery.attached(current.manager, helper, current.recoveryResult != null);
        finishBinding();
        preferences.edit().putBoolean("auto", true).apply();
        context.getSharedPreferences("wireless_activation", Context.MODE_PRIVATE).edit()
                .putString("method", "shizuku").putInt("service_uid", uid)
                .putLong("activated_at", System.currentTimeMillis()).remove("adb_connection_closed").apply();
        diagnostics.record("shizuku attached uid=" + uid);
        publish();
    }

    private void fail(State result, String reason) {
        Binding current = binding;
        if (current == null) return;
        failure = result;
        diagnostics.record("shizuku " + reason);
        if (current.requestedBind) unbind(current, true);
        ActivationHost.cancelShizuku(current.request);
        finishBinding();
        publish();
    }

    private void finishBinding() {
        Binding current = binding;
        Consumer<Boolean> result = current.recoveryResult;
        current.recoveryResult = null;
        binding = null;
        main.removeCallbacks(connectTimeout);
        ActivationAttempt.release();
        if (result != null) main.post(() -> result.accept(current == connected && current.helper != null
                && current.manager == Shizuku.getBinder() && current.helper == ActivationHost.connectedHelper()));
    }

    private void unbind(Binding current, boolean remove) {
        if (current.manager != Shizuku.getBinder()) return;
        try {
            if (remove) Shizuku.unbindUserService(serviceArgs, current, true);
        } catch (RuntimeException disconnected) {
            diagnostics.record("shizuku remote unbind failed");
        } finally {
            // 13.1.5 may reach the manager even for remove=false. After manager death
            // the SDK also clears the callback when the UserService Binder dies.
            try {
                if (current.manager == Shizuku.getBinder()) {
                    Shizuku.unbindUserService(serviceArgs, current, false);
                }
            } catch (RuntimeException disconnected) {
                diagnostics.record("shizuku callback unbind failed");
            }
        }
    }

    public void disconnect() {
        IBinder helper = ActivationHost.connectedHelper();
        if (helper == null || stopping != null || !ActivationAttempt.acquire()) return;
        if (ActivationHost.shizukuReady()) preferences.edit().putBoolean("auto", false).apply();
        stop(helper, true);
    }

    private void stop(IBinder helper, boolean explicit) {
        if (stopping != null) return;
        recovery.cancel();
        stopping = helper;
        ownsStopSlot = explicit;
        worker.execute(() -> {
            try {
                ActivationHost.stopHelper(helper);
            } catch (RemoteException | RuntimeException ended) {
                // destroy normally ends the remote process before the transaction replies.
            }
            main.post(this::bridgeChanged);
        });
        main.postDelayed(() -> {
            if (stopping != helper) return;
            bridgeChanged();
            if (stopping != helper) return;
            finishStop();
            diagnostics.record("shizuku channel disconnect timed out");
            if (explicit) Toast.makeText(context, "连接尚未断开，请稍候重试", Toast.LENGTH_LONG).show();
            publish();
        }, 10000);
        publish();
    }

    private void finishStop() {
        stopping = null;
        if (ownsStopSlot) ActivationAttempt.release();
        ownsStopSlot = false;
    }

    private void bridgeChanged() {
        IBinder current = ActivationHost.connectedHelper();
        if (stopping != null && stopping != current) finishStop();
        if (connected != null && connected.helper != current) {
            unbind(connected, false);
            connected = null;
        }
        publish();
    }

    private void managerChanged() {
        IBinder manager = Shizuku.getBinder();
        recovery.managerChanged(manager);
        failure = null;
        if (binding != null && binding.manager != manager) fail(State.FAILED, "manager_changed");
        if (connected != null && connected.manager != manager
                && connected.helper == ActivationHost.connectedHelper()) {
            // Some manager versions leave the UserService running after an abrupt manager exit.
            stop(connected.helper, false);
        }
        publish();
    }

    private void publish() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }
}
