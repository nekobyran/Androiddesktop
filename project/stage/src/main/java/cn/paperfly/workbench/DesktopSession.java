package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WindowPreferences;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Session-only PC desktop. The stacking order is independent of card and taskbar order. */
final class DesktopSession {
    static final int MIN_WIDTH_DP = 238;
    private static final int MIN_CONTENT_HEIGHT_DP = 128;
    static final int TITLE_DP = 36;
    static final int CORNER_DP = 12;
    static final int EDGE_NONE = 0;
    static final int EDGE_LEFT = 1;
    static final int EDGE_RIGHT = 1 << 1;
    static final int EDGE_BOTTOM = 1 << 2;
    static final int EDGE_TOP = 1 << 3;
    enum Snap { NONE, LEFT, RIGHT, FULL }

    /** Offset the round-rect outline top above y=0 so app top corners stay flush against the title bar. */
    static int bottomOnlyOutlineTop(float radius) {
        return radius > 0f ? -(int) Math.ceil(radius) : 0;
    }

    static final class Window {
        final String id;
        // Content bounds in scene pixels, shared by the app, its frame and input.
        float left, top, width, height;
        float insetX, insetY;

        // A fixed native canvas, a constrained axis or a pending resize can differ from the frame.
        // Compute this in place on drag. The frame consumes touches in any resulting margins.
        void fitCanvas(int canvasWidth, int canvasHeight) {
            insetX = insetY = 0;
            if (canvasWidth <= 0 || canvasHeight <= 0) return;
            float scale = StageLayout.fitScale(width, height, canvasWidth, canvasHeight);
            float dx = width - canvasWidth * scale, dy = height - canvasHeight * scale;
            if (dx > 1f) insetX = dx * .5f;
            if (dy > 1f) insetY = dy * .5f;
        }

        boolean inMargin(float x, float y) {
            return x < left + insetX || x >= left + width - insetX
                    || y < top + insetY || y >= top + height - insetY;
        }

        StageLayout.Bounds fittedContent(int canvasWidth, int canvasHeight) {
            fitCanvas(canvasWidth, canvasHeight);
            return new StageLayout.Bounds(left + insetX, top + insetY,
                    left + width - insetX, top + height - insetY);
        }
        int z;
        boolean minimized;
        private boolean locked;
        // Content aspect and area fraction only. Snapping/maximizing temporarily overrides free geometry.
        private float aspect;
        private float areaFraction;
        private boolean pendingAreaFit;
        private WindowPreferences.Ratio suspendedFree;
        private float minWidthDp, minHeightDp;
        private Placement previous;
        boolean locked() { return locked; }
        boolean hasRatio() { return aspect > 0; }
        boolean hasPreference() { return aspect > 0 || snap != Snap.NONE || suspendedFree != null; }
        WindowPreferences.Ratio ratio() {
            WindowPreferences.Form form = formFor(snap);
            if (aspect > 0) return new WindowPreferences.Ratio(aspect, locked, areaFraction, form);
            if (suspendedFree != null) {
                return new WindowPreferences.Ratio(suspendedFree.aspect(), suspendedFree.locked(),
                        suspendedFree.areaFraction(), form);
            }
            return form != WindowPreferences.Form.FREE
                    ? new WindowPreferences.Ratio(0f, false, 0f, form)
                    : null;
        }
        boolean canRestoreSize() { return previous != null; }
        private float x, y, w, h; // normal outer bounds as fractions of the work area
        private Snap snap = Snap.NONE, beforeMax = Snap.NONE;

        Window(String id) { this.id = id; }
        boolean maximized() { return snap == Snap.FULL; }
        StageLayout.Bounds content() {
            return new StageLayout.Bounds(left, top, left + width, top + height);
        }

        // The service requires at least 320px on both axes. Plan the buffer at a
        // uniform scale so a single clamped axis cannot stretch the visible app.
        StageLayout.Bounds canvasBounds() {
            float shortSide = Math.min(width, height);
            if (shortSide >= 320) return content();
            float scale = 320f / Math.max(1, shortSide);
            return new StageLayout.Bounds(0, 0, Math.round(width * scale), Math.round(height * scale));
        }
    }

