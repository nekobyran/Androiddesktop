package cn.paperfly.workbench;

/**
 * One gesture, evaluated on the serial input queue after move coalescing. Do not send
 * a follower DOWN until a qualifying MOVE, or an explicitly enabled tap on UP.
 */
final class SyncScrollPolicy {
    private static final int FLING_MIN_SLOPS = 8;
    private static final long HOLD_MILLIS = 400;
    enum Step { NONE, TAP, START, MOVE, UP, CANCEL }
    private boolean allowScroll, tapCandidate;
    private boolean pending, dragging;
    private long downTime, lastTime;
    private float originX, originY, slop, peerSlop, scaleY;
    private int peerHeight;
    private float startX, startY, y;

    void begin(long time, float x, float y, int width, int height, int peerWidth, int peerHeight,
               float slop, float peerSlop) {
        begin(time, x, y, width, height, peerWidth, peerHeight, slop, peerSlop, true, false);
    }

    void begin(long time, float x, float y, int width, int height, int peerWidth, int peerHeight,
               float slop, float peerSlop, boolean scroll, boolean tap) {
        allowScroll = scroll;
        tapCandidate = tap;
        pending = false;
        dragging = false;
        if (time < 0 || width <= 1 || height <= 1 || peerWidth <= 1 || peerHeight <= 1
                || !(x >= 0 && x < width && y >= 0 && y < height)
                || !Float.isFinite(slop) || !Float.isFinite(peerSlop) || slop <= 0 || peerSlop <= 0) return;
        this.peerHeight = peerHeight;
        this.slop = slop;
        this.peerSlop = peerSlop;
        originX = x;
        originY = y;
        scaleY = (float) peerHeight / height;
        startX = mapped(x, (float) peerWidth / width, peerWidth);
        this.y = startY = mapped(y, scaleY, peerHeight);
        downTime = lastTime = time;
        pending = true;
    }

    Step sample(int action, long down, long time, float x, float y, boolean singleFinger) {
        return sample(action, down, time, x, y, singleFinger, true);
    }

    // The keyboard may still be on the previous display after a route change.
    // Check both app displays and the phone, regardless of the requested route.
    static boolean keyboardsHidden(int source, int peer, java.util.function.IntFunction<Boolean> visible) {
        return Boolean.FALSE.equals(visible.apply(0))
                && Boolean.FALSE.equals(visible.apply(source))
                && Boolean.FALSE.equals(visible.apply(peer));
    }

    static boolean withinSlop(float dx, float dy, float slop) {
        return dx * dx + dy * dy <= slop * slop;
    }

    Step sample(int action, long down, long time, float x, float y, boolean singleFinger, boolean tapStillValid) {
        if (!pending && !dragging) return Step.NONE;
        if (down != downTime || time < lastTime || !singleFinger || !Float.isFinite(x) || !Float.isFinite(y)
                || (action != LiveTouchTracker.ACTION_MOVE && action != LiveTouchTracker.ACTION_UP)) {
            return cancel();
        }
        lastTime = time;
        float previous = this.y;
        this.y = mapped(y, scaleY, peerHeight);
        float dx = Math.abs(x - originX), dy = Math.abs(y - originY);
        if (tapCandidate) {
            tapCandidate = tapStillValid && time - down < HOLD_MILLIS && withinSlop(dx, dy, slop);
            if (tapCandidate && action == LiveTouchTracker.ACTION_UP) {
                pending = false;
                return Step.TAP;
            }
        }
        if (!allowScroll) return tapCandidate ? Step.NONE : cancel();
        // A horizontal swipe inside a vertical list can end as a click on the original
        // row. Commit to vertical reading only. Never replay a sideways page or item action.
        if (dx > slop && dx >= dy) return cancel();
        float travel = Math.abs(this.y - startY);
        boolean farEnough = dy > slop && travel > peerSlop;
        if (action == LiveTouchTracker.ACTION_UP) {
            // Small movements still scroll, but finish them with CANCEL. A non-scrolling
            // row must not receive UP inside its original hit target. Reserve native fling
            // for substantial vertical drags (about 80dp at the peer's density).
            float minimum = FLING_MIN_SLOPS * peerSlop;
            if (!dragging || !farEnough || travel < minimum || Math.abs(previous - startY) < minimum
                    || (previous - startY) * (this.y - startY) <= 0) return cancel();
            dragging = false;
            return Step.UP;
        }
        if (dragging) return Step.MOVE;
        // A long press followed by a selection drag belongs to the original app.
        if (time - down >= HOLD_MILLIS) return cancel();
        if (!farEnough) return Step.NONE;
        pending = false;
        tapCandidate = false;
        dragging = true;
        return Step.START;
    }

    Step cancel() {
        boolean active = dragging;
        pending = dragging = false;
        return active ? Step.CANCEL : Step.NONE;
    }

    private static float mapped(float position, float scale, int bound) {
        return Math.max(0, Math.min(position * scale, bound - 1f));
    }

    float startX() { return startX; }
    float startY() { return startY; }
    float y() { return y; }
}
