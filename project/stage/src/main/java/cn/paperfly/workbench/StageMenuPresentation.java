package cn.paperfly.workbench;

import cn.paperfly.workbench.model.MenuPreferences.ScreenOnMode;
import cn.paperfly.workbench.model.MenuSlotAction;
import cn.paperfly.workbench.model.MenuSlots;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.WorkspaceStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Pure presentation model for the Stage Control Center menu and its Level-2 settings panel. */
final class StageMenuPresentation {
    static final int TWO_COLUMN_MIN_WIDTH_DP = 600;
    static final int TWO_COLUMN_MAX_HEIGHT_DP = 520;
    static final int AUTO_EXPAND_DIRECT_MIN_HEIGHT_DP = 820;

    enum Command {
        WORKSPACE_MODE,
        LAYOUT,
        SPLIT_CARD,
        SLICE_WINDOW,
        STAGE_ENLARGE,
        NEW_WINDOW,
        PARALLEL_PAIR_AXIS,
        HYPER_ARRANGE,
        SPATIAL_SETTINGS,
        DESKTOP_SETTINGS,
        OPEN_CANVAS_OVERVIEW,
        OPEN_CANVAS_LAYOUT,
        FOCUS_WORKBENCH,
        REVEAL_DOCK,
        HIDE_DOCK,
        REPLACE_TILE,
        OPEN_ON_PHYSICAL,
        BACK_APP,
        WORKSPACE_FULLSCREEN,
        PIN_PARALLEL_MENUS,
        RAIL_ACTIVITY,
        APPEARANCE,
        SCENE_PRESETS,
        TRANSFER_SHELF,
        KEEP_SCREEN_ON,
        POWER_OVERLAY,
        DOCK_VISIBLE,
        DOCK_SETTINGS,
        NOTIFICATION_ROUTING,
        FLOATING_HUB_SETTINGS,
        APP_COMBINATIONS,
        SHORTCUTS,
        EXTERNAL_DISPLAY,
        CUSTOMIZE_MENU,
        MORE_SETTINGS
    }

    enum RailPosition {
        TOP("顶部", "顶部栏"),
        BOTTOM("底部", "底部栏"),
        LEFT("左侧", "左侧栏"),
        RIGHT("右侧", "右侧栏"),
        HIDDEN("隐藏", "已隐藏");

        final String shortLabel;
        final String summaryLabel;

        RailPosition(String shortLabel, String summaryLabel) {
            this.shortLabel = shortLabel;
            this.summaryLabel = summaryLabel;
        }

        static List<RailPosition> options() {
            return Collections.unmodifiableList(Arrays.asList(TOP, BOTTOM, LEFT, RIGHT, HIDDEN));
        }

        static RailPosition resolve(WorkspaceStyle style, boolean phonePortrait) {
            WorkspaceStyle s = style == null ? WorkspaceStyle.DEFAULT : style;
            if (s.railHidden) return HIDDEN;
            WorkspaceStyle.RailEdge edge = s.edgeFor(phonePortrait);
            if (edge == WorkspaceStyle.RailEdge.TOP) return TOP;
            if (edge == WorkspaceStyle.RailEdge.BOTTOM) return BOTTOM;
            return s.railRight ? RIGHT : LEFT;
        }

        static WorkspaceStyle apply(WorkspaceStyle style, RailPosition target, boolean phonePortrait) {
            WorkspaceStyle s = style == null ? WorkspaceStyle.DEFAULT : style;
            if (target == null) return s;
            if (target == HIDDEN) return s.withRailHidden(true);
            WorkspaceStyle.RailEdge edge = switch (target) {
                case TOP -> WorkspaceStyle.RailEdge.TOP;
                case BOTTOM -> WorkspaceStyle.RailEdge.BOTTOM;
                default -> WorkspaceStyle.RailEdge.SIDE;
            };
            boolean right = edge == WorkspaceStyle.RailEdge.SIDE ? target == RIGHT : s.railRight;
            return s.withRailPosition(false, phonePortrait ? edge : s.phonePortraitEdge,
                    right, phonePortrait ? s.railEdge : edge);
        }
    }

    enum DirectTab {
        RAIL("应用栏"),
        PRIMARY("主窗");

        final String label;

        DirectTab(String label) {
            this.label = label;
        }
    }

    enum CardStyleOption {
        DEFAULT(WorkspaceStyle.CARDS_DEFAULT, "默认"),
        COMPACT(WorkspaceStyle.CARDS_COMPACT, "紧凑"),
        ICONS(WorkspaceStyle.CARDS_ICONS, "仅图标"),
        CUSTOM(WorkspaceStyle.CARDS_CUSTOM, "自定义");

        final int mode;
        final String label;

        CardStyleOption(int mode, String label) {
            this.mode = mode;
            this.label = label;
        }

        static CardStyleOption resolve(int cardMode) {
            for (CardStyleOption opt : values()) {
                if (opt.mode == cardMode) return opt;
            }
            return DEFAULT;
        }
    }

    enum RailTiltOption {
        TILTED(false, "3D 倾斜"),
        FLAT(true, "平面平放");

        final boolean flat;
        final String label;

        RailTiltOption(boolean flat, String label) {
            this.flat = flat;
            this.label = label;
        }

        static RailTiltOption resolve(boolean flatRail) {
            return flatRail ? FLAT : TILTED;
        }
    }

