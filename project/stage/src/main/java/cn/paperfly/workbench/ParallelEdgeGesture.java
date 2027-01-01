package cn.paperfly.workbench;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Reserves the middle of the left edge for recovering hidden parallel controls. */
final class ParallelEdgeGesture {
    private final View scene;
    private final Runnable reveal;
    private final Consumer<Float> preview;
    private final EdgeBackGesture swipe;
    private final int width, height;
    private final int[] origin = new int[2];
    private final Rect exclusion = new Rect();
    private boolean consuming;

    ParallelEdgeGesture(View scene, Runnable reveal, Consumer<Float> preview) {
        this.scene = scene;
        this.reveal = reveal;
        this.preview = preview;
        float density = scene.getResources().getDisplayMetrics().density;
        width = Math.round(18 * density);
        height = Math.round(112 * density);
        swipe = new EdgeBackGesture(ViewConfiguration.get(scene.getContext()).getScaledTouchSlop(),
                width, 48 * density);
    }

    java.util.List<Rect> exclusionRects() {
        return exclusion.isEmpty() ? Collections.emptyList() : Collections.singletonList(new Rect(exclusion));
    }

    void updateExclusion(boolean enabled) {
        int top = Math.max(0, (scene.getHeight() - height) / 2);
        Rect next = enabled ? new Rect(0, top, Math.min(width, scene.getWidth()),
                Math.min(scene.getHeight(), top + height)) : new Rect();
        if (exclusion.equals(next)) return;
        exclusion.set(next);
        scene.setSystemGestureExclusionRects(next.isEmpty() ? Collections.emptyList()
                : Collections.singletonList(next));
    }

    boolean dispatch(MotionEvent event, boolean enabled, Predicate<MotionEvent> downstream) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancel();
            if (!enabled || exclusion.isEmpty()) return downstream.test(event);
            if (event.getPointerCount() > 0
                    && StylusInputPolicy.shouldBypassEdgeGesture(event.getToolType(0), event.getSource(), false)) {
                return downstream.test(event);
            }
            scene.getLocationOnScreen(origin);
            if (!exclusion.contains((int) Math.floor(event.getRawX() - origin[0]),
                    (int) Math.floor(event.getRawY() - origin[1]))) return downstream.test(event);
            swipe.begin(mirroredX(event), event.getRawY() - origin[1],
                    scene.getWidth(), scene.getHeight(), 0);
            return downstream.test(event) || swipe.tracking();
        }
        if (!swipe.tracking() && !consuming) return downstream.test(event);
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            boolean owned = consuming;
            cancel();
            consuming = owned && action != MotionEvent.ACTION_CANCEL;
            return owned || downstream.test(event);
        }
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            float x = mirroredX(event), y = event.getRawY() - origin[1];
            swipe.move(x, y);
            if (swipe.claimed() && !consuming) {
                consuming = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                downstream.test(cancel);
                cancel.recycle();
            }
            if (action == MotionEvent.ACTION_UP) {
                boolean owned = consuming;
                boolean open = swipe.finish(x, y);
                cancel();
                if (open) reveal.run();
                return owned || downstream.test(event);
            }
            if (consuming) preview.accept(swipe.progress());
        }
        return consuming || downstream.test(event);
    }

    void cancel() {
        if (consuming) preview.accept(0f);
        consuming = false;
        swipe.cancel();
    }

    private float mirroredX(MotionEvent event) {
        return Math.nextDown((float) scene.getWidth()) - (event.getRawX() - origin[0]);
    }
}
