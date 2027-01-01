package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashSet;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.List;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import cn.paperfly.workbench.DesktopModeController.SystemPanel;
import cn.paperfly.workbench.DesktopTaskbarRightClick.BarTarget;
import cn.paperfly.workbench.DesktopTaskbarRightClick.MenuKey;
import cn.paperfly.workbench.DesktopTaskbarRightClick.Outcome;
import cn.paperfly.workbench.DesktopTaskbarRightClick.SecondaryClick;
import cn.paperfly.workbench.DesktopTrayPolicy.BluetoothState;
import cn.paperfly.workbench.DesktopTrayPolicy.MemoryBrief;
import cn.paperfly.workbench.DesktopTrayPolicy.PowerBrief;
import cn.paperfly.workbench.model.DesktopTrayPreferences;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Item;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Placement;
import cn.paperfly.workbench.model.WindowPreferences.TaskbarHeight;

/**
 * Full-width Windows 11 style PC taskbar with centered icon slots, integrated Start entry,
 * live status widget, and right-side system tray (Wi-Fi, battery, clock, Show Desktop sliver).
 */
@SuppressLint("ViewConstructor")
final class DesktopTaskbar extends FrameLayout {
    private static final int PANEL_MIN_DP = 38;
    private static final int MENU_ANCHOR_PX = 2;
    private static final int WIN_BLUE = 0xff60cdff;
    private static final int BAR_TOP_BORDER = 0x26ffffff;

    interface Actions {
        void onStart();
        void onWorkspaceMenu();
        void onAdd();
        void onArrange();
        void onSelectTask(String id);
        void onTaskMenu(String id, StageDock.Item shortcut, View anchor);
        void onTaskbarMenu(View anchor);
        void onShortcut(StageDock.Item shortcut);
        void onShowDesktop();
        void onSystemPanel(SystemPanel panel);
        default void onTrayToggle(View anchor) {}
        default void onTrayBluetooth() {}
        default void onTrayScreenshot() {}
        default void onTrayCustomize() {}
        default void onTrayCollapseChanged(boolean collapsed) {}
    }