    /** Pure primary window aspect-ratio presets (fullscreen is toggled independently via the dedicated toggle). */
    enum AspectOption {
        AUTO(0f, "自动", "自动适配"),
        RATIO_16_9(16f / 9f, "16:9", "16:9 横向居中"),
        RATIO_9_16(9f / 16f, "9:16", "9:16 竖向居中"),
        RATIO_16_10(1.6f, "16:10", "16:10 居中"),
        RATIO_4_3(4f / 3f, "4:3", "4:3 居中"),
        RATIO_1_1(1f, "1:1", "1:1 居中");

        final float ratio;
        final String label;
        final String summary;

        AspectOption(float ratio, String label, String summary) {
            this.ratio = ratio;
            this.label = label;
            this.summary = summary;
        }

        static AspectOption resolve(float aspectRatio) {
            for (AspectOption opt : values()) {
                if (Math.abs(opt.ratio - aspectRatio) < .01f) return opt;
            }
            return AUTO;
        }

        static AspectOption resolve(float aspectRatio, boolean ignoredFullscreen) {
            return resolve(aspectRatio);
        }
    }

    /** Only the main menu needs live layout details. The settings panel shares its command list. */
    record LayoutInfo(int count, boolean landscape, boolean verticalRibbon) {
        static final LayoutInfo UNKNOWN = new LayoutInfo(0, false, false);

        String modeHint(WorkspaceMode mode) {
            return switch (mode) {
                case STAGE -> "侧栏切换，主窗聚焦";
                case PARALLEL -> "多个应用同屏操作";
                case WORKBENCH_WINDOWS -> landscape && verticalRibbon ? "上下滑动切换窗口" : "左右滑动切换窗口";
                case OPEN_CANVAS -> "轻点露边切换窗口";
                case ONE_STEP -> "顶栏快启，侧窗切换";
                case SPATIAL_CANVAS -> "双指漫游与缩放";
                case PC_DESKTOP -> "拖动标题栏移动窗口";
            };
        }

        String ribbonHint() {
            if (landscape) return "左右连排 · 上下连排";
            if (count == 1) return "添加第二个应用";
            return count > 2 ? "恢复列宽 · 平铺适屏" : "添加应用 · 恢复窗宽";
        }

        String canvasHint() {
            return switch (count) {
                case 1 -> "大窗与空位";
                case 2 -> "大窗露边 · 双窗分屏";
                default -> "大窗露边 · 全景三格";
            };
        }
    }

    static final class Row {
        private static final int ON_ACCENT = WorkbenchUi.ON_ACCENT;
        static final int WARN_BORDER = 0x5cf5b85c;

        final Command command;
        final String label;
        final String badge;
        final String subtitle;
        final boolean toggle;
        final boolean checked;
        final boolean enabled;
        final boolean warmHint;
        final int slotIndex;

        Row(Command command, String label, boolean toggle, boolean checked) {
            this(command, label, null, null, toggle, checked, true, false, -1);
        }

        Row(Command command, String label, boolean toggle, boolean checked, boolean enabled) {
            this(command, label, null, null, toggle, checked, enabled, false, -1);
        }

        Row(Command command, String label, String badge, String subtitle,
            boolean toggle, boolean checked, boolean enabled, boolean warmHint) {
            this(command, label, badge, subtitle, toggle, checked, enabled, warmHint, -1);
        }

        Row(Command command, String label, String badge, String subtitle,
            boolean toggle, boolean checked, boolean enabled, boolean warmHint, int slotIndex) {
            this.command = command;
            this.label = label;
            this.badge = badge;
            this.subtitle = subtitle;
            this.toggle = toggle;
            this.checked = checked;
            this.enabled = enabled;
            this.warmHint = warmHint;
            this.slotIndex = slotIndex;
        }

        Row withSlotIndex(int index) {
            return new Row(command, label, badge, subtitle, toggle, checked, enabled, warmHint, index);
        }

        boolean isFloatingDock() { return command == Command.HIDE_DOCK || command == Command.REVEAL_DOCK; }
        boolean accentBackground() { return toggle && checked && enabled; }
        int backgroundColor() { return accentBackground() ? WorkbenchUi.ACCENT : WorkbenchUi.TILE; }
        int borderColor() {
            if (accentBackground()) return 0x66ffffff;
            if (warmHint && enabled) return WARN_BORDER;
            return WorkbenchUi.LINE;
        }
        int iconColor() { return accentBackground() ? ON_ACCENT : WorkbenchUi.ACCENT; }
        int labelColor() { return accentBackground() ? ON_ACCENT : WorkbenchUi.INK; }
        int subtitleColor() { return accentBackground() ? 0xc0121418 : WorkbenchUi.MUTED_READABLE; }
        int badgeFillColor() { return accentBackground() ? 0x1c121418 : 0x1cffffff; }
        int badgeTextColor() { return accentBackground() ? ON_ACCENT : (warmHint ? 0xfff6c76d : WorkbenchUi.MUTED_READABLE); }

        String contentDescription(String description) {
            String detail = description != null && !description.isEmpty() ? description : (subtitle != null ? subtitle : "");
            return label + "，" + (toggle ? (checked ? "已开启" : "已关闭") + "，" : "") + detail;
        }
    }

