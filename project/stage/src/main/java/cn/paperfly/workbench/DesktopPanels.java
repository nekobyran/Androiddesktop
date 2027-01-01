package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import cn.paperfly.workbench.model.DesktopTrayPreferences;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Item;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Placement;
import cn.paperfly.workbench.model.WindowPreferences;
import cn.paperfly.workbench.model.WindowPreferences.Option;
import cn.paperfly.workbench.model.WindowPreferences.TaskbarHeight;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static cn.paperfly.workbench.WorkbenchUi.dp;

/** PC launch and appearance actions are separate from the workbench's mode menu. */
final class DesktopPanels {
    private DesktopPanels() {}

    record Entry(String name, Drawable icon, Runnable open) {}

    static WorkbenchDialog start(Activity activity, View anchor, List<Entry> recent,
                                 Runnable apps, Runnable addShortcut, Runnable pins, Runnable settings,
                                 Runnable workspace) {
        return start(activity, anchor, recent, apps, addShortcut, pins, settings, workspace, false);
    }

    static WorkbenchDialog start(Activity activity, View anchor, List<Entry> recent,
                                 Runnable apps, Runnable addShortcut, Runnable pins, Runnable settings,
                                 Runnable workspace, boolean externalStage) {
        WorkbenchDialog menu = new WorkbenchDialog(activity, "开始", null, 330).menuSurface();
        if (anchor != null) menu.anchoredTo(anchor);
        Context context = menu.getContext();
        menu.row(WorkbenchIcon.Kind.SEARCH, "全部应用", "搜索并打开应用", true, false, apps);
        if (!recent.isEmpty()) {
            LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.START);
            row.setBaselineAligned(false);
            int count = Math.min(4, recent.size());
            for (int i = 0; i < count; i++) {
                Entry entry = recent.get(i);
                LinearLayout tile = WorkbenchUi.column(context);
                tile.setGravity(Gravity.CENTER);
                tile.setFocusable(true);
                tile.setContentDescription("切换到 " + entry.name());
                tile.setBackground(WorkbenchUi.touch(context, 0, 12));
                ImageView icon = new ImageView(context);
                Drawable.ConstantState state = entry.icon() == null ? null : entry.icon().getConstantState();
                icon.setImageDrawable(state != null ? state.newDrawable(context.getResources()).mutate()
                        : new WorkbenchIcon(WorkbenchIcon.Kind.APPS, WorkbenchUi.INK));
                AppPanel.applyIconClip(icon);
                tile.addView(icon, new LinearLayout.LayoutParams(dp(context, 35), dp(context, 35)));
                WorkbenchUi.space(tile, 4);
                TextView name = WorkbenchUi.text(context, entry.name(), 12, WorkbenchUi.INK);
                name.setSingleLine();
                name.setEllipsize(TextUtils.TruncateAt.END);
                name.setGravity(Gravity.CENTER);
                tile.addView(name, new LinearLayout.LayoutParams(-1, -2));
                tile.setOnClickListener(v -> menu.runAfterDismiss(entry.open()));
                row.addView(tile, new LinearLayout.LayoutParams(0, dp(context, 76), 1));
            }
            row.setWeightSum(4);
            menu.body.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        menu.row(WorkbenchIcon.Kind.SHORTCUT, "添加桌面快捷方式", null, true, false, addShortcut);
        menu.row(WorkbenchIcon.Kind.PIN, "固定到任务栏", "与 Dock 固定区同步", true, false, pins);
        menu.row(WorkbenchIcon.Kind.APPEARANCE, "桌面设置", "任务栏、图标、标题栏与壁纸", true, false, settings);
        menu.row(WorkbenchIcon.Kind.MENU, "工作台菜单",
                externalStage ? "切换模式、全局 DPI 或回到主页" : "切换模式或回到主页", true, false, workspace);
        return menu;
    }

