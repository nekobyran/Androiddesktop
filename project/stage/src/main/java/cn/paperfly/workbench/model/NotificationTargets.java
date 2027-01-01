package cn.paperfly.workbench.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Opt-in per installed user and package. Never contains live window or notification data. */
public record NotificationTargets(Set<Target> enabled) {
    public static final NotificationTargets NONE = new NotificationTargets(Collections.emptySet());

    public record Target(String packageName, int userId) {
        public Target {
            WorkspaceLibrary.validatePackageName(packageName);
            if (userId < 0) throw new IllegalArgumentException("Invalid notification user");
        }
    }

    public NotificationTargets {
        enabled = Collections.unmodifiableSet(new LinkedHashSet<>(enabled));
        if (enabled.contains(null)) throw new IllegalArgumentException("Missing notification target");
    }

    public Target find(String packageName, int userId) {
        if (enabled.isEmpty()) return null;
        for (Target target : enabled) {
            if (target.userId == userId && target.packageName.equals(packageName)) return target;
        }
        return null;
    }

    public NotificationTargets with(Target target, boolean selected) {
        if (enabled.contains(target) == selected) return this;
        Set<Target> next = new LinkedHashSet<>(enabled);
        if (selected) next.add(target);
        else next.remove(target);
        return new NotificationTargets(next);
    }
}
