package cn.paperfly.workbench;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The caller owns the session monitor. Release it during the producer handoff so unrelated
 * Binder calls can run. Writers must wait before checking the session, including on client death.
 * The swap itself (and any rollback) still runs exclusively under the original monitor.
 */
final class SurfaceHandoff {
    private final Object monitor;
    private final LongSupplier nanoTime;
    private int pendingDisplay = -1;

    SurfaceHandoff(Object monitor) {
        this(monitor, System::nanoTime);
    }

    SurfaceHandoff(Object monitor, LongSupplier nanoTime) {
        this.monitor = monitor;
        this.nanoTime = nanoTime;
    }

    void pause(int display, long elapsedMs) {
        long budget = LiveCanvasPolicy.remainingSurfaceHandoffMs(elapsedMs);
        if (budget == 0) return;
        long deadline = nanoTime.getAsLong() + TimeUnit.MILLISECONDS.toNanos(budget);
        boolean interrupted = false;
        pendingDisplay = display;
        try {
            long remaining;
            while ((remaining = deadline - nanoTime.getAsLong()) > 0) {
                try {
                    TimeUnit.NANOSECONDS.timedWait(monitor, remaining);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        } finally {
            pendingDisplay = -1;
            monitor.notifyAll();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    void awaitIdle() {
        awaitIdle(null);
    }

    void awaitIdle(int[] displays) {
        boolean interrupted = false;
        while (pendingDisplay != -1 && includesPending(displays)) {
            try {
                monitor.wait();
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private boolean includesPending(int[] displays) {
        if (displays == null) return true;
        for (int id : displays) if (id == pendingDisplay) return true;
        return false;
    }
}
