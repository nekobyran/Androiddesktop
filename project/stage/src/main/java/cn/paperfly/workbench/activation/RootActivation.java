package cn.paperfly.workbench.activation;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserHandle;

import cn.paperfly.workbench.ActivationHost;
import cn.paperfly.workbench.activation.RootActivationPolicy.Result;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Starts only the built-in helper, using an explicit or previously verified Root authorization. */
public final class RootActivation {
    public interface Listener { void changed(Snapshot state); }

    public static final class Snapshot {
        public final boolean busy, successful, automatic;
        public final String message;

        private Snapshot(Result result, boolean automatic) {
            busy = result == Result.RUNNING;
            successful = result == Result.SUCCESS;
            this.automatic = automatic;
            message = result == null ? "" : result.message;
        }
    }

    private static final long LAUNCH_TIMEOUT_MS = 15000;
    private static final long ATTACH_TIMEOUT_MS = 12000;
    private static final long STABILITY_MS = 600;
    private static final long POLL_MS = 100;
    private static final String[] SU_COMMANDS = {"su", "/system/bin/su", "/system/xbin/su", "/sbin/su"};
    private static RootActivation instance;

    public static synchronized RootActivation get(Context context) {
        if (instance == null) instance = new RootActivation(context.getApplicationContext());
        return instance;
    }

    public static boolean supported() {
        boolean primaryUser = android.os.Process.myUserHandle().equals(UserHandle.getUserHandleForUid(0));
        return RootActivationPolicy.supported(Build.VERSION.SDK_INT, primaryUser);
    }

    private static final class Attempt {
        final UUID request = UUID.randomUUID();
        final boolean automatic;
        volatile boolean canceled;

        Attempt(boolean automatic) { this.automatic = automatic; }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<Listener> listeners = new HashSet<>();
    private final RootActivationPolicy policy = new RootActivationPolicy();
    private final SharedPreferences preferences;
    private final SharedPreferences diagnosticsPreferences;
    private final ActivationDiagnostics diagnostics;
    private Attempt attempt;
    private Snapshot snapshot = new Snapshot(null, false);

    private RootActivation(Context context) {
        preferences = context.getSharedPreferences("root_activation", Context.MODE_PRIVATE);
        diagnosticsPreferences = context.getSharedPreferences("wireless_activation", Context.MODE_PRIVATE);
        diagnostics = ActivationDiagnostics.get(context);
    }

    public Snapshot snapshot() { return snapshot; }
    public void observe(Listener listener) { listeners.add(listener); }
    public void unobserve(Listener listener) { listeners.remove(listener); }
    public boolean autoEnabled() { return preferences.getBoolean("auto", true); }
    public void setAutoEnabled(boolean enabled) { preferences.edit().putBoolean("auto", enabled).apply(); }

    public boolean activate() { return start(false); }

    public boolean activateAutomatically() {
        return supported() && policy.canStartAutomatically(autoEnabled(), preferences.getBoolean("verified", false),
                ActivationHost.ready()) && start(true);
    }

    private boolean start(boolean automatic) {
        if (!supported() || attempt != null || !ActivationAttempt.acquire()) return false;
        Attempt next = new Attempt(automatic);
        if (!ActivationHost.beginRoot(next.request)) {
            ActivationAttempt.release();
            return false;
        }
        attempt = next;
        if (automatic) policy.automaticStarted();
        diagnostics.record("root begin automatic=" + automatic);
        publish(Result.RUNNING, automatic);
        worker.execute(() -> run(next));
        return true;
    }

    public void cancel() {
        if (attempt == null) return;
        attempt.canceled = true;
        ActivationHost.cancelRoot(attempt.request);
    }

    private void run(Attempt current) {
        Result result;
        IBinder candidate = null;
        try {
            result = launch(current);
            if (result == null) {
                diagnostics.record("root waiting for binder");
                candidate = awaitCandidate(current);
                result = candidate == null ? Result.NO_SERVICE : Result.SUCCESS;
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            result = Result.CANCELED;
        } catch (RuntimeException failed) {
            result = Result.START_FAILED;
        }
        Result completed = result;
        IBinder verified = candidate;
        main.post(() -> finish(current, completed, verified));
    }

    private Result launch(Attempt current) throws InterruptedException {
        if (current.canceled) return Result.CANCELED;
        Process process;
        try {
            process = startSu(ActivationHost.rootStartupCommand(current.request));
        } catch (IOException unavailable) {
            return Result.SU_UNAVAILABLE;
        }
        try {
            long deadline = SystemClock.elapsedRealtime() + LAUNCH_TIMEOUT_MS;
            while (!current.canceled) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) return Result.TIMED_OUT;
                if (process.waitFor(Math.min(remaining, POLL_MS), TimeUnit.MILLISECONDS)) {
                    return RootActivationPolicy.launchFailure(process.exitValue());
                }
            }
            return Result.CANCELED;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            try { process.getOutputStream().close(); } catch (IOException ignored) { }
        }
    }

    private static Process startSu(String command) throws IOException {
        IOException unavailable = new IOException("No accessible su executable");
        for (String executable : SU_COMMANDS) {
            try {
                return new ProcessBuilder(executable, "-c", command)
                        .redirectErrorStream(true).redirectOutput(new File("/dev/null")).start();
            } catch (IOException error) {
                unavailable = error;
            }
        }
        throw unavailable;
    }

    private IBinder awaitCandidate(Attempt current) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + ATTACH_TIMEOUT_MS;
        IBinder candidate = null;
        long stableSince = 0;
        while (!current.canceled && !ActivationHost.ready()) {
            long now = SystemClock.elapsedRealtime();
            IBinder incoming = ActivationHost.rootCandidate(current.request);
            if (incoming != null && incoming.pingBinder()) {
                if (incoming != candidate) {
                    candidate = incoming;
                    stableSince = now;
                }
                if (now - stableSince >= STABILITY_MS) return candidate;
            } else candidate = null;
            if (now >= deadline) break;
            Thread.sleep(Math.min(POLL_MS, deadline - now));
        }
        return null;
    }

    private void finish(Attempt current, Result result, IBinder verified) {
        if (current.canceled) result = Result.CANCELED;
        else if (ActivationHost.ready()) result = Result.ALREADY_CONNECTED;
        else if (result == Result.SUCCESS) {
            try {
                if (!ActivationHost.confirmRoot(current.request, verified)) result = Result.NO_SERVICE;
            } catch (RemoteException detached) {
                result = Result.NO_SERVICE;
            }
        }
        ActivationHost.cancelRoot(current.request);
        attempt = null;
        ActivationAttempt.release();
        diagnostics.record("root result=" + result.name());
        if (result == Result.SUCCESS) {
            preferences.edit().putBoolean("verified", true).apply();
            diagnosticsPreferences.edit().putString("method", "root").putInt("service_uid", 0)
                    .putLong("activated_at", System.currentTimeMillis()).remove("adb_connection_closed").apply();
        }
        publish(result, current.automatic);
    }

    private void publish(Result result, boolean automatic) {
        snapshot = new Snapshot(result, automatic);
        for (Listener listener : new ArrayList<>(listeners)) listener.changed(snapshot);
    }
}
