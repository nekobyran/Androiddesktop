package cn.paperfly.workbench;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.MenuPreferences.OneStepTheme;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Orchestrates nostalgic Smartisan-craft OneStep mode (WorkspaceMode.ONE_STEP):
 * - Machined charcoal aluminum top rail with recessed AppCatalog-backed app strip & transfer shelf keycap.
 * - 0dp pure-square live Main Window + 3..5 (3..4 on phone) aspect-locked live side mini-windows.
 * - Zero bottom Dock clutter, zero bright white overlay frames, pooled micro identity badges (no close X).
 * - Classic corner diagonal pull + high-contrast collapsed side-edge grab handle + tactile settings panel.
 */
final class OneStepModeController implements StageModeController {
    private static final int MAX_STRIP_APPS = 32;

    static final class RunningApp {
        final int instance;
        final String component;
        final String packageName;
        final String label;
        final int userId;
        final boolean primary;
        final boolean live;
        final Drawable icon;

        RunningApp(int instance, String component, String packageName, String label, int userId,
                boolean primary, boolean live, Drawable icon) {
            this.instance = instance;
            this.component = component;
            this.packageName = packageName;
            this.label = label;
            this.userId = userId;
            this.primary = primary;
            this.live = live;
            this.icon = icon;
        }
    }

    interface Host {
        Activity activity();
        FrameLayout scene();
        boolean sideLeft();
        boolean fullscreen();
        int headerCutoutTop();
        boolean isRailActive();
        int openCardCount();
        OneStepVideo video();
        boolean videoIsPrimary();
        void onPinVideo();
        void onEditVideo();
        void onRestoreVideo();
        void onVideoLayout(boolean commit);
        void onVideoPreviewCancelled();
        int transferShelfCount();
        List<RunningApp> runningApps();
        List<String> priorityComponents();
        void onLaunchApp(String component, int userId, int maxSideSlots);
        void onAddApp();
        void onToggleSide();
        void onToggleRailActive();
        void onOpenShelf();
        void onSwitchMode(View anchor);
        void onOpenMenu(View anchor);
        void onBackHome();
        void onSideSlotCountChanged();
        void onThemeChanged();
        void onOpenProgressChanged(boolean animate);
        void onChromeInteraction();
        void onNotice(String message);
        void onShowDialog(WorkbenchDialog dialog);
        void syncGestureExclusions();
    }

    private final Host host;
    private final Activity activity;
    private final AppCatalog catalog;
    private final OneStepHeaderView headerView;
    private OneStepVideoBar videoBar;
    private TextView addBelowVideo;
    private final OneStepEmptySlotsView emptySlotsView;
    private final OneStepEmptySlotsView edgeHandleOverlay;
    private final OneStepSideBadgesView sideBadgesView;
    private final OneStepCornerGesture cornerGesture;
    private final DecelerateInterpolator openInterpolator = new DecelerateInterpolator(2.0f);
    private final int[] sceneLoc = new int[2];

    private final AppCatalog.Observer catalogObserver = new AppCatalog.Observer() {
        @Override public void directoryChanged(AppCatalog.Snapshot snapshot) {
            if (active) rebuildHeaderApps();
        }
        @Override public void iconChanged(String key) {
            if (!active || key == null) return;
            AppCatalog.Entry entry = entryByKey.get(key);
            if (entry == null) return;
            AppCatalog.IconLookup lookup = catalog.lookupIcon(entry.key, entry.component,
                    activity.getResources(), false);
            if (lookup.state == AppCatalog.IconState.READY && lookup.drawable != null) {
                headerView.updateAppIcon(entry.key, lookup.drawable);
            }
        }
        @Override public void installDatesChanged() {}
    };

    private final Map<String, AppCatalog.Entry> entryByKey = new HashMap<>();

    private boolean active;
    private boolean observingCatalog;
    private final Predicate<MotionEvent> emptySlotTouch = this::handleEmptySlotTouch;
    private int emptySlotDown = -1;
    private boolean edgeHandleDown;
    private boolean edgeHandleDragging;
    private float edgeHandleStartProgress;
    private float edgeHandleDragOriginX;
    private boolean tapCancelled;
    private float downX, downY;
    private final int touchSlop;
    private boolean chromeInteractive = true;
    private int preferredSideSlots = OneStepLayout.DEFAULT_SIDE_SLOTS;
    private OneStepCraftUi.Theme theme = OneStepCraftUi.Theme.DEFAULT;
    private float openProgress = 1f;
    private ValueAnimator openAnimator;
    private OneStepLayout cachedLayout;

