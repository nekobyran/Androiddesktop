package cn.paperfly.workbench;

/** Distinguishes card taps, vertical browsing, direct inward merges and horizontal dismissal. */
final class RailGesture {
    static final int NONE = 0, HORIZONTAL = 1, VERTICAL = 2;
    private static final int VELOCITY_SAMPLES = 12;
    private static final long VELOCITY_WINDOW_MS = 100L;
    private static final long VELOCITY_STALE_MS = 60L;
    private final float slop;
    private final float[] sampleX = new float[VELOCITY_SAMPLES];
    private final float[] sampleY = new float[VELOCITY_SAMPLES];
    private final long[] sampleTime = new long[VELOCITY_SAMPLES];
    private float peakTravel;
    private int outwardY = -1;
    private float startX, startY, lockDx, lockDy;
    private int sampleCount, sampleHead, lockedDirection;
    private boolean hasTimestamps;
    float dx, dy;
    int axis;

    RailGesture(float slop) { this.slop = slop; }

    void begin(float x, float y) { beginInternal(x, y, -1L, false); }

    void begin(float x, float y, long timeMs) { beginInternal(x, y, timeMs, true); }

    void begin(float x, float y, long timeMs, boolean bottomRail) {
        begin(x, y, timeMs);
        outwardY = bottomRail ? 1 : -1;
    }

    private void beginInternal(float x, float y, long timeMs, boolean timed) {
        outwardY = -1;
        startX = x; startY = y;
        dx = dy = peakTravel = 0f;
        lockDx = lockDy = 0f;
        axis = NONE;
        lockedDirection = 0;
        sampleCount = 0;
        sampleHead = 0;
        hasTimestamps = timed;
        if (timed) recordSample(x, y, timeMs);
    }

    void sample(float x, float y, long timeMs) {
        if (hasTimestamps && timeMs >= 0L) recordSample(x, y, timeMs);
    }

    private void recordSample(float x, float y, long timeMs) {
        if (sampleCount > 0) {
            int last = (sampleHead - 1 + VELOCITY_SAMPLES) % VELOCITY_SAMPLES;
            if (timeMs < sampleTime[last]) return;
            if (timeMs == sampleTime[last]) {
                sampleX[last] = x;
                sampleY[last] = y;
                return;
            }
        }
        sampleX[sampleHead] = x;
        sampleY[sampleHead] = y;
        sampleTime[sampleHead] = timeMs;
        sampleHead = (sampleHead + 1) % VELOCITY_SAMPLES;
        if (sampleCount < VELOCITY_SAMPLES) sampleCount++;
    }

    void move(float x, float y) {
        move(x, y, -1L, true, false);
    }

    void move(float x, float y, long timeMs, boolean canScroll, boolean horizontalRail) {
        float previous = axis == HORIZONTAL ? dx : dy;
        dx = x - startX; dy = y - startY;
        if (hasTimestamps && timeMs >= 0L) recordSample(x, y, timeMs);
        if (axis != NONE) {
            // Keep the original merge/scroll lock. Only the current side of the
            // origin contributes to dismissal and its lift-off tolerance.
            float travel = axis == HORIZONTAL ? dx : dy;
            peakTravel = previous * travel <= 0f ? Math.abs(travel) : Math.max(peakTravel, Math.abs(travel));
            return;
        }
        float adx = Math.abs(dx), ady = Math.abs(dy);
        if (Math.max(adx, ady) <= slop) return;
        if (horizontalRail) {
            if (canScroll) {
                if (ady > adx * 1.05f || (Math.hypot(adx, ady) > slop * 2f && ady > adx)) axis = VERTICAL;
                else if (adx > ady * 1.05f || (Math.hypot(adx, ady) > slop * 2f && adx > ady)) axis = HORIZONTAL;
            } else {
                if (ady > slop && ady >= adx * .75f) axis = VERTICAL;
                else if (adx > slop && adx > ady * 1.5f) axis = HORIZONTAL;
            }
        } else {
            if (canScroll) {
                if (adx > ady * 1.05f || (Math.hypot(adx, ady) > slop * 2f && adx > ady)) axis = HORIZONTAL;
                else if (ady > adx * 1.05f || (Math.hypot(adx, ady) > slop * 2f && ady > adx)) axis = VERTICAL;
            } else {
                if (adx > slop && adx >= ady * .75f) axis = HORIZONTAL;
                else if (ady > slop && ady > adx * 1.5f) axis = VERTICAL;
            }
        }
        if (axis == HORIZONTAL) {
            peakTravel = adx;
            lockDx = Math.signum(dx) * Math.min(adx, slop);
            lockedDirection = dx < 0f ? -1 : 1;
        } else if (axis == VERTICAL) {
            peakTravel = ady;
            lockDy = Math.signum(dy) * Math.min(ady, slop);
            lockedDirection = dy < 0f ? -1 : 1;
        }
    }

    float dragDx() { return axis == HORIZONTAL ? dx - lockDx : 0f; }

    float dragDy() { return axis == VERTICAL ? dy - lockDy : 0f; }

    boolean outward(boolean railRight) {
        return axis == HORIZONTAL && (railRight ? dx > 0f : dx < 0f);
    }

    boolean lockedOutward(boolean railRight) {
        return axis == HORIZONTAL && (railRight ? lockedDirection > 0 : lockedDirection < 0);
    }

    boolean outwardVertical() { return axis == VERTICAL && dy * outwardY > 0; }

