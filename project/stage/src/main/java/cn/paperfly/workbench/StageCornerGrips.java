package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import cn.paperfly.workbench.model.WorkspaceStyle;
import java.util.List;
import java.util.function.Predicate;

/** Non-modal corner affordances. Observe DOWN in normal Z order, claim only a drag. */
@SuppressLint("ViewConstructor") // Always created with the owning Stage, never inflated.
final class StageCornerGrips extends View {
    interface Host {
        StageCornerGesture begin(boolean right, float widthDp, float heightDp);
        boolean valid();
        void preview(WorkspaceStyle style);
        void finish(WorkspaceStyle result, boolean toScreen);
        void holdDock();
        void exclusionsChanged();
    }

    // Keep both anchors for card width and label centering, even with one grip.
    private static final boolean SHOW_RIGHT_GRIP = false;
    private final Host host;
    private final StageCornerGesture.Corner left = new StageCornerGesture.Corner(false);
    private final StageCornerGesture.Corner right = new StageCornerGesture.Corner(true);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arc = new Path();
    private final int slop;
    private StageCornerGesture gesture;
    private boolean rightPressed, claimed, swallow, previewPosted;
    private float startX, startY, centerY;
    private long downTime;
    private int shown;
    private String label;
    private final Runnable previewFrame = this::applyPreview;

    private void applyPreview() {
        previewPosted = false;
        if (gesture == null) return;
        if (host.valid()) host.preview(gesture.result());
        else cancel();
    }

    StageCornerGrips(Context context, Host host) {
        super(context);
        this.host = host;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setTextAlign(Paint.Align.CENTER);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(INVISIBLE);
    }

    void place(float[] bounds, StageLayout layout, float density, View dock) {
        float x = bounds[0], r = bounds[2], b = bounds[3], width = r - x;
        if (width < 2 * StageCornerGesture.TARGET * density || b - bounds[1] < 48 * density) {
            hide();
            return;
        }
        float dl = 0, dr = 0, dt = 0;
        if (dock != null && dock.getVisibility() == VISIBLE) {
            dl = dock.getX();
            dr = dl + dock.getWidth();
            dt = dock.getY();
        }
        float free = (layout.bottomRail() ? layout.railTop() : layout.viewportHeight()) - b;
        float lSpace = x, rSpace = layout.viewportWidth() - r;
        if (!layout.horizontalRail()) {
            if (layout.railLeft() == 0) lSpace -= layout.railWidth();
            else rSpace -= layout.railWidth();
        }
        boolean changed = getVisibility() != VISIBLE || left.x != x || right.x != r || left.y != b
                || left.density != density || centerY != (bounds[1] + b) * .5f;
        left.place(x, b, width, lSpace, free, dl, dr, dt, density);
        right.place(r, b, width, rSpace, free, dl, dr, dt, density);
        centerY = (bounds[1] + b) * .5f;
        if (changed) {
            // The Stage survives density changes. Keep the handles above the primary
            // card (40 dp) and below banners, dividers and the Dock.
            setTranslationZ(Math.round(46 * density));
            arc.rewind();
            // Use the card's circle center, keeping a uniform inset throughout the bend.
            float center = StagePresentation.PRIMARY_CORNER_DP;
            float inset = 6, far = 2 * center - inset;
            arc.moveTo(inset, -left.reach);
            arc.arcTo(inset, -far, far, -inset, 180, -90, false);
            arc.lineTo(left.reach, -inset);
            setVisibility(VISIBLE);
            invalidate();
            if (!tracking()) host.exclusionsChanged();
        }
    }

    void hide() {
        if (getVisibility() == VISIBLE) {
            setVisibility(INVISIBLE);
            host.exclusionsChanged();
        }
    }

    void addExclusions(List<Rect> scene, List<Rect> touch, int ox, int oy) {
        if (getVisibility() != VISIBLE) return;
        addEdge(left, scene, touch, ox, oy);
        if (SHOW_RIGHT_GRIP) addEdge(right, scene, touch, ox, oy);
    }

    private void addEdge(StageCornerGesture.Corner c, List<Rect> scene, List<Rect> touch, int ox, int oy) {
        int band = Math.round(24 * c.density);
        int l = Math.max(0, Math.round(c.left())), r = Math.min(getWidth(), Math.round(c.right()));
        if (l >= band && r <= getWidth() - band) return;
        int t = Math.round(c.top()), b = Math.round(c.bottom());
        if (r <= l || b <= t) return;
        scene.add(new Rect(l, t, r, b));
        touch.add(new Rect(l + ox, t + oy, r + ox, b + oy));
    }

