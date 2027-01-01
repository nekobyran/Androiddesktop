package cn.paperfly.workbench;

/** Converts vertical wheel deltas into bounded, app-local finger strokes. */
final class TouchScrollGesture {
    interface Sink {
        /** Returns the display that accepted DOWN, or -1 on failure. */
        int down(float y);
        boolean move(float y);
        void cancel(float y);
    }

    private final Sink sink;
    private float min, max, anchor, pixelsPerTick, slop, y;
    private boolean pressed, interrupted, wheelSeen;
    // Cancelling a stroke releases its finger, but does not undo the focus change from DOWN.
    private int touchedDisplay = -1;

    TouchScrollGesture(Sink sink) { this.sink = sink; }

    // Latch the route before synchronous dispatch. A callback may end the gesture,
    // in which case no returning stack frame should re-latch the old wheel stream.
    boolean beginWheel(float horizontal, float vertical) {
        if (wheelSeen) return false;
        wheelSeen = true;
        return Math.abs(vertical) > Math.abs(horizontal);
    }

    boolean start(float cursorY, int top, int bottom, int densityDpi) {
        if (interrupted || pressed || !(cursorY >= top && cursorY < bottom) || densityDpi <= 0) return false;
        float dp = densityDpi / 160f;
        // Start beyond Android's usual 8 dp touch slop, including for a slow first tick.
        slop = 10f * dp;
        pixelsPerTick = 48f * dp;
        min = top + 1f;
        max = bottom - 2f;
        if (max - min < 4f * slop) return false;
        anchor = Math.max(min, Math.min(max, cursorY));
        return true;
    }

    boolean advance(float ticks) {
        if (interrupted || !Float.isFinite(ticks)) return false;
        if (ticks == 0f) return true;
        float delta = pixelsPerTick * ticks;
        if (pressed && (y + delta < min || y + delta > max)) cancel();
        if (!pressed) {
            // Reserve room in the requested direction, even with the cursor against an edge.
            float room = Math.max(2f * slop, (max - min) * .45f);
            y = delta < 0 ? Math.max(anchor, min + room) : Math.min(anchor, max - room);
            int display = sink.down(y);
            if (display <= 0) return false;
            touchedDisplay = display;
            pressed = true;
            // ScrollView can consume the entire first MOVE when it intercepts a child.
            // Cross slop separately so a one-tick swipe still has its full travel.
            y += Math.copySign(slop, delta);
            if (!sink.move(y)) {
                cancel();
                return false;
            }
        }
        y = Math.max(min, Math.min(max, y + delta));
        if (sink.move(y)) return true;
        cancel();
        return false;
    }

    boolean interrupted() { return interrupted; }

    void interrupt() {
        cancel();
        interrupted = true;
    }

    /** Only the physical gesture's end (including any momentum) consumes the focus record. */
    int end() {
        cancel();
        interrupted = wheelSeen = false;
        int display = touchedDisplay;
        touchedDisplay = -1;
        return display;
    }

    void cancel() {
        if (!pressed) return;
        pressed = false;
        // The pad already provides momentum. UP could add a second fling or activate a cover.
        sink.cancel(y);
    }
}