    boolean lockedOutwardVertical() {
        return axis == VERTICAL && lockedDirection == outwardY;
    }

    float velocityX() { return axisVelocity(sampleX); }

    float velocityY() { return axisVelocity(sampleY); }

    private float axisVelocity(float[] values) {
        if (!hasTimestamps || sampleCount < 2) return 0f;
        int latestIdx = (sampleHead - 1 + VELOCITY_SAMPLES) % VELOCITY_SAMPLES;
        long latestTime = sampleTime[latestIdx];
        float latestVal = values[latestIdx];
        int sign = 0;
        int anchorIdx = latestIdx;
        int prevIdx = latestIdx;
        for (int step = 1; step < sampleCount; step++) {
            int idx = (latestIdx - step + VELOCITY_SAMPLES) % VELOCITY_SAMPLES;
            if (latestTime - sampleTime[idx] > VELOCITY_WINDOW_MS) break;
            float delta = values[prevIdx] - values[idx];
            if (sign == 0) {
                // Measure from the release point so accumulated slow motion still counts.
                delta = latestVal - values[idx];
                if (Math.abs(delta) > slop * .5f) {
                    if (latestTime - sampleTime[prevIdx] > VELOCITY_STALE_MS) return 0f;
                    sign = delta > 0f ? 1 : -1;
                    anchorIdx = idx;
                }
            } else {
                if (delta * sign < -.5f) break;
                anchorIdx = idx;
            }
            prevIdx = idx;
        }
        if (sign == 0 || anchorIdx == latestIdx) return 0f;
        long dt = latestTime - sampleTime[anchorIdx];
        if (dt <= 0L) return 0f;
        return (latestVal - values[anchorIdx]) * 1000f / Math.max(8L, dt);
    }

    private float threshold(float size, float minimum, float available) {
        // A larger tablet preview should not require a proportionally longer finger stroke.
        float distance = Math.max(minimum, Math.min(size * .26f, minimum * 1.5f));
        return Math.min(distance, Math.max(2 * slop, available * .55f));
    }

    private boolean reached(float travel, float threshold) {
        // Keep the haptic commitment through lift-off jitter, but allow a deliberate pull-back.
        return travel >= threshold || (peakTravel >= threshold && peakTravel - travel <= slop
                && travel >= slop * 1.5f);
    }

    private boolean release(float travel, float threshold, float velocity, float minVelocity) {
        if (reached(travel, threshold)) {
            return peakTravel - travel <= slop || minVelocity <= 0f || velocity > -minVelocity;
        }
        return minVelocity > 0f && velocity >= minVelocity
                && travel >= Math.max(slop * 1.5f, threshold * .35f);
    }

    private float horizontalRoom(float left, float right) {
        return dx < 0 ? startX - left : right - startX;
    }

    boolean pastDismiss(float width, float minimum, float left, float right) {
        return axis == HORIZONTAL && reached(Math.abs(dx),
                threshold(width, minimum, horizontalRoom(left, right)));
    }

    boolean dismiss(float width, float minimum, float left, float right) {
        return dismiss(width, minimum, left, right, 0f);
    }

    boolean dismiss(float width, float minimum, float left, float right, float minVelocity) {
        return axis == HORIZONTAL && release(Math.abs(dx),
                threshold(width, minimum, horizontalRoom(left, right)), dx < 0f ? -velocityX() : velocityX(), minVelocity);
    }

    // A drag toward the main card that misses the drop zone retains the original stricter rule.
    boolean dismissMissedMerge(float width, float minimum, float left, float right, float minVelocity) {
        if (axis != HORIZONTAL || dx == 0f) return false;
        float available = horizontalRoom(left, right);
        float distance = Math.min(Math.max(minimum, width * .32f), Math.max(2 * slop, available * .65f));
        float velocity = dx < 0 ? -velocityX() : velocityX();
        if (Math.abs(dx) >= distance) return velocity > -minVelocity;
        return velocity >= minVelocity && Math.abs(dx) >= Math.max(slop * 1.5f,
                Math.min(distance * .45f, available * .45f));
    }

    boolean pastDismissVertical(float height, float minimum, float edge) {
        return outwardVertical() && reached(dy * outwardY, threshold(height, minimum, (edge - startY) * outwardY));
    }

    boolean dismissVertical(float height, float minimum, float edge) {
        return dismissVertical(height, minimum, edge, 0f);
    }

    boolean dismissVertical(float height, float minimum, float edge, float minVelocity) {
        return outwardVertical() && release(dy * outwardY, threshold(height, minimum, (edge - startY) * outwardY),
                velocityY() * outwardY, minVelocity);
    }

    boolean towardMain(boolean railRight) {
        return axis == HORIZONTAL && (railRight ? dx < 0 && lockedDirection <= 0 : dx > 0 && lockedDirection >= 0);
    }

    boolean towardMainVertical() {
        return axis == VERTICAL && dy * outwardY < 0 && lockedDirection == -outwardY;
    }

    float mergeProgress(float railWidth, boolean railRight) {
        float inward = railRight ? -dx : dx;
        return Math.max(0, Math.min(1, inward / Math.max(1, railWidth)));
    }

    float mergeProgressVertical(float railHeight) {
        return Math.max(0, Math.min(1, -dy * outwardY / Math.max(1, railHeight)));
    }

    boolean tap() { return axis == NONE && Math.max(Math.abs(dx), Math.abs(dy)) <= slop; }
}
