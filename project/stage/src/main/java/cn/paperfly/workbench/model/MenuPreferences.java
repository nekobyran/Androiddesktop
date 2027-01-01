package cn.paperfly.workbench.model;

import java.util.Objects;

/** Global stage menu preferences shared across the current draft and saved recipes. */
public final class MenuPreferences {
    public enum OneStepTheme { WALNUT, SAGE_GREEN, CLASSIC_BLACK }
    public enum ScreenOnMode { PRIMARY, VISIBLE, ALWAYS }

    public static final MenuPreferences DEFAULT = new MenuPreferences(
            false, false, WorkspaceMode.DEFAULT, true, ScreenOnMode.PRIMARY, false,
            FloatingHubConfig.DEFAULT, AppPickerPreferences.DEFAULT);

    /** Normalized height from the lower safe edge, independent of orientation and screen pixels. */
    public record DockPosition(boolean right, int heightPermille) {
        public static final DockPosition DEFAULT = new DockPosition(false, 0);
        public DockPosition {
            if (heightPermille < 0 || heightPermille > 1000) throw new IllegalArgumentException("Invalid Dock height");
        }
    }
    public final DockPosition dockPosition;
    public final boolean parallelMenusPinned;
    public final MenuSlots slots;
    public final NotificationTargets notificationTargets;
    public final boolean railKeepActive;
    public final boolean workspaceFullscreen;
    public final WorkspaceMode workspaceMode;
    public final boolean parallelMode;
    public final boolean touchGesturesEnabled;
    public final ScreenOnMode screenOnMode;
    public final boolean powerOverlay;
    public final FloatingHubConfig floatingHub;
    public final AppPickerPreferences appPicker;
    /** Optional fixed startup workspace mode; {@code null} means follow the last used mode. */
    public final WorkspaceMode defaultWorkspaceMode;
    public final DeepPressDragConfig deepPressDrag;
    public final boolean hyperLandscapeVertical;
    public static final int MIN_ONE_STEP_SLOTS = 3;
    public static final int MAX_ONE_STEP_SLOTS = 5;
    /** Requested count, even while a compact display temporarily shows fewer slots. */
    public final int oneStepSideSlots;
    public final OneStepTheme oneStepTheme;
    public final WindowPreferences windows;

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           boolean parallelMode, boolean touchGesturesEnabled) {
        this(railKeepActive, workspaceFullscreen, WorkspaceMode.fromParallelFlag(parallelMode),
                touchGesturesEnabled, ScreenOnMode.PRIMARY, false, FloatingHubConfig.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           boolean parallelMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay) {
        this(railKeepActive, workspaceFullscreen, WorkspaceMode.fromParallelFlag(parallelMode),
                touchGesturesEnabled, screenOnMode, powerOverlay, FloatingHubConfig.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, DockPosition.DEFAULT, true);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay,
                           FloatingHubConfig floatingHub) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, DockPosition.DEFAULT, true, MenuSlots.DEFAULT, NotificationTargets.NONE,
                floatingHub, AppPickerPreferences.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay,
                           FloatingHubConfig floatingHub,
                           AppPickerPreferences appPicker) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, DockPosition.DEFAULT, true, MenuSlots.DEFAULT, NotificationTargets.NONE,
                floatingHub, appPicker);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, dockPosition, parallelMenusPinned, MenuSlots.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, dockPosition, parallelMenusPinned, slots, NotificationTargets.NONE,
                FloatingHubConfig.DEFAULT, AppPickerPreferences.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots, NotificationTargets notificationTargets) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                FloatingHubConfig.DEFAULT, AppPickerPreferences.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots, NotificationTargets notificationTargets,
                           FloatingHubConfig floatingHub) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                floatingHub, AppPickerPreferences.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots, NotificationTargets notificationTargets,
                           FloatingHubConfig floatingHub, AppPickerPreferences appPicker) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                floatingHub, appPicker, null);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots, NotificationTargets notificationTargets,
                           FloatingHubConfig floatingHub, AppPickerPreferences appPicker,
                           WorkspaceMode defaultWorkspaceMode) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                floatingHub, appPicker, defaultWorkspaceMode, DeepPressDragConfig.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots, NotificationTargets notificationTargets,
                           FloatingHubConfig floatingHub, AppPickerPreferences appPicker,
                           WorkspaceMode defaultWorkspaceMode, DeepPressDragConfig deepPressDrag) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode,
                powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, false, MIN_ONE_STEP_SLOTS, OneStepTheme.WALNUT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots, NotificationTargets notificationTargets,
                           FloatingHubConfig floatingHub, AppPickerPreferences appPicker,
                           WorkspaceMode defaultWorkspaceMode, DeepPressDragConfig deepPressDrag,
                           boolean hyperLandscapeVertical, int oneStepSideSlots, OneStepTheme oneStepTheme) {
        this(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode, powerOverlay,
                dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode,
                deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, WindowPreferences.DEFAULT);
    }

    public MenuPreferences(boolean railKeepActive, boolean workspaceFullscreen,
                           WorkspaceMode workspaceMode, boolean touchGesturesEnabled,
                           ScreenOnMode screenOnMode, boolean powerOverlay, DockPosition dockPosition,
                           boolean parallelMenusPinned, MenuSlots slots, NotificationTargets notificationTargets,
                           FloatingHubConfig floatingHub, AppPickerPreferences appPicker,
                           WorkspaceMode defaultWorkspaceMode, DeepPressDragConfig deepPressDrag,
                           boolean hyperLandscapeVertical, int oneStepSideSlots, OneStepTheme oneStepTheme,
                           WindowPreferences windows) {
        this.windows = Objects.requireNonNull(windows, "Invalid window preferences");
        if (oneStepSideSlots < MIN_ONE_STEP_SLOTS || oneStepSideSlots > MAX_ONE_STEP_SLOTS)
            throw new IllegalArgumentException("Invalid OneStep side slot count");
        this.oneStepSideSlots = oneStepSideSlots;
        this.oneStepTheme = Objects.requireNonNull(oneStepTheme, "Invalid OneStep theme");
        this.notificationTargets = Objects.requireNonNull(notificationTargets, "Invalid notification targets");
        this.dockPosition = Objects.requireNonNull(dockPosition, "Invalid Dock position");
        this.parallelMenusPinned = parallelMenusPinned;
        this.slots = Objects.requireNonNull(slots, "Invalid menu slots");
        this.railKeepActive = railKeepActive;
        this.workspaceFullscreen = workspaceFullscreen;
        this.workspaceMode = Objects.requireNonNull(workspaceMode, "Invalid workspace mode");
        this.parallelMode = this.workspaceMode == WorkspaceMode.PARALLEL;
        this.touchGesturesEnabled = touchGesturesEnabled;
        this.screenOnMode = Objects.requireNonNull(screenOnMode, "Invalid screenOnMode");
        this.powerOverlay = powerOverlay;
        this.floatingHub = Objects.requireNonNull(floatingHub, "Invalid floatingHub");
        this.appPicker = Objects.requireNonNull(appPicker, "Invalid appPicker");
        this.defaultWorkspaceMode = defaultWorkspaceMode;
        this.deepPressDrag = Objects.requireNonNull(deepPressDrag, "Invalid deepPressDrag");
        this.hyperLandscapeVertical = hyperLandscapeVertical;
    }

    /** Mode to use on a fresh workspace entry: fixed default when configured, otherwise the last active mode. */
    public WorkspaceMode effectiveInitialWorkspaceMode() {
        return defaultWorkspaceMode != null ? defaultWorkspaceMode : workspaceMode;
    }

    public MenuPreferences withRailKeepActive(boolean value) {
        return railKeepActive == value ? this
                : new MenuPreferences(value, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withWorkspaceFullscreen(boolean value) {
        return workspaceFullscreen == value ? this
                : new MenuPreferences(railKeepActive, value, workspaceMode, touchGesturesEnabled, screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withWorkspaceMode(WorkspaceMode value) {
        Objects.requireNonNull(value, "Invalid workspace mode");
        return workspaceMode == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, value, touchGesturesEnabled, screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withParallelMode(boolean value) {
        return withWorkspaceMode(WorkspaceMode.fromParallelFlag(value));
    }

    public MenuPreferences withTouchGesturesEnabled(boolean value) {
        return touchGesturesEnabled == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, value, screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withScreenOnMode(ScreenOnMode value) {
        Objects.requireNonNull(value, "Invalid screenOnMode");
        return screenOnMode == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, value, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withPowerOverlay(boolean value) {
        return powerOverlay == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode, value, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withDockPosition(DockPosition value) {
        Objects.requireNonNull(value, "Invalid Dock position");
        return dockPosition.equals(value) ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode, powerOverlay, value, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withParallelMenusPinned(boolean value) {
        return parallelMenusPinned == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode, powerOverlay, dockPosition, value, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withSlots(MenuSlots value) {
        Objects.requireNonNull(value, "Invalid menu slots");
        return slots.equals(value) ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled, screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, value, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withNotificationTargets(NotificationTargets value) {
        return notificationTargets.equals(value) ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, value, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withFloatingHub(FloatingHubConfig value) {
        Objects.requireNonNull(value, "Invalid floatingHub");
        return floatingHub.equals(value) ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, value, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withAppPicker(AppPickerPreferences value) {
        Objects.requireNonNull(value, "Invalid appPicker");
        return appPicker.equals(value) ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, value, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withDefaultWorkspaceMode(WorkspaceMode value) {
        return defaultWorkspaceMode == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, value, deepPressDrag, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withDeepPressDrag(DeepPressDragConfig value) {
        Objects.requireNonNull(value, "Invalid deepPressDrag");
        return deepPressDrag.equals(value) ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, value, hyperLandscapeVertical, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withOneStepTheme(OneStepTheme value) {
        return oneStepTheme == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                        floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical,
                        oneStepSideSlots, value, windows);
    }

    public MenuPreferences withOneStepSideSlots(int value) {
        return oneStepSideSlots == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                        floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical, value, oneStepTheme, windows);
    }

    public MenuPreferences withHyperLandscapeVertical(boolean value) {
        return hyperLandscapeVertical == value ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets, floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, value, oneStepSideSlots, oneStepTheme, windows);
    }

    public MenuPreferences withWindows(WindowPreferences value) {
        return windows.equals(value) ? this
                : new MenuPreferences(railKeepActive, workspaceFullscreen, workspaceMode, touchGesturesEnabled,
                        screenOnMode, powerOverlay, dockPosition, parallelMenusPinned, slots, notificationTargets,
                        floatingHub, appPicker, defaultWorkspaceMode, deepPressDrag, hyperLandscapeVertical,
                        oneStepSideSlots, oneStepTheme, value);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof MenuPreferences)) return false;
        MenuPreferences that = (MenuPreferences) other;
        return railKeepActive == that.railKeepActive
                && workspaceFullscreen == that.workspaceFullscreen
                && workspaceMode == that.workspaceMode
                && touchGesturesEnabled == that.touchGesturesEnabled
                && screenOnMode == that.screenOnMode
                && powerOverlay == that.powerOverlay
                && dockPosition.equals(that.dockPosition)
                && parallelMenusPinned == that.parallelMenusPinned
                && slots.equals(that.slots)
                && notificationTargets.equals(that.notificationTargets)
                && floatingHub.equals(that.floatingHub)
                && appPicker.equals(that.appPicker)
                && defaultWorkspaceMode == that.defaultWorkspaceMode
                && deepPressDrag.equals(that.deepPressDrag)
                && hyperLandscapeVertical == that.hyperLandscapeVertical
                && oneStepSideSlots == that.oneStepSideSlots
                && oneStepTheme == that.oneStepTheme
                && windows.equals(that.windows);
    }

    @Override
    public int hashCode() {
        int result = railKeepActive ? 1 : 0;
        result = 31 * result + (workspaceFullscreen ? 1 : 0);
        result = 31 * result + workspaceMode.hashCode();
        result = 31 * result + (touchGesturesEnabled ? 1 : 0);
        result = 31 * result + screenOnMode.hashCode();
        result = 31 * result + (powerOverlay ? 1 : 0);
        result = 31 * result + dockPosition.hashCode();
        result = 31 * result + (parallelMenusPinned ? 1 : 0);
        result = 31 * result + slots.hashCode();
        result = 31 * result + notificationTargets.hashCode();
        result = 31 * result + floatingHub.hashCode();
        result = 31 * result + appPicker.hashCode();
        result = 31 * result + Objects.hashCode(defaultWorkspaceMode);
        result = 31 * result + deepPressDrag.hashCode();
        result = 31 * result + (hyperLandscapeVertical ? 1 : 0);
        result = 31 * result + oneStepSideSlots;
        result = 31 * result + oneStepTheme.hashCode();
        return 31 * result + windows.hashCode();
    }
}
