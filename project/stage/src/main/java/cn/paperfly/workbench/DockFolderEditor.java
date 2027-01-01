package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.widget.EditText;
import android.widget.Toast;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.DockEntry;
import cn.paperfly.workbench.model.WorkspaceOptions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Edits a local shortcut selection, then applies a single workspace options change. */
final class DockFolderEditor {
    private final Activity activity;
    private final Supplier<WorkspaceOptions> options;
    private final Consumer<WorkspaceOptions> update;
    private final Consumer<Dialog> show;
    private final Function<String, String> label;
    private final Supplier<List<String>> recent;

    DockFolderEditor(Activity activity, Supplier<WorkspaceOptions> options,
                     Consumer<WorkspaceOptions> update, Consumer<Dialog> show,
                     Function<String, String> label, Supplier<List<String>> recent) {
        this.activity = activity;
        this.options = options;
        this.update = update;
        this.show = show;
        this.label = label;
        this.recent = recent;
    }

    void create(String seed, Runnable saved) {
        if (seed != null && options.get().dockLocation(seed) == null
                && options.get().dockAppCount() >= WorkspaceOptions.MAX_DOCK_APPS) {
            limitReached();
            return;
        }
        List<String> initial = seed == null ? Collections.emptyList() : Collections.singletonList(seed);
        pick(initial, selection -> name(null, selection, saved));
    }

    void edit(String id, Runnable saved) {
        DockEntry folder = options.get().dockEntry(id);
        if (folder != null) pick(folder.members, selection -> {
            DockEntry current = options.get().dockEntry(id);
            if (current != null) {
                try {
                    update.accept(options.get().editDockFolder(id, current.name, selection));
                    saved.run();
                } catch (IllegalArgumentException error) {
                    limitReached();
                }
            }
        });
    }

    void rename(String id, Runnable saved) {
        DockEntry folder = options.get().dockEntry(id);
        if (folder != null) name(folder, folder.members, saved);
    }

    private void pick(List<String> initial, Consumer<List<String>> confirmed) {
        List<String> selection = new ArrayList<>(initial);
        AppPanel.Host host = new AppPanel.Host() {
            @Override public List<AppPanel.Item> selected() {
                List<AppPanel.Item> items = new ArrayList<>();
                for (int i = 0; i < selection.size(); i++) {
                    String component = selection.get(i);
                    items.add(new AppPanel.Item(i, component, label.apply(component), false, true, false, i, selection.size()));
                }
                return items;
            }
            @Override public void add(String component) {
                WorkspaceOptions current = options.get();
                int newShortcuts = current.dockLocation(component) == null ? 1 : 0;
                for (String selected : selection) {
                    if (current.dockLocation(selected) == null) newShortcuts++;
                }
                if (current.dockAppCount() + newShortcuts > WorkspaceOptions.MAX_DOCK_APPS) {
                    limitReached();
                    return;
                }
                AppTarget target = new AppTarget(component);
                selection.removeIf(value -> new AppTarget(value).packageName.equals(target.packageName));
                selection.add(target.component);
            }
            @Override public void remove(int id) {
                if (id >= 0 && id < selection.size()) selection.remove(id);
            }
            @Override public void move(int id, int delta) {
                int to = id + delta;
                if (id >= 0 && id < selection.size() && to >= 0 && to < selection.size()) {
                    Collections.swap(selection, id, to);
                }
            }
            @Override public void select(int id) {}
        };
        show.accept(new AppPanel(activity, host, () -> confirmed.accept(new ArrayList<>(selection)))
                .forFolder().recentApps(recent));
    }

    private void name(DockEntry folder, List<String> selection, Runnable saved) {
        String heading = folder == null ? "新建文件夹" : "重命名文件夹";
        WorkbenchDialog dialog = new WorkbenchDialog(activity, heading, null, 400).panelSurface();
        EditText input = WorkbenchUi.input(dialog.getContext(), "文件夹名称");
        input.setBackground(WorkbenchUi.field(dialog.getContext(),12));
        input.setSingleLine(true);
        input.setContentDescription("文件夹名称");
        if (folder != null) {
            input.setText(folder.name);
            input.setSelection(input.length());
        }
        dialog.body.addView(input);
        dialog.action("取消", false, dialog::dismiss);
        dialog.action("保存", true, () -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) {
                input.setError("请输入文件夹名称");
                return;
            }
            WorkspaceOptions current = options.get();
            try {
                if (folder == null) {
                    update.accept(current.createDockFolder(value, selection));
                } else {
                    DockEntry existing = current.dockEntry(folder.id);
                    if (existing == null) {
                        dialog.dismiss();
                        return;
                    }
                    update.accept(current.editDockFolder(existing.id, value, existing.members));
                }
                dialog.runAfterDismiss(saved);
            } catch (IllegalArgumentException error) {
                input.setError("请检查文件夹名称与固定应用数量");
            }
        });
        show.accept(dialog);
    }

    private void limitReached() {
        Toast.makeText(activity, "最多固定 " + WorkspaceOptions.MAX_DOCK_APPS + " 个应用", Toast.LENGTH_SHORT).show();
    }
}
