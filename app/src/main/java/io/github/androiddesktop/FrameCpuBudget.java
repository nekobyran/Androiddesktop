package io.github.androiddesktop;

import android.os.Debug;
import android.os.SystemClock;
import java.util.concurrent.TimeUnit;

/** Paces one frame worker using its own CPU clock. Each unit completes before any wait. */
final class FrameCpuBudget {
    private volatile int percent = 100;
    private volatile int generation;
    private volatile long eligibleAtNanos;
    private volatile long chargedCpuNanos;
    private int workGeneration;
    private long startedAtNanos;
    private long startedCpuNanos = -1;

    synchronized void setPercent(int next) {
        if (percent == next) return;
        percent = next;
        eligibleAtNanos = 0;
        generation++;
        notifyAll();
    }

    int percent() { return percent; }
    long chargedCpuMicros() { return chargedCpuNanos / 1_000; }

    void beginWork() {
        workGeneration = generation;
        int rate = percent;
        if (rate > 0 && rate < 100) {
            startedAtNanos = SystemClock.elapsedRealtimeNanos();
            startedCpuNanos = threadCpuNanos();
        } else {
            startedCpuNanos = -1;
        }
    }

    void finishWork() {
        if (startedCpuNanos < 0) return;
        long used = threadCpuNanos() - startedCpuNanos;
        synchronized (this) {
            if (workGeneration != generation) return;
            chargedCpuNanos += used;
            eligibleAtNanos = startedAtNanos + used * 100 / percent;
        }
    }

    long remainingNanos() {
        long deadline = eligibleAtNanos;
        return deadline == 0 ? 0 : Math.max(0, deadline - SystemClock.elapsedRealtimeNanos());
    }

    void awaitNextWork() throws InterruptedException {
        if (remainingNanos() == 0) return;
        synchronized (this) {
            long remaining;
            while ((remaining = remainingNanos()) > 0) {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
        }
    }

    private static long threadCpuNanos() {
        long nanos = Debug.threadCpuTimeNanos();
        return nanos >= 0 ? nanos : TimeUnit.MILLISECONDS.toNanos(SystemClock.currentThreadTimeMillis());
    }
}
