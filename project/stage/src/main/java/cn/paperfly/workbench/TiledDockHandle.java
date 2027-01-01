package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import cn.paperfly.workbench.model.MenuPreferences.DockPosition;
import cn.paperfly.workbench.ParallelControlsPresentation.Placement;

/** Two accessible buttons. The parent takes over only when a tap becomes a drag. */
@SuppressLint("ViewConstructor")
final class TiledDockHandle extends LinearLayout {
    private final ImageButton dock;
    private final Runnable dragStart, moved;
    private final int slop;
    private DockPosition position = DockPosition.DEFAULT;
    private Placement bounds;
    private float downX, downY, startX, startY;
    private boolean dragging, cancelled, expanded, settling;

    TiledDockHandle(Context context, Runnable toggle, Runnable exit, Runnable dragStart, Runnable moved) {
        super(context);
        this.dragStart = dragStart;
        this.moved = moved;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setMotionEventSplittingEnabled(false);
        setBackground(WorkbenchUi.glass(context, 20));
        setElevation(WorkbenchUi.dp(context, 8));
        setClipToOutline(true);
        StageControls.addActionDivider(this);
        dock = StageControls.action(context, WorkbenchIcon.Kind.DOCK_APPS, R.string.stage_dock_show, toggle);
        ImageButton back = StageControls.action(context, WorkbenchIcon.Kind.MULTITASK, R.string.stage_back_from_tiles, exit);
        back.setImageResource(R.drawable.ic_tile_workbench);
        addView(dock, new LayoutParams(0, -1, 1));
        addView(back, new LayoutParams(0, -1, 1));
    }

    DockPosition position() { return position; }
    void restore(DockPosition saved) { position = saved; }

    void expanded(boolean value) {
        if (expanded == value) return;
        expanded = value;
        String label = getContext().getString(value ? R.string.stage_dock_hide : R.string.stage_dock_show);
        dock.setContentDescription(label);
        dock.setTooltipText(label);
    }

    void place(Placement next) {
        if (next.equals(bounds)) return;
        if (dragging) cancelled = true;
        bounds = next;
        if (!settling) snap(false);
    }

    private void snap(boolean animate) {
        animate().cancel();
        if (bounds == null) return;
        if (animate) {
            animate().translationX(bounds.handleX()).translationY(bounds.handleY()).setDuration(160).start();
        } else {
            setTranslationX(bounds.handleX());
            setTranslationY(bounds.handleY());
        }
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                animate().cancel();
                dragging = cancelled = false;
                downX = e.getRawX();
                downY = e.getRawY();
                startX = getTranslationX();
                startY = getTranslationY();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                cancelled = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (bounds != null && Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > slop) {
                    dragging = true;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    dragStart.run();
                    // Collapsing the Dock can update our bounds and cancel this gesture.
                    if (!cancelled) move(e);
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                snap(false);
                break;
        }
        return false;
    }

    private void move(MotionEvent event) {
        setTranslationX(bounds.x(startX + event.getRawX() - downX));
        setTranslationY(bounds.y(startY + event.getRawY() - downY));
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_DOWN) cancelled = true;
        if (action == MotionEvent.ACTION_MOVE && dragging && !cancelled) move(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean commit = dragging && !cancelled && action == MotionEvent.ACTION_UP;
            dragging = false;
            if (commit) {
                move(event);
                DockPosition next = new DockPosition(bounds.snapRight(getTranslationX()),
                        bounds.heightPermille(getTranslationY()));
                if (!position.equals(next)) {
                    position = next;
                    settling = true;
                    moved.run();
                    settling = false;
                }
            }
            snap(true);
        }
        return true;
    }
}
