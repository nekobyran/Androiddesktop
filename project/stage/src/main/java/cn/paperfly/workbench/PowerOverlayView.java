package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Optional compact floating pill showing live battery power and temperature inside StageActivity.
 * Supports free dragging within safe bounds and tapping to open the Memory & Power detail dialog.
 */
@SuppressLint("ViewConstructor")
final class PowerOverlayView extends LinearLayout {
    static final int COLOR_CHARGING = 0xff7ab8ff;
    static final int COLOR_WARM = 0xffffca64;
    static final int COLOR_HOT = WorkbenchUi.DANGER;

    private final View dot;
    private final TextView label;
    private final GradientDrawable dotDrawable;
    private final Runnable onTap;
    private final int touchSlop;
    private final RectF safeBounds = new RectF();

    // Normalized position within safeBounds (default top-right corner).
    private float normX = 1f;
    private float normY = 0f;
    private boolean dragging;
    private float downRawX, downRawY, startTx, startTy;
    private String lastText = "";
    private int lastTextColor;
    private int lastDotColor;

    PowerOverlayView(Context context, Runnable onTap) {
        super(context);
        this.onTap = onTap;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setFocusable(true);
        setClickable(true);
        int padH = WorkbenchUi.dp(context, 9);
        int padV = WorkbenchUi.dp(context, 5);
        setPadding(padH, padV, padH, padV);
        setMinimumHeight(WorkbenchUi.dp(context, 26));
        GradientDrawable bg = WorkbenchUi.shape(context, 0xb814171c, 999);
        bg.setStroke(Math.max(1, WorkbenchUi.dp(context, 0.75f)), 0x2cffffff);
        setBackground(bg);

        dot = new View(context);
        dotDrawable = WorkbenchUi.shape(context, WorkbenchUi.SUCCESS, 999);
        dot.setBackground(dotDrawable);
        int dotSize = WorkbenchUi.dp(context, 6);
        LayoutParams dotLp = new LayoutParams(dotSize, dotSize);
        dotLp.rightMargin = WorkbenchUi.dp(context, 6);
        addView(dot, dotLp);

        label = WorkbenchUi.text(context, "采样中", 11, 0xf2f5f6f8);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setFontFeatureSettings("tnum");
        label.setMaxLines(1);
        addView(label);

        lastText = "采样中";
        lastTextColor = 0xf2f5f6f8;
        lastDotColor = WorkbenchUi.SUCCESS;
        setContentDescription("实时功耗与温度浮标，点击查看详情，拖动可调整位置");
        setTooltipText("查看内存与功耗详情");

        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) applyPosition();
        });
    }

    static int dotColorFor(PowerMonitorPolicy.Snapshot snapshot) {
        if (snapshot == null || !snapshot.hasAnyMetric()) return WorkbenchUi.MUTED;
        if (snapshot.thermalLevel == PowerMonitorPolicy.ThermalLevel.HOT) return COLOR_HOT;
        if (snapshot.thermalLevel == PowerMonitorPolicy.ThermalLevel.WARM) return COLOR_WARM;
        if (snapshot.powerState == PowerMonitorPolicy.PowerState.CHARGING) return COLOR_CHARGING;
        return WorkbenchUi.SUCCESS;
    }

    static int textColorFor(PowerMonitorPolicy.Snapshot snapshot) {
        if (snapshot == null || !snapshot.hasAnyMetric()) return 0xe6eef2f7;
        if (snapshot.thermalLevel == PowerMonitorPolicy.ThermalLevel.HOT) return COLOR_HOT;
        if (snapshot.thermalLevel == PowerMonitorPolicy.ThermalLevel.WARM) return COLOR_WARM;
        return 0xf2f5f6f8;
    }

    void render(PowerMonitorPolicy.Snapshot snapshot) {
        String text = PowerMonitorPolicy.overlayLabel(snapshot);
        int textColor = textColorFor(snapshot);
        int dotColor = dotColorFor(snapshot);
        if (!text.equals(lastText)) {
            lastText = text;
            label.setText(text);
            setContentDescription("实时功耗与温度，" + text + "，点击查看详情，拖动可调整位置");
        }
        if (textColor != lastTextColor) {
            lastTextColor = textColor;
            label.setTextColor(textColor);
        }
        if (dotColor != lastDotColor) {
            lastDotColor = dotColor;
            dotDrawable.setColor(dotColor);
        }
    }

    void setSafeBounds(float left, float top, float right, float bottom) {
        if (right <= left || bottom <= top) return;
        if (Math.abs(safeBounds.left - left) < 0.5f
                && Math.abs(safeBounds.top - top) < 0.5f
                && Math.abs(safeBounds.right - right) < 0.5f
                && Math.abs(safeBounds.bottom - bottom) < 0.5f) {
            return;
        }
        safeBounds.set(left, top, right, bottom);
        applyPosition();
    }

    private void applyPosition() {
        if (safeBounds.isEmpty() || getWidth() <= 0 || getHeight() <= 0) return;
        float maxX = Math.max(safeBounds.left, safeBounds.right - getWidth());
        float maxY = Math.max(safeBounds.top, safeBounds.bottom - getHeight());
        float tx = safeBounds.left + (maxX - safeBounds.left) * normX;
        float ty = safeBounds.top + (maxY - safeBounds.top) * normY;
        setTranslationX(Math.max(safeBounds.left, Math.min(maxX, tx)));
        setTranslationY(Math.max(safeBounds.top, Math.min(maxY, ty)));
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = false;
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startTx = getTranslationX();
                startTy = getTranslationY();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (!dragging && Math.hypot(dx, dy) >= touchSlop) {
                    dragging = true;
                }
                if (dragging) {
                    float maxX = Math.max(safeBounds.left, safeBounds.right - getWidth());
                    float maxY = Math.max(safeBounds.top, safeBounds.bottom - getHeight());
                    float nx = Math.max(safeBounds.left, Math.min(maxX, startTx + dx));
                    float ny = Math.max(safeBounds.top, Math.min(maxY, startTy + dy));
                    setTranslationX(nx);
                    setTranslationY(ny);
                    float spanX = maxX - safeBounds.left;
                    float spanY = maxY - safeBounds.top;
                    normX = spanX > 1f ? (nx - safeBounds.left) / spanX : 1f;
                    normY = spanY > 1f ? (ny - safeBounds.top) / spanY : 0f;
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dragging && onTap != null) {
                    onTap.run();
                }
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }
}