    OneStepModeController(Host host) {
        this.host = host;
        this.activity = host.activity();
        this.catalog = AppCatalog.get(activity);
        this.touchSlop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();

        this.emptySlotsView = new OneStepEmptySlotsView(activity, false);
        this.emptySlotsView.setVisibility(View.GONE);
        this.edgeHandleOverlay = new OneStepEmptySlotsView(activity, true);
        this.edgeHandleOverlay.setVisibility(View.GONE);
        this.sideBadgesView = new OneStepSideBadgesView(activity);
        this.sideBadgesView.setVisibility(View.GONE);

        this.headerView = new OneStepHeaderView(activity, new OneStepHeaderView.Listener() {
            @Override public void onAppClick(OneStepHeaderView.LaunchApp app) {
                if (app == null || app.component == null) return;
                host.onLaunchApp(app.component, app.userId, sideSlotCount());
                host.onChromeInteraction();
            }

            @Override public void onAddApp() {
                host.onAddApp();
                host.onChromeInteraction();
            }

            @Override public void onSwitchMode(View anchor) {
                host.onSwitchMode(anchor);
                host.onChromeInteraction();
            }

            @Override public void onToggleSide() {
                host.onToggleSide();
                host.onChromeInteraction();
            }

            @Override public void onOpenSettings(View anchor) {
                showOneStepSettings(anchor);
                host.onChromeInteraction();
            }

            @Override public void onOpenMenu(View anchor) {
                host.onOpenMenu(anchor);
                host.onChromeInteraction();
            }

            @Override public void onOpenShelf(View anchor) {
                host.onOpenShelf();
                host.onChromeInteraction();
            }

            @Override public void onVideoPin() {
                host.onPinVideo();
                host.onChromeInteraction();
            }

            @Override public void onToggleExpand() {
                animateOpenProgress(openProgress >= 0.5f ? 0f : 1f);
                host.onChromeInteraction();
            }
        });
        this.headerView.setVisibility(View.GONE);

        this.cornerGesture = new OneStepCornerGesture(host.scene(), new OneStepCornerGesture.Listener() {
            @Override public float currentOpenProgress() { return openProgress; }
            @Override public boolean currentRailRight() { return !host.sideLeft(); }
            @Override public void onCornerGestureBegin(boolean cornerRight, boolean opening) {
                cancelOpenAnimator();
                host.onChromeInteraction();
            }
            @Override public void onCornerGestureProgress(float progress) {
                setOpenProgressImmediate(progress, false);
            }
            @Override public void onCornerGestureEnd(boolean commitOpen) {
                animateOpenProgress(commitOpen ? 1f : 0f);
                host.onChromeInteraction();
            }
        });

        FrameLayout scene = host.scene();
        scene.addView(emptySlotsView, new FrameLayout.LayoutParams(-1, -1));
        emptySlotsView.setTranslationZ(dp(2));
        scene.addView(sideBadgesView, new FrameLayout.LayoutParams(-1, -1));
        sideBadgesView.setTranslationZ(dp(46));
        scene.addView(edgeHandleOverlay, new FrameLayout.LayoutParams(-1, -1));
        edgeHandleOverlay.setTranslationZ(dp(48));
        scene.addView(headerView, new FrameLayout.LayoutParams(-2, -2));
        headerView.setTranslationZ(dp(58));
    }

    @Override public WorkspaceMode mode() {
        return WorkspaceMode.ONE_STEP;
    }

    @Override public void onEnter() {
        active = true;
        cancelOpenAnimator();
        openProgress = 1f;
        emptySlotsView.setVisibility(View.VISIBLE);
        sideBadgesView.setVisibility(View.VISIBLE);
        edgeHandleOverlay.setVisibility(View.VISIBLE);
        headerView.setVisibility(View.VISIBLE);
        attachCatalogObserver();
        applyChromeLayout();
        syncWindows();
        host.syncGestureExclusions();
    }

    @Override public void onExit() {
        active = false;
        hideVideoControls();
        detachCatalogObserver();
        cancelOpenAnimator();
        cornerGesture.cancel();
        emptySlotDown = -1;
        edgeHandleDown = false;
        edgeHandleDragging = false;
        emptySlotsView.setVisibility(View.GONE);
        sideBadgesView.hideAll();
        sideBadgesView.setVisibility(View.GONE);
        edgeHandleOverlay.setVisibility(View.GONE);
        headerView.setVisibility(View.GONE);
        cachedLayout = null;
        host.syncGestureExclusions();
    }

    void onResume() {
        if (active) {
            attachCatalogObserver();
            syncWindows();
        }
    }

    void onPause() {
        cancelVideoDrag();
        cornerGesture.cancel();
        emptySlotDown = -1;
        edgeHandleDown = false;
        edgeHandleDragging = false;
        detachCatalogObserver();
    }

    void invalidateCatalog() {
        if (active) rebuildHeaderApps();
    }

    void release() {
        active = false;
        hideVideoControls();
        detachCatalogObserver();
        cancelOpenAnimator();
        cornerGesture.cancel();
        sideBadgesView.hideAll();
    }

    private void attachCatalogObserver() {
        if (observingCatalog) return;
        observingCatalog = true;
        catalog.observe(catalogObserver);
    }

    private void detachCatalogObserver() {
        if (!observingCatalog) return;
        observingCatalog = false;
        catalog.removeObserver(catalogObserver);
    }

    float transferHeaderBottom(android.graphics.RectF shelf) {
        return active ? headerView.transferHeaderBottom(shelf) : 0f;
    }

    OneStepHeaderView.LaunchApp transferAppAt(float x, float y, android.graphics.RectF bounds) {
        return active ? headerView.transferAppAt(x, y, bounds) : null;
    }

    boolean isOpen() {
        return active && openProgress > 0.25f;
    }

    float openProgress() {
        return openProgress;
    }

    void restorePreferences(int preferred, OneStepTheme savedTheme) {
        setTheme(OneStepCraftUi.Theme.valueOf(savedTheme.name()));
        preferredSideSlots = preferred;
        cachedLayout = null;
    }

    OneStepTheme preferredTheme() {
        return OneStepTheme.valueOf(theme.name());
    }

