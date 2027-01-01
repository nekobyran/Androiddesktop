package cn.paperfly.workbench;

/** Gravity in screen axes, relative to the user's grip. Speeds are in short viewport edges/second. */
final class SpatialTilt {
    private static final long CALIBRATE_NS = 160_000_000L;
    private static final long STALE_NS = 250_000_000L;
    private static final float DEAD = .07f;  // About four degrees of hand tremor.
    private static final float FULL = .36f;
    private static final float MAX_SPEED = 1.35f;

    private long start, last;
    private int rotation;
    private boolean turning;
    private int blockedDirection;
    private float restX, restY, restZ, x, y, z;
    private float vx, vy;

    void reset() {
        last = 0;
        turning = false;
        blockedDirection = 0;
        vx = vy = 0f;
    }

    void sample(long time, int quarterTurns, float rawX, float rawY, float rawZ) {
        float length = (float) Math.sqrt(rawX * rawX + rawY * rawY + rawZ * rawZ);
        // Reject large shocks and free fall when estimating gravity from acceleration.
        if (!(length >= 7.5f && length <= 12f) || time <= last) return;
        float sx = rawX, sy = rawY;
        switch (quarterTurns) {
            case 1 -> { sx = -rawY; sy = rawX; }
            case 2 -> { sx = -rawX; sy = -rawY; }
            case 3 -> { sx = rawY; sy = -rawX; }
        }
        sx /= length;
        sy /= length;
        float sz = rawZ / length;
        if (last == 0 || rotation != quarterTurns || time - last > STALE_NS) {
            rotation = quarterTurns;
            start = time;
            turning = false;
            blockedDirection = 0;
            x = sx;
            y = sy;
            z = sz;
        } else {
            float alpha = (time - last) / (55_000_000f + (time - last));
            x += (sx - x) * alpha;
            y += (sy - y) * alpha;
            z += (sz - z) * alpha;
        }
        last = time;
        if (time - start < CALIBRATE_NS) {
            // A changing grip during warm-up shortens the filtered vector. The angular
            // guard below needs a unit reference even after a very large rotation.
            float norm = (float) Math.sqrt(x * x + y * y + z * z);
            restX = norm > .9f ? x / norm : sx;
            restY = norm > .9f ? y / norm : sy;
            restZ = norm > .9f ? z / norm : sz;
            vx = vy = 0f;
            return;
        }
        // A quarter turn reaches the sensors before Android rotates the display. Pause past
        // ~40 degrees until the display changes, the grip is reset or it returns near neutral.
        float alignment = restX * sx + restY * sy + restZ * sz;
        turning = alignment < (turning ? .985f : .77f);
        if (turning) {
            blockedDirection = 0;
            x = restX;
            y = restY;
            z = restZ;
            vx = vy = 0f;
            return;
        }
        // Android reports upward acceleration. Lowering the right edge moves the view right.
        // The Y/Z cross product keeps pitch responsive even when the screen is upright.
        vx = response(restX - x, restX - sx, vx);
        vy = response(restZ * y - restY * z, restZ * sy - restY * sz, vy);
        if (direction() != blockedDirection) blockedDirection = 0;
        float speedSquared = vx * vx + vy * vy;
        float gain = speedSquared > 1f ? MAX_SPEED / (float) Math.sqrt(speedSquared) : MAX_SPEED;
        vx *= gain;
        vy *= gain;
    }

    private static float response(float value, float sample, float previous) {
        // Brake without waiting for the low-pass filter to catch up at rest or on reversal.
        if (Math.abs(sample) < DEAD * .7f || sample * value <= 0f) return 0f;
        if (previous == 0f && Math.abs(value) < DEAD + .015f) return 0f;
        float amount = Math.min(1f, Math.max(0f, (Math.abs(value) - DEAD) / (FULL - DEAD)));
        return Math.copySign(amount * (.45f + .55f * amount), value);
    }

    private int direction() {
        return (int) Math.signum(vx) + 3 * (int) Math.signum(vy);
    }

    boolean moving(long now) {
        return blockedDirection == 0 && (vx != 0f || vy != 0f) && now - last <= STALE_NS;
    }

    boolean advance(SpatialCanvasSession board, long frameDeltaNs) {
        float seconds = Math.min(40_000_000L, Math.max(0L, frameDeltaNs)) * 1e-9f;
        float travel = seconds * Math.min(board.width, board.height);
        if (board.panByTilt(vx * travel, vy * travel)) return true;
        // No frame loop for a device held at the edge. A change of direction releases it.
        if (travel > 0f) blockedDirection = direction();
        return false;
    }
}