    /** Phone landscape and other short-wide viewports switch to a balanced two-column control center. */
    static boolean useTwoColumnLayout(int usableWidthDp, int usableHeightDp) {
        return usableWidthDp >= TWO_COLUMN_MIN_WIDTH_DP && usableHeightDp < TWO_COLUMN_MAX_HEIGHT_DP;
    }

    /** Reserve room for All Settings below the expanded rail controls on short phones. */
    static boolean useCompactSpacing(int usableHeightDp, boolean twoColumn, boolean directControls) {
        return twoColumn || (directControls && usableHeightDp > 0 && usableHeightDp < 850);
    }

    /** Expand the Rail direct controls by default in normal single-column menus; stay compact in short landscape two-column. */
    static boolean shouldAutoExpandDirectControls(int usableHeightDp, boolean twoColumn) {
        return !twoColumn;
    }

    private final WorkspaceMode mode;
    private final boolean hasApp;
    private final boolean fullscreen;
    private final boolean stageEnlarged;
    private final boolean supportsTopRail;
    private final boolean customHeroEditable;
    private final RailPosition railPosition;
    private final List<RailPosition> availableRailPositions;
    private final CardStyleOption cardStyle;
    private final RailTiltOption railTilt;
    private final AspectOption aspectOption;
    private final Row modeRow;
    private final List<Row> heroRows;
    private final List<Row> modeActionRows;
    private final List<Row> windowActionRows;
    private final List<Row> quickActionRows;
    private final Row moreEntryRow;
    private final List<Row> moreRows;

    StageMenuPresentation(boolean hasApp, boolean multiMember, boolean fullscreen, boolean railActive) {
        this(hasApp, multiMember, fullscreen, railActive, PlatformCapabilities.ANDROID_11, true, WorkspaceMode.STAGE,
                false, ScreenOnMode.PRIMARY, false, true, WorkspaceStyle.DEFAULT, false, MenuSlots.DEFAULT, true);
    }

    StageMenuPresentation(boolean hasApp, boolean multiMember, boolean fullscreen, boolean railActive,
                          int sdkInt, boolean cardCommands, WorkspaceMode mode,
                          boolean showPairAxis, ScreenOnMode screenOnMode, boolean powerOverlay,
                          boolean parallelMenusPinned, WorkspaceStyle style, boolean supportsTopRail) {
        this(hasApp, multiMember, fullscreen, railActive, sdkInt, cardCommands, mode,
                showPairAxis, screenOnMode, powerOverlay, parallelMenusPinned, style, supportsTopRail,
                MenuSlots.DEFAULT, true);
    }

    StageMenuPresentation(boolean hasApp, boolean multiMember, boolean fullscreen, boolean railActive,
                          int sdkInt, boolean cardCommands, WorkspaceMode mode,
                          boolean showPairAxis, ScreenOnMode screenOnMode, boolean powerOverlay,
                          boolean parallelMenusPinned, WorkspaceStyle style, boolean supportsTopRail,
                          MenuSlots slots, boolean dockVisible) {
        this(hasApp, multiMember, fullscreen, railActive, sdkInt, cardCommands, mode,
                showPairAxis, screenOnMode, powerOverlay, parallelMenusPinned, style, supportsTopRail,
                slots, dockVisible, false);
    }

    StageMenuPresentation(boolean hasApp, boolean multiMember, boolean fullscreen, boolean railActive,
                          int sdkInt, boolean cardCommands, WorkspaceMode mode,
                          boolean showPairAxis, ScreenOnMode screenOnMode, boolean powerOverlay,
                          boolean parallelMenusPinned, WorkspaceStyle style, boolean supportsTopRail,
                          MenuSlots slots, boolean dockVisible, boolean stageEnlarged) {
        this(hasApp, multiMember, fullscreen, railActive, sdkInt, cardCommands, mode,
                showPairAxis, screenOnMode, powerOverlay, parallelMenusPinned, style, supportsTopRail,
                slots, dockVisible, stageEnlarged, LayoutInfo.UNKNOWN);
    }

    StageMenuPresentation(boolean hasApp, boolean multiMember, boolean fullscreen, boolean railActive,
                          int sdkInt, boolean cardCommands, WorkspaceMode mode,
                          boolean showPairAxis, ScreenOnMode screenOnMode, boolean powerOverlay,
                          boolean parallelMenusPinned, WorkspaceStyle style, boolean supportsTopRail,
                          MenuSlots slots, boolean dockVisible, boolean stageEnlarged, LayoutInfo layout) {
        this(hasApp, multiMember, fullscreen, railActive, sdkInt, cardCommands, mode,
                showPairAxis, screenOnMode, powerOverlay, parallelMenusPinned, style, supportsTopRail,
                slots, dockVisible, stageEnlarged, layout,
                mode == WorkspaceMode.STAGE && dockVisible && !fullscreen && !stageEnlarged);
    }

