package cn.paperfly.workbench;

import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.DockEntry;
import cn.paperfly.workbench.model.WorkspaceOptions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Stable Dock rows. A shortcut binds one running instance while other instances remain visible. */
final class DockModel {
    static final int PINNED = 0, RUNNING = 1, RECENT = 2;

    static final class Window {
        final int id, userId;
        final String component, packageName;

        Window(int id, String component) { this(id,component,0); }
        Window(int id, String component, int userId) {
            AppTarget target = new AppTarget(component);
            this.id = id;
            this.userId = userId;
            this.component = target.component;
            packageName = target.packageName;
        }
    }

    static final class Entry {
        final int id, section;
        final String key, component;
        final DockEntry fixed;
        final List<Entry> children;

        Entry(int id, int section, String key, String component, DockEntry fixed, List<Entry> children) {
            this.id = id;
            this.section = section;
            this.key = key;
            this.component = component;
            this.fixed = fixed;
            this.children = children;
        }
    }

    static List<Entry> entries(List<String> pins, List<Window> windows, List<String> recent) {
        return entries(new WorkspaceOptions(pins, Collections.emptyList(), Collections.emptySet(), true, false), windows, recent);
    }

    static List<Entry> entries(WorkspaceOptions options, List<Window> windows, List<String> recent) {
        List<Entry> result = new ArrayList<>();
        Set<Integer> bound = new HashSet<>();
        Map<String, Window> firstWindow = new HashMap<>();
        Set<String> runningPackages = new HashSet<>();
        for (Window window : windows) {
            runningPackages.add(window.packageName);
            if (window.userId == 0) firstWindow.putIfAbsent(window.packageName, window);
        }

        for (DockEntry fixed : options.dockEntries) {
            if (fixed.isFolder()) {
                List<Entry> children = new ArrayList<>();
                for (String component : fixed.members) children.add(shortcut(component, null, firstWindow, bound));
                result.add(new Entry(-1, PINNED, fixed.id, null, fixed, Collections.unmodifiableList(children)));
            } else {
                result.add(shortcut(fixed.component, fixed, firstWindow, bound));
            }
        }
        for (Window window : windows) {
            if (!bound.contains(window.id))
                result.add(new Entry(window.id, RUNNING, "window:" + window.id, window.component, null, Collections.emptyList()));
        }
        Set<String> packages = new HashSet<>(runningPackages);
        int count = 0;
        for (String value : recent) {
            if (value == null) continue;
            AppTarget app;
            try { app = new AppTarget(value); }
            catch (IllegalArgumentException invalid) { continue; }
            if (options.dockLocation(app.component) != null || !packages.add(app.packageName)) continue;
            result.add(new Entry(-1, RECENT, "app:" + app.packageName, app.component, null, Collections.emptyList()));
            if (++count == 3) break;
        }
        return result;
    }

    private static Entry shortcut(String component, DockEntry fixed, Map<String, Window> firstWindow, Set<Integer> bound) {
        AppTarget app = new AppTarget(component);
        Window window = firstWindow.get(app.packageName);
        if (window != null) bound.add(window.id);
        return new Entry(window == null ? -1 : window.id, PINNED, "app:" + app.packageName,
                app.component, fixed, Collections.emptyList());
    }
}
