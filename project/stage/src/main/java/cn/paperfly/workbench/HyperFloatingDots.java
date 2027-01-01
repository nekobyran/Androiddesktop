package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/**
 * Refined iPadOS / HyperOS-style bare three-dot floating handle centred at the top of a ribbon window.
 * Renders three clean neutral-gray dots via {@link WindowHandleRenderer} without any capsule box.
 */
@SuppressLint("ViewConstructor")
final class HyperFloatingDots extends View {
    static final int TOUCH_WIDTH_DP = 52;
    static final int TOUCH_HEIGHT_DP = 24;

    interface Actions {
        void onTap(View anchor);
        boolean onLiftStart();
        void onLiftMove(float dx, float dy);
        void onLiftEnd(boolean commit);
    }

    private final Actions actions;
    private final int touchSlop;
    private final WindowHandleRenderer handleRenderer = new WindowHandleRenderer();
    private boolean focusedStyle = true;
    private boolean verticalDrag;
    private String appName = "";
    private boolean pressed;
    private float downRawX, downRawY;
    private boolean tracking, lifting;

    HyperFloatingDots(Context context, String appName, Actions actions) {
        super(context);
        this.actions = actions;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        name(appName);
        setFocusable(true);
    }

    void name(String appName) {
        this.appName = appName == null ? "" : appName;
        setContentDescription("窗口操作：" + this.appName);
        updateTooltip();
    }

    void setVerticalDrag(boolean vertical) {
        if (verticalDrag == vertical) return;
        verticalDrag = vertical;
        updateTooltip();
    }

    private void updateTooltip() {
        setTooltipText(appName + (verticalDrag ? " · 轻点打开窗口菜单，上下拖动换位" : " · 轻点打开窗口菜单，左右拖动换位"));
    }

    void setFocusedStyle(boolean focused) {
        if (focusedStyle == focused) return;
        focusedStyle = focused;
        invalidate();
    }

    void position(float windowLeft, float windowTop, float windowWidth, float z) {
        int touchW = dp(TOUCH_WIDTH_DP);
        int touchH = dp(TOUCH_HEIGHT_DP);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
        if (lp.width != touchW || lp.height != touchH) {
            lp.width = touchW;
            lp.height = touchH;
            setLayoutParams(lp);
        }
        setTranslationX(windowLeft + (windowWidth - touchW) * 0.5f);
        setTranslationY(windowTop + dp(verticalDrag ? 5 : 2));
        setTranslationZ(z);
    }

    @Override protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        handleRenderer.draw(canvas, getWidth() * 0.5f, 8.5f * d, d, focusedStyle, pressed || lifting, false);
    }

    boolean cancelGesture() {
        if (pressed) {
            pressed = false;
            invalidate();
        }
        if (!tracking) return false;
        tracking = false;
        if (lifting) {
            lifting = false;
            actions.onLiftEnd(false);
        }
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        cancelGesture();
        super.onDetachedFromWindow();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelGesture();
            tracking = true;
            downRawX = event.getRawX();
            downRawY = event.getRawY();
            pressed = true;
            invalidate();
            return true;
        }
        if (!tracking) return true;
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1) {
            cancelGesture();
            return true;
        }
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP) return true;

        // Moving this View changes local coordinates on every frame.
        float dx = event.getRawX() - downRawX;
        float dy = event.getRawY() - downRawY;
        if (!lifting && Math.max(Math.abs(dx), Math.abs(dy)) > touchSlop) {
            boolean wrongAxis = verticalDrag ? Math.abs(dy) <= Math.abs(dx) : Math.abs(dx) <= Math.abs(dy);
            if (wrongAxis || !actions.onLiftStart()) {
                tracking = false;
                if (pressed) {
                    pressed = false;
                    invalidate();
                }
                return true;
            }
            lifting = true;
            invalidate();
        }
        if (lifting) actions.onLiftMove(dx, dy);
        if (action == MotionEvent.ACTION_UP && tracking) {
            tracking = false;
            pressed = false;
            invalidate();
            if (lifting) {
                lifting = false;
                actions.onLiftEnd(true);
            } else {
                performClick();
            }
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        actions.onTap(this);
        return true;
    }

    private int dp(float value) { return WorkbenchUi.dp(getContext(), value); }
}
