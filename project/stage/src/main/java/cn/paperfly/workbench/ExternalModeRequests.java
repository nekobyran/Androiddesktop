package cn.paperfly.workbench;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Orders the temporary mode and its release on the stage's single display worker. */
final class ExternalModeRequests {
    private final Executor worker, main;
    private volatile int generation;
    private volatile boolean held;
    private boolean pending;

    ExternalModeRequests(Executor worker, Executor main) {
        this.worker = worker;
        this.main = main;
    }

    boolean held() { return held; }
    boolean pending() { return pending; }

    // Submitted on main. Only the worker changes ownership, including when a successful
    // reply becomes stale before main can see it. A queued cancellation then releases it.
    void submit(boolean apply, BooleanSupplier request, Consumer<Boolean> completed) {
        if (!apply && !pending && !held) return;
        int ticket = ++generation;
        pending = true;
        worker.execute(() -> {
            if (apply && ticket != generation) return;
            // A cancelled or unsupported request never acquired a mode to release.
            boolean accepted = (!apply && !held) || request.getAsBoolean();
            if (accepted) held = apply;
            main.execute(() -> {
                if (ticket != generation) return;
                pending = false;
                completed.accept(accepted);
            });
        });
    }
}
