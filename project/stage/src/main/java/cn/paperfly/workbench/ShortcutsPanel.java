package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.model.DeepPressDragConfig;
import java.util.function.Consumer;

/** Structured touch-gesture and hardware-keyboard shortcuts reference panel with keycap badges. */
final class ShortcutsPanel {
    private ShortcutsPanel() {}

    static void openOverlayPermissionSettings(Activity activity) {
        try {
            activity.startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + activity.getPackageName())));
        } catch (RuntimeException unavailable) {
            android.widget.Toast.makeText(activity, "请在系统应用设置中允许工作台显示悬浮窗",
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    static void show(Activity activity, boolean gesturesEnabled, Runnable toggleGestures, Consumer<android.app.Dialog> show) {
        show(activity, null, gesturesEnabled, enabled -> toggleGestures.run(),
                DeepPressDragConfig.DEFAULT, null, show, null, "全部设置");
    }

    static void show(Activity activity, View anchor, boolean gesturesEnabled, Consumer<Boolean> setGestures,
                     Consumer<android.app.Dialog> show, Runnable onBack) {
        show(activity, anchor, gesturesEnabled, setGestures,
                DeepPressDragConfig.DEFAULT, null, show, onBack, "全部设置");
    }

    static void show(Activity activity, View anchor, boolean gesturesEnabled, Consumer<Boolean> setGestures,
                     Consumer<android.app.Dialog> show, Runnable onBack, String backLabel) {
        show(activity, anchor, gesturesEnabled, setGestures,
                DeepPressDragConfig.DEFAULT, null, show, onBack, backLabel);
    }

    static void show(Activity activity, View anchor, boolean gesturesEnabled, Consumer<Boolean> setGestures,
                     DeepPressDragConfig deepPressConfig, Consumer<DeepPressDragConfig> setDeepPress,
                     Consumer<android.app.Dialog> show, Runnable onBack, String backLabel) {
        show(activity, anchor, gesturesEnabled, setGestures, deepPressConfig, setDeepPress, show, onBack, backLabel,
                null, false, null);
    }

    static void show(Activity activity, View anchor, boolean gesturesEnabled, Consumer<Boolean> setGestures,
                     DeepPressDragConfig deepPressConfig, Consumer<DeepPressDragConfig> setDeepPress,
                     Consumer<android.app.Dialog> show, Runnable onBack, String backLabel,
                     String app, boolean preserveSingle, Consumer<Boolean> preserveLongPress) {
        show(activity, anchor, gesturesEnabled, setGestures, false, null,
                deepPressConfig, setDeepPress, show, onBack, backLabel, app, preserveSingle, preserveLongPress);
    }

    static void show(Activity activity, View anchor, boolean gesturesEnabled, Consumer<Boolean> setGestures,
                     boolean pcFourFingerBack, Consumer<Boolean> setPcFourFingerBack,
                     DeepPressDragConfig deepPressConfig, Consumer<DeepPressDragConfig> setDeepPress,
                     Consumer<android.app.Dialog> show, Runnable onBack, String backLabel,
                     String app, boolean preserveSingle, Consumer<Boolean> preserveLongPress) {
        String parentTitle = (backLabel == null || backLabel.isEmpty()) ? "全部设置" : backLabel;
        DeepPressDragConfig initialGrab = deepPressConfig == null ? DeepPressDragConfig.DEFAULT : deepPressConfig;
        final DeepPressDragConfig[] grabState = {initialGrab};
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "手势与快捷键",
                "跨窗拖放、触控手势与外接键盘", 480).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) dialog.backAction(parentTitle, onBack);
        Context c = dialog.getContext();

        LinearLayout grabGroup = dialog.settingsGroup("跨窗拖放", "触屏操作");
        if (app != null && preserveLongPress != null) {
            dialog.switchRowLive(grabGroup, WorkbenchIcon.Kind.TAP, "保留「" + app + "」的单指长按",
                    "仅在此应用停用单指抓取，避免干扰视频加速或按住说话。双指拖移和原生文件拖放仍可用。",
                    preserveSingle, true, preserveLongPress);
        }
        dialog.switchRowLive(grabGroup, WorkbenchIcon.Kind.SHORTCUT, "双指拖移",
                "在同一窗口先按住文件或图片，再按住第二指。出现浮卡后用第一指拖到目标窗口，松开任一指放下。",
                grabState[0].twoFingerDrag, true, checked -> {
                    grabState[0] = grabState[0].withTwoFingerDrag(checked);
                    if (setDeepPress != null) setDeepPress.accept(grabState[0]);
                });
        boolean overlay = VirtualDisplayDragCatcher.canUseOverlayCatcher(activity);
        dialog.settingsRow(grabGroup, WorkbenchIcon.Kind.FOLDER, "拖动原文件",
                overlay ? "来源应用还需支持系统拖放。若无法拖出，可用系统分享。"
                        : "点此允许工作台显示悬浮窗。无需此权限也可抓取文字、图片或使用系统分享。",
                overlay ? "已允许悬浮窗" : "缺少悬浮窗权限", overlay, true, true, true,
                () -> openOverlayPermissionSettings(activity));
        final LinearLayout[] durationBoxHolder = new LinearLayout[1];
        dialog.switchRowLive(grabGroup, WorkbenchIcon.Kind.SPLIT, "二段长按抓取文字与图片",
                "关闭后所有应用停止抓取文字和图片。支持原生拖放的文件不受此开关影响。",
                grabState[0].enabled, true, checked -> {
                    grabState[0] = grabState[0].withEnabled(checked);
                    if (durationBoxHolder[0] != null) {
                        durationBoxHolder[0].setAlpha(checked ? 1f : 0.45f);
                    }
                    if (setDeepPress != null) setDeepPress.accept(grabState[0]);
                });

        LinearLayout durationRow = WorkbenchUi.column(c);
        durationRow.setPadding(WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 12));
        durationRow.setAlpha(grabState[0].enabled ? 1f : 0.45f);
        durationBoxHolder[0] = durationRow;
        TextView durTitle = WorkbenchUi.text(c, "二段长按触发时长", 13, WorkbenchUi.MUTED_READABLE);
        durTitle.setPadding(0, 0, 0, WorkbenchUi.dp(c, 8));
        durationRow.addView(durTitle);

        LinearLayout segBar = new LinearLayout(c);
        segBar.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable segTrack = WorkbenchUi.shape(c, WorkbenchUi.FIELD, 10);
        segBar.setBackground(segTrack);
        int pad = WorkbenchUi.dp(c, 3);
        segBar.setPadding(pad, pad, pad, pad);
        final int[] presets = {
                DeepPressDragConfig.HOLD_FAST_MS,
                DeepPressDragConfig.HOLD_STANDARD_MS,
                DeepPressDragConfig.HOLD_STEADY_MS
        };
        final String[] labels = {"灵敏 0.7s", "标准 0.9s", "沉稳 1.2s"};
        TextView[] segButtons = new TextView[presets.length];
        Runnable syncSegs = () -> {
            int cur = grabState[0].holdDurationMs;
            int activeIdx = cur <= DeepPressDragConfig.HOLD_FAST_MS ? 0
                    : cur >= DeepPressDragConfig.HOLD_STEADY_MS ? 2 : 1;
            for (int i = 0; i < segButtons.length; i++) {
                boolean active = i == activeIdx;
                segButtons[i].setTextColor(active ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED_READABLE);
                segButtons[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
                segButtons[i].setBackground(active ? WorkbenchUi.shape(c, WorkbenchUi.ACCENT, 8) : null);
            }
        };
        for (int i = 0; i < presets.length; i++) {
            final int ms = presets[i];
            TextView btn = WorkbenchUi.text(c, labels[i], 13, WorkbenchUi.MUTED_READABLE);
            btn.setGravity(Gravity.CENTER);
            btn.setMinimumHeight(WorkbenchUi.dp(c, 36));
            btn.setOnClickListener(v -> {
                grabState[0] = grabState[0].withHoldDurationMs(ms);
                syncSegs.run();
                if (setDeepPress != null) setDeepPress.accept(grabState[0]);
            });
            segButtons[i] = btn;
            segBar.addView(btn, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        syncSegs.run();
        durationRow.addView(segBar, new LinearLayout.LayoutParams(-1, -2));
        grabGroup.addView(durationRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout toggleGroup = dialog.settingsGroup("手势开关", "全局触控");
        dialog.switchRowLive(toggleGroup, WorkbenchIcon.Kind.SHORTCUT, "多指全局手势",
                "三指横滑移动连排，四指/五指横滑切窗、捏合回桌面",
                gesturesEnabled, true, checked -> {
                    if (setGestures != null) setGestures.accept(checked);
                });
        dialog.switchRowLive(toggleGroup, WorkbenchIcon.Kind.BACK, "PC 模式四指轻点返回",
                "仅 PC 多窗口生效，四指快速轻点向当前焦点窗口发送返回",
                pcFourFingerBack, true, checked -> {
                    if (setPcFourFingerBack != null) setPcFourFingerBack.accept(checked);
                });
        dialog.settingsRow(toggleGroup, WorkbenchIcon.Kind.SHORTCUT, "外部手势 / URL 调用",
                "复制 paperfly:// 链接，供第三方手势软件调用",
                null, false, true, false, true,
                () -> UrlSchemePanel.show(activity, null, show));

        LinearLayout gestures = dialog.settingsGroup("触控与控件手势", "按屏幕区域");
        gestureRow(c, gestures, "文件与图片 · 跨窗拖放", "拖到目标窗口或顶部中央暂存。拖原文件需来源应用支持并允许工作台显示悬浮窗，也可用系统分享。", true);
        gestureRow(c, gestures, "三横线 · 轻点", "打开工作台菜单，点当前模式可切换模式。长按松手编辑胶囊按钮。", true);
        gestureRow(c, gestures, "全景屏 · 四指捏合 / 张开", "捏合查看全景布局，张开回到当前窗口", true);
        gestureRow(c, gestures, "无限屏 · 右上角", "轻点小地图下方的模式名称，可重排窗口或切回台前调度", true);
        gestureRow(c, gestures, "PC 多窗口 · 任务栏与桌面", "轻点开始键打开应用面板，长按或右键开始键打开工作台菜单；长按或右键任务栏空白处与应用图标可管理窗口与任务栏，长按或右键桌面空白处调整外观。", true);
        gestureRow(c, gestures, "PC 多窗口 · 四指轻点返回", "开启上方开关后，四指快速轻点可向当前焦点窗口发送返回", true);
        gestureRow(c, gestures, "贴边银条 · 轻点 / 向内轻滑", "展开悬浮胶囊，向边缘推回收起", true);
        gestureRow(c, gestures, "银条或按钮 · 长按", "拖动调高度或换边，原地松手编辑按钮", true);
        gestureRow(c, gestures, "连排分屏 · 三指左右滑动", "左右连排超出屏幕时，三指一起横滑可拖动整排窗口", true);
        gestureRow(c, gestures, "连排分屏 · 轻点银条再按住", "横向滑动快速切窗", true);
        gestureRow(c, gestures, "窗口顶边三点 · 轻点", "打开该窗口的菜单。多任务平铺和连排分屏还可拖动三点换位。", true);
        gestureRow(c, gestures, "分隔条 · 轻点 / 双击 / 拖动", "轻点管理相邻双窗，拖动调比例。台前调度中双击可交换两窗位置", true);
        gestureRow(c, gestures, "台前调度 · 定向切换", "轻点分屏窗口顶部三点，开启定向切换。点应用栏的单个应用只换这一窗，点分屏卡片仍整组切换。", true);
        gestureRow(c, gestures, "台前调度 · 拖入分屏", "从应用栏或 Dock 拖到主窗，高亮处就是松手后的位置", true);
        gestureRow(c, gestures, "Dock 图标 · 长按 / 向上拖", "管理应用或拖入分屏与替换格位", true);
        gestureRow(c, gestures, "四指 / 五指横滑与捏合", "切换相邻应用窗口或回到系统桌面", false);

        LinearLayout keys = dialog.settingsGroup("外接键盘快捷键", "实体键盘");
        shortcutRow(c, keys, "切换到下一个窗口", new String[]{"Alt", "Tab"}, true);
        shortcutRow(c, keys, "切换到上一个窗口", new String[]{"Alt", "Shift", "Tab"}, true);
        shortcutRow(c, keys, "显示 / 隐藏 Dock 栏", new String[]{"Ctrl", "Alt", "D"}, true);
        shortcutRow(c, keys, "添加应用到工作台", new String[]{"Ctrl", "Alt", "N"}, false);

        dialog.action(onBack != null ? "返回" + parentTitle : "完成", false, () -> {
            if (onBack != null) dialog.runAfterDismiss(onBack);
            else dialog.dismiss();
        });
        show.accept(dialog);
    }

    private static void gestureRow(Context c, LinearLayout parent, String gesture, String effect, boolean divider) {
        LinearLayout row = WorkbenchUi.column(c);
        row.setPadding(WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 11), WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 11));
        TextView title = WorkbenchUi.text(c, gesture, 14, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(title);
        TextView desc = WorkbenchUi.text(c, effect, 12, WorkbenchUi.MUTED_READABLE);
        desc.setPadding(0, WorkbenchUi.dp(c, 4), 0, 0);
        desc.setLineSpacing(0f, 1.2f);
        row.addView(desc);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        if (divider) addHairline(c, parent);
    }

    private static void shortcutRow(Context c, LinearLayout parent, String action, String[] caps, boolean divider) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(WorkbenchUi.dp(c, 48));
        row.setPadding(WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 8));
        TextView title = WorkbenchUi.text(c, action, 14, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout capRow = new LinearLayout(c);
        capRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < caps.length; i++) {
            if (i > 0) {
                TextView plus = WorkbenchUi.text(c, "+", 12, WorkbenchUi.MUTED_READABLE);
                plus.setPadding(WorkbenchUi.dp(c, 4), 0, WorkbenchUi.dp(c, 4), 0);
                capRow.addView(plus);
            }
            TextView cap = WorkbenchUi.text(c, caps[i], 12, WorkbenchUi.ACCENT);
            cap.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            cap.setPadding(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 4));
            android.graphics.drawable.GradientDrawable capBg = WorkbenchUi.shape(c, WorkbenchUi.TILE, 7);
            capBg.setStroke(Math.max(1, WorkbenchUi.dp(c, 1)), WorkbenchUi.RIM);
            cap.setBackground(capBg);
            capRow.addView(cap);
        }
        row.addView(capRow);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        if (divider) addHairline(c, parent);
    }

    private static void addHairline(Context c, LinearLayout parent) {
        View line = new View(c);
        line.setBackgroundColor(WorkbenchUi.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, WorkbenchUi.dp(c, .65f)));
        lp.setMargins(WorkbenchUi.dp(c, 12), 0, WorkbenchUi.dp(c, 12), 0);
        parent.addView(line, lp);
    }
}
