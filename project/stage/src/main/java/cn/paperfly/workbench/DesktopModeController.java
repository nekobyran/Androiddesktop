package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.paperfly.workbench.DesktopSession.Window;
import cn.paperfly.workbench.DesktopTrayPolicy.BluetoothState;
import cn.paperfly.workbench.DesktopTrayPolicy.MemoryBrief;
import cn.paperfly.workbench.DesktopTrayPolicy.PowerBrief;
import cn.paperfly.workbench.external.ExternalPointerTarget;
import cn.paperfly.workbench.external.ExternalPointerTarget.Shape;
import cn.paperfly.workbench.model.DesktopTrayPreferences;
import cn.paperfly.workbench.model.WindowPreferences;
import cn.paperfly.workbench.model.WorkspaceMode;

/** Each frame sits immediately above its own live surface, below the next app in the stack. */
final class DesktopModeController implements StageModeController {
    private static final float VEIL_FADE_IN_MS = 55f;
    private static final float VEIL_FADE_OUT_MS = 130f;

    enum SystemPanel {
        NOTIFICATIONS("系统通知栏"), QUICK_SETTINGS("系统控制中心");

        final String label;
        SystemPanel(String label) { this.label = label; }
    }

    static final class PanelRequest {
        final SystemPanel panel;
        private final AtomicBoolean queued = new AtomicBoolean(true);
        private boolean covered;

        private PanelRequest(SystemPanel panel) { this.panel = panel; }

        // Either the worker dispatches the request or the UI cancels it before dispatch.
        boolean claim() { return queued.getAndSet(false); }
    }

    interface Host {
        void sync();
        void select(String id);
        void preview(String id);
        void changed(String id, boolean sizeChanged);
        void close(String id);
        void arrange();
        void add();
        default void desktopMenu(Window window, View anchor) {}
        default void rememberRatio(Window window) {}
        default void startMenu() {}
        default void workspaceMenu() {}
        default void taskbarSelect(String id) { select(id); }
        default void taskMenu(String id, StageDock.Item shortcut, View anchor) {}
        default void taskbarMenu(View anchor) {}
        default void openShortcut(StageDock.Item shortcut) {}
        default void showDesktop() {}
        void openSystemPanel(PanelRequest request);
        default void onTrayToggle(View anchor) {}
        default void onTrayBluetooth() {}
        default void onTrayScreenshot() {}
        default void onTrayCustomize() {}
        default void onTrayCollapseChanged(boolean collapsed) {}
        default void onTrayVisibilityChanged(boolean visible) {}
    }

    private final FrameLayout scene;
    private final Host host;
    private final DesktopSession desktop;
    private final Map<String, Frame> frames = new HashMap<>();
    private final ArrayList<Frame> frameList = new ArrayList<>();
    private DesktopTaskbar bar;
    private WindowPreferences.TaskbarHeight taskbarHeight = WindowPreferences.DEFAULT.taskbarHeight;
    private DesktopTrayPreferences trayPreferences = WindowPreferences.DEFAULT.desktopTray;
    private PanelRequest panelRequest;
    private DesktopShortcutLayer shortcuts;
    private Frame pressed;
    private float dp;
    private boolean hasActiveVeil;
    private boolean veilAnimScheduled;
    private long veilLastTickMs;
    private final Choreographer.FrameCallback veilAnimCallback = frameTimeNanos -> {
        veilAnimScheduled = false;
        stepVeils();
    };
    private float densityOverride;

    DesktopModeController(FrameLayout scene, DesktopSession desktop, Host host) {
        this.scene = scene;
        this.desktop = desktop;
        this.host = host;
    }

    void setShortcutLayer(DesktopShortcutLayer layer) {
        shortcuts = layer;
        if (bar != null) layer.setDensity(dp);
        scene.addView(layer, 0, new FrameLayout.LayoutParams(-1, -1));
    }

