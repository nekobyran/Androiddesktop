package cn.paperfly.workbench;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java policy for detecting OEM system app-lock interception (e.g. Xiaomi HyperOS/MIUI
 * SecurityCenter, OPPO/OnePlus ColorOS SafeCenter, vivo/Honor app lock) and coordinating
 * physical-display unlock handoff back into the workbench.
 */
final class AppLockPolicy {
    static final long UNLOCK_POLL_INTERVAL_MS = 300L;
    static final long UNLOCK_TIMEOUT_MS = 60_000L;
    static final long UNLOCK_HOST_GRACE_MS = 1_500L;
    static final int CANCEL_HOST_CONSECUTIVE_POLLS = 3;
    static final int CANCEL_AWAY_CONSECUTIVE_POLLS = 10;

    static final class UnlockResult {
        private String windowId;

        void record(String unlockedWindowId) {
            windowId = unlockedWindowId;
        }

        String forResume() {
            return windowId;
        }

        void opening(String target) {
            if (target != null && target.equals(windowId)) clear();
        }

        void clear() {
            windowId = null;
        }
    }

    enum WaitState {
        STILL_WAITING,
        UNLOCKED,
        CANCELLED,
        EXPIRED
    }

    static final class RootSnapshot {
        final int taskId;
        final int displayId;
        final int userId;
        final boolean visible;
        final String basePackage;
        final String baseClass;
        final String topPackage;
        final String topClass;

        RootSnapshot(int taskId, int displayId, int userId, boolean visible,
                     String basePackage, String baseClass, String topPackage, String topClass) {
            this.taskId = taskId;
            this.displayId = displayId;
            this.userId = userId;
            this.visible = visible;
            this.basePackage = basePackage;
            this.baseClass = baseClass;
            this.topPackage = topPackage;
            this.topClass = topClass;
        }
    }

    static final class Intercept {
        final int taskId;
        final int displayId;
        final boolean onTargetDisplay;
        final String component;

        Intercept(int taskId, int displayId, boolean onTargetDisplay, String component) {
            this.taskId = taskId;
            this.displayId = displayId;
            this.onTargetDisplay = onTargetDisplay;
            this.component = component;
        }
    }

    private AppLockPolicy() {}

    /**
     * Match known OEM system app-lock verification activities without falsely matching
     * unrelated security center screens (such as ADB install prompts or app management).
     */
    static boolean isAppLockActivity(String packageName, String className) {
        if (packageName == null || packageName.isEmpty() || className == null || className.isEmpty()) {
            return false;
        }
        String cls = className.toLowerCase(Locale.ROOT);
        if ("com.miui.securitycenter".equals(packageName)) {
            return cls.contains("applicationlock") || cls.contains("confirmaccesscontrol");
        }
        if ("com.oplus.safecenter".equals(packageName) || "com.coloros.safecenter".equals(packageName)) {
            return cls.contains("applock")
                    || cls.contains("exchangepassword")
                    || cls.contains("privacylock")
                    || cls.contains("checkappprivacy")
                    || cls.contains("confirmlock")
                    || (cls.contains("privacy")
                            && (cls.contains("password") || cls.contains("verify")
                                    || cls.contains("unlock") || cls.contains("lock")));
        }
        if ("com.iqoo.secure".equals(packageName)
                || "com.vivo.appfilter".equals(packageName)
                || "com.vivo.permissionmanager".equals(packageName)) {
            return cls.contains("applock")
                    || cls.contains("privacylock")
                    || cls.contains("softlock")
                    || cls.contains("confirmlock")
                    || cls.contains("verifypassword");
        }
        if ("com.huawei.systemmanager".equals(packageName)
                || "com.hihonor.systemmanager".equals(packageName)) {
            return cls.contains("applock")
                    || cls.contains("appunlock")
                    || cls.contains("confirmlock")
                    || (cls.contains("lock") && cls.contains("verify"));
        }
        return false;
    }

