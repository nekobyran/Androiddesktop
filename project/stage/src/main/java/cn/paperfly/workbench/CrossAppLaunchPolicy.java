package cn.paperfly.workbench;

import java.util.List;

/** Pure decision policy for cross-app launches between helper-owned virtual displays. */
final class CrossAppLaunchPolicy {
    private CrossAppLaunchPolicy() {}

    static final class WindowSnapshot {
        final String windowId;
        final int displayId;
        final String packageName;
        final int userId;
        final int taskId;
        final Object taskToken;
        final boolean active;
        final boolean additionalInstance;
        final String entryClass;

        WindowSnapshot(String windowId, int displayId, String packageName, int userId,
                       int taskId, Object taskToken, boolean active, boolean additionalInstance) {
            this(windowId, displayId, packageName, userId, taskId, taskToken, active, additionalInstance, null);
        }

        WindowSnapshot(String windowId, int displayId, String packageName, int userId,
                       int taskId, Object taskToken, boolean active, boolean additionalInstance, String entryClass) {
            this.entryClass = entryClass;
            this.windowId = windowId;
            this.displayId = displayId;
            this.packageName = packageName;
            this.userId = userId;
            this.taskId = taskId;
            this.taskToken = taskToken;
            this.active = active;
            this.additionalInstance = additionalInstance;
        }
    }

    static final class RootSnapshot {
        final int taskId;
        final int displayId;
        final int userId;
        final boolean visible;
        final String basePackageName;
        final String topPackageName;
        final Object token;
        final boolean isolated;
        final String launcherClass;
        final String soleActivityClass;

        RootSnapshot(int taskId, int displayId, int userId, boolean visible,
                     String basePackageName, String topPackageName, Object token, boolean isolated) {
            this(taskId, displayId, userId, visible, basePackageName, topPackageName, token, isolated, null);
        }

        RootSnapshot(int taskId, int displayId, int userId, boolean visible,
                     String basePackageName, String topPackageName, Object token, boolean isolated, String launcherClass) {
            this(taskId, displayId, userId, visible, basePackageName, topPackageName, token, isolated,
                    launcherClass, null);
        }

        RootSnapshot(int taskId, int displayId, int userId, boolean visible,
                     String basePackageName, String topPackageName, Object token, boolean isolated,
                     String launcherClass, String soleActivityClass) {
            this.soleActivityClass = soleActivityClass;
            this.launcherClass = launcherClass;
            this.taskId = taskId;
            this.displayId = displayId;
            this.userId = userId;
            this.visible = visible;
            this.basePackageName = basePackageName;
            this.topPackageName = topPackageName;
            this.token = token;
            this.isolated = isolated;
        }

        boolean isLauncherFor(WindowSnapshot window) {
            return launcherClass != null && launcherClass.equals(window.entryClass);
        }
    }

    static final class HandoffPlan {
        final String targetWindowId;
        final int targetDisplayId;
        final int sourceDisplayId;
        final int taskId;
        final Object taskToken;
        final boolean targetWasPaused;
        final boolean requireSoleEntry;

        HandoffPlan(String targetWindowId, int targetDisplayId, int sourceDisplayId,
                    int taskId, Object taskToken, boolean targetWasPaused) {
            this(targetWindowId, targetDisplayId, sourceDisplayId, taskId, taskToken, targetWasPaused, false);
        }

        HandoffPlan(WindowSnapshot target, RootSnapshot root) {
            this(target.windowId, target.displayId, root.displayId, root.taskId, root.token, !target.active,
                    root.taskId != target.taskId && (!root.visible || !root.isLauncherFor(target)));
        }

        private HandoffPlan(String targetWindowId, int targetDisplayId, int sourceDisplayId,
                            int taskId, Object taskToken, boolean targetWasPaused, boolean requireSoleEntry) {
            this.requireSoleEntry = requireSoleEntry;
            this.targetWindowId = targetWindowId;
            this.targetDisplayId = targetDisplayId;
            this.sourceDisplayId = sourceDisplayId;
            this.taskId = taskId;
            this.taskToken = taskToken;
            this.targetWasPaused = targetWasPaused;
        }
    }

    /**
     * Never move a shared container, wrong display/user, Home, or PiP task.
     * On virtual displays, a standalone leaf root may report either empty children or itself.
     */
    static boolean isIsolatedOnDisplay(int taskId, int actualDisplayId, int expectedDisplayId,
                                       int actualUserId, int expectedUserId,
                                       int activityType, int windowingMode, int[] children) {
        if (taskId < 0 || actualDisplayId != expectedDisplayId || actualUserId != expectedUserId
                || expectedUserId < 0 || activityType != 1 || windowingMode != 1) {
            return false;
        }
        return children == null || children.length == 0
                || (children.length == 1 && children[0] == taskId);
    }

    /**
     * Detects when an owned source display has a visible standalone root task belonging to
     * another application window already open in this stage session.
     */
    static HandoffPlan findCrossAppHandoff(int sourceDisplayId,
                                           List<WindowSnapshot> windows,
                                           List<RootSnapshot> roots) {
        return findCrossAppHandoff(sourceDisplayId, windows, roots, true);
    }

