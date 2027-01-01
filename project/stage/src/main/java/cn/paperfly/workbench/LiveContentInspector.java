package cn.paperfly.workbench;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.annotation.SuppressLint;
import android.app.UiAutomation;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.util.SparseArray;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * On-demand, single-display UI hierarchy inspector running inside the privileged helper process
 * (UID 2000 shell/Shizuku or UID 0 root). Connects a temporary UiAutomation session with
 * FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES and zero event types, inspects only the caller's
 * owned VirtualDisplay at (x, y), and disconnects immediately in finally.
 */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveContentInspector {
    private static final String TAG = "WorkbenchInspect";
    private static final int MAX_DEPTH = 48;
    private static final int MAX_VISITED_NODES = 1200;
    private static final int MAX_HIT_CANDIDATES = 16;
    private static final int MAX_CONTAINER_CANDIDATES = 10;
    private static final int MAX_TEXT_CHARS = 8192;
    private static final int MAX_DESC_CHARS = 1024;
    private static final int MAX_CLASS_CHARS = 160;
    private static final int MAX_TOTAL_PAYLOAD_CHARS = 32768;

    static final String KEY_GRAB_CHECK = "grabCheck";
    static final String KEY_OK = "ok";
    static final String KEY_BLOCKED = "blocked";
    static final String KEY_REASON = "reason";
    static final String KEY_HAS_POPUP = "hasPopup";
    static final String KEY_HIT_NODES = "hitNodes";
    static final String KEY_CONTAINER_NODES = "containerNodes";

    private static final Object INSPECT_LOCK = new Object();
    private static HandlerThread inspectorThread;

    private LiveContentInspector() {}

    static Bundle inspect(Context context, int displayId, String expectedPackage,
                          int x, int y, int displayWidth, int displayHeight) {
        Bundle result = new Bundle();
        result.putBoolean(KEY_OK, false);
        if (displayId <= 0 || displayWidth <= 0 || displayHeight <= 0) {
            result.putString(KEY_REASON, "窗口尚未就绪");
            return result;
        }
        int clampedX = Math.max(0, Math.min(displayWidth - 1, x));
        int clampedY = Math.max(0, Math.min(displayHeight - 1, y));
        synchronized (INSPECT_LOCK) {
            UiAutomation automation = null;
            try {
                long t0 = android.os.SystemClock.uptimeMillis();
                Looper looper = ensureLooper();
                automation = createUiAutomation(context, looper);
                if (automation == null) {
                    result.putString(KEY_REASON, "当前系统不支持控件抓取");
                    return result;
                }
                connectNonSuppressing(automation);
                long tConn = android.os.SystemClock.uptimeMillis();
                configureZeroEventInspection(automation);
                long tCfg = android.os.SystemClock.uptimeMillis();

                List<AccessibilityWindowInfo> windows = waitForDisplayWindows(automation, displayId);
                long tWin = android.os.SystemClock.uptimeMillis();
                if (BuildConfig.DEBUG) {
                    Log.i(TAG, "timing display=" + displayId + " connect=" + (tConn - t0) + "ms cfg="
                            + (tCfg - tConn) + "ms windows=" + (tWin - tCfg) + "ms count=" + windows.size());
                }
                if (windows.isEmpty()) {
                    // Fallback for API 29 or ROMs that do not expose secondary display windows in getWindows().
                    AccessibilityNodeInfo activeRoot = automation.getRootInActiveWindow();
                    if (activeRoot != null) {
                        try {
                            AccessibilityWindowInfo win = activeRoot.getWindow();
                            int rootDisplay = win == null ? -1 : windowDisplayId(win);
                            boolean sameDisplay = win != null && rootDisplay == displayId;
                            if (win != null) win.recycle();
                            if (BuildConfig.DEBUG) {
                                Log.i(TAG, "fallback activeRoot pkg=" + activeRoot.getPackageName()
                                        + " rootDisplay=" + rootDisplay + " targetDisplay=" + displayId);
                            }
                            if (sameDisplay && matchesPackage(activeRoot, expectedPackage)) {
                                populateFromSingleRoot(result, activeRoot, clampedX, clampedY, false,
                                        (long) displayWidth * (long) displayHeight);
                                result.putBoolean(KEY_OK, true);
                                return result;
                            }
                        } finally {
                            activeRoot.recycle();
                        }
                    }
                    result.putString(KEY_REASON, "未读取到窗口内容");
                    return result;
                }

                try {
                    long tWalk0 = android.os.SystemClock.uptimeMillis();
                    if (inputMethodOwnsPress(windows, clampedX, clampedY)) return keepKeyboardGesture(result);
                    int hitCount = inspectWindows(result, windows, expectedPackage, clampedX, clampedY, displayWidth, displayHeight);
                    // Right after UiAutomation.connect(), AMS may publish window shells before the target
                    // app finishes binding IAccessibilityInteractionConnection. Retry once after 45ms.
                    if (hitCount == 0) {
                        android.os.SystemClock.sleep(45L);
                        List<AccessibilityWindowInfo> refreshed = collectDisplayWindows(automation, displayId);
                        if (!refreshed.isEmpty()) {
                            for (AccessibilityWindowInfo w : windows) {
                                try { w.recycle(); } catch (RuntimeException ignored) {}
                            }
                            windows = refreshed;
                            if (inputMethodOwnsPress(windows, clampedX, clampedY)) return keepKeyboardGesture(result);
                        }
                        hitCount = inspectWindows(result, windows, expectedPackage, clampedX, clampedY, displayWidth, displayHeight);
                    }
                    if (hitCount == 0) {
                        AccessibilityNodeInfo activeRoot = automation.getRootInActiveWindow();
                        if (activeRoot != null) {
                            try {
                                AccessibilityWindowInfo win = activeRoot.getWindow();
                                int rootDisplay = win == null ? -1 : windowDisplayId(win);
                                if (win != null) win.recycle();
                                boolean pkgOk = matchesPackage(activeRoot, expectedPackage);
                                if (BuildConfig.DEBUG) {
                                    Log.i(TAG, "zeroHitFallback activeRoot display=" + rootDisplay
                                            + " target=" + displayId + " pkgMatch=" + pkgOk
                                            + " kids=" + activeRoot.getChildCount());
                                }
                                if (rootDisplay == displayId && pkgOk) {
                                    populateFromSingleRoot(result, activeRoot, clampedX, clampedY, false,
                                            (long) displayWidth * (long) displayHeight);
                                }
                            } finally {
                                activeRoot.recycle();
                            }
                        }
                    }
                    if (BuildConfig.DEBUG) {
                        Log.i(TAG, "walk=" + (android.os.SystemClock.uptimeMillis() - tWalk0) + "ms");
                    }
                    result.putBoolean(KEY_OK, true);
                } finally {
                    for (AccessibilityWindowInfo w : windows) {
                        try { w.recycle(); } catch (RuntimeException ignored) {}
                    }
                }
                return result;
            } catch (Throwable error) {
                Log.w(TAG, "Inspect failed display=" + displayId + ": " + error.getClass().getSimpleName()
                        + (BuildConfig.DEBUG ? " " + error.getMessage() : ""));
                result.putString(KEY_REASON, "无法读取当前页面内容");
                return result;
            } finally {
                if (automation != null) {
                    disconnectQuietly(automation);
                }
            }
        }
    }

    private static Looper ensureLooper() {
        if (inspectorThread == null || !inspectorThread.isAlive()) {
            inspectorThread = new HandlerThread("workbench-content-inspector");
            inspectorThread.setDaemon(true);
            inspectorThread.start();
        }
        return inspectorThread.getLooper();
    }

    private static UiAutomation createUiAutomation(Context context, Looper looper) throws ReflectiveOperationException {
        Class<?> connClass = Class.forName("android.app.UiAutomationConnection");
        Class<?> ifaceClass = Class.forName("android.app.IUiAutomationConnection");
        Object connection = connClass.getDeclaredConstructor().newInstance();
        try {
            Constructor<UiAutomation> ctor = UiAutomation.class.getDeclaredConstructor(Looper.class, ifaceClass);
            ctor.setAccessible(true);
            return ctor.newInstance(looper, connection);
        } catch (NoSuchMethodException fallbackToContext) {
            if (context == null) throw fallbackToContext;
            Constructor<UiAutomation> ctor = UiAutomation.class.getDeclaredConstructor(Context.class, ifaceClass);
            ctor.setAccessible(true);
            return ctor.newInstance(context, connection);
        }
    }

    private static void connectNonSuppressing(UiAutomation automation) throws ReflectiveOperationException {
        // Require the flagged API (API 24+) so we never suppress user-enabled accessibility services.
        Method connect = UiAutomation.class.getMethod("connect", int.class);
        connect.invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
    }

    private static void disconnectQuietly(UiAutomation automation) {
        try {
            Method disconnect = UiAutomation.class.getMethod("disconnect");
            disconnect.invoke(automation);
        } catch (Throwable ignored) {}
    }

    private static void configureZeroEventInspection(UiAutomation automation) {
        AccessibilityServiceInfo info = automation.getServiceInfo();
        if (info == null) return;
        info.eventTypes = android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        automation.setServiceInfo(info);
    }

    /**
     * WMS populates AccessibilityWindowManager asynchronously right after setServiceInfo().
     * Poll briefly (25ms steps, max 350ms) so the target VirtualDisplay's window list arrives.
     */
    private static List<AccessibilityWindowInfo> waitForDisplayWindows(UiAutomation automation, int displayId) {
        for (int attempt = 0; attempt < 14; attempt++) {
            List<AccessibilityWindowInfo> list = collectDisplayWindows(automation, displayId);
            if (!list.isEmpty()) return list;
            if (attempt < 13) android.os.SystemClock.sleep(25L);
        }
        if (BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 30) {
            SparseArray<List<AccessibilityWindowInfo>> all = automation.getWindowsOnAllDisplays();
            StringBuilder keys = new StringBuilder();
            if (all != null) {
                for (int i = 0; i < all.size(); i++) {
                    if (i > 0) keys.append(',');
                    keys.append(all.keyAt(i)).append('(').append(all.valueAt(i).size()).append(')');
                    for (AccessibilityWindowInfo w : all.valueAt(i)) {
                        try { w.recycle(); } catch (RuntimeException ignored) {}
                    }
                }
            }
            Log.i(TAG, "waitForDisplayWindows timeout target=" + displayId + " seenDisplays=[" + keys + "]");
        }
        return new ArrayList<>();
    }

    private static List<AccessibilityWindowInfo> collectDisplayWindows(UiAutomation automation, int displayId) {
        List<AccessibilityWindowInfo> matched = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 30) {
            SparseArray<List<AccessibilityWindowInfo>> perDisplay = automation.getWindowsOnAllDisplays();
            if (perDisplay != null) {
                List<AccessibilityWindowInfo> list = perDisplay.get(displayId);
                if (list != null) matched.addAll(list);
                // Recycle windows on every other display immediately.
                for (int i = 0; i < perDisplay.size(); i++) {
                    if (perDisplay.keyAt(i) == displayId) continue;
                    List<AccessibilityWindowInfo> others = perDisplay.valueAt(i);
                    if (others != null) {
                        for (AccessibilityWindowInfo other : others) {
                            try { other.recycle(); } catch (RuntimeException ignored) {}
                        }
                    }
                }
            }
        }
        if (matched.isEmpty()) {
            List<AccessibilityWindowInfo> all = automation.getWindows();
            if (all != null) {
                for (AccessibilityWindowInfo w : all) {
                    if (windowDisplayId(w) == displayId) {
                        matched.add(w);
                    } else {
                        try { w.recycle(); } catch (RuntimeException ignored) {}
                    }
                }
            }
        }
        return matched;
    }

    // An IME may cover a message or a picture. Never read through it (including on the
    // zero-hit retry), or a voice/spacebar hold can cancel the keyboard's native gesture.
    private static boolean inputMethodOwnsPress(List<AccessibilityWindowInfo> windows, int x, int y) {
        for (AccessibilityWindowInfo window : windows) {
            if (window == null || window.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            if (Build.VERSION.SDK_INT >= 30) {
                Region region = new Region();
                window.getRegionInScreen(region);
                if (region.contains(x, y)) return true;
            } else {
                Rect bounds = new Rect();
                window.getBoundsInScreen(bounds);
                if (bounds.contains(x, y)) return true;
            }
        }
        return false;
    }

    private static Bundle keepKeyboardGesture(Bundle result) {
        result.clear();
        result.putBoolean(KEY_BLOCKED, true);
        result.putString(KEY_REASON, "保留输入法长按");
        return result;
    }

    private static int inspectWindows(Bundle out, List<AccessibilityWindowInfo> windows,
                                      String expectedPackage, int x, int y,
                                      int displayWidth, int displayHeight) {
        long displayArea = (long) displayWidth * (long) displayHeight;
        List<AccessibilityWindowInfo> appWindows = new ArrayList<>();
        long largestArea = 0L;
        for (AccessibilityWindowInfo w : windows) {
            if (w == null) continue;
            int type = w.getType();
            if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            Rect bounds = new Rect();
            w.getBoundsInScreen(bounds);
            long area = (long) Math.max(0, bounds.width()) * Math.max(0, bounds.height());
            if (area > largestArea) largestArea = area;
            appWindows.add(w);
        }
        if (appWindows.isEmpty()) return 0;

        // Sort highest layer first, but classify small secondary windows (e.g. WeChat's long-press popup bar)
        // as popup windows so ContentGrabPolicy can read through them to the pressed bubble.
        appWindows.sort((a, b) -> Integer.compare(b.getLayer(), a.getLayer()));
        boolean hasPopup = false;
        ArrayList<Bundle> hitBundles = new ArrayList<>();
        ArrayList<Bundle> containerBundles = new ArrayList<>();

        for (int wi = 0; wi < appWindows.size(); wi++) {
            AccessibilityWindowInfo w = appWindows.get(wi);
            Rect winRect = new Rect();
            w.getBoundsInScreen(winRect);
            long area = (long) Math.max(0, winRect.width()) * Math.max(0, winRect.height());
            boolean popup = appWindows.size() > 1 && largestArea > 0
                    && area < largestArea * 0.45 && area < displayArea * 0.45;
            if (popup) hasPopup = true;
            boolean containsPt = winRect.isEmpty() || winRect.contains(x, y);
            if (!containsPt) {
                if (BuildConfig.DEBUG) {
                    Log.i(TAG, "win[" + wi + "] skipBounds layer=" + w.getLayer() + " rect=" + winRect.toShortString()
                            + " popup=" + popup);
                }
                continue;
            }
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) {
                if (BuildConfig.DEBUG) {
                    Log.i(TAG, "win[" + wi + "] root=null layer=" + w.getLayer() + " rect=" + winRect.toShortString()
                            + " popup=" + popup + " active=" + w.isActive() + " focused=" + w.isFocused());
                }
                continue;
            }
            try {
                boolean pkgOk = matchesPackage(root, expectedPackage);
                if (BuildConfig.DEBUG) {
                    Rect rr = new Rect();
                    root.getBoundsInScreen(rr);
                    Log.i(TAG, "win[" + wi + "] layer=" + w.getLayer() + " rect=" + winRect.toShortString()
                            + " popup=" + popup + " pkgMatch=" + pkgOk
                            + " rootVis=" + root.isVisibleToUser() + " rootRect=" + rr.toShortString()
                            + " rootKids=" + root.getChildCount());
                }
                if (!pkgOk) continue;
                collectFromTree(root, x, y, popup, displayArea, hitBundles, containerBundles);
            } finally {
                root.recycle();
            }
        }
        out.putBoolean(KEY_HAS_POPUP, hasPopup);
        ArrayList<Bundle> trimmedHits = trimHitCandidates(hitBundles, MAX_HIT_CANDIDATES);
        ArrayList<Bundle> trimmedContainer = trimCandidates(containerBundles, MAX_CONTAINER_CANDIDATES);
        enforcePayloadBudget(trimmedHits, trimmedContainer);
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "inspectWindows appWins=" + appWindows.size() + " popup=" + hasPopup
                    + " hits=" + trimmedHits.size() + " container=" + trimmedContainer.size()
                    + " at=(" + x + "," + y + ")");
            int previewCount = Math.min(4, trimmedHits.size());
            for (int k = 0; k < previewCount; k++) {
                Bundle hb = trimmedHits.get(k);
                Log.i(TAG, "  hit[" + k + "] cls=" + hb.getString("cls", "")
                        + " rect=[" + hb.getInt("l") + "," + hb.getInt("t") + "," + hb.getInt("r") + "," + hb.getInt("b") + "]"
                        + " kids=" + hb.getInt("kids", -1)
                        + " tLen=" + hb.getString("text", "").length()
                        + " dLen=" + hb.getString("desc", "").length()
                        + " click=" + hb.getBoolean("click") + " longClick=" + hb.getBoolean("longClick")
                        + " popup=" + hb.getBoolean("popup"));
            }
        }
        out.putParcelableArrayList(KEY_HIT_NODES, trimmedHits);
        out.putParcelableArrayList(KEY_CONTAINER_NODES, trimmedContainer);
        return trimmedHits.size();
    }

    private static void populateFromSingleRoot(Bundle out, AccessibilityNodeInfo root,
                                               int x, int y, boolean fromPopup, long displayArea) {
        ArrayList<Bundle> hitBundles = new ArrayList<>();
        ArrayList<Bundle> containerBundles = new ArrayList<>();
        collectFromTree(root, x, y, fromPopup, displayArea, hitBundles, containerBundles);
        ArrayList<Bundle> trimmedHits = trimHitCandidates(hitBundles, MAX_HIT_CANDIDATES);
        ArrayList<Bundle> trimmedContainer = trimCandidates(containerBundles, MAX_CONTAINER_CANDIDATES);
        enforcePayloadBudget(trimmedHits, trimmedContainer);
        out.putBoolean(KEY_HAS_POPUP, false);
        out.putParcelableArrayList(KEY_HIT_NODES, trimmedHits);
        out.putParcelableArrayList(KEY_CONTAINER_NODES, trimmedContainer);
    }

    private static final class CapturedNode {
        final Bundle bundle;
        final long area;
        final int depth;

        CapturedNode(Bundle bundle, long area, int depth) {
            this.bundle = bundle;
            this.area = area;
            this.depth = depth;
        }
    }

    private static final class BestHitTracker {
        long bestArea = Long.MAX_VALUE;
        int bestDepth = -1;
        final List<AccessibilityNodeInfo> bestChain = new ArrayList<>();

        void consider(long area, int depth, List<AccessibilityNodeInfo> currentPath) {
            if (area < bestArea || (area == bestArea && depth > bestDepth)) {
                bestArea = area;
                bestDepth = depth;
                recycle();
                for (AccessibilityNodeInfo ancestor : currentPath) {
                    bestChain.add(AccessibilityNodeInfo.obtain(ancestor));
                }
            }
        }

        void recycle() {
            for (AccessibilityNodeInfo n : bestChain) {
                try { n.recycle(); } catch (RuntimeException ignored) {}
            }
            bestChain.clear();
        }
    }

    private static void collectFromTree(AccessibilityNodeInfo root, int x, int y, boolean fromPopup,
                                        long displayArea, ArrayList<Bundle> hitOut, ArrayList<Bundle> containerOut) {
        List<CapturedNode> hits = new ArrayList<>();
        List<AccessibilityNodeInfo> currentPath = new ArrayList<>();
        BestHitTracker tracker = new BestHitTracker();
        int[] visited = {0};
        try {
            walkHits(root, x, y, 0, fromPopup, visited, hits, currentPath, tracker);

            // Sort deepest / smallest area first so the exact leaf text/image sits at index 0.
            hits.sort(Comparator.comparingLong((CapturedNode c) -> c.area)
                    .thenComparingInt(c -> -c.depth));
            for (CapturedNode c : hits) {
                if (hitOut.size() >= MAX_HIT_CANDIDATES * 2) break;
                hitOut.add(c.bundle);
            }

            // Collect immediate card siblings from the tightest enclosing container along the deepest hit's real ancestor chain.
            if (!tracker.bestChain.isEmpty()) {
                AccessibilityNodeInfo container = pickCardContainer(tracker.bestChain, displayArea);
                if (container != null) {
                    int[] siblingVisited = {0};
                    walkContainer(container, fromPopup, 0, siblingVisited, containerOut);
                }
            }
        } finally {
            tracker.recycle();
        }
    }

    private static void walkHits(AccessibilityNodeInfo node, int x, int y, int depth, boolean fromPopup,
                                 int[] visited, List<CapturedNode> hits,
                                 List<AccessibilityNodeInfo> currentPath, BestHitTracker tracker) {
        if (node == null || depth > MAX_DEPTH || visited[0] >= MAX_VISITED_NODES) return;
        visited[0]++;
        if (node.isPassword()) return;
        boolean visible = node.isVisibleToUser();
        // At depth 0, WMS already confirmed the window is visible; allow traversing descendants even if a
        // translucent/virtual-display root reports visible=false, but do NOT count an invisible root as a hit
        // so zero-hit retry and activeRoot fallback still run when descendants are not ready yet.
        if (depth > 0 && !visible) return;
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        if (rect.isEmpty() || !rect.contains(x, y)) return;

        long area = (long) rect.width() * (long) rect.height();
        currentPath.add(node);
        if (visible) {
            hits.add(new CapturedNode(packNode(node, rect, fromPopup), area, depth));
            tracker.consider(area, depth, currentPath);
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && visited[0] < MAX_VISITED_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                walkHits(child, x, y, depth + 1, fromPopup, visited, hits, currentPath, tracker);
            } finally {
                child.recycle();
            }
        }
        currentPath.remove(currentPath.size() - 1);
    }

    /** Picks the tightest non-screen-wide card/item container above the deepest hit. */
    private static AccessibilityNodeInfo pickCardContainer(List<AccessibilityNodeInfo> chain, long displayArea) {
        int size = chain.size();
        if (size < 2) return null;
        AccessibilityNodeInfo fallback = null;
        int minIdx = Math.max(1, size - 7);
        for (int i = size - 2; i >= minIdx; i--) {
            AccessibilityNodeInfo candidate = chain.get(i);
            int children = candidate.getChildCount();
            if (children < 2 || children > 36) continue;
            Rect r = new Rect();
            candidate.getBoundsInScreen(r);
            long area = (long) Math.max(0, r.width()) * Math.max(0, r.height());
            if (displayArea <= 0 || area < displayArea * 0.78) {
                return candidate;
            }
            if (fallback == null) fallback = candidate;
        }
        return fallback;
    }

    private static void walkContainer(AccessibilityNodeInfo node, boolean fromPopup, int depth,
                                      int[] visited, ArrayList<Bundle> out) {
        if (node == null || depth > 5 || visited[0] >= 72 || out.size() >= MAX_CONTAINER_CANDIDATES) return;
        visited[0]++;
        if (node.isPassword() || !node.isVisibleToUser()) return;
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        if (!rect.isEmpty()) {
            CharSequence text = node.getText();
            CharSequence desc = node.getContentDescription();
            CharSequence cls = node.getClassName();
            String clsStr = cls == null ? "" : cls.toString();
            String shortId = shortViewId(node.getViewIdResourceName());
            boolean hasText = text != null && text.length() > 0;
            boolean hasDesc = desc != null && desc.length() > 0;
            boolean isImage = ContentGrabPolicy.isImageHint(clsStr, shortId);
            if (hasText || hasDesc || isImage) {
                out.add(packNode(node, rect, fromPopup));
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && out.size() < MAX_CONTAINER_CANDIDATES && visited[0] < 72; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                walkContainer(child, fromPopup, depth + 1, visited, out);
            } finally {
                child.recycle();
            }
        }
    }

    private static Bundle packNode(AccessibilityNodeInfo node, Rect rect, boolean fromPopup) {
        Bundle b = new Bundle();
        CharSequence rawText = node.getText();
        String text = trimCap(rawText, MAX_TEXT_CHARS);
        String selected = "";
        if (rawText != null && rawText.length() > 0) {
            int start = node.getTextSelectionStart();
            int end = node.getTextSelectionEnd();
            if (start >= 0 && end > start && end <= rawText.length() && (end - start) < rawText.length()) {
                selected = trimCap(rawText.subSequence(start, end), MAX_TEXT_CHARS);
            }
        }
        b.putString("text", text);
        if (!selected.isEmpty()) b.putString("selected", selected);
        b.putString("desc", trimCap(node.getContentDescription(), MAX_DESC_CHARS));
        b.putString("cls", trimCap(node.getClassName(), MAX_CLASS_CHARS));
        b.putString("id", shortViewId(node.getViewIdResourceName()));
        b.putInt("l", rect.left);
        b.putInt("t", rect.top);
        b.putInt("r", rect.right);
        b.putInt("b", rect.bottom);
        b.putBoolean("click", node.isClickable());
        b.putBoolean("longClick", node.isLongClickable());
        b.putBoolean("edit", node.isEditable());
        b.putBoolean("scroll", node.isScrollable());
        b.putBoolean("popup", fromPopup);
        b.putInt("kids", node.getChildCount());
        return b;
    }

    static List<ContentGrabPolicy.NodeSnapshot> unpackNodes(ArrayList<Bundle> list) {
        if (list == null || list.isEmpty()) return new ArrayList<>();
        List<ContentGrabPolicy.NodeSnapshot> out = new ArrayList<>(list.size());
        for (Bundle b : list) {
            if (b == null) continue;
            ContentGrabPolicy.RectInt rect = new ContentGrabPolicy.RectInt(
                    b.getInt("l"), b.getInt("t"), b.getInt("r"), b.getInt("b"));
            out.add(new ContentGrabPolicy.NodeSnapshot(
                    b.getString("text", ""),
                    b.getString("selected", ""),
                    b.getString("desc", ""),
                    b.getString("cls", ""),
                    b.getString("id", ""),
                    rect,
                    b.getBoolean("click"),
                    b.getBoolean("longClick"),
                    b.getBoolean("edit"),
                    b.getBoolean("scroll"),
                    b.getBoolean("popup"),
                    b.getInt("kids", -1)));
        }
        return out;
    }

    private static int windowDisplayId(AccessibilityWindowInfo window) {
        if (window == null) return -1;
        if (Build.VERSION.SDK_INT >= 30) return window.getDisplayId();
        try {
            Object raw = AccessibilityWindowInfo.class.getMethod("getDisplayId").invoke(window);
            return raw instanceof Integer ? (Integer) raw : -1;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return -1;
        }
    }

    private static boolean matchesPackage(AccessibilityNodeInfo root, String expectedPackage) {
        CharSequence pkg = root == null ? null : root.getPackageName();
        return ContentGrabPolicy.matchesExpectedPackage(pkg == null ? null : pkg.toString(), expectedPackage);
    }

    /** Caps cumulative character payload across all returned nodes so Binder transactions never overflow. */
    private static void enforcePayloadBudget(ArrayList<Bundle> hits, ArrayList<Bundle> containers) {
        int[] remaining = {MAX_TOTAL_PAYLOAD_CHARS};
        java.util.HashSet<String> seenTexts = new java.util.HashSet<>();
        applyBudgetToList(hits, remaining, seenTexts, false);
        applyBudgetToList(containers, remaining, seenTexts, true);
    }

    private static void applyBudgetToList(ArrayList<Bundle> list, int[] remaining,
                                          java.util.HashSet<String> seenTexts, boolean deduplicateText) {
        if (list == null) return;
        for (int i = 0; i < list.size(); i++) {
            Bundle b = list.get(i);
            if (b == null) continue;
            trimFieldWithBudget(b, "cls", remaining, null, false);
            trimFieldWithBudget(b, "id", remaining, null, false);
            trimFieldWithBudget(b, "text", remaining, seenTexts, deduplicateText);
            trimFieldWithBudget(b, "selected", remaining, null, false);
            trimFieldWithBudget(b, "desc", remaining, seenTexts, deduplicateText);
        }
    }

    private static void trimFieldWithBudget(Bundle b, String key, int[] remaining,
                                            java.util.HashSet<String> seenTexts, boolean deduplicate) {
        String val = b.getString(key, "");
        if (val == null || val.isEmpty()) return;
        if (deduplicate && seenTexts != null && seenTexts.contains(val)) {
            b.putString(key, "");
            return;
        }
        int room = remaining[0];
        if (room <= 0) {
            b.putString(key, "");
            return;
        }
        if (val.length() > room) {
            val = val.substring(0, room);
            b.putString(key, val);
        }
        remaining[0] -= val.length();
        if (seenTexts != null && !val.isEmpty()) seenTexts.add(val);
    }

    /**
     * Retains the top {@code limit} smallest hit nodes AND preserves any underlying video/game
     * surface node beyond the cutoff so ContentGrabPolicy.shouldAvoidAutoGrab always sees it.
     */
    private static ArrayList<Bundle> trimHitCandidates(ArrayList<Bundle> list, int limit) {
        if (list.size() <= limit) return list;
        ArrayList<Bundle> out = new ArrayList<>(list.subList(0, limit));
        int preserved = 0;
        for (int i = limit; i < list.size() && preserved < 2; i++) {
            Bundle b = list.get(i);
            if (b != null && ContentGrabPolicy.isVideoOrGameClassName(b.getString("cls", ""))) {
                out.add(b);
                preserved++;
            }
        }
        return out;
    }

    private static ArrayList<Bundle> trimCandidates(ArrayList<Bundle> list, int limit) {
        if (list.size() <= limit) return list;
        return new ArrayList<>(list.subList(0, limit));
    }

    private static String shortViewId(String fullId) {
        if (fullId == null || fullId.isEmpty()) return "";
        int slash = fullId.indexOf('/');
        String tail = slash >= 0 ? fullId.substring(slash + 1) : fullId;
        return tail.length() > 80 ? tail.substring(0, 80) : tail;
    }

    private static String trimCap(CharSequence raw, int maxChars) {
        if (raw == null || raw.length() == 0) return "";
        int len = Math.min(raw.length(), maxChars);
        return raw.subSequence(0, len).toString().trim();
    }
}