    int preferredSideSlots() {
        return preferredSideSlots;
    }

    int sideSlotCount() {
        return layout().sideSlotCount();
    }

    OneStepSideBadgesView sideBadgesView() {
        return sideBadgesView;
    }

    boolean hitsChrome(float sceneX, float sceneY) {
        if (!active) return false;
        if (headerView.hitsChrome(sceneX, sceneY)) return true;
        if (openProgress < 0.25f) {
            StageLayout.Bounds hb = layout().edgeHandleBounds();
            return sceneX >= hb.left && sceneX <= hb.right && sceneY >= hb.top && sceneY <= hb.bottom;
        }
        return false;
    }

    boolean dispatchTouchEvent(MotionEvent event, Predicate<MotionEvent> downstream, StageBackGesture back) {
        if (!active) return downstream.test(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            emptySlotDown = emptySlotAt(event);
            edgeHandleDown = emptySlotDown < 0 && hitsEdgeHandle(event);
            edgeHandleDragging = false;
            tapCancelled = false;
            downX = event.getRawX();
            downY = event.getRawY();
            if (edgeHandleDown) {
                cancelOpenAnimator();
                edgeHandleStartProgress = openProgress;
            }
        }
        if (edgeHandleDown) {
            float dx = event.getRawX() - downX;
            float dy = event.getRawY() - downY;
            if (action == MotionEvent.ACTION_POINTER_DOWN) tapCancelled = true;
            float inward = host.sideLeft() ? dx : -dx;
            if (action == MotionEvent.ACTION_MOVE) {
                if (!edgeHandleDragging && inward > touchSlop) {
                    edgeHandleDragging = true;
                    edgeHandleDragOriginX = event.getRawX();
                }
                if (edgeHandleDragging) {
                    float span = Math.max(dp(120), layout().sideColumnBounds().width());
                    float deltaInward = host.sideLeft()
                            ? (event.getRawX() - edgeHandleDragOriginX)
                            : (edgeHandleDragOriginX - event.getRawX());
                    setOpenProgressImmediate(
                            Math.max(0f, Math.min(1f, edgeHandleStartProgress + deltaInward / span)), false);
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean wasDragging = edgeHandleDragging;
                edgeHandleDown = false;
                edgeHandleDragging = false;
                if (action == MotionEvent.ACTION_UP && !tapCancelled) {
                    boolean tap = !wasDragging && dx * dx + dy * dy <= touchSlop * touchSlop;
                    boolean draggedOpen = wasDragging && openProgress >= 0.25f;
                    animateOpenProgress(tap || draggedOpen ? 1f : 0f);
                    host.onChromeInteraction();
                } else {
                    animateOpenProgress(openProgress >= 0.35f ? 1f : 0f);
                }
            }
            return true;
        }
        if (emptySlotDown >= 0) {
            // Keep routing this stream here after back sends a synthetic CANCEL to the tap target.
            boolean handled = back == null ? handleEmptySlotTouch(event) : back.dispatch(event, emptySlotTouch);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) emptySlotDown = -1;
            return handled;
        }
        return cornerGesture.dispatch(event, chromeInteractive, downstream);
    }

