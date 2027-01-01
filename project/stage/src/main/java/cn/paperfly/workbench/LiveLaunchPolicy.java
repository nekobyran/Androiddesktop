package cn.paperfly.workbench;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java launch stability policy: distinguishes stale recent tasks from active system
 * multi-window tasks, polls briefly for launched root task arrival, and formats failure diagnostics.
 */
final class LiveLaunchPolicy {
    static final int WINDOWING_MODE_UNDEFINED = 0;
    static final int WINDOWING_MODE_FULLSCREEN = 1;
    static final int WINDOWING_MODE_PINNED = 2;
    private static final int ACTIVITY_TYPE_STANDARD = 1;
    static final int MAX_AOSP_WINDOWING_MODE = 6;
    static final int LAUNCH_TIMEOUT_SECONDS = 18;
    static final int SETTLE_MAX_ATTEMPTS = 25;
    static final int RESUMED_SETTLE_MAX_ATTEMPTS = 8;
    static final long SETTLE_INTERVAL_MS = 80L;
    static final int MOVE_SETTLE_MAX_ATTEMPTS = 6;
    static final long MOVE_SETTLE_INTERVAL_MS = 60L;
    static final int DELEGATE_TRAMPOLINE_SETTLE_POLLS = 8;
    static final String DEFAULT_OPEN_FAILURE_MESSAGE = "暂时无法打开 · 点按重试";
    static final String GEMINI_LAUNCHER_PACKAGE = "com.google.android.apps.bard";
    static final String GOOGLE_HOST_PACKAGE = "com.google.android.googlequicksearchbox";

    enum LaunchMatchKind {
        NONE,
        DIRECT,
        DELEGATE
    }

    enum RecentDecision {
        RESUME,
        FALLBACK_COLD_LAUNCH,
        REJECT_SYSTEM_MULTI_WINDOW
    }

    record RootSnapshot(int id, int displayId, int userId, String basePackage, String topPackage,
                        boolean visible, boolean isolatedTarget) {}

    interface SettleBackend<T> {
        T pollOnce() throws Exception;
        void sleep(long millis) throws InterruptedException;
    }

    private LiveLaunchPolicy() {}

    /**
     * Returns the explicitly allowlisted runtime host package for a thin launcher stub package
     * (for example, Gemini's launcher stub {@code com.google.android.apps.bard} which starts
     * its conversation Activity inside {@code com.google.android.googlequicksearchbox} and exits),
     * or {@code null} for all ordinary packages.
     */
    static String delegateHostPackage(String launchPackage) {
        if (GEMINI_LAUNCHER_PACKAGE.equals(launchPackage)) {
            return GOOGLE_HOST_PACKAGE;
        }
        return null;
    }

    static boolean hasLaunchDelegate(String launchPackage) {
        return delegateHostPackage(launchPackage) != null;
    }

    static boolean isAllowedLaunchDelegate(String launchPackage, String candidatePackage) {
        if (candidatePackage == null) return false;
        String delegate = delegateHostPackage(launchPackage);
        return delegate != null && delegate.equals(candidatePackage);
    }

    static boolean matchesRuntimePackage(String launchPackage, String candidatePackage) {
        if (launchPackage == null || candidatePackage == null) return false;
        return launchPackage.equals(candidatePackage) || isAllowedLaunchDelegate(launchPackage, candidatePackage);
    }

    /**
     * Classifies a root task observed on {@code targetDisplay} during launch settling.
     * Enforces exact display, user, token (when required), non-ownership by other workbench
     * windows, and either direct package match or an explicitly allowlisted launch delegate.
     */
    static LaunchMatchKind classifyLaunchCandidate(String launchPackage, String candidateBasePackage,
                                                   int targetUser, int candidateUser,
                                                   int targetDisplay, int candidateDisplay,
                                                   boolean requireToken, Object candidateToken,
                                                   boolean ownedByOtherWindow) {
        if (launchPackage == null || candidateBasePackage == null || ownedByOtherWindow) {
            return LaunchMatchKind.NONE;
        }
        if (candidateDisplay != targetDisplay || candidateUser != targetUser) {
            return LaunchMatchKind.NONE;
        }
        if (requireToken && candidateToken == null) {
            return LaunchMatchKind.NONE;
        }
        if (launchPackage.equals(candidateBasePackage)) {
            return LaunchMatchKind.DIRECT;
        }
        if (isAllowedLaunchDelegate(launchPackage, candidateBasePackage)) {
            return LaunchMatchKind.DELEGATE;
        }
        return LaunchMatchKind.NONE;
    }

