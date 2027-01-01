package cn.paperfly.workbench;

/** One foreground player at a time. A display brightness callback alone carries no user intent. */
final class PlayerBrightness {
    static final float SYSTEM = -1f;

    static boolean supported(int sdk, String pkg) {
        return sdk >= 36 && ("tv.danmaku.bili".equals(pkg) || "tv.danmaku.bilibilihd".equals(pkg));
    }

    static float override(float brightness) {
        return brightness > 0f && brightness <= 1f ? Math.max(0.02f, brightness) : SYSTEM;
    }

    // The display reports a brightness ramp, not just the final requested value. Allow
    // consecutive samples after UP, but never let a stream keep authorizing itself.
    private static final long MAX_SAMPLE_GAP_MS = 300;
    private static final long MAX_RAMP_MS = 2000;
    private int display = -1;
    private float request = SYSTEM;
    private float downX, downY;
    private boolean tracking, vertical;
    private long firstMove, lastMove = -1, lastSample;

    void down(int id, float x, float y, int width) {
        retainOnly(id);
        display = id;
        downX = x;
        downY = y;
        tracking = id > 0 && x >= 0 && x < width * .5f;
        vertical = false;
        lastMove = -1;
    }

    void move(int id, float x, float y, int slop, long time) {
        if (id != display || !tracking) return;
        if (!vertical) {
            float dx = Math.abs(x - downX), dy = Math.abs(y - downY);
            if (Math.max(dx, dy) <= slop) return;
            if (dx >= dy) {
                tracking = false;
                return;
            }
            vertical = true;
            firstMove = time;
        }
        lastMove = time;
        lastSample = time;
    }

    void cancel(int id) {
        if (id != display) return;
        tracking = false;
        lastMove = -1;
    }

    boolean update(int id, float value, long time) {
        if (id <= 0 || display != id) return false;
        float next = override(value);
        // Reset is always allowed, including when leaving the player without touching it.
        if (next == SYSTEM) {
            lastMove = -1;
        } else {
            if (lastMove < 0 || time < firstMove || time - lastSample > MAX_SAMPLE_GAP_MS
                    || time - lastMove > MAX_RAMP_MS) return false;
            lastSample = Math.max(lastSample, time);
        }
        if (next == request) return false;
        request = next;
        return true;
    }

    float retainOnly(int focusedDisplay) {
        if (display != focusedDisplay || focusedDisplay <= 0) {
            cancel(display);
            display = -1;
            request = SYSTEM;
        }
        return request;
    }
}
