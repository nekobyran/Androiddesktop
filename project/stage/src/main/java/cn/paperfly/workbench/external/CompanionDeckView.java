package cn.paperfly.workbench.external;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import cn.paperfly.workbench.model.TrackpadConfig;
import cn.paperfly.workbench.model.TrackpadConfig.SwipeDirection;
import cn.paperfly.workbench.R;
import cn.paperfly.workbench.WorkspaceModeSpec;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.EnumMap;
import java.util.Map;

/**
 * Local-screen Companion Input Deck displayed while the Workbench stage runs full-bleed on an
 * external monitor. Provides:
 * 1) Precision touchpad with multi-finger gestures & mouse buttons
 * 2) Local IME text relay (supporting Chinese/voice/emoji) + virtual full keyboard
 * 3) Quick control / macro deck
 * 4) Full-surface and OLED power-save touchpads, sharing one input engine
 */
public final class CompanionDeckView extends FrameLayout {
    public interface Actions {
        void onCursorMove(float x, float y, boolean dragging);
        void onPrimaryClick(float x, float y);
        void onPrimaryDragStart(float x, float y, boolean mouse, int deviceId);
        void onPrimaryDragMove(float x, float y);
        void onPrimaryDragEnd(float x, float y, boolean cancel);
        void onSecondaryClick(float x, float y);
        void onScroll(float x, float y, float hScroll, float vScroll);
        void onScrollEnd();
        void onPureChanged(boolean pure);
        void onTutorialSeen();
        void onCancelSyntheticInput();
        void onMouseWheel(float x, float y, float horizontal, float vertical);
        void onDesktopMouse(MotionEvent event, float x, float y);
        void onDragInterrupted();
        void onTrackpadSettings();
        void onTouchpadVisibilityChanged();
        void onFingerDown();
        void onPinch(float x, float y, float scale, int phase);
        void onSmartZoom(float x, float y);
        void onShortcutSwipe(SwipeDirection direction);
        boolean onRelayText(String text, boolean appendEnter);
        void onVirtualKey(int keyCode, int metaState);
        void onBackApp();
        void onCycleWindow(boolean reverse);
        void onToggleFullscreen();
        void onScreenshot();
        void onSelectWorkspaceMode(WorkspaceMode mode);
        void onOpenMenu();
        void onPickApp();
        void onOpenCombinations();
        void onOpenAppearance();
        void onOpenExternalSettings();
        void onChangeScale(ExternalDisplayPolicy.DisplayScale scale);
        void onChangeActiveAppScale(ExternalDisplayPolicy.AppScalePreset preset);
        void onTogglePrivacyCurtain();
        void onSwitchToMirror();
        void onLocalImeEditingChanged(boolean editing);
        void onFocusPhoneSearch();
        void onBlackoutChanged(boolean blackout);
    }

    private static final int BG_PAGE = 0xFF0E1014;
    private static final int BG_SURFACE = 0xFF181C23;
    private static final int BG_TILE = 0xFF20252F;
    private static final int BG_PAD = 0xFF14181F;
    private static final int STROKE_SUBTLE = 0x26FFFFFF;
    private static final int ACCENT = 0xFFE7EEFB;
    private static final int ON_ACCENT = 0xFF141820;
    private static final int INK = 0xFFF2F5FA;
    private static final int MUTED = 0xA8C8D0DC;

    private final Actions actions;
    private final TrackpadEngine trackpad;
    private final LinearLayout mainColumn;
    private final TextView displayBadge;
    private final TextView activeAppLabel;
    private final TextView screenshotButton;
    private TextView pureScreenshot;
    private final Map<ExternalDisplayPolicy.DeckTab, TextView> tabButtons = new EnumMap<>(ExternalDisplayPolicy.DeckTab.class);
    private final Map<WorkspaceMode, TextView> modeButtons = new EnumMap<>(WorkspaceMode.class);
    private final Map<ExternalDisplayPolicy.DisplayScale, TextView> scaleButtons =
            new EnumMap<>(ExternalDisplayPolicy.DisplayScale.class);
    private final Map<ExternalDisplayPolicy.AppScalePreset, TextView> appScaleButtons =
            new EnumMap<>(ExternalDisplayPolicy.AppScalePreset.class);
    private final FrameLayout contentHost;

    private final LinearLayout touchpadTab;
    private final LinearLayout keyboardTab;
    private final ScrollView shortcutsTab;
    private final FrameLayout blackoutOverlay;
    private final FrameLayout pureOverlay;
    private final LinearLayout pureToolbar;
    private TextView pureHold, toolsToggle, padToggle;
    private LinearLayout tools;
    private boolean landscape, consoleOpen;
    private LinearLayout reconnectNotice;
    private TextView reconnectTitle, reconnectConfirm, reconnectHint;
    private TrackpadGuide guide;
    private TrackpadConfig config;
    private boolean pure;
    private boolean gestureConflict, canPauseGestures, interruptionReported;
    private boolean frameRequested;
    private long wakeTime = Long.MAX_VALUE;
    private final ColorDrawable shade = new ColorDrawable(0xB3000000);
    private final Runnable dim = this::dimIfIdle;

    private void dimIfIdle() { if (!trackpad.isDragging()) setForeground(shade); }
    private final Runnable frame = this::advanceFrame;
    private final Runnable wake = this::advanceDeadline;

    private TextView privacyButton;
    private TextView appScaleHeading;
    private TextView dragLockButton;
    private TextView touchpadHint;
    private EditText relayInput;
    private PickerSearchInput pickerSearch;
    private boolean pendingDraft;
    private boolean ctrlLocked, altLocked, shiftLocked;
    private TextView ctrlKeyView, altKeyView, shiftKeyView;
    private ExternalDisplayPolicy.DeckTab activeTab = ExternalDisplayPolicy.DeckTab.TOUCHPAD;
    private WorkspaceMode activeWorkspaceMode = WorkspaceMode.PC_DESKTOP;
    private ExternalDisplayPolicy.DisplayScale activeDisplayScale = ExternalDisplayPolicy.DisplayScale.STANDARD;
    private int activeEffectiveDpi;
    private int activeCustomDpi;
    private TextView scaleHeading;
    private boolean fullHdScale;
    private ExternalDisplayPolicy.AppScalePreset activeAppScale = ExternalDisplayPolicy.AppScalePreset.AUTO;
    private int activeAppCustomDpi;
    private boolean privacyCurtainActive;
    private boolean blackoutActive;

