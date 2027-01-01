package cn.paperfly.workbench;

/**
 * Pure-Java 4-finger pinch/spread state machine for ColorOS-style Open Canvas Overview.
 * Zero allocations on the touch hot path; inactive whenever fewer than 4 pointers are down.
 */
final class OpenCanvasPinchGesture {
    enum Result { NONE, PINCH_IN, SPREAD_OUT }

    private static final float PINCH_IN_RATIO = 0.80f;
    private static final float SPREAD_OUT_RATIO = 1.22f;
    private static final float MIN_DELTA_DP = 28f;

    private final float minDeltaPx;
    private boolean tracking;
    private boolean triggered;
    private float startRadius;

    OpenCanvasPinchGesture(float density) {
        this.minDeltaPx = Math.max(1f, MIN_DELTA_DP * density);
    }

    boolean isActive() {
        return tracking;
    }

    void reset() {
        tracking = false;
        triggered = false;
        startRadius = 0f;
    }

    /**
     * Updates the detector with current active pointer coordinates (first {@code count} entries).
     * Returns {@link Result#PINCH_IN} or {@link Result#SPREAD_OUT} at most once per gesture.
     */
    Result update(int count, float[] xs, float[] ys) {
        if (count < 4) {
            reset();
            return Result.NONE;
        }
        float radius = averageRadius(count, xs, ys);
        if (!tracking) {
            tracking = true;
            triggered = false;
            startRadius = Math.max(1f, radius);
            return Result.NONE;
        }
        if (triggered) return Result.NONE;
        float delta = radius - startRadius;
        if (radius <= startRadius * PINCH_IN_RATIO && -delta >= minDeltaPx) {
            triggered = true;
            return Result.PINCH_IN;
        }
        if (radius >= startRadius * SPREAD_OUT_RATIO && delta >= minDeltaPx) {
            triggered = true;
            return Result.SPREAD_OUT;
        }
        return Result.NONE;
    }

    static float averageRadius(int count, float[] xs, float[] ys) {
        if (count <= 0) return 0f;
        float cx = 0f, cy = 0f;
        for (int i = 0; i < count; i++) {
            cx += xs[i];
            cy += ys[i];
        }
        cx /= count;
        cy /= count;
        float sum = 0f;
        for (int i = 0; i < count; i++) {
            float dx = xs[i] - cx;
            float dy = ys[i] - cy;
            sum += (float) Math.hypot(dx, dy);
        }
        return sum / count;
    }
}
