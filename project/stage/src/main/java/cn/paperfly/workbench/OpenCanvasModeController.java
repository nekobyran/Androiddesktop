package cn.paperfly.workbench;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import cn.paperfly.workbench.model.WorkspaceMode;

/** Owns peek and pinch gestures. Stage retains the actual windows and input routing. */
final class OpenCanvasModeController implements StageModeController {
    interface Host {
        void syncWindows();

        StageLayout.Bounds beginPeek(int slot, OpenCanvasLayout target);

        void syncRefreshRate();

        void preview(float progress, float rate);

        void endPeek();

        void focusSlot(int slot);

        void arrange();

        void claimPinch();

        void setOverview(boolean overview);
    }

    private final View scene;
    private final OpenCanvasSession openCanvas;
    private final Host host;
    private final OpenCanvasPeekGesture peek;
    private final OpenCanvasPinchGesture openCanvasPinch;
    private final float[] pinchXs = new float[8], pinchYs = new float[8];
    private int openCanvasPeekSlot = -1;
    private OpenCanvasLayout peekOrigin;
    private boolean openCanvasPeekDragging;
    private float densityOverride;
    private int bottomInsetPx;
    private float wheelAccum;
    private long lastWheelEventMs;
    private long lastWheelSwitchMs;

    OpenCanvasModeController(View scene, OpenCanvasSession session, Host host) {
        this.scene = scene;
        this.openCanvas = session;
        this.host = host;
        peek = new OpenCanvasPeekGesture(ViewConfiguration.get(scene.getContext()).getScaledTouchSlop(),
                scene.getResources().getDisplayMetrics().density);
        openCanvasPinch =
                new OpenCanvasPinchGesture(scene.getResources().getDisplayMetrics().density);
    }

    @Override
    public WorkspaceMode mode() {
        return WorkspaceMode.OPEN_CANVAS;
    }

    @Override
    public void syncWindows() {
        host.syncWindows();
    }

    @Override
    public void onExit() {
        resetPinch();
        cancelPeek();
    }

    boolean pinching() { return openCanvasPinch.isActive(); }

    boolean peekDragging() {
        return openCanvasPeekDragging;
    }

    void resetPinch() {
        openCanvasPinch.reset();
    }

    boolean handlePinch(MotionEvent event, boolean enabled) {
        int action = event.getActionMasked();
        if (!enabled || !openCanvas.canOverview() || action == MotionEvent.ACTION_CANCEL) {
            boolean claimed = openCanvasPinch.isActive();
            if (claimed) resetPinch();
            return claimed && action == MotionEvent.ACTION_CANCEL;
        }
        int pointers = event.getPointerCount();
        if (pointers >= 4) {
            int n = Math.min(pointers, pinchXs.length);
            for (int i = 0; i < n; i++) {
                pinchXs[i] = event.getX(i);
                pinchYs[i] = event.getY(i);
            }
            boolean wasActive = openCanvasPinch.isActive();
            OpenCanvasPinchGesture.Result pinchResult = openCanvasPinch.update(n, pinchXs, pinchYs);
            if (!wasActive && openCanvasPinch.isActive()) {
                host.claimPinch();
            }
            if (pinchResult == OpenCanvasPinchGesture.Result.PINCH_IN) host.setOverview(true);
            else if (pinchResult == OpenCanvasPinchGesture.Result.SPREAD_OUT)
                host.setOverview(false);
            return true;
        } else if (openCanvasPinch.isActive()) {
            if (action == MotionEvent.ACTION_UP) openCanvasPinch.reset();
            return true;
        }

        return false;
    }

    boolean handlesPeek(int slot, boolean down) {
        if (!down) return openCanvasPeekSlot == slot;
        if (openCanvas.isSlotEmpty(slot)) return false;
        OpenCanvasLayout base = layout();
        return base.isPeeking(slot) || base.isThumbnail(slot);
    }