    /**
     * Detect whether launching {@code targetPackage} (for {@code targetUser}) onto
     * {@code targetDisplayId} was intercepted by a system app-lock screen, either on the
     * virtual display itself (e.g. Xiaomi HyperOS) or redirected directly onto physical display 0.
     */
    static Intercept findIntercept(int targetDisplayId, String targetPackage, int targetUser,
                                   int hostTaskId, List<RootSnapshot> roots) {
        if (targetDisplayId <= 0 || targetPackage == null || targetPackage.isEmpty()
                || roots == null || roots.isEmpty()) {
            return null;
        }
        boolean targetArrivedCleanly = false;
        for (RootSnapshot root : roots) {
            if (root == null || root.displayId != targetDisplayId) continue;
            String lockComponent = matchedAppLockComponent(root);
            if (lockComponent != null) {
                return new Intercept(root.taskId, targetDisplayId, true, lockComponent);
            }
            if (root.userId == targetUser
                    && LiveLaunchPolicy.matchesRuntimePackage(targetPackage, root.basePackage)) {
                targetArrivedCleanly = true;
            }
        }
        if (targetArrivedCleanly) {
            return null;
        }
        for (RootSnapshot root : roots) {
            if (root == null || root.displayId != 0 || !root.visible || root.taskId == hostTaskId) {
                continue;
            }
            String lockComponent = matchedAppLockComponent(root);
            if (lockComponent != null) {
                return new Intercept(root.taskId, 0, false, lockComponent);
            }
        }
        return null;
    }

    /**
     * Evaluate whether a physical-display app-lock verification has completed, been cancelled,
     * timed out, or is still in progress.
     */
    static WaitState evaluateUnlockWait(String targetPackage, int targetUser, int hostTaskId,
                                        List<RootSnapshot> roots, boolean sawAppLockOnPrimary,
                                        int consecutiveHostPolls, int consecutiveAwayPolls,
                                        long elapsedMs) {
        if (elapsedMs >= UNLOCK_TIMEOUT_MS) {
            return WaitState.EXPIRED;
        }
        boolean lockVisible = false;
        boolean targetVisible = false;
        boolean hostVisible = false;
        if (roots != null) {
            for (RootSnapshot root : roots) {
                if (root == null || root.displayId != 0 || !root.visible) continue;
                if (root.taskId == hostTaskId) {
                    hostVisible = true;
                }
                if (matchedAppLockComponent(root) != null) {
                    lockVisible = true;
                } else if (root.userId == targetUser && targetPackage != null
                        && LiveLaunchPolicy.matchesRuntimePackage(targetPackage, root.basePackage)) {
                    targetVisible = true;
                }
            }
        }
        if (lockVisible) {
            return WaitState.STILL_WAITING;
        }
        if (targetVisible) {
            return WaitState.UNLOCKED;
        }
        boolean pastGrace = sawAppLockOnPrimary || elapsedMs >= UNLOCK_HOST_GRACE_MS;
        if (pastGrace && hostVisible && consecutiveHostPolls >= CANCEL_HOST_CONSECUTIVE_POLLS) {
            return WaitState.CANCELLED;
        }
        if (pastGrace && !hostVisible && consecutiveAwayPolls >= CANCEL_AWAY_CONSECUTIVE_POLLS) {
            return WaitState.CANCELLED;
        }
        return WaitState.STILL_WAITING;
    }

    static boolean isAppLockVisibleOnPrimary(int hostTaskId, List<RootSnapshot> roots) {
        if (roots == null) return false;
        for (RootSnapshot root : roots) {
            if (root == null || root.displayId != 0 || !root.visible || root.taskId == hostTaskId) {
                continue;
            }
            if (matchedAppLockComponent(root) != null) return true;
        }
        return false;
    }

    private static String matchedAppLockComponent(RootSnapshot root) {
        if (isAppLockActivity(root.topPackage, root.topClass)) {
            return root.topPackage + "/" + root.topClass;
        }
        if (isAppLockActivity(root.basePackage, root.baseClass)) {
            return root.basePackage + "/" + root.baseClass;
        }
        return null;
    }
}