    private static final class Placement {
        final float x, y, w, h, aspect, areaFraction, minWidthDp, minHeightDp;
        Placement(Window window) {
            x = window.x;
            y = window.y;
            w = window.w;
            h = window.h;
            aspect = window.aspect;
            areaFraction = window.areaFraction;
            minWidthDp = window.minWidthDp;
            minHeightDp = window.minHeightDp;
        }
    }

    private static WindowPreferences.Form formFor(Snap snap) {
        switch (snap) {
            case LEFT: return WindowPreferences.Form.LEFT;
            case RIGHT: return WindowPreferences.Form.RIGHT;
            case FULL: return WindowPreferences.Form.FULL;
            default: return WindowPreferences.Form.FREE;
        }
    }

    private static Snap snapFor(WindowPreferences.Form form) {
        switch (form) {
            case LEFT: return Snap.LEFT;
            case RIGHT: return Snap.RIGHT;
            case FULL: return Snap.FULL;
            default: return Snap.NONE;
        }
    }

    private final Map<String, Window> windows = new LinkedHashMap<>();
    private final ArrayList<Window> stack = new ArrayList<>();
    private final ArrayList<String> desktopHidden = new ArrayList<>();
    private float dp = 1, margin, areaW = 1, areaH = 2, workH = 2, title = 1;
    private int sceneW, sceneH;
    private boolean externalFullscreen;
    private Window held, pinned;
    private float downX, downY, initialX, initialY, initialW, initialH;
    private boolean unsnapping;
    private int resizeEdges;
    private Snap preview = Snap.NONE;

    Window get(String id) { return windows.get(id); }
    boolean fillsWorkArea(Window window) {
        return window != null && (window.snap == Snap.FULL || (window.snap != Snap.NONE && !halvesFit()));
    }
    // Snapping temporarily overrides the locked content ratio. Drag the title to restore it.
    boolean canResize(Window window) {
        return window != null && !window.minimized && !fillsWorkArea(window)
                && (!window.locked || window.snap == Snap.NONE);
    }
    boolean visible(String id) {
        Window window = get(id);
        return window != null && !window.minimized;
    }
    boolean hasMinimizedWindows() {
        for (Window window : stack) if (window.minimized) return true;
        return false;
    }
    int size() { return stack.size(); }
    String recentId(int index) { return stack.get(stack.size() - 1 - index).id; }
    float titleHeight() { return title; }
    boolean moving() { return held != null; }
    boolean resizing(String id) { return held != null && held.id.equals(id) && (resizeEdges != EDGE_NONE || unsnapping); }
    boolean unsnapping(String id) { return held != null && held.id.equals(id) && unsnapping; }
    Snap preview() { return preview; }
    // Keyboard focus follows activation order. Only the rendered Z order changes when pinned.
    boolean pinned(Window window) { return window != null && window == pinned; }
    void togglePin(Window window) {
        pinned = pinned == window ? null : window;
        reindex();
    }

    Window front() {
        for (int i = stack.size() - 1; i >= 0; i--) {
            Window window = stack.get(i);
            if (!window.minimized) return window;
        }
        return null;
    }

    boolean showsTaskbar() {
        if (externalFullscreen || (pinned != null && !pinned.minimized && pinned.maximized())) return false;
        Window active = front();
        return active == null || !active.maximized();
    }

    void viewport(int width, int height, float density) {
        viewport(width, height, density, false);
    }

    private boolean compactTitle;
    private WindowPreferences.TaskbarHeight taskbarHeight;
    boolean compactTitle() { return compactTitle; }

    void viewport(int width, int height, float density, boolean hideTaskbar) {
        viewport(width, height, density, hideTaskbar, false);
    }

    void viewport(int width, int height, float density, boolean hideTaskbar, boolean compact) {
        viewport(width, height, density, hideTaskbar, compact, WindowPreferences.DEFAULT.taskbarHeight);
    }