    StageMenuPresentation(boolean hasApp, boolean multiMember, boolean fullscreen, boolean railActive,
                          int sdkInt, boolean cardCommands, WorkspaceMode mode,
                          boolean showPairAxis, ScreenOnMode screenOnMode, boolean powerOverlay,
                          boolean parallelMenusPinned, WorkspaceStyle style, boolean supportsTopRail,
                          MenuSlots slots, boolean dockVisible, boolean stageEnlarged, LayoutInfo layout,
                          boolean persistentDockActive) {
        boolean canReturnToPhysical = PlatformCapabilities.supportsWindowTransactions(sdkInt);
        this.mode = mode == null ? WorkspaceMode.DEFAULT : mode;
        this.hasApp = hasApp;
        this.fullscreen = fullscreen;
        this.stageEnlarged = this.mode == WorkspaceMode.STAGE && stageEnlarged;
        this.supportsTopRail = supportsTopRail;
        WorkspaceStyle resolvedStyle = style == null ? WorkspaceStyle.DEFAULT : style;
        MenuSlots resolvedSlots = slots == null ? MenuSlots.DEFAULT : slots;
        WorkspaceModeSpec spec = WorkspaceModeSpec.of(this.mode);
        boolean nonStage = this.mode != WorkspaceMode.STAGE;
        boolean parallel = this.mode == WorkspaceMode.PARALLEL;
        boolean customHeroMode = this.mode == WorkspaceMode.STAGE || parallel;
        // The taskbar menu grows upward. Reserve the controls while its front window
        // loads, so 'Switch mode' never moves into the location of a physical return.
        boolean pendingDesktop = this.mode == WorkspaceMode.PC_DESKTOP && !hasApp && layout.count() > 0;
        this.customHeroEditable = customHeroMode;

        this.railPosition = RailPosition.resolve(resolvedStyle, supportsTopRail);
        this.availableRailPositions = RailPosition.options();
        this.cardStyle = CardStyleOption.resolve(resolvedStyle.cardMode);
        this.railTilt = RailTiltOption.resolve(resolvedStyle.flatRail);
        this.aspectOption = AspectOption.resolve(resolvedStyle.aspectRatio);

        this.modeRow = new Row(Command.WORKSPACE_MODE, spec.label, "切换模式", layout.modeHint(this.mode),
                false, nonStage, true, false);

        Set<MenuSlotAction> heroActions = EnumSet.noneOf(MenuSlotAction.class);
        List<Row> heroes = new ArrayList<>();
        if (customHeroMode) {
            for (int i = 0; i < 2; i++) {
                MenuSlotAction action = parallel ? resolvedSlots.parallelHero(i) : resolvedSlots.stageHero(i);
                if (!StageMenuCustomization.isSupportedOnSdk(action, sdkInt)) continue;
                Row hero = buildHeroRow(action, i, hasApp, multiMember, fullscreen, railActive, sdkInt,
                        cardCommands, parallel, screenOnMode, powerOverlay, parallelMenusPinned, dockVisible,
                        this.stageEnlarged, persistentDockActive);
                if (hero != null) {
                    heroes.add(hero);
                    heroActions.add(action);
                }
            }
        } else if (this.mode == WorkspaceMode.PC_DESKTOP) {
            if (hasApp || pendingDesktop) {
                heroes.add(new Row(Command.DESKTOP_SETTINGS, "排列窗口", null,
                        hasApp ? "平铺、层叠或重载画面" : "当前窗口尚未就绪", false, false, hasApp, false));
            }
        } else {
            heroes.add(fullscreenRow(fullscreen, hasApp, true, spec.fullscreenLabel));
            switch (this.mode) {
                case WORKBENCH_WINDOWS -> heroes.add(new Row(Command.HYPER_ARRANGE, "整理连排", null,
                        hasApp ? layout.ribbonHint() : "打开应用后可整理", false, false, hasApp, false));
                case OPEN_CANVAS -> heroes.add(new Row(Command.OPEN_CANVAS_LAYOUT, "全景排布", null,
                        hasApp ? layout.canvasHint() : "打开应用后可排布", false, false, hasApp, false));
                case SPATIAL_CANVAS -> heroes.add(new Row(Command.SPATIAL_SETTINGS,
                        WorkspaceModeSpec.SPATIAL_LABEL + "设置", null, "体感 · 缩放 · 小地图", false, false, true, false));
                case ONE_STEP -> heroes.add(railActivityRow(railActive, false, sdkInt));
            }
        }
        this.heroRows = Collections.unmodifiableList(heroes);

        List<Row> modeActions = new ArrayList<>();
        List<Row> windowActions = new ArrayList<>();
        if (hasApp && (parallel || this.mode == WorkspaceMode.OPEN_CANVAS)) {
            if (showPairAxis) {
                modeActions.add(parallel
                        ? new Row(Command.PARALLEL_PAIR_AXIS, "多窗布局", false, false)
                        : new Row(Command.OPEN_CANVAS_OVERVIEW, "全景总览", false, false));
            }
            // A single tile needs no separate full-width row for its replace action.
            (showPairAxis ? modeActions : windowActions).add(new Row(Command.REPLACE_TILE, "替换此格", false, false));
        }
        this.modeActionRows = Collections.unmodifiableList(modeActions);

        if (hasApp && cardCommands && spec.supportsCardCommands) {
            windowActions.add(multiMember
                    ? new Row(Command.LAYOUT, "分屏与布局", null, "分屏 / 自由", false, false, true, false)
                    : new Row(Command.SPLIT_CARD, "分屏卡片", null, "合并应用", false, false, true, false));
        }
        if (hasApp && this.mode == WorkspaceMode.SPATIAL_CANVAS) {
            windowActions.add(new Row(Command.SLICE_WINDOW, "自由拼装", null, "框选局部画面", false, false, true, false));
        }
        boolean unifiedDock = this.mode != WorkspaceMode.ONE_STEP && this.mode != WorkspaceMode.PC_DESKTOP;
        boolean showFloatingDockAction = unifiedDock && !heroActions.contains(MenuSlotAction.DOCK_VISIBLE)
                && (spec.usesFloatingControls ? !persistentDockActive : !persistentDockActive);
        if (showFloatingDockAction) {
            windowActions.add(floatingDockRow(dockVisible, -1));
        }
        if (hasApp || pendingDesktop) {
            if (spec.usesFloatingControls && this.mode != WorkspaceMode.WORKBENCH_WINDOWS) {
                windowActions.add(new Row(Command.FOCUS_WORKBENCH, "切回台前", null, "聚焦此应用", false, false, hasApp, false));
            }
            if (this.mode == WorkspaceMode.STAGE) {
                windowActions.add(stageEnlargeRow(resolvedStyle, fullscreen, this.stageEnlarged));
            }
            if (!heroActions.contains(MenuSlotAction.OPEN_ON_PHYSICAL) && canReturnToPhysical) {
                windowActions.add(new Row(Command.OPEN_ON_PHYSICAL, "切回原屏", null, "移回物理主屏", false, false, hasApp, false));
            } else if (!multiMember && cardCommands && spec.supportsCardCommands) {
                windowActions.add(new Row(Command.NEW_WINDOW, "多开窗口", null, "新建同应用窗", false, false, true, false));
            }
        }
        this.windowActionRows = Collections.unmodifiableList(windowActions);

        // Stable 2x2 workspace grid: never collapses to 3 asymmetrical tiles when hero cards are customized.
        List<Row> quick = new ArrayList<>();
        quick.add(new Row(Command.APP_COMBINATIONS, "应用组合", null, "一键切换名单", false, false, true, false));
        quick.add(new Row(Command.SCENE_PRESETS, "场景预设", null, "挂机 / 追剧", false, false, true, false));
        quick.add(new Row(Command.TRANSFER_SHELF, "暂存架", null, "跨窗拖传中转", false, false, true, false));
        quick.add(appearanceRow());
        this.quickActionRows = Collections.unmodifiableList(quick);

        // Level-2 "All Workspace Settings" panel rows.
        List<Row> more = new ArrayList<>();
        if (customHeroMode) {
            more.add(new Row(Command.CUSTOMIZE_MENU, "主菜单顶部大卡", null, "自定义控制中心顶部 2 张大卡", false, false, true, false));
            List<MenuSlotAction> reachable = parallel
                    ? Arrays.asList(
                            MenuSlotAction.WORKSPACE_FULLSCREEN,
                            MenuSlotAction.PIN_PARALLEL_MENUS,
                            MenuSlotAction.OPEN_ON_PHYSICAL,
                            MenuSlotAction.DOCK_SETTINGS,
                            MenuSlotAction.KEEP_SCREEN_ON,
                            MenuSlotAction.POWER_OVERLAY,
                            MenuSlotAction.SHORTCUTS)
                    : Arrays.asList(
                            MenuSlotAction.WORKSPACE_FULLSCREEN,
                            MenuSlotAction.RAIL_ACTIVITY,
                            MenuSlotAction.OPEN_ON_PHYSICAL,
                            MenuSlotAction.NEW_WINDOW,
                            MenuSlotAction.DOCK_SETTINGS,
                            MenuSlotAction.KEEP_SCREEN_ON,
                            MenuSlotAction.POWER_OVERLAY,
                            MenuSlotAction.SHORTCUTS);
            for (MenuSlotAction action : reachable) {
                if (heroActions.contains(action)) continue;
                Row fallback = buildMoreRow(action, hasApp, multiMember, fullscreen, railActive, sdkInt,
                        cardCommands, parallel, canReturnToPhysical, screenOnMode, powerOverlay, parallelMenusPinned);
                if (fallback != null) more.add(fallback);
                if (action == MenuSlotAction.DOCK_SETTINGS) {
                    more.add(floatingHubRow());
                }
            }
            if (!containsCommand(more, Command.FLOATING_HUB_SETTINGS)) {
                more.add(floatingHubRow());
            }
            more.add(externalDisplayRow());
        } else {
            if (hasApp && canReturnToPhysical) {
                more.add(new Row(Command.OPEN_ON_PHYSICAL, "切回物理原屏", null, "将当前应用移回物理主屏继续使用", false, false, true, false));
            }
            if (hasApp && !multiMember && cardCommands && spec.supportsCardCommands) {
                more.add(new Row(Command.NEW_WINDOW, "多开同应用窗口", null, "独立新建一个同应用窗口", false, false, true, false));
            }
            more.add(externalDisplayRow());
            more.add(new Row(Command.DOCK_SETTINGS, "底部 Dock 栏", null, "常驻、跟随胶囊与固定应用", false, false, true, false));
            more.add(floatingHubRow());
            more.add(new Row(Command.KEEP_SCREEN_ON, "息屏策略", null, screenOnLabel(screenOnMode, sdkInt), false, false, true, false));
            more.add(new Row(Command.POWER_OVERLAY, "功耗悬浮胶囊", null, "在角落悬浮显示实时功耗与温度", true, powerOverlay, true, false));
            more.add(new Row(Command.SHORTCUTS, "手势与快捷键", null, "查看多指手势与键盘操作方式", false, false, true, false));
        }
        if (sdkInt >= 31) {
            more.add(new Row(Command.NOTIFICATION_ROUTING, "通知跳转", null,
                    "点系统通知直接回到工作台对应窗口", false, false, true, false));
        }
        this.moreRows = Collections.unmodifiableList(more);
        this.moreEntryRow = new Row(Command.MORE_SETTINGS, "全部工作台设置", null, moreSummary(more), false, false, true, false);
    }

