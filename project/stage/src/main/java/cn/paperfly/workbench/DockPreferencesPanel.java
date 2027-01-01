package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import cn.paperfly.workbench.model.DockEntry;
import cn.paperfly.workbench.model.WorkspaceOptions;
import cn.paperfly.workbench.model.WorkspaceOptions.DockDisplayMode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Settings for the fixed shortcuts and the unified bottom Dock display mode, with live in-place controls. */
final class DockPreferencesPanel {
    private static final DockDisplayMode[] MODES = DockDisplayMode.values();

    private final Activity activity;
    private final Supplier<WorkspaceOptions> options;
    private final Consumer<WorkspaceOptions> update;
    private final Consumer<Dialog> show;
    private final Function<String, String> label;
    private final DockFolderEditor folders;
    private final boolean hasEdgeBar;
    private final boolean translucentCapsule;
    private final View anchor;
    private final Runnable onBack;
    private final String backLabel;

    DockPreferencesPanel(Activity activity, Supplier<WorkspaceOptions> options,
                         Consumer<WorkspaceOptions> update, Consumer<Dialog> show,
                         Function<String, String> label, DockFolderEditor folders) {
        this(activity, options, update, show, label, folders, true, false, null, null, null);
    }

    DockPreferencesPanel(Activity activity, Supplier<WorkspaceOptions> options,
                         Consumer<WorkspaceOptions> update, Consumer<Dialog> show,
                         Function<String, String> label, DockFolderEditor folders,
                         boolean hasEdgeBar) {
        this(activity, options, update, show, label, folders, hasEdgeBar, false, null, null, null);
    }

    DockPreferencesPanel(Activity activity, Supplier<WorkspaceOptions> options,
                         Consumer<WorkspaceOptions> update, Consumer<Dialog> show,
                         Function<String, String> label, DockFolderEditor folders,
                         boolean hasEdgeBar, boolean translucentCapsule,
                         View anchor, Runnable onBack, String backLabel) {
        this.activity = activity;
        this.options = options;
        this.update = update;
        this.show = show;
        this.label = label;
        this.folders = folders;
        this.hasEdgeBar = hasEdgeBar;
        this.translucentCapsule = translucentCapsule;
        this.anchor = anchor;
        this.onBack = onBack;
        this.backLabel = (backLabel == null || backLabel.isEmpty()) ? "全部设置" : backLabel;
    }