    void viewport(int width, int height, float density, boolean hideTaskbar, boolean compact,
                  WindowPreferences.TaskbarHeight taskbarHeight) {
        if (width <= 0 || height <= 0 || density <= 0) return;
        boolean sameScreen = width == sceneW && height == sceneH && dp == density;
        if (sameScreen && externalFullscreen == hideTaskbar && compactTitle == compact
                && (hideTaskbar || this.taskbarHeight == taskbarHeight)) return;
        this.taskbarHeight = taskbarHeight;
        compactTitle = compact;
        float previousTitle = title;
        cancel();
        float previousWorkH = workH;
        externalFullscreen = hideTaskbar;
        sceneW = width;
        sceneH = height;
        dp = density;
        margin = Math.min(Math.round(6 * dp), Math.min(width, height) * .04f);
        workH = Math.max(2, height - (hideTaskbar ? 0 : Math.round(taskbarHeight.dp * dp)));
        areaW = Math.max(1, width - margin * 2);
        areaH = Math.max(2, workH - margin * 2);
        title = Math.min(Math.round((compact ? 28 : TITLE_DP) * dp), areaH * .4f);
        for (Window window : stack) {
            if (window.pendingAreaFit) {
                window.pendingAreaFit = false;
                fitSavedFreeWindow(window);
                if (window.snap != Snap.NONE) project(window);
            } else if (sameScreen && window.snap == Snap.NONE) {
                // A taskbar toggle should never resize a free window that still fits.
                boolean fitBefore = window.top + window.height <= previousWorkH;
                if (window.aspect > 0)
                    fitAspect(window, window.left, window.top - previousTitle, window.width, window.height);
                else position(window, window.left, window.top - previousTitle, window.width, window.height + title);
                if (!hideTaskbar && fitBefore)
                    window.top = Math.min(window.top, margin + areaH - window.height);
                remember(window);
            } else project(window);
        }
    }

    Window add(String id) { return add(id, null); }

    Window add(String id, WindowPreferences.Ratio initialRatio) {
        Window window = windows.get(id);
        if (window == null) {
            desktopHidden.clear();
            window = new Window(id);
            cascade(window, stack.size());
            if (initialRatio != null) applyInitialPreference(window, initialRatio);
            windows.put(id, window);
            stack.add(0, window);
            reindex();
        }
        return window;
    }

    private void applyInitialPreference(Window window, WindowPreferences.Ratio pref) {
        if (pref.hasAspect()) {
            window.aspect = pref.aspect();
            window.locked = pref.locked();
            window.areaFraction = pref.areaFraction();
            if (sceneW > 0 && sceneH > 0) fitSavedFreeWindow(window);
            else window.pendingAreaFit = true;
        }
        Snap snap = snapFor(pref.form());
        if (snap != Snap.NONE) {
            window.beforeMax = Snap.NONE;
            window.snap = snap;
            if (sceneW > 0 && sceneH > 0) project(window);
        }
    }

    private void fitSavedFreeWindow(Window window) {
        Snap savedSnap = window.snap;
        window.snap = Snap.NONE;
        project(window);
        if (window.aspect > 0) {
            window.minWidthDp = MIN_WIDTH_DP;
            window.minHeightDp = MIN_CONTENT_HEIGHT_DP;
            float targetArea = window.areaFraction > 0
                    ? window.areaFraction * usableContentArea()
                    : window.width * window.height;
            fitAspectArea(window, window.left + window.width * .5f,
                    window.top - title + window.height * .5f, targetArea);
            window.left = limit(window.left, margin, margin + areaW - window.width);
            window.top = Math.min(window.top, margin + areaH - window.height);
            remember(window);
        }
        window.snap = savedSnap;
    }

    void remove(String id) {
        Window window = windows.remove(id);
        if (window == null) return;
        if (held == window) cancel();
        if (pinned == window) pinned = null;
        desktopHidden.remove(id);
        stack.remove(window);
        reindex();
    }

