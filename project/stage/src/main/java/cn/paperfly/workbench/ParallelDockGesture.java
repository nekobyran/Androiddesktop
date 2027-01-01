package cn.paperfly.workbench;

final class ParallelDockGesture {
    private final float directionThreshold, revealThreshold;
    private float downX, downY;
    private boolean tracking, claimed;

    ParallelDockGesture(float directionThreshold, float revealThreshold) {
        this.directionThreshold = directionThreshold;
        this.revealThreshold = revealThreshold;
    }

    void begin(float x, float y) {
        downX = x;
        downY = y;
        tracking = true;
        claimed = false;
    }

    boolean move(float x, float y) {
        if (!tracking) return false;
        float dx = x - downX, dy = downY - y;
        if (!claimed && dy >= revealThreshold && dy > Math.abs(dx)) claimed = true;
        if (!claimed && (Math.abs(dx) >= directionThreshold || Math.abs(dy) >= directionThreshold)) return false;
        return claimed;
    }

    boolean claimed() {
        return claimed;
    }

    boolean finish() {
        boolean result = claimed;
        tracking = false;
        claimed = false;
        return result;
    }

    void cancel() {
        tracking = false;
        claimed = false;
    }
}
