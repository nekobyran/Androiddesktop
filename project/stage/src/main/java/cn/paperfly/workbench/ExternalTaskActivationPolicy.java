package cn.paperfly.workbench;

import java.util.List;
import java.util.Objects;

/**
 * Pure decision policy for externally triggered task activations (for example, tapping a system
 * notification for an app already running on a non-primary workbench virtual display).
 */
final class ExternalTaskActivationPolicy {
    /** Suppresses self-initiated window moves/focus/resume callbacks inside this window. */
    static final long SELF_MUTATION_SUPPRESS_MS = 600L;
    /** Coalesces bursty ITaskStackListener callbacks for a single notification click. */
    static final long EVENT_COALESCE_DELAY_MS = 35L;
    /** Minimum interval between repeated external-activation notifications for the same window. */
    static final long ACTIVATION_COOLDOWN_MS = 400L;

    enum EventKind {
        DISPLAY_CHANGED,
        MOVED_TO_FRONT,
        ACTIVITY_RESTART
    }

    enum Action {
        IGNORE,
        /** A paused side-rail task was pulled to display 0 still hidden; reclaim and promote it. */
        RECLAIM_HIDDEN_AND_SELECT,
        /** An exact tracked task left its empty window for the currently focused owned display. */
        RETURN_FROM_FOCUSED,
        /** An owned non-focused task was activated in place on its own virtual display; promote it. */
        SELECT_IN_PLACE
    }

    static final class WindowState {
        final String windowId;
        final int displayId;
        final String packageName;
        final int userId;
        final int taskId;
        final Object taskToken;
        final boolean active;
        final boolean surfaceAttached;
        final boolean restorePending;
        final boolean restoringPhysicalRoot;
        final boolean hasPhysicalHandoff;
        final boolean physicalHandoffInProgress;
        final long lastSelfMutationUptimeMs;
        final long lastActivationNotifyUptimeMs;

        WindowState(String windowId, int displayId, String packageName, int userId,
                    int taskId, Object taskToken, boolean active, boolean surfaceAttached,
                    boolean restorePending, boolean restoringPhysicalRoot,
                    boolean hasPhysicalHandoff, boolean physicalHandoffInProgress,
                    long lastSelfMutationUptimeMs, long lastActivationNotifyUptimeMs) {
            this.windowId = windowId;
            this.displayId = displayId;
            this.packageName = packageName;
            this.userId = userId;
            this.taskId = taskId;
            this.taskToken = taskToken;
            this.active = active;
            this.surfaceAttached = surfaceAttached;
            this.restorePending = restorePending;
            this.restoringPhysicalRoot = restoringPhysicalRoot;
            this.hasPhysicalHandoff = hasPhysicalHandoff;
            this.physicalHandoffInProgress = physicalHandoffInProgress;
            this.lastSelfMutationUptimeMs = lastSelfMutationUptimeMs;
            this.lastActivationNotifyUptimeMs = lastActivationNotifyUptimeMs;
        }
    }

    static final class Decision {
        static final Decision IGNORE = new Decision(Action.IGNORE, null, -1, -1, null, false);

        final Action action;
        final String windowId;
        final int displayId;
        final int taskId;
        final Object taskToken;
        final boolean needsResume;

        Decision(Action action, String windowId, int displayId, int taskId,
                 Object taskToken, boolean needsResume) {
            this.action = action;
            this.windowId = windowId;
            this.displayId = displayId;
            this.taskId = taskId;
            this.taskToken = taskToken;
            this.needsResume = needsResume;
        }

        boolean matchesHandoff(CrossAppLaunchPolicy.HandoffPlan plan) {
            return action == Action.RETURN_FROM_FOCUSED && plan != null && taskToken != null
                    && plan.targetDisplayId == displayId && plan.taskId == taskId
                    && windowId.equals(plan.targetWindowId) && taskToken.equals(plan.taskToken)
                    && needsResume == plan.targetWasPaused;
        }
    }

    private ExternalTaskActivationPolicy() {}

