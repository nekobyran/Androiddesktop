package cn.paperfly.workbench;

import android.app.Activity;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.external.CompanionDeckView;
import cn.paperfly.workbench.external.ExternalDisplayMonitor;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import cn.paperfly.workbench.external.ExternalDisplayPreferences;
import cn.paperfly.workbench.external.ExternalInputRelay;
import cn.paperfly.workbench.external.ExternalReconnect;
import cn.paperfly.workbench.external.ExternalStagePresentation;
import cn.paperfly.workbench.model.TrackpadConfig;
import cn.paperfly.workbench.model.TrackpadConfig.SwipeDirection;
import java.util.concurrent.Executor;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.List;
import java.util.Set;

/**
 * Coordinates external monitor discovery, full-bleed Presentation mounting across all 7 workspace
 * modes, companion input deck lifecycle, privacy curtain, per-app scaling, and clean hot-unplug
 * fallback back to the phone screen without restarting live app tasks.
 */
final class StageExternalPresenter {
    interface Host {
        boolean isAlive();
        boolean isForeground();
        android.os.IBinder stageSession();
        boolean hasProtectedContent();
        void setScreenshotFrame(boolean enabled);
        Set<Integer> ownedLiveDisplayIds();
        WorkspaceMode currentWorkspaceMode();
        String activeAppName();
        String activeAppPackage();
        default int activeAppUserId() { return 0; }
        void switchWorkspaceMode(WorkspaceMode mode, boolean awaitOutputLayout);
        void setImeOnPhone(boolean enabled, boolean user);
        void onStageMetricsChanged(boolean externalActive);
        default void onExternalDpiStateChanged() {}
        void onAppScaleChanged(String packageName);
        default void onAppScaleChanged(String packageName, int userId) { onAppScaleChanged(packageName); }
        boolean dispatchExternalTouch(MotionEvent event);
        boolean dispatchExternalGenericMotion(MotionEvent event);
        boolean dispatchExternalKey(KeyEvent event);
        void focusCurrent();
        int activeTargetDisplayId();
        boolean forwardKeyEventToDisplay(int displayId, KeyEvent event);
        void cancelStageTouches();
        void suspendExternalInput();
        void onLocalImeFocused();
        void beforeLocalSceneDetach(Runnable move);
        void endMouseHover();
        void onBackApp();
        void onCycleWindow(boolean reverse);
        void onToggleFullscreen();
        void onOpenMenu();
        void onShelf();
        boolean modalOpen();
        void onPickApp();
        AppPanel externalAppPicker();
        void onOpenCombinations();
        void onOpenAppearance();
        void showDialog(WorkbenchDialog dialog, boolean preferLocalPhone);
        void syncTouchLayer();
        void syncRefreshRate();
        void onDefaultDisplayChanged();
        void notice(String message);
    }

    private final Activity activity;
    private final FrameLayout localRoot;
    private final InsetBackdropHost backdropHost;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExternalDisplayPreferences prefs;
    private final Executor worker;
    private final TrackpadPriority priority;
    private boolean resumed, gestureConflict, canPauseGestures;
    private int conflictGeneration;
    private WorkbenchDialog trackpadDialog;
    private ExternalDisplayMonitor monitor;
    private ExternalInputRelay inputRelay;
    private ExternalStagePresentation presentation;
    private CompanionDeckView companionDeck;
    private ExternalScreenshot screenshot;
    private StageTouchScroll touchScroll;

    private ExternalOutputController output;
    private int serviceCanvasEdge = CanvasSize.DEFAULT_MAX_EDGE;
    private ExternalReconnect reconnect;
    private final ExternalReconnect.Reopens reopens = new ExternalReconnect.Reopens();
    private final Runnable reopen = () -> tryReopen(null);
    private final Runnable giveUp = this::onRecoveryTimeout;
    private View promptBanner;
    private WorkbenchDialog settingsDialog;
    private boolean settingsPreferLocalPhone;
    private View settingsAnchor;
    private Runnable settingsOnBack;
    private String settingsAppPkg;
    private int settingsAppUserId;

    private ExternalDisplayPolicy.DisplayInfo connectedDisplay;
    private final ExternalReconnect.Connection connection = new ExternalReconnect.Connection();
    private ExternalDisplayPolicy.Mode mode = ExternalDisplayPolicy.Mode.MIRROR;
    private int stageWidth, stageHeight, densityDpi, windowWidth, windowHeight;
    private int lastSignalWidth, lastSignalHeight, lastNativeDensityDpi;
    private float lastRefreshRate;
    private boolean metricsQueued;
    private final Runnable commitMetrics = () -> {
        metricsQueued = false;
        commitExternalMetrics();
    };
    private int promptedDisplayId = -1;
    private boolean resumeOnStart;
    private boolean privacyCurtainEnabled;
    private WorkspaceMode phoneModeBeforeExternal;
    private float savedWindowBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;

    StageExternalPresenter(Activity activity, FrameLayout localRoot, InsetBackdropHost backdropHost, Executor worker, Host host) {
        this.worker = worker;
        this.activity = activity;
        this.localRoot = localRoot;
        this.backdropHost = backdropHost;
        this.host = host;
        this.prefs = new ExternalDisplayPreferences(activity);
        this.priority = new TrackpadPriority(worker, main::post,
                action -> main.postDelayed(action, 40L), this::requestGestures, state -> {
            if (host.isForeground()) host.notice(state == ThreeFingerLease.RESTORE_PENDING
                    ? "系统三指手势尚未恢复，请重新激活工作台后检查"
                    : "无法暂停系统三指手势，可单指双击后按住拖移");
        });
        this.monitor = new ExternalDisplayMonitor(activity, host::ownedLiveDisplayIds,
                this::onDisplaysChanged, host::onDefaultDisplayChanged);
    }

    boolean acquireTouchScroll(StageTouchScroll.Target app, String pkg, int dpi, MotionEvent event) {
        return touchScroll != null && touchScroll.acquire(app, pkg, dpi, event);
    }

    void interruptTouchScroll(StageTouchScroll.Target app) {
        if (touchScroll != null) touchScroll.interrupt(app);
    }

    void start() {
        if (monitor != null) monitor.start();
    }

    boolean connected() { return connectedDisplay != null && reconnect == null; }
    boolean reconnecting() { return reconnect != null; }

    void cancelInput() {
        if (companionDeck != null) companionDeck.cancelInput();
    }

    private int requestGestures(int display) {
        try {
            IWorkbenchService remote = BridgeState.service();
            if (remote != null) return remote.trackpadGestures(display, host.stageSession());
        } catch (android.os.RemoteException | RuntimeException unavailable) {
            // An older helper may not implement this transaction.
        }
        return ThreeFingerLease.UNAVAILABLE;
    }

    private void detectGestureConflict() {
        int token = ++conflictGeneration;
        worker.execute(() -> {
            int status = requestGestures(ThreeFingerLease.INSPECT);
            boolean supported = status == ThreeFingerLease.ENABLED || status == ThreeFingerLease.PAUSED;
            boolean detected = supported;
            if (status == ThreeFingerLease.UNAVAILABLE) {
                try {
                    android.content.ContentResolver resolver = activity.getContentResolver();
                    detected = android.provider.Settings.System.getInt(resolver, ThreeFingerLease.MASTER, 1) != 0
                            && ThreeFingerLease.hasAction(key -> android.provider.Settings.System.getString(resolver, key));
                } catch (RuntimeException unavailable) {
                    // Private OEM setting. Keep the single-finger fallback.
                }
            }
            boolean conflict = detected;
            main.post(() -> {
                if (token != conflictGeneration || !host.isAlive() || monitor == null) return;
                gestureConflict = conflict;
                canPauseGestures = supported;
                if (companionDeck != null) companionDeck.configureTrackpad(prefs.trackpad(), conflict, supported);
            });
        });
    }

    private volatile int mouseGeneration;
    private boolean nativeMouse, outputStopped;
    private final int[] deckLocation = new int[2];

    void syncMouseOutput() {
        // A translucent system dialog can pause a still-visible stage. Keep its
        // mouse on the monitor until the host actually stops or the output goes away.
        if (!resumed && !outputStopped && isActive() && connected()) return;
        int target = resumed && isActive() && connected() ? connectedDisplay.displayId : 0;
        int ticket = ++mouseGeneration;
        android.os.IBinder session = host.stageSession();
        worker.execute(() -> {
            if (ticket != mouseGeneration) return;
            IWorkbenchService remote = BridgeState.service();
            if (remote == null) return;
            try { remote.routeExternalMouse(target, session); }
            catch (android.os.RemoteException | RuntimeException | LinkageError unsupported) {
                // Older helpers retain the companion route.
            }
        });
    }