    void reset() {
        cancel();
        desktopHidden.clear();
        pinned = null;
        stack.clear();
        windows.clear();
    }

    void raise(Window window) {
        desktopHidden.clear();
        window.minimized = false;
        if (stack.get(stack.size() - 1) == window) return;
        stack.remove(window);
        stack.add(window);
        reindex();
    }

    private void reindex() {
        int z = 0;
        for (int i = 0; i < stack.size(); i++) {
            Window window = stack.get(i);
            window.z = window == pinned ? stack.size() - 1 : z++;
        }
    }

    void minimize(Window window) {
        if (held == window) cancel();
        desktopHidden.clear();
        if (pinned == window) togglePin(window);
        window.minimized = true;
    }

    /** Windows-style Show Desktop: minimize all visible windows, or restore the last hidden set. */
    boolean toggleShowDesktop() {
        cancel();
        if (stack.isEmpty()) return false;
        if (front() != null) {
            desktopHidden.clear();
            for (Window window : stack) {
                if (!window.minimized) {
                    desktopHidden.add(window.id);
                    window.minimized = true;
                }
            }
            return !desktopHidden.isEmpty();
        }
        boolean restored = false;
        if (!desktopHidden.isEmpty()) {
            for (String id : desktopHidden) {
                Window window = windows.get(id);
                if (window != null && window.minimized) {
                    window.minimized = false;
                    restored = true;
                }
            }
            desktopHidden.clear();
        }
        if (!restored) {
            for (Window window : stack) {
                if (window.minimized) {
                    window.minimized = false;
                    restored = true;
                }
            }
        }
        return restored;
    }

    void toggleMax(Window window) {
        cancel();
        raise(window);
        if (window.maximized()) window.snap = window.beforeMax;
        else {
            window.beforeMax = window.snap;
            window.snap = Snap.FULL;
        }
        project(window);
    }

    /** Keyboard-friendly snap (e.g. Alt+Left/Right/Up) that stays within work area bounds. */
    boolean snap(Window window, Snap target) {
        if (window == null || target == null) return false;
        cancel();
        raise(window);
        if (target == Snap.FULL) {
            if (!window.maximized()) {
                window.beforeMax = window.snap;
                window.snap = Snap.FULL;
                project(window);
                return true;
            }
            return false;
        }
        if ((target == Snap.LEFT || target == Snap.RIGHT) && !halvesFit()) return false;
        if (window.snap == target) {
            window.snap = Snap.NONE;
        } else {
            window.snap = target;
        }
        project(window);
        return true;
    }

    private float minWidth() { return Math.min(areaW, MIN_WIDTH_DP * dp); }
    private float minHeight() { return Math.min(areaH, title + MIN_CONTENT_HEIGHT_DP * dp); }
    private float minWidth(Window window) { return Math.min(areaW, window.minWidthDp * dp); }
    private float minHeight(Window window) { return Math.min(areaH, title + window.minHeightDp * dp); }
    private float gap() { return Math.round(8 * dp); }
    private static float limit(float value, float min, float max) {
        return Math.max(min, Math.min(value, max));
    }

    private void cascade(Window window, int index) {
        float step = index % 4;
        window.x = .035f + step * .11f;
        // Leave the titles of rear windows exposed, even with the first app in front.
        window.y = .185f - step * .06f;
        window.minWidthDp = MIN_WIDTH_DP;
        window.minHeightDp = MIN_CONTENT_HEIGHT_DP;
        window.w = .60f;
        window.h = .69f;
        window.snap = Snap.NONE;
        project(window);
    }

