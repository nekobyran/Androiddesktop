package cn.paperfly.workbench;

/**
 * One cold promotion. Opening the task and latching a buffer do not prove the
 * buffer contains app pixels. The launch queue can proceed independently.
 */
final class ColdCardHandoff {
    static final int MAX_PROBES = 3;
    static final int PROBE_EDGE = 16;
    static final long TIMEOUT_MS = 250L;

    private int attempts;
    private int sampledFrame;
    private boolean inFlight;
    // Only the worker reads this flag off the UI thread, before allocating a copy.
    private volatile boolean waiting = true;
    private int fallbackFrame = -1;

    boolean started() { return attempts != 0; }
    boolean waiting() { return waiting; }
    void cancel() { waiting = false; }

    // Never poll a static surface or queue copies behind an outstanding one.
    boolean beginProbe(int frames) {
        if (!waiting || inFlight || frames <= sampledFrame || attempts >= MAX_PROBES) return false;
        sampledFrame = frames;
        attempts++;
        inFlight = true;
        return true;
    }

    // On a miss the caller rechecks the current frame count, including frames
    // delivered while the worker owned the copy.
    boolean finishProbe(boolean hasContent) {
        if (!waiting || !inFlight) return false;
        inFlight = false;
        if (hasContent) waiting = false;
        return hasContent;
    }

    // A black static app or unsupported copy must not get stuck behind a
    // thumbnail. Blend that buffer over the card until a later frame replaces it.
    boolean expire(int frames) {
        if (!waiting || !started()) return false;
        waiting = false;
        fallbackFrame = frames;
        return true;
    }

    boolean replacedFallback(int frames) { return fallbackFrame >= 0 && frames > fallbackFrame; }
}
