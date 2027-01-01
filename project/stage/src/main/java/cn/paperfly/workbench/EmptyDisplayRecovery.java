package cn.paperfly.workbench;

/**
 * Pure-Java guardrails for detecting and recovering owned virtual displays left empty
 * after a resize/rotation (for example when an app kills itself on density change)
 * or when the user focuses an empty card.
 */
final class EmptyDisplayRecovery {
    static final long[] POST_RESIZE_CHECK_DELAYS_MS = {450L, 1100L};
    static final long FOCUS_RECOVERY_COOLDOWN_MS = 2000L;
    static final long FRAME_RECOVERY_COOLDOWN_MS = 2500L;

    private EmptyDisplayRecovery() {}

    static boolean canRecoverInPlace(boolean active, boolean usableSurface, boolean restorePending) {
        return active && usableSurface && !restorePending;
    }

    /** An empty display alone is not proof of task loss. It may be parked or displaced. */
    static boolean missingPausedTask(CrossAppLaunchPolicy.WindowSnapshot window,
                                     java.util.List<CrossAppLaunchPolicy.RootSnapshot> roots) {
        if (window == null || window.active || window.additionalInstance || window.displayId <= 0
                || window.taskId < 0 || window.taskToken == null || window.packageName == null
                || roots == null || roots.isEmpty()) return false;
        for (CrossAppLaunchPolicy.RootSnapshot root : roots) {
            if (root == null || root.displayId == window.displayId || root.taskId == window.taskId
                    || window.taskToken.equals(root.token)) return false;
            if (root.userId == window.userId && (window.packageName.equals(root.basePackageName)
                    || window.packageName.equals(root.topPackageName))) return false;
        }
        return true;
    }

    enum ReleaseStatus {
        RELEASED,
        ALREADY_REMOVED,
        OCCUPIED,
        INSET_CLEAR_FAILED,
        UNVERIFIED
    }

    interface ReleaseBackend {
        boolean ownsDisplay();
        /** Returns true only when the display is confirmed to hold zero root tasks. */
        boolean isDisplayEmpty() throws Exception;
        /** Clears any tracked synthetic status bar inset without touching external tasks. */
        boolean clearInset();
        /** Releases only the VirtualDisplay/area/surface; never removes tasks or force-stops apps. */
        void releaseDisplayOnly();
    }

    /**
     * Non-destructive release for an owned display believed to be empty. Re-verifies emptiness
     * immediately before releasing so a reappearing task or external/background app work is
     * never terminated or force-stopped.
     */
    static ReleaseStatus releaseIfEmpty(ReleaseBackend backend) {
        if (backend == null) return ReleaseStatus.UNVERIFIED;
        if (!backend.ownsDisplay()) return ReleaseStatus.ALREADY_REMOVED;
        boolean empty;
        try {
            empty = backend.isDisplayEmpty();
        } catch (Exception | LinkageError error) {
            return ReleaseStatus.UNVERIFIED;
        }
        if (!empty) return ReleaseStatus.OCCUPIED;
        if (!backend.clearInset()) return ReleaseStatus.INSET_CLEAR_FAILED;
        backend.releaseDisplayOnly();
        return ReleaseStatus.RELEASED;
    }

    /**
     * Async empty-display recovery must not steal focus back to an old display after the user
     * switched to another card while relaunch was in flight.
     */
    static boolean shouldRestoreFocus(
            int restoreFocusDisplay,
            int currentFocusedDisplay,
            long expectedFocusGeneration,
            long currentFocusGeneration) {
        if (restoreFocusDisplay < 0) return false;
        if (expectedFocusGeneration >= 0L && currentFocusGeneration != expectedFocusGeneration) {
            return false;
        }
        return currentFocusedDisplay < 0 || currentFocusedDisplay == restoreFocusDisplay;
    }

    static final class State {
        private int resizeEpoch;
        private int recoveredResizeEpoch;
        private long lastRecoveryAtMs;
        private boolean hasRecovered;
        private boolean recoveryInFlight;
        private long lastFrameRecoveryAtMs;
        private boolean hasFrameRecovered;

        int onResizeCompleted(boolean changed) {
            if (!changed) return -1;
            return ++resizeEpoch;
        }

        boolean canCheckResize(int expectedEpoch) {
            return !recoveryInFlight
                    && expectedEpoch > 0
                    && expectedEpoch == resizeEpoch
                    && recoveredResizeEpoch < expectedEpoch;
        }

        boolean tryBeginResizeRecovery(int expectedEpoch, long nowMs) {
            if (!canCheckResize(expectedEpoch)) return false;
            recoveryInFlight = true;
            recoveredResizeEpoch = expectedEpoch;
            lastRecoveryAtMs = nowMs;
            hasRecovered = true;
            return true;
        }

        boolean tryBeginFocusRecovery(long nowMs) {
            if (recoveryInFlight) return false;
            if (hasRecovered && nowMs - lastRecoveryAtMs < FOCUS_RECOVERY_COOLDOWN_MS) return false;
            recoveryInFlight = true;
            lastRecoveryAtMs = nowMs;
            hasRecovered = true;
            return true;
        }

        boolean tryBeginFrameRecovery(long nowMs) {
            if (recoveryInFlight) return false;
            if (hasFrameRecovered && nowMs - lastFrameRecoveryAtMs < FRAME_RECOVERY_COOLDOWN_MS) return false;
            lastFrameRecoveryAtMs = nowMs;
            hasFrameRecovered = true;
            return true;
        }

        void finishRecovery() {
            recoveryInFlight = false;
        }
    }
}