    private void project(Window window) {
        if (window.snap == Snap.NONE) {
            projectFree(window);
        } else if (window.snap == Snap.FULL) {
            // Keep this canvas full-height even behind a free window. Focus changes only
            // toggle the bar overlay and never resize this window or its neighbours.
            window.left = 0;
            window.top = title;
            window.width = Math.max(1, sceneW);
            window.height = Math.max(1, sceneH - title);
        } else {
            boolean half = halvesFit();
            if (!half) {
                window.left = 0;
                window.top = title;
                window.width = Math.max(1, sceneW);
                window.height = Math.max(1, workH - title);
                return;
            }
            float width = halfWidth();
            float x = window.snap == Snap.RIGHT ? areaW - width : 0;
            position(window, margin + x, margin, width, areaH);
        }
    }

    private void projectFree(Window window) {
        float left = margin + areaW * window.x, top = margin + areaH * window.y;
        float width = areaW * window.w, height = areaH * window.h;
        if (window.aspect > 0) {
            if (window.areaFraction > 0) {
                fitAspectArea(window, left + width * .5f, top + Math.max(1, height - title) * .5f,
                        window.areaFraction * usableContentArea());
            } else {
                fitAspect(window, left, top, width, Math.max(1, height - title));
            }
            if (window.x >= 0) window.left = Math.max(margin, window.left);
        } else position(window, left, top, width, height);
        // A smaller viewport can grow a normal window to its minimum size.
        // Only preserve overflow on axes where the user actually placed it outside.
        if (window.x + window.w <= 1.0001f)
            window.left = Math.min(window.left, margin + areaW - window.width);
        if (window.y + window.h <= 1.0001f)
            window.top = Math.min(window.top, margin + areaH - window.height);
    }

    void toggleLock(Window window) {
        window.suspendedFree = null;
        window.locked = !window.locked;
        if (window.locked && window.aspect == 0) {
            window.aspect = freeAspect(window);
            window.areaFraction = freeAreaFraction(window);
        }
    }

    private float usableContentArea() {
        return Math.max(1f, areaW * Math.max(1f, areaH - title));
    }

    private float contentAreaFraction(Window window) {
        return limit((window.width * window.height) / usableContentArea(), .001f, 1f);
    }

    private float freeAspect(Window window) {
        if (window.snap == Snap.NONE) return limit(window.width / Math.max(1f, window.height), .01f, 100f);
        float w = limit(Math.round(window.w * areaW), minWidth(window), areaW);
        float h = Math.max(1f, limit(Math.round(window.h * areaH), minHeight(window), areaH) - title);
        return limit(w / h, .01f, 100f);
    }

    private float freeAreaFraction(Window window) {
        if (window.snap == Snap.NONE) return contentAreaFraction(window);
        float w = limit(Math.round(window.w * areaW), minWidth(window), areaW);
        float h = Math.max(1f, limit(Math.round(window.h * areaH), minHeight(window), areaH) - title);
        return limit((w * h) / usableContentArea(), .001f, 1f);
    }

    void setAspect(Window window, float aspect) {
        if (!(aspect > 0) || !Float.isFinite(aspect)) return;
        if (window.snap == Snap.NONE && window.aspect == aspect) return;
        cancel();
        applyAspect(window, aspect);
    }

    private void applyAspect(Window window, float aspect) {
        window.previous = new Placement(window);
        window.suspendedFree = null;
        if (window.snap != Snap.NONE) {
            window.snap = Snap.NONE;
            project(window);
        }
        window.aspect = aspect;
        window.minWidthDp = MIN_WIDTH_DP;
        window.minHeightDp = MIN_CONTENT_HEIGHT_DP;
        fitAspect(window, window.left, window.top - title, window.width, window.height);
        window.left = limit(window.left, margin, margin + areaW - window.width);
        window.top = Math.min(window.top, margin + areaH - window.height);
        window.areaFraction = contentAreaFraction(window);
        remember(window);
    }

    void resetRatio(Window window) {
        cancel();
        window.previous = null;
        window.suspendedFree = null;
        window.locked = false;
        window.aspect = 0;
        window.areaFraction = 0;
        window.pendingAreaFit = false;
        window.minWidthDp = MIN_WIDTH_DP;
        window.minHeightDp = MIN_CONTENT_HEIGHT_DP;
        window.w = .60f;
        window.h = .69f;
        window.snap = Snap.NONE;
        window.beforeMax = Snap.NONE;
        project(window);
        window.left = limit(window.left, margin, margin + areaW - window.width);
        window.top = Math.min(window.top, margin + areaH - window.height);
        remember(window);
    }