    void configureAppearance(WindowPreferences preferences) {
        if (shortcuts != null) shortcuts.configure(preferences);
        trayPreferences = preferences.desktopTray;
        if (bar != null) bar.setTrayPreferences(trayPreferences);
        if (taskbarHeight == preferences.taskbarHeight) return;
        taskbarHeight = preferences.taskbarHeight;
        if (bar != null) {
            bar.setTaskbarHeight(taskbarHeight);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) bar.getLayoutParams();
            params.height = Math.round(dp * taskbarHeight.dp);
            bar.setLayoutParams(params);
        }
    }

    void addShortcuts() {
        if (shortcuts != null) shortcuts.showPicker();
    }

    void setDisplayDensity(float density) {
        densityOverride = density > 0f ? density : 0f;
        if (bar != null && dp != effectiveDensity()) createTaskbar();
    }

    private float effectiveDensity() {
        return densityOverride > 0f ? densityOverride : scene.getResources().getDisplayMetrics().density;
    }

    @Override public WorkspaceMode mode() { return WorkspaceMode.PC_DESKTOP; }
    @Override public View menuAnchor() { return bar == null ? null : bar.startAnchor(); }
    // The scene is reparented on projection. Its Activity resources still use the
    // phone's density, even when the desktop and its work-area inset do not.
    private void createTaskbar() {
        dp = effectiveDensity();
        if (shortcuts != null) shortcuts.setDensity(dp);
        Configuration override = new Configuration();
        override.densityDpi = Math.round(160 * dp);
        Context context = scene.getContext().createConfigurationContext(override);
        DesktopTaskbar previous = bar;
        final DesktopTaskbar[] created = new DesktopTaskbar[1];
        bar = new DesktopTaskbar(context, taskbarHeight, new DesktopTaskbar.Actions() {
            @Override public void onStart() { host.startMenu(); }
            @Override public void onWorkspaceMenu() { host.workspaceMenu(); }
            @Override public void onAdd() { host.add(); }
            @Override public void onArrange() { host.arrange(); }
            @Override public void onSelectTask(String id) { host.taskbarSelect(id); }
            @Override public void onTaskMenu(String id, StageDock.Item shortcut, View anchor) {
                host.taskMenu(id, shortcut, anchor);
            }
            @Override public void onTaskbarMenu(View anchor) { host.taskbarMenu(anchor); }
            @Override public void onShortcut(StageDock.Item shortcut) { host.openShortcut(shortcut); }
            @Override public void onShowDesktop() { host.showDesktop(); }
            @Override public void onSystemPanel(SystemPanel panel) { requestSystemPanel(panel); }
            @Override public void onTrayToggle(View anchor) { host.onTrayToggle(anchor); }
            @Override public void onTrayBluetooth() { host.onTrayBluetooth(); }
            @Override public void onTrayScreenshot() { host.onTrayScreenshot(); }
            @Override public void onTrayCustomize() { host.onTrayCustomize(); }
            @Override public void onTrayCollapseChanged(boolean collapsed) {
                if (bar == created[0]) host.onTrayCollapseChanged(collapsed);
            }
        });
        created[0] = bar;
        bar.setTrayPreferences(trayPreferences);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1,
                Math.round(dp * taskbarHeight.dp), Gravity.BOTTOM);
        if (previous != null) {
            params.bottomMargin = ((FrameLayout.LayoutParams) previous.getLayoutParams()).bottomMargin;
            bar.restoreFrom(previous);
            scene.removeView(previous);
        }
        bar.setTranslationZ(23 * dp);
        scene.addView(bar, params);
    }

    @Override public void onEnter() {
        if (bar == null || dp != effectiveDensity()) createTaskbar();
        if (shortcuts != null) shortcuts.activate(true);
        syncWindows();
        syncTaskbar();
        bar.setTrayActive(true);
    }
    @Override public void onExit() {
        releasePanelFocus();
        cancel();
        if (shortcuts != null) shortcuts.activate(false);
        clearVeilsImmediate();
        if (bar != null) {
            bar.setTrayActive(false);
            bar.setVisibility(View.GONE);
        }
        for (int i = 0, n = frameList.size(); i < n; i++) frameList.get(i).setVisibility(View.GONE);
    }
    @Override public void syncWindows() {
        if (dp != effectiveDensity()) createTaskbar();
        host.sync();
    }

    void setBottomInset(int bottom) {
        if (bar == null) return;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) bar.getLayoutParams();
        if (params.bottomMargin != bottom) {
            params.bottomMargin = bottom;
            bar.setLayoutParams(params);
        }
    }
    void shortcuts(java.util.List<StageDock.Item> items, java.util.function.IntFunction<String> windowId) {
        if (bar != null) bar.shortcuts(items, windowId);
    }

    boolean syncTaskbar() {
        boolean show = desktop.showsTaskbar();
        if (bar != null) {
            int target = show ? View.VISIBLE : View.INVISIBLE;
            if (bar.getVisibility() != target) {
                bar.setVisibility(target);
                host.onTrayVisibilityChanged(show);
            }
        }
        return show;
    }
    void setTrayActive(boolean active) {
        if (!active) releasePanelFocus();
        if (bar != null) bar.setTrayActive(active);
    }
    void updateStatus(int totalWindows, int visibleWindows, String powerSummary) {
        if (bar != null) bar.updateStatus(totalWindows, visibleWindows, powerSummary);
    }

    View trayAnchor() { return bar == null ? null : bar.trayAnchor(); }
    boolean isTrayBarCollapsed() { return bar == null || bar.isExtendedBarCollapsed(); }
    void setTrayPopupOpen(boolean open) { if (bar != null) bar.setTrayPopupOpen(open); }
    void setTrayExternalActive(boolean active) { if (bar != null) bar.setExternalActive(active); }
    void updateTrayBluetooth(BluetoothState state) { if (bar != null) bar.updateBluetooth(state); }
    void updateTrayVolume(int percent, boolean muted) { if (bar != null) bar.updateVolume(percent, muted); }
    void updateTrayPower(PowerBrief brief) { if (bar != null) bar.updatePowerBrief(brief); }
    void updateTrayMemory(MemoryBrief brief) { if (bar != null) bar.updateMemoryBrief(brief); }

    boolean gripPressed() { return pressed != null && pressed.hit == Hit.RESIZE; }
    boolean taskbarFocused() { return (bar != null && bar.hasFocus()) || (shortcuts != null && shortcuts.hasFocus()); }
    boolean handleTaskbarMenuKey(KeyEvent event) { return bar != null && bar.handleMenuKey(event); }
    boolean hasActiveVeil() { return hasActiveVeil; }

    void remove(String id) {
        Frame frame = frames.remove(id);
        if (frame != null) {
            if (pressed == frame) cancel();
            frame.clearVeil();
            frameList.remove(frame);
            scene.removeView(frame);
            bar.remove(id);
            refreshActiveVeilFlag();
            if (!anyVeilAnimating()) stopVeilAnim();
        }
        desktop.remove(id);
    }
    void reset() {
        releasePanelFocus();
        cancel();
        clearVeilsImmediate();
        desktop.reset();
        if (bar != null) bar.reset();
        for (int i = 0, n = frameList.size(); i < n; i++) scene.removeView(frameList.get(i));
        frameList.clear();
        frames.clear();
    }
    void requestSystemPanel(SystemPanel panel) {
        releasePanelFocus();
        panelRequest = new PanelRequest(panel);
        host.openSystemPanel(panelRequest);
    }

    // Loading, resuming and rotating can all request focus while the panel is opening.
    boolean preservePanelFocus() { return panelRequest != null; }

    void onHostFocusChanged(boolean focused) {
        if (panelRequest == null || panelRequest.queued.get()) return;
        // The helper first brings focus back from a virtual display. That initial gain
        // must not be mistaken for the user dismissing SystemUI.
        if (!focused) panelRequest.covered = true;
        else if (panelRequest.covered) releasePanelFocus();
    }

    void releasePanelFocus() {
        if (panelRequest == null) return;
        panelRequest.queued.set(false);
        panelRequest = null;
    }

    boolean onPanelFailure(PanelRequest request) {
        if (panelRequest != request) return false;
        releasePanelFocus();
        return true;
    }

    void cancel() {
        // Rotation invalidates queued work, but cannot dismiss a panel already sent to SystemUI.
        if (panelRequest != null && panelRequest.claim()) panelRequest = null;
        if (shortcuts != null) shortcuts.cancelDrag();
        if (bar != null) bar.cancelRightClick();
        Window restored = desktop.cancel();
        if (pressed != null) {
            pressed.clear();
            pressed = null;
        }
        // onPause can precede ACTION_CANCEL. Restore the live view together with its frame.
        if (restored != null) host.preview(restored.id);
    }

    void beginVeilSync() {
        for (int i = 0, n = frameList.size(); i < n; i++) frameList.get(i).veilTouched = false;
    }

    void setVeil(String id, boolean visible, boolean instant) {
        Frame frame = frames.get(id);
        if (frame == null) return;
        frame.veilTouched = true;
        if (frame.window.minimized) {
            frame.clearVeil();
            return;
        }
        frame.setVeilTarget(visible, instant);
    }

    void endVeilSync() {
        boolean needsAnim = false;
        boolean anyActive = false;
        for (int i = 0, n = frameList.size(); i < n; i++) {
            Frame frame = frameList.get(i);
            if (!frame.veilTouched) frame.setVeilTarget(false, false);
            if (frame.veilNeedsAnim()) needsAnim = true;
            if (frame.hasVeil()) anyActive = true;
        }
        hasActiveVeil = anyActive;
        if (needsAnim) ensureVeilAnim();
        else stopVeilAnim();
    }

    void clearVeilsImmediate() {
        if (!hasActiveVeil && !veilAnimScheduled) return;
        stopVeilAnim();
        for (int i = 0, n = frameList.size(); i < n; i++) frameList.get(i).clearVeil();
        hasActiveVeil = false;
    }

    private void refreshActiveVeilFlag() {
        for (int i = 0, n = frameList.size(); i < n; i++) {
            if (frameList.get(i).hasVeil()) {
                hasActiveVeil = true;
                return;
            }
        }
        hasActiveVeil = false;
    }

    private boolean anyVeilAnimating() {
        for (int i = 0, n = frameList.size(); i < n; i++) {
            if (frameList.get(i).veilNeedsAnim()) return true;
        }
        return false;
    }

    private void ensureVeilAnim() {
        if (veilAnimScheduled) return;
        veilAnimScheduled = true;
        veilLastTickMs = SystemClock.uptimeMillis();
        Choreographer.getInstance().postFrameCallback(veilAnimCallback);
    }

    private void stopVeilAnim() {
        if (!veilAnimScheduled) return;
        Choreographer.getInstance().removeFrameCallback(veilAnimCallback);
        veilAnimScheduled = false;
    }

    private void stepVeils() {
        long now = SystemClock.uptimeMillis();
        float dt = Math.max(1f, Math.min(48f, now - veilLastTickMs));
        veilLastTickMs = now;
        boolean more = false;
        boolean anyActive = false;
        for (int i = 0, n = frameList.size(); i < n; i++) {
            Frame frame = frameList.get(i);
            if (frame.stepVeil(dt)) more = true;
            if (frame.hasVeil()) anyActive = true;
        }
        hasActiveVeil = anyActive;
        if (more) ensureVeilAnim();
    }

    void update(Window window, String label, Drawable icon, boolean focused, float z, float bottomRadiusPx) {
        Frame frame = frames.get(window.id);
        if (frame == null) {
            frame = new Frame(scene.getContext(), window);
            frames.put(window.id, frame);
            frameList.add(frame);
            scene.addView(frame, new FrameLayout.LayoutParams(-1, -1));
        }
        if (window.minimized) {
            frame.clearVeil();
            if (hasActiveVeil) refreshActiveVeilFlag();
        }
        frame.setVisibility(window.minimized ? View.GONE : View.VISIBLE);
        frame.setTranslationZ(z);
        frame.bind(label, icon, focused, bottomRadiusPx);
        bar.update(window.id, label, icon, focused, window.minimized);
    }

    static int resizeMaskFor(float left, float contentTop, float width, float height,
            float titleHeight, float buttonWidth, float dp, boolean maximized, float x, float y) {
        if (maximized) return DesktopSession.EDGE_NONE;
        float right = left + width;
        float bottom = contentTop + height;
        float titleTop = contentTop - titleHeight;
        if (x < left || x >= right || y < titleTop || y >= bottom) return DesktopSession.EDGE_NONE;
        if (y >= contentTop) {
            if (x >= right - 28 * dp && y >= bottom - 28 * dp) {
                return DesktopSession.EDGE_RIGHT | DesktopSession.EDGE_BOTTOM;
            }
            if (x <= left + 20 * dp && y >= bottom - 20 * dp) {
                return DesktopSession.EDGE_LEFT | DesktopSession.EDGE_BOTTOM;
            }
            float edge = 8 * dp;
            int mask = DesktopSession.EDGE_NONE;
            if (x <= left + edge) mask |= DesktopSession.EDGE_LEFT;
            else if (x >= right - edge) mask |= DesktopSession.EDGE_RIGHT;
            if (y >= bottom - edge) mask |= DesktopSession.EDGE_BOTTOM;
            return mask;
        }
        // Title bar outer rim: 6dp top edge and 14dp/6dp top corners resize without blocking window buttons.
        float topRim = Math.min(6 * dp, titleHeight * 0.25f);
        float sideRim = 6 * dp;
        float buttonsStart = right - buttonWidth * 3f;
        if (y <= titleTop + topRim) {
            int mask = DesktopSession.EDGE_TOP;
            if (x <= left + 14 * dp) mask |= DesktopSession.EDGE_LEFT;
            else if (x >= right - sideRim) mask |= DesktopSession.EDGE_RIGHT;
            else if (x >= buttonsStart && x < right - sideRim) return DesktopSession.EDGE_NONE;
            return mask;
        }
        if (x <= left + sideRim) return DesktopSession.EDGE_LEFT;
        return DesktopSession.EDGE_NONE;
    }

    static Shape resizePointer(int edges) {
        switch (edges) {
            case DesktopSession.EDGE_LEFT:
            case DesktopSession.EDGE_RIGHT: return Shape.HORIZONTAL;
            case DesktopSession.EDGE_TOP:
            case DesktopSession.EDGE_BOTTOM: return Shape.VERTICAL;
            case DesktopSession.EDGE_LEFT | DesktopSession.EDGE_TOP:
            case DesktopSession.EDGE_RIGHT | DesktopSession.EDGE_BOTTOM: return Shape.DIAGONAL_DOWN;
            case DesktopSession.EDGE_RIGHT | DesktopSession.EDGE_TOP:
            case DesktopSession.EDGE_LEFT | DesktopSession.EDGE_BOTTOM: return Shape.DIAGONAL_UP;
            default: return Shape.ARROW;
        }
    }

    // Reserve a 48 dp tap area even at minimum window width. Never steal a caption button.
    static float activityHandleCenter(float width, float buttonWidth, float dp) {
        return Math.min(width * .5f, width - 3 * buttonWidth - 26 * dp);
    }

    static final float HANDLE_HALF_DP = 24f;

    // Use the same center for rendering, hit testing and the popup, even when partly offscreen.
    static float handleCenter(float left, float width, float buttonWidth, float sceneWidth, float dp) {
        float start = Math.max(0, left + 6 * dp);
        float end = Math.min(sceneWidth, left + width - 3 * buttonWidth);
        float half = Math.min(HANDLE_HALF_DP * dp, (end - start) * .5f);
        return Math.max(start + half, Math.min(left + activityHandleCenter(width, buttonWidth, dp), end - half));
    }

    enum Hit {
        NONE, MARGIN, MOVE, MENU, RESIZE, MINIMIZE, MAXIMIZE, CLOSE;

        Shape pointer(int resizeMask) {
            return switch (this) {
                case NONE -> null;
                // Null would let a lower window receive a pinch through this opaque area.
                case MARGIN -> Shape.ARROW;
                case MOVE -> Shape.GRAB;
                case RESIZE -> resizePointer(resizeMask);
                default -> Shape.HAND;
            };
        }
    }

    @SuppressLint("ViewConstructor")
    private final class Frame extends View implements ExternalPointerTarget, HostModalSurface.MenuAnchor {
        private final WindowHandleRenderer handle = new WindowHandleRenderer();
        private final Window window;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final LinearGradient focusedSheen = new LinearGradient(
                0f, 0f, 0f, 1f, 0xff262c36, 0xff1e222b, Shader.TileMode.CLAMP);
        private final Matrix sheenMatrix = new Matrix();
        private final Path framePath = new Path();
        private final RectF frameRect = new RectF();
        private final float[] frameRadii = new float[8];
        private Drawable icon, source;
        private String label = "";
        private CharSequence ellipsizedLabel = "";
        private float ellipsizedWidth = -1f, ellipsizedTextSize = -1f, fullTitleWidth = -1f;
        private float bottomRadiusPx = -1f;
        private boolean focused;
        private Hit hit = Hit.NONE;
        private int resizeEdges = DesktopSession.EDGE_NONE;
        private float startX, startY, tapX, tapY, startWidth, startHeight;
        private long lastTap;
        private int slop;
        private float veilAlpha;
        private boolean veilTarget;
        private boolean veilTouched;

        Frame(Context context, Window window) {
            super(context);
            this.window = window;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void bind(String label, Drawable image, boolean focused, float bottomRadiusPx) {
            String safeLabel = label == null ? "" : label;
            this.focused = focused;
            this.bottomRadiusPx = bottomRadiusPx;
            if (!safeLabel.equals(this.label)) {
                this.label = safeLabel;
                ellipsizedWidth = -1f;
                fullTitleWidth = -1f;
                setContentDescription(safeLabel + " 窗口标题栏");
            }
            if (image != source) {
                source = image;
                Drawable.ConstantState state = image == null ? null : image.getConstantState();
                icon = state == null ? null : state.newDrawable(getResources()).mutate();
            }
            invalidate();
        }

        @Override public Shape pointerShape(float x, float y) {
            Hit target = hit(x, y);
            return target.pointer(target == Hit.RESIZE ? resizeMaskAt(x, y) : DesktopSession.EDGE_NONE);
        }

        private Hit hit(float x, float y) {
            float right = window.left + window.width, bottom = window.top + window.height;
            float titleTop = window.top - desktop.titleHeight();
            if (window.minimized || x < window.left || x >= right || y >= bottom || y < titleTop) return Hit.NONE;
            int mask = resizeMaskAt(x, y);
            if (mask != DesktopSession.EDGE_NONE) return Hit.RESIZE;
            if (y >= window.top) return window.inMargin(x, y) ? Hit.MARGIN : Hit.NONE;
            float unit = buttonWidth();
            if (x >= right - unit) return Hit.CLOSE;
            if (x >= right - unit * 2) return Hit.MAXIMIZE;
            if (x >= right - unit * 3) return Hit.MINIMIZE;
            return Math.abs(x - handleX()) <= HANDLE_HALF_DP * dp ? Hit.MENU : Hit.MOVE;
        }

        private int resizeMaskAt(float x, float y) {
            return resizeMaskFor(window.left, window.top, window.width, window.height,
                    desktop.titleHeight(), buttonWidth(), dp, !desktop.canResize(window), x, y);
        }

        private float buttonWidth() { return Math.min(40 * dp, window.width / 5); }

        private float handleX() {
            return handleCenter(window.left, window.width, buttonWidth(), getWidth(), dp);
        }

        @Override public void menuBounds(Rect local) {
            int cx = Math.round(handleX());
            local.set(cx - 1, Math.round(window.top - desktop.titleHeight()), cx + 1, Math.round(window.top));
        }

        void clear() {
            hit = Hit.NONE;
            resizeEdges = DesktopSession.EDGE_NONE;
            lastTap = 0;
            invalidate();
        }

        void setVeilTarget(boolean visible, boolean instant) {
            boolean changed = veilTarget != visible;
            veilTarget = visible;
            if (visible && instant && veilAlpha < 1f) {
                veilAlpha = 1f;
                changed = true;
            }
            if (changed) invalidate();
        }

        void clearVeil() {
            boolean hadVeil = veilAlpha > 0f || veilTarget;
            veilAlpha = 0f;
            veilTarget = false;
            veilTouched = false;
            if (hadVeil) invalidate();
        }

        boolean hasVeil() {
            return veilTarget || veilAlpha > 0.001f;
        }

        boolean veilNeedsAnim() {
            return (veilTarget && veilAlpha < 0.999f) || (!veilTarget && veilAlpha > 0.001f);
        }

        boolean stepVeil(float dt) {
            if (window.minimized) {
                clearVeil();
                return false;
            }
            float prev = veilAlpha;
            if (veilTarget) {
                veilAlpha = Math.min(1f, veilAlpha + dt / VEIL_FADE_IN_MS);
            } else {
                veilAlpha = Math.max(0f, veilAlpha - dt / VEIL_FADE_OUT_MS);
            }
            if (veilAlpha != prev) invalidate();
            return veilNeedsAnim();
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            veilAlpha = 0f;
            veilTarget = false;
            veilTouched = false;
            refreshActiveVeilFlag();
            if (!anyVeilAnimating()) stopVeilAnim();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            float x = event.getX(), y = event.getY();
            if (action == MotionEvent.ACTION_DOWN) {
                Hit target = hit(x, y);
                if (target == Hit.NONE) return false;
                if (pressed != null) return true;
                pressed = this;
                hit = target;
                resizeEdges = target == Hit.RESIZE
                        ? resizeMaskAt(x, y)
                        : DesktopSession.EDGE_NONE;
                startWidth = window.width;
                startHeight = window.height;
                startX = x;
                startY = y;
                slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                if (!focused && (hit == Hit.MOVE || hit == Hit.MENU || hit == Hit.RESIZE || hit == Hit.MARGIN)) host.select(window.id);
                invalidate();
                return true;
            }
            if (pressed != this) return false;
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                cancel();
                return true;
            }
            float dx = x - startX, dy = y - startY;
            boolean dragged = dx * dx + dy * dy > slop * slop;
            if (dragged && !desktop.moving()) {
                lastTap = 0;
                if (hit == Hit.MOVE || hit == Hit.MENU) {
                    hit = Hit.MOVE;
                    desktop.begin(window, DesktopSession.EDGE_NONE, startX, startY);
                } else if (hit == Hit.RESIZE)
                    desktop.begin(window, resizeEdges, startX, startY);
                else hit = Hit.NONE;
            }
            if (action == MotionEvent.ACTION_MOVE && desktop.moving()) {
                desktop.drag(x, y);
                host.preview(window.id);
                invalidate();
            } else if (action == MotionEvent.ACTION_UP) {
                Hit target = hit;
                hit = Hit.NONE;
                pressed = null;
                invalidate();
                if (desktop.moving()) {
                    if (desktop.commit(x, y)) host.rememberRatio(window);
                    host.changed(window.id, startWidth != window.width || startHeight != window.height);
                } else if (target == hit(x, y)) {
                    if (target == Hit.MOVE) {
                        if (lastTap != 0 && event.getEventTime() - lastTap <= ViewConfiguration.getDoubleTapTimeout()
                                && Math.abs(x - tapX) < 24 * dp && Math.abs(y - tapY) < 24 * dp) {
                            lastTap = 0;
                            activate(Hit.MAXIMIZE);
                        } else {
                            performClick();
                            lastTap = event.getEventTime();
                            tapX = x;
                            tapY = y;
                        }
                    } else activate(target);
                }
            }
            return true;
        }

        @Override public boolean performClick() {
            super.performClick();
            activate(Hit.MOVE);
            return true;
        }

        @Override public boolean onHoverEvent(MotionEvent event) {
            // The frame spans the scene, but only caption and resize handles own the pointer.
            return hit(event.getX(), event.getY()) != Hit.NONE;
        }

        @Override public boolean onGenericMotionEvent(MotionEvent event) {
            return hit(event.getX(), event.getY()) != Hit.NONE;
        }

        private void activate(Hit action) {
            if (window.minimized || desktop.get(window.id) != window || !isShown()) return;
            switch (action) {
                case MINIMIZE:
                    desktop.minimize(window);
                    host.changed(window.id, false);
                    break;
                case MAXIMIZE:
                    desktop.toggleMax(window);
                    host.rememberRatio(window);
                    host.changed(window.id, true);
                    break;
                case MENU:
                    lastTap = 0;
                    host.desktopMenu(window, this);
                    break;
                case CLOSE: host.close(window.id); break;
                case MOVE: host.select(window.id); break;
                default: break;
            }
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.desktop_window_menu,
                    desktop.pinned(window) ? "窗口菜单，已置顶" : "窗口菜单"));
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(android.R.id.button1, "最小化"));
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(android.R.id.button2,
                    window.maximized() ? "还原" : "最大化"));
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(android.R.id.button3, "关闭"));
        }

        @Override public boolean performAccessibilityAction(int action, Bundle args) {
            if (action == R.id.desktop_window_menu) activate(Hit.MENU);
            else if (action == android.R.id.button1) activate(Hit.MINIMIZE);
            else if (action == android.R.id.button2) activate(Hit.MAXIMIZE);
            else if (action == android.R.id.button3) activate(Hit.CLOSE);
            else return super.performAccessibilityAction(action, args);
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            float titleH = desktop.titleHeight();
            float l = window.left, t = window.top - titleH;
            float r = l + window.width, b = window.top + window.height;
            float mid = (t + window.top) * .5f;
            boolean flushEdge = desktop.fillsWorkArea(window);
            float topR = flushEdge ? 0f : Math.min(DesktopSession.CORNER_DP * dp, Math.min(window.width * .5f, titleH * .5f));
            float botR = flushEdge ? 0f
                    : bottomRadiusPx >= 0f
                    ? Math.min(bottomRadiusPx, Math.min(window.width * .5f, window.height))
                    : Math.min(DesktopSession.CORNER_DP * dp, Math.min(window.width * .5f, window.height));
            int ink = focused ? 0xfff2f5f9 : 0x99d8dee8;

            // Title bar surface: opaque subtle top sheen on focused window, sealed 0.5px into the app edge.
            paint.setStyle(Paint.Style.FILL);
            if (focused) {
                paint.setColor(0xffffffff);
                sheenMatrix.setScale(1f, Math.max(1f, titleH + .5f));
                sheenMatrix.postTranslate(0f, t);
                focusedSheen.setLocalMatrix(sheenMatrix);
                paint.setShader(focusedSheen);
            } else {
                paint.setShader(null);
                paint.setColor(0xff171a21);
            }
            frameRadii[0] = frameRadii[1] = frameRadii[2] = frameRadii[3] = topR;
            frameRadii[4] = frameRadii[5] = frameRadii[6] = frameRadii[7] = 0f;
            frameRect.set(l, t, r, window.top + .5f);
            framePath.rewind();
            framePath.addRoundRect(frameRect, frameRadii, Path.Direction.CW);
            c.drawPath(framePath, paint);
            paint.setShader(null);

            if (window.insetX > 0 || window.insetY > 0) {
                paint.setColor(0xff14171e);
                if (botR > 0f) {
                    // Opposite contours leave the fitted app exposed, including its own rounded base.
                    framePath.rewind();
                    addContentOutline(l, window.top, r, b, botR, Path.Direction.CW);
                    addContentOutline(l + window.insetX, window.top + window.insetY,
                            r - window.insetX, b - window.insetY, botR, Path.Direction.CCW);
                    c.drawPath(framePath, paint);
                } else if (window.insetX > 0) {
                    c.drawRect(l, window.top, l + window.insetX, b, paint);
                    c.drawRect(r - window.insetX, window.top, r, b, paint);
                } else {
                    c.drawRect(l, window.top, r, window.top + window.insetY, paint);
                    c.drawRect(l, b - window.insetY, r, b, paint);
                }
            }

            if (veilAlpha > 0.005f && window.width > 2f && window.height > 2f) {
                drawVeil(c, l, window.top, r, b, botR);
            }

            // Crisp micro-bevel seam between title bar and app content (works on both light and dark apps).
            float hair = Math.max(1f, .5f * dp);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(hair);
            paint.setColor(focused ? 0x1affffff : 0x10ffffff);
            c.drawLine(l + dp, window.top - hair * .5f, r - dp, window.top - hair * .5f, paint);
            paint.setColor(focused ? 0x45000000 : 0x33000000);
            c.drawLine(l + dp, window.top + hair * .5f, r - dp, window.top + hair * .5f, paint);

            float unit = buttonWidth();
            float centerX = handleX();
            float textEnd = centerX - HANDLE_HALF_DP * dp;
            float textStart = l + 12 * dp;
            if (icon != null && textEnd - textStart >= 18 * dp) {
                int side = Math.round(Math.min(18 * dp, titleH * .54f));
                int save = c.save();
                c.translate(textStart, mid - side * .5f);
                icon.setAlpha(focused ? 255 : 175);
                icon.setBounds(0, 0, side, side);
                icon.draw(c);
                c.restoreToCount(save);
                textStart += side + 8 * dp;
            }
            float textSize = Math.min(13 * dp, titleH * .5f);
            textPaint.setTextSize(textSize);
            textPaint.setColor(ink);
            float availTextW = Math.max(0f, textEnd - textStart);
            if (!desktop.compactTitle() && availTextW > 4 * dp && !label.isEmpty()) {
                boolean sizeChanged = Math.abs(textSize - ellipsizedTextSize) > .25f;
                if (sizeChanged || fullTitleWidth < 0f) {
                    fullTitleWidth = textPaint.measureText(label);
                    ellipsizedTextSize = textSize;
                    ellipsizedWidth = -1f;
                }
                if (fullTitleWidth <= availTextW) {
                    ellipsizedLabel = label;
                    ellipsizedWidth = availTextW;
                } else if (Math.abs(availTextW - ellipsizedWidth) > .5f) {
                    ellipsizedLabel = TextUtils.ellipsize(label, textPaint, availTextW, TextUtils.TruncateAt.END);
                    ellipsizedWidth = availTextW;
                }
                c.drawText(ellipsizedLabel, 0, ellipsizedLabel.length(),
                        textStart, mid - (textPaint.ascent() + textPaint.descent()) * .5f, textPaint);
            }

            handle.draw(c, centerX, mid, dp, focused, hit == Hit.MENU, desktop.pinned(window), 0);

            float close = r - .5f * unit, max = close - unit, min = max - unit;
            float s = Math.min(4.6f * dp, unit * .16f);
            if (hit == Hit.CLOSE || hit == Hit.MAXIMIZE || hit == Hit.MINIMIZE) {
                float cx = hit == Hit.CLOSE ? close : hit == Hit.MAXIMIZE ? max : min;
                float pw = Math.min(15 * dp, unit * .40f), ph = Math.min(12 * dp, titleH * .36f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(hit == Hit.CLOSE ? 0xd9e04f5f : 0x28ffffff);
                c.drawRoundRect(cx - pw, mid - ph, cx + pw, mid + ph, 7 * dp, 7 * dp, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f * dp);
            paint.setColor(ink);
            c.drawLine(min - s, mid, min + s, mid, paint);
            if (window.maximized()) {
                c.drawRoundRect(max - s, mid - .55f * s, max + .55f * s, mid + s, 1.4f * dp, 1.4f * dp, paint);
                framePath.rewind();
                framePath.moveTo(max - .45f * s, mid - s);
                framePath.lineTo(max + s, mid - s);
                framePath.lineTo(max + s, mid + .45f * s);
                c.drawPath(framePath, paint);
            } else {
                c.drawRoundRect(max - s, mid - s, max + s, mid + s, 1.8f * dp, 1.8f * dp, paint);
            }
            paint.setColor(hit == Hit.CLOSE ? 0xffffffff : ink);
            c.drawLine(close - s, mid - s, close + s, mid + s, paint);
            c.drawLine(close - s, mid + s, close + s, mid - s, paint);

            // Unified silhouette border on floating/snapped windows; edge-filling windows stay flush.
            if (!flushEdge) {
                float edge = .5f * dp;
                paint.setStrokeWidth(dp);
                paint.setColor(focused ? 0x72000000 : 0x4d000000);
                strokeFrame(c, l - edge, t - edge, r + edge, b + edge, topR + edge, botR + edge);
                paint.setStrokeWidth(focused ? 1.15f * dp : .9f * dp);
                paint.setColor(focused ? 0x4affffff : 0x20ffffff);
                strokeFrame(c, l + edge, t + edge, r - edge, b - edge,
                        Math.max(0f, topR - edge), Math.max(0f, botR - edge));
            }

            if (desktop.canResize(window)) {
                paint.setStrokeWidth(2.6f * dp);
                paint.setColor(0x44000000);
                boolean compactGrip = window.width < DesktopSession.MIN_WIDTH_DP * dp;
                grip(c, r, b, compactGrip);
                paint.setStrokeWidth(1.3f * dp);
                paint.setColor(focused ? 0xc8ffffff : 0x80ffffff);
                grip(c, r, b, compactGrip);
            }
            if (pressed == this && desktop.preview() != DesktopSession.Snap.NONE) {
                float pr = desktop.preview() == DesktopSession.Snap.FULL ? 0f : DesktopSession.CORNER_DP * dp;
                paint.setColor(0x2c7ec8ff);
                paint.setStyle(Paint.Style.FILL);
                c.drawRoundRect(desktop.previewLeft(), desktop.previewTop(), desktop.previewRight(),
                        desktop.previewBottom(), pr, pr, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.5f * dp);
                paint.setColor(0xaa9ad8ff);
                c.drawRoundRect(desktop.previewLeft(), desktop.previewTop(), desktop.previewRight(),
                        desktop.previewBottom(), pr, pr, paint);
            }
        }

        private void addContentOutline(float l, float top, float r, float b, float botR, Path.Direction direction) {
            frameRadii[0] = frameRadii[1] = frameRadii[2] = frameRadii[3] = 0f;
            frameRadii[4] = frameRadii[5] = frameRadii[6] = frameRadii[7] = botR;
            frameRect.set(l, top, r, b);
            framePath.addRoundRect(frameRect, frameRadii, direction);
        }

        private void drawVeil(Canvas c, float l, float top, float r, float b, float botR) {
            float a = veilAlpha * (2f - veilAlpha);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor((Math.round(255 * a) << 24) | 0xf5f6f8);
            framePath.rewind();
            addContentOutline(l, top, r, b, botR, Path.Direction.CW);
            c.drawPath(framePath, paint);

            float w = r - l, h = b - top;
            if (icon != null && w >= 32 * dp && h >= 32 * dp) {
                float cx = (l + r) * .5f, cy = (top + b) * .5f;
                float iconSize = Math.min(Math.min(w, h) * .72f,
                        Math.max(34 * dp, Math.min(64 * dp, Math.min(w, h) * .34f)));
                paint.setColor((Math.round(18 * a) << 24) | 0xffffff);
                c.drawCircle(cx, cy, iconSize * .68f, paint);
                int half = Math.round(iconSize * .5f);
                int ix = Math.round(cx) - half, iy = Math.round(cy) - half;
                icon.setAlpha(Math.round(255 * a));
                icon.setBounds(ix, iy, ix + half * 2, iy + half * 2);
                icon.draw(c);
                icon.setAlpha(255);
            }
        }

        private void strokeFrame(Canvas c, float l, float t, float r, float b, float tr, float br) {
            if (Math.abs(tr - br) <= .5f) {
                c.drawRoundRect(l, t, r, b, tr, tr, paint);
                return;
            }
            frameRadii[0] = frameRadii[1] = frameRadii[2] = frameRadii[3] = tr;
            frameRadii[4] = frameRadii[5] = frameRadii[6] = frameRadii[7] = br;
            frameRect.set(l, t, r, b);
            framePath.rewind();
            framePath.addRoundRect(frameRect, frameRadii, Path.Direction.CW);
            c.drawPath(framePath, paint);
        }

        private void grip(Canvas c, float right, float bottom, boolean compact) {
            if (compact) {
                // Keep the visual inside the corner and retain the full resize target.
                c.drawLine(right - 7.5f * dp, bottom - 2 * dp, right - 2 * dp, bottom - 7.5f * dp, paint);
                return;
            }
            c.drawLine(right - 13.5f * dp, bottom - 5 * dp, right - 5 * dp, bottom - 13.5f * dp, paint);
            c.drawLine(right - 9 * dp, bottom - 5 * dp, right - 5 * dp, bottom - 9 * dp, paint);
        }
    }
}
