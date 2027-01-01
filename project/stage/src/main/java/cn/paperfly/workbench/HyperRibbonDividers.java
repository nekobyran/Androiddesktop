package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/**
 * Interactive dividers and edge gestures for HyperOS-style multi-split.
 * - Dragging a divider resizes the chosen pane. A pinned end pane can fill
 *   released space, while other panes keep their widths and translate.
 * - Dragging a partially visible pane or the exposed side margin pans the ribbon.
 * - Zero per-frame allocations in onDraw/onTouchEvent.
 */
@SuppressLint("ViewConstructor")
final class HyperRibbonDividers extends FrameLayout {
    interface Listener {
        void onResizeStart(int leftWindowIndex, int rightWindowIndex, float deltaX);
        void onResizePreview(int leftWindowIndex, int rightWindowIndex, float deltaX);
        void onResizeEnd(int leftWindowIndex, int rightWindowIndex, float deltaX, float velocityX, boolean commit);
        void onScrollStart();
        void onScrollBy(float deltaScrollX);
        void onScrollEnd(float velocityX, long releaseTimeMs);
    }

    private enum DragMode { NONE, PENDING, RESIZE, PENDING_PAN, PAN, IME_GUARD }

    private final Listener listener;
    interface Tap { void onTap(String firstWindow, String secondWindow, float x); }
    private final Tap tap;
    interface ImeTouch { HyperImeLayout.Touch target(HyperRibbonSession.LayoutSnapshot layout, float x, float y); }
    private final ImeTouch imeTouch;
    private final Consumer<String> reveal;
    private String pendingPeek;
    private final Runnable addApp;
    private LinearLayout addButton;
    private android.widget.ImageView addIcon;
    private View addSpacer;
    private TextView addLabel;
    private boolean addCompactVisual;
    private final int touchSlop;
    private int linkedIndex = -1;
    private float startRawX, lastRawX;
    private float startRawY, lastRawY;
    private boolean tapCandidate;
    private long lastMotionTime;
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF drawRect = new RectF();

    private HyperRibbonSession.LayoutSnapshot snapshot;
    // Live rendered pane edges along the primary axis so dividers follow spring transitions smoothly.
    private float[] paneStarts = new float[8];
    private float[] paneEnds = new float[8];
    private boolean hasTrackedPanes;
    private float pairLeft, pairRight;
    private DragMode dragMode = DragMode.NONE;
    private int activeLeftIndex = -1;
    private int activeRightIndex = -1;
    private VelocityTracker velocityTracker;

