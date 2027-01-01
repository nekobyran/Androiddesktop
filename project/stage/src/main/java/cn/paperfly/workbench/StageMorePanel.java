package cn.paperfly.workbench;

import android.app.Activity;
import android.view.View;
import android.widget.LinearLayout;
import cn.paperfly.workbench.model.MenuPreferences.ScreenOnMode;
import java.util.List;
import java.util.function.Consumer;

/**
 * Level-2 "All Workspace Settings" panel:
 * - Removes the non-interactive 104dp zone schematic so real settings surface immediately;
 * - Grouped high-readability cards with live status pills and scope tags;
 * - All toggles apply in-place with synchronized badge, pill, and subtitle feedback;
 * - Unified back navigation to the parent Main Menu.
 */
final class StageMorePanel {
    interface Actions {
        default void customizeMenu() {}
        default Runnable feedback() { return null; }
        void openOnPhysicalDisplay();
        default void railActivity() {}
        default void setRailActivity(boolean active) { railActivity(); }
        default void fullscreen() {}
        default void setFullscreen(boolean enabled) { fullscreen(); }
        default void pinParallelMenus() {}
        default void setParallelMenusPinned(boolean pinned) { pinParallelMenus(); }
        default void split() {}
        default void freeform() {}
        default void combinations() {}
        default void appearance() {}
        void newWindow();
        default void externalDisplay() {}
        default AppOrientationPolicy.Direction direction() { return null; }
        default void chooseDirection() {}
        void dock();
        default void floatingHub() {}
        void keepScreenOn();
        void powerOverlay();
        default void setPowerOverlay(boolean enabled) { powerOverlay(); }
        void shortcuts();
        void notificationRouting();
    }

    private StageMorePanel() {}

    static WorkbenchDialog create(Activity activity, View anchor, List<StageMenuPresentation.Row> rows, Actions actions) {
        return create(activity, anchor, rows, null, actions, null);
    }