    void display() {
        WorkspaceOptions current = options.get();
        DockDisplayMode activeMode = current.dockDisplayMode();
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "底部 Dock 栏",
                "常驻显示或随侧边胶囊同步悬浮唤出", 440).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) dialog.backAction(backLabel, onBack);

        LinearLayout displayGroup = dialog.settingsGroup("显示方式", "5 模式通用");
        Context c = dialog.getContext();
        LinearLayout modeBox = WorkbenchUi.column(c);
        int padH = WorkbenchUi.dp(c, 12);
        int padV = WorkbenchUi.dp(c, 10);
        modeBox.setPadding(padH, padV, padH, padV);

        String[] labels = new String[MODES.length];
        int selectedIndex = 0;
        for (int i = 0; i < MODES.length; i++) {
            labels[i] = MODES[i].label;
            if (MODES[i] == activeMode) selectedIndex = i;
        }
        TextView hintView = WorkbenchUi.text(c,
                DockMenuPresentation.detailFor(activeMode, hasEdgeBar, translucentCapsule),
                12.5f, WorkbenchUi.MUTED_READABLE);
        hintView.setLineSpacing(0f, 1.2f);

        WorkbenchUi.Choices modeChoices = new WorkbenchUi.Choices(c, labels, selectedIndex, index -> {
            if (index < 0 || index >= MODES.length) return;
            DockDisplayMode nextMode = MODES[index];
            hintView.setText(DockMenuPresentation.detailFor(nextMode, hasEdgeBar, translucentCapsule));
            WorkspaceOptions cur = options.get();
            if (cur.dockDisplayMode() != nextMode) {
                update.accept(new DockMenuPresentation(cur).selectMode(nextMode));
                dialog.fit();
            }
        });
        modeBox.addView(modeChoices, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
        hintLp.topMargin = WorkbenchUi.dp(c, 10);
        modeBox.addView(hintView, hintLp);
        displayGroup.addView(modeBox, new LinearLayout.LayoutParams(-1, -2));

        int count = current.dockAppCount();
        LinearLayout pinGroup = dialog.settingsGroup("固定应用与文件夹",
                "Dock 固定区 · " + count + "/" + WorkspaceOptions.MAX_DOCK_APPS);
        int entryCount = current.dockEntries.size();
        boolean canAddMore = count < WorkspaceOptions.MAX_DOCK_APPS;
        for (int i = 0; i < entryCount; i++) {
            DockEntry entry = current.dockEntries.get(i);
            String title = entry.isFolder() ? entry.name : label.apply(entry.component);
            String detail = entry.isFolder()
                    ? entry.members.size() + " 个应用"
                    : "轻点排序或取消固定";
            String badge = entry.isFolder() ? entry.members.size() + " 项" : "已固定";
            dialog.settingsRow(pinGroup,
                    entry.isFolder() ? WorkbenchIcon.Kind.FOLDER : WorkbenchIcon.Kind.APPS,
                    title, detail, badge, entry.isFolder(), true, true, true,
                    () -> edit(entry.id));
        }
        dialog.settingsRow(pinGroup, WorkbenchIcon.Kind.FOLDER, "新建文件夹",
                "收纳多个应用为一个入口", null, false, true, canAddMore, true,
                () -> folders.create(null, this::display));
        if (canAddMore) {
            dialog.settingsRow(pinGroup, WorkbenchIcon.Kind.PLUS, "添加固定应用",
                    "选择常驻 Dock 的应用", null, false, true, false, true, this::pick);
        }

        if (onBack != null) {
            dialog.action("返回" + backLabel, false, () -> dialog.runAfterDismiss(onBack));
        }
        show.accept(dialog);
    }

    private void edit(String id) {
        WorkspaceOptions current = options.get();
        DockEntry entry = current.dockEntry(id);
        if (entry == null) return;
        int index = current.dockEntries.indexOf(entry);
        WorkbenchDialog dialog = new WorkbenchDialog(activity,
                entry.isFolder() ? entry.name : label.apply(entry.component),
                entry.isFolder() ? "调整此 Dock 文件夹的位置与成员" : "调整此固定应用在 Dock 中的顺序",
                360).panelSurface().backAction("底部 Dock 栏", this::display);
        if (anchor != null) dialog.anchoredTo(anchor);

        LinearLayout group = dialog.settingsGroup("管理此项", "Dock 固定区");
        boolean canMoveBack = index > 0;
        boolean canMoveNext = index + 1 < current.dockEntries.size();
        if (canMoveBack) {
            dialog.settingsRow(group, WorkbenchIcon.Kind.BACK, "向前移动一位",
                    "调整在 Dock 栏中的排序位置", null, false, false, true, true,
                    () -> change(options.get().moveDockEntry(id, -1)));
        }
        if (canMoveNext) {
            dialog.settingsRow(group, WorkbenchIcon.Kind.NEXT, "向后移动一位",
                    "调整在 Dock 栏中的排序位置", null, false, false, true, true,
                    () -> change(options.get().moveDockEntry(id, 1)));
        }
        if (entry.isFolder()) {
            dialog.settingsRow(group, WorkbenchIcon.Kind.APPS, "编辑文件夹应用",
                    "增删或调整此文件夹内的应用", entry.members.size() + " 项", true, true, true, true,
                    () -> folders.edit(id, this::display));
            dialog.settingsRow(group, WorkbenchIcon.Kind.RENAME, "重命名文件夹",
                    "修改文件夹显示名称", null, false, true, true, true,
                    () -> folders.rename(id, this::display));
            dialog.settingsRow(group, WorkbenchIcon.Kind.REMOVE, "解散文件夹",
                    "成员将全部回到 Dock 固定区", null, false, false, false, true,
                    () -> change(options.get().dissolveDockFolder(id)));
        } else {
            dialog.settingsRow(group, WorkbenchIcon.Kind.CLOSE, "取消固定",
                    "从 Dock 固定区移除此应用（不影响运行中窗口）", null, false, false, false, true,
                    () -> change(options.get().pin(entry.component, false)));
        }
        dialog.action("返回 Dock 设置", false, () -> dialog.runAfterDismiss(this::display));
        show.accept(dialog);
    }

    private void change(WorkspaceOptions value) {
        update.accept(value);
        display();
    }

    private void pick() { pickPins(this::display); }

    void pickPins(Runnable afterClose) {
        AppPanel panel = new AppPanel(activity, new AppPanel.Host() {
            @Override public List<AppPanel.Item> selected() {
                List<String> pins = options.get().pinnedApps;
                List<AppPanel.Item> items = new ArrayList<>();
                for (int i = 0; i < pins.size(); i++) {
                    String component = pins.get(i);
                    items.add(new AppPanel.Item(i, component, label.apply(component), false, true, false, i, pins.size()));
                }
                return items;
            }
            @Override public void add(String component) {
                WorkspaceOptions current = options.get();
                DockEntry location = current.dockLocation(component);
                try {
                    update.accept(location != null && location.isFolder()
                            ? current.removeFromDockFolder(location.id, component) : current.pin(component, true));
                } catch (IllegalArgumentException error) {
                    Toast.makeText(activity, "最多固定 " + WorkspaceOptions.MAX_DOCK_APPS + " 个应用", Toast.LENGTH_SHORT).show();
                }
            }
            @Override public void remove(int id) {
                WorkspaceOptions current = options.get();
                if (id >= 0 && id < current.pinnedApps.size()) update.accept(current.pin(current.pinnedApps.get(id), false));
            }
            @Override public void move(int id, int delta) {
                WorkspaceOptions current = options.get();
                if (id >= 0 && id < current.pinnedApps.size()) {
                    DockEntry entry = current.dockLocation(current.pinnedApps.get(id));
                    if (entry != null) update.accept(current.moveDockEntry(entry.id, delta));
                }
            }
            @Override public void select(int id) {}
        }).forPins().onClose(afterClose);
        show.accept(panel);
    }
}
