package cn.paperfly.workbench;

/**
 * Pure-Java backoff schedule for foreground activity-layout / IME / cross-app probes.
 * Stays responsive right after interaction or while IME is visible, and backs off while idle
 * to avoid continuous 1 Hz cross-process wakeups when reading or watching video.
 */
final class ActivityProbePolicy {
    static final long ACTIVE_INTERVAL_MS = 1000L;
    static final long WARM_INTERVAL_MS = 3000L;
    static final long IDLE_INTERVAL_MS = 8000L;
    static final long DEEP_IDLE_INTERVAL_MS = 20000L;
    static final long ACTIVE_WINDOW_MS = 5000L;
    static final long WARM_WINDOW_MS = 20000L;
    static final long DEEP_IDLE_WINDOW_MS = 60000L;
    static final long IME_ACTIVE_WINDOW_MS = 10000L;
    static final long IME_WARM_WINDOW_MS = 30000L;

    private long lastActivityMs;
    private boolean initialized;

    void markActive(long nowMs) {
        lastActivityMs = nowMs;
        initialized = true;
    }

    long nextDelayMs(long nowMs, boolean imeVisible) {
        if (!initialized) return ACTIVE_INTERVAL_MS;
        long idleMs = Math.max(0L, nowMs - lastActivityMs);
        if (imeVisible) {
            if (idleMs < IME_ACTIVE_WINDOW_MS) return ACTIVE_INTERVAL_MS;
            if (idleMs < IME_WARM_WINDOW_MS) return WARM_INTERVAL_MS;
            return IDLE_INTERVAL_MS;
        }
        if (idleMs < ACTIVE_WINDOW_MS) return ACTIVE_INTERVAL_MS;
        if (idleMs < WARM_WINDOW_MS) return WARM_INTERVAL_MS;
        if (idleMs < DEEP_IDLE_WINDOW_MS) return IDLE_INTERVAL_MS;
        return DEEP_IDLE_INTERVAL_MS;
    }
}