    private static Row floatingHubRow() {
        return new Row(Command.FLOATING_HUB_SETTINGS, "悬浮控制胶囊", null,
                "屏幕边缘 / 侧栏顶部 1~4 个外露快捷按钮", false, false, true, false);
    }

    private static boolean containsCommand(List<Row> rows, Command command) {
        for (Row row : rows) {
            if (row.command == command) return true;
        }
        return false;
    }

    private static Row appearanceRow() {
        return new Row(Command.APPEARANCE, "背景与输入", null, "壁纸 · 键盘兼容",
                false, false, true, false);
    }

    private static Row externalDisplayRow() {
        return new Row(Command.EXTERNAL_DISPLAY, "外接显示器", null, "扩展大屏、伴侣触控板与缩放",
                false, false, true, false);
    }

    private static Row buildHeroRow(MenuSlotAction action, int slotIndex, boolean hasApp, boolean multiMember,
                                    boolean fullscreen, boolean railActive, int sdkInt, boolean cardCommands,
                                    boolean parallelMode, ScreenOnMode screenOnMode, boolean powerOverlay,
                                    boolean parallelMenusPinned, boolean dockVisible, boolean stageEnlarged,
                                    boolean persistentDockActive) {
        switch (action) {
            case OPEN_ON_PHYSICAL:
                return new Row(Command.OPEN_ON_PHYSICAL, "切回原屏", null,
                        hasApp ? "当前应用移至物理主屏" : "打开应用后可切回原屏",
                        false, false, hasApp, false, slotIndex);
            case RAIL_ACTIVITY:
                return railActivityRow(railActive, parallelMode, sdkInt).withSlotIndex(slotIndex);
            case WORKSPACE_FULLSCREEN:
                return fullscreenRow(fullscreen, hasApp, parallelMode).withSlotIndex(slotIndex);
            case PIN_PARALLEL_MENUS:
                return parallelMenusRow(parallelMenusPinned).withSlotIndex(slotIndex);
            case DOCK_VISIBLE:
                return persistentDockActive
                        ? persistentDockHeroRow().withSlotIndex(slotIndex)
                        : floatingDockRow(dockVisible, slotIndex);
            case POWER_OVERLAY:
                return powerOverlayRow(powerOverlay).withSlotIndex(slotIndex);
            case KEEP_SCREEN_ON:
                boolean always = screenOnMode == ScreenOnMode.ALWAYS;
                return new Row(Command.KEEP_SCREEN_ON, "息屏策略", always ? "常亮" : "自动",
                        screenOnLabel(screenOnMode, sdkInt), true, always, true, false, slotIndex);
            case SPLIT_OR_LAYOUT:
                boolean splitEnabled = hasApp && cardCommands && !parallelMode;
                if (multiMember && splitEnabled) {
                    return new Row(Command.LAYOUT, "分屏与布局", null, "分屏 / 自由窗口",
                            false, false, true, false, slotIndex);
                }
                return new Row(Command.SPLIT_CARD, "分屏卡片", null,
                        splitEnabled ? "合并其他应用到主卡" : "打开应用后可分屏",
                        false, false, splitEnabled, false, slotIndex);
            case NEW_WINDOW:
                boolean newWindowEnabled = hasApp && !multiMember && cardCommands && !parallelMode;
                String newWindowSub = !hasApp ? "打开应用后可多开" : (multiMember ? "单应用卡片可用" : "独立新建同应用窗口");
                return new Row(Command.NEW_WINDOW, "多开窗口", null, newWindowSub,
                        false, false, newWindowEnabled, false, slotIndex);
            case APP_COMBINATIONS:
                return new Row(Command.APP_COMBINATIONS, "应用组合", null, "一键切换已保存组合",
                        false, false, true, false, slotIndex);
            case APPEARANCE:
                return appearanceRow().withSlotIndex(slotIndex);
            case DOCK_SETTINGS:
                return new Row(Command.DOCK_SETTINGS, "Dock 设置", null, "常驻、跟随胶囊与固定",
                        false, false, true, false, slotIndex);
            case SHORTCUTS:
                return new Row(Command.SHORTCUTS, "手势与快捷键", null, "多指手势与键盘操作",
                        false, false, true, false, slotIndex);
            default:
                return null;
        }
    }

