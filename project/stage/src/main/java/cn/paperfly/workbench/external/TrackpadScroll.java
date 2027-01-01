package cn.paperfly.workbench.external;

/** Two-finger travel and momentum in a single wheel stream. Times are input uptime in ms. */
final class TrackpadScroll {
    interface Output { void emit(float horizontal, float vertical); }

    private static final long STOPPED_MS = 75;
    private static final long LIFT_GRACE_MS = 160;
    private static final float MIN_DP_PER_MS = 0.18f;
    private static final float MAX_DP_PER_MS = 3.2f;
    private static final float MAX_TICKS = 32f;
    private static final float MIN_TICK = 0.02f;
    private final float density, pixelsPerTick, dragThreshold;
    private final Output output;
    private float carryX, carryY, vx, vy;
    private long lastMove = -1;
    private boolean waitingForLastFinger;
    private long start, lastFrame;
    private float duration, travelX, travelY, remaining;

    TrackpadScroll(float density, float pixelsPerTick, float dragThreshold, Output output) {
        this.density = Math.max(1f, density);
        this.pixelsPerTick = pixelsPerTick;
        this.dragThreshold = dragThreshold;
        this.output = output;
    }

    void reset() {
        carryX = carryY = vx = vy = duration = 0f;
        lastMove = -1;
        waitingForLastFinger = false;
    }

    boolean running() { return duration > 0f; }

    void move(float dx, float dy, long dt, long now) {
        // A real reversal drops old velocity, but sub-dp lift jitter should not kill a flick.
        boolean reversed = dx * vx + dy * vy < 0f && Math.max(Math.abs(dx), Math.abs(dy)) >= density;
        float blend = lastMove < 0 || dt >= STOPPED_MS || reversed
                ? 1f : dt / (dt + 22f);
        vx += (dx / dt - vx) * blend;
        vy += (dy / dt - vy) * blend;
        if (dx != 0f || dy != 0f) lastMove = now;
        emit(dx / pixelsPerTick, dy / pixelsPerTick, dragThreshold);
    }

    // Start as soon as two-finger motion ends. Waiting for ACTION_UP creates a visible pause
    // when the fingers leave at different times. A finger left resting on the pad brakes it.
    boolean release(long now, boolean horizontal, boolean fingerRemains) {
        if (waitingForLastFinger) {
            if (now - start > LIFT_GRACE_MS) reset();
            else waitingForLastFinger = false;
            return false;
        }
        if (lastMove < 0 || now < lastMove || now - lastMove >= STOPPED_MS) return false;
        lastMove = -1;

        // Keep a nearly vertical flick out of horizontal workspace navigation and vice versa.
        if (Math.abs(vx) < Math.abs(vy) * 0.2f) vx = 0f;
        if (Math.abs(vy) < Math.abs(vx) * 0.2f) vy = 0f;
        if (!horizontal) {
            if (Math.abs(vx) >= Math.abs(vy)) return false;
            vx = 0f;
        }
        if (vx * carryX <= 0f) carryX = 0f;
        if (vy * carryY <= 0f) carryY = 0f;
        float speed = (float) Math.hypot(vx, vy);
        float dpSpeed = speed / density;
        if (dpSpeed < MIN_DP_PER_MS) return false;

        // Velocity falls as (1 - t)^3. Its integral starts at finger speed and ends at rest.
        duration = Math.min(1200f, 160f + 620f * dpSpeed);
        float ticks = Math.min(MAX_TICKS,
                Math.min(dpSpeed, MAX_DP_PER_MS) * density * duration / (4f * pixelsPerTick));
        travelX = vx / speed * ticks;
        travelY = vy / speed * ticks;
        remaining = 1f;
        waitingForLastFinger = fingerRemains;
        start = lastFrame = now;
        return true;
    }

    boolean advance(long now) {
        if (!running()) return false;
        if (now - lastFrame > 100L || (waitingForLastFinger && now - start > LIFT_GRACE_MS)) {
            reset(); // Never deliver a backlog after a suspended or blocked UI thread.
            return false;
        }
        if (now <= lastFrame) return true;
        lastFrame = now;
        float t = Math.max(0f, 1f - (now - start) / duration);
        float next = t * t * t * t;
        float step = remaining - next;
        remaining = next;
        if (next * Math.max(Math.abs(travelX), Math.abs(travelY)) < MIN_TICK) duration = 0f;
        emit(travelX * step, travelY * step, MIN_TICK);
        return running();
    }

    private void emit(float x, float y, float threshold) {
        carryX += x;
        carryY += y;
        if (Math.max(Math.abs(carryX), Math.abs(carryY)) < threshold) return;
        float h = carryX, v = carryY;
        carryX = carryY = 0f;
        output.emit(h, v);
    }
}
