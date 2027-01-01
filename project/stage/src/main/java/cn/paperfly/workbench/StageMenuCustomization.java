package cn.paperfly.workbench;

import cn.paperfly.workbench.model.MenuSlotAction;
import cn.paperfly.workbench.model.MenuSlots;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Pure Java rules for customizable Control Center hero cards and the phone side-rail secondary button. */
final class StageMenuCustomization {
    enum SlotTarget {
        STAGE_HERO_LEFT("顶部左卡", "台前调度"),
        STAGE_HERO_RIGHT("顶部右卡", "台前调度"),
        PARALLEL_HERO_LEFT("顶部左卡", "多任务平铺"),
        PARALLEL_HERO_RIGHT("顶部右卡", "多任务平铺"),
        PHONE_SIDE("侧栏快捷键", "手机竖屏左右侧栏");

        final String label;
        final String scopeLabel;

        SlotTarget(String label, String scopeLabel) {
            this.label = label;
            this.scopeLabel = scopeLabel;
        }

        boolean isHero() { return this != PHONE_SIDE; }
        boolean isParallel() { return this == PARALLEL_HERO_LEFT || this == PARALLEL_HERO_RIGHT; }
        int heroIndex() {
            if (this == STAGE_HERO_LEFT || this == PARALLEL_HERO_LEFT) return 0;
            if (this == STAGE_HERO_RIGHT || this == PARALLEL_HERO_RIGHT) return 1;
            return -1;
        }
    }

    enum Category {
        TOGGLE("高频开关"),
        WINDOW("窗口操作"),
        PANEL("面板入口"),
        LAYOUT("版面控制");

        final String label;

        Category(String label) { this.label = label; }
    }

    static final class Candidate {
        final MenuSlotAction action;
        final Category category;
        final String label;
        final String description;
        final boolean selected;
        final boolean swapWithSibling;
        final String siblingLabel;

        Candidate(MenuSlotAction action, Category category, String label, String description,
                  boolean selected, boolean swapWithSibling, String siblingLabel) {
            this.action = action;
            this.category = category;
            this.label = label;
            this.description = description;
            this.selected = selected;
            this.swapWithSibling = swapWithSibling;
            this.siblingLabel = siblingLabel;
        }
    }

    private static final List<MenuSlotAction> STAGE_HERO_ORDER = Collections.unmodifiableList(Arrays.asList(
            MenuSlotAction.RAIL_ACTIVITY,
            MenuSlotAction.WORKSPACE_FULLSCREEN,
            MenuSlotAction.DOCK_VISIBLE,
            MenuSlotAction.POWER_OVERLAY,
            MenuSlotAction.KEEP_SCREEN_ON,
            MenuSlotAction.OPEN_ON_PHYSICAL,
            MenuSlotAction.SPLIT_OR_LAYOUT,
            MenuSlotAction.NEW_WINDOW,
            MenuSlotAction.APP_COMBINATIONS,
            MenuSlotAction.APPEARANCE,
            MenuSlotAction.DOCK_SETTINGS,
            MenuSlotAction.SHORTCUTS,
            MenuSlotAction.EMPTY));

    private static final List<MenuSlotAction> PARALLEL_HERO_ORDER = Collections.unmodifiableList(Arrays.asList(
            MenuSlotAction.WORKSPACE_FULLSCREEN,
            MenuSlotAction.PIN_PARALLEL_MENUS,
            MenuSlotAction.DOCK_VISIBLE,
            MenuSlotAction.POWER_OVERLAY,
            MenuSlotAction.KEEP_SCREEN_ON,
            MenuSlotAction.OPEN_ON_PHYSICAL,
            MenuSlotAction.APP_COMBINATIONS,
            MenuSlotAction.APPEARANCE,
            MenuSlotAction.DOCK_SETTINGS,
            MenuSlotAction.SHORTCUTS,
            MenuSlotAction.EMPTY));

