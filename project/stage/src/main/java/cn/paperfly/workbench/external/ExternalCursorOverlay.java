package cn.paperfly.workbench.external;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import cn.paperfly.workbench.external.ExternalPointerTarget.Shape;
import android.view.View;

/**
 * Lightweight hardware-accelerated desktop pointer rendered over the external Presentation.
 * Zero per-frame allocations; auto-fades when idle and wakes instantly on pointer input.
 */
public final class ExternalCursorOverlay extends View {
    private static final long AUTO_HIDE_MS = 6000L;
    private static final long PULSE_DURATION_MS = 180L;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final Path hand = new Path();
    private final Path grab = new Path();
    private final Path fist = new Path();
    private final Path resize = new Path();
    private final ExternalPointerHit hit;
    private Shape hover = Shape.ARROW;
    private long hideAt;
    private final Handler main = new Handler(Looper.getMainLooper());
    private float cursorX = 960f;
    private float cursorY = 540f;
    private float scale = 1.35f;
    private boolean visible;
    private boolean dragging;
    private boolean mousePress;
    private boolean pulseActive;
    private boolean secondaryPulse;
    private final Runnable hideIdle = new Runnable() {
        @Override public void run() {
            if (!dragging && SystemClock.uptimeMillis() < hideAt) {
                main.postAtTime(this, hideAt);
                return;
            }
            hideAt = 0;
            if (!dragging) {
                visible = false;
                invalidate();
            }
        }
    };
    private final Runnable clearPulse = () -> {
        pulseActive = false;
        invalidate();
    };

    public ExternalCursorOverlay(Context context) {
        this(context, new ExternalPointerHit());
    }

    ExternalCursorOverlay(Context context, ExternalPointerHit hit) {
        super(context);
        this.hit = hit;
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xFF141820);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(Color.WHITE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        shadowPaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setColor(0x55000000);
        shadowPaint.setStrokeCap(Paint.Cap.ROUND);
        shadowPaint.setStrokeJoin(Paint.Join.ROUND);

        ringPaint.setStyle(Paint.Style.STROKE);
        buildPointers();
    }

    public void setDensityScale(float uiDensity) {
        float next = Math.max(1.0f, Math.min(2.6f, uiDensity));
        if (Math.abs(next - scale) < 0.05f) return;
        scale = next;
        invalidate();
    }

    public void updatePosition(float x, float y, boolean dragging) {
        updatePosition(x, y, dragging, false);
    }

    void updatePosition(float x, float y, boolean dragging, boolean mousePress) {
        this.mousePress = mousePress;
        if (dragging && !this.dragging) hover = hit.at(x, y);
        this.cursorX = x;
        this.cursorY = y;
        this.dragging = dragging;
        this.visible = true;
        scheduleAutoHide();
        invalidate();
    }

    void hideForNativeMouse() {
        if (!visible) return;
        visible = false;
        dragging = false;
        pulseActive = false;
        invalidate();
    }

    void onScroll(float x, float y) {
        // A stationary, visible pointer need not redraw for every wheel tick.
        if (visible && cursorX == x && cursorY == y) scheduleAutoHide();
        else updatePosition(x, y, dragging);
    }

    public void pulseClick(boolean secondary) {
        visible = true;
        pulseActive = true;
        secondaryPulse = secondary;
        main.removeCallbacks(clearPulse);
        main.postDelayed(clearPulse, PULSE_DURATION_MS);
        scheduleAutoHide();
        invalidate();
    }

    private void scheduleAutoHide() {
        if (dragging) return;
        boolean schedule = hideAt == 0;
        hideAt = SystemClock.uptimeMillis() + AUTO_HIDE_MS;
        if (schedule) main.postAtTime(hideIdle, hideAt);
    }

    void cancelDrag() {
        updatePosition(cursorX, cursorY, false);
    }

    private static void fingers(Path path, float index, float middle, float ring, float pinky) {
        path.moveTo(-6, 9);
        path.lineTo(-12, 0);
        path.cubicTo(-14, -4, -10, -5, -7, -1);
        path.lineTo(-7, index);
        path.cubicTo(-7, index - 3, -3, index - 3, -3, index);
        path.lineTo(-3, -2);
        path.lineTo(-3, middle);
        path.cubicTo(-3, middle - 3, 1, middle - 3, 1, middle);
        path.lineTo(1, -2);
        path.lineTo(1, ring);
        path.cubicTo(1, ring - 3, 5, ring - 3, 5, ring);
        path.lineTo(5, -2);
        path.lineTo(5, pinky);
        path.cubicTo(5, pinky - 3, 9, pinky - 3, 9, pinky);
        path.quadTo(9, 5, 5, 9);
        path.close();
    }

    private void buildPointers() {
        fingers(hand, -11, -4, -3, -2);
        fingers(grab, -9, -11, -9, -6);
        fingers(fist, -4, -5, -4, -3);
        resize.moveTo(-12, 0);
        resize.lineTo(-5, -6);
        resize.lineTo(-5, -2);
        resize.lineTo(5, -2);
        resize.lineTo(5, -6);
        resize.lineTo(12, 0);
        resize.lineTo(5, 6);
        resize.lineTo(5, 2);
        resize.lineTo(-5, 2);
        resize.lineTo(-5, 6);
        resize.close();
        arrow.rewind();
        // Crisp 24px-base macOS-inspired desktop pointer tip at (0, 0).
        arrow.moveTo(0f, 0f);
        arrow.lineTo(0f, 18.5f);
        arrow.lineTo(4.4f, 14.4f);
        arrow.lineTo(7.8f, 21.0f);
        arrow.lineTo(10.4f, 19.7f);
        arrow.lineTo(7.1f, 13.3f);
        arrow.lineTo(13.2f, 13.3f);
        arrow.close();
        strokePaint.setStrokeWidth(1.55f);
        shadowPaint.setStrokeWidth(3.2f);
        ringPaint.setStrokeWidth(2.0f);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!visible) return;
        int save = canvas.save();
        canvas.translate(cursorX, cursorY);
        canvas.scale(scale, scale);
        if (!dragging) hover = hit.at(cursorX, cursorY);
        if (!dragging && pulseActive) {
            ringPaint.setColor(secondaryPulse ? 0xCC9CC2FF : 0xCCFFFFFF);
            canvas.drawCircle(0f, 0f, 11.5f, ringPaint);
        }
        Path glyph;
        switch (hover) {
            case HORIZONTAL: glyph = resize; break;
            case VERTICAL: glyph = resize; canvas.rotate(90); break;
            case DIAGONAL_UP: glyph = resize; canvas.rotate(-45); break;
            case DIAGONAL_DOWN: glyph = resize; canvas.rotate(45); break;
            case HAND:
                glyph = dragging && !mousePress ? fist : hand;
                if (glyph == hand) canvas.translate(5, 13);
                break;
            case GRAB: glyph = dragging ? fist : grab; break;
            default: glyph = dragging && !mousePress ? fist : arrow; break;
        }
        canvas.drawPath(glyph, shadowPaint);
        canvas.drawPath(glyph, fillPaint);
        canvas.drawPath(glyph, strokePaint);
        canvas.restoreToCount(save);
    }

    @Override protected void onDetachedFromWindow() {
        hideAt = 0;
        main.removeCallbacks(hideIdle);
        main.removeCallbacks(clearPulse);
        super.onDetachedFromWindow();
    }
}