    /** Cheap pre-filter that rejects self-mutations, cooldowns and inactive states before any Binder IPC. */
    static boolean canProceed(boolean stagePresented,
                              boolean backgroundHandoffInFlight,
                              long nowUptimeMs,
                              boolean requireToken,
                              WindowState window) {
        if (!stagePresented || backgroundHandoffInFlight || window == null) return false;
        if (window.windowId == null || window.windowId.isEmpty()
                || window.displayId <= 0 || window.packageName == null || window.taskId < 0
                || !window.surfaceAttached || window.restorePending
                || window.restoringPhysicalRoot || window.hasPhysicalHandoff
                || window.physicalHandoffInProgress) {
            return false;
        }
        if (requireToken && window.taskToken == null) return false;
        if (withinWindow(nowUptimeMs, window.lastSelfMutationUptimeMs, SELF_MUTATION_SUPPRESS_MS)) return false;
        return !withinWindow(nowUptimeMs, window.lastActivationNotifyUptimeMs, ACTIVATION_COOLDOWN_MS);
    }

    static Decision decide(boolean stagePresented,
                           boolean hostVisible,
                           boolean backgroundHandoffInFlight,
                           int focusedDisplay,
                           EventKind eventKind,
                           long nowUptimeMs,
                           boolean requireToken,
                           WindowState window,
                           List<CrossAppLaunchPolicy.RootSnapshot> roots) {
        if (!hostVisible || eventKind == null || roots == null || roots.isEmpty()
                || !canProceed(stagePresented, backgroundHandoffInFlight, nowUptimeMs, requireToken, window)) {
            return Decision.IGNORE;
        }

        CrossAppLaunchPolicy.RootSnapshot matched = null;
        boolean targetDisplayHasAnyRoot = false;
        for (CrossAppLaunchPolicy.RootSnapshot root : roots) {
            if (root == null) continue;
            if (root.displayId == window.displayId) targetDisplayHasAnyRoot = true;
            if (root.taskId != window.taskId || !root.isolated) continue;
            if (root.userId != window.userId || !window.packageName.equals(root.basePackageName)) continue;
            if (requireToken && (root.token == null || !Objects.equals(window.taskToken, root.token))) continue;
            matched = root;
        }
        if (matched == null) return Decision.IGNORE;

        // Path A: A paused side-rail task was pulled onto physical display 0 while still carrying
        // setForceHidden(true), leaving it stuck invisible on top of StageActivity. Require both
        // service-side pause state AND confirmed invisibility on display 0 so we never steal a
        // visibly foregrounded physical-screen task or an active task mid-transition.
        if (matched.displayId == 0) {
            if (!targetDisplayHasAnyRoot && !window.active && !matched.visible) {
                return new Decision(Action.RECLAIM_HIDDEN_AND_SELECT, window.windowId,
                        window.displayId, matched.taskId, matched.token, true);
            }
            return Decision.IGNORE;
        }

        // A singleTask launch may first pull the target into the caller's window. Only
        // accelerate an unambiguous move. The engine rechecks both owned windows and
        // the complete cross-app plan before handing the task back.
        if (requireToken && matched.displayId > 0 && matched.displayId == focusedDisplay
                && matched.displayId != window.displayId && !targetDisplayHasAnyRoot
                && window.taskToken != null && Objects.equals(window.taskToken, matched.token)
                && (matched.visible || !window.active)) {
            return new Decision(Action.RETURN_FROM_FOCUSED, window.windowId,
                    window.displayId, matched.taskId, matched.token, !window.active);
        }

        // Path B: The task stayed on its own non-focused virtual display and received an external
        // activation (for example, a notification intent delivered directly into the side-rail task).
        if (matched.displayId == window.displayId && window.displayId != focusedDisplay) {
            boolean explicitActivation = eventKind == EventKind.MOVED_TO_FRONT
                    || eventKind == EventKind.ACTIVITY_RESTART;
            if (explicitActivation || !window.active) {
                return new Decision(Action.SELECT_IN_PLACE, window.windowId,
                        window.displayId, matched.taskId, matched.token, !window.active);
            }
        }
        return Decision.IGNORE;
    }

    private static boolean withinWindow(long nowMs, long sinceMs, long windowMs) {
        // A mutation completed after the callback arrived also supersedes that callback.
        return sinceMs > 0L && (nowMs - sinceMs) < windowMs;
    }
}