    void setDisplayDensity(float density) {
        densityOverride = density > 0f ? density : 0f;
    }

    void setBottomInset(int insetPx) {
        bottomInsetPx = Math.max(0, insetPx);
    }

    int viewportWidth() {
        return scene.getWidth();
    }

    int viewportHeight() {
        return Math.max(1, scene.getHeight() - bottomInsetPx);
    }

    boolean isCompactPhone() {
        return OpenCanvasLayout.isCompactPhone(viewportWidth(), viewportHeight(), effectiveDensity());
    }

    private float effectiveDensity() {
        return densityOverride > 0f ? densityOverride : scene.getResources().getDisplayMetrics().density;
    }

    /** Switches focused virtual-canvas slot on horizontal wheel/trackpad scroll or Shift + vertical wheel. */
    boolean scrollWheel(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_SCROLL || openCanvas.size() < 2
                || openCanvasPeekDragging || pinching()) {
            return false;
        }
        float h = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
        float v = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
        boolean shift = (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0;
        float delta = Math.abs(h) > 0.01f ? h : (shift && Math.abs(v) > 0.01f ? -v : 0f);
        if (delta == 0f) return false;
        long now = SystemClock.uptimeMillis();
        if (now - lastWheelSwitchMs < 260L) {
            wheelAccum = 0f;
            return true;
        }
        if (now - lastWheelEventMs > 350L || (wheelAccum != 0f && Math.signum(delta) != Math.signum(wheelAccum))) {
            wheelAccum = 0f;
        }
        lastWheelEventMs = now;
        wheelAccum += delta;
        if (Math.abs(wheelAccum) < 0.40f) return true;
        int next = openCanvas.stepOccupiedSlot(wheelAccum > 0f ? 1 : -1);
        wheelAccum = 0f;
        if (next < 0) return false;
        lastWheelSwitchMs = now;
        host.focusSlot(next);
        return true;
    }

    OpenCanvasLayout layout() {
        return openCanvas.layout(viewportWidth(), viewportHeight(), effectiveDensity());
    }

    void cancelPeek() {
        if (openCanvasPeekDragging) host.endPeek();
        openCanvasPeekSlot = -1;
        openCanvasPeekDragging = false;
        peekOrigin = null;
    }

    private void cancelAndSettlePeek() {
        boolean displaced = openCanvasPeekDragging;
        cancelPeek();
        if (displaced) {
            host.arrange();
            host.syncRefreshRate();
        }
    }

    boolean handlePeek(int slot, MotionEvent event) {
        if (scene.getWidth() == 0) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // A split touch stream can start another local DOWN without a prior CANCEL.
            if (openCanvasPeekDragging) cancelAndSettlePeek();
            // Let a running spring continue under a tap. Take over only once the axis locks.
            openCanvasPeekSlot = slot;
            peekOrigin = layout();
            peek.begin(peekOrigin.peekEdge(slot), event.getRawX(), event.getRawY(), event.getEventTime());
            return true;
        }
        if (openCanvasPeekSlot != slot) return false;
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1 || peekOrigin != layout()) {
            cancelAndSettlePeek();
            return true;
        }
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP) return true;
        peek.move(event.getRawX(), event.getRawY(), event.getEventTime());
        if (!openCanvasPeekDragging && peek.dragging()) {
            openCanvasPeekDragging = true;
            OpenCanvasLayout target = peekOrigin.focusedOn(slot);
            peek.setPath(host.beginPeek(slot, target), target.screenBounds(slot));
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (openCanvasPeekDragging) host.preview(peek.progress(), 0f);
            return true;
        }
        boolean commit = peek.commit();
        boolean displaced = openCanvasPeekDragging;
        if (displaced) host.preview(peek.progress(), commit ? peek.releaseRate() : 0f);
        cancelPeek();
        if (commit) host.focusSlot(slot);
        else if (displaced) host.arrange();
        host.syncRefreshRate();
        return true;
    }
}
