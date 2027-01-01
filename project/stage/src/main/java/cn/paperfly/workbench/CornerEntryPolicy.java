package cn.paperfly.workbench;

import cn.paperfly.workbench.model.DesktopGestures;

/** A swipe must begin and finish on the same eligible task on the owner's physical screen. */
final class CornerEntryPolicy {
    record Target(int taskId, String packageName, DesktopGestures gestures, boolean desktop) {}

    static Target target(DesktopGestures enabled, int taskId, int displayId, int userId,
                         boolean visible, int activityType, int windowMode, String pkg) {
        if (enabled == DesktopGestures.OFF || taskId < 0 || displayId != 0 || userId != 0
                || !visible || pkg == null || pkg.isEmpty()) return null;
        if (activityType == 2) return new Target(taskId, pkg, enabled, true);
        if (!enabled.hasGlobal() || activityType != 1 || windowMode != 1) return null;
        if (TaskTerminationPolicy.isProtectedWorkbenchPackage(pkg) || pkg.equals("android")
                || pkg.equals("com.android.systemui") || pkg.endsWith(".permissioncontroller")
                || pkg.endsWith(".packageinstaller") || pkg.endsWith(".credentialmanager")) return null;
        return new Target(taskId, pkg, enabled.inApps(), false);
    }

    private CornerEntryPolicy() {}
}