    void onSessionReset() {
        mouseGeneration++;
        priority.detachSession();
    }

    void onSessionReady() {
        if (!priority.attachSession()) return;
        if (isActive()) syncMouseOutput();
        if (connectedDisplay != null && !canPauseGestures) detectGestureConflict();
        syncDragPriority();
    }

    boolean mayNeedGestureRecovery() {
        return priority.requested() && canPauseGestures;
    }

    void syncDragPriority() {
        if (companionDeck == null && !priority.requested()) return;
        int display = isActive() && connected() ? connectedDisplay.displayId : 0;
        // Shared input focus normally belongs to the external app while the phone pad is in use.
        priority.update(display, prefs.trackpad(), resumed && host.isForeground(),
                touchpadVisible(),
                privacyCurtainEnabled || host.modalOpen());
    }

    void onPause() {
        resumed = false;
        syncDragPriority();
        cancelInput();
    }

    void onResume() {
        outputStopped = false;
        resumed = true;
        if (isActive()) syncMouseOutput();
        syncDragPriority();
        if (monitor != null) monitor.refresh();
        if (reconnect != null) {
            scheduleReopen();
            return;
        }
        if (connectedDisplay != null) detectGestureConflict();
        if (resumeOnStart) {
            resumeOnStart = false;
            if (connectedDisplay != null && mode == ExternalDisplayPolicy.Mode.EXTENDED) {
                int ticket = connection.generation();
                main.post(() -> {
                    if (host.isForeground() && connection.resolve(ticket, connectedDisplay) != null) {
                        enterExtendedMode(connectedDisplay, false);
                    } else if (phoneModeBeforeExternal != null && !isActive()) {
                        finishDisconnectedSession(true);
                    }
                });
            } else if (phoneModeBeforeExternal != null && !isActive()) {
                finishDisconnectedSession(true);
            }
        }
    }

    /** Preserves the user's phone WorkspaceMode when persisting MenuPreferences during an external session. */
    WorkspaceMode persistedWorkspaceMode(WorkspaceMode current) {
        return phoneModeBeforeExternal != null ? phoneModeBeforeExternal : current;
    }

    private void finishDisconnectedSession(boolean notify) {
        resumeOnStart = false;
        privacyCurtainEnabled = false;
        mode = ExternalDisplayPolicy.Mode.MIRROR;
        prefs.setPreferredMode(ExternalDisplayPolicy.Mode.MIRROR);
        WorkspaceMode restoreMode = phoneModeBeforeExternal;
        phoneModeBeforeExternal = null;
        if (restoreMode != null && host.isAlive() && restoreMode != host.currentWorkspaceMode()) {
            host.switchWorkspaceMode(restoreMode, true);
        }
        host.syncTouchLayer();
        host.syncRefreshRate();
        postLocalMetrics();
        if (notify) host.notice("外接显示器已断开，已切回本机屏幕");
    }

    void onStop(boolean preserveForResume) {
        outputStopped = true;
        cancelScreenshot();
        if (reconnect != null) {
            exitExtendedMode(true, false);
        } else if (preserveForResume && isActive()) {
            resumeOnStart = true;
            exitExtendedMode(false, false);
        } else if (isActive()) {
            // System pickers can stop the host while preserving its Presentation.
            syncMouseOutput();
        }
    }

    void close() {
        resumed = false;
        onSessionReset();
        if (trackpadDialog != null && trackpadDialog.isShowing()) trackpadDialog.dismiss();
        trackpadDialog = null;
        dismissPromptBanner();
        if (settingsDialog != null && settingsDialog.isShowing()) {
            try { settingsDialog.dismiss(); } catch (RuntimeException ignored) {}
        }
        settingsDialog = null;
        if (monitor != null) {
            monitor.close();
            monitor = null;
        }
        if (inputRelay != null) {
            inputRelay.close();
            inputRelay = null;
        }
        if (presentation != null || companionDeck != null) {
            exitExtendedMode(false, false);
        }
    }

    /** Includes a temporarily detached presentation that will be restored on resume. */
    boolean hasExtendedSession() {
        return isActive() || resumeOnStart || reconnect != null || phoneModeBeforeExternal != null;
    }

    boolean isActive() {
        return presentation != null && stageWidth > 0 && stageHeight > 0 && densityDpi > 0;
    }

    float stageDensity() {
        return isActive() ? densityDpi / 160f : activity.getResources().getDisplayMetrics().density;
    }

    int stageDensityDpi() {
        return isActive() ? densityDpi : activity.getResources().getDisplayMetrics().densityDpi;
    }

    int effectiveGlobalDpi() {
        return isActive() ? densityDpi : 0;
    }

    int defaultGlobalDpi() {
        return isActive() ? ExternalDisplayPolicy.defaultDensityDpi(stageWidth, stageHeight) : 0;
    }

    int customGlobalDpi() {
        return prefs.customDensityDpi();
    }

    int[] quickGlobalDpiOptions() {
        return isActive() ? ExternalDisplayPolicy.quickDpiOptions(stageWidth, stageHeight) : new int[0];
    }

    void setGlobalDpi(int dpi) {
        int clamped = ExternalDisplayPolicy.clampCustomDpi(dpi);
        if (clamped <= 0) {
            resetGlobalDpi();
            return;
        }
        prefs.setCustomDensityDpi(clamped);
        if (isActive() && connectedDisplay != null) {
            applyMetrics(connectedDisplay);
            host.notice("外屏全局 DPI：" + densityDpi);
        } else {
            syncPanelScaleLabels();
        }
    }

    void resetGlobalDpi() {
        prefs.setDisplayScale(ExternalDisplayPolicy.DisplayScale.STANDARD);
        if (isActive() && connectedDisplay != null) {
            applyMetrics(connectedDisplay);
            host.notice("外屏全局 DPI 已恢复默认（" + densityDpi + "）");
        } else {
            syncPanelScaleLabels();
        }
    }

    int stageWidth() {
        return stageWidth;
    }

    int stageHeight() {
        return stageHeight;
    }

    Rect stageBounds() {
        if (isActive()) return new Rect(0, 0, stageWidth, stageHeight);
        return WindowCompat.currentWindowBounds(activity);
    }

    Rect stageMaxBounds() {
        if (isActive()) return new Rect(0, 0, stageWidth, stageHeight);
        return WindowCompat.maximumWindowBounds(activity);
    }

    float effectiveRefreshRate(float fallbackRate) {
        if (!isActive()) return fallbackRate;
        return Math.min(fallbackRate, ExternalDisplayPolicy.effectiveRefreshRate(connectedDisplay, fallbackRate));
    }

    float outputRefreshRate() {
        return isActive() ? ExternalDisplayPolicy.effectiveRefreshRate(connectedDisplay, 0f) : 0f;
    }

    ExternalDisplayPolicy.AppScalePreset appScalePreset(String packageName) {
        return prefs.appScalePreset(packageName, 0);
    }

    ExternalDisplayPolicy.AppScalePreset appScalePreset(String packageName, int userId) {
        return prefs.appScalePreset(packageName, userId);
    }

    int appCustomDpi(String packageName, int userId) {
        return prefs.appCustomDpi(packageName, userId);
    }

    boolean hasAppDpiOverride(String packageName, int userId) {
        return prefs.appCustomDpi(packageName, userId) > 0
                || prefs.appScalePreset(packageName, userId) != ExternalDisplayPolicy.AppScalePreset.AUTO;
    }

    int resolveEffectiveAppDpi(int baseDensityDpi, String packageName, int userId) {
        if (!isActive()) return baseDensityDpi;
        return ExternalDisplayPolicy.resolveAppDpi(
                baseDensityDpi, prefs.appCustomDpi(packageName, userId), prefs.appScalePreset(packageName, userId));
    }

    // Both the initial budget reservation and every later resize use this bound.
    int canvasLimit() {
        int requested = output != null ? output.canvasLimit()
                : prefs.capFourKCanvas() ? ExternalDisplayPolicy.FOUR_K_CANVAS_MAX_EDGE
                : ExternalDisplayPolicy.UNLIMITED_CANVAS_MAX_EDGE;
        return Math.min(requested, serviceCanvasEdge);
    }

    void setServiceCanvasEdge(int reported) {
        int edge = CanvasSize.serviceEdgeLimit(reported);
        if (edge == serviceCanvasEdge) return;
        int before = isActive() ? canvasLimit() : 0;
        serviceCanvasEdge = edge;
        if (output != null) output.updateSharpLimit(edge);
        if (before == 0) return;
        int after = canvasLimit();
        if (before != after && Math.max(stageWidth, stageHeight) > Math.min(before, after)) onSceneResized();
    }

    private void commitExternalMetrics() {
        if (host.isAlive() && isActive() && reconnect == null) host.onStageMetricsChanged(true);
    }

