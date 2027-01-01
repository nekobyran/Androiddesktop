package cn.paperfly.workbench;

import cn.paperfly.workbench.model.TrackpadConfig;
import java.util.concurrent.Executor;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;

/** Main-thread producer, serialized helper calls. No touch events or frame callbacks here. */
final class TrackpadPriority {
    private final Executor worker, ui, afterNavigation;
    private final IntUnaryOperator request;
    private final IntConsumer report;
    private int display;
    private boolean attached;
    private volatile int generation;

    TrackpadPriority(Executor worker, Executor ui, Executor afterNavigation,
                     IntUnaryOperator request, IntConsumer report) {
        this.afterNavigation = afterNavigation;
        this.worker = worker;
        this.ui = ui;
        this.request = request;
        this.report = report;
    }

    boolean requested() { return display != ThreeFingerLease.RELEASE; }

    boolean attachSession() {
        if (attached) return false;
        attached = true;
        return true;
    }

    void detachSession() {
        // A replacement workspace can reuse both the Activity token and the physical display.
        attached = false;
        setTarget(ThreeFingerLease.RELEASE);
    }

    void update(int externalId, TrackpadConfig config, boolean foreground, boolean touchpad, boolean covered) {
        int next = attached && externalId > 0 && foreground && touchpad && !covered
                && config.dragPriority && config.preset == TrackpadConfig.Preset.MAC
                ? externalId : ThreeFingerLease.RELEASE;
        setTarget(next);
    }

    private void setTarget(int next) {
        if (display == next) return;
        display = next;
        int ticket = ++generation;
        Runnable send = () -> worker.execute(() -> {
            if (next > 0 && generation != ticket) return;
            int state = request.applyAsInt(next);
            if (state == ThreeFingerLease.RESTORE_PENDING
                    || (next > 0 && state != ThreeFingerLease.PAUSED && state != ThreeFingerLease.ALREADY_OFF)) {
                ui.execute(() -> {
                    if (generation == ticket) report.accept(state);
                });
            }
        });
        // Adjacent dialogs dismiss and reopen on consecutive UI turns. Never delay a release.
        if (next == ThreeFingerLease.RELEASE) send.run();
        else afterNavigation.execute(() -> {
            if (generation == ticket) send.run();
        });
    }
}