    static HandoffPlan findCrossAppHandoff(int sourceDisplayId,
                                           List<WindowSnapshot> windows,
                                           List<RootSnapshot> roots,
                                           boolean requireToken) {
        if (sourceDisplayId <= 0 || windows == null || windows.size() < 2 || roots == null || roots.isEmpty()) {
            return null;
        }
        WindowSnapshot source = findWindowByDisplay(windows, sourceDisplayId);
        if (source == null || !source.active || source.packageName == null) return null;

        for (WindowSnapshot target : windows) {
            if (target == null || target.displayId == sourceDisplayId) continue;
            RootSnapshot root = findDisplacedTask(target, windows, roots, requireToken);
            if (root == null || root.displayId != sourceDisplayId || root.taskId == source.taskId
                    || (root.userId == source.userId && source.packageName.equals(root.basePackageName))) continue;
            // A displaced paused task can still be hidden. Do not switch away from a visible
            // receiver to reveal an underlying task while the receiver is handling the request.
            if (!root.visible && (target.active || hasVisibleReceiver(root, roots))) continue;
            return new HandoffPlan(target, root);
        }
        return null;
    }

    private static boolean hasVisibleReceiver(RootSnapshot displaced, List<RootSnapshot> roots) {
        for (RootSnapshot other : roots) {
            if (other != null && other.visible && other.displayId == displaced.displayId
                    && other.userId == displaced.userId && other.taskId != displaced.taskId
                    && displaced.basePackageName.equals(other.basePackageName)) return true;
        }
        return false;
    }

    /**
     * Fallback for rail resume: if the target window's display has no root tasks because another
     * owned display (or display 0 for an exact verified task identity) pulled its task away, locate
     * that displaced standalone root task so it can be moved back before resuming visibility.
     */
    static RootSnapshot findDisplacedTask(WindowSnapshot target,
                                          List<WindowSnapshot> windows,
                                          List<RootSnapshot> roots) {
        return findDisplacedTask(target, windows, roots, true);
    }

    static RootSnapshot findDisplacedTask(WindowSnapshot target,
                                          List<WindowSnapshot> windows,
                                          List<RootSnapshot> roots,
                                          boolean requireToken) {
        if (target == null || target.displayId <= 0 || target.packageName == null || target.userId < 0
                || target.windowId == null || windows == null || roots == null || roots.isEmpty()) {
            return null;
        }
        // A new root alongside a resident (even a paused, invisible one) is independent.
        // Moving a share relay mid-launch can stop it, change density and lose its successor.
        RootSnapshot exact = null;
        for (RootSnapshot root : roots) {
            if (root == null) continue;
            if (root.displayId == target.displayId) return null;
            boolean sameId = target.taskId >= 0 && root.taskId == target.taskId;
            boolean sameToken = target.taskToken != null && target.taskToken.equals(root.token);
            if (!sameId && !sameToken) continue;
            // A reused id or mismatched token must never fall through to package matching.
            if (exact != null || !sameId || (requireToken && !sameToken)
                    || !root.isolated || root.userId != target.userId
                    || !target.packageName.equals(root.basePackageName)) return null;
            exact = root;
        }
        if (exact != null) {
            if (exact.displayId == 0) return !target.active && !exact.visible ? exact : null;
            WindowSnapshot host = findWindowByDisplay(windows, exact.displayId);
            if (host == null || host.taskId == exact.taskId
                    || (exact.token != null && exact.token.equals(host.taskToken))) return null;
            return exact;
        }

        // Only a unique replacement of the configured launcher can fill an orphaned window.
        // A receiver, its next activity or a sibling instance is not evidence of displacement.
        if (target.additionalInstance || target.entryClass == null) return null;
        for (WindowSnapshot window : windows) {
            if (window != null && window.displayId != target.displayId && window.userId == target.userId
                    && target.packageName.equals(window.packageName)) return null;
        }
        RootSnapshot replacement = null;
        for (RootSnapshot root : roots) {
            if (root == null || root.userId != target.userId
                    || !target.packageName.equals(root.basePackageName)) continue;
            if (replacement != null || root.displayId <= 0 || !root.isolated
                    || (requireToken && root.token == null)
                    || !target.packageName.equals(root.topPackageName)) return null;
            WindowSnapshot host = findWindowByDisplay(windows, root.displayId);
            if (host == null || host.userId != target.userId || root.taskId == host.taskId
                    || (root.token != null && root.token.equals(host.taskToken))) return null;
            if (!root.visible || !root.isLauncherFor(target)) {
                // A completed share can replace both the receiver and the old resident with
                // a single home activity, while retaining the original non-MAIN base intent.
                // Never infer this from a package name, a picker or a nested home activity.
                if (root.taskId < 0 || root.token == null || target.taskId < 0 || target.taskToken == null
                        || !target.entryClass.equals(root.soleActivityClass)
                        || (!root.visible && (host.active || target.active))
                        || !hasCallerRoot(host, roots)) return null;
            }
            replacement = root;
        }
        return replacement;
    }

    private static boolean hasCallerRoot(WindowSnapshot host, List<RootSnapshot> roots) {
        if (host.taskToken == null || host.taskId < 0 || host.packageName == null) return false;
        for (RootSnapshot root : roots) {
            if (root != null && root.displayId == host.displayId && root.userId == host.userId
                    && root.taskId == host.taskId && host.taskToken.equals(root.token)
                    && host.packageName.equals(root.basePackageName) && root.isolated) return true;
        }
        return false;
    }

    static WindowSnapshot findWindowByDisplay(List<WindowSnapshot> windows, int displayId) {
        for (WindowSnapshot window : windows) {
            if (window != null && window.displayId == displayId) return window;
        }
        return null;
    }
}
