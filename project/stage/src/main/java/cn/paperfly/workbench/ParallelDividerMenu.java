package cn.paperfly.workbench;

import android.app.Activity;
import android.view.View;
import cn.paperfly.workbench.ParallelLayout.Axis;
import cn.paperfly.workbench.ParallelLayout.Preset;

/** Compact anchored menu shown when tapping a Multitask (Parallel) divider bar. */
final class ParallelDividerMenu {
    interface Actions {
        void swap(ParallelDividerPlan.SwapPlan swap);
        void selectPreset(Preset preset);
        void moreLayouts();
        void resetAxis(Preset preset, Axis axis);
        void saveWorkspaceSet();
    }

    private ParallelDividerMenu() {}

    static WorkbenchDialog create(Activity activity, View anchor, ParallelDividerPlan plan, boolean canSwap, Actions actions) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "分屏操作", null, 272)
                .anchoredCenter(anchor)
                .menuSurface();
        if (canSwap) {
            dialog.row(WorkbenchIcon.Kind.SWITCH_MODE, plan.swap.label, plan.swap.detail,
                    false, false, () -> actions.swap(plan.swap));
            dialog.divider();
        }
        for (ParallelDividerPlan.LayoutSwitch option : plan.layoutSwitches) {
            WorkbenchIcon.Kind icon = option.targetPreset == Preset.FOUR_GRID
                    ? WorkbenchIcon.Kind.LAYOUT_GRID
                    : option.label.startsWith("上下")
                    ? WorkbenchIcon.Kind.SPLIT_HORIZONTAL
                    : WorkbenchIcon.Kind.SPLIT;
            dialog.row(icon, option.label, option.detail, false, false,
                    () -> actions.selectPreset(option.targetPreset));
        }
        if (plan.showMoreLayouts) {
            dialog.row(WorkbenchIcon.Kind.LAYOUT_GRID, "更多布局",
                    "选择 " + plan.preset.tileCount + " 窗排列方式", true, false, actions::moreLayouts);
        }
        if (plan.canResetFraction) {
            dialog.row(WorkbenchIcon.Kind.RESIZE, "恢复默认比例", "将此方向恢复均分", false, false,
                    () -> actions.resetAxis(plan.preset, plan.axis));
        }
        dialog.divider();
        dialog.row(WorkbenchIcon.Kind.COLLECTION, "保存应用组合", "保存当前窗口或添加到桌面",
                true, false, actions::saveWorkspaceSet);
        return dialog;
    }
}