    private void postLocalMetrics() {
        main.post(() -> {
            if (host.isAlive() && !isActive()) host.onStageMetricsChanged(false);
        });
    }

    // The child scene is laid out before the Presentation's root receives its new bounds.
    // Consume both callbacks together so the old density is never applied to the new scene.
    void onSceneResized() {
        if (metricsQueued || !isActive()) return;
        main.removeCallbacks(commitMetrics);
        metricsQueued = true;
        main.post(commitMetrics);
    }

    CanvasSize applyCanvasOverrides(CanvasSize size, String packageName) {
        return applyCanvasOverrides(size, packageName, 0);
    }

    CanvasSize applyCanvasOverrides(CanvasSize size, String packageName, int userId) {
        return applyCanvasOverrides(size, packageName, userId, false, CanvasSize.DEFAULT_MAX_EDGE, 0L);
    }

    CanvasSize applyCanvasOverrides(CanvasSize size, String packageName, int userId,
                                    boolean allowPixelScale, int maxEdge, long maxPixels) {
        if (!isActive() || size == null) return size;
        int customDpi = prefs.appCustomDpi(packageName, userId);
        ExternalDisplayPolicy.AppScalePreset preset = prefs.appScalePreset(packageName, userId);
        ExternalDisplayPolicy.ScaledCanvas scaled = ExternalDisplayPolicy.applyAppDpiCanvas(
                size.width, size.height, size.density, customDpi, preset, allowPixelScale, maxEdge, maxPixels);
        if (scaled.width() == size.width && scaled.height() == size.height && scaled.density() == size.density) {
            return size;
        }
        CanvasSize rescaled = CanvasSize.nativeDisplay(scaled.width(), scaled.height(), scaled.density());
        return size.portraitCompatibility ? rescaled.asPortraitCompatibility() : rescaled;
    }

    void preparePicker(AppPanel picker) {
        if (!isActive() || companionDeck == null || reconnect != null) return;
        if (inputRelay != null) inputRelay.cancelPendingEnter();
        picker.onExternalStage(backdropHost, presentation.getContext(), densityDpi, companionDeck::setPickerSearch);
    }

    boolean usesPhoneKeyboard() {
        return isActive() && prefs.keyboard().onPhone();
    }

    boolean touchpadVisible() {
        return companionDeck != null && companionDeck.touchpadVisible();
    }

    // The physical mouse belongs to the output, even over the phone's tools or
    // manual keyboard. Native Presentation samples bypass this entry point.
    boolean forwardPhoneMouse(MotionEvent event, boolean generic) {
        if (companionDeck == null || !cn.paperfly.workbench.external.ExternalPointerTarget.isMouse(event))
            return false;
        if (isActive() && reconnect == null && !privacyCurtainEnabled && host.isForeground()) {
            if (event.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT) nativeMouse = false;
            if (generic) companionDeck.dispatchGenericMotionEvent(event);
            else companionDeck.dispatchTouchEvent(event);
        }
        return true;
    }

    boolean forwardDialogMouse(MotionEvent event, boolean generic) {
        if (companionDeck == null || !cn.paperfly.workbench.external.ExternalPointerTarget.isMouse(event))
            return false;
        companionDeck.getLocationOnScreen(deckLocation);
        float dx = event.getRawX() - event.getX() - deckLocation[0];
        float dy = event.getRawY() - event.getY() - deckLocation[1];
        event.offsetLocation(dx, dy);
        try { return forwardPhoneMouse(event, generic); }
        finally { event.offsetLocation(-dx, -dy); }
    }

    PointerIcon companionPointerIcon(MotionEvent event) {
        return companionDeck != null ? companionDeck.forwardedMouseIcon(event) : null;
    }

    boolean canRecoverPhoneIme() {
        return !privacyCurtainEnabled && reconnect == null && companionDeck != null
                && companionDeck.isAttachedToWindow() && !companionDeck.isGuideVisible()
                && !editingCompanionText() && usesPhoneKeyboard();
    }

    boolean editingCompanionText() {
        return companionDeck != null && companionDeck.isLocalImeFocused();
    }

    boolean hasPendingDraft() {
        return companionDeck != null && companionDeck.hasPendingDraft();
    }