    void restoreSize(Window window) {
        Placement previous = window.previous;
        if (previous == null) return;
        cancel();
        window.previous = null;
        window.suspendedFree = null;
        window.x = previous.x;
        window.y = previous.y;
        window.w = previous.w;
        window.h = previous.h;
        window.aspect = previous.aspect;
        window.areaFraction = previous.areaFraction;
        window.pendingAreaFit = false;
        window.minWidthDp = previous.minWidthDp;
        window.minHeightDp = previous.minHeightDp;
        window.snap = Snap.NONE;
        project(window);
        if (window.locked && window.aspect == 0) {
            window.aspect = freeAspect(window);
            window.areaFraction = freeAreaFraction(window);
        }
    }

    // Keep the content center and area when possible. On a short landscape screen a
    // portrait preset can require less than the usual minimum width to fit at all.
    private void fitAspect(Window window, float left, float top, float width, float contentHeight) {
        fitAspectArea(window, left + width * .5f, top + contentHeight * .5f, width * contentHeight);
    }

    private void fitAspectArea(Window window, float centerX, float centerY, float targetArea) {
        float r = window.aspect;
        float max = Math.min(areaH - title, areaW / r);
        float min = Math.min(max, Math.max(minHeight(window) - title, minWidth(window) / r));
        float h = limit((float) Math.sqrt(Math.max(1f, targetArea) / r), min, max);
        float w = Math.max(1, Math.round(h * r));
        h = Math.max(1, Math.round(h));
        setBounds(window, centerX - w * .5f, centerY - h * .5f, w, h + title);
    }

    private void position(Window window, float left, float top, float width, float height) {
        width = limit(Math.round(width), minWidth(window), areaW);
        height = limit(Math.round(height), minHeight(window), areaH);
        setBounds(window, left, top, width, height);
    }

    private void setBounds(Window window, float left, float top, float width, float height) {
        // Leave a draggable title segment beyond the three 40dp caption buttons on the right.
        float leftLimit = margin + Math.min(width, 168 * dp) - width;
        float rightLimit = margin + areaW - Math.min(width, 56 * dp);
        window.left = limit(Math.round(left), leftLimit, rightLimit);
        window.top = limit(Math.round(top), margin, margin + areaH - title) + title;
        window.width = width;
        window.height = height - title;
    }

    private void remember(Window window) {
        // A preset may have fitted below the usual minimum. Keep that legal size
        // for projection, cancellation and locking until the user grows the window.
        window.minWidthDp = Math.min(MIN_WIDTH_DP, window.width / dp);
        window.minHeightDp = Math.min(MIN_CONTENT_HEIGHT_DP, window.height / dp);
        window.x = (window.left - margin) / areaW;
        window.y = (window.top - title - margin) / areaH;
        window.w = window.width / areaW;
        window.h = (window.height + title) / areaH;
        window.snap = Snap.NONE;
    }

    void place(Window window, float x, float y) {
        cancel();
        raise(window);
        window.snap = Snap.NONE;
        project(window);
        setBounds(window, x - window.width / 2, y - title / 2, window.width, window.height + title);
        remember(window);
    }

