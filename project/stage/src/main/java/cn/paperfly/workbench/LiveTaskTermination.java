package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Shell-side adapter that removes owned display tasks and force-stops closed apps. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveTaskTermination {
    private static final long FORCE_STOP_COMMAND_TIMEOUT_SECONDS = 5;
    private static final long DRAIN_POLL_INTERVAL_MS = 15L;
    private static final int DRAIN_MAX_POLLS = 10;
    private static final int DRAIN_RETRY_REMOVE_ATTEMPT = 3;

    private LiveTaskTermination() {}

    static final class Result {
        final int removedTasks;
        final boolean forceStopped;
        final boolean needsFallbackHandoff;

        Result(int removedTasks, boolean forceStopped, boolean needsFallbackHandoff) {
            this.removedTasks = removedTasks;
            this.forceStopped = forceStopped;
            this.needsFallbackHandoff = needsFallbackHandoff;
        }
    }

    private static final class DisplaySnapshot {
        final List<TaskTerminationPolicy.OwnedTask> tasks;
        final Map<Integer, Object> tokensByTaskId;

        DisplaySnapshot(List<TaskTerminationPolicy.OwnedTask> tasks, Map<Integer, Object> tokensByTaskId) {
            this.tasks = tasks;
            this.tokensByTaskId = tokensByTaskId;
        }
    }

    static Result terminate(int ownedDisplayId, String targetPackage, int targetUser, int knownTaskId,
                            Collection<TaskTerminationPolicy.PeerWindow> remainingWindows,
                            Collection<Integer> remainingTaskIds) {
        return terminate(ownedDisplayId, targetPackage, targetUser, knownTaskId,
                remainingWindows, remainingTaskIds, true);
    }

    static Result terminate(int ownedDisplayId, String targetPackage, int targetUser, int knownTaskId,
                            Collection<TaskTerminationPolicy.PeerWindow> remainingWindows,
                            Collection<Integer> remainingTaskIds, boolean allowForceStop) {
        DisplaySnapshot snapshot = snapshotDisplayTasks(ownedDisplayId);
        TaskTerminationPolicy.Plan plan = TaskTerminationPolicy.plan(
                ownedDisplayId, targetPackage, targetUser, knownTaskId,
                snapshot.tasks, remainingWindows, remainingTaskIds, allowForceStop);
        // Hide the closing task(s) before removal/force-stop so OEM transitions or display
        // teardown cannot flash their surface behind a wallpaper-backed host on display 0.
        hidePlannedTasks(plan.taskIdsToRemove, snapshot.tokensByTaskId);
        int removed = 0;
        for (int taskId : plan.taskIdsToRemove) {
            if (removeTask(taskId)) removed++;
        }
        boolean forceStopped = false;
        if (plan.forceStop) {
            forceStopped = forceStopPackage(targetPackage, targetUser);
        }
        List<TaskTerminationPolicy.OwnedTask> remaining = inspectDisplayTasksOrNull(ownedDisplayId);
        if (remaining != null && (removed > 0 || forceStopped)) {
            for (int attempt = 0; attempt < DRAIN_MAX_POLLS
                    && TaskTerminationPolicy.hasPlannedTasksRemaining(ownedDisplayId, plan, remaining);
                    attempt++) {
                if (attempt == DRAIN_RETRY_REMOVE_ATTEMPT) {
                    for (int taskId : plan.taskIdsToRemove) {
                        if (removeTask(taskId)) removed++;
                    }
                }
                try {
                    Thread.sleep(DRAIN_POLL_INTERVAL_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
                remaining = inspectDisplayTasksOrNull(ownedDisplayId);
                if (remaining == null) break;
            }
        }
        boolean needsFallbackHandoff = TaskTerminationPolicy.needsFallbackHandoff(
                ownedDisplayId, plan, removed, forceStopped, remaining);
        return new Result(removed, forceStopped, needsFallbackHandoff);
    }

    private static void hidePlannedTasks(List<Integer> taskIds, Map<Integer, Object> tokensByTaskId) {
        if (taskIds.isEmpty() || tokensByTaskId.isEmpty()) return;
        List<Object> tokens = new ArrayList<>();
        for (int taskId : taskIds) {
            Object token = tokensByTaskId.get(taskId);
            if (token != null) tokens.add(token);
        }
        if (tokens.isEmpty()) return;
        try {
            LiveTaskTransaction transactions = new LiveTaskTransaction();
            Object transaction = transactions.create();
            for (Object token : tokens) {
                transactions.setHidden(transaction, token, true);
                transactions.setFocusableIfSupported(transaction, token, false);
            }
            transactions.apply(transaction);
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to hide closing tasks before termination", error);
        }
    }

    private static DisplaySnapshot snapshotDisplayTasks(int displayId) {
        List<TaskTerminationPolicy.OwnedTask> result = new ArrayList<>();
        Map<Integer, Object> tokens = new HashMap<>();
        if (displayId <= 0) return new DisplaySnapshot(result, tokens);
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            for (LiveTaskCompat.Root root : tasks.rootsOnDisplay(displayId)) {
                String basePkg = root.baseActivity == null ? null : root.baseActivity.getPackageName();
                String topPkg = root.topActivity == null ? null : root.topActivity.getPackageName();
                result.add(new TaskTerminationPolicy.OwnedTask(
                        root.id, root.displayId, root.userId, basePkg, topPkg));
                if (root.token != null && root.id >= 0) {
                    tokens.put(root.id, root.token);
                }
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to inspect display tasks before close display=" + displayId, error);
        }
        return new DisplaySnapshot(result, tokens);
    }

    private static List<TaskTerminationPolicy.OwnedTask> inspectDisplayTasksOrNull(int displayId) {
        if (displayId <= 0) return new ArrayList<>();
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            List<TaskTerminationPolicy.OwnedTask> result = new ArrayList<>();
            for (LiveTaskCompat.Root root : tasks.rootsOnDisplay(displayId)) {
                String basePkg = root.baseActivity == null ? null : root.baseActivity.getPackageName();
                String topPkg = root.topActivity == null ? null : root.topActivity.getPackageName();
                result.add(new TaskTerminationPolicy.OwnedTask(
                        root.id, root.displayId, root.userId, basePkg, topPkg));
            }
            return result;
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to confirm display cleared before release display=" + displayId, error);
            return null;
        }
    }

    static boolean removeTask(int taskId) {
        if (taskId < 0) return false;
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            if (atm != null) {
                Method remove = atm.getClass().getMethod("removeTask", int.class);
                Object result = remove.invoke(atm, taskId);
                return !(result instanceof Boolean) || (Boolean) result;
            }
        } catch (NoSuchMethodException ignored) {
            // Fall through to ActivityManager.removeTask for older Android builds.
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "ATM.removeTask failed task=" + taskId, error);
        }
        try {
            Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            if (am != null) {
                Method remove = am.getClass().getMethod("removeTask", int.class);
                Object result = remove.invoke(am, taskId);
                return !(result instanceof Boolean) || (Boolean) result;
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "AM.removeTask failed task=" + taskId, error);
        }
        return false;
    }

    private static boolean forceStopPackage(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty()
                || TaskTerminationPolicy.WORKBENCH_PACKAGE.equals(packageName)
                || userId < 0) {
            return false;
        }
        try {
            Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            if (am != null) {
                Method forceStop = am.getClass().getMethod("forceStopPackage", String.class, int.class);
                forceStop.invoke(am, packageName, userId);
                return true;
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "AM.forceStopPackage failed pkg=" + packageName + " user=" + userId, error);
        }
        return forceStopViaCommand(packageName, userId);
    }

    private static boolean forceStopViaCommand(String packageName, int userId) {
        Process process = null;
        try {
            process = new ProcessBuilder("am", "force-stop", "--user", String.valueOf(userId), packageName)
                    .redirectErrorStream(true)
                    .start();
            boolean finished = process.waitFor(FORCE_STOP_COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                Log.w("WorkbenchLive", "am force-stop timed out pkg=" + packageName + " user=" + userId);
                return false;
            }
            return process.exitValue() == 0;
        } catch (Exception error) {
            Log.w("WorkbenchLive", "am force-stop failed pkg=" + packageName + " user=" + userId, error);
            return false;
        } finally {
            if (process != null) process.destroy();
        }
    }
}