    /**
     * When a known launcher stub is still briefly visible on the target display, allow a short
     * bounded settle window for its delegate host task to replace it before falling back to
     * accepting the launcher package itself.
     */
    static boolean shouldWaitForLaunchDelegate(String launchPackage, int directOnlyPolls,
                                               int attempt, int maxAttempts) {
        return hasLaunchDelegate(launchPackage)
                && directOnlyPolls <= DELEGATE_TRAMPOLINE_SETTLE_POLLS
                && attempt + 1 < maxAttempts;
    }

    /**
     * Returns true when a pre-existing delegate host task observed before launch must be protected
     * from being pulled onto a newly created virtual display: any task on another non-zero display,
     * or any task on display 0 that is currently visible or in a non-fullscreen/multi-window mode.
     * Invisible fullscreen background tasks on display 0 remain eligible for Android's own normal
     * relaunch reuse (for example, reopening Gemini after exiting the workbench).
     */
    static boolean isProtectedPreExistingDelegateRoot(int displayId, boolean visible,
                                                      int windowingMode, String windowingModeName) {
        if (displayId > 0) return true;
        if (displayId == 0) {
            if (visible) return true;
            return windowingMode != WINDOWING_MODE_UNDEFINED
                    && !isResumableFullscreenWindowingMode(windowingMode, windowingModeName);
        }
        return false;
    }

    /**
     * Strict identity check required before actively moving a task back to its prior display.
     * Unlike conservative exclusion (which rejects any ambiguous id or token overlap), active
     * cross-display migration requires matching userId, taskId, and token (when required).
     */
    static boolean matchesStrictTaskIdentity(int expectedUser, int expectedTaskId, Object expectedToken,
                                             int actualUser, int actualTaskId, Object actualToken,
                                             boolean requireToken) {
        if (expectedUser < 0 || expectedTaskId < 0 || actualUser != expectedUser || actualTaskId != expectedTaskId) {
            return false;
        }
        return !requireToken || (expectedToken != null && expectedToken.equals(actualToken));
    }

    // Keep successful launches, clones and additional instances on their existing paths.
    static boolean allowLauncherRetry(String manufacturer, String pkg, int user, boolean additional) {
        return "lenovo".equalsIgnoreCase(manufacturer) && user == 0 && !additional
                && ("com.ss.android.ugc.aweme".equals(pkg)
                    || "com.ss.android.ugc.aweme.lite".equals(pkg));
    }

    static boolean retryableStart(int exit, String output, String error) {
        if (exit < 0 || error != null || output == null) return false;
        String lower = output.toLowerCase(Locale.ROOT);
        return !lower.contains("permission") && !lower.contains("denied")
                && !lower.contains("not allowed") && !lower.contains("timeout")
                && !lower.contains("exception") && !lower.contains("security");
    }

    static boolean canRetryLauncher(String pkg, int user, int display, boolean hostVisible,
                                    List<RootSnapshot> roots) {
        if (!hostVisible || display <= 0 || roots == null) return false;
        for (RootSnapshot root : roots) {
            if (root.displayId == display || (root.userId == user
                    && (pkg.equals(root.basePackage) || pkg.equals(root.topPackage)))) return false;
        }
        return true;
    }