    HyperRibbonDividers(Context context, Listener listener, Tap tap,
                        Consumer<String> reveal, Runnable addApp, ImeTouch imeTouch) {
        super(context);
        this.listener = listener;
        this.tap = tap;
        this.imeTouch = imeTouch;
        this.reveal = reveal;
        this.addApp = addApp;
        setWillNotDraw(false);
        touchSlop = android.view.ViewConfiguration.get(context).getScaledTouchSlop();
        handlePaint.setStyle(Paint.Style.FILL);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    boolean dragging() { return dragMode == DragMode.RESIZE || dragMode == DragMode.PAN; }

    void setLinkedIndex(int index) {
        if (index == linkedIndex) return;
        linkedIndex = index;
        invalidate();
    }

    void update(HyperRibbonSession.LayoutSnapshot next) {
        if (next != snapshot) {
            // A moving seam or a replaced pane must not retarget a pending tap.
            tapCandidate = false;
            updateAddButton(next);
        }
        snapshot = next;
        pairLeft = pairRight = Float.NaN;
        hasTrackedPanes = false;
        if (next != null) {
            int n = next.order.size();
            if (paneStarts.length < n) {
                paneStarts = new float[n];
                paneEnds = new float[n];
            }
            for (int i = 0; i < n; i++) {
                paneStarts[i] = Float.NaN;
                paneEnds[i] = Float.NaN;
            }
        }
        int vis = next == null ? GONE : VISIBLE;
        if (getVisibility() != vis) setVisibility(vis);
        if (next != null) invalidate();
    }

    // Use the rendered edges during the spring. Hide the seam while windows
    // cross over each other or are still moving in from another layout.
    void trackPair(String id, float left, float right) {
        if (id.equals(snapshot.order.get(0))) pairLeft = right;
        else if (id.equals(snapshot.order.get(1))) pairRight = left;
    }

    void trackPane(String id, float start, float end) {
        if (snapshot == null || snapshot.pairSplit) return;
        int idx = snapshot.order.indexOf(id);
        if (idx < 0 || idx >= paneStarts.length) return;
        paneStarts[idx] = start;
        paneEnds[idx] = end;
        hasTrackedPanes = true;
    }

    private float screenPos(HyperRibbonSession.DividerHandle handle) {
        if (snapshot.pairSplit) return handle.pairGripX(pairLeft, pairRight, snapshot.gapPx);
        if (hasTrackedPanes) {
            float halfGap = snapshot.gapPx * 0.5f;
            int leftIdx = handle.leftWindowIndex;
            int rightIdx = handle.rightWindowIndex;
            float leftEnd = leftIdx >= 0 && leftIdx < paneEnds.length ? paneEnds[leftIdx] : Float.NaN;
            float rightStart = rightIdx >= 0 && rightIdx < paneStarts.length ? paneStarts[rightIdx] : Float.NaN;
            if (!Float.isNaN(leftEnd) && !Float.isNaN(rightStart)) {
                return (leftEnd + rightStart) * 0.5f;
            }
            if (!Float.isNaN(leftEnd)) return leftEnd + halfGap;
            if (!Float.isNaN(rightStart)) return rightStart - halfGap;
        }
        return handle.screenPos(snapshot.vertical);
    }

    private void updateAddButton(HyperRibbonSession.LayoutSnapshot next) {
        StageLayout.Bounds slot = next == null ? null : next.addSlot;
        if (slot == null) {
            if (addButton != null) addButton.setVisibility(GONE);
            return;
        }
        boolean compactSide = (next.vertical ? slot.height() : slot.width()) < dp(104f);
        if (addButton == null) {
            addButton = WorkbenchUi.column(getContext());
            addButton.setGravity(Gravity.CENTER);
            addButton.setFocusable(true);
            addIcon = WorkbenchUi.icon(getContext(), WorkbenchIcon.Kind.PLUS, WorkbenchUi.ACCENT);
            addButton.addView(addIcon, new LinearLayout.LayoutParams(Math.round(dp(40)), Math.round(dp(40))));
            addSpacer = new View(getContext());
            addButton.addView(addSpacer, new LinearLayout.LayoutParams(1, Math.round(dp(10))));
            addLabel = WorkbenchUi.text(getContext(), "", 16, WorkbenchUi.INK);
            addLabel.setGravity(Gravity.CENTER);
            addLabel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addButton.addView(addLabel);
            addButton.setOnClickListener(v -> addApp.run());
            addView(addButton);
            addCompactVisual = !compactSide; // force initial style bind
        }
        if (addCompactVisual != compactSide) {
            addCompactVisual = compactSide;
            float radiusDp = compactSide ? HyperRibbonSession.CORNER_RADIUS_DP : HyperRibbonSession.PAIR_CORNER_RADIUS_DP;
            addButton.setBackground(WorkbenchUi.touchBorder(getContext(), 0x9916181d, WorkbenchUi.RIM, radiusDp));
            int iconPx = Math.round(dp(compactSide ? 24f : 40f));
            LinearLayout.LayoutParams iconLp = (LinearLayout.LayoutParams) addIcon.getLayoutParams();
            iconLp.width = iconPx;
            iconLp.height = iconPx;
            addIcon.setLayoutParams(iconLp);
            addSpacer.setVisibility(compactSide ? GONE : VISIBLE);
            addLabel.setVisibility(compactSide ? GONE : VISIBLE);
        }
        String label = next.order.isEmpty() ? "添加第一个应用" : "添加第二个应用";
        addLabel.setText(label);
        addButton.setContentDescription(label);
        LayoutParams params = new LayoutParams(Math.round(slot.width()), Math.round(slot.height()));
        params.leftMargin = Math.round(slot.left);
        params.topMargin = Math.round(slot.top);
        addButton.setLayoutParams(params);
        addButton.setVisibility(VISIBLE);
    }

    void cancel() {
        recycleVelocityTracker();
        pendingPeek = null;
        if (dragMode == DragMode.PENDING || dragMode == DragMode.PENDING_PAN || dragMode == DragMode.IME_GUARD) {
            dragMode = DragMode.NONE;
            activeLeftIndex = activeRightIndex = -1;
        } else if (dragMode == DragMode.RESIZE) {
            int left = activeLeftIndex;
            int right = activeRightIndex;
            dragMode = DragMode.NONE;
            activeLeftIndex = -1;
            activeRightIndex = -1;
            listener.onResizeEnd(left, right, 0f, 0f, false);
            invalidate();
        } else if (dragMode == DragMode.PAN) {
            dragMode = DragMode.NONE;
            listener.onScrollEnd(0f, 0L);
            invalidate();
        }
    }

    private void startVelocityTracker(MotionEvent event) {
        recycleVelocityTracker();
        lastMotionTime = event.getEventTime();
        velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(event);
    }

    private float consumeVelocity(boolean vertical) {
        if (velocityTracker == null) return 0f;
        velocityTracker.computeCurrentVelocity(1000, 12000f);
        return vertical ? velocityTracker.getYVelocity() : velocityTracker.getXVelocity();
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        HyperRibbonSession.LayoutSnapshot s = snapshot;
        if (s == null || s.order.isEmpty()) return;

        float pillW = dp(2f), activePillW = dp(3f);
        boolean pair = s.pairSplit;
        float pillH = dp(pair ? 44f : 34f), activePillH = dp(56f);
        float midX = s.viewportWidth * 0.5f;
        float midY = (s.top + s.bottom) * 0.5f;

        for (HyperRibbonSession.DividerHandle h : s.handles) {
            boolean active = dragMode == DragMode.RESIZE && h.matches(activeLeftIndex, activeRightIndex);
            if (!h.isInner() && !active) continue;
            float pos = screenPos(h);
            float extent = s.axisExtent();
            if (pos < -dp(12) || pos > extent + dp(12)) continue;
            if (pair) {
                if (Float.isNaN(pos)) continue;
                float gap = pairRight - pairLeft;
                float half = (gap <= s.gapPx + 3f ? gap : s.gapPx) * .5f;
                handlePaint.setColor(0xff191a1d);
                canvas.drawRect(Math.max(pairLeft, pos - half), s.top, Math.min(pairRight, pos + half), s.bottom, handlePaint);
            }
            float thickness = Math.min(active ? activePillW : pillW, s.gapPx);
            float length = active ? activePillH : pillH;
            handlePaint.setColor(linkedIndex >= 0 && h.leftWindowIndex == linkedIndex && h.isInner()
                    ? StageScrollLink.HIGHLIGHT : active ? 0xe8ffffff : pair ? 0xbfffffff : 0x99ffffff);
            if (s.vertical) {
                drawRect.set(midX - length * 0.5f, pos - thickness * 0.5f,
                        midX + length * 0.5f, pos + thickness * 0.5f);
            } else {
                drawRect.set(pos - thickness * 0.5f, midY - length * 0.5f,
                        pos + thickness * 0.5f, midY + length * 0.5f);
            }
            canvas.drawRoundRect(drawRect, thickness * 0.5f, thickness * 0.5f, handlePaint);
        }
    }

    /** Avoid intercepting taps on a fully visible window's top three-dot handle in vertical mode. */
    private boolean hitsVerticalWindowDots(HyperRibbonSession.LayoutSnapshot s, float x, float y) {
        if (!s.vertical) return false;
        float halfW = dp(HyperFloatingDots.TOUCH_WIDTH_DP * 0.5f + 4f);
        float dotsH = dp(HyperFloatingDots.TOUCH_HEIGHT_DP + 6f);
        for (int i = 0, n = s.order.size(); i < n; i++) {
            String id = s.order.get(i);
            if (s.isPartiallyOffScreen(id)) continue;
            StageLayout.Bounds b = s.boundsOf(id);
            if (b == null) continue;
            float cx = (b.left + b.right) * 0.5f;
            if (x >= cx - halfW && x <= cx + halfW && y >= b.top && y <= b.top + dotsH) {
                return true;
            }
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        // A lost UP/CANCEL must not leave a texture hidden on the next press.
        if (action == MotionEvent.ACTION_DOWN && dragMode != DragMode.NONE) cancel();
        if (dragMode == DragMode.IME_GUARD) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) cancel();
            return true;
        }
        HyperRibbonSession.LayoutSnapshot s = snapshot;
        if (s == null || s.order.isEmpty()) return false;
        boolean vert = s.vertical;
        if (action == MotionEvent.ACTION_DOWN) {
            float x = event.getX(), y = event.getY();
            if (y >= s.top && y <= s.bottom && x >= 0f && x <= s.viewportWidth) {
                boolean finger = event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
                if (s.compactPortrait && finger) {
                    HyperImeLayout.Touch target = imeTouch.target(s, x, y);
                    if (target == HyperImeLayout.Touch.KEYBOARD) return false;
                    if (target == HyperImeLayout.Touch.GUARD) {
                        dragMode = DragMode.IME_GUARD;
                        return true;
                    }
                }
                if (hitsVerticalWindowDots(s, x, y)) return false;
                boolean nearGrip = vert
                        ? Math.abs(x - s.viewportWidth * 0.5f) <= dp(32f)
                        : Math.abs(y - (s.top + s.bottom) * 0.5f) <= dp(24f);
                float hitRadius = s.dividerHitRadius(nearGrip, finger);
                float axisCoord = vert ? y : x;
                HyperRibbonSession.DividerHandle best = null;
                float bestDist = hitRadius;
                for (HyperRibbonSession.DividerHandle h : s.handles) {
                    float dist = Math.abs(axisCoord - screenPos(h));
                    if (dist <= bestDist && (h.isInner() || dist <= dp(20f))) {
                        bestDist = dist;
                        best = h;
                    }
                }
                String peek = s.peekAt(x, y);
                if (s.prefersPan(x, y, dp(HyperFloatingDots.TOUCH_HEIGHT_DP + 2),
                        best != null && nearGrip, peek)) {
                    tapCandidate = false;
                    pendingPeek = peek;
                    dragMode = DragMode.PENDING_PAN;
                } else if (best != null) {
                    tapCandidate = best.isInner();
                    dragMode = DragMode.PENDING;
                    activeLeftIndex = best.leftWindowIndex;
                    activeRightIndex = best.rightWindowIndex;
                } else {
                    return false;
                }
                startRawY = lastRawY = event.getRawY();
                startRawX = lastRawX = event.getRawX();
                startVelocityTracker(event);
                return true;
            }
            return false;
        }
        if (dragMode == DragMode.NONE) return false;
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1) {
            cancel();
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && velocityTracker != null) {
            velocityTracker.addMovement(event);
            lastMotionTime = event.getEventTime();
        }
        float rawDx = event.getRawX() - startRawX;
        float rawDy = event.getRawY() - startRawY;
        float primaryDelta = vert ? rawDy : rawDx;
        float crossDelta = vert ? rawDx : rawDy;
        if (dragMode == DragMode.PENDING || dragMode == DragMode.PENDING_PAN) {
            if (Math.abs(crossDelta) > touchSlop && Math.abs(crossDelta) >= Math.abs(primaryDelta)) {
                cancel();
                return true;
            }
            if (Math.abs(primaryDelta) <= touchSlop) {
                if (action == MotionEvent.ACTION_UP) {
                    int left = activeLeftIndex, right = activeRightIndex;
                    String peek = pendingPeek;
                    cancel();
                    if (peek != null && s.isOnScreen(peek) && s.isPartiallyOffScreen(peek)) {
                        reveal.accept(peek);
                    } else if (tapCandidate && left >= 0 && right == left + 1 && right < s.order.size()
                            && event.getEventTime() - event.getDownTime() < android.view.ViewConfiguration.getLongPressTimeout()) {
                        float tapPos = (vert ? event.getY() : event.getX()) - primaryDelta;
                        tap.onTap(s.order.get(left), s.order.get(right), tapPos);
                    }
                }
                return true;
            }
            if (dragMode == DragMode.PENDING_PAN) {
                pendingPeek = null;
                dragMode = DragMode.PAN;
                listener.onScrollStart();
            } else {
                dragMode = DragMode.RESIZE;
                listener.onResizeStart(activeLeftIndex, activeRightIndex, primaryDelta);
                invalidate();
                if (action == MotionEvent.ACTION_MOVE) return true;
            }
        }
        if (dragMode == DragMode.PAN && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            float step;
            if (vert) {
                step = event.getRawY() - lastRawY;
                lastRawY = event.getRawY();
            } else {
                step = event.getRawX() - lastRawX;
                lastRawX = event.getRawX();
            }
            if (step != 0f) listener.onScrollBy(-step);
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (dragMode == DragMode.RESIZE) listener.onResizePreview(activeLeftIndex, activeRightIndex, primaryDelta);
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            // VelocityTracker may still contain a fast move from before a stationary hold.
            float vel = event.getEventTime() - lastMotionTime < 80L ? consumeVelocity(vert) : 0f;
            recycleVelocityTracker();
            if (dragMode == DragMode.RESIZE) {
                int left = activeLeftIndex, right = activeRightIndex;
                dragMode = DragMode.NONE;
                activeLeftIndex = activeRightIndex = -1;
                listener.onResizeEnd(left, right, primaryDelta, vel, true);
            } else {
                dragMode = DragMode.NONE;
                listener.onScrollEnd(vel, event.getEventTime());
            }
            invalidate();
            return true;
        }
        return true;
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