    /** Keep minimized tasks in the bar. Refuse an unreadable grid instead of losing controls. */
    boolean arrange(boolean tile) {
        cancel();
        int count = 0;
        for (Window window : stack) if (!window.minimized) count++;
        if (count == 0) return false;
        int cols = 1, rows = 1;
        if (tile) {
            int maxCols = (int) ((areaW + gap()) / (minWidth() + gap()));
            int maxRows = (int) ((areaH + gap()) / (minHeight() + gap()));
            int minCols = (count + maxRows - 1) / maxRows;
            if (minCols > maxCols) return false;
            int preferred = Math.round((float) Math.sqrt(count * areaW / areaH));
            cols = Math.min(count, Math.max(minCols, Math.min(preferred, maxCols)));
            rows = (count + cols - 1) / cols;
        }
        int i = 0;
        for (Window window : windows.values()) {
            if (window.minimized) continue;
            if (window.aspect > 0) {
                window.suspendedFree = new WindowPreferences.Ratio(
                        window.aspect, window.locked, window.areaFraction, WindowPreferences.Form.FREE);
            }
            window.aspect = 0;
            window.areaFraction = 0;
            window.pendingAreaFit = false;
            window.locked = false;
            window.previous = null;
            window.beforeMax = Snap.NONE;
            if (tile) {
                int row = i / cols;
                int inRow = Math.min(cols, count - row * cols);
                float cellW = (areaW + gap()) / inRow, cellH = (areaH + gap()) / rows;
                position(window, margin + (i % cols) * cellW, margin + row * cellH,
                        cellW - gap(), cellH - gap());
                remember(window);
            } else cascade(window, i);
            i++;
        }
        return true;
    }

    private float halfWidth() { return (float) Math.floor((areaW - gap()) / 2); }
    private boolean halvesFit() { return halfWidth() >= minWidth(); }
    float previewLeft() {
        if (preview == Snap.FULL) return 0;
        return preview == Snap.RIGHT ? margin + areaW - halfWidth() : margin;
    }
    float previewRight() {
        if (preview == Snap.FULL) return sceneW;
        return preview == Snap.LEFT ? margin + halfWidth() : margin + areaW;
    }
    float previewTop() { return preview == Snap.FULL ? 0 : margin; }
    float previewBottom() { return preview == Snap.FULL ? sceneH : margin + areaH; }

    void begin(Window window, boolean resize, float x, float y) {
        begin(window, resize ? (EDGE_RIGHT | EDGE_BOTTOM) : EDGE_NONE, x, y);
    }

    void begin(Window window, int edges, float x, float y) {
        cancel();
        raise(window);
        held = window;
        resizeEdges = edges;
        unsnapping = edges == EDGE_NONE && window.snap != Snap.NONE;
        downX = x;
        downY = y;
        initialX = window.left;
        initialY = window.top - title;
        initialW = window.width;
        initialH = window.height + title;
        if (edges == EDGE_NONE && window.snap != Snap.NONE) {
            projectFree(window);
            initialX = x - (x - initialX) * window.width / initialW;
            initialW = window.width;
            initialH = window.height + title;
        }
    }

    // Preview never changes the committed placement. No snapshot or allocation per MOVE.
    void drag(float x, float y) {
        if (held == null) return;
        float dx = x - downX, dy = y - downY;
        if (resizeEdges != EDGE_NONE && held.locked) {
            dragLocked(dx, dy);
        } else if (resizeEdges != EDGE_NONE) {
            // A portrait preset can already be narrower than the usual minimum.
            float minW = Math.min(initialW, minWidth()), minH = Math.min(initialH, minHeight());
            float newLeft = initialX;
            float newTop = initialY;
            float newWidth = initialW;
            float newHeight = initialH;
            if ((resizeEdges & EDGE_LEFT) != 0) {
                float rightEdge = initialX + initialW;
                newLeft = limit(initialX + dx, Math.max(Math.min(margin, initialX), rightEdge - areaW), rightEdge - minW);
                newWidth = rightEdge - newLeft;
            } else if ((resizeEdges & EDGE_RIGHT) != 0) {
                newWidth = Math.min(initialW + dx, Math.max(initialW, margin + areaW - initialX));
            }
            if ((resizeEdges & EDGE_TOP) != 0) {
                float bottomEdge = initialY + initialH;
                newTop = limit(initialY + dy, Math.max(margin, bottomEdge - areaH), bottomEdge - minH);
                newHeight = bottomEdge - newTop;
            } else if ((resizeEdges & EDGE_BOTTOM) != 0) {
                newHeight = Math.min(initialH + dy, Math.max(initialH, margin + areaH - initialY));
            }
            setBounds(held, newLeft, newTop, limit(Math.round(newWidth), minW, areaW),
                    limit(Math.round(newHeight), minH, areaH));
        } else {
            setBounds(held, initialX + dx, initialY + dy, initialW, initialH);
            float edge = 20 * dp;
            preview = y < edge ? Snap.FULL
                    : halvesFit() && x < edge ? Snap.LEFT
                    : halvesFit() && x > sceneW - edge ? Snap.RIGHT : Snap.NONE;
        }
    }

