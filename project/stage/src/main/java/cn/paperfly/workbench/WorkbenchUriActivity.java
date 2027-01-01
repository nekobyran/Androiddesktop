package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Translucent, no-history trampoline for external paperfly:// URL scheme actions.
 * Validates against WorkbenchUriPolicy's strict whitelist, issues a process-local one-shot
 * token via WorkbenchUriDispatch, and dispatches directly to an active/retained StageActivity
 * without restarting it, or falls back to MainActivity on cold start.
 */
public final class WorkbenchUriActivity extends Activity {
    private static final long CURRENT_PROBE_TIMEOUT_MS = 600L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor PROBE_EXECUTOR = new ThreadPoolExecutor(
            0, 1, 15L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private static final AtomicInteger ROUTE_GENERATION = new AtomicInteger();
    private static final AtomicReference<Future<?>> ACTIVE_PROBE = new AtomicReference<>();

    private final AtomicBoolean routed = new AtomicBoolean(false);
    private Runnable timeoutTask;
    private long receivedAtUptimeMs;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            finishQuietly();
            return;
        }
        receivedAtUptimeMs = SystemClock.uptimeMillis();
        Intent intent = getIntent();
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            finishQuietly();
            return;
        }
        String rawUri = intent.getDataString();
        WorkbenchUriPolicy.ParseResult parsed = WorkbenchUriPolicy.parse(rawUri);
        if (!parsed.ok()) {
            Toast.makeText(this, parsed.error, Toast.LENGTH_SHORT).show();
            finishQuietly();
            return;
        }
        // Every valid incoming URL supersedes any in-flight open-current probe.
        final int generation = beginRouteGeneration();
        WorkbenchUriPolicy.Command command = parsed.command;
        String referrerPackage = resolveReferrerPackage();

        if (command.action == WorkbenchUriPolicy.Action.WORKSPACE) {
            if (StageActivity.hasRetained()) {
                dispatchToRetainedStage(command, referrerPackage, null, false);
            } else {
                forwardToColdStart(command, referrerPackage, null, false);
            }
            finishQuietly();
            return;
        }

        if (command.action == WorkbenchUriPolicy.Action.HOME) {
            if (StageActivity.hasRetained()) {
                dispatchToRetainedStage(command, referrerPackage, null, false);
            } else {
                startActivity(new Intent(this, MainActivity.class)
                        .putExtra(MainActivity.EXTRA_SHOW_HOME, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
            finishQuietly();
            return;
        }

        if (command.action == WorkbenchUriPolicy.Action.OPEN) {
            if (!StageActivity.resumeRetained(this)) {
                startActivity(new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            }
            finishQuietly();
            return;
        }

        if (command.action == WorkbenchUriPolicy.Action.OPEN_CURRENT) {
            if (StageActivity.isForegroundRetained()) {
                Toast.makeText(this, "已在纸飞工作台中", Toast.LENGTH_SHORT).show();
                finishQuietly();
                return;
            }
            IWorkbenchService service = BridgeState.service();
            if (service != null) {
                // Capture display 0's current foreground app before StageActivity resumes and
                // reclaims any retained background tasks off display 0.
                probeCurrentAndDispatch(this, generation, service, command, referrerPackage);
                return;
            }
            if (StageActivity.hasRetained()) {
                dispatchToRetainedStage(command, referrerPackage, null, false);
            } else {
                forwardToColdStart(command, referrerPackage, null, true);
            }
            finishQuietly();
            return;
        }

        if (StageActivity.hasRetained()) {
            dispatchToRetainedStage(command, referrerPackage, null, false);
        } else {
            forwardToColdStart(command, referrerPackage, null, false);
        }
        finishQuietly();
    }

    private static int beginRouteGeneration() {
        int next = ROUTE_GENERATION.incrementAndGet();
        Future<?> previous = ACTIVE_PROBE.getAndSet(null);
        if (previous != null && !previous.isDone()) previous.cancel(false);
        return next;
    }

    private static void probeCurrentAndDispatch(WorkbenchUriActivity activity,
                                                int generation,
                                                IWorkbenchService service,
                                                WorkbenchUriPolicy.Command command,
                                                String referrerPackage) {
        final WeakReference<WorkbenchUriActivity> hostRef = new WeakReference<>(activity);
        Runnable timeout = () -> {
            WorkbenchUriActivity host = hostRef.get();
            if (host != null) host.completeOpenCurrent(generation, command, referrerPackage, null);
        };
        activity.timeoutTask = timeout;
        MAIN.postDelayed(timeout, CURRENT_PROBE_TIMEOUT_MS);

        Future<?> submitted = PROBE_EXECUTOR.submit(() -> {
            if (generation != ROUTE_GENERATION.get() || hostRef.get() == null) return;
            String resolved = null;
            try {
                Bundle result = service.recentApplications();
                if (result != null && result.getBoolean("success")) {
                    List<String> components = result.getStringArrayList("components");
                    resolved = WorkbenchUriPolicy.pickCurrentComponent(components, referrerPackage);
                }
            } catch (Exception | LinkageError ignored) {
                // Handled conservatively in completeOpenCurrent.
            }
            if (generation != ROUTE_GENERATION.get()) return;
            final String component = resolved;
            MAIN.post(() -> {
                WorkbenchUriActivity host = hostRef.get();
                if (host != null) host.completeOpenCurrent(generation, command, referrerPackage, component);
            });
        });
        ACTIVE_PROBE.set(submitted);
    }

    private void completeOpenCurrent(int generation,
                                     WorkbenchUriPolicy.Command command,
                                     String referrerPackage,
                                     String resolvedComponent) {
        if (generation != ROUTE_GENERATION.get()) {
            finishQuietly();
            return;
        }
        if (!routed.compareAndSet(false, true)) return;
        if (timeoutTask != null) MAIN.removeCallbacks(timeoutTask);
        if (isDestroyed() || isFinishing()) return;
        if (StageActivity.hasRetained()) {
            // Never fall back to a post-reclaim MRU lookup after StageActivity pulls tasks off display 0.
            dispatchToRetainedStage(command, referrerPackage, resolvedComponent, false);
        } else {
            forwardToColdStart(command, referrerPackage, resolvedComponent, resolvedComponent == null);
        }
        finishQuietly();
    }

    private void dispatchToRetainedStage(WorkbenchUriPolicy.Command command,
                                         String referrerPackage,
                                         String resolvedComponent,
                                         boolean allowDeferredCurrentLookup) {
        boolean foreground = StageActivity.isForegroundRetained();
        String token = WorkbenchUriDispatch.shared().issue(
                command, referrerPackage, resolvedComponent, allowDeferredCurrentLookup, receivedAtUptimeMs);
        StageActivity.queueUriToken(token);
        if (!foreground) {
            StageActivity.resumeRetained(this);
        }
    }

    private void forwardToColdStart(WorkbenchUriPolicy.Command command,
                                    String referrerPackage,
                                    String resolvedComponent,
                                    boolean allowDeferredCurrentLookup) {
        String token = WorkbenchUriDispatch.shared().issue(
                command, referrerPackage, resolvedComponent, allowDeferredCurrentLookup, receivedAtUptimeMs);
        Intent launch = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_URI_TOKEN, token);
        startActivity(launch);
    }

    private String resolveReferrerPackage() {
        try {
            Uri referrer = getReferrer();
            if (referrer != null && "android-app".equals(referrer.getScheme())) {
                String host = referrer.getHost();
                if (WorkbenchUriPolicy.isValidPackageName(host)) return host;
            }
        } catch (RuntimeException ignored) {}
        return null;
    }

    private void finishQuietly() {
        finish();
        overridePendingTransition(0, 0);
    }

    @Override protected void onDestroy() {
        if (timeoutTask != null) MAIN.removeCallbacks(timeoutTask);
        super.onDestroy();
    }
}