    /**
     * Vendor tablet "magic window" (single-app parallel split / activity embedding) modes run as
     * an isolated fullscreen-sized root task on display 0 rather than system multi-window split or
     * freeform. Allow resuming them into an owned virtual display while continuing to reject AOSP
     * multi-window, freeform, PiP, and vendor zoom/floating modes.
     */
    static boolean isVendorMagicWindowMode(int windowingMode, String windowingModeName) {
        if (windowingMode <= MAX_AOSP_WINDOWING_MODE || windowingModeName == null) {
            return false;
        }
        String lower = windowingModeName.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return false;
        }
        if (lower.contains("split") || lower.contains("freeform") || lower.contains("zoom")
                || lower.contains("pip") || lower.contains("pinned") || lower.contains("float")
                || lower.contains("mini") || lower.contains("compact")) {
            return false;
        }
        return lower.contains("magic-window")
                || lower.contains("magic_window")
                || lower.contains("magicwindow")
                || lower.contains("parallel")
                || lower.contains("embedded");
    }

    static boolean canRestorePictureInPicture(int mode, int activityType, int rootCount, boolean visible,
                                              int display, int user, int task, Object token,
                                              int actualDisplay, int actualUser, int actualTask, Object actualToken) {
        return mode == WINDOWING_MODE_PINNED && activityType == ACTIVITY_TYPE_STANDARD
                && visible && rootCount == 1 && display > 0 && actualDisplay == display
                && user >= 0 && actualUser == user && task >= 0 && actualTask == task
                && token != null && token.equals(actualToken);
    }

    static boolean isResumableFullscreenWindowingMode(int windowingMode, String windowingModeName) {
        return windowingMode == WINDOWING_MODE_FULLSCREEN
                || isVendorMagicWindowMode(windowingMode, windowingModeName);
    }

    // PiP can be absent from getRecentTasks even while its root is visible. A new launcher
    // intent may still reuse that task, carrying its small bounds onto the virtual display.
    static boolean conflictsWithVisibleWindow(int display, int owner, int user, boolean visible,
                                               String target, String base, String top,
                                               int mode, String modeName) {
        return display == 0 && owner == user && user >= 0 && visible && target != null
                && (target.equals(base) || target.equals(top))
                && mode != WINDOWING_MODE_UNDEFINED && !isResumableFullscreenWindowingMode(mode, modeName);
    }

    /**
     * Verify a standalone display-0 standard root task that can safely be resumed onto an owned
     * virtual display, accepting standard fullscreen as well as single-app vendor magic-window
     * tasks (which are reset out of magic-window mode during restore).
     */
    static boolean isIsolatedResumeTarget(int actualId, int expectedId, int display, int owner,
                                          int expectedUser, int activityType, int windowMode,
                                          String windowModeName, int[] children) {
        return expectedId >= 0 && actualId == expectedId && display == 0
                && owner == expectedUser && expectedUser >= 0
                && activityType == ACTIVITY_TYPE_STANDARD
                && isResumableFullscreenWindowingMode(windowMode, windowModeName)
                && children != null && children.length == 1 && children[0] == expectedId;
    }

    /**
     * Classify a recent-task candidate against live root tasks on the system.
     *
     * <p>Stale/reclaimed recent entries (not present in active roots) or tasks already moved off
     * display 0 fall back to a clean cold launch instead of falsely claiming system split/freeform.
     * Only an active task still on display 0 belonging to the same user and package that fails
     * isolation checks (e.g. system split-screen or freeform window) is rejected.
     */
    static RecentDecision classifyRecentCandidate(int candidateTaskId, int targetUser, String packageName,
                                                  List<RootSnapshot> liveRoots) {
        if (candidateTaskId < 0 || packageName == null || liveRoots == null) {
            return RecentDecision.FALLBACK_COLD_LAUNCH;
        }
        int matchingCount = 0;
        RootSnapshot matched = null;
        for (RootSnapshot root : liveRoots) {
            if (root.id != candidateTaskId) continue;
            matchingCount++;
            matched = root;
        }
        if (matchingCount == 0 || matched == null) {
            return RecentDecision.FALLBACK_COLD_LAUNCH;
        }
        if (matchingCount > 1) {
            return RecentDecision.REJECT_SYSTEM_MULTI_WINDOW;
        }
        if (matched.userId != targetUser || !packageName.equals(matched.basePackage)) {
            return RecentDecision.FALLBACK_COLD_LAUNCH;
        }
        if (matched.isolatedTarget) {
            return RecentDecision.RESUME;
        }
        // Only reject as system split/freeform when the task is genuinely visible on display 0.
        // Background tasks left in vendor parallel-window, freeform, or mini-window modes are not
        // actively occupying display 0; falling back to cold launch lets ActivityStarter cleanly
        // move or relaunch them onto the owned virtual display in fullscreen mode.
        if (matched.displayId == 0 && matched.visible) {
            return RecentDecision.REJECT_SYSTEM_MULTI_WINDOW;
        }
        return RecentDecision.FALLBACK_COLD_LAUNCH;
    }

    /**
     * Map an internal launch failure detail string to a concise, actionable card status message.
     */
    static String userMessageForFailure(String detail) {
        if (detail == null || detail.isEmpty()) return DEFAULT_OPEN_FAILURE_MESSAGE;
        if (detail.contains("跨包中转")) return "启动时跳转到其他应用 · 点按重试";
        if (detail.contains("系统分屏或小窗")) return "请先退出系统分屏或小窗 · 点按重试";
        if (detail.contains("物理主屏(display 0)")) return "应用跳回主屏 · 点按重试";
        if (detail.contains("未进入工作台显示器")) return "应用未进入工作台 · 点按重试";
        if (detail.contains("Permission Denial")) return "受系统权限限制 · 无法打开";
        if (detail.contains("命令超时")) return "启动超时 · 点按重试";
        if (detail.contains("DeadObjectException") || detail.contains("RemoteException")) {
            return "服务已断开 · 返回首页重连";
        }
        if (detail.contains("工作台任务已变化") || detail.contains("工作台已暂离")) {
            return "请回到工作台 · 点按重试";
        }
        if (detail.contains("此应用入口不可用")) return "应用入口暂不可用 · 点按重试";
        return DEFAULT_OPEN_FAILURE_MESSAGE;
    }

    /**
     * Poll briefly until a launched task settles on the target display (or backend signals abort).
     * Returns immediately on the first hit with zero added latency in the fast path.
     */
    static <T> T awaitRoot(SettleBackend<T> backend, int maxAttempts, long intervalMs) throws Exception {
        int attempts = Math.max(1, maxAttempts);
        for (int attempt = 0; attempt < attempts; attempt++) {
            T found = backend.pollOnce();
            if (found != null) return found;
            if (attempt + 1 < attempts && intervalMs > 0) {
                backend.sleep(intervalMs);
            }
        }
        return null;
    }

    /**
     * Returns true when {@code error} or any cause in its chain is a {@link SecurityException},
     * including exceptions wrapped by reflective calls such as {@code InvocationTargetException}.
     */
    static boolean isSecurityFailure(Throwable error) {
        Throwable cursor = error;
        int depth = 0;
        while (cursor != null && depth < 16) {
            if (cursor instanceof SecurityException) return true;
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    /**
     * Produce a concise diagnostic string when the expected package never arrived on targetDisplay.
     */
    static String describeMissingTask(String packageName, int targetUser, int targetDisplay,
                                      List<RootSnapshot> liveRoots) {
        return describeMissingTask(packageName, targetUser, targetDisplay, null, liveRoots);
    }

    /**
     * Produce a concise diagnostic string when the expected package never arrived on targetDisplay,
     * comparing against {@code beforeRoots} when available so unchanged pre-existing tasks on
     * display 0 or other displays are not misreported as having escaped during this launch.
     */
    static String describeMissingTask(String packageName, int targetUser, int targetDisplay,
                                      List<RootSnapshot> beforeRoots, List<RootSnapshot> afterRoots) {
        if (afterRoots != null) {
            for (RootSnapshot root : afterRoots) {
                if (root.userId != targetUser) continue;
                boolean baseMatch = matchesRuntimePackage(packageName, root.basePackage);
                boolean topMatch = matchesRuntimePackage(packageName, root.topPackage);
                if ((baseMatch || topMatch) && root.displayId != targetDisplay) {
                    if (!isEscapedAfterLaunch(root, beforeRoots)) continue;
                    if (root.displayId == 0) {
                        return "此应用跳转到物理主屏(display 0)，未进入工作台显示器，已撤销窗口";
                    }
                    return "此应用跳转到其他显示器(display " + root.displayId + ")，未进入工作台显示器，已撤销窗口";
                }
            }
            for (RootSnapshot root : afterRoots) {
                if (root.displayId == targetDisplay && root.userId == targetUser && root.basePackage != null
                        && !matchesRuntimePackage(packageName, root.basePackage)) {
                    return "此应用在目标显示器被跨包中转至 " + root.basePackage + "，已撤销窗口";
                }
            }
        }
        return "此应用未进入工作台显示器，已撤销窗口";
    }

    private static boolean isEscapedAfterLaunch(RootSnapshot after, List<RootSnapshot> beforeRoots) {
        if (beforeRoots == null) {
            return after.visible;
        }
        for (RootSnapshot before : beforeRoots) {
            if (before.id == after.id && before.displayId == after.displayId) {
                // Only treat a pre-existing task on the same display as an escape if it became visible.
                return after.visible && !before.visible;
            }
        }
        return true;
    }
}