    // Project the pointer delta onto the aspect diagonal. The opposite corner
    // stays fixed; a single edge grows around the midpoint on the other axis.
    private void dragLocked(float dx, float dy) {
        float r = held.aspect;
        boolean left = (resizeEdges & EDGE_LEFT) != 0, top = (resizeEdges & EDGE_TOP) != 0;
        boolean horizontal = (resizeEdges & (EDGE_LEFT | EDGE_RIGHT)) != 0;
        boolean vertical = (resizeEdges & (EDGE_TOP | EDGE_BOTTOM)) != 0;
        float dw = left ? -dx : dx, dh = top ? -dy : dy;
        float delta = !vertical ? dw / r : !horizontal ? dh : (dw * r + dh) / (1 + r * r);
        float maxW = areaW, maxH = areaH;
        if (horizontal) maxW = Math.min(areaW, initialW + Math.max(0,
                left ? initialX - margin : margin + areaW - initialX - initialW));
        if (vertical) maxH = Math.min(areaH, initialH + Math.max(0,
                top ? initialY - margin : margin + areaH - initialY - initialH));
        float max = Math.min(maxH - title, maxW / r);
        float min = Math.min(max, Math.max(minHeight(held) - title, minWidth(held) / r));
        float h = limit(initialH - title + delta, min, max);
        float w = Math.round(h * r);
        h = Math.round(h) + title;
        float x = initialX + (initialW - w) * (horizontal ? (left ? 1 : 0) : .5f);
        float y = initialY + (initialH - h) * (vertical ? (top ? 1 : 0) : .5f);
        if (!horizontal && initialX >= margin && initialX + initialW <= margin + areaW)
            x = limit(x, margin, margin + areaW - w);
        if (!vertical && initialY + initialH <= margin + areaH)
            y = limit(y, margin, margin + areaH - h);
        setBounds(held, x, y, w, h);
    }

    /** True when the committed gesture updated the remembered ratio, size or form. */
    boolean commit(float x, float y) {
        if (held == null) return false;
        Snap previousSnap = held.snap;
        drag(x, y);
        boolean sizeChanged = resizeEdges != EDGE_NONE
                && (held.width != initialW || held.height + title != initialH);
        if (resizeEdges != EDGE_NONE && !sizeChanged) {
            if (held.snap == Snap.NONE) setBounds(held, initialX, initialY, initialW, initialH);
            else project(held);
            held = null;
            resizeEdges = EDGE_NONE;
            unsnapping = false;
            preview = Snap.NONE;
            return false;
        }
        if (sizeChanged) {
            held.suspendedFree = null;
            if (!held.locked) held.aspect = limit(held.width / Math.max(1f, held.height), .01f, 100f);
            held.areaFraction = contentAreaFraction(held);
        }
        if (preview == Snap.NONE) remember(held);
        else {
            if (preview == Snap.FULL && !held.maximized()) held.beforeMax = held.snap;
            held.snap = preview;
            project(held);
        }
        boolean formChanged = held.snap != previousSnap;
        held = null;
        resizeEdges = EDGE_NONE;
        unsnapping = false;
        preview = Snap.NONE;
        return sizeChanged || formChanged;
    }

    Window cancel() {
        Window restored = held;
        if (restored != null) project(restored);
        held = null;
        resizeEdges = EDGE_NONE;
        unsnapping = false;
        preview = Snap.NONE;
        return restored;
    }
}
