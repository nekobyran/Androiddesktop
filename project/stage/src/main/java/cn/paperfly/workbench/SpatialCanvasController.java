package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Choreographer;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Toast;

import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.SpatialCanvasSession.Tile;
import java.util.function.Predicate;

/** A single transparent interaction surface. App bodies stay with Android's normal touch routing. */
@SuppressLint("ViewConstructor")
final class SpatialCanvasController extends View implements StageModeController {
    interface Host {
        void sync();
        void drawWindows();
        void updateActivity(boolean settled);
        void select(String id);
        void windowMenu(String id);
        void showSettings();
        void onMapBoundsChanged();
        boolean tiltBlocked();
    }

    private enum Hit { NONE, PAN, TITLE, TILE, RESIZE, MAP, SETTINGS }
    private final SpatialCanvasSession board;
    private final Host host;
    private float dp;
    private int slop;
    private final int[] origin = new int[2];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final WindowHandleRenderer handleRenderer = new WindowHandleRenderer();
    private Hit hit = Hit.NONE;
    private Tile held;
    private float startX, startY, lastX, lastY, lastSpan;
    private boolean moved, pinching, animating, moving, pendingWake, compact, navigating;
    private float mapX, mapY, mapW, mapH, mapScale, mapOriginX, mapOriginY;
    private long lastFrame;
    private final Choreographer.FrameCallback spring = this::step;
    private final Runnable settle = this::settle;
    private final Runnable prefetch = this::prefetch;
    private SpatialTiltInput tilt;
    private boolean tiltEnabled, tilting, touched, interactive, visible;