    static WorkbenchDialog settings(Activity activity, Supplier<WindowPreferences> preferences, Runnable addShortcut,
                                    Runnable pins, Runnable background, Consumer<WindowPreferences> apply) {
        WindowPreferences current = preferences.get();
        WorkbenchDialog panel = new WorkbenchDialog(activity, "桌面设置", "长按或右键点击桌面空白处可打开", 380)
                .panelSurface();
        LinearLayout group = panel.settingsGroup("快捷方式", "PC 多窗口");
        panel.settingsRow(group, WorkbenchIcon.Kind.SHORTCUT, "添加桌面快捷方式", "可多选，添加后拖动排列",
                null, false, true, true, true, addShortcut);
        panel.settingsRow(group, WorkbenchIcon.Kind.PIN, "固定到任务栏", "与 Dock 固定区同步",
                null, false, true, true, true, pins);
        panel.settingsRow(group, WorkbenchIcon.Kind.PC_DESKTOP, "把 PC 入口添加到系统桌面",
                "用快捷方式直接进入 PC 多窗口，保留当前默认桌面",
                null, false, true, false, true, () -> WorkspaceShortcuts.pinDesktop(activity));

        WorkbenchUi.Choices height = choices(panel, "任务栏高度", new String[]{"紧凑", "标准", "加高"},
                current.taskbarHeight.ordinal());
        WorkbenchUi.Choices icons = choices(panel, "桌面图标大小", new String[]{"小", "标准", "大"},
                current.iconSize.ordinal());

        LinearLayout trayGroup = panel.settingsGroup("右下角拓展托盘", "长按任务栏托盘可直达");
        Map<Item, WorkbenchUi.Choices> trayChoices = new EnumMap<>(Item.class);
        trayChoices.put(Item.BLUETOOTH, trayRow(trayGroup, "蓝牙设备", "免权限显示耳机与外设，点击跳系统蓝牙",
                current.desktopTray.placement(Item.BLUETOOTH)));
        trayChoices.put(Item.VOLUME, trayRow(trayGroup, "音量控制", "任务栏喇叭图标与气泡滑块",
                current.desktopTray.placement(Item.VOLUME)));
        trayChoices.put(Item.POWER, trayRow(trayGroup, "功耗与温度", "按需显示实时整机功耗与温度",
                current.desktopTray.placement(Item.POWER)));
        trayChoices.put(Item.MEMORY, trayRow(trayGroup, "内存占用", "显示系统内存占用比例",
                current.desktopTray.placement(Item.MEMORY)));
        trayChoices.put(Item.SCREENSHOT, trayRow(trayGroup, "外屏截图", "连接外接显示器时一键截图",
                current.desktopTray.placement(Item.SCREENSHOT)));

        LinearLayout appearance = panel.settingsGroup("外观", null);
        android.widget.Switch add = panel.switchRow(appearance, WorkbenchIcon.Kind.PLUS,
                "显示桌面加号", "隐藏后仍可从开始菜单添加", !current.enabled(Option.HIDE_DESKTOP_ADD), null);
        android.widget.Switch compact = panel.switchRow(appearance, WorkbenchIcon.Kind.PC_DESKTOP,
                "紧凑标题栏", "降低高度并隐藏应用名称", current.enabled(Option.COMPACT_DESKTOP_TITLE), null);
        panel.settingsRow(appearance, WorkbenchIcon.Kind.IMAGE, "壁纸与亮度", "选择背景或减轻壁纸遮罩",
                null, false, true, false, true, background);
        panel.action("取消", false, panel::dismiss);
        panel.action("应用", true, () -> {
            EnumMap<Item, Placement> trayMap = new EnumMap<>(Item.class);
            for (Item item : Item.values()) {
                trayMap.put(item, Placement.values()[trayChoices.get(item).selected()]);
            }
            panel.runAfterDismiss(applyAppearance(preferences,
                    WindowPreferences.IconSize.values()[icons.selected()], TaskbarHeight.values()[height.selected()],
                    !add.isChecked(), compact.isChecked(), new DesktopTrayPreferences(trayMap), apply));
        });
        return panel;
    }

    private static WorkbenchUi.Choices trayRow(LinearLayout group, String title, String detail, Placement current) {
        Context c = group.getContext();
        LinearLayout box = WorkbenchUi.column(c);
        box.setPadding(dp(c, 12), dp(c, 9), dp(c, 12), dp(c, 9));
        TextView name = WorkbenchUi.text(c, title, 14, WorkbenchUi.INK);
        name.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        box.addView(name);
        TextView sub = WorkbenchUi.text(c, detail, 11.5f, WorkbenchUi.MUTED);
        sub.setPadding(0, dp(c, 2), 0, dp(c, 6));
        box.addView(sub);
        WorkbenchUi.Choices selector = new WorkbenchUi.Choices(c, new String[]{"外显", "托盘", "隐藏"}, current.ordinal());
        box.addView(selector, new LinearLayout.LayoutParams(-1, -2));
        group.addView(box, new LinearLayout.LayoutParams(-1, -2));
        return selector;
    }

    private static WorkbenchUi.Choices choices(WorkbenchDialog panel, String title, String[] labels, int selected) {
        Context context = panel.getContext();
        WorkbenchUi.Choices choices = new WorkbenchUi.Choices(context, labels, selected);
        int gap = dp(context, 8);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(gap, gap, gap, gap);
        panel.settingsGroup(title, null).addView(choices, lp);
        return choices;
    }

    // Capture the controls now, but merge them into the latest preferences after dismissal.
    static Runnable applyAppearance(Supplier<WindowPreferences> preferences, WindowPreferences.IconSize size,
                                    TaskbarHeight height, boolean hideAdd, boolean compact,
                                    Consumer<WindowPreferences> apply) {
        return applyAppearance(preferences, size, height, hideAdd, compact, null, apply);
    }

    static Runnable applyAppearance(Supplier<WindowPreferences> preferences, WindowPreferences.IconSize size,
                                    TaskbarHeight height, boolean hideAdd, boolean compact,
                                    DesktopTrayPreferences tray, Consumer<WindowPreferences> apply) {
        return () -> {
            WindowPreferences next = preferences.get().withIconSize(size).withTaskbarHeight(height)
                    .with(Option.HIDE_DESKTOP_ADD, hideAdd)
                    .with(Option.COMPACT_DESKTOP_TITLE, compact);
            if (tray != null) next = next.withDesktopTray(tray);
            apply.accept(next);
        };
    }
}