    boolean tracking() { return gesture != null; }
    boolean dragging() { return claimed; }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() != MotionEvent.ACTION_DOWN || tracking() || e.getPointerCount() != 1
                || StylusInputPolicy.isStylusOrPalmPointer(e.getToolType(0), e.getSource())
                || e.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) return false;
        float x = e.getX(), y = e.getY();
        rightPressed = SHOW_RIGHT_GRIP && right.hit(x, y);
        if (!rightPressed && !left.hit(x, y)) return false;
        gesture = host.begin(rightPressed, (right.x - left.x) / left.density, (left.y - centerY) * 2 / left.density);
        if (gesture == null) return false;
        startX = e.getRawX();
        startY = e.getRawY();
        downTime = e.getDownTime();
        shown = gesture.size;
        // On the visible grip never press a control underneath. In the padding only
        // a real drag cancels the app, leaving normal taps and long presses intact.
        return y >= left.y || x < left.x || x >= right.x || (rightPressed ? right : left).onMark(x,y);
    }

    boolean intercept(MotionEvent e, Predicate<MotionEvent> downstream) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancel();
            swallow = false;
            return false;
        }
        if (swallow) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) swallow = false;
            return true;
        }
        if (!tracking()) return false;
        boolean up = action == MotionEvent.ACTION_UP;
        if (action == MotionEvent.ACTION_CANCEL || e.getPointerCount() != 1 || e.getDownTime() != downTime
                || !host.valid() || (!claimed && e.getEventTime() - downTime >= ViewConfiguration.getLongPressTimeout())) {
            cancel();
            return swallow;
        }
        float dx = e.getRawX() - startX, dy = e.getRawY() - startY;
        if (!claimed) {
            if (dx * dx + dy * dy < slop * slop) {
                if (up) gesture = null;
                return false;
            }
            MotionEvent cancel = MotionEvent.obtain(e);
            try {
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                downstream.test(cancel);
            } finally { cancel.recycle(); }
            if (gesture == null) return true;
            claimed = true;
            host.holdDock();
        }
        boolean armed = gesture.armed;
        gesture.move(dx / left.density, dy / left.density);
        if (up) {
            boolean handoff = gesture.armed && armed;
            finish(!handoff && gesture.changed() ? gesture.result() : null, handoff);
        } else {
            if (armed != gesture.armed && gesture.armed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (shown != gesture.size && !previewPosted) {
                previewPosted = true;
                postOnAnimation(previewFrame);
            }
            if (label == null || shown != gesture.size || armed != gesture.armed) {
                shown = gesture.size;
                label = gesture.armed ? "松手切回原屏" : gesture.rail ? "应用栏  " + shown + " dp" : "主窗  " + shown + "%";
                invalidate();
            }
        }
        return true;
    }

    void cancel() {
        if (claimed) {
            swallow = true;
            finish(null, false);
        } else gesture = null;
    }

    private void finish(WorkspaceStyle result, boolean handoff) {
        if (previewPosted) removeCallbacks(previewFrame);
        gesture = null;
        label = null;
        claimed = previewPosted = false;
        invalidate();
        host.finish(result, handoff);
        host.holdDock();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        drawCorner(canvas, left, claimed && !rightPressed);
        if (SHOW_RIGHT_GRIP) drawCorner(canvas, right, claimed && rightPressed);
        if (label == null) return;
        float d = left.density, x = (left.x + right.x) * .5f;
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(16 * d);
        float half = paint.measureText(label) * .5f + 16 * d;
        paint.setColor(gesture.armed ? 0xf506705e : 0xe319202c);
        canvas.drawRoundRect(x - half, centerY - 21*d, x + half, centerY + 21*d, 21*d, 21*d, paint);
        paint.setColor(0xffffffff);
        canvas.drawText(label, x, centerY - (paint.descent() + paint.ascent()) * .5f, paint);
    }

    private void drawCorner(Canvas canvas, StageCornerGesture.Corner c, boolean active) {
        int save = canvas.save();
        canvas.translate(c.x, c.y);
        canvas.scale(c.sign * c.density, c.density);
        paint.setStyle(Paint.Style.STROKE);
        // Two tones stay legible over both dark and light apps without reading their pixels.
        paint.setStrokeWidth(active ? 7 : 4.5f);
        paint.setColor(active ? 0xb5ffffff : 0x50ffffff);
        canvas.drawPath(arc, paint);
        paint.setStrokeWidth(active ? 5.5f : 3);
        paint.setColor(active ? 0xff099c82 : 0x66666c76);
        canvas.drawPath(arc, paint);
        canvas.restoreToCount(save);
    }
}
