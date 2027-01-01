package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Controls live outside the player's input area. Only the centre grip resizes the strip. */
@SuppressLint("ViewConstructor")
final class OneStepVideoBar extends LinearLayout {
    interface Listener {
        void edit();
        void restore();
        void resize(float heightRatio, boolean commit);
        void toggleHeight();
        void cancelPreview();
    }

    private final Listener listener;
    private final int slop;
    private final TextView edit, restore;
    private final View grip;
    private float downY, initialHeight;
    private int startWidth;
    private boolean tracking, dragging, scheduled;
    private float pending;
    private final Runnable preview = () -> {
        scheduled = false;
        if (tracking && dragging) deliver(false);
    };

    OneStepVideoBar(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(6), dp(3), dp(6), dp(3));
        edit = key("框选画面", listener::edit);
        FrameLayout handle = new FrameLayout(context);
        handle.setContentDescription("上下拖动调节视频高度，轻点切换高度");
        handle.setOnClickListener(v -> listener.toggleHeight());
        handle.setOnTouchListener(this::touch);
        grip = new View(context);
        handle.addView(grip, new FrameLayout.LayoutParams(dp(42), dp(4), Gravity.CENTER));
        addView(handle, new LayoutParams(0, -1, 1));
        restore = key("取消置顶", listener::restore);
    }

    private int dp(int value) { return WorkbenchUi.dp(getContext(), value); }

    private TextView key(String label, Runnable action) {
        TextView key = WorkbenchUi.text(getContext(), label, 12, 0);
        key.setGravity(Gravity.CENTER);
        key.setSingleLine();
        key.setOnClickListener(v -> action.run());
        addView(key, new LayoutParams(dp(76), -1));
        return key;
    }

    void style(OneStepCraftUi.Theme theme) {
        setBackground(OneStepCraftUi.chromeBar(getContext(), theme));
        for (TextView key : new TextView[]{edit, restore}) {
            key.setTextColor(OneStepCraftUi.ink(theme));
            key.setBackground(OneStepCraftUi.keycap(getContext(), 7, theme));
        }
        grip.setBackground(OneStepCraftUi.indicatorPill(getContext(), OneStepCraftUi.ink(theme), 2));
    }

    void place(StageLayout.Bounds bounds) {
        setTranslationY(bounds.bottom);
        if (!tracking) initialHeight = bounds.height();
    }

    private boolean touch(View handle, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getWidth() <= 0) return false;
                downY = e.getRawY();
                startWidth = getWidth();
                tracking = true;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (tracking && (dragging || Math.abs(e.getRawY() - downY) > slop)) {
                    dragging = true;
                    pending = Math.max(1, initialHeight + e.getRawY() - downY) / startWidth;
                    if (!scheduled) {
                        scheduled = true;
                        postOnAnimation(preview);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (tracking) {
                    stop();
                    if (dragging) deliver(true);
                    else handle.performClick();
                }
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                cancelDrag();
                return true;
            default:
                return true;
        }
    }

    private void deliver(boolean commit) {
        listener.resize(pending, commit);
    }

    private void stop() {
        tracking = false;
        if (scheduled) removeCallbacks(preview);
        scheduled = false;
    }

    void cancelDrag() {
        if (!tracking) return;
        stop();
        if (dragging) listener.cancelPreview();
    }
}
