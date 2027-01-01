package cn.paperfly.workbench;

import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.view.Display;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Offer spatial canvas zoom/map controls and physical presentation display moves. */
final class SpatialDisplayPanel {
    private SpatialDisplayPanel() {}

    static WorkbenchDialog create(Activity host, SpatialCanvasController controller, SpatialCanvasSession board,
            StageExternalDisplay externalDisplay, Runnable openExternalPanel) {
        return create(host, null, controller, board, externalDisplay, openExternalPanel, null, null);
    }

    static WorkbenchDialog create(Activity host, View anchor, SpatialCanvasController controller,
                                  SpatialCanvasSession board, StageExternalDisplay externalDisplay,
                                  Runnable openExternalPanel, Runnable onBack, Runnable returnToStage) {
        WorkbenchDialog panel = new WorkbenchDialog(host, WorkspaceModeSpec.SPATIAL_LABEL + " · " + Math.round(board.zoom() * 100) + "%",
                "拖动窗口顶边三点移动，拖右下角调大小 · 滚轮缩放，触控板双指漫游", 400).panelSurface();
        if (anchor != null) panel.anchoredTo(anchor);
        if (onBack != null) panel.backAction("主菜单", onBack);

        LinearLayout canvasGroup = panel.settingsGroup("视野与小地图", WorkspaceModeSpec.SPATIAL_LABEL);
        boolean local = controller.localDisplay();
        boolean supported = local && controller.tiltSupported();
        panel.switchRowLive(canvasGroup, WorkbenchIcon.Kind.RAIL_TILTED, "重力体感",
                !local ? "移回本机屏幕后可用" : supported ? "倾斜设备移动视野，回正即停。触屏暂停，松手重新校准。"
                        : "设备缺少可用的传感器，可拖动画布或小地图",
                supported && controller.tiltEnabled(), supported, true, null, null, controller::setTiltEnabled);
        panel.settingsRow(canvasGroup, WorkbenchIcon.Kind.SPATIAL_CANVAS, "鸟瞰全局",
                "缩放至全局总览，轻点任意窗口回到精读", null, false, false, true, true, controller::fitBoard);
        if (board.size() > 1) {
            panel.settingsRow(canvasGroup, WorkbenchIcon.Kind.LAYOUT_GRID, "按三列重排窗口",
                    "按加入顺序对齐，保留窗口大小和裁切区域", null, false, false, true, true, controller::arrangeGrid);
        }
        if (board.focusedId() != null) {
            panel.settingsRow(canvasGroup, WorkbenchIcon.Kind.RESIZE, "精读当前窗口",
                    "将焦点窗口居中并适配屏幕视野", null, false, false, true, true,
                    () -> controller.align(board.focusedId()));
        }
        panel.settingsRow(canvasGroup, WorkbenchIcon.Kind.PLUS, "放大视野",
                "快捷键 Ctrl + Alt + =", null, false, false, true, true, () -> controller.zoom(1.25f));
        panel.settingsRow(canvasGroup, WorkbenchIcon.Kind.COLLAPSE, "缩小视野",
                "快捷键 Ctrl + Alt + −", null, false, false, true, true, () -> controller.zoom(.8f));
        panel.switchRowLive(canvasGroup, WorkbenchIcon.Kind.LAYOUT_GRID, "显示右上角小地图",
                "白框表示当前视野，绿色块表示选中窗口。轻点或拖动小地图可移动视野。", !controller.compact(), false,
                checked -> {
                    if (controller.compact() == checked) controller.toggleMap();
                });

        LinearLayout extGroup = panel.settingsGroup("外接显示器", "扩展屏幕");
        if (openExternalPanel != null) {
            panel.settingsRow(extGroup, WorkbenchIcon.Kind.DISPLAY, "外接显示器 · 扩展大屏",
                    "所有模式无缝投屏，本机变伴侣触控板与键盘", null, false, true, true, true, openExternalPanel);
        }
        boolean external = false;
        if (Build.VERSION.SDK_INT >= 31 && host.getDisplay() != null) {
            DisplayManager manager = host.getSystemService(DisplayManager.class);
            int current = host.getDisplay().getDisplayId();
            if (current != Display.DEFAULT_DISPLAY) {
                panel.settingsRow(extGroup, WorkbenchIcon.Kind.PHYSICAL_SCREEN, "移回本机屏幕",
                        "把无限屏移回本机主屏幕", null, false, false, false, true,
                        () -> externalDisplay.move(Display.DEFAULT_DISPLAY));
                external = true;
            }
            if (manager != null) {
                for (Display candidate : manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
                    if (candidate.getDisplayId() == current || !externalDisplay.canMove(candidate)) continue;
                    int id = candidate.getDisplayId();
                    panel.settingsRow(extGroup, WorkbenchIcon.Kind.PHYSICAL_SCREEN, "移到外屏 · " + candidate.getName(),
                            "由系统移动工作台，保留应用虚拟显示器", null, false, false, false, true,
                            () -> externalDisplay.move(id));
                    external = true;
                }
            }
        }
        if (!external && openExternalPanel == null) {
            TextView empty = WorkbenchUi.text(host,
                    "未发现允许扩展的有线显示器。使用系统镜像投屏时同样支持无限屏手势。",
                    12, WorkbenchUi.MUTED_READABLE);
            empty.setPadding(WorkbenchUi.dp(host, 14), WorkbenchUi.dp(host, 12),
                    WorkbenchUi.dp(host, 14), WorkbenchUi.dp(host, 12));
            empty.setLineSpacing(0f, 1.22f);
            extGroup.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        }

        if (returnToStage != null) {
            panel.action("切回台前调度", true, () -> panel.runAfterDismiss(returnToStage));
        }
        if (onBack != null) {
            panel.action("返回主菜单", false, () -> panel.runAfterDismiss(onBack));
        }
        return panel;
    }
}
