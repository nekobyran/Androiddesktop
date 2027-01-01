package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Pure Java decision policy for terminating a closed single window's tasks and background process. */
final class TaskTerminationPolicy {
    static final String WORKBENCH_PACKAGE = BuildConfig.APPLICATION_ID;
    static final String PREVIEW_WORKBENCH_PACKAGE = "cn.paperfly.workbench.v2";

    private TaskTerminationPolicy() {}

    static boolean isProtectedWorkbenchPackage(String packageName) {
        return WORKBENCH_PACKAGE.equals(packageName) || PREVIEW_WORKBENCH_PACKAGE.equals(packageName);
    }

    static final class PeerWindow {
        final String packageName;
        final int userId;

        PeerWindow(String packageName, int userId) {
            this.packageName = packageName;
            this.userId = userId;
        }
    }

    static final class OwnedTask {
        final int taskId;
        final int displayId;
        final int userId;
        final String basePackage;
        final String topPackage;

        OwnedTask(int taskId, int displayId, int userId, String basePackage, String topPackage) {
            this.taskId = taskId;
            this.displayId = displayId;
            this.userId = userId;
            this.basePackage = basePackage;
            this.topPackage = topPackage;
        }
    }

    static final class Plan {
        final List<Integer> taskIdsToRemove;
        final boolean forceStop;
        final boolean hasOtherTasksOnDisplay;

        Plan(List<Integer> taskIdsToRemove, boolean forceStop, boolean hasOtherTasksOnDisplay) {
            this.taskIdsToRemove = Collections.unmodifiableList(new ArrayList<>(taskIdsToRemove));
            this.forceStop = forceStop;
            this.hasOtherTasksOnDisplay = hasOtherTasksOnDisplay;
        }
    }

    static boolean canForceStop(String targetPackage, int targetUser, Collection<PeerWindow> remainingWindows) {
        if (targetPackage == null || targetPackage.isEmpty()) return false;
        if (isProtectedWorkbenchPackage(targetPackage)) return false;
        if (targetUser < 0) return false;
        if (remainingWindows != null) {
            for (PeerWindow peer : remainingWindows) {
                if (peer != null && peer.userId == targetUser && targetPackage.equals(peer.packageName)) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean matchesTargetPackage(OwnedTask task, String targetPackage) {
        if (task == null || targetPackage == null || targetPackage.isEmpty()) return false;
        if (task.basePackage != null && !task.basePackage.isEmpty()) {
            return targetPackage.equals(task.basePackage);
        }
        if (task.topPackage != null && !task.topPackage.isEmpty()) {
            return targetPackage.equals(task.topPackage);
        }
        return true;
    }

    static Plan plan(int ownedDisplayId, String targetPackage, int targetUser, int knownTaskId,
                     List<OwnedTask> displayTasks, Collection<PeerWindow> remainingWindows,
                     Collection<Integer> remainingTaskIds) {
        return plan(ownedDisplayId, targetPackage, targetUser, knownTaskId,
                displayTasks, remainingWindows, remainingTaskIds, true);
    }

    static Plan plan(int ownedDisplayId, String targetPackage, int targetUser, int knownTaskId,
                     List<OwnedTask> displayTasks, Collection<PeerWindow> remainingWindows,
                     Collection<Integer> remainingTaskIds, boolean allowForceStop) {
        boolean forceStop = allowForceStop && canForceStop(targetPackage, targetUser, remainingWindows);
        Set<Integer> removeIds = new LinkedHashSet<>();
        boolean hasOtherTasks = false;
        if (ownedDisplayId > 0 && displayTasks != null) {
            for (OwnedTask task : displayTasks) {
                if (task == null || task.displayId != ownedDisplayId || task.taskId < 0) continue;
                if (task.userId != targetUser
                        || (remainingTaskIds != null && remainingTaskIds.contains(task.taskId))) {
                    hasOtherTasks = true;
                    continue;
                }
                if (matchesTargetPackage(task, targetPackage)) {
                    if (isProtectedWorkbenchPackage(targetPackage)
                            || (!allowForceStop && knownTaskId >= 0 && task.taskId != knownTaskId)) {
                        hasOtherTasks = true;
                    } else {
                        removeIds.add(task.taskId);
                    }
                } else {
                    hasOtherTasks = true;
                }
            }
        }
        if (knownTaskId >= 0
                && targetPackage != null
                && !targetPackage.isEmpty()
                && !isProtectedWorkbenchPackage(targetPackage)
                && (remainingTaskIds == null || !remainingTaskIds.contains(knownTaskId))) {
            removeIds.add(knownTaskId);
        }
        return new Plan(new ArrayList<>(removeIds), forceStop, hasOtherTasks);
    }

    static boolean hasPlannedTasksRemaining(int ownedDisplayId, Plan plan, List<OwnedTask> displayTasks) {
        if (ownedDisplayId <= 0 || plan == null || plan.taskIdsToRemove.isEmpty() || displayTasks == null) {
            return false;
        }
        Set<Integer> plannedRemovalIds = new LinkedHashSet<>(plan.taskIdsToRemove);
        for (OwnedTask task : displayTasks) {
            if (task != null && task.displayId == ownedDisplayId && plannedRemovalIds.contains(task.taskId)) {
                return true;
            }
        }
        return false;
    }

    static boolean needsFallbackHandoff(int ownedDisplayId, Plan plan, int removedTasks,
                                        boolean forceStopped, List<OwnedTask> remainingDisplayTasks) {
        if (ownedDisplayId <= 0 || plan == null) return false;
        if (remainingDisplayTasks == null) return true;
        Set<Integer> plannedRemovalIds = new LinkedHashSet<>(plan.taskIdsToRemove);
        boolean hasLingeringTargetTask = false;
        for (OwnedTask task : remainingDisplayTasks) {
            if (task == null || task.displayId != ownedDisplayId || task.taskId < 0) continue;
            if (!plannedRemovalIds.contains(task.taskId)) {
                return true;
            }
            hasLingeringTargetTask = true;
        }
        if (!hasLingeringTargetTask) return false;
        return removedTasks <= 0 && !forceStopped;
    }
}
