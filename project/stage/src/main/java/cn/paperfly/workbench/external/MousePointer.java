package cn.paperfly.workbench.external;

import android.view.MotionEvent;
import cn.paperfly.workbench.model.MouseSpeed;

/** Mouse travel is already accelerated by Android. Apply one gain, never a second velocity curve. */
final class MousePointer {
    private static final int NONE = Integer.MIN_VALUE;
    private int device = NONE;
    private boolean hasRelative;
    private long lastEnter = -1;
    private float lastX, lastY;
    private float edgeX, edgeY, gain;
    float x, y;

    void configure(float width, float height, int speedPercent) {
        edgeX = width - 1;
        edgeY = height - 1;
        // Monitor resolution sets the bounds, never a second multiplier on mouse deltas.
        gain = MouseSpeed.gain(speedPercent);
    }

    void reset() {
        device = NONE;
        hasRelative = false;
        lastEnter = -1;
    }

    void start(int id, float cursorX, float cursorY) {
        if (device != id) reset();
        x = cursorX;
        y = cursorY;
    }

    boolean duplicateHover(int action, long time, float px, float py) {
        // ViewGroup may synthesize ENTER and then dispatch the original MOVE.
        boolean duplicate = action == MotionEvent.ACTION_HOVER_MOVE && lastEnter == time
                && px == lastX && py == lastY;
        lastEnter = action == MotionEvent.ACTION_HOVER_ENTER ? time : -1;
        return duplicate;
    }

    void sample(int id, float px, float py, float dx, float dy, int width, int height, int action) {
        if (width < 2 || height < 2 || !Float.isFinite(px) || !Float.isFinite(py)) return;
        boolean moving = action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_ENTER
                || action == MotionEvent.ACTION_MOVE;
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) dx = dy = 0;
        if (moving && (dx != 0 || dy != 0)) hasRelative = true;
        if (moving && hasRelative) {
            // Android can interpolate drag coordinates while repeating the last relative
            // axes. Count the coordinate difference once, except at a pinned phone edge.
            if (device == id && (action == MotionEvent.ACTION_MOVE || (dx == 0 && dy == 0))) {
                dx = dragDelta(lastX, px, dx, width);
                dy = dragDelta(lastY, py, dy, height);
            }
            x = clamp(x + dx * gain, edgeX);
            y = clamp(y + dy * gain, edgeY);
        } else if (id <= 0 && !hasRelative) {
            // Coordinate-only accessibility/test input has no preceding mouse travel.
            x = clamp(px / (width - 1) * edgeX, edgeX);
            y = clamp(py / (height - 1) * edgeY, edgeY);
        } else if (moving && device == id) {
            x = travel(x, lastX, px, width - 1, edgeX);
            y = travel(y, lastY, py, height - 1, edgeY);
        }
        device = id;
        lastX = px;
        lastY = py;
    }

    private static float dragDelta(float before, float now, float relative, int size) {
        if (now == before && ((now <= 0 && relative < 0) || (now >= size - 1 && relative > 0))) return relative;
        return now - before;
    }

    // Absolute-only ROMs stop reporting at the host edge. Keep the same central
    // gain and spend the remaining range progressively as that edge approaches.
    private float travel(float cursor, float before, float now, float limit, float edge) {
        float delta = now - before;
        if (delta == 0) return cursor;
        float room = delta > 0 ? limit - before : before;
        float remaining = delta > 0 ? edge - cursor : cursor;
        float step = Math.abs(delta);
        float travel = step * gain;
        if (room <= step) travel = remaining;
        else if (room < limit * .35f) travel = Math.max(travel, remaining * step / room);
        return clamp(cursor + Math.copySign(travel, delta), edge);
    }

    private static float clamp(float value, float edge) {
        return Math.max(0, Math.min(edge, value));
    }
}