    boolean localEditorOwnsKey(KeyEvent event) {
        if (reconnecting() || editingCompanionText()) return true;
        if (!hasPendingDraft() || !InputPolicy.allowedKey(event.getKeyCode())) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) companionDeck.resumeDraft();
        return true;
    }

    private void dismissPicker() {
        AppPanel picker = host.externalAppPicker();
        if (picker != null) picker.dismiss();
    }

    boolean handleBack() {
        if (reconnect != null) {
            exitExtendedMode(true, true);
            return true;
        }
        if (companionDeck != null) companionDeck.stopScroll();
        if (output != null && output.handleBack()) return true;
        if (companionDeck != null && companionDeck.dismissTrackpadGuide()) return true;
        if (companionDeck != null && companionDeck.isBlackout()) {
            companionDeck.setBlackout(false);
            return true;
        }
        if (editingCompanionText()) {
            companionDeck.clearLocalImeFocus();
            return true;
        }
        return false;
    }

    void updateActiveApp(String appName, String packageName) {
        updateActiveApp(appName, packageName, 0);
    }

    void updateActiveApp(String appName, String packageName, int userId) {
        if (inputRelay != null) inputRelay.cancelPendingEnter();
        if (companionDeck != null) {
            companionDeck.updateActiveApp(appName, prefs.appScalePreset(packageName, userId),
                    prefs.appCustomDpi(packageName, userId));
        }
        String nextPkg = packageName == null ? "" : packageName;
        if (settingsDialog != null && settingsDialog.isShowing()) {
            if (!nextPkg.equals(settingsAppPkg) || userId != settingsAppUserId) {
                refreshOpenSettingsPanel();
            } else {
                ExternalDisplayPanel.syncActiveAppScale(settingsDialog, appName,
                        prefs.appScalePreset(packageName, userId), prefs.appCustomDpi(packageName, userId));
            }
        }
    }

    void updateWorkspaceMode(WorkspaceMode workspaceMode) {
        if (companionDeck != null) {
            companionDeck.updateWorkspaceMode(workspaceMode);
        }
    }

    void takeScreenshot() {
        if (!isActive() || reconnect != null || !host.isForeground()) return;
        if (privacyCurtainEnabled) {
            host.notice("请先解除隐私遮屏，再截取外屏画面");
            return;
        }
        if (screenshot != null) {
            host.notice("正在保存外屏截图");
            return;
        }
        if (companionDeck != null) companionDeck.setScreenshotBusy(true);
        screenshot = new ExternalScreenshot(presentation, host, main,
                ExternalDisplayPolicy.screenshotSize(stageWidth, stageHeight), () -> {
                    screenshot = null;
                    if (companionDeck != null) companionDeck.setScreenshotBusy(false);
                });
        screenshot.start();
    }

    private void cancelScreenshot() {
        if (screenshot != null) screenshot.cancel();
    }

    void togglePrivacyCurtain() {
        setPrivacyCurtain(!privacyCurtainEnabled);
    }

    void setPrivacyCurtain(boolean enabled) {
        if (presentation == null) return;
        if (privacyCurtainEnabled == enabled && presentation.isPrivacyCurtainEnabled() == enabled) return;
        cancelInput();
        if (enabled && touchScroll != null) touchScroll.interrupt();
        if (enabled) cancelScreenshot();
        privacyCurtainEnabled = enabled;
        presentation.setPrivacyCurtain(privacyCurtainEnabled);
        syncDragPriority();
        if (companionDeck != null) companionDeck.updatePrivacyCurtain(privacyCurtainEnabled);
        if (settingsDialog != null && settingsDialog.isShowing()) {
            ExternalDisplayPanel.syncPrivacyCurtain(settingsDialog, privacyCurtainEnabled);
        }
        host.notice(privacyCurtainEnabled ? "已开启外屏隐私遮屏" : "已恢复外屏画面");
    }

    private void refreshOpenSettingsPanel() {
        if (settingsDialog == null || !settingsDialog.isShowing()) return;
        boolean preferLocal = settingsPreferLocalPhone;
        View savedAnchor = settingsAnchor;
        Runnable savedOnBack = settingsOnBack;
        settingsDialog.dismiss();
        main.post(() -> {
            if (host.isAlive()) showPanel(preferLocal, savedAnchor, savedOnBack);
        });
    }

    private void saveTrackpad(TrackpadConfig config) {
        if (!prefs.setTrackpad(config)) host.notice("已保留无法读取的手势设置，本次调整仅在当前会话生效");
        if (companionDeck != null) companionDeck.configureTrackpad(config, gestureConflict, canPauseGestures);
    }

    private void showTrackpad(boolean local, Runnable back) {
        if (!host.isForeground() || host.modalOpen() || (trackpadDialog != null && trackpadDialog.isShowing())) return;
        cancelInput();
        Runnable tutorial = companionDeck == null ? null : () -> {
            if (companionDeck != null) {
                companionDeck.configureTrackpad(prefs.trackpad().with(TrackpadConfig.Option.TUTORIAL_SEEN, false),
                        gestureConflict, canPauseGestures);
            }
        };
        trackpadDialog = new TrackpadPanel(activity, prefs.trackpad(), gestureConflict, canPauseGestures,
                this::saveTrackpad, tutorial, back).dialog();
        host.showDialog(trackpadDialog, local);
    }

    void showPanel(boolean preferLocalPhone) {
        showPanel(preferLocalPhone, null, null);
    }

    void showPanel(boolean preferLocalPhone, View anchor, Runnable onBack) {
        if (monitor != null) monitor.refresh();
        if (reconnect != null) return;
        cancelInput();
        settingsPreferLocalPhone = preferLocalPhone;
        settingsAnchor = anchor;
        settingsOnBack = onBack;
        String appName = host.activeAppName();
        final String targetPkg = host.activeAppPackage() == null ? "" : host.activeAppPackage();
        final int targetUserId = host.activeAppUserId();
        settingsAppPkg = targetPkg;
        settingsAppUserId = targetUserId;
        boolean privacyOn = presentation != null && presentation.isPrivacyCurtainEnabled();
        WorkbenchDialog dialog = ExternalDisplayPanel.create(
                activity, anchor, connectedDisplay, mode, prefs, appName,
                prefs.appScalePreset(targetPkg, targetUserId), prefs.appCustomDpi(targetPkg, targetUserId), privacyOn,
                new ExternalDisplayPanel.Actions() {
                    @Override public void onRecoverPicture() {
                        beginRecovery(true);
                    }

                    @Override public void onOutputMode() {
                        if (output == null) return;
                        output.showPicker(preferLocalPhone, serviceCanvasEdge, Math.max(stageWidth, stageHeight),
                                () -> showPanel(preferLocalPhone, anchor, onBack));
                    }

                    @Override public void onKeyboard(boolean onPhone) {
                        boolean saved = prefs.keyboard().select(onPhone);
                        if (!saved) host.notice("键盘位置仅在本次使用时生效，已保留原设置");
                        if (!isActive()) return;
                        if (companionDeck != null) companionDeck.clearLocalImeFocus();
                        // The dialog already restored touch routing with the previous preference.
                        host.syncTouchLayer();
                        host.setImeOnPhone(onPhone, true);
                    }

                    @Override public void onTrackpad() {
                        showTrackpad(preferLocalPhone, () -> showPanel(preferLocalPhone, anchor, onBack));
                    }

                    @Override public void onSelectMode(ExternalDisplayPolicy.Mode selectedMode) {
                        prefs.setPreferredMode(selectedMode);
                        if (selectedMode == ExternalDisplayPolicy.Mode.EXTENDED) {
                            if (connectedDisplay == null) {
                                host.notice("未检测到独立的外接显示器");
                                return;
                            }
                            enterExtendedMode(connectedDisplay, true);
                        } else {
                            exitExtendedMode(true, true);
                        }
                    }

                    @Override public void onSelectDefaultWorkspaceMode(WorkspaceMode selectedWorkspaceMode) {
                        prefs.setExternalWorkspaceMode(selectedWorkspaceMode);
                        if (isActive() && selectedWorkspaceMode != null) {
                            host.switchWorkspaceMode(selectedWorkspaceMode, false);
                        }
                        host.notice(selectedWorkspaceMode == null
                                ? "外屏默认模式：跟随本机"
                                : "已更新外屏默认模式");
                    }

                    @Override public void onSelectScale(ExternalDisplayPolicy.DisplayScale scale) {
                        prefs.setDisplayScale(scale);
                        if (isActive() && connectedDisplay != null) {
                            applyMetrics(connectedDisplay);
                            host.notice("外屏缩放已调整为 " + scale.label + "（" + densityDpi + " DPI）");
                        } else {
                            syncPanelScaleLabels();
                        }
                    }

                    @Override public void onSelectCustomDpi(int dpi) {
                        setGlobalDpi(dpi);
                    }

                    @Override public void onResetGlobalDpi() {
                        resetGlobalDpi();
                    }

                    @Override public void onSelectActiveAppScale(ExternalDisplayPolicy.AppScalePreset preset) {
                        applyActiveAppScale(targetPkg, targetUserId, preset);
                    }

                    @Override public void onSelectAspectMode(ExternalDisplayPolicy.AspectMode aspectMode) {
                        prefs.setAspectMode(aspectMode);
                        if (isActive() && connectedDisplay != null) {
                            applyMetrics(connectedDisplay);
                            host.notice("外屏比例校正：" + aspectMode.label);
                        } else if (connectedDisplay != null) {
                            syncPanelScaleLabels();
                        }
                    }

                    @Override public boolean nativeMouse() { return nativeMouse; }
                    @Override public void onMouseSpeed(int percent) {
                        if (!prefs.mouseSpeed().select(percent)) {
                            host.notice("鼠标速度仅在本次使用时生效，未能保存");
                        }
                        if (companionDeck != null) companionDeck.setMouseSpeed(prefs.mouseSpeed().percent());
                    }

                    @Override public void onSelectSensitivity(float sensitivity) {
                        prefs.setTouchpadSensitivity(sensitivity);
                        if (companionDeck != null && connectedDisplay != null) {
                            companionDeck.updateDisplayInfo(stageDisplayInfo(connectedDisplay, stageWidth, stageHeight),
                                    sensitivity, prefs.naturalScroll());
                        }
                    }

                    @Override public void onTogglePrivacyCurtain() {
                        togglePrivacyCurtain();
                    }

                    @Override public void onSetPrivacyCurtain(boolean enabled) {
                        setPrivacyCurtain(enabled);
                    }

                    @Override public boolean activeAppTouchScroll() {
                        return prefs.touchScroll().enabled(targetPkg);
                    }

                    @Override public void onToggleAppTouchScroll(boolean enabled) {
                        if (!prefs.setTouchScroll(targetPkg, enabled)) {
                            host.notice("原有配置无法读取，本次更改仅在当前会话生效");
                        }
                    }

                    @Override public void onToggleNaturalScroll(boolean enabled) {
                        prefs.setNaturalScroll(enabled);
                        if (companionDeck != null && connectedDisplay != null) {
                            companionDeck.updateDisplayInfo(stageDisplayInfo(connectedDisplay, stageWidth, stageHeight),
                                    prefs.touchpadSensitivity(), enabled);
                        }
                    }

                    @Override public void onTogglePromptOnConnect(boolean enabled) {
                        prefs.setPromptOnConnect(enabled);
                    }
                }, onBack);
        settingsDialog = dialog;
        syncPanelScaleLabels();
        host.showDialog(dialog, preferLocalPhone);
    }

    private void syncPanelScaleLabels() {
        if (settingsDialog == null) return;
        int customDpi = prefs.customDensityDpi();
        ExternalDisplayPolicy.DisplayScale scale = prefs.displayScale();
        if (isActive()) {
            ExternalDisplayPanel.syncScaleAndDpi(settingsDialog, stageWidth, stageHeight, scale, densityDpi, customDpi);
        } else if (connectedDisplay != null) {
            ExternalDisplayPolicy.ViewportSpec preview = ExternalDisplayPolicy.computeViewport(
                    connectedDisplay.width, connectedDisplay.height, connectedDisplay.signalWidth,
                    connectedDisplay.signalHeight, prefs.aspectMode());
            int previewDpi = ExternalDisplayPolicy.effectiveDensityDpi(
                    preview.stageWidth, preview.stageHeight, connectedDisplay.nativeDensityDpi, scale, customDpi);
            ExternalDisplayPanel.syncScaleAndDpi(settingsDialog, preview.stageWidth, preview.stageHeight,
                    scale, previewDpi, customDpi);
        } else {
            int fallbackDpi = ExternalDisplayPolicy.effectiveDensityDpi(1920, 1080, 160, scale, customDpi);
            ExternalDisplayPanel.syncScaleAndDpi(settingsDialog, 1920, 1080, scale, fallbackDpi, customDpi);
        }
    }

    private void applyActiveAppScale(ExternalDisplayPolicy.AppScalePreset preset) {
        applyActiveAppScale(host.activeAppPackage(), host.activeAppUserId(), preset);
    }

    private void applyActiveAppScale(String pkg, int userId, ExternalDisplayPolicy.AppScalePreset preset) {
        if (pkg == null || pkg.isEmpty()) {
            host.notice("请先打开应用后再调整独立缩放");
            return;
        }
        boolean saved = prefs.setAppScalePreset(pkg, userId, preset);
        if (pkg.equals(host.activeAppPackage()) && userId == host.activeAppUserId()) {
            updateActiveApp(host.activeAppName(), pkg, userId);
        }
        host.onAppScaleChanged(pkg, userId);
        host.notice(saved
                ? "已调整当前应用外屏缩放：" + preset.label
                : "已保留无法读取的 DPI 设置，本次调整仅在当前会话生效");
    }

    void applyAppScalePreset(String appName, String pkg, int userId, ExternalDisplayPolicy.AppScalePreset preset) {
        if (pkg == null || pkg.isEmpty()) return;
        ExternalDisplayPolicy.AppScalePreset normalized = preset == null
                ? ExternalDisplayPolicy.AppScalePreset.AUTO : preset;
        boolean saved = prefs.setAppScalePreset(pkg, userId, normalized);
        if (pkg.equals(host.activeAppPackage()) && userId == host.activeAppUserId()) {
            updateActiveApp(host.activeAppName(), pkg, userId);
        }
        host.onAppScaleChanged(pkg, userId);
        if (!saved) {
            host.notice("已保留无法读取的 DPI 设置，本次调整仅在当前会话生效");
            return;
        }
        String label = appName != null && !appName.isEmpty() ? appName : "此应用";
        if (normalized == ExternalDisplayPolicy.AppScalePreset.AUTO) {
            host.notice("已恢复 " + label + " 默认 DPI");
        } else if (normalized == ExternalDisplayPolicy.AppScalePreset.DESKTOP) {
            host.notice("已设置 " + label + " 独立 DPI：较小");
        } else if (normalized == ExternalDisplayPolicy.AppScalePreset.LARGE) {
            host.notice("已设置 " + label + " 独立 DPI：较大");
        } else {
            host.notice("已调整 " + label + " 独立缩放：" + normalized.label);
        }
    }

    void applyAppCustomDpi(String appName, String pkg, int userId, int dpi) {
        if (pkg == null || pkg.isEmpty()) return;
        int normalized = dpi >= ExternalDisplayPolicy.APP_DPI_MIN && dpi <= ExternalDisplayPolicy.APP_DPI_MAX
                ? dpi : 0;
        boolean saved = prefs.setAppCustomDpi(pkg, userId, normalized);
        if (pkg.equals(host.activeAppPackage()) && userId == host.activeAppUserId()) {
            updateActiveApp(host.activeAppName(), pkg, userId);
        }
        host.onAppScaleChanged(pkg, userId);
        String label = appName != null && !appName.isEmpty() ? appName : "此应用";
        if (!saved) {
            host.notice("已保留无法读取的 DPI 设置，本次调整仅在当前会话生效");
        } else if (normalized > 0) {
            host.notice("已设置 " + label + " 独立 DPI：" + normalized);
        } else {
            host.notice("已恢复 " + label + " 默认 DPI");
        }
    }

    private void onDisplaysChanged(List<ExternalDisplayPolicy.DisplayInfo> displays) {
        if (!host.isAlive()) return;
        if (reconnect != null) {
            // Discard a pending tap before presenting a different target.
            companionDeck.updateReconnectNotice(null, null);
            scheduleReopen();
            return;
        }
        int preferredId = connectedDisplay == null ? -1 : connectedDisplay.displayId;
        ExternalDisplayPolicy.DisplayInfo next = ExternalDisplayPolicy.choosePreferredDisplay(displays, preferredId);
        ExternalDisplayPolicy.DisplayInfo previous = connectedDisplay;
        if (connection.replaced(previous, next)) {
            promptedDisplayId = -1;
            dismissPromptBanner();
            if (isActive()) {
                beginRecovery(false);
                return;
            }
            // If another monitor replaced ours in the background, ask again on the phone.
            if (resumeOnStart && next != null) finishDisconnectedSession(false);
        }
        connectedDisplay = next;
        if (next != null && previous == null && resumed) detectGestureConflict();
        if (next == null) {
            conflictGeneration++;
            if (trackpadDialog != null && trackpadDialog.isShowing()) trackpadDialog.dismiss();
            dismissPromptBanner();
            if (settingsDialog != null && settingsDialog.isShowing()) settingsDialog.dismiss();
            promptedDisplayId = -1;
            if (resumeOnStart || phoneModeBeforeExternal != null) {
                finishDisconnectedSession(host.isForeground());
            }
            return;
        }
        if (isActive()) {
            boolean changedMetrics = next.signalWidth != lastSignalWidth
                    || next.signalHeight != lastSignalHeight
                    || next.nativeDensityDpi != lastNativeDensityDpi;
            boolean changedRate = Math.abs(next.refreshRate - lastRefreshRate) >= 0.01f;
            if (changedMetrics) {
                applyMetrics(next);
            } else if (companionDeck != null) {
                companionDeck.updateDisplayInfo(stageDisplayInfo(next, stageWidth, stageHeight),
                        prefs.touchpadSensitivity(), prefs.naturalScroll());
            }
            if (output != null) output.onDisplayChanged(next);
            if (!changedMetrics && changedRate) {
                // A rate-only change needs no app relayout, input cancel or surface resize.
                lastRefreshRate = next.refreshRate;
                host.syncRefreshRate();
            }
            if (settingsDialog != null && settingsDialog.isShowing() && (changedMetrics || changedRate)) {
                refreshOpenSettingsPanel();
            }
            return;
        }
        if (settingsDialog != null && settingsDialog.isShowing()) {
            if (previous == null || previous.displayId != next.displayId) {
                refreshOpenSettingsPanel();
            } else if (previous.width != next.width || previous.height != next.height
                    || previous.signalWidth != next.signalWidth || previous.signalHeight != next.signalHeight) {
                syncPanelScaleLabels();
            }
        }
        if (host.isForeground() && prefs.promptOnConnect() && promptedDisplayId != next.displayId) {
            promptedDisplayId = next.displayId;
            showConnectPrompt(next);
        }
    }

    private void beginRecovery(boolean manual) {
        if (reconnect != null || monitor == null || !host.isAlive() || !isActive() || connectedDisplay == null) return;
        long now = SystemClock.uptimeMillis();
        reconnect = new ExternalReconnect(connectedDisplay, now);
        syncMouseOutput();
        cancelScreenshot();
        conflictGeneration++;
        if (trackpadDialog != null && trackpadDialog.isShowing()) trackpadDialog.dismiss();
        if (settingsDialog != null && settingsDialog.isShowing()) settingsDialog.dismiss();
        if (output != null) output.close();
        output = null;
        dismissPicker();
        host.cancelStageTouches();
        companionDeck.setReconnecting(true);
        if (inputRelay != null) inputRelay.cancelPendingEnter();
        host.suspendExternalInput();
        syncDragPriority();
        Log.i("WorkbenchExternal", manual ? "Refreshing external picture" : "Waiting for display to return");
        main.postDelayed(giveUp, ExternalReconnect.GRACE_MS);
        if (manual) {
            reopens.reset();
            tryReopen(null);
            if (reconnect == null && isActive()) host.notice("已请求刷新外屏，若仍无信号请检查连接");
        } else {
            scheduleReopen();
        }
    }

    private void scheduleReopen() {
        if (!main.hasCallbacks(reopen)) main.postDelayed(reopen, ExternalReconnect.SETTLE_MS);
    }

    private void tryReopen(ExternalDisplayPolicy.DisplayInfo confirmed) {
        if (reconnect == null || monitor == null || !resumed || !host.isForeground()) return;
        // A Presentation can stop without an accompanying DisplayManager notification.
        monitor.refresh();
        long now = SystemClock.uptimeMillis();
        ExternalDisplayPolicy.DisplayInfo target = reconnect.target(monitor.displays(), now, confirmed);
        if (target == null) {
            showRecoveryOptions(now);
            return;
        }
        Display display = monitor.findDisplay(target.displayId);
        if (display == null) {
            showRecoveryOptions(now);
            return;
        }
        if (confirmed != null) reopens.reset();
        boolean refresh = target.displayId == connectedDisplay.displayId && presentation.refreshSystemOutput();
        if (!refresh) {
            long delay = reopens.delayMillis(now);
            if (delay < 0) {
                showRecoveryOptions(now);
                return;
            }
            if (delay > 0) {
                // A second stop may be the last notification. Wake once at the end of cooldown.
                main.removeCallbacks(reopen);
                main.postDelayed(reopen, delay);
                return;
            }
            reopens.record(now);
        }
        connectedDisplay = target;
        promptedDisplayId = target.displayId;
        clearRecovery();
        // Keep this session's workspace, privacy curtain, canvas and pad preferences. Avoid
        // repeating a potentially unstable mode request, without overwriting the saved choice.
        if (refresh) {
            output = new ExternalOutputController(activity, host, prefs, presentation, monitor, target, worker, this::onSceneResized);
            applyMetrics(target);
            onSceneResized();
        } else {
            presentation.closeExplicitly();
            if (!openPresentation(display, target)) return;
            companionDeck.updateDisplayInfo(stageDisplayInfo(target, stageWidth, stageHeight),
                    prefs.touchpadSensitivity(), prefs.naturalScroll());
            finishOpening(target, false);
        }
        companionDeck.setReconnecting(false);
        syncMouseOutput();
        syncDragPriority();
        Log.i("WorkbenchExternal", refresh ? "External window refreshed" : "External window reopened");
    }

    private void clearRecovery() {
        main.removeCallbacks(reopen);
        main.removeCallbacks(giveUp);
        reconnect = null;
    }

    private void onRecoveryTimeout() {
        if (reconnect == null || monitor == null) return;
        monitor.refresh();
        showRecoveryOptions(SystemClock.uptimeMillis());
    }

    private void showRecoveryOptions(long now) {
        List<ExternalDisplayPolicy.DisplayInfo> screens = monitor.displays();
        if (screens.isEmpty()) {
            if (reconnect.expired(now)) {
                exitExtendedMode(true, true);
                if (host.isForeground()) host.notice("外屏连接未恢复，已切回手机");
            } else {
                companionDeck.updateReconnectNotice(null, null);
            }
            return;
        }
        // Returning to local controls may itself cause system mirroring. Keep the neutral
        // phone surface until the user chooses what to show on a different connection.
        if (screens.size() != 1) {
            companionDeck.updateReconnectNotice("检测到多个外屏，请只连接要使用的一台", null);
            return;
        }
        ExternalDisplayPolicy.DisplayInfo candidate = screens.get(0);
        ExternalReconnect session = reconnect;
        String label = candidate.name.trim().isEmpty() ? "当前外屏" : "「" + candidate.name + "」";
        companionDeck.updateReconnectNotice("继续在" + label + "显示工作台？", () -> {
            if (session == reconnect) tryReopen(candidate);
        });
    }

    private void showConnectPrompt(ExternalDisplayPolicy.DisplayInfo info) {
        dismissPromptBanner();
        if (localRoot == null || isActive()) return;
        int ticket = connection.generation();
        LinearLayout banner = new LinearLayout(activity);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setPadding(WorkbenchUi.dp(activity, 14), WorkbenchUi.dp(activity, 10),
                WorkbenchUi.dp(activity, 10), WorkbenchUi.dp(activity, 10));
        banner.setBackground(WorkbenchUi.glass(activity, 20));
        banner.setElevation(WorkbenchUi.dp(activity, 28));
        banner.setTranslationZ(WorkbenchUi.dp(activity, 90));

        LinearLayout textCol = WorkbenchUi.column(activity);
        TextView title = WorkbenchUi.text(activity, "检测到外接显示器", 13, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        TextView detail = WorkbenchUi.text(activity, info.summary(), 11, WorkbenchUi.MUTED);
        textCol.addView(title);
        textCol.addView(detail);
        banner.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1));

        TextView extendBtn = WorkbenchUi.text(activity, "扩展大屏", 12, WorkbenchUi.ON_ACCENT);
        extendBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        extendBtn.setPadding(WorkbenchUi.dp(activity, 12), WorkbenchUi.dp(activity, 7),
                WorkbenchUi.dp(activity, 12), WorkbenchUi.dp(activity, 7));
        extendBtn.setBackground(WorkbenchUi.touchBorder(activity, WorkbenchUi.ACCENT, 0x66ffffff, 16));
        extendBtn.setOnClickListener(v -> {
            dismissPromptBanner();
            if (connection.resolve(ticket, connectedDisplay) != null) {
                enterExtendedMode(connectedDisplay, true);
            }
        });
        LinearLayout.LayoutParams extendLp = new LinearLayout.LayoutParams(-2, -2);
        extendLp.leftMargin = WorkbenchUi.dp(activity, 10);
        banner.addView(extendBtn, extendLp);

        TextView mirrorBtn = WorkbenchUi.text(activity, "保持镜像", 12, WorkbenchUi.INK);
        mirrorBtn.setPadding(WorkbenchUi.dp(activity, 10), WorkbenchUi.dp(activity, 7),
                WorkbenchUi.dp(activity, 10), WorkbenchUi.dp(activity, 7));
        mirrorBtn.setBackground(WorkbenchUi.touchBorder(activity, WorkbenchUi.TILE, WorkbenchUi.LINE, 16));
        mirrorBtn.setOnClickListener(v -> {
            dismissPromptBanner();
            mode = ExternalDisplayPolicy.Mode.MIRROR;
            prefs.setPreferredMode(ExternalDisplayPolicy.Mode.MIRROR);
        });
        LinearLayout.LayoutParams mirrorLp = new LinearLayout.LayoutParams(-2, -2);
        mirrorLp.leftMargin = WorkbenchUi.dp(activity, 6);
        banner.addView(mirrorBtn, mirrorLp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.min(WorkbenchUi.dp(activity, 420),
                        Math.max(WorkbenchUi.dp(activity, 280), localRoot.getWidth() - WorkbenchUi.dp(activity, 32))),
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        WindowInsets rootInsets = localRoot.getRootWindowInsets();
        int topSafe = rootInsets == null ? WorkbenchUi.dp(activity, 36)
                : WindowCompat.systemBarsAndCutoutInsetsIgnoringVisibility(rootInsets).top;
        lp.topMargin = topSafe + WorkbenchUi.dp(activity, 12);
        promptBanner = banner;
        localRoot.addView(banner, lp);
        main.postDelayed(() -> { if (promptBanner == banner) dismissPromptBanner(); }, 12000L);
    }

    private void dismissPromptBanner() {
        if (promptBanner != null && localRoot != null) {
            localRoot.removeView(promptBanner);
        }
        promptBanner = null;
    }

    void enterExtendedMode(ExternalDisplayPolicy.DisplayInfo info, boolean notify) {
        if (!host.isAlive() || info == null || monitor == null || reconnect != null || connectedDisplay != info) return;
        dismissPromptBanner();
        host.cancelStageTouches();
        int ticket = connection.generation();
        host.beforeLocalSceneDetach(() -> attachExtendedMode(ticket, notify));
    }

    private void attachExtendedMode(int ticket, boolean notify) {
        // A frame handoff may outlive the monitor that was offered. Never redirect
        // the user's choice to a newly connected output while the stage is moving.
        ExternalDisplayPolicy.DisplayInfo info = connection.resolve(ticket, connectedDisplay);
        if (!host.isForeground() || monitor == null || reconnect != null || info == null) return;
        Display targetDisplay = monitor.findDisplay(info.displayId);
        if (targetDisplay == null) {
            host.notice("外接显示器已不可用");
            return;
        }
        if (presentation != null) exitExtendedMode(false, false);

        if (phoneModeBeforeExternal == null) {
            phoneModeBeforeExternal = host.currentWorkspaceMode();
        }
        mode = ExternalDisplayPolicy.Mode.EXTENDED;
        prefs.setPreferredMode(ExternalDisplayPolicy.Mode.EXTENDED);
        reopens.reset();
        if (!openPresentation(targetDisplay, info)) return;
        host.setImeOnPhone(usesPhoneKeyboard(), false);
        ensureInputRelay();
        touchScroll = new StageTouchScroll(main, prefs.touchScroll());
        CompanionDeckView deck = createCompanionDeck();
        deck.updateDisplayInfo(stageDisplayInfo(info, stageWidth, stageHeight),
                prefs.touchpadSensitivity(), prefs.naturalScroll());
        deck.setMouseSpeed(prefs.mouseSpeed().percent());
        deck.updateDisplayScale(prefs.displayScale(), densityDpi, prefs.customDensityDpi());
        deck.updateActiveApp(host.activeAppName(), prefs.appScalePreset(host.activeAppPackage(), host.activeAppUserId()),
                prefs.appCustomDpi(host.activeAppPackage(), host.activeAppUserId()));
        deck.updatePrivacyCurtain(privacyCurtainEnabled);
        if (screenshot != null) deck.setScreenshotBusy(true);
        companionDeck = deck;
        deck.configureTrackpad(prefs.trackpad(), gestureConflict, canPauseGestures);
        localRoot.addView(deck, new FrameLayout.LayoutParams(-1, -1));

        WorkspaceMode desiredMode = prefs.externalWorkspaceMode();
        if (desiredMode != null && desiredMode != host.currentWorkspaceMode()) {
            host.switchWorkspaceMode(desiredMode, true);
        }
        deck.updateWorkspaceMode(host.currentWorkspaceMode());
        finishOpening(info, true);
        if (notify) host.notice("已切换至外接扩展大屏");
    }

    private void finishOpening(ExternalDisplayPolicy.DisplayInfo info, boolean applyOutputChoice) {
        ExternalStagePresentation opened = presentation;
        host.syncTouchLayer();
        host.syncRefreshRate();
        onSceneResized();
        output = new ExternalOutputController(activity, host, prefs, opened, monitor, info, worker, this::onSceneResized);
        if (applyOutputChoice) output.start();
    }

    private boolean openPresentation(Display targetDisplay, ExternalDisplayPolicy.DisplayInfo info) {
        windowWidth = info.width;
        windowHeight = info.height;
        lastSignalWidth = info.signalWidth;
        lastSignalHeight = info.signalHeight;
        lastNativeDensityDpi = info.nativeDensityDpi;
        lastRefreshRate = info.refreshRate;
        ExternalDisplayPolicy.ViewportSpec viewport = ExternalDisplayPolicy.computeViewport(
                info.width, info.height, info.signalWidth, info.signalHeight, prefs.aspectMode());
        stageWidth = viewport.stageWidth;
        stageHeight = viewport.stageHeight;
        densityDpi = ExternalDisplayPolicy.effectiveDensityDpi(
                stageWidth, stageHeight, info.nativeDensityDpi, prefs.displayScale(), prefs.customDensityDpi());
        float extDensity = densityDpi / 160f;

        backdropHost.setExternalDisplay(true);

        ExternalStagePresentation extPres = null;
        try {
            extPres = new ExternalStagePresentation(activity, targetDisplay, extDensity, 0, 0f,
                    new ExternalStagePresentation.HostCallbacks() {
                        @Override public boolean dispatchExternalTouch(MotionEvent event) {
                            return host.dispatchExternalTouch(event);
                        }

                        @Override public boolean dispatchExternalGenericMotion(MotionEvent event) {
                            return host.dispatchExternalGenericMotion(event);
                        }

                        @Override public boolean dispatchExternalKey(KeyEvent event) {
                            return host.dispatchExternalKey(event);
                        }

                        @Override public void onPresentationSizeChanged(ExternalStagePresentation source, int width, int height) {
                            if (presentation != source || reconnect != null || !host.isAlive()) return;
                            if (width != windowWidth || height != windowHeight) {
                                cancelScreenshot();
                                windowWidth = width;
                                windowHeight = height;
                                if (connectedDisplay != null) {
                                    applyMetrics(connectedDisplay);
                                }
                            }
                        }

                        @Override public void onNativePress(boolean mouse) {
                            if (mouse) nativeMouse = true;
                            cancelInput();
                        }
                        @Override public void onNativeScroll() {
                            if (companionDeck != null) companionDeck.stopScroll();
                        }

                        @Override public void onPresentationClosed(ExternalStagePresentation closed) {
                            main.post(() -> {
                                if (presentation == closed) beginRecovery(false);
                            });
                        }
                    });
            extPres.applyViewport(viewport);
            extPres.setPrivacyCurtain(privacyCurtainEnabled);
            extPres.attachStageView(backdropHost);
            extPres.show();
            presentation = extPres;
            return true;
        } catch (RuntimeException failure) {
            Log.w("WorkbenchExternal", "Failed to open external presentation", failure);
            if (extPres != null) extPres.closeExplicitly();
            exitExtendedMode(true, true);
            host.notice("无法打开外屏画面，已切回手机");
            return false;
        }
    }

    private void applyMetrics(ExternalDisplayPolicy.DisplayInfo info) {
        if (!isActive() || info == null) return;
        // Only the Presentation's layout callback knows the usable bounds. DisplayManager
        // may announce a new signal before that layout (or a different logical resolution).
        lastSignalWidth = info.signalWidth;
        lastSignalHeight = info.signalHeight;
        lastNativeDensityDpi = info.nativeDensityDpi;
        lastRefreshRate = info.refreshRate;
        ExternalDisplayPolicy.ViewportSpec viewport = ExternalDisplayPolicy.computeViewport(
                windowWidth, windowHeight, info.signalWidth, info.signalHeight, prefs.aspectMode());
        int nextDensity = ExternalDisplayPolicy.effectiveDensityDpi(
                viewport.stageWidth, viewport.stageHeight, info.nativeDensityDpi, prefs.displayScale(), prefs.customDensityDpi());
        boolean sizeChanged = stageWidth != viewport.stageWidth || stageHeight != viewport.stageHeight;
        boolean densityChanged = nextDensity != densityDpi;
        boolean geometryChanged = sizeChanged || densityChanged;
        if (geometryChanged) {
            cancelScreenshot();
            cancelInput();
        }
        stageWidth = viewport.stageWidth;
        stageHeight = viewport.stageHeight;
        // The picker's themed context is pinned to the density at which its views were built.
        if (densityChanged) dismissPicker();
        densityDpi = nextDensity;
        if (settingsDialog != null && settingsDialog.isShowing()) {
            syncPanelScaleLabels();
        }
        if (presentation != null) {
            presentation.applyViewport(viewport);
            presentation.updateCursorScale(densityDpi / 160f);
        }
        if (companionDeck != null) {
            companionDeck.updateDisplayInfo(stageDisplayInfo(info, stageWidth, stageHeight),
                    prefs.touchpadSensitivity(), prefs.naturalScroll());
            companionDeck.updateDisplayScale(prefs.displayScale(), densityDpi, prefs.customDensityDpi());
        }
        host.onExternalDpiStateChanged();
        host.syncRefreshRate();
        if (geometryChanged) onSceneResized();
    }

    void exitExtendedMode(boolean persistMirror, boolean relayoutNow) {
        cancelScreenshot();
        main.removeCallbacks(commitMetrics);
        metricsQueued = false;
        if (reconnect != null) {
            clearRecovery();
            connectedDisplay = monitor == null ? null
                    : ExternalDisplayPolicy.choosePreferredDisplay(monitor.displays(), connectedDisplay.displayId);
            promptedDisplayId = -1;
        }
        if (touchScroll != null) {
            touchScroll.end();
            touchScroll = null;
        }
        if (output != null) output.close();
        output = null;
        if (persistMirror) {
            mode = ExternalDisplayPolicy.Mode.MIRROR;
            privacyCurtainEnabled = false;
            resumeOnStart = false;
            prefs.setPreferredMode(ExternalDisplayPolicy.Mode.MIRROR);
        }
        applyLocalImeEditing(false);
        applyBlackoutBrightness(false);
        if (companionDeck != null) {
            CompanionDeckView deck = companionDeck;
            companionDeck = null;
            syncDragPriority();
            deck.releaseSession();
            if (localRoot != null) localRoot.removeView(deck);
        }
        ExternalStagePresentation pres = presentation;
        presentation = null;
        nativeMouse = false;
        mouseGeneration++;
        if (pres != null) host.setImeOnPhone(false, false);
        stageWidth = stageHeight = densityDpi = windowWidth = windowHeight = 0;
        if (pres != null) {
            pres.closeExplicitly();
        }
        // The stage is detached here, so its modal can be removed before phone layout.
        dismissPicker();
        backdropHost.setExternalDisplay(false);
        mountBackdropLocally();

        WorkspaceMode restoreMode = persistMirror ? phoneModeBeforeExternal : null;
        if (persistMirror) phoneModeBeforeExternal = null;
        if (restoreMode != null && host.isAlive() && restoreMode != host.currentWorkspaceMode()) {
            host.switchWorkspaceMode(restoreMode, relayoutNow);
        }

        host.syncTouchLayer();
        host.syncRefreshRate();
        if (relayoutNow && host.isAlive()) postLocalMetrics();
    }

    private void mountBackdropLocally() {
        if (backdropHost == null || localRoot == null) return;
        if (backdropHost.getParent() instanceof ViewGroup) {
            ((ViewGroup) backdropHost.getParent()).removeView(backdropHost);
        }
        localRoot.addView(backdropHost, 0, new FrameLayout.LayoutParams(-1, -1));
    }

    private static ExternalDisplayPolicy.DisplayInfo stageDisplayInfo(
            ExternalDisplayPolicy.DisplayInfo info, int stageW, int stageH) {
        return info.withWindowSize(stageW, stageH);
    }

    private void ensureInputRelay() {
        if (inputRelay != null) return;
        inputRelay = new ExternalInputRelay(activity, new ExternalInputRelay.KeySender() {
            @Override public void focusTarget() { host.focusCurrent(); }
            @Override public int currentTargetDisplayId() { return host.activeTargetDisplayId(); }
            @Override public boolean sendKeyEvent(int targetDisplayId, KeyEvent event) {
                return host.forwardKeyEventToDisplay(targetDisplayId, event);
            }
        });
    }

    private CompanionDeckView createCompanionDeck() {
        return new CompanionDeckView(activity, new CompanionDeckView.Actions() {
            @Override public void onCursorMove(float x, float y, boolean dragging) {
                if (presentation != null) presentation.updateCursor(x, y, dragging);
            }
            @Override public void onPrimaryClick(float x, float y) {
                if (presentation != null) presentation.dispatchSyntheticClick(x, y);
            }
            @Override public void onPrimaryDragStart(float x, float y, boolean mouse, int deviceId) {
                if (presentation != null) presentation.dispatchSyntheticDragStart(x, y, mouse, deviceId);
            }
            @Override public void onPrimaryDragMove(float x, float y) {
                if (presentation != null) presentation.dispatchSyntheticDragMove(x, y);
            }
            @Override public void onPrimaryDragEnd(float x, float y, boolean cancel) {
                if (presentation != null) presentation.dispatchSyntheticDragEnd(x, y, cancel);
            }
            @Override public void onSecondaryClick(float x, float y) {
                if (presentation != null) presentation.dispatchSyntheticSecondaryClick(x, y);
            }
            @Override public void onScroll(float x, float y, float hScroll, float vScroll) {
                if (presentation != null && touchScroll != null && !privacyCurtainEnabled && host.isForeground()) {
                    touchScroll.dispatch(presentation, x, y, hScroll, vScroll);
                }
            }
            @Override public void onScrollEnd() {
                if (touchScroll == null) return;
                int display = touchScroll.end();
                // A synthetic DOWN may implicitly focus a background PC window. Keep the
                // original keyboard and Back target, just like scrolling with a real wheel.
                if (display > 0 && isActive() && host.isForeground() && display != host.activeTargetDisplayId()) {
                    host.focusCurrent();
                }
            }
            @Override public void onPureChanged(boolean pure) {
                saveTrackpad(prefs.trackpad().with(TrackpadConfig.Option.PURE, pure));
            }
            @Override public void onTutorialSeen() {
                saveTrackpad(prefs.trackpad().with(TrackpadConfig.Option.TUTORIAL_SEEN, true));
            }
            @Override public void onDragInterrupted() {
                if (host.isForeground() && isActive()) {
                    host.notice(canPauseGestures && !prefs.trackpad().dragPriority
                            ? "三指操作被中断，可在「触控板手势」中开启「三指拖移优先」"
                            : "三指操作被中断，可检查系统三指快捷手势，或用单指双击后拖移");
                }
            }
            @Override public void onMouseWheel(float x, float y, float horizontal, float vertical) {
                if (isActive() && !privacyCurtainEnabled && host.isForeground()) {
                    // The touchpad API negates horizontal gesture travel into wheel axes.
                    presentation.dispatchSyntheticScroll(x, y, -horizontal, vertical);
                }
            }
            @Override public void onDesktopMouse(MotionEvent event, float x, float y) {
                if (isActive() && !privacyCurtainEnabled && reconnect == null && host.isForeground()) {
                    presentation.dispatchCompanionMouse(event, x, y);
                }
            }
            @Override public void onFingerDown() { host.endMouseHover(); }
            @Override public void onCancelSyntheticInput() {
                host.endMouseHover();
                if (presentation != null) presentation.cancelSyntheticInput();
            }
            @Override public void onTouchpadVisibilityChanged() {
                syncDragPriority();
                if (companionDeck != null && isActive()) host.syncTouchLayer();
            }
            @Override public void onTrackpadSettings() {
                showTrackpad(true, () -> showPanel(true));
            }
            @Override public void onPinch(float x, float y, float scale, int phase) {
                if (presentation != null) presentation.dispatchSyntheticPinch(x, y, scale, phase);
            }
            @Override public void onSmartZoom(float x, float y) {
                if (presentation != null) presentation.dispatchSmartZoom(x, y);
            }
            @Override public void onShortcutSwipe(SwipeDirection direction) {
                if (!isActive() || privacyCurtainEnabled || !host.isForeground() || host.modalOpen()) return;
                switch (prefs.trackpad().action(direction)) {
                    case NEXT: host.onCycleWindow(false); break;
                    case PREVIOUS: host.onCycleWindow(true); break;
                    case FULLSCREEN: host.onToggleFullscreen(); break;
                    case MENU: host.onOpenMenu(); break;
                    case BACK: host.onBackApp(); break;
                    case PICK: host.onPickApp(); break;
                    case SHELF: host.onShelf(); break;
                    case NONE: break;
                }
            }
            @Override public boolean onRelayText(String text, boolean appendEnter) {
                AppPanel picker = host.externalAppPicker();
                if (picker != null) {
                    if (picker.inputSearchText(text)) return true;
                    host.notice("请回到应用列表搜索，输入内容已保留");
                    return false;
                }
                if (host.activeTargetDisplayId() <= 0) {
                    host.notice("请先选择输入窗口，输入内容已保留");
                    return false;
                }
                // The relay hands focus to the app. Don't leave the phone editor looking active.
                if (companionDeck != null) companionDeck.clearLocalImeFocus();
                ensureInputRelay();
                inputRelay.relayText(text, appendEnter);
                return true;
            }
            @Override public void onVirtualKey(int keyCode, int metaState) {
                AppPanel picker = host.externalAppPicker();
                if (picker != null) {
                    long now = android.os.SystemClock.uptimeMillis();
                    KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState);
                    picker.dispatchKeyEvent(down);
                    picker.dispatchKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP));
                    return;
                }
                ensureInputRelay();
                inputRelay.sendVirtualKey(keyCode, metaState);
            }
            @Override public void onBackApp() {
                if (privacyCurtainEnabled) return;
                cancelInput();
                AppPanel picker = host.externalAppPicker();
                if (picker != null) picker.onBackPressed();
                else host.onBackApp();
            }
            @Override public void onCycleWindow(boolean reverse) {
                if (privacyCurtainEnabled || host.modalOpen()) return;
                cancelInput();
                host.onCycleWindow(reverse);
            }
            @Override public void onToggleFullscreen() {
                if (privacyCurtainEnabled || host.modalOpen()) return;
                cancelInput();
                host.onToggleFullscreen();
            }
            @Override public void onScreenshot() { takeScreenshot(); }
            @Override public void onSelectWorkspaceMode(WorkspaceMode targetMode) {
                dismissPicker();
                host.switchWorkspaceMode(targetMode, false);
                if (companionDeck != null) companionDeck.updateWorkspaceMode(host.currentWorkspaceMode());
            }
            @Override public void onOpenMenu() {
                if (privacyCurtainEnabled || host.modalOpen()) return;
                cancelInput();
                host.onOpenMenu();
            }
            @Override public void onPickApp() { host.onPickApp(); }
            @Override public void onOpenCombinations() { host.onOpenCombinations(); }
            @Override public void onOpenAppearance() { host.onOpenAppearance(); }
            @Override public void onOpenExternalSettings() {
                if (!host.modalOpen()) showPanel(true);
                else host.notice("请先关闭大屏上的面板");
            }
            @Override public void onChangeScale(ExternalDisplayPolicy.DisplayScale scale) {
                prefs.setDisplayScale(scale);
                if (connectedDisplay != null) {
                    applyMetrics(connectedDisplay);
                    host.notice("外屏缩放：" + scale.label + "（" + densityDpi + " DPI）");
                }
            }
            @Override public void onChangeActiveAppScale(ExternalDisplayPolicy.AppScalePreset preset) {
                applyActiveAppScale(preset);
            }
            @Override public void onTogglePrivacyCurtain() { togglePrivacyCurtain(); }
            @Override public void onSwitchToMirror() {
                exitExtendedMode(true, true);
                host.notice("已切回本机直控 / 镜像模式");
            }
            @Override public void onFocusPhoneSearch() {
                if (host.isForeground() && host.externalAppPicker() != null) host.focusCurrent();
            }
            @Override public void onLocalImeEditingChanged(boolean editing) { applyLocalImeEditing(editing); }
            @Override public void onBlackoutChanged(boolean blackout) { applyBlackoutBrightness(blackout); }
        });
    }

    private void applyLocalImeEditing(boolean editing) {
        if (editing) host.onLocalImeFocused();
        if (activity.getWindow() == null) return;
        if (editing) activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        else activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    private void applyBlackoutBrightness(boolean blackout) {
        if (activity.getWindow() == null) return;
        WindowManager.LayoutParams attrs = activity.getWindow().getAttributes();
        if (blackout) {
            savedWindowBrightness = attrs.screenBrightness;
            attrs.screenBrightness = 0.01f;
        } else {
            attrs.screenBrightness = savedWindowBrightness;
        }
        activity.getWindow().setAttributes(attrs);
    }
}