    public CompanionDeckView(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        setBackgroundColor(BG_PAGE);
        setClickable(true);
        // All fingers belong to the first touch target, even over the floating toolbar.
        setMotionEventSplittingEnabled(false);
        setFocusableInTouchMode(true);

        float density = context.getResources().getDisplayMetrics().density;
        int slop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.trackpad = new TrackpadEngine(slop, density, new TrackpadEngine.Listener() {
            @Override public void onCursorMoved(float x, float y, boolean dragging) {
                actions.onCursorMove(x, y, dragging);
            }
            @Override public void onPrimaryClick(float x, float y) { actions.onPrimaryClick(x, y); }
            @Override public void onPrimaryDragStart(float x, float y) {
                updateDragLockVisual();
                dragFeedback(true);
                // The explicit hold button remains a touchscreen long press for drag-and-drop.
                actions.onPrimaryDragStart(x, y, !trackpad.isDragLocked(), 0);
            }
            @Override public void onPrimaryDragMove(float x, float y) { actions.onPrimaryDragMove(x, y); }
            @Override public void onPrimaryDragEnd(float x, float y, boolean cancel) {
                updateDragLockVisual();
                if (!cancel) dragFeedback(false);
                actions.onPrimaryDragEnd(x, y, cancel);
            }
            @Override public void onSecondaryClick(float x, float y) { actions.onSecondaryClick(x, y); }
            @Override public void onScroll(float x, float y, float hScroll, float vScroll) {
                actions.onScroll(x, y, hScroll, vScroll);
            }
            @Override public void onScrollEnd() { actions.onScrollEnd(); }
            @Override public void onPinch(float x, float y, float scale, int phase) {
                actions.onPinch(x, y, scale, phase);
            }
            @Override public void onSmartZoom(float x, float y) { actions.onSmartZoom(x, y); }
            @Override public void onRequestFrame() {
                if (frameRequested || !isAttachedToWindow()) return;
                frameRequested = true;
                postOnAnimation(frame);
            }
            @Override public void onRequestWakeup(long uptimeMs) {
                if (uptimeMs >= wakeTime || !isAttachedToWindow()) return;
                if (wakeTime != Long.MAX_VALUE) removeCallbacks(wake);
                wakeTime = uptimeMs;
                postDelayed(wake, Math.max(0L, uptimeMs - SystemClock.uptimeMillis()));
            }
            @Override public void onShortcutSwipe(SwipeDirection direction) {
                actions.onShortcutSwipe(direction);
            }
        });

        mainColumn = new LinearLayout(context);
        mainColumn.setOrientation(LinearLayout.VERTICAL);
        mainColumn.setMotionEventSplittingEnabled(false);
        addView(mainColumn, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top header bar (monitor status + quick buttons)
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(14), dp(10), dp(14), dp(8));

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        displayBadge = label("外接显示器 · 已连接", 14, INK, true);
        displayBadge.setMaxLines(2);
        displayBadge.setEllipsize(TextUtils.TruncateAt.END);
        activeAppLabel = label("当前应用：工作台", 11, MUTED, false);
        activeAppLabel.setSingleLine(true);
        activeAppLabel.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(displayBadge);
        titleCol.addView(activeAppLabel);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        privacyButton = pillButton("遮屏", BG_TILE, INK, actions::onTogglePrivacyCurtain);
        topBar.addView(privacyButton, marginLeft(dp(6)));
        topBar.addView(pillButton("省电", BG_TILE, INK, () -> setBlackout(true)), marginLeft(dp(6)));
        topBar.addView(pillButton("设置", BG_TILE, INK, actions::onOpenExternalSettings), marginLeft(dp(6)));
        topBar.addView(pillButton("退回", 0x33FF8C82, 0xFFFFB2AA, actions::onSwitchToMirror), marginLeft(dp(6)));
        mainColumn.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Mode tabs (Touchpad / Keyboard / Shortcuts)
        LinearLayout tabRow = new LinearLayout(context);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(dp(14), dp(2), dp(14), dp(8));
        for (ExternalDisplayPolicy.DeckTab tab : ExternalDisplayPolicy.DeckTab.values()) {
            TextView tabView = pillButton(tab.label, BG_SURFACE, MUTED, () -> selectTab(tab));
            tabView.setGravity(Gravity.CENTER);
            tabView.setPadding(dp(4), 0, dp(4), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (tabRow.getChildCount() > 0) lp.leftMargin = dp(8);
            tabRow.addView(tabView, lp);
            tabButtons.put(tab, tabView);
        }
        // Keep the action visible on all three tabs, even when the quick ribbon is scrolled.
        screenshotButton = pillButton("外屏截图", BG_TILE, INK, actions::onScreenshot);
        screenshotButton.setPadding(dp(10), 0, dp(10), 0);
        screenshotButton.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_external_screenshot, 0, 0, 0);
        screenshotButton.setCompoundDrawablePadding(dp(5));
        screenshotButton.setTooltipText("外屏截图 · Ctrl + Alt + S");
        screenshotButton.setContentDescription("外屏截图，保存到本机相册");
        LinearLayout.LayoutParams captureLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        captureLp.leftMargin = dp(8);
        tabRow.addView(screenshotButton, captureLp);
        mainColumn.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        contentHost = new FrameLayout(context);
        mainColumn.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        touchpadTab = buildTouchpadTab(context);
        keyboardTab = buildKeyboardTab(context);
        shortcutsTab = buildShortcutsTab(context);
        contentHost.addView(touchpadTab, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(keyboardTab, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(shortcutsTab, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pureOverlay = new FrameLayout(context);
        pureOverlay.setMotionEventSplittingEnabled(false);
        pureOverlay.setBackgroundColor(0xFF0A0D12);
        pureOverlay.addView(new TouchpadSurfaceView(context, false), new LayoutParams(-1, -1));
        pureToolbar = buildPureToolbar(context);
        pureOverlay.addView(pureToolbar, new LayoutParams(-2, dp(40), Gravity.TOP | Gravity.END));
        pureOverlay.setVisibility(GONE);
        addView(pureOverlay, new LayoutParams(-1, -1));

        blackoutOverlay = buildBlackoutOverlay(context);
        blackoutOverlay.setVisibility(GONE);
        addView(blackoutOverlay, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setOnApplyWindowInsetsListener((v, insets) -> {
            applyInsets(insets);
            return insets;
        });

        landscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        selectTab(ExternalDisplayPolicy.DeckTab.TOUCHPAD);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        // Switch before measuring children: a newly visible toggle has no previous width.
        if (w > 0 && h > 0 && landscape != (w > h)) {
            trackpad.resetMouse();
            landscape = w > h;
            consoleOpen = false;
            cancelInput();
            updatePadLayout();
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        WindowInsets rootInsets = getRootWindowInsets();
        if (rootInsets != null) applyInsets(rootInsets);
        requestApplyInsets();
        armDim();
        actions.onTouchpadVisibilityChanged();
    }

    @Override protected void onDetachedFromWindow() {
        cancelInput();
        removeCallbacks(dim);
        super.onDetachedFromWindow();
        actions.onTouchpadVisibilityChanged();
    }

    private static final int NO_MOUSE = Integer.MIN_VALUE;
    private int pressedMouse = NO_MOUSE;
    private PointerIcon hiddenPointer;
    private int mouseLeft, mouseTop, mouseRight, mouseBottom;

    private boolean localMouse(MotionEvent event) {
        return isAttachedToWindow() && ExternalPointerTarget.isMouse(event);
    }

    @Override public PointerIcon onResolvePointerIcon(MotionEvent event, int pointerIndex) {
        PointerIcon icon = forwardedMouseIcon(event);
        return icon != null ? icon : super.onResolvePointerIcon(event, pointerIndex);
    }

    public PointerIcon forwardedMouseIcon(MotionEvent event) {
        if (!localMouse(event)) return null;
        if (hiddenPointer == null) hiddenPointer = PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_NULL);
        return hiddenPointer;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (!localMouse(event)) return super.dispatchGenericMotionEvent(event);
        if (privacyCurtainActive || reconnectNotice != null) return true;
        int action = event.getActionMasked();
        boolean desktop = activeWorkspaceMode == WorkspaceMode.PC_DESKTOP;
        if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            if (desktop && pressedMouse == event.getDeviceId()) {
                actions.onDesktopMouse(event, trackpad.cursorX(), trackpad.cursorY());
            }
        } else if (desktop && action == MotionEvent.ACTION_HOVER_EXIT && pressedMouse == NO_MOUSE) {
            actions.onDesktopMouse(event, trackpad.cursorX(), trackpad.cursorY());
        } else if (pressedMouse == NO_MOUSE && (action == MotionEvent.ACTION_HOVER_MOVE
                || action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_SCROLL)) {
            if (positionMouse(event)) {
                stopScroll();
                float x = trackpad.cursorX(), y = trackpad.cursorY();
                if (desktop) actions.onDesktopMouse(event, x, y);
                else if (action == MotionEvent.ACTION_SCROLL) {
                    actions.onMouseWheel(x, y, event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                            event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                } else actions.onCursorMove(x, y, false);
            }
        }
        return true;
    }

    private boolean positionMouse(MotionEvent event) {
        int width = getWidth() - mouseLeft - mouseRight, height = getHeight() - mouseTop - mouseBottom;
        if (activeWorkspaceMode != WorkspaceMode.PC_DESKTOP) {
            return trackpad.positionMouse(event.getX(), event.getY(), mouseLeft, mouseTop, width, height);
        }
        if (width < 2 || height < 2) return false;
        int device = event.getDeviceId();
        MousePointer pointer = trackpad.beginMouse(device);
        if (pointer == null) return false;
        int action = event.getActionMasked();
        float x = event.getX() - mouseLeft, y = event.getY() - mouseTop;
        if (pointer.duplicateHover(action, event.getEventTime(), x, y)) return false;
        // Process batched samples, but only publish the final cursor position.
        for (int h = 0; h < event.getHistorySize(); h++) {
            pointer.sample(device, event.getHistoricalX(h) - mouseLeft, event.getHistoricalY(h) - mouseTop,
                    event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, h),
                    event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, h), width, height, action);
        }
        pointer.sample(device, x, y,
                event.getAxisValue(MotionEvent.AXIS_RELATIVE_X), event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y),
                width, height, action);
        trackpad.finishMouse();
        return true;
    }

    private void mouseTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelInput();
            pressedMouse = event.getDeviceId();
        } else if (pressedMouse != event.getDeviceId()) return;
        if (action == MotionEvent.ACTION_CANCEL
                || (action == MotionEvent.ACTION_UP && (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0)
                || !positionMouse(event)) {
            cancelInput();
            return;
        }
        if (action == MotionEvent.ACTION_UP) pressedMouse = NO_MOUSE;
        float x = trackpad.cursorX(), y = trackpad.cursorY();
        if (activeWorkspaceMode == WorkspaceMode.PC_DESKTOP) {
            actions.onDesktopMouse(event, x, y);
        } else if (action == MotionEvent.ACTION_DOWN) {
            // Other modes use the existing drag stream and a complete secondary click on DOWN.
            if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                pressedMouse = NO_MOUSE;
                actions.onSecondaryClick(x, y);
            } else if (event.isButtonPressed(MotionEvent.BUTTON_PRIMARY) || event.getButtonState() == 0) {
                actions.onPrimaryDragStart(x, y, true, ExternalPointerTarget.mouseDeviceId(event.getDeviceId()));
            } else pressedMouse = NO_MOUSE;
        } else if (action == MotionEvent.ACTION_MOVE) actions.onPrimaryDragMove(x, y);
        else if (action == MotionEvent.ACTION_UP) actions.onPrimaryDragEnd(x, y, false);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (localMouse(event)) {
            if (!privacyCurtainActive && reconnectNotice == null) mouseTouch(event);
            return true;
        }
        if (pressedMouse != NO_MOUSE) cancelInput();
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) trackpad.resetMouse();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            removeCallbacks(dim);
            if (getForeground() == shade) setForeground(null);
        }
        boolean handled = super.dispatchTouchEvent(event);
        // A control beside the pad should also interrupt momentum. Let the pad brake first.
        if (action == MotionEvent.ACTION_DOWN) stopScroll();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) armDim();
        return handled;
    }

    private void armDim() {
        removeCallbacks(dim);
        if (reconnectNotice == null && isAttachedToWindow() && activeTab == ExternalDisplayPolicy.DeckTab.TOUCHPAD
                && !blackoutActive && guide == null) postDelayed(dim, 25000L);
    }

    private void advanceFrame() {
        frameRequested = false;
        trackpad.onFrame(SystemClock.uptimeMillis());
    }

    private void advanceDeadline() {
        wakeTime = Long.MAX_VALUE;
        trackpad.onFrame(SystemClock.uptimeMillis());
    }

    public void stopScroll() {
        trackpad.stopScroll();
        if (frameRequested) removeCallbacks(frame);
        frameRequested = false;
    }

    public void cancelInput() {
        pressedMouse = NO_MOUSE;
        trackpad.cancelAll();
        actions.onCancelSyntheticInput();
        if (frameRequested) removeCallbacks(frame);
        frameRequested = false;
        if (wakeTime != Long.MAX_VALUE) removeCallbacks(wake);
        wakeTime = Long.MAX_VALUE;
    }

    private void dragFeedback(boolean start) {
        if (config == null || !config.haptics) return;
        performHapticFeedback(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? (start ? HapticFeedbackConstants.GESTURE_START : HapticFeedbackConstants.GESTURE_END)
                : HapticFeedbackConstants.CLOCK_TICK);
    }

    public void configureTrackpad(TrackpadConfig next, boolean conflict, boolean canPause) {
        boolean initial = config == null;
        if (initial || config.preset != next.preset || config.inertia != next.inertia
                || config.pinch != next.pinch || config.smartZoom != next.smartZoom) {
            if (!initial) cancelInput();
            trackpad.setConfig(next);
        }
        config = next;
        gestureConflict = conflict;
        canPauseGestures = canPause;
        if (pure != next.pure) {
            pure = next.pure;
            selectTab(ExternalDisplayPolicy.DeckTab.TOUCHPAD);
        }
        touchpadHint.setText(TrackpadGuide.hint(next));
        if (!next.tutorialSeen || guide != null) showGuide();
        actions.onTouchpadVisibilityChanged();
    }

    private void showGuide() {
        if (config == null) return;
        if (guide != null) {
            guide.bind(config, gestureConflict, canPauseGestures);
            return;
        }
        cancelInput();
        clearLocalImeFocus();
        removeCallbacks(dim);
        setForeground(null);
        guide = new TrackpadGuide(getContext(), this::dismissTrackpadGuide, () -> {
            dismissTrackpadGuide();
            actions.onTrackpadSettings();
        });
        guide.bind(config, gestureConflict, canPauseGestures);
        guide.setPadding(mainColumn.getPaddingLeft(), mainColumn.getPaddingTop(),
                mainColumn.getPaddingRight(), mainColumn.getPaddingBottom());
        mainColumn.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        pureOverlay.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(guide, new LayoutParams(-1, -1));
        actions.onTouchpadVisibilityChanged();
    }

    public boolean dismissTrackpadGuide() {
        if (guide == null) return false;
        mainColumn.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        pureOverlay.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        removeView(guide);
        guide = null;
        if (!config.tutorialSeen) actions.onTutorialSeen();
        actions.onTouchpadVisibilityChanged();
        armDim();
        return true;
    }

    private void applyInsets(WindowInsets insets) {
        int left, top, right, bottom;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.graphics.Insets bars = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            left = bars.left;
            top = Math.max(bars.top, dp(32));
            right = bars.right;
            bottom = Math.max(bars.bottom, ime.bottom);
        } else {
            left = insets.getSystemWindowInsetLeft();
            top = Math.max(insets.getSystemWindowInsetTop(), dp(32));
            right = insets.getSystemWindowInsetRight();
            bottom = insets.getSystemWindowInsetBottom();
        }
        android.graphics.Insets visible = Build.VERSION.SDK_INT >= 30
                ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime())
                : insets.getSystemWindowInsets();
        if (mouseLeft != visible.left || mouseTop != visible.top
                || mouseRight != visible.right || mouseBottom != visible.bottom) {
            mouseLeft = visible.left;
            mouseTop = visible.top;
            mouseRight = visible.right;
            mouseBottom = visible.bottom;
            trackpad.resetMouse();
        }
        mainColumn.setPadding(left, top, right, bottom);
        if (guide != null) guide.setPadding(left, top, right, bottom);
        // Keep the toolbar clear of cutouts without shrinking the usable touch surface.
        LayoutParams lp = (LayoutParams) pureToolbar.getLayoutParams();
        int insetLeft = left + dp(8), insetTop = top + dp(2), insetRight = right + dp(8);
        if (lp.leftMargin != insetLeft || lp.topMargin != insetTop || lp.rightMargin != insetRight) {
            lp.setMargins(insetLeft, insetTop, insetRight, 0);
            pureToolbar.setLayoutParams(lp);
        }
    }

    public void setMouseSpeed(int percent) {
        trackpad.setMouseSpeed(percent);
    }

    public void updateDisplayInfo(ExternalDisplayPolicy.DisplayInfo info, float sensitivity, boolean naturalScroll) {
        if (info != null) {
            displayBadge.setText(info.signalLabel());
            trackpad.setDisplaySize(info.width, info.height);
            boolean fullHd = ExternalDisplayPolicy.isFullHdViewport(info.width, info.height);
            if (fullHdScale != fullHd) {
                fullHdScale = fullHd;
                for (Map.Entry<ExternalDisplayPolicy.DisplayScale, TextView> entry : scaleButtons.entrySet()) {
                    entry.getValue().setText(entry.getKey().optionLabel(fullHd));
                }
            }
            refreshScaleHeading();
        }
        trackpad.setSensitivity(sensitivity);
        trackpad.setNaturalScroll(naturalScroll);
    }

    public void updateActiveApp(String appName) {
        updateActiveApp(appName, activeAppScale, activeAppCustomDpi);
    }

    public void updateActiveApp(String appName, ExternalDisplayPolicy.AppScalePreset preset) {
        updateActiveApp(appName, preset, 0);
    }

    public void updateActiveApp(String appName, ExternalDisplayPolicy.AppScalePreset preset, int customDpi) {
        stopScroll();
        activeAppScale = preset == null ? ExternalDisplayPolicy.AppScalePreset.AUTO : preset;
        activeAppCustomDpi = customDpi >= ExternalDisplayPolicy.APP_DPI_MIN
                && customDpi <= ExternalDisplayPolicy.APP_DPI_MAX ? customDpi : 0;
        activeAppLabel.setText(TextUtils.isEmpty(appName) ? "当前焦点：工作台" : "当前焦点：" + appName);
        if (appScaleHeading != null) {
            if (TextUtils.isEmpty(appName)) {
                appScaleHeading.setText("当前应用独立缩放（打开应用后生效）");
            } else if (activeAppCustomDpi > 0) {
                appScaleHeading.setText("当前应用独立缩放 · " + appName + "（固定 " + activeAppCustomDpi + " DPI）");
            } else {
                appScaleHeading.setText("当前应用独立缩放 · " + appName);
            }
        }
        refreshAppScaleButtons();
    }

    public void updateWorkspaceMode(WorkspaceMode mode) {
        if (mode == null) return;
        if (mode != activeWorkspaceMode) {
            if (pressedMouse != NO_MOUSE) cancelInput();
            else stopScroll();
            trackpad.resetMouse();
        }
        // Horizontal wheel events are discrete window switches in panoramic mode.
        trackpad.setHorizontalMomentum(mode != WorkspaceMode.OPEN_CANVAS);
        activeWorkspaceMode = mode;
        for (Map.Entry<WorkspaceMode, TextView> entry : modeButtons.entrySet()) {
            boolean selected = entry.getKey() == mode;
            entry.getValue().setBackground(rounded(selected ? ACCENT : BG_TILE, selected ? 0x66FFFFFF : STROKE_SUBTLE, 14));
            entry.getValue().setTextColor(selected ? ON_ACCENT : INK);
        }
    }

    public void updateDisplayScale(ExternalDisplayPolicy.DisplayScale scale) {
        updateDisplayScale(scale, activeEffectiveDpi, 0);
    }

    public void updateDisplayScale(ExternalDisplayPolicy.DisplayScale scale, int effectiveDpi, int customDpi) {
        activeDisplayScale = scale == null ? ExternalDisplayPolicy.DisplayScale.STANDARD : scale;
        activeEffectiveDpi = Math.max(0, effectiveDpi);
        activeCustomDpi = ExternalDisplayPolicy.clampCustomDpi(customDpi);
        for (Map.Entry<ExternalDisplayPolicy.DisplayScale, TextView> entry : scaleButtons.entrySet()) {
            boolean selected = activeCustomDpi <= 0 && entry.getKey() == activeDisplayScale;
            entry.getValue().setBackground(rounded(selected ? ACCENT : BG_TILE, selected ? 0x66FFFFFF : STROKE_SUBTLE, 14));
            entry.getValue().setTextColor(selected ? ON_ACCENT : INK);
        }
        refreshScaleHeading();
    }

    private void refreshScaleHeading() {
        if (scaleHeading == null) return;
        if (activeEffectiveDpi > 0) {
            scaleHeading.setText(activeCustomDpi > 0
                    ? "外屏全局缩放 · 自定义 " + activeEffectiveDpi + " DPI"
                    : "外屏全局缩放 · 当前 " + activeEffectiveDpi + " DPI");
        } else {
            scaleHeading.setText(fullHdScale ? "外屏桌面缩放（DPI）" : "外屏桌面缩放（实时铺满）");
        }
    }

    public void setScreenshotBusy(boolean busy) {
        pureScreenshot.setEnabled(!busy);
        pureScreenshot.setAlpha(busy ? 0.55f : 1f);
        screenshotButton.setEnabled(!busy);
        screenshotButton.setAlpha(busy ? 0.55f : 1f);
        screenshotButton.setText(busy ? "保存中…" : "外屏截图");
    }

    public void updatePrivacyCurtain(boolean enabled) {
        if (enabled != privacyCurtainActive) stopScroll();
        privacyCurtainActive = enabled;
        if (privacyButton != null) {
            privacyButton.setText(enabled ? "触摸恢复" : "遮屏");
            privacyButton.setBackground(rounded(enabled ? ACCENT : BG_TILE, enabled ? 0x66FFFFFF : STROKE_SUBTLE, 18));
            privacyButton.setTextColor(enabled ? ON_ACCENT : INK);
        }
    }

    private void refreshAppScaleButtons() {
        for (Map.Entry<ExternalDisplayPolicy.AppScalePreset, TextView> entry : appScaleButtons.entrySet()) {
            boolean selected = activeAppCustomDpi == 0 && entry.getKey() == activeAppScale;
            entry.getValue().setBackground(rounded(selected ? ACCENT : BG_TILE, selected ? 0x66FFFFFF : STROKE_SUBTLE, 12));
            entry.getValue().setTextColor(selected ? ON_ACCENT : INK);
        }
    }

    public boolean touchpadVisible() {
        return reconnectNotice == null && isAttachedToWindow() && guide == null
                && (blackoutActive || activeTab == ExternalDisplayPolicy.DeckTab.TOUCHPAD);
    }

    public boolean isGuideVisible() {
        return guide != null;
    }

    public boolean isBlackout() {
        return blackoutActive;
    }

    public void setBlackout(boolean enabled) {
        if (blackoutActive == enabled) return;
        cancelInput();
        blackoutActive = enabled;
        if (enabled) clearLocalImeFocus();
        blackoutOverlay.setVisibility(enabled ? VISIBLE : GONE);
        actions.onBlackoutChanged(enabled);
        actions.onTouchpadVisibilityChanged();
        armDim();
    }

    public boolean isLocalImeFocused() {
        return (relayInput != null && relayInput.hasFocus()) || (pickerSearch != null && pickerSearch.phone.hasFocus());
    }

    public boolean hasPendingDraft() {
        return pendingDraft && !blackoutActive && activeTab == ExternalDisplayPolicy.DeckTab.KEYBOARD
                && relayInput.length() > 0;
    }

    public void resumeDraft() {
        if (hasPendingDraft()) relayInput.requestFocus();
    }

    /** The app picker owns its query. Keep it separate from any unsent manual text. */
    public void setPickerSearch(EditText target) {
        if (target == null && isLocalImeFocused()) {
            // Dismiss the keyboard with the picker. Further hardware keys must not go to
            // the app behind a still-visible, unsent draft.
            if (relayInput.hasFocus()) pendingDraft = relayInput.length() > 0;
            clearLocalImeFocus();
        }
        if (pickerSearch != null) {
            if (pickerSearch.monitor == target) return;
            if (pickerSearch.phone.hasFocus()) clearLocalImeFocus();
            pickerSearch.detach();
            if (pickerSearch.phone.getParent() instanceof ViewGroup parent) parent.removeView(pickerSearch.phone);
            pickerSearch = null;
        }
        if (target == null) return;
        pickerSearch = new PickerSearchInput(getContext(), target, () -> {
            if (activeTab != ExternalDisplayPolicy.DeckTab.TOUCHPAD) selectTab(ExternalDisplayPolicy.DeckTab.TOUCHPAD);
        }, actions::onFocusPhoneSearch);
        EditText phone = pickerSearch.phone;
        phone.setOnFocusChangeListener(this::onEditorFocusChanged);
        phone.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return false;
            clearLocalImeFocus();
            return true;
        });
        phone.setBackground(rounded(BG_SURFACE, STROKE_SUBTLE, 15));
        phone.setTextColor(INK);
        phone.setHintTextColor(MUTED);
        phone.setPadding(dp(14), 0, dp(14), 0);
        placePickerSearch();
    }

    // Landscape uses a different touch surface. Keep the same query and the same editor
    // visible there, without changing the user's portrait touchpad preference.
    private void placePickerSearch() {
        if (pickerSearch == null) return;
        EditText phone = pickerSearch.phone;
        boolean full = pureOverlay.getVisibility() == VISIBLE;
        if (phone.getParent() == (full ? pureOverlay : touchpadTab)) return;
        if (phone.getParent() instanceof ViewGroup parent) parent.removeView(phone);
        if (full) {
            LayoutParams lp = new LayoutParams(-1, dp(42), Gravity.TOP);
            lp.setMargins(mainColumn.getPaddingLeft() + dp(14), mainColumn.getPaddingTop() + dp(48),
                    mainColumn.getPaddingRight() + dp(14), 0);
            pureOverlay.addView(phone, lp);
        } else {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(44));
            lp.bottomMargin = dp(8);
            touchpadTab.addView(phone, 1, lp);
        }
    }

    private void onEditorFocusChanged(View view, boolean focused) {
        actions.onLocalImeEditingChanged(focused);
        if (pickerSearch != null && view == pickerSearch.phone) pickerSearch.editorFocusChanged(focused);
        else if (focused) PickerSearchInput.showKeyboard((EditText) view);
    }

    public void clearLocalImeFocus() {
        if (!isLocalImeFocused()) return;
        requestFocus();
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    public void setReconnecting(boolean waiting) {
        if (waiting == (reconnectNotice != null)) return;
        if (waiting) {
            releaseSession();
            setForeground(null);
            reconnectNotice = new LinearLayout(getContext());
            reconnectNotice.setOrientation(LinearLayout.VERTICAL);
            reconnectNotice.setGravity(Gravity.CENTER);
            reconnectNotice.setClickable(true);
            reconnectNotice.setBackgroundColor(BG_SURFACE);
            reconnectNotice.setPadding(dp(24), dp(12), dp(24), dp(12));
            reconnectTitle = label("", 16, INK, true);
            reconnectTitle.setGravity(Gravity.CENTER);
            reconnectTitle.setMaxLines(2);
            reconnectTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            reconnectNotice.addView(reconnectTitle, new LinearLayout.LayoutParams(-2, -2));
            reconnectHint = label("切回手机后，系统可能会镜像手机画面", 13, MUTED, false);
            reconnectHint.setPadding(0, dp(6), 0, 0);
            reconnectHint.setGravity(Gravity.CENTER);
            reconnectHint.setVisibility(GONE);
            reconnectNotice.addView(reconnectHint, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout choices = new LinearLayout(getContext());
            TextView back = pillButton("切回手机", BG_TILE, INK, actions::onSwitchToMirror);
            choices.addView(back, new LinearLayout.LayoutParams(-2, dp(44)));
            reconnectConfirm = label("继续扩展", 13, ON_ACCENT, true);
            reconnectConfirm.setBackground(rounded(ACCENT, 0, 18));
            reconnectConfirm.setPadding(dp(18), 0, dp(18), 0);
            reconnectConfirm.setGravity(Gravity.CENTER);
            reconnectConfirm.setVisibility(GONE);
            LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(-2, dp(44));
            confirmLp.leftMargin = dp(12);
            choices.addView(reconnectConfirm, confirmLp);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = dp(16);
            reconnectNotice.addView(choices, lp);
            mainColumn.setVisibility(GONE);
            pureOverlay.setVisibility(GONE);
            if (guide != null) guide.setVisibility(GONE);
            addView(reconnectNotice, new LayoutParams(-1, -1));
            updateReconnectNotice(null, null);
        } else {
            removeView(reconnectNotice);
            reconnectNotice = null;
            reconnectTitle = reconnectConfirm = reconnectHint = null;
            if (guide != null) guide.setVisibility(VISIBLE);
            updatePadLayout();
            armDim();
        }
        actions.onTouchpadVisibilityChanged();
    }

    public void updateReconnectNotice(String title, Runnable confirm) {
        if (reconnectNotice == null) return;
        reconnectTitle.setText(title == null ? "正在等待外屏恢复…" : title);
        reconnectHint.setVisibility(title == null ? GONE : VISIBLE);
        if (confirm == null) {
            reconnectConfirm.cancelPendingInputEvents();
            reconnectConfirm.setPressed(false);
        }
        reconnectConfirm.setVisibility(confirm != null ? VISIBLE : GONE);
        reconnectConfirm.setOnClickListener(confirm == null ? null : v -> confirm.run());
    }

    public void releaseSession() {
        if (blackoutActive) setBlackout(false);
        clearLocalImeFocus();
        setPickerSearch(null);
        cancelInput();
        removeCallbacks(dim);
    }

    private void usePure(boolean enabled) {
        pure = enabled;
        selectTab(ExternalDisplayPolicy.DeckTab.TOUCHPAD);
        actions.onPureChanged(enabled);
    }

    private void selectTab(ExternalDisplayPolicy.DeckTab tab) {
        if (config != null) cancelInput();
        activeTab = tab;
        consoleOpen = false;
        updatePadLayout();
        armDim();
        if (tab != ExternalDisplayPolicy.DeckTab.KEYBOARD) clearLocalImeFocus();
        touchpadTab.setVisibility(tab == ExternalDisplayPolicy.DeckTab.TOUCHPAD ? VISIBLE : GONE);
        keyboardTab.setVisibility(tab == ExternalDisplayPolicy.DeckTab.KEYBOARD ? VISIBLE : GONE);
        shortcutsTab.setVisibility(tab == ExternalDisplayPolicy.DeckTab.SHORTCUTS ? VISIBLE : GONE);
        for (Map.Entry<ExternalDisplayPolicy.DeckTab, TextView> entry : tabButtons.entrySet()) {
            boolean selected = entry.getKey() == tab;
            entry.getValue().setBackground(rounded(selected ? ACCENT : BG_SURFACE, selected ? 0x55FFFFFF : STROKE_SUBTLE, 18));
            entry.getValue().setTextColor(selected ? ON_ACCENT : MUTED);
        }
        if (config != null) actions.onTouchpadVisibilityChanged();
    }

    // Landscape is a temporary layout. Rotating the phone must not rewrite the portrait preference.
    private void updatePadLayout() {
        if (reconnectNotice != null) return;
        boolean fullPad = activeTab == ExternalDisplayPolicy.DeckTab.TOUCHPAD
                && (landscape ? !consoleOpen : pure);
        pureOverlay.setVisibility(fullPad ? VISIBLE : GONE);
        mainColumn.setVisibility(fullPad ? GONE : VISIBLE);
        placePickerSearch();
        tabButtons.get(ExternalDisplayPolicy.DeckTab.TOUCHPAD).setText(!landscape && pure ? "纯触控板" : "触控板");
        padToggle.setText(landscape ? "收起控制台" : "纯触控板");
        toolsToggle.setVisibility(landscape ? VISIBLE : GONE);
        pureScreenshot.setVisibility(landscape ? VISIBLE : GONE);
        setToolsOpen(!landscape);
    }

    private void setToolsOpen(boolean open) {
        tools.setVisibility(open ? VISIBLE : GONE);
        toolsToggle.setText(open ? "收起" : "工具");
        toolsToggle.setContentDescription(open ? "收起触控板工具" : "展开触控板工具");
    }

    private void showConsole() {
        if (!landscape) {
            usePure(false);
            return;
        }
        consoleOpen = true;
        updatePadLayout();
    }

    private LinearLayout buildTouchpadTab(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(14), 0, dp(14), dp(12));

        column.setMotionEventSplittingEnabled(false);

        // Quick action ribbon above touchpad
        HorizontalScrollView stripScroll = new HorizontalScrollView(context);
        stripScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = new LinearLayout(context);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        padToggle = addStripAction(strip, "纯触控板", () -> {
            if (landscape) selectTab(ExternalDisplayPolicy.DeckTab.TOUCHPAD);
            else usePure(true);
        });
        addStripAction(strip, "手势", this::showGuide);
        addStripAction(strip, "返回", actions::onBackApp);
        addStripAction(strip, "上个应用", () -> actions.onCycleWindow(true));
        addStripAction(strip, "下个应用", () -> actions.onCycleWindow(false));
        addStripAction(strip, "全屏", actions::onToggleFullscreen);
        addStripAction(strip, "菜单", actions::onOpenMenu);
        addStripAction(strip, "添加应用", actions::onPickApp);
        addStripAction(strip, "复制", () -> actions.onVirtualKey(ExternalInputCodec.KEYCODE_C, ExternalInputCodec.META_CTRL_ON));
        addStripAction(strip, "粘贴", () -> actions.onVirtualKey(ExternalInputCodec.KEYCODE_V, ExternalInputCodec.META_CTRL_ON));
        addStripAction(strip, "撤销", () -> actions.onVirtualKey(ExternalInputCodec.KEYCODE_Z, ExternalInputCodec.META_CTRL_ON));
        stripScroll.addView(strip);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stripLp.bottomMargin = dp(8);
        column.addView(stripScroll, stripLp);

        // Touchpad surface
        FrameLayout padFrame = new FrameLayout(context);
        padFrame.setBackground(rounded(BG_PAD, STROKE_SUBTLE, 22));
        padFrame.setClipToOutline(true);
        TouchpadSurfaceView padSurface = new TouchpadSurfaceView(context, false);
        padFrame.addView(padSurface, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        touchpadHint = label("", 12, MUTED, false);
        touchpadHint.setGravity(Gravity.CENTER);
        touchpadHint.setPadding(dp(10), 0, dp(10), 0);
        LayoutParams hintLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hintLp.bottomMargin = dp(12);
        padFrame.addView(touchpadHint, hintLp);

        column.addView(padFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom mouse buttons row
        LinearLayout buttonRow = new LinearLayout(context);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        rowLp.topMargin = dp(10);

        TextView leftBtn = mouseButton("左键", BG_TILE, INK, trackpad::triggerPrimaryClick);
        dragLockButton = mouseButton("拖动锁定", BG_SURFACE, MUTED, () -> {
            trackpad.setPadSize(padSurface.getWidth(), padSurface.getHeight());
            trackpad.setDragLocked(!trackpad.isDragLocked());
            updateDragLockVisual();
        });
        TextView rightBtn = mouseButton("右键", BG_TILE, INK, trackpad::triggerSecondaryClick);

        buttonRow.addView(leftBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.2f));
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f);
        midLp.leftMargin = dp(8);
        midLp.rightMargin = dp(8);
        buttonRow.addView(dragLockButton, midLp);
        buttonRow.addView(rightBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.2f));
        column.addView(buttonRow, rowLp);

        return column;
    }

    private LinearLayout buildKeyboardTab(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(14), 0, dp(14), dp(12));

        // Local IME relay bar (supports Sogou / WeChat / Gboard / Chinese / Voice input)
        LinearLayout relayCard = new LinearLayout(context);
        relayCard.setOrientation(LinearLayout.HORIZONTAL);
        relayCard.setGravity(Gravity.CENTER_VERTICAL);
        relayCard.setPadding(dp(10), dp(8), dp(10), dp(8));
        relayCard.setBackground(rounded(BG_SURFACE, STROKE_SUBTLE, 18));

        relayInput = new EditText(context);
        relayInput.setHint("用本机输入法输入中文/英文，发送至外屏焦点应用…");
        relayInput.setHintTextColor(MUTED);
        relayInput.setTextColor(INK);
        relayInput.setTextSize(14);
        relayInput.setBackground(null);
        relayInput.setSingleLine(true);
        relayInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        relayInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        relayInput.setOnFocusChangeListener(this::onEditorFocusChanged);
        relayInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                if (hasPendingDraft()) {
                    Toast.makeText(context, "输入目标已切换，请点「发送」确认", Toast.LENGTH_SHORT).show();
                    return true;
                }
                submitRelayText(false);
                return true;
            }
            return false;
        });
        relayCard.addView(relayInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        relayCard.addView(pillButton("发送", ACCENT, ON_ACCENT, () -> submitRelayText(false)), marginLeft(dp(6)));
        relayCard.addView(pillButton("发送↵", BG_TILE, INK, () -> submitRelayText(true)), marginLeft(dp(6)));
        LinearLayout.LayoutParams relayLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        relayLp.bottomMargin = dp(8);
        column.addView(relayCard, relayLp);

        // Quick edit shortcut strip
        HorizontalScrollView editScroll = new HorizontalScrollView(context);
        editScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout editStrip = new LinearLayout(context);
        editStrip.setOrientation(LinearLayout.HORIZONTAL);
        for (ExternalInputCodec.ShortcutSpec spec : ExternalInputCodec.quickEditShortcuts()) {
            addStripAction(editStrip, spec.label, () -> actions.onVirtualKey(spec.keyCode, spec.metaState));
        }
        editScroll.addView(editStrip);
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        editLp.bottomMargin = dp(8);
        column.addView(editScroll, editLp);

        // Compact virtual full keyboard
        ScrollView keysScroll = new ScrollView(context);
        keysScroll.setVerticalScrollBarEnabled(false);
        LinearLayout board = new LinearLayout(context);
        board.setOrientation(LinearLayout.VERTICAL);

        // Function & modifier row
        LinearLayout modRow = keyRow(context);
        addKey(modRow, "Esc", 1f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_ESCAPE));
        addKey(modRow, "Tab", 1f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_TAB));
        ctrlKeyView = addStickyModifier(modRow, "Ctrl", () -> { ctrlLocked = !ctrlLocked; refreshModifiers(); });
        altKeyView = addStickyModifier(modRow, "Alt", () -> { altLocked = !altLocked; refreshModifiers(); });
        shiftKeyView = addStickyModifier(modRow, "Shift", () -> { shiftLocked = !shiftLocked; refreshModifiers(); });
        addKey(modRow, "Home", 1f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_MOVE_HOME));
        addKey(modRow, "End", 1f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_MOVE_END));
        addKey(modRow, "Del", 1f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_FORWARD_DEL));
        board.addView(modRow);

        // Number row
        board.addView(asciiRow(context, "1234567890"));
        // QWERTY rows
        board.addView(asciiRow(context, "QWERTYUIOP"));
        board.addView(asciiRow(context, "ASDFGHJKL"));

        LinearLayout bottomAlphaRow = keyRow(context);
        for (int i = 0; i < "ZXCVBNM".length(); i++) {
            final char c = "ZXCVBNM".charAt(i);
            addKey(bottomAlphaRow, String.valueOf(c), 1f, () -> sendAsciiChar(c));
        }
        addKey(bottomAlphaRow, "⌫", 1.5f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_DEL));
        board.addView(bottomAlphaRow);

        // Space + Enter + Arrow cluster
        LinearLayout bottomRow = keyRow(context);
        addKey(bottomRow, "返回", 1.1f, actions::onBackApp);
        addKey(bottomRow, "空格", 2.8f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_SPACE));
        addKey(bottomRow, "回车", 1.4f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_ENTER));
        addKey(bottomRow, "←", 0.9f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_DPAD_LEFT));
        addKey(bottomRow, "↑", 0.9f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_DPAD_UP));
        addKey(bottomRow, "↓", 0.9f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_DPAD_DOWN));
        addKey(bottomRow, "→", 0.9f, () -> sendVirtualKey(ExternalInputCodec.KEYCODE_DPAD_RIGHT));
        board.addView(bottomRow);

        keysScroll.addView(board);
        column.addView(keysScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return column;
    }

    private ScrollView buildShortcutsTab(Context context) {
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(14), dp(2), dp(14), dp(14));

        column.addView(sectionHeading("外屏工作台模式（七大模式无缝切换）"));
        WorkspaceMode[] allModes = new WorkspaceMode[] {
                WorkspaceMode.PC_DESKTOP, WorkspaceMode.SPATIAL_CANVAS, WorkspaceMode.WORKBENCH_WINDOWS,
                WorkspaceMode.OPEN_CANVAS, WorkspaceMode.STAGE, WorkspaceMode.PARALLEL, WorkspaceMode.ONE_STEP
        };
        String[] modeLabels = new String[] {
                "PC 多窗口", WorkspaceModeSpec.SPATIAL_LABEL, "连排分屏", "全景屏", "台前调度", "平铺多窗", WorkspaceModeSpec.ONE_STEP_LABEL
        };
        for (int start = 0; start < allModes.length; start += 4) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(allModes.length, start + 4);
            for (int i = start; i < end; i++) {
                final WorkspaceMode m = allModes[i];
                TextView chip = mouseButton(modeLabels[i], BG_TILE, INK, () -> actions.onSelectWorkspaceMode(m));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
                if (row.getChildCount() > 0) lp.leftMargin = dp(6);
                row.addView(chip, lp);
                modeButtons.put(m, chip);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(6);
            column.addView(row, rowLp);
        }
        updateWorkspaceMode(activeWorkspaceMode);

        column.addView(sectionHeading("工作台快捷控制"));
        column.addView(deckTileRow(context,
                tileSpec("工作台全屏", "外屏收起 Dock 铺满主区", actions::onToggleFullscreen),
                tileSpec("添加应用", "打开应用选择器", actions::onPickApp),
                tileSpec("工作台菜单", "打开完整控制菜单", actions::onOpenMenu)));
        column.addView(deckTileRow(context,
                tileSpec("应用组合", "一键切换已保存组合", actions::onOpenCombinations),
                tileSpec("外观与比例", "侧栏档位与壁纸设置", actions::onOpenAppearance),
                tileSpec("返回应用", "向焦点应用发送返回", actions::onBackApp)));
        column.addView(deckTileRow(context,
                tileSpec("切换上一个", "切到前一张应用卡片", () -> actions.onCycleWindow(true)),
                tileSpec("切换下一个", "切到下一张应用卡片", () -> actions.onCycleWindow(false)),
                tileSpec("隐私遮屏", "一键隐藏/恢复外屏画面", actions::onTogglePrivacyCurtain)));

        scaleHeading = sectionHeading("外屏桌面缩放（实时铺满）");
        column.addView(scaleHeading);
        LinearLayout scaleRow = new LinearLayout(context);
        scaleRow.setOrientation(LinearLayout.HORIZONTAL);
        for (ExternalDisplayPolicy.DisplayScale scale : ExternalDisplayPolicy.DisplayScale.values()) {
            TextView chip = mouseButton(scale.optionLabel(false),
                    BG_TILE, INK, () -> actions.onChangeScale(scale));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (scaleRow.getChildCount() > 0) lp.leftMargin = dp(6);
            scaleRow.addView(chip, lp);
            scaleButtons.put(scale, chip);
        }
        column.addView(scaleRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateDisplayScale(activeDisplayScale);

        appScaleHeading = sectionHeading("当前应用独立缩放");
        column.addView(appScaleHeading);
        LinearLayout appScaleRow = new LinearLayout(context);
        appScaleRow.setOrientation(LinearLayout.HORIZONTAL);
        for (ExternalDisplayPolicy.AppScalePreset preset : ExternalDisplayPolicy.AppScalePreset.values()) {
            TextView chip = mouseButton(preset.label, BG_TILE, INK, () -> actions.onChangeActiveAppScale(preset));
            chip.setTextSize(11);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
            if (appScaleRow.getChildCount() > 0) lp.leftMargin = dp(5);
            appScaleRow.addView(chip, lp);
            appScaleButtons.put(preset, chip);
        }
        column.addView(appScaleRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        refreshAppScaleButtons();

        column.addView(sectionHeading("本机屏幕与投屏模式"));
        column.addView(deckTileRow(context,
                tileSpec("纯黑省电触控", "熄暗本机防烧屏，继续触控", () -> setBlackout(true)),
                tileSpec("外接屏设置", "分辨率、刷新率与应用画质", actions::onOpenExternalSettings),
                tileSpec("切回镜像模式", "恢复本机直控画面", actions::onSwitchToMirror)));

        scroll.addView(column);
        return scroll;
    }

    private LinearLayout buildPureToolbar(Context context) {
        LinearLayout container = new LinearLayout(context);
        container.setGravity(Gravity.CENTER_VERTICAL);
        container.setClickable(true);
        container.setMotionEventSplittingEnabled(false);
        container.setPadding(dp(4), dp(3), dp(4), dp(3));
        container.setBackground(rounded(BG_SURFACE, STROKE_SUBTLE, 20));
        LinearLayout bar = new LinearLayout(context);
        tools = bar;
        bar.setMotionEventSplittingEnabled(false);
        container.addView(bar, new LinearLayout.LayoutParams(-2, -1, 1f));
        addTool(bar, "控制台", this::showConsole);
        addTool(bar, "返回", actions::onBackApp);
        addTool(bar, "切窗", () -> actions.onCycleWindow(false));
        // Hold the primary button across strokes for native long press and cross-window grab.
        pureHold = addTool(bar, "按住", null);
        pureHold.setContentDescription("按住光标位置，稍候可拖移内容");
        pureHold.setOnClickListener(v -> {
            trackpad.setPadSize(pureOverlay.getWidth(), pureOverlay.getHeight());
            trackpad.setDragLocked(!trackpad.isDragLocked());
            updateDragLockVisual();
        });
        addTool(bar, "键盘", () -> selectTab(ExternalDisplayPolicy.DeckTab.KEYBOARD));
        addTool(bar, "手势", this::showGuide);
        pureScreenshot = addTool(bar, "截图", actions::onScreenshot);
        pureScreenshot.setContentDescription("外屏截图，保存到本机相册");
        addTool(bar, "设置", actions::onOpenExternalSettings);
        toolsToggle = label("工具", 13, INK, true);
        toolsToggle.setGravity(Gravity.CENTER);
        toolsToggle.setOnClickListener(v -> {
            if (trackpad.isDragLocked()) cancelInput();
            setToolsOpen(tools.getVisibility() != VISIBLE);
        });
        container.addView(toolsToggle, new LinearLayout.LayoutParams(dp(48), -1));
        return container;
    }

    private TextView addTool(LinearLayout bar, String name, Runnable action) {
        boolean first = bar.getChildCount() == 0;
        TextView button = label(name, 13, first ? ON_ACCENT : INK, true);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        if (first) button.setBackground(rounded(ACCENT, 0, 17));
        if (action != null) button.setOnClickListener(v -> {
            cancelInput();
            if (landscape) setToolsOpen(false);
            action.run();
        });
        bar.addView(button, new LinearLayout.LayoutParams(dp(first ? 68 : 48), -1, first ? 1.35f : 1f));
        return button;
    }

    private FrameLayout buildBlackoutOverlay(Context context) {
        FrameLayout overlay = new FrameLayout(context);
        overlay.setMotionEventSplittingEnabled(false);
        overlay.setBackgroundColor(Color.BLACK);
        TouchpadSurfaceView pad = new TouchpadSurfaceView(context, true);
        overlay.addView(pad, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView wakePill = pillButton("纯黑省电触控中 · 点此唤醒本机屏幕", 0x1AFFFFFF, 0x66FFFFFF, () -> setBlackout(false));
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(28);
        overlay.addView(wakePill, lp);
        return overlay;
    }

    private void submitRelayText(boolean appendEnter) {
        if (relayInput == null) return;
        String text = relayInput.getText() == null ? "" : relayInput.getText().toString();
        if (text.isEmpty() && !appendEnter) return;
        if (actions.onRelayText(text, appendEnter)) {
            pendingDraft = false;
            relayInput.setText("");
        }
    }

    private void sendAsciiChar(char upper) {
        int code = ExternalInputCodec.keyCodeForAscii(upper);
        if (code < 0) return;
        sendVirtualKey(code);
    }

    private void sendVirtualKey(int keyCode) {
        int meta = 0;
        if (ctrlLocked) meta |= ExternalInputCodec.META_CTRL_ON;
        if (altLocked) meta |= ExternalInputCodec.META_ALT_ON;
        if (shiftLocked) meta |= ExternalInputCodec.META_SHIFT_ON;
        actions.onVirtualKey(keyCode, meta);
        if (ctrlLocked || altLocked || shiftLocked) {
            ctrlLocked = false;
            altLocked = false;
            shiftLocked = false;
            refreshModifiers();
        }
    }

    private void refreshModifiers() {
        styleModifier(ctrlKeyView, ctrlLocked);
        styleModifier(altKeyView, altLocked);
        styleModifier(shiftKeyView, shiftLocked);
    }

    private void styleModifier(TextView view, boolean active) {
        if (view == null) return;
        view.setBackground(rounded(active ? ACCENT : BG_TILE, active ? 0x66FFFFFF : STROKE_SUBTLE, 10));
        view.setTextColor(active ? ON_ACCENT : INK);
    }

    private void updateDragLockVisual() {
        if (dragLockButton == null) return;
        boolean dragging = trackpad.isDragLocked();
        if (dragLockButton.isSelected() == dragging) return;
        dragLockButton.setSelected(dragging);
        if (pureHold != null) {
            pureHold.setText(dragging ? "放下" : "按住");
            pureHold.setContentDescription(dragging ? "放下" : "按住光标位置，稍候可拖移内容");
            pureHold.setTextColor(dragging ? ON_ACCENT : INK);
            pureHold.setBackground(dragging ? rounded(ACCENT, 0, 17) : null);
        }
        dragLockButton.setText(dragging ? "点按放下" : "拖动锁定");
        dragLockButton.setBackground(rounded(dragging ? ACCENT : BG_SURFACE, dragging ? 0x66FFFFFF : STROKE_SUBTLE, 14));
        dragLockButton.setTextColor(dragging ? ON_ACCENT : MUTED);
    }

    private LinearLayout asciiRow(Context context, String chars) {
        LinearLayout row = keyRow(context);
        for (int i = 0; i < chars.length(); i++) {
            final char c = chars.charAt(i);
            addKey(row, String.valueOf(c), 1f, () -> sendAsciiChar(c));
        }
        return row;
    }

    private LinearLayout keyRow(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    private TextView addStickyModifier(LinearLayout row, String title, Runnable onClick) {
        TextView btn = makeKeyView(title, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f);
        if (row.getChildCount() > 0) lp.leftMargin = dp(4);
        row.addView(btn, lp);
        return btn;
    }

    private void addKey(LinearLayout row, String title, float weight, Runnable onClick) {
        TextView btn = makeKeyView(title, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        if (row.getChildCount() > 0) lp.leftMargin = dp(4);
        row.addView(btn, lp);
    }

    private TextView makeKeyView(String title, Runnable onClick) {
        TextView tv = label(title, 13, INK, true);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(rounded(BG_TILE, STROKE_SUBTLE, 10));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView addStripAction(LinearLayout strip, String title, Runnable onClick) {
        TextView btn = pillButton(title, BG_TILE, INK, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        if (strip.getChildCount() > 0) lp.leftMargin = dp(6);
        strip.addView(btn, lp);
        return btn;
    }

    private TextView sectionHeading(String title) {
        TextView heading = label(title, 12, MUTED, true);
        heading.setPadding(dp(4), dp(10), dp(4), dp(6));
        return heading;
    }

    private static final class TileSpec {
        final String title, subtitle;
        final Runnable action;
        TileSpec(String title, String subtitle, Runnable action) {
            this.title = title; this.subtitle = subtitle; this.action = action;
        }
    }

    private static TileSpec tileSpec(String title, String subtitle, Runnable action) {
        return new TileSpec(title, subtitle, action);
    }

    private LinearLayout deckTileRow(Context context, TileSpec... specs) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(8);
        row.setLayoutParams(rowLp);
        for (TileSpec spec : specs) {
            LinearLayout card = new LinearLayout(context);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(12), dp(12), dp(12), dp(12));
            card.setBackground(rounded(BG_TILE, STROKE_SUBTLE, 16));
            card.addView(label(spec.title, 14, INK, true));
            TextView sub = label(spec.subtitle, 11, MUTED, false);
            sub.setPadding(0, dp(3), 0, 0);
            sub.setMaxLines(2);
            card.addView(sub);
            card.setOnClickListener(v -> spec.action.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(74), 1f);
            if (row.getChildCount() > 0) lp.leftMargin = dp(8);
            row.addView(card, lp);
        }
        return row;
    }

    private TextView pillButton(String text, int fill, int textColor, Runnable onClick) {
        TextView btn = label(text, 12, textColor, true);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(12), dp(7), dp(12), dp(7));
        btn.setBackground(rounded(fill, STROKE_SUBTLE, 18));
        btn.setOnClickListener(v -> {
            cancelInput();
            onClick.run();
        });
        return btn;
    }

    private TextView mouseButton(String text, int fill, int textColor, Runnable onClick) {
        TextView btn = label(text, 13, textColor, true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(rounded(fill, STROKE_SUBTLE, 14));
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private TextView label(String text, int sp, int color, boolean medium) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (medium) tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    private GradientDrawable rounded(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(Math.max(1, dp(1)), stroke);
        return d;
    }

    private LinearLayout.LayoutParams marginLeft(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = px;
        return lp;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class TouchpadSurfaceView extends View {
        private final boolean blackout;
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float spacingPx;
        private final float dotRadiusPx;
        private final float[] centroidBuf = new float[2];

        TouchpadSurfaceView(Context context, boolean blackout) {
            super(context);
            this.blackout = blackout;
            float density = context.getResources().getDisplayMetrics().density;
            this.spacingPx = 28f * density;
            this.dotRadiusPx = 1.1f * density;
            dotPaint.setColor(0x16FFFFFF);
            dotPaint.setStyle(Paint.Style.FILL);
            setContentDescription("外接显示器触控板区域");
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            if (isShown() && oldW > 0 && oldH > 0) cancelInput();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (blackout) return;
            int w = getWidth(), h = getHeight();
            for (float y = spacingPx; y < h - spacingPx * 0.5f; y += spacingPx) {
                for (float x = spacingPx; x < w - spacingPx * 0.5f; x += spacingPx) {
                    canvas.drawCircle(x, y, dotRadiusPx, dotPaint);
                }
            }
        }

        @Override public boolean performClick() {
            return super.performClick();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            int count = event.getPointerCount();
            long time = event.getEventTime();
            if ((action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP)
                    && (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) {
                action = MotionEvent.ACTION_CANCEL;
            }
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    requestUnbufferedDispatch(event);
                    trackpad.setPadSize(getWidth(), getHeight());
                    actions.onFingerDown();
                    trackpad.onDown(event.getX(0), event.getY(0), 1, time);
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN: {
                    computeCentroid(event, -1, centroidBuf);
                    trackpad.onPointerCountChanged(centroidBuf[0], centroidBuf[1], count, time, span(event));
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    computeCentroid(event, -1, centroidBuf);
                    trackpad.onMove(centroidBuf[0], centroidBuf[1], count, time, span(event));
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int upIndex = event.getActionIndex();
                    computeCentroid(event, upIndex, centroidBuf);
                    trackpad.onPointerCountChanged(centroidBuf[0], centroidBuf[1], Math.max(1, count - 1), time);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    trackpad.onUp(time);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    boolean interrupted = !interruptionReported && trackpad.interruptedThreeFingerDrag();
                    cancelInput();
                    if (interrupted && isShown()) {
                        interruptionReported = true;
                        actions.onDragInterrupted();
                    }
                    return true;
                default:
                    return true;
            }
        }

        private static float span(MotionEvent event) {
            if (event.getPointerCount() != 2) return 0f;
            float x = event.getX(1) - event.getX(0);
            float y = event.getY(1) - event.getY(0);
            return (float) Math.sqrt(x * x + y * y);
        }

        private static void computeCentroid(MotionEvent event, int excludeIndex, float[] out) {
            float sx = 0f, sy = 0f;
            int n = 0;
            int count = event.getPointerCount();
            for (int i = 0; i < count; i++) {
                if (i == excludeIndex) continue;
                sx += event.getX(i);
                sy += event.getY(i);
                n++;
            }
            out[0] = n == 0 ? 0f : sx / n;
            out[1] = n == 0 ? 0f : sy / n;
        }
    }
}