    SpatialCanvasController(Context context, SpatialCanvasSession board, Host host) {
        super(context);
        this.board = board;
        this.host = host;
        dp = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        paint.setTextSize(12 * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        setVisibility(GONE);
        setContentDescription(WorkspaceModeSpec.SPATIAL_LABEL + "，轻点右上角的无限屏按钮打开缩放与显示设置");
        setFocusable(true);
        setClickable(true);
    }

    @Override public WorkspaceMode mode() { return WorkspaceMode.SPATIAL_CANVAS; }
    void setDisplayDensity(float density) {
        if (density <= 0f) return;
        if (Math.abs(dp - density) < 0.01f) return;
        dp = density;
        paint.setTextSize(12 * dp);
        invalidate();
    }
    @Override protected void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        dp = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        paint.setTextSize(12 * dp);
    }
    @Override public void onEnter() {
        setVisibility(VISIBLE);
        syncWindows();
        host.onMapBoundsChanged();
    }
    @Override public void onExit() {
        interactive = false;
        setTiltEnabled(false);
        cancel();
        if (board.canRestore()) board.restoreView(false);
        navigating = false;
        setVisibility(GONE);
        host.onMapBoundsChanged();
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        interruptTilt();
        if (hit == Hit.MAP) {
            boolean wasMoving = moving;
            hit = Hit.NONE;
            moved = false;
            board.endMapDrag();
            if (wasMoving && !animating) settle();
            else invalidate();
        }
        host.onMapBoundsChanged();
    }
    @Override public void syncWindows() { host.sync(); }
    @Override protected void onDetachedFromWindow() {
        if (tilt != null) tilt.stop();
        cancel();
        super.onDetachedFromWindow();
    }
    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        this.visible = visible;
        syncTilt();
    }
    @Override public void setChromeInteractive(boolean interactive) {
        this.interactive = interactive;
        syncTilt();
    }
    boolean localDisplay() {
        return getDisplay() != null && getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY;
    }
    boolean tiltSupported() {
        if (tilt == null) tilt = new SpatialTiltInput(this, board);
        return tilt.supported();
    }
    boolean tiltEnabled() { return tiltEnabled; }
    void setTiltEnabled(boolean enabled) {
        tiltEnabled = enabled;
        syncTilt();
        invalidate();
    }
    private void syncTilt() {
        if (!tiltEnabled || !interactive || !visible || !isAttachedToWindow() || !localDisplay()) {
            touched = false;
            if (tilt != null) tilt.stop();
            finishTilt();
            return;
        }
        if (tilt == null) tilt = new SpatialTiltInput(this, board);
        if (!tilt.start()) {
            tiltEnabled = false;
            invalidate();
            Toast.makeText(getContext(), "体感传感器暂不可用，仍可拖动视野", Toast.LENGTH_SHORT).show();
        }
    }
    // Observe the real pointer stream before apps, the map or multi-finger gestures consume it.
    void observeTouch(int action) {
        if (!interactive) return;
        if (action == MotionEvent.ACTION_DOWN) {
            touched = true;
            interruptTilt();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touched = false;
        }
    }
    private void interruptTilt() {
        if (tilt == null) return;
        tilt.reset();
        finishTilt();
    }
    boolean canTilt() {
        return tiltEnabled && !touched && !pinching && hit == Hit.NONE && !animating
                && (!moving || tilting) && board.size() > 0 && !host.tiltBlocked();
    }
    void drawTilt() {
        navigating = tilting = true;
        drawMotion();
    }
    void finishTilt() {
        if (!tilting) return;
        tilting = false;
        settle();
    }
    boolean moving() { return moving; }
    boolean holdingMap() { return hit == Hit.MAP; }
    boolean compact() { return compact; }
    /** Visible top-right minimap width in dp for PowerOverlay collision avoidance. */
    float mapVisibleWidthDp() {
        if (getVisibility() != VISIBLE || getWidth() <= 0 || dp <= 0f) return 0f;
        updateMapRect(getWidth(), getHeight());
        return mapW / dp;
    }
    boolean navigating() { return navigating; }
    boolean enterApp() {
        boolean returning = navigating;
        navigating = false;
        return returning;
    }
    void toggleMap() {
        compact = !compact;
        invalidate();
        host.onMapBoundsChanged();
    }

    /** Fill out with the expanded minimap area reaching the right edge for system back exclusion. */
    boolean mapExclusionRect(android.graphics.Rect out) {
        int w = getWidth(), h = getHeight();
        if (compact || getVisibility() != VISIBLE || w <= 0 || h <= 0) return false;
        updateMapRect(w, h);
        if (mapW <= 0f || mapH <= 0f) return false;
        out.set(Math.max(0, Math.round(mapX)), Math.max(0, Math.round(mapY)),
                w, Math.min(h, Math.round(mapY + mapH + 32 * dp)));
        return !out.isEmpty();
    }

    void cancel() {
        if (tilt != null) tilt.reset();
        touched = tilting = false;
        stopSpring();
        removeCallbacks(settle);
        removeCallbacks(prefetch);
        pendingWake = false;
        moving = false;
        pinching = false;
        hit = Hit.NONE;
        held = null;
        board.endMapDrag();
        board.project(false);
    }

    private void stopSpring() {
        if (animating) Choreographer.getInstance().removeFrameCallback(spring);
        animating = false;
        lastFrame = 0;
    }

    void align(String id) {
        if (board.get(id) == null) return;
        enterApp();
        board.align(id, true);
        startSpring();
    }
    void restoreView() {
        if (!board.canRestore()) return;
        navigating = board.restoreView(true);
        startSpring();
    }
    void arrangeGrid() {
        board.arrangeGrid();
        fitBoard();
    }

    void fitBoard() {
        navigating = true;
        board.fitBoard();
        startSpring();
    }

    private void startSpring() {
        interruptTilt();
        removeCallbacks(settle);
        if (animating) return;
        animating = moving = true;
        Choreographer.getInstance().postFrameCallback(spring);
    }

    private void step(long time) {
        if (!animating) return;
        boolean more = board.step(lastFrame == 0 ? 0 : (time - lastFrame) * 1e-9);
        lastFrame = time;
        if (more) {
            drawMotion();
            Choreographer.getInstance().postFrameCallback(spring);
        } else {
            animating = false;
            lastFrame = 0;
            settle();
        }
    }

    private void drawMotion() {
        moving = true;
        // Camera frames use cached projections. Reconcile only when a window crosses a boundary.
        if (board.project(true) && !pendingWake) {
            pendingWake = true;
            postDelayed(prefetch, 65);
        }
        host.drawWindows();
    }
    private void prefetch() {
        pendingWake = false;
        if (moving && isShown() && !board.preview()) host.updateActivity(false);
    }
    private void settle() {
        removeCallbacks(prefetch);
        pendingWake = false;
        moving = false;
        board.project(false);
        host.drawWindows();
        host.updateActivity(true);
    }

    /** A second finger takes the entire stream, including the first finger, away from the app. */
    boolean handlePinch(MotionEvent e, Predicate<MotionEvent> downstream, boolean allowed) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pinching = false;
            if (animating) {
                stopSpring();
                settle();
            }
            return false;
        }
        if (!pinching) {
            if (!allowed || action != MotionEvent.ACTION_POINTER_DOWN || e.getPointerCount() != 2) return false;
            MotionEvent cancel = MotionEvent.obtain(e);
            try {
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                downstream.test(cancel);
            } finally { cancel.recycle(); }
            stopSpring();
            removeCallbacks(settle);
            getLocationOnScreen(origin);
            navigating = true;
            pinching = true;
            lastSpan = 0;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            pinching = false;
            settle();
        } else if (action == MotionEvent.ACTION_POINTER_UP || e.getPointerCount() != 2) {
            lastSpan = 0;
        } else {
            float x = (e.getRawX(0) + e.getRawX(1)) * .5f - origin[0];
            float y = (e.getRawY(0) + e.getRawY(1)) * .5f - origin[1];
            float span = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
            if (lastSpan > slop && span > slop) {
                board.gesture(lastX, lastY, x, y, span / lastSpan);
                drawMotion();
            }
            lastSpan = span;
            lastX = x;
            lastY = y;
        }
        return true;
    }

    boolean scroll(MotionEvent event) {
        return scroll(event, false);
    }

    boolean scroll(MotionEvent event, boolean stageLocal) {
        if (event.getActionMasked() != MotionEvent.ACTION_SCROLL || pinching || hit != Hit.NONE) return false;
        float dx = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
        float dy = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (dx == 0 && dy == 0) return false;
        float x, y;
        if (stageLocal) {
            x = event.getX() - getLeft();
            y = event.getY() - getTop();
        } else {
            getLocationOnScreen(origin);
            x = event.getRawX() - origin[0];
            y = event.getRawY() - origin[1];
        }
        int meta = event.getMetaState();
        boolean ctrl = (meta & KeyEvent.META_CTRL_ON) != 0;
        boolean shift = (meta & KeyEvent.META_SHIFT_ON) != 0;
        // Let mouse/touchpad scroll pass into app content unless Ctrl/Shift is held or over empty canvas.
        if (!ctrl && !shift && hitsTileContent(x, y)) return false;
        interruptTilt();
        stopSpring();
        navigating = true;
        boolean touchpad = event.isFromSource(InputDevice.SOURCE_TOUCHPAD)
                || event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
        if (shift) {
            board.gesture(x, y, x + dy * 48 * dp, y, 1);
        } else if (!ctrl && (touchpad || dx != 0)) {
            board.gesture(x, y, x - dx * 48 * dp, y + dy * 48 * dp, 1);
        } else {
            board.gesture(x, y, x, y, (float) Math.exp(dy * .13f));
        }
        drawMotion();
        removeCallbacks(settle);
        postDelayed(settle, 100);
        return true;
    }

    private boolean hitsTileContent(float x, float y) {
        if (x >= mapX && x <= mapX + mapW && y >= mapY && y < mapY + mapH + 32 * dp) return false;
        for (int i = board.size() - 1; i >= 0; i--) {
            Tile t = board.at(i);
            if (!t.visible) continue;
            if (x >= t.left && x <= t.right && y >= t.top && y <= t.bottom) return true;
        }
        return false;
    }

    boolean shortcut(KeyEvent event) {
        if (!event.isCtrlPressed() || !event.isAltPressed()) return false;
        int key = event.getKeyCode();
        if (key != KeyEvent.KEYCODE_EQUALS && key != KeyEvent.KEYCODE_MINUS && key != KeyEvent.KEYCODE_0)
            return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (key == KeyEvent.KEYCODE_0) fitBoard();
            else zoom(key == KeyEvent.KEYCODE_EQUALS ? 1.25f : .8f);
        }
        return true;
    }

    void zoom(float factor) {
        navigating = true;
        board.fly(board.centerX(), board.centerY(), board.zoom() * factor, true);
        startSpring();
    }

    private float handleCenterX(Tile t) {
        return (t.left + t.right) * 0.5f;
    }

    private float handleCenterY(Tile t) {
        return t.top + 8f * dp;
    }

    private boolean coversHandle(int index) {
        Tile t = board.at(index);
        float cx = handleCenterX(t);
        float halfW = Math.min((t.right - t.left) * 0.5f, 24f * dp);
        float left = cx - halfW, right = cx + halfW;
        float top = t.top, bottom = t.top + 22f * dp;
        for (int i = index + 1; i < board.size(); i++) {
            Tile other = board.at(i);
            if (other.visible && other.left < right && other.right > left
                    && other.top < bottom && other.bottom > top) return true;
        }
        return false;
    }

    private Hit pick(float x, float y) {
        if (x >= mapX && x <= mapX + mapW && y >= mapY && y < mapY + mapH + 32 * dp)
            return y >= mapY + mapH ? Hit.SETTINGS : Hit.MAP;
        for (int i = board.size() - 1; i >= 0; i--) {
            Tile t = board.at(i);
            if (!t.visible) continue;
            held = t;
            float tileW = t.right - t.left;
            float tileH = t.bottom - t.top;
            if (!board.preview() && tileW >= 36f * dp && tileH >= 24f * dp && !coversHandle(i)) {
                float cx = handleCenterX(t);
                float halfW = Math.min(tileW * 0.5f, 36f * dp);
                if (x >= cx - halfW && x <= cx + halfW
                        && y >= t.top - 4f * dp && y <= t.top + 24f * dp) return Hit.TITLE;
            }
            if (!board.preview() && x > t.right - 10 * dp && x < t.right + 26 * dp
                    && y > t.bottom - 10 * dp && y < t.bottom + 26 * dp) return Hit.RESIZE;
            if (t.hit(x, y)) return board.preview() ? Hit.TILE : Hit.NONE;
        }
        held = null;
        return Hit.PAN;
    }

    @Override public boolean performClick() {
        super.performClick();
        host.showSettings();
        return true;
    }

    private boolean moveTo(float x, float y) {
        if (hit == Hit.NONE || (!moved && Math.hypot(x - startX, y - startY) < slop)) return false;
        if (animating) stopSpring();
        moved = true;
        if (hit == Hit.PAN || hit == Hit.TILE) {
            navigating = true;
            board.gesture(lastX, lastY, x, y, 1);
        } else if (hit == Hit.MAP) {
            if (!board.dragMap(x, y)) return false;
            navigating = true;
        } else if (hit == Hit.TITLE || hit == Hit.RESIZE) {
            if (held != null) board.focus(held.id);
            board.drag(held, x - lastX, y - lastY, hit == Hit.RESIZE);
        } else return false;
        lastX = x;
        lastY = y;
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                hit = pick(x, y);
                if (hit == Hit.NONE) { held = null; return false; }
                removeCallbacks(settle);
                lastX = startX = x;
                lastY = startY = y;
                moved = false;
                if (hit == Hit.MAP) board.beginMapDrag(x, y, mapOriginX, mapOriginY, mapScale);
                else board.endMapDrag();
                if (hit == Hit.TITLE) invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (moveTo(x, y)) drawMotion();
                return hit != Hit.NONE;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP:
                // Android may coalesce MOVE samples. Apply the release position before the
                // existing settle pass, never the coordinates of a synthetic pinch CANCEL.
                if (e.getActionMasked() == MotionEvent.ACTION_UP && (x != lastX || y != lastY)
                        && moveTo(x, y)) moving = true;
                Hit end = hit;
                Tile target = held;
                hit = Hit.NONE;
                held = null;
                if (e.getActionMasked() == MotionEvent.ACTION_UP && !moved) {
                    if (end == Hit.SETTINGS) performClick();
                    else if (end == Hit.MAP && board.tapMap(x, y)) {
                        navigating = true;
                        startSpring();
                    } else if (target != null && board.get(target.id) == target) {
                        if (end == Hit.TITLE && !board.preview()) host.windowMenu(target.id);
                        else host.select(target.id);
                    }
                }
                board.endMapDrag();
                if (moving && !animating) settle();
                else if (end == Hit.MAP || end == Hit.TITLE) invalidate();
                return true;
            default: return hit != Hit.NONE;
        }
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        for (int i = 0; i < board.size(); i++) {
            Tile t = board.at(i);
            if (!t.visible) continue;
            boolean focus = t.id.equals(board.focusedId());
            if (focus) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.4f * dp);
                paint.setColor(0xbb7ce9db);
                c.drawRoundRect(t.left, t.top, t.right, t.bottom, 12 * dp, 12 * dp, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            float tileW = t.right - t.left;
            float tileH = t.bottom - t.top;
            if (!board.preview() && tileW >= 36f * dp && tileH >= 24f * dp && !coversHandle(i)) {
                boolean pressed = hit == Hit.TITLE && held == t;
                handleRenderer.draw(c, handleCenterX(t), handleCenterY(t), dp, focus, pressed, false);
            }
            if (!board.preview()) {
                paint.setColor(0xee243441);
                c.drawCircle(t.right + 6 * dp, t.bottom + 6 * dp, 11 * dp, paint);
                paint.setStrokeWidth(2 * dp);
                paint.setColor(0xffc4f3ea);
                c.drawLine(t.right + 2 * dp, t.bottom + 10 * dp, t.right + 10 * dp, t.bottom + 2 * dp, paint);
            }
        }
        drawMap(c);
    }

    private void updateMapRect(int width, int height) {
        mapW = Math.min(width * .31f, (compact ? 64 : 118) * dp);
        mapH = compact ? 0 : Math.min(height * .18f, 76 * dp);
        mapX = width - mapW - 10 * dp;
        mapY = 10 * dp;
    }

    private void drawMap(Canvas c) {
        updateMapRect(getWidth(), getHeight());
        paint.setColor(0xe4172737);
        c.drawRoundRect(mapX, mapY, mapX + mapW, mapY + mapH + 32 * dp, 13 * dp, 13 * dp, paint);
        mapScale = compact ? 0f : board.mapScale(mapW - 16 * dp, mapH - 16 * dp);
        if (mapScale > 0f) {
            mapOriginX = mapX + (mapW - mapScale * (board.mapLeft + board.mapRight)) * .5f;
            mapOriginY = mapY + (mapH - mapScale * (board.mapTop + board.mapBottom)) * .5f;
            for (int i = 0; i < board.size(); i++) {
                Tile t = board.at(i);
                float x = mapOriginX + t.x * mapScale, y = mapOriginY + t.y * mapScale;
                float hw = Math.max(dp, t.width * mapScale * .5f);
                float hh = Math.max(dp, t.height * mapScale * .5f);
                paint.setColor(t.id.equals(board.focusedId()) ? 0xff8befd9 : 0x9983a4c0);
                c.drawRoundRect(x - hw, y - hh, x + hw, y + hh, dp, dp, paint);
            }
            boolean draggingMap = hit == Hit.MAP && moved;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth((draggingMap ? 1.8f : 1.3f) * dp);
            paint.setColor(draggingMap ? 0xff8befd9 : 0xfff2f8ff);
            c.drawRoundRect(mapOriginX + board.worldX(0) * mapScale, mapOriginY + board.worldY(0) * mapScale,
                    mapOriginX + board.worldX(board.width) * mapScale,
                    mapOriginY + board.worldY(board.height) * mapScale, 2 * dp, 2 * dp, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        boolean showTilt = tiltEnabled && localDisplay();
        paint.setColor(showTilt ? 0xff8befd9 : 0xffedf4f8);
        String label = !compact && board.preview() ? "鸟瞰 · 点窗精读" : WorkspaceModeSpec.SPATIAL_LABEL + " ⋯";
        if (showTilt) label = compact ? "体感 ⋯" : board.preview() ? "鸟瞰 · 体感 ⋯" : "无限屏 · 体感 ⋯";
        paint.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, mapX + mapW * .5f, mapY + mapH + 20 * dp, paint);
        paint.setTextAlign(Paint.Align.LEFT);
    }
}
