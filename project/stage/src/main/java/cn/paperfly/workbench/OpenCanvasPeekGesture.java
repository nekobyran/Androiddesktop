package cn.paperfly.workbench;

/** A peek follows the inner edge of the incoming window, including during a zoom. */
final class OpenCanvasPeekGesture {
    private final RailGesture motion;
    private final float density;
    private int axis;
    private float direction;
    private float travel;
    private OpenCanvasLayout.PeekEdge edge;

    OpenCanvasPeekGesture(float slop, float density) {
        motion = new RailGesture(slop);
        this.density = density;
    }

    void begin(OpenCanvasLayout.PeekEdge edge, float x, float y, long time) {
        this.edge = edge;
        axis = switch (edge) {
            case LEFT, RIGHT -> RailGesture.HORIZONTAL;
            case TOP, BOTTOM -> RailGesture.VERTICAL;
            case NONE -> RailGesture.NONE; // A fully visible thumbnail is tap-only.
        };
        direction = edge == OpenCanvasLayout.PeekEdge.LEFT || edge == OpenCanvasLayout.PeekEdge.TOP
                ? 1f : -1f;
        travel = 0f;
        motion.begin(x, y, time);
    }

    void move(float x, float y, long time) {
        motion.move(x, y, time, true, false);
    }

    boolean dragging() {
        return axis != RailGesture.NONE && motion.axis == axis;
    }

    void setPath(StageLayout.Bounds from, StageLayout.Bounds to) {
        travel = Math.max(1f, switch (edge) {
            case LEFT -> to.right - from.right;
            case RIGHT -> from.left - to.left;
            case TOP -> to.bottom - from.bottom;
            case BOTTOM -> from.top - to.top;
            case NONE -> 0f;
        });
    }

    private float distance() {
        return direction * (axis == RailGesture.HORIZONTAL ? motion.dragDx() : motion.dragDy());
    }

    private float velocity() {
        return direction * (axis == RailGesture.HORIZONTAL ? motion.velocityX() : motion.velocityY());
    }

    float progress() {
        return travel > 0f ? Math.max(0f, Math.min(1f, distance() / travel)) : 0f;
    }

    boolean commit() {
        if (motion.tap()) return true;
        if (!dragging()) return false;
        float speed = velocity();
        if (speed <= -320f * density) return false;
        if (speed >= 320f * density && distance() >= 12f * density) return true;
        float threshold = Math.max(40f * density, Math.min(96f * density, travel * .18f));
        return travel > 0f && distance() >= Math.min(travel, threshold);
    }

    // Hand off the finger's velocity to the spring, bounded by the remaining distance.
    float releaseRate() {
        return travel > 0f ? Math.min(Math.max(0f, velocity() / travel), 18f * (1f - progress())) : 0f;
    }

    record Path(StageLayout.Bounds from, StageLayout.Bounds to) {
        void apply(StageMotion x, StageMotion y, StageMotion width, StageMotion height,
                   float fraction, float rate) {
            interpolate(x, from.left, to.left, fraction, rate);
            interpolate(y, from.top, to.top, fraction, rate);
            interpolate(width, from.width(), to.width(), fraction, rate);
            interpolate(height, from.height(), to.height(), fraction, rate);
        }

        private static void interpolate(StageMotion value, float start, float end, float fraction, float rate) {
            value.snap(start + (end - start) * fraction);
            value.velocity = (end - start) * rate;
        }
    }
}
