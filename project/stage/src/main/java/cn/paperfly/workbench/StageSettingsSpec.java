package cn.paperfly.workbench;

import cn.paperfly.workbench.model.FloatingHubConfig;
import cn.paperfly.workbench.model.MenuPreferences.ScreenOnMode;
import cn.paperfly.workbench.model.WorkspaceOptions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java information architecture for the Level-2 "All Workspace Settings" panel.
 * Groups every setting cleanly with live status pills and explicit enabled states.
 */
final class StageSettingsSpec {
    enum SectionKind {
        EXPOSED_CONTROLS("外露控件与菜单", "边缘 · 底部", 1),
        DISPLAY_POWER("显示、外屏与功耗", "整屏 · 外接屏", 2),
        INTERACTION("交互与通知", "手势 · 通知", 3),
        CURRENT_WINDOW("当前窗口", "焦点应用", 4);

        final String title;
        final String scopeTag;
        final int mapZone;

        SectionKind(String title, String scopeTag, int mapZone) {
            this.title = title;
            this.scopeTag = scopeTag;
            this.mapZone = mapZone;
        }
    }

    static final class Summary {
        final FloatingHubConfig floatingHub;
        final WorkspaceOptions options;
        final boolean floatingControlsMode;
        final ScreenOnMode screenOnMode;
        final int sdkInt;
        final boolean powerOverlayEnabled;
        final boolean touchGesturesEnabled;

        Summary(FloatingHubConfig floatingHub, WorkspaceOptions options, boolean floatingControlsMode,
                ScreenOnMode screenOnMode, int sdkInt, boolean powerOverlayEnabled,
                boolean touchGesturesEnabled) {
            this.floatingHub = floatingHub == null ? FloatingHubConfig.DEFAULT : floatingHub;
            this.options = options == null ? WorkspaceOptions.DEFAULT : options;
            this.floatingControlsMode = floatingControlsMode;
            this.screenOnMode = screenOnMode == null ? ScreenOnMode.PRIMARY : screenOnMode;
            this.sdkInt = sdkInt;
            this.powerOverlayEnabled = powerOverlayEnabled;
            this.touchGesturesEnabled = touchGesturesEnabled;
        }
    }

    static final class Item {
        final StageMenuPresentation.Command command;
        final String title;
        final String whereTag;
        final String description;
        final String statusPill;
        final boolean statusActive;
        final boolean toggle;
        final boolean checked;
        final boolean enabled;

        Item(StageMenuPresentation.Command command, String title, String whereTag, String description,
             String statusPill, boolean statusActive, boolean toggle, boolean checked) {
            this(command, title, whereTag, description, statusPill, statusActive, toggle, checked, true);
        }

        Item(StageMenuPresentation.Command command, String title, String whereTag, String description,
             String statusPill, boolean statusActive, boolean toggle, boolean checked, boolean enabled) {
            this.command = command;
            this.title = title;
            this.whereTag = whereTag;
            this.description = description;
            this.statusPill = statusPill;
            this.statusActive = statusActive;
            this.toggle = toggle;
            this.checked = checked;
            this.enabled = enabled;
        }
    }

    static final class Section {
        final SectionKind kind;
        final List<Item> items;

        Section(SectionKind kind, List<Item> items) {
            this.kind = kind;
            this.items = Collections.unmodifiableList(items);
        }
    }

    private StageSettingsSpec() {}

