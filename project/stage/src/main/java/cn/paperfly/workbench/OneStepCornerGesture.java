package cn.paperfly.workbench;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.function.Predicate;

/**
 * Smartisan OneStep-style top-left / top-right diagonal corner pull gesture.
 * Pulling diagonally inward from either top corner reveals the L-frame on that side
 * with continuous finger tracking; pulling outward toward the active corner collapses it.
 * Zero per-frame allocations on the touch hot path.
 */
final class OneStepCornerGesture {
    interface Listener {
        float currentOpenProgress();
        boolean currentRailRight();
        void onCornerGestureBegin(boolean cornerRight, boolean opening);
        void onCornerGestureProgress(float openProgress);
        void onCornerGestureEnd(boolean commitOpen);
    }

    private static final float INV_SQRT2 = 0.70710678f;
    private static final float DRAG_SPAN_DP = 156f;
    private static final float TRIGGER_COLLAPSED_DP = 56f;
    private static final float TRIGGER_EXPANDED_DP = 68f;

    private final View scene;
    private final Listener listener;
    private final float touchSlop;
    private final float dragSpanPx;
    private final float triggerCollapsedPx;
    private final float triggerExpandedPx;
    private final int[] origin = new int[2];

    private boolean tracking;
    private boolean claiming;
    private boolean cornerRight;
    private boolean opening;
    private float downX;
    private float downY;
    private float lastProgress;
    private float lastDelta;

    OneStepCornerGesture(View scene, Listener listener) {
        this.scene = scene;
        this.listener = listener;
        float density = scene.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(scene.getContext()).getScaledTouchSlop();
        this.dragSpanPx = Math.max(1f, DRAG_SPAN_DP * density);
        this.triggerCollapsedPx = TRIGGER_COLLAPSED_DP * density;
        this.triggerExpandedPx = TRIGGER_EXPANDED_DP * density;
    }

    boolean dispatch(MotionEvent event, boolean enabled, Predicate<MotionEvent> downstream) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancel();
            if (!enabled || scene.getWidth() <= 0 || scene.getHeight() <= 0) {
                return downstream.test(event);
            }
            scene.getLocationOnScreen(origin);
            float sx = event.getRawX() - origin[0];
            float sy = event.getRawY() - origin[1];
            float progress = listener.currentOpenProgress();
            boolean expanded = progress >= 0.5f;
            float trigger = expanded ? triggerExpandedPx : triggerCollapsedPx;

            boolean inTopLeft = sx >= 0 && sx <= trigger && sy >= 0 && sy <= trigger;
            boolean inTopRight = sx >= scene.getWidth() - trigger && sx <= scene.getWidth()
                    && sy >= 0 && sy <= trigger;

            if (inTopLeft || inTopRight) {
                tracking = true;
                cornerRight = inTopRight;
                // Pulling from either top corner when collapsed opens on that side;
                // pulling from the opposite top corner when expanded flips to that side;
                // pulling back on the active corner closes.
                opening = !expanded || (cornerRight != listener.currentRailRight());
                downX = sx;
                downY = sy;
                lastProgress = progress;
                lastDelta = 0f;
            }
            return downstream.test(event);
        }

        if (!tracking && !claiming) {
            return downstream.test(event);
        }

        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            boolean wasClaiming = claiming;
            float finalProgress = lastProgress;
            boolean wasOpening = opening;
            cancel();
            if (wasClaiming) {
                listener.onCornerGestureEnd(shouldCommitOpen(finalProgress, 0f, wasOpening));
                return action != MotionEvent.ACTION_CANCEL || downstream.test(event);
            }
            return downstream.test(event);
        }

        float sx = event.getRawX() - origin[0];
        float sy = event.getRawY() - origin[1];
        float dx = sx - downX;
        float dy = sy - downY;

        if (action == MotionEvent.ACTION_MOVE) {
            float inward = projectInward(dx, dy, cornerRight);
            float directional = opening ? inward : -inward;
            if (!claiming) {
                float distSq = dx * dx + dy * dy;
                if (distSq < touchSlop * touchSlop) {
                    return downstream.test(event);
                }
                // Only claim when user clearly drags along the diagonal direction.
                float dist = (float) Math.sqrt(distSq);
                if (directional > touchSlop * 0.7f && directional / dist >= 0.55f) {
                    claiming = true;
                    MotionEvent cancelEvent = MotionEvent.obtain(event);
                    cancelEvent.setAction(MotionEvent.ACTION_CANCEL);
                    downstream.test(cancelEvent);
                    cancelEvent.recycle();
                    listener.onCornerGestureBegin(cornerRight, opening);
                } else {
                    tracking = false;
                    return downstream.test(event);
                }
            }

            float nextProgress = opening
                    ? clamp01(inward / dragSpanPx)
                    : clamp01(1f - (-inward) / dragSpanPx);
            lastDelta = nextProgress - lastProgress;
            lastProgress = nextProgress;
            listener.onCornerGestureProgress(nextProgress);
            return true;
        }

        if (action == MotionEvent.ACTION_UP) {
            boolean wasClaiming = claiming;
            float finalProgress = lastProgress;
            float delta = lastDelta;
            boolean wasOpening = opening;
            cancel();
            if (wasClaiming) {
                listener.onCornerGestureEnd(shouldCommitOpen(finalProgress, delta, wasOpening));
                return true;
            }
            return downstream.test(event);
        }

        return claiming || downstream.test(event);
    }

    void cancel() {
        tracking = false;
        claiming = false;
        lastDelta = 0f;
    }

    private static float projectInward(float dx, float dy, boolean rightCorner) {
        return ((rightCorner ? -dx : dx) + dy) * INV_SQRT2;
    }

    private static boolean shouldCommitOpen(float progress, float lastDelta, boolean opening) {
        if (lastDelta > 0.04f) return true;
        if (lastDelta < -0.04f) return false;
        return opening ? progress >= 0.32f : progress >= 0.68f;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