    private boolean handleEmptySlotTouch(MotionEvent event) {
        int action = event.getActionMasked();
        float dx = event.getRawX() - downX;
        float dy = event.getRawY() - downY;
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN
                || dx * dx + dy * dy > touchSlop * touchSlop) {
            tapCancelled = true;
        }
        if (action == MotionEvent.ACTION_UP && !tapCancelled && emptySlotDown == emptySlotAt(event)) {
            host.onAddApp();
        }
        return true;
    }

    private boolean hitsEdgeHandle(MotionEvent event) {
        if (openProgress >= 0.25f || !chromeInteractive) return false;
        host.scene().getLocationOnScreen(sceneLoc);
        float sx = event.getRawX() - sceneLoc[0];
        float sy = event.getRawY() - sceneLoc[1];
        StageLayout.Bounds hb = layout().edgeHandleBounds();
        return hb.width() > 0f && sx >= hb.left && sx <= hb.right && sy >= hb.top && sy <= hb.bottom;
    }

    private int filledSideCount() {
        return Math.max(0, host.openCardCount() - 1
                - (host.video().active() && !host.videoIsPrimary() ? 1 : 0));
    }

    void showVideoDrop(boolean show) {
        headerView.showVideoDrop(show);
    }

    void cancelVideoDrag() {
        showVideoDrop(false);
        if (videoBar != null) videoBar.cancelDrag();
    }

    private void hideVideoControls() {
        cancelVideoDrag();
        if (videoBar != null) videoBar.setVisibility(View.GONE);
        if (addBelowVideo != null) addBelowVideo.setVisibility(View.GONE);
    }

    void videoChanged() {
        cachedLayout = null;
        if (active) applyChromeLayout();
    }

    private void updateVideo(OneStepLayout l) {
        OneStepVideo video = host.video();
        headerView.showVideoButton(!video.active());
        if (!video.active()) {
            hideVideoControls();
            return;
        }
        if (videoBar == null) {
            videoBar = new OneStepVideoBar(activity, new OneStepVideoBar.Listener() {
                public void edit() { host.onEditVideo(); }
                public void restore() { host.onRestoreVideo(); }
                public void toggleHeight() { resize(layout().toggledVideoRatio(), true); }
                public void cancelPreview() {
                    if (!video.cancelPreview()) return;
                    cachedLayout = null;
                    if (!active || !video.active()) return;
                    updateContent(layout());
                    host.onVideoPreviewCancelled();
                }
                public void resize(float ratio, boolean commit) {
                    if (!active || !video.active()) return;
                    OneStepLayout previous = layout();
                    int next = previous.videoHeight(ratio);
                    if (commit || next != previous.videoBounds(1f).height()) {
                        if (commit) video.resize((float) next / Math.max(1, host.scene().getWidth()));
                        else video.preview(ratio);
                        cachedLayout = null;
                        if (!commit) updateContent(layout());
                        host.onVideoLayout(commit);
                    }
                }
            });
            videoBar.style(theme);
            videoBar.setTranslationZ(dp(47));
            host.scene().addView(videoBar, new FrameLayout.LayoutParams(-1, dp(OneStepVideo.BAR_DP)));
            addBelowVideo = WorkbenchUi.text(activity, "＋  添加下方应用", 15, 0xffefefef);
            addBelowVideo.setGravity(Gravity.CENTER);
            addBelowVideo.setOnClickListener(v -> host.onAddApp());
            addBelowVideo.setTranslationZ(dp(3));
            host.scene().addView(addBelowVideo, new FrameLayout.LayoutParams(dp(156), dp(48)));
        }
        videoBar.setVisibility(View.VISIBLE);
        videoBar.place(l.videoBounds(openProgress));
        boolean empty = host.videoIsPrimary();
        addBelowVideo.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty) {
            StageLayout.Bounds area = l.primaryBounds(openProgress);
            addBelowVideo.setTranslationX(area.left + (area.width() - dp(156)) / 2f);
            addBelowVideo.setTranslationY(area.top + (area.height() - dp(48)) / 2f);
        }
    }

    private void updateContent(OneStepLayout l) {
        int filled = filledSideCount();
        emptySlotsView.update(l, filled, openProgress);
        edgeHandleOverlay.update(l, filled, openProgress);
        updateVideo(l);
    }

    boolean canPickEmptySlot() {
        return openProgress > 0.85f && chromeInteractive;
    }

    private int emptySlotAt(MotionEvent event) {
        OneStepLayout l = layout();
        int maxSlots = l.sideSlotCount();
        int filled = filledSideCount();
        if (filled >= maxSlots || !canPickEmptySlot()) return -1;
        host.scene().getLocationOnScreen(sceneLoc);
        float sx = event.getRawX() - sceneLoc[0];
        float sy = event.getRawY() - sceneLoc[1];
        if (headerView.hitsChrome(sx, sy)) return -1;
        for (int i = filled; i < maxSlots; i++) {
            StageLayout.Bounds b = l.sideSlotBounds(i, openProgress);
            if (sx >= b.left && sx <= b.right && sy >= b.top && sy <= b.bottom) return i;
        }
        return -1;
    }

    OneStepLayout layout() {
        FrameLayout scene = host.scene();
        int w = Math.max(0, scene.getWidth());
        int h = Math.max(0, scene.getHeight());
        float density = activity.getResources().getDisplayMetrics().density;
        boolean fullscreen = host.fullscreen();
        boolean sideLeft = host.sideLeft();
        int top = fullscreen ? host.headerCutoutTop() : 0;
        if (cachedLayout == null || !cachedLayout.matches(w, h, density, fullscreen, sideLeft, preferredSideSlots, 0f, top)) {
            cachedLayout = new OneStepLayout(w, h, density, fullscreen, sideLeft, preferredSideSlots, 0f,
                    host.video().heightRatio(), top);
        }
        return cachedLayout;
    }

    OneStepLayout canvasLayout(int width, int height, float density, boolean fullscreen) {
        return new OneStepLayout(width, height, density, fullscreen, host.sideLeft(), preferredSideSlots, 0f,
                host.video().canvasRatio(), fullscreen ? host.headerCutoutTop() : 0);
    }

    StageLayout.Bounds presentedPrimaryBounds() {
        return layout().primaryBounds(openProgress);
    }

    StageLayout.Bounds presentedSideBounds(int sideIndex) {
        return layout().sideSlotBounds(sideIndex, openProgress);
    }

    List<Rect> gestureExclusionRects() {
        if (!active) return Collections.emptyList();
        boolean collapsed = openProgress < 0.25f;
        OneStepLayout l = layout();
        List<StageLayout.Bounds> raw = l.gestureExclusionBounds(collapsed);
        if (raw.isEmpty()) return Collections.emptyList();
        FrameLayout scene = host.scene();
        scene.getLocationOnScreen(sceneLoc);
        List<Rect> rects = new ArrayList<>(raw.size());
        for (StageLayout.Bounds b : raw) {
            rects.add(new Rect(
                    sceneLoc[0] + Math.round(b.left),
                    sceneLoc[1] + Math.round(b.top),
                    sceneLoc[0] + Math.round(b.right),
                    sceneLoc[1] + Math.round(b.bottom)));
        }
        return rects;
    }

    void setHeaderCutout(android.view.DisplayCutout cutout, FrameLayout.LayoutParams margins) {
        // A corner camera can overlap the controls. A centered punch hole costs no header space.
        int top = margins.topMargin;
        int bottom = top + dp(OneStepLayout.FormFactor.PHONE_LANDSCAPE.headerHeightDp);
        int left = 0, right = 0;
        if (cutout != null) {
            Rect l = cutout.getBoundingRectLeft(), r = cutout.getBoundingRectRight();
            if (l.bottom > top && l.top < bottom) left = Math.max(0, cutout.getSafeInsetLeft() - margins.leftMargin);
            if (r.bottom > top && r.top < bottom) right = Math.max(0, cutout.getSafeInsetRight() - margins.rightMargin);
        }
        headerView.setPadding(left, headerView.getPaddingTop(), right, 0);
    }

    void applyChromeLayout() {
        if (!active || host.scene().getWidth() <= 0 || host.scene().getHeight() <= 0) return;
        OneStepLayout l = layout();
        // A density change also changes the Z of the live primary window.
        edgeHandleOverlay.setTranslationZ(dp(48));
        headerView.setTranslationZ(dp(58));
        headerView.applyLayout(l);
        headerView.applyOpenProgress(l, openProgress);
        headerView.setShelfCount(host.transferShelfCount());
        updateContent(l);
        host.syncGestureExclusions();
    }

    @Override public void syncWindows() {
        if (!active) return;
        headerView.setShelfCount(host.transferShelfCount());
        rebuildHeaderApps();
        if (host.scene().getWidth() > 0 && host.scene().getHeight() > 0) {
            updateContent(layout());
        }
    }

    void syncShelfCount() {
        if (active) headerView.setShelfCount(host.transferShelfCount());
    }

    @Override public void setChromeInteractive(boolean interactive) {
        chromeInteractive = interactive;
        headerView.setChromeInteractive(interactive);
    }

    @Override public View menuAnchor() {
        return active ? headerView.menuAnchor() : null;
    }

    private void rebuildHeaderApps() {
        List<OneStepHeaderView.LaunchApp> items = new ArrayList<>();
        Set<String> seenIdentity = new HashSet<>();
        entryByKey.clear();

        // 1. Running windows first (Primary, then Side live/paused).
        List<RunningApp> running = host.runningApps();
        if (running != null) {
            for (RunningApp r : running) {
                if (r == null || r.component == null || r.packageName == null) continue;
                String identity = r.userId + ":" + r.packageName;
                if (!seenIdentity.add(identity)) continue;
                String key = r.userId + ":" + r.component;
                OneStepHeaderView.RunState state = r.primary
                        ? OneStepHeaderView.RunState.PRIMARY
                        : (r.live ? OneStepHeaderView.RunState.SIDE_LIVE : OneStepHeaderView.RunState.SIDE_PAUSED);
                Drawable icon = r.icon;
                if (icon == null) {
                    AppCatalog.IconLookup lookup = catalog.lookupIcon(key, r.component,
                            activity.getResources(), true);
                    if (lookup.state == AppCatalog.IconState.READY) icon = lookup.drawable;
                }
                items.add(new OneStepHeaderView.LaunchApp(r.instance, key, r.component, r.packageName, r.label,
                        r.userId, state, icon));
            }
        }

        // Index AppCatalog entries by component & key for fast lookup.
        AppCatalog.Snapshot snap = catalog.current();
        Map<String, AppCatalog.Entry> byComponent = new HashMap<>();
        List<AppCatalog.Entry> allEntries = snap == null ? Collections.emptyList() : snap.entries;
        for (AppCatalog.Entry e : allEntries) {
            entryByKey.put(e.key, e);
            if (e.userId == 0 && !byComponent.containsKey(e.component)) {
                byComponent.put(e.component, e);
            }
        }

        // 2. Pinned Dock & Recent apps in priority order.
        List<String> priority = host.priorityComponents();
        if (priority != null) {
            Set<String> ordered = new LinkedHashSet<>(priority);
            for (String comp : ordered) {
                if (items.size() >= MAX_STRIP_APPS) break;
                AppCatalog.Entry entry = byComponent.get(comp);
                if (entry == null) continue;
                String identity = entry.userId + ":" + entry.packageName;
                if (!seenIdentity.add(identity)) continue;
                items.add(toLaunchApp(entry));
            }
        }

        // 3. Remaining catalog apps up to MAX_STRIP_APPS.
        for (AppCatalog.Entry entry : allEntries) {
            if (items.size() >= MAX_STRIP_APPS) break;
            String identity = entry.userId + ":" + entry.packageName;
            if (!seenIdentity.add(identity)) continue;
            items.add(toLaunchApp(entry));
        }

        headerView.bindApps(items);
    }

    private OneStepHeaderView.LaunchApp toLaunchApp(AppCatalog.Entry entry) {
        AppCatalog.IconLookup lookup = catalog.lookupIcon(entry.key, entry.component,
                activity.getResources(), true);
        Drawable icon = lookup.state == AppCatalog.IconState.READY ? lookup.drawable : null;
        return new OneStepHeaderView.LaunchApp(-1, entry.key, entry.component, entry.packageName,
                entry.name, entry.userId, OneStepHeaderView.RunState.IDLE, icon);
    }

    /** Tactile Smartisan-craft settings popover (replaces the old 8-row list & arrow bug). */
    private void showOneStepSettings(View anchor) {
        OneStepLayout currentLayout = layout();
        int activeCount = currentLayout.sideSlotCount();
        int maxSlots = currentLayout.maxSideSlots();
        String subtitle = layoutSubtitle(activeCount);
        WorkbenchDialog d = new WorkbenchDialog(activity, WorkspaceModeSpec.ONE_STEP_LABEL + "精工布局", subtitle, 336).menuSurface();
        Context c = d.getContext();
        d.customSurface(OneStepCraftUi.panelSurface(c, theme));
        if (anchor != null) d.anchoredTo(anchor);

        // Compact header inside custom craft surface
        LinearLayout topBar = new LinearLayout(c);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(4), 0, dp(2), dp(8));
        LinearLayout titles = WorkbenchUi.column(c);
        TextView title = WorkbenchUi.text(c, WorkspaceModeSpec.ONE_STEP_LABEL + "精工布局", 15, OneStepCraftUi.ink(theme));
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titles.addView(title);
        TextView sub = WorkbenchUi.text(c, subtitle, 11, OneStepCraftUi.muted(theme));
        sub.setPadding(0, dp(2), 0, 0);
        titles.addView(sub);
        topBar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        android.widget.ImageButton closeBtn = WorkbenchUi.iconButton(c, WorkbenchIcon.Kind.CLOSE, "关闭" + WorkspaceModeSpec.ONE_STEP_LABEL + "设置");
        closeBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CLOSE, OneStepCraftUi.ink(theme)));
        closeBtn.setBackground(OneStepCraftUi.subtleKeycap(c, 16, theme));
        closeBtn.setPadding(dp(7), dp(7), dp(7), dp(7));
        closeBtn.setOnClickListener(v -> d.dismiss());
        topBar.addView(closeBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));
        d.body.addView(topBar);

        // 0. Authentic Smartisan Official Themes (Walnut default / OneStep 3.0 Sage Green / T1 Classic Black)
        TextView themeLabel = craftLabel(c, "锤子经典主题");
        d.body.addView(themeLabel);
        LinearLayout themeGroove = createGroove(c);
        OneStepCraftUi.Theme[] allThemes = OneStepCraftUi.Theme.values();
        List<TextView> themeCaps = new ArrayList<>(allThemes.length);
        for (int i = 0; i < allThemes.length; i++) {
            OneStepCraftUi.Theme itemTheme = allThemes[i];
            TextView cap = createSegmentCap(c, itemTheme.label, theme == itemTheme);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            if (i > 0) lp.setMarginStart(dp(4));
            themeGroove.addView(cap, lp);
            themeCaps.add(cap);
        }
        d.body.addView(themeGroove);

        // 1. Side slot count (aspect-locked ratio groove)
        TextView slotLabel = craftLabel(c, "侧窗数量（自动等比联动）");
        d.body.addView(slotLabel);
        LinearLayout slotGroove = createGroove(c);
        List<TextView> slotCaps = new ArrayList<>();
        for (int count = OneStepLayout.MIN_SIDE_SLOTS; count <= maxSlots; count++) {
            final int target = count;
            TextView cap = createSegmentCap(c, count + " 窗 · " + OneStepLayout.ratioSummary(count),
                    target == activeCount);
            cap.setOnClickListener(v -> {
                if (preferredSideSlots != target || sideSlotCount() != target) {
                    preferredSideSlots = target;
                    cachedLayout = null;
                    applyChromeLayout();
                    host.onSideSlotCountChanged();
                    sub.setText(layoutSubtitle(target));
                    for (int i = 0; i < slotCaps.size(); i++) {
                        styleSegmentCap(c, slotCaps.get(i), OneStepLayout.MIN_SIDE_SLOTS + i == target);
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            if (slotGroove.getChildCount() > 0) lp.setMarginStart(dp(4));
            slotGroove.addView(cap, lp);
            slotCaps.add(cap);
        }
        d.body.addView(slotGroove);

        // 2. Side position (Left / Right)
        TextView sideLabel = craftLabel(c, "侧栏与拐角锚点方位");
        d.body.addView(sideLabel);
        LinearLayout sideGroove = createGroove(c);
        LinearLayout leftCap = createIconSegmentCap(c, WorkbenchIcon.Kind.RAIL_LEFT, "左侧 · 左上角", host.sideLeft());
        LinearLayout rightCap = createIconSegmentCap(c, WorkbenchIcon.Kind.RAIL_RIGHT, "右侧 · 右上角", !host.sideLeft());
        leftCap.setOnClickListener(v -> {
            if (!host.sideLeft()) {
                host.onToggleSide();
                styleIconSegmentCap(c, leftCap, WorkbenchIcon.Kind.RAIL_LEFT, true);
                styleIconSegmentCap(c, rightCap, WorkbenchIcon.Kind.RAIL_RIGHT, false);
                sub.setText(layoutSubtitle(sideSlotCount()));
            }
        });
        rightCap.setOnClickListener(v -> {
            if (host.sideLeft()) {
                host.onToggleSide();
                styleIconSegmentCap(c, leftCap, WorkbenchIcon.Kind.RAIL_LEFT, false);
                styleIconSegmentCap(c, rightCap, WorkbenchIcon.Kind.RAIL_RIGHT, true);
                sub.setText(layoutSubtitle(sideSlotCount()));
            }
        });
        sideGroove.addView(leftCap, new LinearLayout.LayoutParams(0, dp(34), 1f));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        rightLp.setMarginStart(dp(4));
        sideGroove.addView(rightCap, rightLp);
        d.body.addView(sideGroove);

        // 3. Multi-live window toggle (defaults to global power-saving preference; user opts in explicitly)
        LinearLayout liveCard = new LinearLayout(c);
        liveCard.setGravity(Gravity.CENTER_VERTICAL);
        liveCard.setPadding(dp(10), dp(9), dp(10), dp(9));
        liveCard.setBackground(OneStepCraftUi.settingsCard(c, 10, theme));
        LinearLayout liveTexts = WorkbenchUi.column(c);
        TextView liveTitle = WorkbenchUi.text(c, "多活窗实时运行", 13, OneStepCraftUi.ink(theme));
        liveTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        liveTexts.addView(liveTitle);
        TextView liveDetail = WorkbenchUi.text(c,
                host.isRailActive() ? "侧窗持续动态刷新（功耗略增）" : "已省电暂停 · 点按侧窗瞬间恢复",
                10, OneStepCraftUi.muted(theme));
        liveDetail.setPadding(0, dp(2), 0, 0);
        liveTexts.addView(liveDetail);
        liveCard.addView(liveTexts, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch liveSwitch = new Switch(c);
        liveSwitch.setShowText(false);
        liveSwitch.setContentDescription("多活窗实时运行");
        liveSwitch.setChecked(host.isRailActive());
        OneStepCraftUi.styleCraftSwitch(liveSwitch, theme);
        liveCard.addView(liveSwitch);
        Runnable toggleLive = () -> {
            host.onToggleRailActive();
            boolean nowActive = host.isRailActive();
            liveSwitch.setChecked(nowActive);
            liveDetail.setText(nowActive ? "侧窗持续动态刷新（功耗略增）" : "已省电暂停 · 点按侧窗瞬间恢复");
        };
        liveCard.setOnClickListener(v -> toggleLive.run());
        liveSwitch.setOnClickListener(v -> toggleLive.run());
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(-1, -2);
        liveLp.topMargin = dp(10);
        d.body.addView(liveCard, liveLp);

        // 4. Footer 3 tactile keycaps
        LinearLayout foot = new LinearLayout(c);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(-1, -2);
        footLp.topMargin = dp(10);
        TextView modeFoot = footerKeycap(c, "切换模式", () -> d.runAfterDismiss(() -> host.onSwitchMode(anchor)));
        TextView menuFoot = footerKeycap(c, "工作台主菜单", () -> d.runAfterDismiss(() -> host.onOpenMenu(anchor)));
        TextView homeFoot = footerKeycap(c, "返回首页", () -> d.runAfterDismiss(host::onBackHome));
        foot.addView(modeFoot, new LinearLayout.LayoutParams(0, dp(36), 1f));
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        midLp.setMarginStart(dp(6));
        foot.addView(menuFoot, midLp);
        LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        endLp.setMarginStart(dp(6));
        foot.addView(homeFoot, endLp);
        d.body.addView(foot, footLp);

        Runnable restyleDialog = () -> {
            int ink = OneStepCraftUi.ink(theme);
            int muted = OneStepCraftUi.muted(theme);
            d.customSurface(OneStepCraftUi.panelSurface(c, theme));
            title.setTextColor(ink);
            sub.setTextColor(muted);
            sub.setText(layoutSubtitle(sideSlotCount()));
            closeBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CLOSE, ink));
            closeBtn.setBackground(OneStepCraftUi.subtleKeycap(c, 16, theme));
            themeLabel.setTextColor(muted);
            slotLabel.setTextColor(muted);
            sideLabel.setTextColor(muted);
            themeGroove.setBackground(OneStepCraftUi.recessedGroove(c, 9, theme));
            slotGroove.setBackground(OneStepCraftUi.recessedGroove(c, 9, theme));
            sideGroove.setBackground(OneStepCraftUi.recessedGroove(c, 9, theme));
            for (int i = 0; i < allThemes.length; i++) {
                styleSegmentCap(c, themeCaps.get(i), theme == allThemes[i]);
            }
            int curSlots = sideSlotCount();
            for (int i = 0; i < slotCaps.size(); i++) {
                styleSegmentCap(c, slotCaps.get(i), OneStepLayout.MIN_SIDE_SLOTS + i == curSlots);
            }
            styleIconSegmentCap(c, leftCap, WorkbenchIcon.Kind.RAIL_LEFT, host.sideLeft());
            styleIconSegmentCap(c, rightCap, WorkbenchIcon.Kind.RAIL_RIGHT, !host.sideLeft());
            liveCard.setBackground(OneStepCraftUi.settingsCard(c, 10, theme));
            liveTitle.setTextColor(ink);
            liveDetail.setTextColor(muted);
            OneStepCraftUi.styleCraftSwitch(liveSwitch, theme);
            for (TextView btn : new TextView[] {modeFoot, menuFoot, homeFoot}) {
                btn.setTextColor(ink);
                btn.setBackground(OneStepCraftUi.keycap(c, 8, theme));
            }
        };
        for (int i = 0; i < allThemes.length; i++) {
            final OneStepCraftUi.Theme targetTheme = allThemes[i];
            themeCaps.get(i).setOnClickListener(v -> {
                if (theme != targetTheme) {
                    setTheme(targetTheme);
                    host.onThemeChanged();
                    restyleDialog.run();
                }
            });
        }

        host.onShowDialog(d);
    }

    private void setTheme(OneStepCraftUi.Theme nextTheme) {
        OneStepCraftUi.Theme resolved = nextTheme == null ? OneStepCraftUi.Theme.DEFAULT : nextTheme;
        if (this.theme == resolved) return;
        this.theme = resolved;
        headerView.setTheme(resolved);
        if (videoBar != null) videoBar.style(resolved);
        emptySlotsView.setTheme(resolved);
        edgeHandleOverlay.setTheme(resolved);
        sideBadgesView.setTheme(resolved);
    }

    private String layoutSubtitle(int slots) {
        return theme.label + " · " + (host.sideLeft() ? "左侧" : "右侧") + " · " + slots + " 侧窗 ("
                + OneStepLayout.ratioSummary(slots) + ")";
    }

    private TextView craftLabel(Context c, String text) {
        TextView t = WorkbenchUi.text(c, text, 11, OneStepCraftUi.muted(theme));
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setPadding(dp(2), dp(8), 0, dp(5));
        return t;
    }

    private LinearLayout createGroove(Context c) {
        LinearLayout groove = new LinearLayout(c);
        groove.setOrientation(LinearLayout.HORIZONTAL);
        groove.setBackground(OneStepCraftUi.recessedGroove(c, 9, theme));
        groove.setPadding(dp(3), dp(3), dp(3), dp(3));
        return groove;
    }

    private TextView createSegmentCap(Context c, String label, boolean selected) {
        TextView cap = WorkbenchUi.text(c, label, 11,
                selected ? OneStepCraftUi.onActiveCap(theme) : OneStepCraftUi.muted(theme));
        cap.setGravity(Gravity.CENTER);
        cap.setSingleLine(true);
        cap.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cap.setPadding(dp(4), 0, dp(4), 0);
        cap.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        cap.setFocusable(true);
        styleSegmentCap(c, cap, selected);
        return cap;
    }

    private void styleSegmentCap(Context c, TextView cap, boolean selected) {
        cap.setSelected(selected);
        cap.setTextColor(selected ? OneStepCraftUi.onActiveCap(theme) : OneStepCraftUi.muted(theme));
        cap.setTypeface(Typeface.create(selected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        cap.setBackground(selected ? OneStepCraftUi.activeKeycap(c, 6.5f, theme) : WorkbenchUi.touch(c, 0, 6.5f));
    }

    private LinearLayout createIconSegmentCap(Context c, WorkbenchIcon.Kind kind, String label, boolean selected) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        box.setFocusable(true);
        int fg = selected ? OneStepCraftUi.onActiveCap(theme) : OneStepCraftUi.muted(theme);
        ImageView iv = WorkbenchUi.icon(c, kind, fg);
        box.addView(iv, new LinearLayout.LayoutParams(dp(14), dp(14)));
        TextView tv = WorkbenchUi.text(c, label, 11, fg);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.setMarginStart(dp(5));
        box.addView(tv, tlp);
        styleIconSegmentCap(c, box, kind, selected);
        return box;
    }

    private void styleIconSegmentCap(Context c, LinearLayout box, WorkbenchIcon.Kind kind, boolean selected) {
        box.setSelected(selected);
        box.setBackground(selected ? OneStepCraftUi.activeKeycap(c, 6.5f, theme) : WorkbenchUi.touch(c, 0, 6.5f));
        ImageView iv = (ImageView) box.getChildAt(0);
        TextView tv = (TextView) box.getChildAt(1);
        int fg = selected ? OneStepCraftUi.onActiveCap(theme) : OneStepCraftUi.muted(theme);
        iv.setImageDrawable(new WorkbenchIcon(kind, fg));
        tv.setTextColor(fg);
        tv.setTypeface(Typeface.create(selected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
    }

    private TextView footerKeycap(Context c, String label, Runnable action) {
        TextView btn = WorkbenchUi.text(c, label, 11, OneStepCraftUi.ink(theme));
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setFocusable(true);
        btn.setBackground(OneStepCraftUi.keycap(c, 8, theme));
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    private void cancelOpenAnimator() {
        if (openAnimator != null) {
            openAnimator.cancel();
            openAnimator = null;
        }
    }

    private void setOpenProgressImmediate(float progress, boolean animatePrimary) {
        float clamped = Math.max(0f, Math.min(1f, progress));
        if (Float.compare(openProgress, clamped) == 0) return;
        boolean wasCollapsed = openProgress < 0.25f;
        openProgress = clamped;
        boolean nowCollapsed = openProgress < 0.25f;
        if (active) {
            OneStepLayout l = layout();
            headerView.applyOpenProgress(l, openProgress);
            updateContent(l);
            if (wasCollapsed != nowCollapsed) host.syncGestureExclusions();
            host.onOpenProgressChanged(animatePrimary);
        }
    }

    private void animateOpenProgress(float target) {
        float clampedTarget = Math.max(0f, Math.min(1f, target));
        cancelOpenAnimator();
        float start = openProgress;
        if (Math.abs(clampedTarget - start) < 0.005f) {
            setOpenProgressImmediate(clampedTarget, false);
            return;
        }
        openAnimator = ValueAnimator.ofFloat(start, clampedTarget);
        openAnimator.setDuration(Math.max(130L, Math.round(230f * Math.abs(clampedTarget - start))));
        openAnimator.setInterpolator(openInterpolator);
        openAnimator.addUpdateListener(anim -> setOpenProgressImmediate((Float) anim.getAnimatedValue(), false));
        openAnimator.start();
    }

    private int dp(float value) {
        return WorkbenchUi.dp(activity, value);
    }
}