    static List<Section> buildMoreSections(List<StageMenuPresentation.Row> rows, Summary summary) {
        Summary s = summary == null
                ? new Summary(FloatingHubConfig.DEFAULT, WorkspaceOptions.DEFAULT, false,
                        ScreenOnMode.PRIMARY, PlatformCapabilities.ANDROID_11, false, true)
                : summary;
        List<Item> exposed = new ArrayList<>();
        List<Item> displayPower = new ArrayList<>();
        List<Item> interaction = new ArrayList<>();
        List<Item> currentWindow = new ArrayList<>();

        if (rows != null) {
            Item hubItem = null;
            Item dockItem = null;
            for (StageMenuPresentation.Row row : rows) {
                if (row == null) continue;
                switch (row.command) {
                    case FLOATING_HUB_SETTINGS:
                        hubItem = new Item(
                                row.command,
                                "悬浮控制胶囊",
                                floatingHubWhereTag(s.floatingHub),
                                "自定义 1~4 个外露按钮、四角停靠位置与贴边形态",
                                floatingHubSummary(s.floatingHub),
                                true, false, false, true);
                        break;
                    case CUSTOMIZE_MENU:
                        exposed.add(new Item(
                                row.command,
                                row.label,
                                "主菜单 · 侧栏",
                                row.subtitle,
                                null, false, false, false, true));
                        break;
                    case DOCK_SETTINGS:
                        dockItem = new Item(
                                row.command,
                                "底部 Dock 栏",
                                "屏幕底部",
                                "常驻、跟随胶囊与固定应用",
                                dockSummary(s.options, s.floatingControlsMode),
                                s.options.dockDisplayMode() != WorkspaceOptions.DockDisplayMode.OFF, false, false, true);
                        break;
                    case PIN_PARALLEL_MENUS:
                        exposed.add(new Item(
                                row.command,
                                row.label,
                                "窗口顶边",
                                row.subtitle,
                                row.checked ? "已开启" : "已关闭",
                                row.checked, true, row.checked, row.enabled));
                        break;
                    case APPEARANCE:
                        exposed.add(new Item(
                                row.command,
                                row.label,
                                "背景 · 输入法",
                                row.subtitle,
                                null, false, false, false, true));
                        break;
                    case KEEP_SCREEN_ON:
                        displayPower.add(new Item(
                                row.command,
                                "息屏策略",
                                "整块屏幕",
                                "工作台前台运行时的自动亮屏规则",
                                StageMenuPresentation.screenOnLabel(s.screenOnMode, s.sdkInt),
                                s.screenOnMode == ScreenOnMode.ALWAYS, false, false, true));
                        break;
                    case POWER_OVERLAY:
                        displayPower.add(new Item(
                                row.command,
                                "功耗悬浮胶囊",
                                "屏幕右上角",
                                "角落悬浮显示实时功耗与温度",
                                s.powerOverlayEnabled ? "已开启" : "已关闭",
                                s.powerOverlayEnabled, true, s.powerOverlayEnabled, true));
                        break;
                    case EXTERNAL_DISPLAY:
                        displayPower.add(new Item(
                                row.command,
                                row.label,
                                "有线 / 无线外屏",
                                row.subtitle,
                                null, false, false, false, true));
                        break;
                    case WORKSPACE_FULLSCREEN:
                        displayPower.add(new Item(
                                row.command,
                                row.label,
                                "整块屏幕",
                                row.subtitle,
                                row.checked ? "已开启" : "已关闭",
                                row.checked, true, row.checked, row.enabled));
                        break;
                    case RAIL_ACTIVITY:
                        displayPower.add(new Item(
                                row.command,
                                row.label,
                                "应用栏预览",
                                row.subtitle,
                                row.enabled ? (row.checked ? "实时运行" : "省电暂停") : "常开",
                                row.checked, true, row.checked, row.enabled));
                        break;
                    case NOTIFICATION_ROUTING:
                        interaction.add(new Item(
                                row.command,
                                row.label,
                                "系统通知栏",
                                row.subtitle,
                                null, false, false, false, true));
                        break;
                    case SHORTCUTS:
                        interaction.add(new Item(
                                row.command,
                                "手势与快捷键",
                                "触控 · 键盘",
                                "跨窗拖放、多指手势、外接键盘与 URL 调用",
                                gesturesSummary(s.touchGesturesEnabled),
                                s.touchGesturesEnabled, false, false, true));
                        break;
                    case APP_COMBINATIONS:
                        interaction.add(new Item(
                                row.command,
                                row.label,
                                "工作台组合",
                                row.subtitle,
                                null, false, false, false, true));
                        break;
                    case OPEN_ON_PHYSICAL:
                        currentWindow.add(new Item(
                                row.command,
                                "切回物理原屏",
                                "当前应用",
                                "移回系统主屏继续使用",
                                null, false, false, false, true));
                        break;
                    case NEW_WINDOW:
                        currentWindow.add(new Item(
                                row.command,
                                "多开同应用窗口",
                                "当前应用",
                                "独立新建第二个同应用窗口",
                                null, false, false, false, true));
                        break;
                    case SPLIT_CARD:
                    case LAYOUT:
                        currentWindow.add(new Item(
                                row.command,
                                row.label,
                                "当前应用",
                                row.subtitle,
                                null, false, false, false, true));
                        break;
                    default:
                        break;
                }
            }
            if (dockItem != null) exposed.add(0, dockItem);
            if (hubItem != null) exposed.add(0, hubItem);
        }

        List<Section> sections = new ArrayList<>();
        if (!exposed.isEmpty()) sections.add(new Section(SectionKind.EXPOSED_CONTROLS, exposed));
        if (!displayPower.isEmpty()) sections.add(new Section(SectionKind.DISPLAY_POWER, displayPower));
        if (!interaction.isEmpty()) sections.add(new Section(SectionKind.INTERACTION, interaction));
        if (!currentWindow.isEmpty()) sections.add(new Section(SectionKind.CURRENT_WINDOW, currentWindow));
        return Collections.unmodifiableList(sections);
    }

    static String floatingHubWhereTag(FloatingHubConfig config) {
        FloatingHubConfig c = config == null ? FloatingHubConfig.DEFAULT : config;
        switch (c.placement) {
            case TOP_LEFT: return "屏幕左上角";
            case BOTTOM_LEFT: return "屏幕左下角";
            case TOP_RIGHT: return "屏幕右上角";
            case BOTTOM_RIGHT: return "屏幕右下角";
            case FREE_EDGE: return c.dockedRight ? "右侧自由贴边" : "左侧自由贴边";
            case AUTO:
            default: return c.dockedRight ? "侧栏 / 右侧边缘" : "侧栏 / 左侧边缘";
        }
    }

    static String floatingHubSummary(FloatingHubConfig config) {
        FloatingHubConfig c = config == null ? FloatingHubConfig.DEFAULT : config;
        if (c.placement != FloatingHubConfig.Placement.AUTO) {
            return c.actions.size() + " 键 · " + c.placement.label;
        }
        String style = c.idleStyle == FloatingHubConfig.IdleStyle.TRANSLUCENT_CAPSULE ? "半透明胶囊" : "贴边细条";
        return c.actions.size() + " 键 · " + style;
    }

    static String dockSummary(WorkspaceOptions options, boolean floatingControlsMode) {
        WorkspaceOptions o = options == null ? WorkspaceOptions.DEFAULT : options;
        switch (o.dockDisplayMode()) {
            case ALWAYS: return "常驻显示";
            case FOLLOW_CAPSULE: return "跟随胶囊";
            case OFF:
            default: return "已关闭";
        }
    }

    static String gesturesSummary(boolean enabled) {
        return enabled ? "多指手势已开" : "多指手势已关";
    }
}