    private static final List<MenuSlotAction> PHONE_SIDE_ORDER = Collections.unmodifiableList(Arrays.asList(
            MenuSlotAction.OPEN_ON_PHYSICAL,
            MenuSlotAction.BACK_APP,
            MenuSlotAction.WORKSPACE_FULLSCREEN,
            MenuSlotAction.WORKSPACE_MODE,
            MenuSlotAction.RAIL_ACTIVITY,
            MenuSlotAction.DOCK_VISIBLE,
            MenuSlotAction.POWER_OVERLAY,
            MenuSlotAction.KEEP_SCREEN_ON,
            MenuSlotAction.SPLIT_OR_LAYOUT,
            MenuSlotAction.NEW_WINDOW,
            MenuSlotAction.APP_COMBINATIONS,
            MenuSlotAction.APPEARANCE,
            MenuSlotAction.DOCK_SETTINGS,
            MenuSlotAction.SHORTCUTS,
            MenuSlotAction.EMPTY));

    private StageMenuCustomization() {}

    static boolean isSupportedOnSdk(MenuSlotAction action, int sdkInt) {
        if (action == null || action == MenuSlotAction.EMPTY) return false;
        if (action == MenuSlotAction.OPEN_ON_PHYSICAL) {
            return PlatformCapabilities.supportsWindowTransactions(sdkInt);
        }
        return true;
    }

    static boolean isSideSecondaryVisible(MenuSlotAction action, int sdkInt) {
        if (action == null || action == MenuSlotAction.EMPTY || !isSupportedOnSdk(action, sdkInt)) return false;
        if (action == MenuSlotAction.RAIL_ACTIVITY && !PlatformCapabilities.isRailActivityEditable(false, sdkInt)) {
            return false;
        }
        return true;
    }

    static MenuSlotAction currentFor(MenuSlots slots, SlotTarget target) {
        MenuSlots s = slots == null ? MenuSlots.DEFAULT : slots;
        switch (target) {
            case STAGE_HERO_LEFT: return s.stageHeroLeft;
            case STAGE_HERO_RIGHT: return s.stageHeroRight;
            case PARALLEL_HERO_LEFT: return s.parallelHeroLeft;
            case PARALLEL_HERO_RIGHT: return s.parallelHeroRight;
            case PHONE_SIDE: return s.phoneSideAction;
            default: throw new AssertionError(target);
        }
    }

    static MenuSlots apply(MenuSlots slots, SlotTarget target, MenuSlotAction action) {
        MenuSlots s = slots == null ? MenuSlots.DEFAULT : slots;
        switch (target) {
            case STAGE_HERO_LEFT: return s.withStageHero(0, action);
            case STAGE_HERO_RIGHT: return s.withStageHero(1, action);
            case PARALLEL_HERO_LEFT: return s.withParallelHero(0, action);
            case PARALLEL_HERO_RIGHT: return s.withParallelHero(1, action);
            case PHONE_SIDE: return s.withPhoneSideAction(action);
            default: throw new AssertionError(target);
        }
    }

    static List<Candidate> candidatesFor(SlotTarget target, MenuSlots slots, int sdkInt) {
        MenuSlots s = slots == null ? MenuSlots.DEFAULT : slots;
        MenuSlotAction current = currentFor(s, target);
        MenuSlotAction sibling = null;
        String siblingLabel = null;
        if (target == SlotTarget.STAGE_HERO_LEFT) {
            sibling = s.stageHeroRight;
            siblingLabel = "右卡";
        } else if (target == SlotTarget.STAGE_HERO_RIGHT) {
            sibling = s.stageHeroLeft;
            siblingLabel = "左卡";
        } else if (target == SlotTarget.PARALLEL_HERO_LEFT) {
            sibling = s.parallelHeroRight;
            siblingLabel = "右卡";
        } else if (target == SlotTarget.PARALLEL_HERO_RIGHT) {
            sibling = s.parallelHeroLeft;
            siblingLabel = "左卡";
        }

        List<MenuSlotAction> order;
        if (target == SlotTarget.PHONE_SIDE) order = PHONE_SIDE_ORDER;
        else if (target.isParallel()) order = PARALLEL_HERO_ORDER;
        else order = STAGE_HERO_ORDER;

        List<Candidate> result = new ArrayList<>();
        for (MenuSlotAction action : order) {
            if (action != MenuSlotAction.EMPTY && !isSupportedOnSdk(action, sdkInt)) continue;
            if (action == MenuSlotAction.RAIL_ACTIVITY && !PlatformCapabilities.isRailActivityEditable(false, sdkInt)) {
                if (target == SlotTarget.PHONE_SIDE || action != current) continue;
            }
            boolean isSelected = action == current;
            boolean isSibling = !isSelected && sibling != null && action != MenuSlotAction.EMPTY && action == sibling;
            result.add(new Candidate(action, categoryOf(action), labelFor(action, target.isParallel(), false),
                    descriptionFor(action, target), isSelected, isSibling, isSibling ? siblingLabel : null));
        }
        return Collections.unmodifiableList(result);
    }