    private static Row buildMoreRow(MenuSlotAction action, boolean hasApp, boolean multiMember,
                                    boolean fullscreen, boolean railActive, int sdkInt, boolean cardCommands,
                                    boolean parallelMode, boolean canReturnToPhysical, ScreenOnMode screenOnMode,
                                    boolean powerOverlay, boolean parallelMenusPinned) {
        switch (action) {
            case OPEN_ON_PHYSICAL:
                if (!hasApp || !canReturnToPhysical) return null;
                return new Row(Command.OPEN_ON_PHYSICAL, "切回物理原屏", null, "将当前应用移回物理主屏继续使用",
                        false, false, true, false);
            case RAIL_ACTIVITY:
                boolean editable = PlatformCapabilities.isRailActivityEditable(parallelMode, sdkInt);
                return new Row(Command.RAIL_ACTIVITY, "应用栏保持活跃", null,
                        editable ? (railActive ? "实时运行中 · 耗电略增" : "退栏自动暂停 · 开启后实时运行") : "当前系统保持实时运行",
                        true, railActive, editable, false);
            case WORKSPACE_FULLSCREEN:
                if (!hasApp && !fullscreen) return null;
                return new Row(Command.WORKSPACE_FULLSCREEN, parallelMode ? "沉浸全屏" : "工作台全屏", null,
                        fullscreenDescription(fullscreen),
                        true, fullscreen, true, false);
            case PIN_PARALLEL_MENUS:
                return new Row(Command.PIN_PARALLEL_MENUS, "窗口三点常驻", null,
                        parallelMenusPinned ? "窗口顶部始终显示三点按钮" : "随 Dock 展开显示三点按钮",
                        true, parallelMenusPinned, true, false);
            case SPLIT_OR_LAYOUT:
                if (!hasApp || !cardCommands || parallelMode) return null;
                return multiMember
                        ? new Row(Command.LAYOUT, "分屏与布局", null, "切换分屏或自由窗口布局", false, false, true, false)
                        : new Row(Command.SPLIT_CARD, "分屏卡片", null, "合并其他应用到当前主卡", false, false, true, false);
            case NEW_WINDOW:
                if (!hasApp || multiMember || !cardCommands || parallelMode) return null;
                return new Row(Command.NEW_WINDOW, "多开同应用窗口", null, "独立新建一个同应用窗口",
                        false, false, true, false);
            case APP_COMBINATIONS:
                return new Row(Command.APP_COMBINATIONS, "应用组合", null, "一键切换已保存的应用组合",
                        false, false, true, false);
            case APPEARANCE:
                return appearanceRow();
            case DOCK_SETTINGS:
                return new Row(Command.DOCK_SETTINGS, "底部 Dock 栏", null, "常驻、跟随胶囊与固定应用",
                        false, false, true, false);
            case KEEP_SCREEN_ON:
                return new Row(Command.KEEP_SCREEN_ON, "息屏策略", null, screenOnLabel(screenOnMode, sdkInt),
                        false, false, true, false);
            case POWER_OVERLAY:
                return new Row(Command.POWER_OVERLAY, "功耗悬浮胶囊", null, "在角落悬浮显示实时功耗与温度",
                        true, powerOverlay, true, false);
            case SHORTCUTS:
                return new Row(Command.SHORTCUTS, "手势与快捷键", null, "查看多指手势与键盘操作方式",
                        false, false, true, false);
            default:
                return null;
        }
    }

