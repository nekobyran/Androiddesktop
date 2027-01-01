package cn.paperfly.workbench.external;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import java.util.WeakHashMap;

/** Synthetic two-finger gesture owned by one live view for its entire duration. */
final class ExternalPinch implements Runnable {
    private static final int SECOND = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
    private static final long SMART_MS = 200;
    private final PinchGeometry geometry = new PinchGeometry();
    private final Rect bounds = new Rect();
    private final MotionEvent.PointerProperties[] props = {
            new MotionEvent.PointerProperties(), new MotionEvent.PointerProperties() };
    private final MotionEvent.PointerCoords[] coords = {
            new MotionEvent.PointerCoords(), new MotionEvent.PointerCoords() };
    private final WeakHashMap<ExternalPointerTarget.App, Long> enlarged = new WeakHashMap<>();
    private ExternalPointerTarget.App target;
    private long generation;
    private long downTime;
    private View animator;
    private boolean zoomIn;

    ExternalPinch() {
        for (int i = 0; i < 2; i++) {
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i].size = 1f;
        }
    }

    void start(ExternalPointerHit hit, boolean smart) {
        cancel();
        if (hit.app == null) return;
        generation = hit.app.zoomGeneration(bounds);
        if (generation < 0 || !geometry.start(hit.localX, hit.localY,
                bounds.left, bounds.top, bounds.right, bounds.bottom)) return;
        target = hit.app;
        downTime = SystemClock.uptimeMillis();
        if (!send(MotionEvent.ACTION_DOWN, 1) || !send(MotionEvent.ACTION_POINTER_DOWN | SECOND, 2)) {
            cancel();
            return;
        }
        Long previous = enlarged.remove(target);
        if (smart) {
            zoomIn = previous == null || previous != generation;
            animator = hit.stage;
            animator.postOnAnimation(this);
        }
    }

    void move(float scale) {
        if (target == null) return;
        if (!Float.isFinite(scale) || scale <= 0) {
            cancel();
            return;
        }
        geometry.move(scale);
        if (!send(MotionEvent.ACTION_MOVE, 2)) cancel();
    }

    @Override public void run() {
        if (animator == null || target == null) return;
        float t = Math.min(1f, (SystemClock.uptimeMillis() - downTime) / (float) SMART_MS);
        float eased = 1f - (1f - t) * (1f - t);
        move(1f + (zoomIn ? eased : -.5f * eased));
        if (animator == null) return;
        if (t < 1f) animator.postOnAnimation(this);
        else finish();
    }

    void finish() {
        if (target == null) return;
        if (!send(MotionEvent.ACTION_POINTER_UP | SECOND, 2) || !send(MotionEvent.ACTION_UP, 1)) {
            cancel();
            return;
        }
        if (animator != null && zoomIn) enlarged.put(target, generation);
        target = null;
        animator = null;
    }

    void cancel() {
        if (animator != null) {
            animator.removeCallbacks(this);
            animator = null;
        }
        if (target != null) {
            send(MotionEvent.ACTION_CANCEL, 2);
            target = null;
        }
    }

    private boolean send(int action, int count) {
        coords[0].x = geometry.x - geometry.dx;
        coords[0].y = geometry.y - geometry.dy;
        coords[1].x = geometry.x + geometry.dx;
        coords[1].y = geometry.y + geometry.dy;
        coords[0].pressure = action == MotionEvent.ACTION_UP ? 0f : 1f;
        coords[1].pressure = (action & MotionEvent.ACTION_MASK) == MotionEvent.ACTION_POINTER_UP ? 0f : 1f;
        MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count,
                props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            return target.dispatchZoom(generation, event);
        } finally {
            event.recycle();
        }
    }
}
