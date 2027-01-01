package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Only the preview and shelf handles can start a pair, never the adjacent action buttons. */
final class TransferMenuDrag {
    interface Start { void drag(float x, float y); }
    private Start pending;
    private long downTime;
    private int pointer;
    private float startX, startY;
    private int slop;

    @SuppressLint("ClickableViewAccessibility")
    void bind(View handle, Start start, View.OnTouchListener fallback) {
        handle.setOnTouchListener((view, event) -> {
            if (event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) {
                return fallback != null && fallback.onTouch(view, event);
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pending = start;
                pointer = event.getPointerId(0);
                downTime = event.getDownTime();
                startX = event.getRawX();
                startY = event.getRawY();
                slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
            } else if (pending == start) {
                if (action == MotionEvent.ACTION_UP) {
                    clear();
                    if (view.isClickable() && event.getEventTime() - downTime < ViewConfiguration.getLongPressTimeout())
                        view.performClick();
                } else if (action != MotionEvent.ACTION_MOVE || !matches(event, 0)) {
                    clear();
                }
            }
            return true;
        });
    }

    boolean matches(MotionEvent ev, int first) {
        if (pending == null || downTime != ev.getDownTime() || pointer != ev.getPointerId(first)) return false;
        float dx = ev.getRawX(first) - startX, dy = ev.getRawY(first) - startY;
        return dx * dx + dy * dy <= slop * slop;
    }

    void start(float x, float y) {
        Start target = pending;
        clear();
        target.drag(x, y);
    }

    void clear() { pending = null; }
}