    private static String moreSummary(List<Row> moreRows) {
        return containsCommand(moreRows, Command.DOCK_SETTINGS)
                ? "外屏 · Dock · 悬浮胶囊" : "外屏 · 悬浮胶囊";
    }

    static String screenOnLabel(ScreenOnMode mode, int sdkInt) {
        if (sdkInt < 33 && mode != ScreenOnMode.ALWAYS) return "按系统超时息屏";
        switch (mode) {
            case PRIMARY: return "跟随主应用";
            case VISIBLE: return "跟随所有可见应用";
            case ALWAYS: return "始终常亮";
            default: throw new AssertionError(mode);
        }
    }

    WorkspaceMode mode() { return mode; }
    boolean parallelMode() { return mode == WorkspaceMode.PARALLEL; }
    boolean hasApp() { return hasApp; }
    boolean showsBackButton() { return hasApp; }
    boolean showsStageDirectControls() { return mode == WorkspaceMode.STAGE; }
    boolean customHeroEditable() { return customHeroEditable; }
    boolean supportsTopRail() { return supportsTopRail; }
    RailPosition railPosition() { return railPosition; }
    List<RailPosition> availableRailPositions() { return availableRailPositions; }
    CardStyleOption cardStyle() { return cardStyle; }
    boolean cardStyleEnabled() { return showsStageDirectControls() && railPosition != RailPosition.HIDDEN; }
    RailTiltOption railTilt() { return railTilt; }
    boolean railTiltEnabled() { return cardStyleEnabled() && cardStyle != CardStyleOption.ICONS; }
    AspectOption aspectOption() { return aspectOption; }
    boolean aspectRatioEnabled() { return showsStageDirectControls(); }
    boolean aspectOptionEnabled(AspectOption option) {
        return showsStageDirectControls() && option != null;
    }
    boolean stageEnlarged() { return stageEnlarged; }
    static boolean canEnlargeStage(WorkspaceStyle style, boolean fullscreen, boolean stageEnlarged) {
        if (stageEnlarged) return true;
        WorkspaceStyle s = style == null ? WorkspaceStyle.DEFAULT : style;
        return !(s.railHidden && fullscreen);
    }
    static Row stageEnlargeRow(WorkspaceStyle style, boolean fullscreen, boolean stageEnlarged) {
        boolean canEnlarge = canEnlargeStage(style, fullscreen, stageEnlarged);
        return new Row(
                Command.STAGE_ENLARGE,
                stageEnlarged ? "还原布局" : "放大主窗",
                null,
                stageEnlarged ? "恢复应用栏与 Dock" : "临时收起应用栏与 Dock，留在虚拟屏内",
                true, stageEnlarged, canEnlarge, false);
    }
    String aspectRatioSummary() {
        if (fullscreen) return "工作台全屏";
        if (stageEnlarged) return "临时放大";
        return aspectOption.summary;
    }
    Row modeRow() { return modeRow; }

