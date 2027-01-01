package cn.paperfly.workbench;

/** One physical pair. Never switch the drop point to the remaining finger. */
final class TransferFingers {
    enum Route { WAIT, REPLAY, MOVE, DROP, CANCEL, SWALLOW }
    private enum Phase { IDLE, WAITING, DRAGGING, TAIL }
    private Phase phase = Phase.IDLE;
    private int primaryId, helperId;
    private float x, y, helperX, helperY;

    boolean active() { return phase != Phase.IDLE; }
    boolean waiting() { return phase == Phase.WAITING; }
    boolean dragging() { return phase == Phase.DRAGGING; }
    int primaryId() { return primaryId; }
    int helperId() { return helperId; }

    void join(int primary, int helper, float x, float y, float helperX, float helperY) {
        primaryId = primary;
        helperId = helper;
        this.x = x;
        this.y = y;
        this.helperX = helperX;
        this.helperY = helperY;
        phase = Phase.WAITING;
    }

    void claim() {
        if (waiting()) phase = Phase.DRAGGING;
    }

    void finish() {
        phase = Phase.TAIL;
    }

    void reset() { phase = Phase.IDLE; }

    Route route(boolean end, boolean cancel, boolean pairPresent, boolean lifting,
                float px, float py, float hx, float hy, float slopSquared) {
        if (phase == Phase.TAIL) {
            if (end) reset();
            return Route.SWALLOW;
        }
        if (cancel || end) {
            if (end) reset(); else finish();
            return Route.CANCEL;
        }
        if (waiting()) {
            if (pairPresent && !lifting && within(px - x, py - y, slopSquared)
                    && within(hx - helperX, hy - helperY, slopSquared)) return Route.WAIT;
            // A pinch, scroll, tap or third finger before recognition belongs to the original UI.
            reset();
            return Route.REPLAY;
        }
        if (!pairPresent || lifting) {
            finish();
            return pairPresent ? Route.DROP : Route.CANCEL;
        }
        return Route.MOVE;
    }

    private static boolean within(float dx, float dy, float limit) {
        return dx * dx + dy * dy <= limit;
    }
}
