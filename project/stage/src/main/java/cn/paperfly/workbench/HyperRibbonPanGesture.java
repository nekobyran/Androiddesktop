package cn.paperfly.workbench;

import static cn.paperfly.workbench.StylusInputPolicy.*;

/** A three-finger drag may take over an app stream only after horizontal intent is clear. */
final class HyperRibbonPanGesture {
    enum Route { PASS, CLAIM, MOVE, RELEASE, CANCEL, CONSUME }
    private enum State { IDLE, PENDING, DRAGGING, DRAINING }

    private final float slop;
    private State state = State.IDLE;
    private float lastX, scroll;

    HyperRibbonPanGesture(float slop) { this.slop = slop; }

    static boolean supported(HyperRibbonSession.LayoutSnapshot layout) {
        return !layout.vertical && layout.scrollable;
    }

    // With the ribbon's existing decay this limits coasting to roughly half a screen.
    static float releaseVelocity(float speed, float viewportWidth, long idleMs) {
        if (idleMs < 0 || idleMs >= 80 || !Float.isFinite(speed)) return 0f;
        float limit = viewportWidth * 1.25f;
        return Math.max(-limit, Math.min(limit, speed));
    }

    boolean tracking() { return state != State.IDLE; }
    boolean pending() { return state == State.PENDING; }
    boolean dragging() { return state == State.DRAGGING; }
    float scrollBy() { return scroll; }

    // The host already stopped the ribbon. Never send a tail to a cancelled app.
    void interrupt() {
        if (dragging()) state = State.DRAINING;
        else if (pending()) state = State.IDLE;
    }

    // All three deltas are relative to the instant the last finger joined.
    Route route(int action, int count, boolean enabled, float dx0, float dx1, float dx2, float dy) {
        if (action == ACTION_DOWN) state = State.IDLE;
        boolean end = action == ACTION_CANCEL || action == ACTION_UP;
        if (state == State.DRAINING) {
            if (end) state = State.IDLE;
            return Route.CONSUME;
        }
        if (dragging() && (!enabled || count != 3 || action != ACTION_MOVE)) {
            state = end ? State.IDLE : State.DRAINING;
            return enabled && count == 3 && action == ACTION_POINTER_UP ? Route.RELEASE : Route.CANCEL;
        }
        if (!enabled || count != 3 || action != ACTION_MOVE) {
            state = enabled && count == 3 && action == ACTION_POINTER_DOWN ? State.PENDING : State.IDLE;
            lastX = 0f;
            return Route.PASS;
        }
        if (!tracking()) return Route.PASS;
        float dx = (dx0 + dx1 + dx2) / 3f;
        boolean start = pending();
        if (start) {
            if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                state = State.IDLE;
                return Route.PASS;
            }
            if (Math.abs(dx) <= slop || Math.abs(dx) <= Math.abs(dy) * 1.4f) return Route.PASS;
            // A pinch or one moving finger with two stationary touches is not a pan.
            float least = dx > 0f ? Math.min(dx0, Math.min(dx1, dx2)) : -Math.max(dx0, Math.max(dx1, dx2));
            if (least < slop * .5f) {
                if (Math.abs(dx) > slop * 2f) state = State.IDLE;
                return Route.PASS;
            }
            state = State.DRAGGING;
        }
        scroll = lastX - dx;
        lastX = dx;
        return start ? Route.CLAIM : Route.MOVE;
    }
}