    static Row parallelMenusRow(boolean pinned) {
        return new Row(Command.PIN_PARALLEL_MENUS, "三点常驻", pinned ? "已开" : "关",
                pinned ? "窗口顶部始终显示" : "随 Dock 展开显示", true, pinned, true, false);
    }

    static Row railActivityRow(boolean railActive, boolean parallelMode, int sdkInt) {
        if (PlatformCapabilities.isRailActivityEditable(parallelMode, sdkInt)) {
            return new Row(Command.RAIL_ACTIVITY, "应用栏活跃",
                    railActive ? "实时" : "省电",
                    railActive ? "实时运行中 · 耗电略增" : "退栏自动暂停",
                    true, railActive, true, !railActive);
        }
        return new Row(Command.RAIL_ACTIVITY, "应用栏活跃",
                "常开", "当前系统保持实时运行",
                true, railActive, false, false);
    }

    static String fullscreenDescription(boolean fullscreen) {
        return fullscreen ? "已隐藏系统栏与 Dock" : "隐藏系统栏与 Dock";
    }

    static Row fullscreenRow(boolean fullscreen, boolean hasApp, boolean parallelMode) {
        return fullscreenRow(fullscreen, hasApp, parallelMode, parallelMode ? "沉浸全屏" : "工作台全屏");
    }

    static Row fullscreenRow(boolean fullscreen, boolean hasApp, boolean immersive, String label) {
        String sub = immersive
                ? (fullscreen ? "已隐藏顶部状态栏" : "隐藏顶部状态栏")
                : fullscreenDescription(fullscreen);
        return new Row(Command.WORKSPACE_FULLSCREEN, label,
                fullscreen ? "已开" : "关", sub,
                true, fullscreen, hasApp || fullscreen, false);
    }

    static Row persistentDockHeroRow() {
        return new Row(Command.DOCK_VISIBLE, "Dock 显示", "常驻",
                "已常驻显示 · 点此改为跟随胶囊", true, true, true, false);
    }

    static Row floatingDockRow(boolean visible, int slotIndex) {
        Command command = visible ? Command.HIDE_DOCK : Command.REVEAL_DOCK;
        if (slotIndex < 0) return new Row(command, visible ? "收起 Dock" : "展开 Dock", false, false);
        return new Row(command, "Dock 显示", visible ? "展开" : "收起",
                visible ? "悬浮 Dock 已展开" : "悬浮 Dock 已收起", true, visible, true, false, slotIndex);
    }

    static Row dockVisibleRow(boolean dockVisible, boolean fullscreen, boolean stageEnlarged) {
        if (fullscreen) {
            return new Row(Command.DOCK_VISIBLE, "Dock 显示", "全屏",
                    "全屏时自动隐藏 Dock", true, false, false, false);
        }
        if (stageEnlarged) {
            return new Row(Command.DOCK_VISIBLE, "Dock 显示", "放大",
                    "放大时临时隐藏 Dock", true, false, false, false);
        }
        return new Row(Command.DOCK_VISIBLE, "Dock 显示", dockVisible ? "显示" : "隐藏",
                dockVisible ? "已启用 · 点此隐藏" : "已隐藏 · 点此显示", true, dockVisible, true, false);
    }

    static Row powerOverlayRow(boolean powerOverlay) {
        return new Row(Command.POWER_OVERLAY, "功耗浮标",
                powerOverlay ? "已开" : "关",
                powerOverlay ? "角落显示实时功耗温度" : "点此开启悬浮监测",
                true, powerOverlay, true, false);
    }

    List<Row> heroRows() { return heroRows; }
    List<Row> modeActionRows() { return modeActionRows; }
    List<Row> windowActionRows() { return windowActionRows; }
    List<Row> quickActionRows() { return quickActionRows; }
    Row moreEntryRow() { return moreEntryRow; }
    List<Row> moreRows() { return moreRows; }

    static String memorySummary(long availableKb, long totalKb, boolean hasReport) {
        if (availableKb >= 0 && totalKb > 0) {
            long shownAvailable = Math.min(availableKb, totalKb);
            if (shownAvailable >= 1024 * 1024 && totalKb >= 1024 * 1024) {
                return String.format(java.util.Locale.ROOT, "%.1f / %.1f GB", shownAvailable / 1048576d, totalKb / 1048576d);
            }
            if (shownAvailable < 1024 * 1024 && totalKb < 1024 * 1024) {
                return Math.round(shownAvailable / 1024d) + " / " + Math.round(totalKb / 1024d) + " MB";
            }
            return compactMemorySize(shownAvailable) + " / " + compactMemorySize(totalKb);
        }
        return hasReport ? "暂不可用" : "正在采样";
    }

    private static String compactMemorySize(long kb) {
        if (kb < 0) return "暂不可用";
        return kb >= 1024 * 1024 ? String.format(java.util.Locale.ROOT, "%.1f GB", kb / 1048576d) : Math.round(kb / 1024d) + " MB";
    }

    static String memorySize(long kb) {
        if (kb < 0) return "暂不可用";
        return kb >= 1024 * 1024 ? String.format(java.util.Locale.ROOT, "%.2f GB", kb / 1048576d) : Math.round(kb / 1024d) + " MB";
    }
}
