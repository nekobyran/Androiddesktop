package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceOptions;
import cn.paperfly.workbench.model.WorkspaceOptions.DockDisplayMode;

final class DockMenuPresentation {
    private final WorkspaceOptions options;
    final DockDisplayMode mode;
    final Row dockVisible, dockAutoHide;
    final boolean showsAutoHide;

    DockMenuPresentation(WorkspaceOptions options) { this(options, false); }

    DockMenuPresentation(WorkspaceOptions options, boolean parallel) {
        this.options = options;
        this.mode = options.dockDisplayMode();
        this.dockVisible = new Row("显示 Dock", options.dockVisible);
        this.dockAutoHide = new Row("跟随胶囊", options.dockAutoHide);
        this.showsAutoHide = false;
    }

    WorkspaceOptions selectMode(DockDisplayMode target) {
        return options.dockDisplayMode(target);
    }

    WorkspaceOptions toggleDockVisible() { return options.visible(!options.dockVisible); }
    WorkspaceOptions toggleDockAutoHide() { return options.autoHide(!options.dockAutoHide); }

    static String detailFor(DockDisplayMode mode, boolean hasEdgeBar, boolean translucentCapsule) {
        if (mode == DockDisplayMode.FOLLOW_CAPSULE) {
            if (hasEdgeBar) return "轻点或内滑侧边细条，胶囊与 Dock 同步悬浮展开";
            if (translucentCapsule) return "当前胶囊为半透明常驻，可改为「收成贴边细条」联动，或从主菜单展开";
            return "当前胶囊嵌在侧栏中，可从主菜单「展开 Dock」或将胶囊设为自由贴边联动";
        }
        return mode.detail;
    }

    static final class Row {
        final String label;
        final boolean checked;
        Row(String label, boolean checked) { this.label = label; this.checked = checked; }
    }
}