    static Category categoryOf(MenuSlotAction action) {
        switch (action) {
            case RAIL_ACTIVITY:
            case WORKSPACE_FULLSCREEN:
            case PIN_PARALLEL_MENUS:
            case DOCK_VISIBLE:
            case POWER_OVERLAY:
            case KEEP_SCREEN_ON:
                return Category.TOGGLE;
            case OPEN_ON_PHYSICAL:
            case BACK_APP:
            case WORKSPACE_MODE:
            case SPLIT_OR_LAYOUT:
            case NEW_WINDOW:
                return Category.WINDOW;
            case APP_COMBINATIONS:
            case APPEARANCE:
            case DOCK_SETTINGS:
            case SHORTCUTS:
                return Category.PANEL;
            case EMPTY:
            default:
                return Category.LAYOUT;
        }
    }

    static String labelFor(MenuSlotAction action, boolean parallelMode, boolean multiMember) {
        if (action == null) return "";
        switch (action) {
            case OPEN_ON_PHYSICAL: return "切回原屏";
            case RAIL_ACTIVITY: return "应用栏活跃";
            case WORKSPACE_FULLSCREEN: return parallelMode ? "沉浸全屏" : "工作台全屏";
            case PIN_PARALLEL_MENUS: return "三点常驻";
            case DOCK_VISIBLE: return "Dock 显示";
            case POWER_OVERLAY: return "功耗浮标";
            case KEEP_SCREEN_ON: return "息屏策略";
            case SPLIT_OR_LAYOUT: return multiMember ? "分屏与布局" : "分屏卡片";
            case NEW_WINDOW: return "多开窗口";
            case APP_COMBINATIONS: return "应用组合";
            case APPEARANCE: return "背景与输入法";
            case DOCK_SETTINGS: return "Dock 设置";
            case SHORTCUTS: return "手势与快捷键";
            case BACK_APP: return "返回应用";
            case WORKSPACE_MODE: return "多任务平铺";
            case EMPTY: return "留空（不显示）";
            default: throw new AssertionError(action);
        }
    }

    static String descriptionFor(MenuSlotAction action, SlotTarget target) {
        if (action == null) return "";
        switch (action) {
            case OPEN_ON_PHYSICAL: return "将当前应用移至物理主屏继续使用";
            case RAIL_ACTIVITY: return "切换应用栏后台实时运行或省电暂停";
            case WORKSPACE_FULLSCREEN: return target.isParallel() ? "隐藏顶部状态栏" : StageMenuPresentation.fullscreenDescription(false);
            case PIN_PARALLEL_MENUS: return "控制多任务窗口三点按钮始终显示或随 Dock 显示";
            case DOCK_VISIBLE: return target.isParallel() ? "关闭菜单并展开或收起 Dock" : "原地一键显示或隐藏底部 Dock 栏";
            case POWER_OVERLAY: return "在角落悬浮显示实时功耗与温度";
            case KEEP_SCREEN_ON: return "切换跟随主应用、所有可见应用或始终常亮";
            case SPLIT_OR_LAYOUT: return "合并其他应用到主卡，或切换分屏/自由布局";
            case NEW_WINDOW: return "为当前单应用独立新建一个同应用窗口";
            case APP_COMBINATIONS: return "一键切换或管理已保存的应用组合";
            case APPEARANCE: return "壁纸、配色与输入法兼容";
            case DOCK_SETTINGS: return "配置 Dock 常驻、跟随胶囊与固定应用";
            case SHORTCUTS: return "查看多指手势与键盘操作方式";
            case BACK_APP: return "向当前聚焦应用发送一次系统返回";
            case WORKSPACE_MODE: return "一键切换至多任务平铺模式";
            case EMPTY: return target == SlotTarget.PHONE_SIDE
                    ? "隐藏侧栏快捷键，仅保留原有菜单入口"
                    : "隐藏此卡位，另一张大卡自动展宽占满整行";
            default: throw new AssertionError(action);
        }
    }
}