    private final Actions actions;
    private final LinearLayout leftZone, centerZone, rightZone, row, extendedBar, systemTrayGroup, trayPill, notifications, clockBox;
    private final HorizontalScrollView scroll;
    private final View startButton, addButton, arrangeButton, separator, trayDivider, showDesktopSliver;
    private final ImageButton trayChevron, volBarBtn, shotBarBtn;
    private final BluetoothGlyphButton btBarBtn;
    private final TextView powerBarText, memoryBarText;
    private final MenuAnchor menuAnchor;
    private final SecondaryClick barRightClick = new SecondaryClick();
    private final MenuKey menuKey = new MenuKey();
    private View menuKeyFocus;
    private final int touchSlop;
    private float touchDownX, touchDownY;
    private boolean backgroundHeld;
    private boolean rightClickTrayCustomize;
    private int menuAnchorX;
    private boolean compactControls;
    private int timeWidth;
    private final TextView statusTitle, statusSub, batteryText, clockTime, clockDate;
    private final StatusGlyphs statusGlyphs;
    private final Map<String, TaskSlot> tasks = new HashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Date clockSample = new Date();
    private final Runnable nextMinute = this::updateClock;
    private final Runnable reportCollapseChanged;
    private final Map<String, TaskSlot> shortcuts = new HashMap<>();
    private final Map<String, Integer> pinnedPositions = new HashMap<>();
    private TaskSlot active;
    private boolean revealPending;
    private int slotHeight, startWidth, actionWidth, taskWidth;
    private int preferredLogoSize, logoSize, preferredIconSize, measuredTaskWidth, taskIconSize;
    private boolean receiverRegistered;
    private int lastStatusTotal = -1, lastStatusVisible = -1;
    private String lastStatusPower;
    private String countText = "桌面就绪", fullText = countText;
    private int countWidth, fullWidth;
    private int titleWidth;
    private boolean trayActive;
    private DesktopTrayPreferences trayPrefs = DesktopTrayPreferences.DEFAULT;
    private boolean trayPopupOpen;
    private boolean extendedBarCollapsed;
    private boolean lastReportedCollapsed;
    private boolean pendingCollapseReport;
    private boolean externalActive;
    private BluetoothState bluetoothState = BluetoothState.NONE;
    private int volumePercent = 50;
    private boolean volumeMuted;
    private PowerBrief powerBrief = PowerBrief.UNAVAILABLE;
    private MemoryBrief memoryBrief = MemoryBrief.UNAVAILABLE;
    private int powerBarWidth, memoryBarWidth;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    private final BroadcastReceiver trayReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                updateBattery(intent);
            } else {
                updateClock();
            }
        }
    };

    DesktopTaskbar(Context context, TaskbarHeight height, Actions actions) {
        super(context);
        this.actions = actions;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.reportCollapseChanged = () -> {
            pendingCollapseReport = false;
            boolean current = extendedBarCollapsed;
            if (current == lastReportedCollapsed) return;
            lastReportedCollapsed = current;
            actions.onTrayCollapseChanged(current);
        };
        // A maximized window can extend behind the bar when a free window is active.
        // Consume gaps between buttons; right-click or long-press opens the taskbar menu.
        setClickable(true);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setOnLongClickListener(v -> { showBarMenuAt(touchDownX); return true; });
        setOnContextClickListener(v -> handleBarContextClick(getWidth() * .5f));
        setWillNotDraw(false);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xeb151922, 0xf510131a});
        setBackground(bg);

        // Left zone: subtle PC status widget (hidden automatically on narrow screens).
        leftZone = new LinearLayout(context);
        leftZone.setGravity(Gravity.CENTER_VERTICAL);
        leftZone.setOrientation(LinearLayout.HORIZONTAL);
        leftZone.setPadding(dp(8), 0, dp(8), 0);
        leftZone.setBackground(WorkbenchUi.touch(context, 0, 7));
        leftZone.setFocusable(true);
        leftZone.setContentDescription("PC 模式状态，点击打开菜单");
        leftZone.setOnClickListener(v -> actions.onWorkspaceMenu());
        leftZone.setOnContextClickListener(v -> handleBarContextClick(viewCenterXInBar(v)));

        View statusDot = new View(context);
        statusDot.setBackground(WorkbenchUi.shape(context, WorkbenchUi.SUCCESS, 4));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dotLp.rightMargin = dp(7);
        leftZone.addView(statusDot, dotLp);

        LinearLayout statusTextCol = new LinearLayout(context);
        statusTextCol.setOrientation(LinearLayout.VERTICAL);
        statusTitle = WorkbenchUi.text(context, "PC 模式", 10, WorkbenchUi.INK);
        statusTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        statusSub = WorkbenchUi.text(context, "桌面就绪", 9, WorkbenchUi.MUTED);
        singleLine(statusTitle);
        singleLine(statusSub);
        // Vertical LinearLayout defaults to MATCH_PARENT. A power reading arriving
        // after the count would then be ellipsized into the old column width.
        statusTextCol.addView(statusTitle, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        statusTextCol.addView(statusSub, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        leftZone.addView(statusTextCol);
        addView(leftZone, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.START | Gravity.CENTER_VERTICAL));

        // Center zone: Start + Add + Arrange | Running app icons (Win11 centered icon dock).
        centerZone = new LinearLayout(context);
        centerZone.setGravity(Gravity.CENTER_VERTICAL);
        centerZone.setOrientation(LinearLayout.HORIZONTAL);

        startButton = new StartButton(context);
        startButton.setOnClickListener(v -> actions.onStart());
        startButton.setOnLongClickListener(v -> { actions.onWorkspaceMenu(); return true; });
        centerZone.addView(startButton, marginParams(0, LayoutParams.MATCH_PARENT, dp(1)));

        addButton = actionButton(WorkbenchIcon.Kind.PLUS, "添加应用", actions::onAdd);
        addButton.setOnContextClickListener(v -> handleBarContextClick(viewCenterXInBar(v)));
        centerZone.addView(addButton,
                marginParams(0, LayoutParams.MATCH_PARENT, dp(1)));
        arrangeButton = actionButton(WorkbenchIcon.Kind.LAYOUT_GRID, "排列窗口", actions::onArrange);
        arrangeButton.setOnContextClickListener(v -> handleBarContextClick(viewCenterXInBar(v)));
        centerZone.addView(arrangeButton,
                marginParams(0, LayoutParams.MATCH_PARENT, dp(1)));

        separator = new View(context);
        separator.setBackgroundColor(0x24ffffff);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(18));
        sepLp.leftMargin = dp(4);
        sepLp.rightMargin = dp(4);
        centerZone.addView(separator, sepLp);

        scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        centerZone.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        addView(centerZone, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // Right zone: frameless extended tray (^ + user-pinned items) + Windows System Tray.
        rightZone = new LinearLayout(context);
        rightZone.setGravity(Gravity.CENTER_VERTICAL);
        rightZone.setOrientation(LinearLayout.HORIZONTAL);

        trayChevron = new ImageButton(context);
        trayChevron.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CHEVRON_UP, WorkbenchUi.INK));
        trayChevron.setScaleType(ImageButton.ScaleType.FIT_CENTER);
        trayChevron.setPadding(dp(5), dp(9), dp(5), dp(9));
        trayChevron.setBackground(WorkbenchUi.touch(context, 0, 7));
        trayChevron.setFocusable(true);
        trayChevron.setContentDescription("展开或收起拓展托盘，长按自定义");
        trayChevron.setTooltipText("拓展托盘 · 长按自定义");
        trayChevron.setOnClickListener(v -> actions.onTrayToggle(trayChevron));
        bindCustomizeTrigger(trayChevron);
        rightZone.addView(trayChevron, new LinearLayout.LayoutParams(dp(24), LayoutParams.MATCH_PARENT));

        extendedBar = new LinearLayout(context);
        extendedBar.setGravity(Gravity.CENTER_VERTICAL);
        extendedBar.setOrientation(LinearLayout.HORIZONTAL);

        btBarBtn = new BluetoothGlyphButton(context);
        btBarBtn.setOnClickListener(v -> actions.onTrayBluetooth());
        bindCustomizeTrigger(btBarBtn);
        extendedBar.addView(btBarBtn, new LinearLayout.LayoutParams(dp(26), LayoutParams.MATCH_PARENT));

        volBarBtn = trayIconButton(WorkbenchIcon.Kind.VOLUME, "音量控制，点按展开滑块",
                actions::onTrayToggle);
        extendedBar.addView(volBarBtn, new LinearLayout.LayoutParams(dp(26), LayoutParams.MATCH_PARENT));

        powerBarText = trayMetricButton(WorkbenchUi.SUCCESS, "功耗状态，点按展开详情",
                actions::onTrayToggle);
        extendedBar.addView(powerBarText, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        memoryBarText = trayMetricButton(WorkbenchUi.INK, "内存占用，点按展开详情",
                actions::onTrayToggle);
        extendedBar.addView(memoryBarText, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        shotBarBtn = trayIconButton(WorkbenchIcon.Kind.CAMERA, "外屏截图", v -> actions.onTrayScreenshot());
        extendedBar.addView(shotBarBtn, new LinearLayout.LayoutParams(dp(26), LayoutParams.MATCH_PARENT));

        rightZone.addView(extendedBar, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        trayDivider = new View(context);
        trayDivider.setBackgroundColor(0x20ffffff);
        LinearLayout.LayoutParams tDivLp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(14));
        tDivLp.leftMargin = dp(3);
        tDivLp.rightMargin = dp(3);
        rightZone.addView(trayDivider, tDivLp);

        systemTrayGroup = new LinearLayout(context);
        systemTrayGroup.setGravity(Gravity.CENTER_VERTICAL);
        systemTrayGroup.setOrientation(LinearLayout.HORIZONTAL);

        trayPill = panelButton(SystemPanel.QUICK_SETTINGS);
        trayPill.setOnLongClickListener(v -> { actions.onTrayCustomize(); return true; });

        statusGlyphs = new StatusGlyphs(context);
        trayPill.addView(statusGlyphs, new LinearLayout.LayoutParams(dp(38), dp(20)));

        batteryText = WorkbenchUi.text(context, "", 10, WorkbenchUi.INK);
        batteryText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams batLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        batLp.leftMargin = dp(4);
        trayPill.addView(batteryText, batLp);
        LinearLayout.LayoutParams trayLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT);
        trayLp.setMarginEnd(dp(3));
        systemTrayGroup.addView(trayPill, trayLp);

        notifications = panelButton(SystemPanel.NOTIFICATIONS);
        notifications.setOnLongClickListener(v -> { actions.onTrayCustomize(); return true; });
        clockBox = new LinearLayout(context);
        clockBox.setOrientation(LinearLayout.VERTICAL);
        clockBox.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        clockBox.setPaddingRelative(0, 0, dp(6), 0);

        clockTime = WorkbenchUi.text(context, "", 11, WorkbenchUi.INK);
        clockTime.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        clockTime.setGravity(Gravity.END);
        clockDate = WorkbenchUi.text(context, "", 9, WorkbenchUi.MUTED);
        clockDate.setGravity(Gravity.END);
        singleLine(clockTime);
        singleLine(clockDate);
        singleLine(batteryText);
        clockBox.addView(clockTime, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        clockBox.addView(clockDate, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        notifications.addView(clockBox);
        notifications.addView(WorkbenchUi.icon(context, WorkbenchIcon.Kind.BELL, WorkbenchUi.INK),
                new LinearLayout.LayoutParams(dp(18), dp(18)));
        systemTrayGroup.addView(notifications, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        showDesktopSliver = new ShowDesktopSliver(context);
        showDesktopSliver.setOnClickListener(v -> actions.onShowDesktop());
        showDesktopSliver.setOnContextClickListener(v -> handleBarContextClick(viewCenterXInBar(v)));
        LinearLayout.LayoutParams sliverLp = new LinearLayout.LayoutParams(dp(12), LayoutParams.MATCH_PARENT);
        sliverLp.leftMargin = dp(2);
        systemTrayGroup.addView(showDesktopSliver, sliverLp);

        rightZone.addView(systemTrayGroup, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        addView(rightZone, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL));
        menuAnchor = new MenuAnchor(context);
        addView(menuAnchor, new LayoutParams(MENU_ANCHOR_PX, LayoutParams.MATCH_PARENT));
        applyTrayVisuals();
        setTaskbarHeight(height);
    }

    private void bindCustomizeTrigger(View view) {
        view.setOnLongClickListener(v -> { actions.onTrayCustomize(); return true; });
        view.setOnContextClickListener(v -> {
            if (barRightClick.onContextClick() == Outcome.TRIGGER) actions.onTrayCustomize();
            return true;
        });
    }

    private ImageButton trayIconButton(WorkbenchIcon.Kind kind, String label, View.OnClickListener click) {
        ImageButton button = new ImageButton(getContext());
        button.setImageDrawable(new WorkbenchIcon(kind, WorkbenchUi.INK));
        button.setScaleType(ImageButton.ScaleType.FIT_CENTER);
        button.setPadding(dp(5), dp(9), dp(5), dp(9));
        button.setBackground(WorkbenchUi.touch(getContext(), 0, 7));
        button.setFocusable(true);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setOnClickListener(click);
        bindCustomizeTrigger(button);
        return button;
    }

    private TextView trayMetricButton(int color, String desc, View.OnClickListener click) {
        TextView view = WorkbenchUi.text(getContext(), "--", 10.5f, color);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setFontFeatureSettings("tnum");
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(5), 0, dp(5), 0);
        view.setBackground(WorkbenchUi.touch(getContext(), 0, 7));
        view.setFocusable(true);
        view.setContentDescription(desc);
        view.setTooltipText(desc);
        singleLine(view);
        view.setOnClickListener(click);
        bindCustomizeTrigger(view);
        return view;
    }

    // Reuse the live buttons, scroll position and tray subscriptions when applying a new height.
    void setTaskbarHeight(TaskbarHeight height) {
        int iconDp = height.dp / 2;
        slotHeight = dp(height.dp - 10);
        startWidth = dp(iconDp + 16);
        actionWidth = dp(iconDp + 14);
        taskWidth = dp(iconDp + 18);
        preferredIconSize = dp(iconDp);
        preferredLogoSize = dp(iconDp - 7);
        separator.getLayoutParams().height = dp(iconDp - 6);
        measuredTaskWidth = 0;
        applyControlWidths();

        int extraSp = (height.dp - TaskbarHeight.COMPACT.dp) / 12;
        statusTitle.setTextSize(10 + extraSp);
        statusSub.setTextSize(9 + extraSp);
        batteryText.setTextSize(10 + extraSp);
        clockTime.setTextSize(11 + extraSp);
        clockDate.setTextSize(9 + extraSp);
        powerBarText.setTextSize(10.5f + extraSp * 0.5f);
        memoryBarText.setTextSize(10.5f + extraSp * 0.5f);
        titleWidth = textWidth(statusTitle, "PC 模式");
        countWidth = textWidth(statusSub, countText);
        fullWidth = textWidth(statusSub, fullText);
        timeWidth = textWidth(clockTime, clockTime.getText().toString());
        powerBarWidth = measureMetricWidth(powerBarText);
        memoryBarWidth = measureMetricWidth(memoryBarText);
        requestLayout();
    }

    private int measureMetricWidth(TextView view) {
        return textWidth(view, view.getText().toString()) + view.getPaddingLeft() + view.getPaddingRight();
    }

    private static void singleLine(TextView view) {
        view.setMaxLines(1);
        view.setEllipsize(TextUtils.TruncateAt.END);
    }

    private static int textWidth(TextView view, String text) {
        return (int) Math.ceil(view.getPaint().measureText(text));
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN
                && DesktopTaskbarRightClick.isSecondaryDown(
                        event.isButtonPressed(MotionEvent.BUTTON_SECONDARY),
                        event.isButtonPressed(MotionEvent.BUTTON_PRIMARY))) {
            return !hitsDedicatedRightClickChild(event.getX(), event.getY());
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && barRightClick.isTracking()) {
            return true;
        }
        return super.onInterceptTouchEvent(event);
    }

    @SuppressLint("ClickableViewAccessibility") // View handles touch long-press; right-click uses SecondaryClick.
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        Outcome right = switch (action) {
            case MotionEvent.ACTION_DOWN -> barRightClick.onDown(
                    event.isButtonPressed(MotionEvent.BUTTON_SECONDARY),
                    event.isButtonPressed(MotionEvent.BUTTON_PRIMARY));
            case MotionEvent.ACTION_MOVE -> barRightClick.onMove();
            case MotionEvent.ACTION_UP -> barRightClick.onUp(
                    event.getX(), event.getY(), getWidth(), getHeight(),
                    (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0);
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> barRightClick.onCancel();
            default -> Outcome.PASS;
        };
        if (right == Outcome.TRIGGER) {
            boolean downOnTray = rightClickTrayCustomize;
            rightClickTrayCustomize = false;
            BarTarget target = DesktopTaskbarRightClick.barRightClickTarget(
                    downOnTray, hitsExtendedTray(event.getX(), event.getY()));
            if (target == BarTarget.TRAY_CUSTOMIZE) actions.onTrayCustomize();
            else if (target == BarTarget.TASKBAR_MENU) showBarMenuAt(event.getX());
            return true;
        }
        if (right == Outcome.CONSUME) {
            if (action == MotionEvent.ACTION_DOWN) {
                rightClickTrayCustomize = hitsExtendedTray(event.getX(), event.getY());
            } else if (action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_POINTER_DOWN) {
                rightClickTrayCustomize = false;
            }
            backgroundHeld = false;
            cancelLongPress();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            rightClickTrayCustomize = false;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            backgroundHeld = true;
            touchDownX = event.getX();
            touchDownY = event.getY();
        } else if (backgroundHeld && (action == MotionEvent.ACTION_POINTER_DOWN
                || (action == MotionEvent.ACTION_MOVE
                && DesktopShortcutLayer.movedBeyondSlop(event.getX() - touchDownX, event.getY() - touchDownY, touchSlop)))) {
            backgroundHeld = false;
            cancelLongPress();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            backgroundHeld = false;
        }
        return super.onTouchEvent(event);
    }

    private boolean hitsDedicatedRightClickChild(float barX, float barY) {
        if (centerZone.getVisibility() != VISIBLE) return false;
        float cx = barX - centerZone.getLeft();
        float cy = barY - centerZone.getTop();
        if (cx < 0f || cx >= centerZone.getWidth() || cy < 0f || cy >= centerZone.getHeight()) return false;
        if (startButton.getVisibility() == VISIBLE
                && cx >= startButton.getLeft() && cx < startButton.getRight()
                && cy >= startButton.getTop() && cy < startButton.getBottom()) {
            return true;
        }
        if (scroll.getVisibility() != VISIBLE) return false;
        float scx = cx - scroll.getLeft();
        float scy = cy - scroll.getTop();
        int scrollX = scroll.getScrollX() - row.getLeft();
        int scrollY = scroll.getScrollY() - row.getTop();
        for (int i = 0, n = row.getChildCount(); i < n; i++) {
            View child = row.getChildAt(i);
            if (child.getVisibility() == VISIBLE && DesktopTaskbarRightClick.hitsChildInViewport(
                    scx, scy, scroll.getWidth(), scroll.getHeight(), scrollX, scrollY,
                    child.getLeft(), child.getTop(), child.getRight(), child.getBottom())) {
                return true;
            }
        }
        return false;
    }

    private boolean hitsExtendedTray(float barX, float barY) {
        if (rightZone.getVisibility() != VISIBLE) return false;
        float rx = barX - rightZone.getLeft();
        float ry = barY - rightZone.getTop();
        int rw = rightZone.getWidth();
        int rh = rightZone.getHeight();
        if (trayChevron.getVisibility() == VISIBLE && DesktopTaskbarRightClick.hitsChildInViewport(
                rx, ry, rw, rh, 0, 0,
                trayChevron.getLeft(), trayChevron.getTop(), trayChevron.getRight(), trayChevron.getBottom())) {
            return true;
        }
        return extendedBar.getVisibility() == VISIBLE && DesktopTaskbarRightClick.hitsChildInViewport(
                rx, ry, rw, rh, 0, 0,
                extendedBar.getLeft(), extendedBar.getTop(), extendedBar.getRight(), extendedBar.getBottom());
    }

    boolean handleMenuKey(KeyEvent event) {
        int action = event.getAction();
        int code = event.getKeyCode();
        View focused = hasFocus() ? findFocus() : null;
        if (action == KeyEvent.ACTION_DOWN) {
            if (menuKey.isActive() && (focused == null || focused != menuKeyFocus)) {
                menuKey.onFocusLost();
            }
            Outcome outcome = menuKey.onKeyDown(code, StageDock.menuKey(code, event),
                    event.getRepeatCount(), focused != null);
            if (outcome != Outcome.PASS) {
                if (menuKeyFocus == null && focused != null && event.getRepeatCount() == 0) {
                    menuKeyFocus = focused;
                }
                return true;
            }
            return false;
        }
        if (action == KeyEvent.ACTION_UP) {
            boolean stillFocused = focused != null && focused == menuKeyFocus;
            Outcome outcome = menuKey.onKeyUp(code, event.isCanceled(), stillFocused);
            if (outcome != Outcome.PASS) {
                menuKeyFocus = null;
                if (outcome == Outcome.TRIGGER && stillFocused) focused.performContextClick();
                return true;
            }
        }
        return false;
    }

    @Override public void clearChildFocus(View child) {
        menuKey.onFocusLost();
        super.clearChildFocus(child);
    }

    private float viewCenterXInBar(View view) {
        float x = view.getWidth() * .5f;
        View current = view;
        while (current != null && current != this) {
            x += current.getLeft() + current.getTranslationX();
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return current == this ? x : getWidth() * .5f;
    }

    private boolean handleBarContextClick(float barX) {
        if (barRightClick.onContextClick() == Outcome.TRIGGER) showBarMenuAt(barX);
        return true;
    }

    private void showBarMenuAt(float barX) {
        menuAnchorX = DesktopTaskbarRightClick.anchorLeft(barX, getWidth(), MENU_ANCHOR_PX);
        menuAnchor.layout(menuAnchorX, 0, menuAnchorX + MENU_ANCHOR_PX, Math.max(1, getHeight()));
        actions.onTaskbarMenu(menuAnchor);
    }

    void cancelRightClick() {
        barRightClick.reset();
        rightClickTrayCustomize = false;
        menuKey.reset();
        menuKeyFocus = null;
        backgroundHeld = false;
        cancelLongPress();
        ((StartButton) startButton).rightClick.reset();
        for (int i = 0, n = row.getChildCount(); i < n; i++) {
            View child = row.getChildAt(i);
            if (child instanceof TaskSlot slot) slot.rightClick.reset();
        }
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        // Children (including the scrollable task list) have already had first refusal.
        return event.getActionMasked() == MotionEvent.ACTION_SCROLL || super.onGenericMotionEvent(event);
    }

    void restoreFrom(DesktopTaskbar previous) {
        setVisibility(previous.getVisibility());
        trayActive = previous.trayActive;
        for (int i = 0; i < previous.row.getChildCount(); i++) {
            TaskSlot task = (TaskSlot) previous.row.getChildAt(i);
            if (task.shortcut != null) {
                row.addView(shortcutSlot(task.shortcut), taskParams());
            } else {
                update(task.id, task.title, task.source, task.focused, task.minimized);
            }
        }
        // Replay the exact row first. Positions apply only to subsequently opened windows.
        pinnedPositions.putAll(previous.pinnedPositions);
        updateStatus(previous.lastStatusTotal, previous.lastStatusVisible, previous.lastStatusPower);
        previous.removeCallbacks(previous.reportCollapseChanged);
        previous.pendingCollapseReport = false;
        trayPrefs = previous.trayPrefs;
        trayPopupOpen = previous.trayPopupOpen;
        extendedBarCollapsed = previous.extendedBarCollapsed;
        lastReportedCollapsed = previous.lastReportedCollapsed;
        pendingCollapseReport = false;
        externalActive = previous.externalActive;
        bluetoothState = previous.bluetoothState;
        volumePercent = previous.volumePercent;
        volumeMuted = previous.volumeMuted;
        powerBrief = previous.powerBrief;
        memoryBrief = previous.memoryBrief;
        applyTrayVisuals();
    }

    View startAnchor() {
        return startButton;
    }

    View trayAnchor() {
        return trayChevron.getVisibility() == VISIBLE ? trayChevron : trayPill;
    }

    boolean isExtendedBarCollapsed() {
        return extendedBarCollapsed;
    }

    void setTrayPreferences(DesktopTrayPreferences prefs) {
        DesktopTrayPreferences safe = prefs == null ? DesktopTrayPreferences.DEFAULT : prefs;
        if (trayPrefs.equals(safe)) return;
        trayPrefs = safe;
        applyTrayVisuals();
        requestLayout();
    }

    void setTrayPopupOpen(boolean open) {
        if (trayPopupOpen == open) return;
        trayPopupOpen = open;
        trayChevron.setImageDrawable(new WorkbenchIcon(
                open ? WorkbenchIcon.Kind.CHEVRON_DOWN : WorkbenchIcon.Kind.CHEVRON_UP, WorkbenchUi.INK));
        trayChevron.setBackground(WorkbenchUi.touch(getContext(), open ? 0x1cffffff : 0, 7));
    }

    void setExternalActive(boolean active) {
        if (externalActive == active) return;
        externalActive = active;
        shotBarBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CAMERA,
                active ? WorkbenchUi.SUCCESS : WorkbenchUi.MUTED));
        shotBarBtn.setTooltipText(active ? "外屏截图" : "外屏截图（需连接外接屏）");
    }

    void updateBluetooth(BluetoothState state) {
        BluetoothState safe = state == null ? BluetoothState.NONE : state;
        if (safe.equals(bluetoothState)) return;
        bluetoothState = safe;
        btBarBtn.setConnected(safe.bluetoothConnected());
        String tip = safe.bluetoothConnected()
                ? "蓝牙已连：" + safe.summary() + "（点按打开系统蓝牙）"
                : safe.peripheralCount() > 0
                ? safe.summary() + "（点按打开系统蓝牙）"
                : "蓝牙未连接（点按打开系统蓝牙）";
        btBarBtn.setContentDescription(tip);
        btBarBtn.setTooltipText(tip);
    }

    void updateVolume(int percent, boolean muted) {
        boolean silent = muted || percent <= 0;
        if (percent == volumePercent && silent == volumeMuted) return;
        volumePercent = percent;
        volumeMuted = silent;
        volBarBtn.setImageDrawable(new WorkbenchIcon(
                silent ? WorkbenchIcon.Kind.VOLUME_MUTE : WorkbenchIcon.Kind.VOLUME,
                silent ? WorkbenchUi.DANGER : WorkbenchUi.INK));
        String tip = silent ? "已静音（点按展开音量滑块）" : "媒体音量 " + percent + "%（点按展开滑块）";
        volBarBtn.setContentDescription(tip);
        volBarBtn.setTooltipText(tip);
    }

    void updatePowerBrief(PowerBrief brief) {
        PowerBrief safe = brief == null ? PowerBrief.UNAVAILABLE : brief;
        if (safe.equals(powerBrief)) return;
        powerBrief = safe;
        if (!safe.primary().contentEquals(powerBarText.getText())) {
            powerBarText.setText(safe.primary());
            powerBarWidth = measureMetricWidth(powerBarText);
            if (powerBarText.getVisibility() == VISIBLE) requestLayout();
        }
        String tip = "功耗 " + safe.primary() + " · " + safe.secondary();
        powerBarText.setContentDescription(tip);
        powerBarText.setTooltipText(tip);
    }

    void updateMemoryBrief(MemoryBrief brief) {
        MemoryBrief safe = brief == null ? MemoryBrief.UNAVAILABLE : brief;
        if (safe.equals(memoryBrief)) return;
        memoryBrief = safe;
        if (!safe.primary().contentEquals(memoryBarText.getText())) {
            memoryBarText.setText(safe.primary());
            memoryBarWidth = measureMetricWidth(memoryBarText);
            if (memoryBarText.getVisibility() == VISIBLE) requestLayout();
        }
        String tip = "内存 " + safe.primary() + " · " + safe.secondary();
        memoryBarText.setContentDescription(tip);
        memoryBarText.setTooltipText(tip);
    }

    private void applyTrayVisuals() {
        btBarBtn.setVisibility(trayPrefs.placement(Item.BLUETOOTH) == Placement.BAR ? VISIBLE : GONE);
        volBarBtn.setVisibility(trayPrefs.placement(Item.VOLUME) == Placement.BAR ? VISIBLE : GONE);
        powerBarText.setVisibility(trayPrefs.placement(Item.POWER) == Placement.BAR ? VISIBLE : GONE);
        memoryBarText.setVisibility(trayPrefs.placement(Item.MEMORY) == Placement.BAR ? VISIBLE : GONE);
        shotBarBtn.setVisibility(trayPrefs.placement(Item.SCREENSHOT) == Placement.BAR ? VISIBLE : GONE);
        btBarBtn.setConnected(bluetoothState.bluetoothConnected());
        boolean silent = volumeMuted || volumePercent <= 0;
        volBarBtn.setImageDrawable(new WorkbenchIcon(
                silent ? WorkbenchIcon.Kind.VOLUME_MUTE : WorkbenchIcon.Kind.VOLUME,
                silent ? WorkbenchUi.DANGER : WorkbenchUi.INK));
        powerBarText.setText(powerBrief.primary());
        memoryBarText.setText(memoryBrief.primary());
        powerBarWidth = measureMetricWidth(powerBarText);
        memoryBarWidth = measureMetricWidth(memoryBarText);
        shotBarBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CAMERA,
                externalActive ? WorkbenchUi.SUCCESS : WorkbenchUi.MUTED));
        trayChevron.setImageDrawable(new WorkbenchIcon(
                trayPopupOpen ? WorkbenchIcon.Kind.CHEVRON_DOWN : WorkbenchIcon.Kind.CHEVRON_UP, WorkbenchUi.INK));
        trayChevron.setBackground(WorkbenchUi.touch(getContext(), trayPopupOpen ? 0x1cffffff : 0, 7));
    }

    private int desiredExtendedBarWidth() {
        int width = 0;
        if (trayPrefs.placement(Item.BLUETOOTH) == Placement.BAR) width += dp(26);
        if (trayPrefs.placement(Item.VOLUME) == Placement.BAR) width += dp(26);
        if (trayPrefs.placement(Item.POWER) == Placement.BAR) width += powerBarWidth;
        if (trayPrefs.placement(Item.MEMORY) == Placement.BAR) width += memoryBarWidth;
        if (trayPrefs.placement(Item.SCREENSHOT) == Placement.BAR) width += dp(26);
        return width;
    }

    private LinearLayout panelButton(SystemPanel panel) {
        LinearLayout button = new LinearLayout(getContext());
        button.setGravity(Gravity.CENTER);
        button.setMinimumWidth(dp(PANEL_MIN_DP));
        button.setPadding(dp(7), 0, dp(7), 0);
        button.setBackground(WorkbenchUi.touch(getContext(), 0x0fffffff, 7));
        button.setFocusable(true);
        button.setContentDescription("打开" + panel.label);
        button.setTooltipText(panel.label);
        button.setOnClickListener(v -> actions.onSystemPanel(panel));
        button.setOnContextClickListener(v -> handleBarContextClick(viewCenterXInBar(v)));
        return button;
    }

    void setTrayActive(boolean active) {
        if (trayActive == active) return;
        trayActive = active;
        if (active && isAttachedToWindow()) registerTrayMonitors();
        else unregisterTrayMonitors();
    }

    void updateStatus(int totalWindows, int visibleWindows, String powerSummary) {
        String safePower = powerSummary == null ? "" : powerSummary;
        if (totalWindows == lastStatusTotal && visibleWindows == lastStatusVisible
                && safePower.equals(lastStatusPower)) {
            return;
        }
        lastStatusTotal = totalWindows;
        lastStatusVisible = visibleWindows;
        lastStatusPower = safePower;
        countText = totalWindows <= 0 ? "桌面就绪"
                : visibleWindows == 0 ? totalWindows + " 窗已最小化"
                : visibleWindows + " 窗可见";
        fullText = safePower.isEmpty() ? countText : countText + " · " + safePower;
        countWidth = textWidth(statusSub, countText);
        fullWidth = textWidth(statusSub, fullText);
        leftZone.setContentDescription("PC 模式，" + fullText + "，点击打开菜单");
        requestLayout();
    }

    void update(String id, String title, Drawable icon, boolean focused, boolean minimized) {
        TaskSlot task = tasks.get(id);
        if (task == null) {
            task = new TaskSlot(id);
            tasks.put(id, task);
            row.addView(task, Math.min(row.getChildCount(), pinnedPositions.getOrDefault(id, Integer.MAX_VALUE)), taskParams());
        }
        task.bind(title, icon, focused, minimized);
        if (focused && active != task) {
            active = task;
            revealPending = isLayoutRequested();
            if (!revealPending) revealActive();
        } else if (!focused && active == task) {
            active = null;
        }
    }

    // Closed pins have no running indicator or window identity. Reuse slots across icon loads.
    void shortcuts(List<StageDock.Item> items, IntFunction<String> windowId) {
        if (shortcuts.isEmpty() && pinnedPositions.isEmpty()
                && (items.isEmpty() || items.get(0).section != DockModel.PINNED)) return;
        pinnedPositions.clear();
        Set<String> keep = new HashSet<>();
        int index = 0;
        for (StageDock.Item item : items) {
            if (item.section != DockModel.PINNED || item.isFolder()) continue;
            TaskSlot slot;
            if (item.running) {
                String id = windowId.apply(item.id);
                if (id == null) continue;
                pinnedPositions.put(id, index);
                slot = tasks.get(id);
            } else {
                keep.add(item.key);
                slot = shortcutSlot(item);
            }
            if (slot != null && row.indexOfChild(slot) != index) {
                row.removeView(slot);
                row.addView(slot, Math.min(index, row.getChildCount()),
                        taskParams());
            }
            index++;
        }
        shortcuts.entrySet().removeIf(entry -> {
            if (keep.contains(entry.getKey())) return false;
            row.removeView(entry.getValue());
            return true;
        });
    }

    private TaskSlot shortcutSlot(StageDock.Item item) {
        TaskSlot slot = shortcuts.get(item.key);
        if (slot == null) {
            slot = new TaskSlot(null);
            shortcuts.put(item.key, slot);
        }
        slot.shortcut = item;
        slot.bind(item.name, item.icon, false, false);
        return slot;
    }

    static boolean isTaskAnchor(View anchor) { return anchor instanceof TaskSlot || anchor instanceof MenuAnchor; }

    void remove(String id) {
        TaskSlot task = tasks.remove(id);
        if (task == null) return;
        if (task == active) active = null;
        row.removeView(task);
    }

    void reset() {
        active = null;
        revealPending = false;
        tasks.clear();
        shortcuts.clear();
        pinnedPositions.clear();
        row.removeAllViews();
        scroll.scrollTo(0, 0);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (trayActive) registerTrayMonitors();
    }

    @Override protected void onDetachedFromWindow() {
        cancelRightClick();
        removeCallbacks(reportCollapseChanged);
        pendingCollapseReport = false;
        unregisterTrayMonitors();
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) {
            cancelRightClick();
            removeCallbacks(nextMinute);
        } else if (trayActive) updateClock();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float hair = Math.max(1f, dp(.75f));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BAR_TOP_BORDER);
        canvas.drawRect(0, 0, getWidth(), hair, paint);
    }

    private LinearLayout.LayoutParams taskParams() {
        return marginParams(measuredTaskWidth > 0 ? measuredTaskWidth : taskWidth,
                LayoutParams.MATCH_PARENT, dp(2));
    }

    private void setTaskWidth(int width) {
        if (measuredTaskWidth == width) return;
        measuredTaskWidth = width;
        taskIconSize = Math.min(preferredIconSize, Math.max(1, width - dp(6)));
        for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).getLayoutParams().width = width;
        row.requestLayout();
        revealPending = true;
    }

    private void setCompactControls(boolean compact) {
        if (compactControls == compact) return;
        compactControls = compact;
        applyControlWidths();
    }

    private void applyControlWidths() {
        revealPending = true;
        int width = compactControls ? dp(DesktopTaskbarLayout.COMPACT_BUTTON_DP) : actionWidth;
        int start = compactControls ? width : startWidth;
        int pad = dp(compactControls ? 5 : 9);
        logoSize = Math.min(preferredLogoSize, start - 2 * pad);
        startButton.getLayoutParams().width = start;
        addButton.getLayoutParams().width = arrangeButton.getLayoutParams().width = width;
        addButton.setPadding(pad, dp(9), pad, dp(9));
        arrangeButton.setPadding(pad, dp(9), pad, dp(9));
        int trayPad = compactControls ? 0 : dp(7);
        trayPill.setPadding(trayPad, 0, trayPad, 0);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int totalW = MeasureSpec.getSize(widthSpec);
        int totalH = MeasureSpec.getSize(heightSpec);
        int padX = dp(6);
        int slotH = Math.min(totalH, slotHeight);
        int slotHSpec = MeasureSpec.makeMeasureSpec(slotH, MeasureSpec.EXACTLY);
        int iconCount = row.getChildCount();
        int fixedControlsW = startWidth + 2 * actionWidth + 6 * dp(1)
                + (iconCount == 0 ? 0 : Math.max(1, dp(1)) + 2 * dp(4));
        int taskSlotW = taskWidth + 2 * dp(2);
        int margins = 2 * (padX + dp(4));
        int firstTask = iconCount == 0 ? 0 : taskSlotW;
        // Reserve both system buttons and the desktop sliver before measuring optional text.
        int trayMinimum = dp(38) + dp(3) + dp(PANEL_MIN_DP) + dp(2) + dp(12);
        int trayBudget = DesktopTaskbarLayout.trayBudget(totalW, margins, fixedControlsW, firstTask);
        setCompactControls(trayBudget < trayMinimum + 2 * dp(7));
        if (compactControls) {
            taskSlotW = dp(DesktopTaskbarLayout.COMPACT_TASK_DP) + 2 * dp(2);
            firstTask = iconCount == 0 ? 0 : taskSlotW;
            padX = dp(2);
            margins = 2 * padX + dp(4);
            fixedControlsW = 3 * dp(DesktopTaskbarLayout.COMPACT_BUTTON_DP) + 6 * dp(1);
            trayBudget = Math.max(trayMinimum,
                    DesktopTaskbarLayout.trayBudget(totalW, margins, fixedControlsW, firstTask));
        } else {
            trayMinimum += 2 * dp(7);
        }
        separator.setVisibility(!compactControls && iconCount > 0 ? VISIBLE : GONE);
        boolean wideClock = totalW >= dp(400);
        int clockLines = DesktopTaskbarLayout.clockLines(wideClock, slotH, clockTime.getLineHeight(),
                clockDate.getLineHeight(), dp(18));
        // Reuse the date line for the bell on narrow screens, keeping room for running apps.
        int direction = wideClock ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
        if (notifications.getOrientation() != direction) {
            notifications.setOrientation(direction);
            int pad = dp(wideClock ? 7 : 4);
            notifications.setPadding(pad, 0, pad, 0);
            clockBox.setPaddingRelative(0, 0, wideClock ? dp(6) : 0, 0);
        }
        int clockExtras = wideClock ? 2 * dp(7) + dp(6) + dp(18) : 2 * dp(4);
        boolean fitsTime = timeWidth + clockExtras <= trayBudget - trayMinimum + dp(PANEL_MIN_DP);
        clockBox.setVisibility(clockLines > 0 && fitsTime ? VISIBLE : GONE);
        clockDate.setVisibility(clockLines == 2 ? VISIBLE : GONE);
        batteryText.setVisibility(totalW >= dp(460) && batteryText.length() > 0 ? VISIBLE : GONE);

        // Measure the base system tray subgroup first without toggling extended views,
        // so narrow screens yield cleanly without redundant visibility churn or focus loss.
        systemTrayGroup.measure(MeasureSpec.makeMeasureSpec(trayBudget, MeasureSpec.AT_MOST), slotHSpec);
        int baseRightW = systemTrayGroup.getMeasuredWidth();
        int extraBudget = Math.max(0, trayBudget - baseRightW);
        int dividerTotalW = Math.max(1, dp(1)) + 2 * dp(3);
        int extBarW = desiredExtendedBarWidth();
        DesktopTaskbarLayout.ExtendedTrayFit extFit = DesktopTaskbarLayout.extendedTrayFit(
                extraBudget, DesktopTrayPolicy.showChevron(trayPrefs), dp(24), extBarW, dividerTotalW);
        int chevVis = extFit != DesktopTaskbarLayout.ExtendedTrayFit.HIDDEN ? VISIBLE : GONE;
        int barVis = extFit == DesktopTaskbarLayout.ExtendedTrayFit.FULL ? VISIBLE : GONE;
        if (trayChevron.getVisibility() != chevVis) trayChevron.setVisibility(chevVis);
        if (extendedBar.getVisibility() != barVis) extendedBar.setVisibility(barVis);
        if (trayDivider.getVisibility() != chevVis) trayDivider.setVisibility(chevVis);
        extendedBarCollapsed = barVis != VISIBLE;
        if (extendedBarCollapsed != lastReportedCollapsed) {
            if (!pendingCollapseReport) {
                pendingCollapseReport = true;
                post(reportCollapseChanged);
            }
        } else if (pendingCollapseReport) {
            removeCallbacks(reportCollapseChanged);
            pendingCollapseReport = false;
        }
        rightZone.measure(MeasureSpec.makeMeasureSpec(trayBudget, MeasureSpec.AT_MOST), slotHSpec);
        int rightW = rightZone.getMeasuredWidth();

        int leftBudget = DesktopTaskbarLayout.leftBudget(totalW, rightW, margins,
                fixedControlsW, taskSlotW, iconCount);
        int textBudget = leftBudget - 2 * dp(8) - dp(6) - dp(7);
        DesktopTaskbarLayout.Status status = DesktopTaskbarLayout.status(textBudget, slotH - dp(4),
                titleWidth, statusTitle.getLineHeight(), statusSub.getLineHeight(), countWidth, fullWidth);
        boolean showLeft = status != DesktopTaskbarLayout.Status.HIDDEN;
        leftZone.setVisibility(showLeft ? VISIBLE : GONE);
        int leftW = 0;
        if (showLeft) {
            statusSub.setVisibility(status == DesktopTaskbarLayout.Status.TITLE ? GONE : VISIBLE);
            String text = status == DesktopTaskbarLayout.Status.FULL ? fullText : countText;
            if (!text.contentEquals(statusSub.getText())) statusSub.setText(text);
            leftZone.measure(MeasureSpec.makeMeasureSpec(leftBudget, MeasureSpec.AT_MOST), slotHSpec);
            leftW = leftZone.getMeasuredWidth();
        }

        int maxSide = Math.max(leftW, rightW);
        int centeredBudget = totalW - 2 * (maxSide + padX + dp(4));
        int fullBudget = totalW - leftW - rightW - margins;
        int centerMax = Math.max(0, fullBudget);

        // Keep centerZone truly centered when space permits; yield cleanly if many apps are open.
        int desiredIconsW = iconCount * taskSlotW;
        int desiredCenterW = fixedControlsW + desiredIconsW;
        int centerBudget = desiredCenterW <= centeredBudget ? Math.max(0, centeredBudget) : centerMax;

        int scrollMaxW = Math.max(0, centerBudget - fixedControlsW);
        int taskMargins = 2 * dp(2);
        int slot = DesktopTaskbarLayout.taskSlot(scrollMaxW, iconCount, taskSlotW,
                dp(DesktopTaskbarLayout.COMPACT_TASK_DP) + taskMargins);
        setTaskWidth(slot - taskMargins);
        int viewport = DesktopTaskbarLayout.taskViewport(scrollMaxW, iconCount, slot);
        if (scroll.getLayoutParams().width != viewport) revealPending = true;
        scroll.getLayoutParams().width = viewport;
        centerZone.measure(MeasureSpec.makeMeasureSpec(centerBudget, MeasureSpec.AT_MOST), slotHSpec);
        menuAnchor.measure(MeasureSpec.makeMeasureSpec(MENU_ANCHOR_PX, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.max(1, totalH), MeasureSpec.EXACTLY));
        setMeasuredDimension(totalW, totalH);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int w = right - left;
        int h = bottom - top;
        int padX = dp(compactControls ? 2 : 6);
        int slotH = Math.min(h, slotHeight);
        int childTop = (h - slotH) / 2;

        int leftEnd = padX;
        if (leftZone.getVisibility() == VISIBLE) {
            int lw = leftZone.getMeasuredWidth();
            leftZone.layout(padX, childTop, padX + lw, childTop + slotH);
            leftEnd = padX + lw + dp(4);
        }

        int rw = rightZone.getMeasuredWidth();
        int rightStart = w - padX - rw;
        rightZone.layout(rightStart, childTop, w - padX, childTop + slotH);

        int cw = centerZone.getMeasuredWidth();
        int idealLeft = (w - cw) / 2;
        int minLeft = leftEnd;
        int maxLeft = Math.max(minLeft, rightStart - dp(4) - cw);
        int centerLeft = Math.max(minLeft, Math.min(idealLeft, maxLeft));
        centerZone.layout(centerLeft, childTop, centerLeft + cw, childTop + slotH);

        menuAnchorX = Math.max(0, Math.min(menuAnchorX, Math.max(0, w - MENU_ANCHOR_PX)));
        menuAnchor.layout(menuAnchorX, 0, menuAnchorX + MENU_ANCHOR_PX, Math.max(1, h));

        if (changed || revealPending) revealActive();
        revealPending = false;
    }

    private void revealActive() {
        if (active == null) return;
        int x = scroll.getScrollX();
        int start = active.getLeft() - dp(2), end = active.getRight() + dp(2);
        if (start < x) scroll.scrollTo(start, 0);
        else if (end > x + scroll.getWidth()) scroll.scrollTo(end - scroll.getWidth(), 0);
    }

    private void registerTrayMonitors() {
        Context ctx = getContext();
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            filter.addAction(Intent.ACTION_BATTERY_CHANGED);
            try {
                Intent sticky;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    sticky = ctx.registerReceiver(trayReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    sticky = ctx.registerReceiver(trayReceiver, filter);
                }
                receiverRegistered = true;
                if (sticky != null && Intent.ACTION_BATTERY_CHANGED.equals(sticky.getAction())) updateBattery(sticky);
            } catch (RuntimeException ignored) {
                receiverRegistered = false;
            }
        }
        if (networkCallback == null) {
            try {
                ConnectivityManager cm = connectivityManager != null
                        ? connectivityManager : ctx.getSystemService(ConnectivityManager.class);
                connectivityManager = cm;
                if (cm != null) {
                    ConnectivityManager.NetworkCallback candidate = new ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(Network network) { post(DesktopTaskbar.this::refreshNetworkNow); }
                        @Override public void onLost(Network network) { post(DesktopTaskbar.this::refreshNetworkNow); }
                        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                            post(() -> applyNetworkCapabilities(caps));
                        }
                    };
                    cm.registerDefaultNetworkCallback(candidate);
                    networkCallback = candidate;
                }
            } catch (RuntimeException ignored) {
                networkCallback = null;
            }
        }
        updateClock();
        refreshNetworkNow();
    }

    private void unregisterTrayMonitors() {
        removeCallbacks(nextMinute);
        if (receiverRegistered) {
            receiverRegistered = false;
            try {
                getContext().unregisterReceiver(trayReceiver);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (connectivityManager != null && networkCallback != null) {
            ConnectivityManager.NetworkCallback activeCallback = networkCallback;
            networkCallback = null;
            try {
                connectivityManager.unregisterNetworkCallback(activeCallback);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void updateClock() {
        // Some devices skip TIME_TICK. Schedule just the next wall-clock minute,
        // and realign on resume, visibility changes, or an explicit time change.
        removeCallbacks(nextMinute);
        long now = System.currentTimeMillis();
        long delay = DesktopTaskbarClock.nextDelayMs(trayActive, isAttachedToWindow(),
                isShown() && getWindowVisibility() == VISIBLE, now);
        if (delay < 0) return;
        clockSample.setTime(now);
        CharSequence time = DateFormat.format("HH:mm", clockSample);
        CharSequence date = DateFormat.format("M/d", clockSample);
        if (!time.equals(clockTime.getText())) {
            clockTime.setText(time);
            timeWidth = textWidth(clockTime, time.toString());
        }
        if (!date.equals(clockDate.getText())) clockDate.setText(date);
        postDelayed(nextMinute, delay);
    }

    private void updateBattery(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        if (level < 0 || scale <= 0) return;
        int pct = Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
        statusGlyphs.setBattery(pct, charging);
        String label = String.format(Locale.US, "%d%%", pct);
        if (!label.contentEquals(batteryText.getText())) {
            batteryText.setText(label);
        }
    }

    private void refreshNetworkNow() {
        try {
            ConnectivityManager cm = connectivityManager != null
                    ? connectivityManager : getContext().getSystemService(ConnectivityManager.class);
            if (cm == null) return;
            Network activeNet = cm.getActiveNetwork();
            applyNetworkCapabilities(activeNet == null ? null : cm.getNetworkCapabilities(activeNet));
        } catch (RuntimeException ignored) {
        }
    }

    private void applyNetworkCapabilities(NetworkCapabilities caps) {
        boolean wifi = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        boolean connected = caps != null && (wifi
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
        statusGlyphs.setNetwork(connected, wifi);
    }

    private ImageButton actionButton(WorkbenchIcon.Kind kind, String label, Runnable click) {
        ImageButton button = new ImageButton(getContext());
        button.setImageDrawable(new WorkbenchIcon(kind, WorkbenchUi.INK));
        button.setScaleType(ImageButton.ScaleType.FIT_CENTER);
        button.setBackground(WorkbenchUi.touch(getContext(), 0, 7));
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setOnClickListener(v -> click.run());
        return button;
    }

    private static LinearLayout.LayoutParams marginParams(int w, int h, int marginH) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.leftMargin = marginH;
        lp.rightMargin = marginH;
        return lp;
    }

    private int dp(float value) {
        return WorkbenchUi.dp(getContext(), value);
    }

    /** Transparent 2px anchor positioned at the right-click X coordinate for DockPopover. */
    private static final class MenuAnchor extends View {
        MenuAnchor(Context context) {
            super(context);
            setWillNotDraw(true);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    /** Windows 11 four-pane luminous blue Start button. */
    private final class StartButton extends View {
        private final SecondaryClick rightClick = new SecondaryClick();
        private final Paint logoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private LinearGradient shader;
        private int shaderSize = -1;

        StartButton(Context context) {
            super(context);
            setBackground(WorkbenchUi.touch(context, 0, 7));
            setFocusable(true);
            setContentDescription("开始菜单");
            setTooltipText("开始 · 长按或右键打开工作台菜单");
            setOnContextClickListener(v -> {
                if (rightClick.onContextClick() == Outcome.TRIGGER) actions.onWorkspaceMenu();
                return true;
            });
        }

        @SuppressLint("ClickableViewAccessibility") // Handles mouse/touchpad right-click without triggering click.
        @Override public boolean onTouchEvent(MotionEvent event) {
            Outcome outcome = switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> rightClick.onDown(
                        event.isButtonPressed(MotionEvent.BUTTON_SECONDARY),
                        event.isButtonPressed(MotionEvent.BUTTON_PRIMARY));
                case MotionEvent.ACTION_MOVE -> rightClick.onMove();
                case MotionEvent.ACTION_UP -> rightClick.onUp(
                        event.getX(), event.getY(), getWidth(), getHeight(),
                        (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0);
                case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> rightClick.onCancel();
                default -> Outcome.PASS;
            };
            if (outcome == Outcome.TRIGGER) {
                actions.onWorkspaceMenu();
                return true;
            }
            return outcome == Outcome.CONSUME || super.onTouchEvent(event);
        }

        @Override protected void onDetachedFromWindow() {
            rightClick.reset();
            super.onDetachedFromWindow();
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            shader = null;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float side = logoSize;
            float gap = dp(1.8f);
            float tile = (side - gap) * .5f;
            float r = dp(1.8f);
            float left = (getWidth() - side) * .5f;
            float top = (getHeight() - side) * .5f;
            int sizeKey = Math.round(side);
            if (shader == null || shaderSize != sizeKey) {
                shaderSize = sizeKey;
                shader = new LinearGradient(left, top, left + side, top + side,
                        new int[]{0xff7dd3fc, 0xff3b82f6, 0xff1d4ed8}, null, Shader.TileMode.CLAMP);
            }
            logoPaint.setShader(shader);
            canvas.drawRoundRect(left, top, left + tile, top + tile, r, r, logoPaint);
            canvas.drawRoundRect(left + tile + gap, top, left + side, top + tile, r, r, logoPaint);
            canvas.drawRoundRect(left, top + tile + gap, left + tile, top + side, r, r, logoPaint);
            canvas.drawRoundRect(left + tile + gap, top + tile + gap, left + side, top + side, r, r, logoPaint);
        }
    }

    /** Centered icon-only Win11 task slot with focused pill, running dot, and minimized dimming. */
    private final class TaskSlot extends View {
        private final SecondaryClick rightClick = new SecondaryClick();
        private final String id;
        private StageDock.Item shortcut;
        private Drawable source, icon;
        private String title = "";
        private boolean focused, minimized;

        TaskSlot(String id) {
            super(DesktopTaskbar.this.getContext());
            this.id = id;
            setBackground(WorkbenchUi.touch(getContext(), 0, 7));
            setFocusable(true);
            setOnClickListener(v -> {
                if (shortcut == null) actions.onSelectTask(this.id);
                else actions.onShortcut(shortcut);
            });
            setOnLongClickListener(v -> showActions());
            setOnContextClickListener(v -> {
                if (rightClick.onContextClick() == Outcome.TRIGGER) return showActions();
                return true;
            });
        }

        @SuppressLint("ClickableViewAccessibility") // Handles mouse/touchpad right-click without triggering click.
        @Override public boolean onTouchEvent(MotionEvent event) {
            Outcome outcome = switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> rightClick.onDown(
                        event.isButtonPressed(MotionEvent.BUTTON_SECONDARY),
                        event.isButtonPressed(MotionEvent.BUTTON_PRIMARY));
                case MotionEvent.ACTION_MOVE -> rightClick.onMove();
                case MotionEvent.ACTION_UP -> rightClick.onUp(
                        event.getX(), event.getY(), getWidth(), getHeight(),
                        (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0);
                case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> rightClick.onCancel();
                default -> Outcome.PASS;
            };
            if (outcome == Outcome.TRIGGER) {
                showActions();
                return true;
            }
            return outcome == Outcome.CONSUME || super.onTouchEvent(event);
        }

        @Override protected void onDetachedFromWindow() {
            rightClick.reset();
            super.onDetachedFromWindow();
        }

        private boolean showActions() {
            actions.onTaskMenu(id, shortcut, this);
            return true;
        }

        void bind(String label, Drawable drawable, boolean isFocused, boolean isMinimized) {
            String safeLabel = label == null ? "" : label;
            boolean first = getContentDescription() == null;
            boolean iconChanged = first || source != drawable;
            if (iconChanged) {
                source = drawable;
                Drawable.ConstantState state = drawable == null ? null : drawable.getConstantState();
                icon = state == null ? new WorkbenchIcon(WorkbenchIcon.Kind.MULTITASK, WorkbenchUi.MUTED)
                        : state.newDrawable(getResources()).mutate();
            }
            if (!iconChanged && title.equals(safeLabel) && focused == isFocused && minimized == isMinimized) return;
            title = safeLabel;
            focused = isFocused;
            minimized = isMinimized;
            setSelected(isFocused);
            String desc = safeLabel + (isMinimized ? "，已最小化，点按恢复"
                    : isFocused ? "，当前窗口，点按最小化" : "，点按置顶");
            setContentDescription((shortcut == null ? desc : safeLabel + "，已固定，点按打开") + "，长按或右键管理");
            setTooltipText(safeLabel);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (focused) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x20ffffff);
                rect.set(dp(1), dp(1), w - dp(1), h - dp(1));
                canvas.drawRoundRect(rect, dp(7), dp(7), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(.75f)));
                paint.setColor(0x26ffffff);
                canvas.drawRoundRect(rect, dp(7), dp(7), paint);
            }

            if (icon != null) {
                int side = taskIconSize;
                int ix = Math.round((w - side) * .5f);
                int iy = Math.round((h - side) * .5f) - dp(1.5f);
                icon.setAlpha(minimized ? 148 : 255);
                icon.setBounds(ix, iy, ix + side, iy + side);
                icon.draw(canvas);
            }

            if (shortcut != null) return;
            float cx = w * .5f;
            float indY = h - dp(3.5f);
            float indH = dp(2.4f);
            float halfW = focused ? dp(8f) : minimized ? dp(2.2f) : dp(3.5f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(focused ? WIN_BLUE : minimized ? 0x7094a3b8 : 0xc0dce4f0);
            rect.set(cx - halfW, indY - indH * .5f, cx + halfW, indY + indH * .5f);
            canvas.drawRoundRect(rect, indH * .5f, indH * .5f, paint);
        }
    }

    /** Crisp vector Wi-Fi + battery indicator for the Windows-style system tray. */
    private final class StatusGlyphs extends View {
        private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arc = new RectF();
        private final Path bolt = new Path();
        private boolean connected = true, wifi = true, charging;
        private int batteryPct = 100;

        StatusGlyphs(Context context) {
            super(context);
            glyphPaint.setStrokeCap(Paint.Cap.ROUND);
            glyphPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setNetwork(boolean isConnected, boolean isWifi) {
            if (connected == isConnected && wifi == isWifi) return;
            connected = isConnected;
            wifi = isWifi;
            invalidate();
        }

        void setBattery(int pct, boolean isCharging) {
            if (batteryPct == pct && charging == isCharging) return;
            batteryPct = pct;
            charging = isCharging;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float cy = getHeight() * .5f;
            // Wi-Fi / Network glyph on the left half
            float wx = dp(7.5f), wy = cy + dp(4.5f);
            glyphPaint.setStyle(Paint.Style.STROKE);
            glyphPaint.setStrokeWidth(dp(1.35f));
            glyphPaint.setColor(connected ? WorkbenchUi.INK : 0x66e0e4ea);
            if (wifi || !connected) {
                arc.set(wx - dp(6.2f), wy - dp(6.2f), wx + dp(6.2f), wy + dp(6.2f));
                c.drawArc(arc, -135, 90, false, glyphPaint);
                arc.set(wx - dp(3.6f), wy - dp(3.6f), wx + dp(3.6f), wy + dp(3.6f));
                c.drawArc(arc, -135, 90, false, glyphPaint);
                glyphPaint.setStyle(Paint.Style.FILL);
                c.drawCircle(wx, wy - dp(0.6f), dp(1.1f), glyphPaint);
                if (!connected) {
                    glyphPaint.setStyle(Paint.Style.STROKE);
                    glyphPaint.setColor(WorkbenchUi.DANGER);
                    c.drawLine(wx - dp(5), cy - dp(4), wx + dp(5), cy + dp(4), glyphPaint);
                }
            } else {
                // Cellular bars fallback when connected over mobile data
                float bx = dp(2.5f);
                for (int i = 0; i < 4; i++) {
                    float bh = dp(3 + i * 2);
                    c.drawLine(bx + i * dp(2.8f), wy, bx + i * dp(2.8f), wy - bh, glyphPaint);
                }
            }

            // Battery glyph on the right half
            float bl = dp(18.5f), bt = cy - dp(4.8f), bw = dp(15.5f), bh = dp(9.6f);
            glyphPaint.setStyle(Paint.Style.STROKE);
            glyphPaint.setStrokeWidth(dp(1.25f));
            glyphPaint.setColor(WorkbenchUi.INK);
            rect.set(bl, bt, bl + bw, bt + bh);
            c.drawRoundRect(rect, dp(2.2f), dp(2.2f), glyphPaint);
            // Positive terminal nub
            glyphPaint.setStyle(Paint.Style.FILL);
            c.drawRoundRect(bl + bw + dp(1.1f), cy - dp(2.1f), bl + bw + dp(2.6f), cy + dp(2.1f), dp(.8f), dp(.8f), glyphPaint);

            // Inner fill
            float pad = dp(2f);
            float fillMax = bw - pad * 2;
            float fillW = Math.max(dp(1.5f), fillMax * (batteryPct / 100f));
            int fillColor = charging ? WorkbenchUi.SUCCESS
                    : batteryPct <= 15 ? WorkbenchUi.DANGER
                    : batteryPct <= 30 ? 0xfff5b85c : WorkbenchUi.INK;
            glyphPaint.setColor(fillColor);
            c.drawRoundRect(bl + pad, bt + pad, bl + pad + fillW, bt + bh - pad, dp(1f), dp(1f), glyphPaint);

            if (charging) {
                float cx = bl + bw * .5f;
                bolt.rewind();
                bolt.moveTo(cx + dp(1f), bt + dp(1.4f));
                bolt.lineTo(cx - dp(2f), cy + dp(.3f));
                bolt.lineTo(cx + dp(.2f), cy + dp(.3f));
                bolt.lineTo(cx - dp(1f), bt + bh - dp(1.4f));
                bolt.lineTo(cx + dp(2f), cy - dp(.3f));
                bolt.lineTo(cx - dp(.2f), cy - dp(.3f));
                bolt.close();
                glyphPaint.setColor(Color.BLACK);
                c.drawPath(bolt, glyphPaint);
            }
        }
    }

    /** Frameless Bluetooth tray glyph with an optional emerald dot when peripherals are connected. */
    private final class BluetoothGlyphButton extends View {
        private final Paint btPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path btPath = new Path();
        private boolean connected;

        BluetoothGlyphButton(Context context) {
            super(context);
            setBackground(WorkbenchUi.touch(context, 0, 7));
            setFocusable(true);
            setContentDescription("蓝牙设备，点按打开系统蓝牙");
            setTooltipText("蓝牙 · 点按打开系统蓝牙");
            btPaint.setStrokeCap(Paint.Cap.ROUND);
            btPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setConnected(boolean isConnected) {
            if (connected == isConnected) return;
            connected = isConnected;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * .5f;
            float cy = getHeight() * .5f;
            float s = dp(13.5f) / 24f;
            canvas.save();
            canvas.translate(cx - 12f * s, cy - 12f * s);
            canvas.scale(s, s);
            btPaint.setStyle(Paint.Style.STROKE);
            btPaint.setStrokeWidth(2.1f);
            btPaint.setColor(connected ? WIN_BLUE : WorkbenchUi.MUTED);
            btPath.rewind();
            btPath.moveTo(7f, 7.5f);
            btPath.lineTo(16.5f, 16.5f);
            btPath.lineTo(12f, 21f);
            btPath.lineTo(12f, 3f);
            btPath.lineTo(16.5f, 7.5f);
            btPath.lineTo(7f, 16.5f);
            canvas.drawPath(btPath, btPaint);
            canvas.restore();

            if (connected) {
                btPaint.setStyle(Paint.Style.FILL);
                btPaint.setColor(WorkbenchUi.SUCCESS);
                canvas.drawCircle(cx + dp(6.2f), cy - dp(5.2f), dp(2.3f), btPaint);
            }
        }
    }

    /** Far-right Windows Show Desktop sliver. */
    private final class ShowDesktopSliver extends View {
        ShowDesktopSliver(Context context) {
            super(context);
            setBackground(WorkbenchUi.touch(context, 0, 4));
            setFocusable(true);
            setContentDescription("显示桌面");
            setTooltipText("显示桌面（一键最小化 / 还原）");
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x2effffff);
            float lineW = Math.max(1f, dp(1));
            float top = (getHeight() - dp(18)) * .5f;
            canvas.drawRect(0, top, lineW, top + dp(18), paint);
        }
    }
}