    static WorkbenchDialog create(Activity activity, View anchor, List<StageMenuPresentation.Row> rows,
                                  StageSettingsSpec.Summary summary, Actions actions, Runnable onBack) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "全部工作台设置",
                null, 460).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) dialog.backAction("主菜单", onBack);

        StageSettingsSpec.Summary resolvedSummary = summary == null
                ? new StageSettingsSpec.Summary(null, null, false, ScreenOnMode.PRIMARY,
                        android.os.Build.VERSION.SDK_INT, false, true)
                : summary;

        List<StageSettingsSpec.Section> sections = StageSettingsSpec.buildMoreSections(rows, resolvedSummary);
        for (StageSettingsSpec.Section section : sections) {
            LinearLayout group = dialog.settingsGroup(section.kind.title, section.kind.scopeTag);
            if (section.kind == StageSettingsSpec.SectionKind.DISPLAY_POWER) {
                AppOrientationPolicy.Direction direction = actions.direction();
                if (direction != null) {
                    dialog.settingsRow(group, WorkbenchIcon.Kind.REFRESH, "工作台方向",
                            "记住横竖屏选择，不改变系统旋转设置", direction.label,
                            direction != AppOrientationPolicy.Direction.AUTO, true, true, true,
                            actions::chooseDirection);
                }
            }
            List<StageSettingsSpec.Item> items = section.items;
            for (int i = 0; i < items.size(); i++) {
                StageSettingsSpec.Item item = items.get(i);
                boolean dividerBelow = i + 1 < items.size();
                if (item.toggle) {
                    bindLiveToggle(dialog, group, item, dividerBelow, actions);
                } else {
                    boolean isWindowAction = section.kind == StageSettingsSpec.SectionKind.CURRENT_WINDOW;
                    boolean editHub = item.command == StageMenuPresentation.Command.FLOATING_HUB_SETTINGS;
                    Runnable open = actionFor(item.command, actions);
                    dialog.settingsRow(group, iconFor(item.command), item.title, item.description,
                            item.statusPill, item.statusActive, !isWindowAction, dividerBelow, !editHub,
                            editHub ? () -> dialog.replaceWith(open) : open);
                }
            }
        }

        if (onBack != null) {
            dialog.action("返回主菜单", false, () -> dialog.runAfterDismiss(onBack));
            Runnable feedback = actions.feedback();
            if (feedback != null) {
                dialog.action("意见反馈", false, () -> dialog.runAfterDismiss(feedback));
            }
        }
        return dialog;
    }

    static WorkbenchDialog directionPicker(Activity activity, View anchor, AppOrientationPolicy.Direction current,
                                            Consumer<AppOrientationPolicy.Direction> select, Runnable onBack) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "工作台方向",
                "重启后保留设置，切换可能重载应用", 440).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        dialog.backAction("全部设置", onBack);
        LinearLayout group = dialog.settingsCard();
        AppOrientationPolicy.Direction[] options = AppOrientationPolicy.Direction.values();
        for (int i = 0; i < options.length; i++) {
            AppOrientationPolicy.Direction option = options[i];
            boolean chosen = current == option;
            dialog.settingsRow(group, chosen ? WorkbenchIcon.Kind.CHECK : WorkbenchIcon.Kind.REFRESH,
                    option.label, option.detail, chosen ? "当前生效" : null,
                    chosen, false, i + 1 < options.length, true, () -> select.accept(option));
        }
        return dialog;
    }

    private static void bindLiveToggle(WorkbenchDialog dialog, LinearLayout group,
                                       StageSettingsSpec.Item item, boolean dividerBelow, Actions actions) {
        switch (item.command) {
            case POWER_OVERLAY:
                dialog.switchRowLive(group, WorkbenchIcon.Kind.LIVE, item.title, item.description,
                        item.checked, item.enabled, dividerBelow,
                        on -> on ? "已开启" : "已关闭",
                        on -> on ? "角落实时显示功耗与温度" : "在角落悬浮显示实时功耗与温度",
                        actions::setPowerOverlay);
                break;
            case RAIL_ACTIVITY:
                dialog.switchRowLive(group, WorkbenchIcon.Kind.LIVE, item.title, item.description,
                        item.checked, item.enabled, dividerBelow,
                        on -> item.enabled ? (on ? "实时运行" : "省电暂停") : "常开",
                        on -> item.enabled
                                ? (on ? "实时运行中 · 耗电略增" : "退栏自动暂停 · 开启后实时运行")
                                : "当前系统保持实时运行",
                        actions::setRailActivity);
                break;
            case WORKSPACE_FULLSCREEN:
                dialog.switchRowLive(group, WorkbenchIcon.Kind.FULLSCREEN, item.title, item.description,
                        item.checked, item.enabled, dividerBelow,
                        on -> on ? "已开启" : "已关闭",
                        StageMenuPresentation::fullscreenDescription,
                        actions::setFullscreen);
                break;
            case PIN_PARALLEL_MENUS:
                dialog.switchRowLive(group, WorkbenchIcon.Kind.MORE, item.title, item.description,
                        item.checked, item.enabled, dividerBelow,
                        on -> on ? "已开启" : "已关闭",
                        on -> on ? "窗口顶部始终显示三点按钮" : "随 Dock 展开显示三点按钮",
                        actions::setParallelMenusPinned);
                break;
            default: {
                Runnable toggleAction = actionFor(item.command, actions);
                dialog.switchRowLive(group, iconFor(item.command), item.title, item.description,
                        item.checked, item.enabled, dividerBelow,
                        on -> on ? "已开启" : "已关闭",
                        null,
                        checked -> { if (toggleAction != null) toggleAction.run(); });
                break;
            }
        }
    }

    static WorkbenchDialog screenOnPicker(Activity activity, ScreenOnMode current, Consumer<ScreenOnMode> select) {
        return screenOnPicker(activity, null, current, select, null);
    }

    static WorkbenchDialog screenOnPicker(Activity activity, View anchor, ScreenOnMode current,
                                          Consumer<ScreenOnMode> select, Runnable onBack) {
        return screenOnPicker(activity, anchor, current, select, onBack, "全部设置");
    }

    static WorkbenchDialog screenOnPicker(Activity activity, View anchor, ScreenOnMode current,
                                          Consumer<ScreenOnMode> select, Runnable onBack, String backLabel) {
        int sdk = android.os.Build.VERSION.SDK_INT;
        boolean automatic = sdk >= 33;
        String parentTitle = (backLabel == null || backLabel.isEmpty()) ? "全部设置" : backLabel;
        String hint = automatic
                ? "工作台前台运行时的自动息屏规则"
                : "跟随应用常亮需要 Android 13 及以上";
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "息屏策略", hint, 440).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) dialog.backAction(parentTitle, onBack);

        LinearLayout group = dialog.settingsGroup("亮屏模式", "整块屏幕");
        ScreenOnMode[] values = ScreenOnMode.values();
        int visibleCount = 0;
        for (ScreenOnMode mode : values) {
            if (automatic || mode != ScreenOnMode.VISIBLE) visibleCount++;
        }
        int seen = 0;
        for (ScreenOnMode mode : values) {
            if (!automatic && mode == ScreenOnMode.VISIBLE) continue;
            seen++;
            String detail;
            switch (mode) {
                case PRIMARY:
                    detail = automatic ? "仅跟随当前主操作应用，切换窗口时自动同步" : "按系统设定超时自动息屏";
                    break;
                case VISIBLE:
                    detail = "包含分屏与活跃应用栏预览，适合边看视频边记笔记";
                    break;
                case ALWAYS:
                    detail = "工作台在前台期间持续亮屏，不受应用停播影响";
                    break;
                default:
                    throw new AssertionError(mode);
            }
            boolean chosen = current == mode || (!automatic && current == ScreenOnMode.VISIBLE && mode == ScreenOnMode.PRIMARY);
            dialog.settingsRow(group,
                    chosen ? WorkbenchIcon.Kind.CHECK : WorkbenchIcon.Kind.SCREEN_ON,
                    StageMenuPresentation.screenOnLabel(mode, sdk),
                    detail,
                    chosen ? "当前生效" : null,
                    chosen,
                    false,
                    seen < visibleCount,
                    true,
                    () -> {
                        select.accept(mode);
                        if (onBack != null) onBack.run();
                    });
        }
        if (onBack != null) {
            dialog.action("返回" + parentTitle, false, () -> dialog.runAfterDismiss(onBack));
        }
        return dialog;
    }

    private static WorkbenchIcon.Kind iconFor(StageMenuPresentation.Command command) {
        switch (command) {
            case CUSTOMIZE_MENU: return WorkbenchIcon.Kind.RENAME;
            case OPEN_ON_PHYSICAL: return WorkbenchIcon.Kind.PHYSICAL_SCREEN;
            case RAIL_ACTIVITY: return WorkbenchIcon.Kind.LIVE;
            case WORKSPACE_FULLSCREEN: return WorkbenchIcon.Kind.FULLSCREEN;
            case PIN_PARALLEL_MENUS: return WorkbenchIcon.Kind.MORE;
            case SPLIT_CARD: return WorkbenchIcon.Kind.SPLIT;
            case LAYOUT: return WorkbenchIcon.Kind.APPS;
            case APP_COMBINATIONS: return WorkbenchIcon.Kind.COLLECTION;
            case APPEARANCE: return WorkbenchIcon.Kind.APPEARANCE;
            case NEW_WINDOW: return WorkbenchIcon.Kind.PLUS;
            case EXTERNAL_DISPLAY: return WorkbenchIcon.Kind.DISPLAY;
            case DOCK_SETTINGS: return WorkbenchIcon.Kind.DOCK;
            case FLOATING_HUB_SETTINGS: return WorkbenchIcon.Kind.RENAME;
            case KEEP_SCREEN_ON: return WorkbenchIcon.Kind.SCREEN_ON;
            case POWER_OVERLAY: return WorkbenchIcon.Kind.LIVE;
            case NOTIFICATION_ROUTING: return WorkbenchIcon.Kind.SHORTCUT;
            case SHORTCUTS: return WorkbenchIcon.Kind.KEYBOARD;
            default: return WorkbenchIcon.Kind.APPS;
        }
    }

    private static Runnable actionFor(StageMenuPresentation.Command command, Actions actions) {
        switch (command) {
            case CUSTOMIZE_MENU: return actions::customizeMenu;
            case OPEN_ON_PHYSICAL: return actions::openOnPhysicalDisplay;
            case RAIL_ACTIVITY: return actions::railActivity;
            case WORKSPACE_FULLSCREEN: return actions::fullscreen;
            case PIN_PARALLEL_MENUS: return actions::pinParallelMenus;
            case SPLIT_CARD: return actions::split;
            case LAYOUT: return actions::freeform;
            case APP_COMBINATIONS: return actions::combinations;
            case APPEARANCE: return actions::appearance;
            case NEW_WINDOW: return actions::newWindow;
            case EXTERNAL_DISPLAY: return actions::externalDisplay;
            case DOCK_SETTINGS: return actions::dock;
            case FLOATING_HUB_SETTINGS: return actions::floatingHub;
            case KEEP_SCREEN_ON: return actions::keepScreenOn;
            case POWER_OVERLAY: return actions::powerOverlay;
            case NOTIFICATION_ROUTING: return actions::notificationRouting;
            case SHORTCUTS: return actions::shortcuts;
            default: return null;
        }
    }
}
