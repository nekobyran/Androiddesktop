package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** An ordered fixed entry in the Dock. A folder contains launch shortcuts, not window identities. */
public final class DockEntry {
    public final String id;
    public final String name;
    public final String component;
    public final List<String> members;

    private DockEntry(String id, String name, String component, List<String> members) {
        this.id = id;
        this.name = name;
        this.component = component;
        this.members = members;
    }

    public static DockEntry app(String component) {
        AppTarget target = new AppTarget(component);
        return new DockEntry(appId(target.packageName), null, target.component, Collections.emptyList());
    }

    public static DockEntry folder(String id, String name, List<String> members) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid Dock folder identity");
        if (name == null || name.trim().isEmpty()) throw new IllegalArgumentException("Empty Dock folder name");
        if (members.isEmpty()) throw new IllegalArgumentException("Empty Dock folder");
        return new DockEntry(id, name.trim(), null, shortcutComponents(members, WorkspaceOptions.MAX_DOCK_APPS));
    }

    public boolean isFolder() { return component == null; }

    static String appId(String packageName) { return "app:" + packageName; }

    static List<String> shortcutComponents(List<String> values, int limit) {
        if (values.size() > limit) throw new IllegalArgumentException("Too many Dock entries");
        List<String> result = new ArrayList<>(values.size());
        Set<String> packages = new HashSet<>();
        for (String value : values) {
            if (value == null) throw new IllegalArgumentException("Missing Dock application");
            AppTarget target = new AppTarget(value);
            if (!packages.add(target.packageName)) throw new IllegalArgumentException("Duplicate Dock application");
            result.add(target.component);
        }
        return Collections.unmodifiableList(result);
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof DockEntry)) return false;
        DockEntry entry = (DockEntry) other;
        return id.equals(entry.id) && Objects.equals(name, entry.name)
                && Objects.equals(component, entry.component) && members.equals(entry.members);
    }

    @Override public int hashCode() { return Objects.hash(id, name, component, members); }
}
