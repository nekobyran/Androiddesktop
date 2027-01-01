package cn.paperfly.workbench;

final class StandaloneWatchPolicy {
    static final long DETACHED_DELAY_MS = 1000L;
    static final long DETACHED_SCREEN_OFF_DELAY_MS = 30000L;
    static final long ATTACHED_DELAY_MS = 15000L;
    static final long ATTACHED_SCREEN_OFF_DELAY_MS = 60000L;
    private static final long MAX_FAILURE_DELAY_MS = 30000L;
    private static final long FAILURE_LOG_INTERVAL_MS = 30000L;
    private static final int MAX_FAILURES = 6;
    private int failures;
    private boolean failureLogStarted;
    private long lastFailureLogMs;

    long onSuccess(boolean attached) {
        return onSuccess(attached, true);
    }

    long onSuccess(boolean attached, boolean interactive) {
        failures = 0;
        failureLogStarted = false;
        if (!interactive) {
            return attached ? ATTACHED_SCREEN_OFF_DELAY_MS : DETACHED_SCREEN_OFF_DELAY_MS;
        }
        return attached ? ATTACHED_DELAY_MS : DETACHED_DELAY_MS;
    }

    long onFailure() {
        failures = Math.min(failures + 1, MAX_FAILURES);
        return Math.min(MAX_FAILURE_DELAY_MS, DETACHED_DELAY_MS << (failures - 1));
    }

    boolean shouldLogFailure(long nowMs) {
        if (failureLogStarted && nowMs - lastFailureLogMs < FAILURE_LOG_INTERVAL_MS) return false;
        failureLogStarted = true;
        lastFailureLogMs = nowMs;
        return true;
    }

    /** Only a real transition into STATE_ON should interrupt a detached screen-off sleep. */
    static boolean isScreenOnTransition(int previousDisplayState, int currentDisplayState, int stateOn) {
        return currentDisplayState == stateOn && previousDisplayState != stateOn;
    }
}
