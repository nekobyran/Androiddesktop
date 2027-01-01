package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;

/**
 * Main menu at the top-center of Stage with a horizontal rail. On split cards
 * reserve the three-dot affordance for the individual app menus.
 */
@SuppressLint("ViewConstructor")
final class TopRailHandle extends View {
    static final int TOUCH_WIDTH_DP = 68;
    static final int TOUCH_HEIGHT_DP = 28;

    private final WindowHandleRenderer renderer = new WindowHandleRenderer();
    private final WorkbenchIcon menu = new WorkbenchIcon(WorkbenchIcon.Kind.MENU, 0xdc959ba5);
    private boolean splitCard;
    private boolean pressed;

    TopRailHandle(Context c, Runnable openMenu) {
        super(c);
        setFocusable(true);
        setClickable(true);
        setContentDescription(c.getString(R.string.stage_menu_description));
        setTooltipText(c.getString(R.string.stage_menu_description));
        setOnClickListener(v -> openMenu.run());
    }

    void splitCard(boolean split) {
        if (splitCard == split) return;
        splitCard = split;
        invalidate();
    }

    void appName(String name) {
        setContentDescription(getContext().getString(R.string.stage_menu_current_app, name));
        setTooltipText(getContext().getString(R.string.stage_menu_tooltip, name));
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!pressed) { pressed = true; invalidate(); }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (pressed) { pressed = false; invalidate(); }
        }
        return super.onTouchEvent(event);
    }

    @Override protected void onDraw(Canvas canvas) {
        float density = getResources().getDisplayMetrics().density;
        if (splitCard) {
            int half = Math.round((pressed ? 10 : 9) * density);
            int cx = getWidth() / 2, cy = getHeight() / 2;
            menu.setBounds(cx - half, cy - half, cx + half, cy + half);
            menu.draw(canvas);
            return;
        }
        renderer.draw(canvas, getWidth() * 0.5f, getHeight() * 0.5f, density, true, pressed, false);
    }
}
