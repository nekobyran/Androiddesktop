package cn.paperfly.workbench;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure Java coordination for live-stage close, terminal cleanup, and session switch boundaries.
 * Keeps Android 10 forced terminal cleanup strictly isolated so Android 11+ (especially Android 14+
 * synthetic status-bar inset protection) never force-releases displays on inset removal failure
 * and never hands residual windows to a new session.
 */
final class LiveStageCleanup {
    static final String STAGE_CLOSED = "工作台已退出";
    static final String SESSION_ENDED = "会话已结束";
    static final String WINDOW_CLOSED = "应用已关闭";
    static final String WINDOW_RETURNED = "应用已返回系统任务";
    static final String WINDOW_REMOVED = "窗口已移除";
    static final String INSET_CLEAR_FAILED = "未能清理任务顶部状态栏占位，请重试";
    static final String PINNED_TASK_BLOCKED = "画中画未能安全交还，请先将小窗还原后重试";
    static final String RELEASE_FAILED = "未能释放应用窗口，请重试";
    static final String SESSION_SWITCH_CLEANUP_FAILED = "无法安全清理上一会话窗口，请重试";

    private LiveStageCleanup() {}

    enum OwnershipStatus {
        VERIFIED_ACTIVE,
        SESSION_ENDED,
        UNVERIFIED
    }

    static final class SessionOwnership {
        final OwnershipStatus status;
        final Map<String, Integer> ownedWindowDisplays;

        private SessionOwnership(OwnershipStatus status, Map<String, Integer> ownedWindowDisplays) {
            this.status = status;
            this.ownedWindowDisplays = ownedWindowDisplays;
        }

        static SessionOwnership verifiedActive(Map<String, Integer> windowDisplays) {
            Map<String, Integer> copy = new LinkedHashMap<>();
            if (windowDisplays != null) {
                for (Map.Entry<String, Integer> entry : windowDisplays.entrySet()) {
                    String windowId = entry.getKey();
                    Integer displayId = entry.getValue();
                    if (windowId != null && !windowId.isEmpty() && displayId != null && displayId > 0) {
                        copy.put(windowId, displayId);
                    }
                }
            }
            return new SessionOwnership(OwnershipStatus.VERIFIED_ACTIVE, Collections.unmodifiableMap(copy));
        }

        static SessionOwnership verifiedActive(String[] windowIds, int[] displayIds) {
            Map<String, Integer> map = new LinkedHashMap<>();
            if (windowIds != null && displayIds != null) {
                int count = Math.min(windowIds.length, displayIds.length);
                for (int i = 0; i < count; i++) {
                    String windowId = windowIds[i];
                    int displayId = displayIds[i];
                    if (windowId != null && !windowId.isEmpty() && displayId > 0) {
                        map.put(windowId, displayId);
                    }
                }
            }
            return new SessionOwnership(OwnershipStatus.VERIFIED_ACTIVE, Collections.unmodifiableMap(map));
        }

        static SessionOwnership fromServiceReply(boolean hasSessionActive, boolean sessionActive,
                                                 String[] windowIds, int[] displayIds) {
            if (!hasSessionActive) return unverified();
            if (!sessionActive) return sessionEnded();
            if (windowIds == null || displayIds == null || windowIds.length != displayIds.length) {
                return unverified();
            }
            return verifiedActive(windowIds, displayIds);
        }

        static SessionOwnership sessionEnded() {
            return new SessionOwnership(OwnershipStatus.SESSION_ENDED, Collections.emptyMap());
        }

        static SessionOwnership unverified() {
            return new SessionOwnership(OwnershipStatus.UNVERIFIED, Collections.emptyMap());
        }
    }

    static final class ClientWindowState {
        final String windowId;
        final int displayId;
        final int pendingCloseDisplayId;
        final boolean ready;
        final boolean requested;
        final boolean failed;
        final boolean hasPendingLoad;
        final boolean hasSurface;
        final boolean available;
        final boolean removedOrClosing;

        ClientWindowState(String windowId, int displayId, int pendingCloseDisplayId,
                          boolean ready, boolean requested, boolean failed,
                          boolean hasPendingLoad, boolean hasSurface,
                          boolean available, boolean removedOrClosing) {
            this.windowId = windowId;
            this.displayId = displayId;
            this.pendingCloseDisplayId = pendingCloseDisplayId;
            this.ready = ready;
            this.requested = requested;
            this.failed = failed;
            this.hasPendingLoad = hasPendingLoad;
            this.hasSurface = hasSurface;
            this.available = available;
            this.removedOrClosing = removedOrClosing;
        }

        boolean hadLiveState() {
            return ready || displayId >= 0 || requested || hasPendingLoad || pendingCloseDisplayId >= 0;
        }
    }

    enum RecoveryAction {
        IGNORE,
        KEEP_READY,
        KEEP_EXISTING_UNREADY,
        RESET_RELEASED,
        RESET_SESSION_ENDED,
        MARK_UNVERIFIED_RETRY,
        KEEP_UNOPENED
    }

    static final class WindowRecovery {
        final RecoveryAction action;
        final int serverDisplayId;
        final int pendingCloseDisplayId;

        WindowRecovery(RecoveryAction action, int serverDisplayId, int pendingCloseDisplayId) {
            this.action = action;
            this.serverDisplayId = serverDisplayId;
            this.pendingCloseDisplayId = pendingCloseDisplayId;
        }

        boolean needsCanvasReplan(boolean interruptedResize, boolean pendingLayout) {
            return action == RecoveryAction.KEEP_READY && (interruptedResize || pendingLayout);
        }
    }

    static boolean isSingleWindowClosedForRetry(String result) {
        return WINDOW_CLOSED.equals(result)
                || WINDOW_REMOVED.equals(result)
                || WINDOW_RETURNED.equals(result)
                || SESSION_ENDED.equals(result);
    }

    static boolean shouldAutoLoadUnopened(SessionOwnership ownership) {
        return ownership != null && ownership.status == OwnershipStatus.VERIFIED_ACTIVE;
    }

    static WindowRecovery planWindowRecovery(ClientWindowState window, SessionOwnership ownership) {
        if (window == null || window.removedOrClosing) {
            return new WindowRecovery(RecoveryAction.IGNORE, -1, -1);
        }
        SessionOwnership effective = ownership == null ? SessionOwnership.unverified() : ownership;
        if (effective.status == OwnershipStatus.VERIFIED_ACTIVE) {
            Integer liveDisplay = window.windowId == null ? null : effective.ownedWindowDisplays.get(window.windowId);
            if (liveDisplay != null && liveDisplay > 0) {
                if (window.ready && window.displayId == liveDisplay && window.hasSurface && !window.failed) {
                    return new WindowRecovery(RecoveryAction.KEEP_READY, liveDisplay, -1);
                }
                return new WindowRecovery(RecoveryAction.KEEP_EXISTING_UNREADY, liveDisplay, -1);
            }
            if (window.hadLiveState()) {
                return new WindowRecovery(RecoveryAction.RESET_RELEASED, -1, -1);
            }
            return new WindowRecovery(RecoveryAction.KEEP_UNOPENED, -1, -1);
        }
        if (effective.status == OwnershipStatus.SESSION_ENDED) {
            if (window.hadLiveState()) {
                return new WindowRecovery(RecoveryAction.RESET_SESSION_ENDED, -1, -1);
            }
            return new WindowRecovery(RecoveryAction.KEEP_UNOPENED, -1, -1);
        }
        if (window.hadLiveState()) {
            int toClose = window.displayId >= 0 ? window.displayId : window.pendingCloseDisplayId;
            return new WindowRecovery(RecoveryAction.MARK_UNVERIFIED_RETRY, -1, toClose);
        }
        return new WindowRecovery(RecoveryAction.KEEP_UNOPENED, -1, -1);
    }

    interface CloseBackend {
        void cancelAppLockWatch();
        void restorePausedBeforeHandoff();
        void prepareHandoff(boolean force);
        List<Integer> snapshotDisplayIds();
        String removeDisplay(int displayId, boolean force);
        void forceRemoveDisplay(int displayId);
        boolean containsDisplay(int displayId);
        boolean hasWindows();
        void finishHandoff();
        void resetPartialClose(boolean hasRemainingWindows);
        void resetAllState();
        void clearAllWindowsAndResetState();
        void logReleaseFailure(int displayId, Throwable error);
        void logUnexpectedForceFailure(Throwable error);
        void logFinalCleanupFailure(int displayId, Throwable error);
    }

    interface SessionBackend {
        boolean hasActiveSession();
        boolean hasWindows();
        String closeLiveEngine(boolean force);
        void cleanupStageEngine();
        void detachSession();
        void logCleanupWarning(String detail, Throwable error);
    }

    static boolean isWindowRemovedResult(String result) {
        return WINDOW_RETURNED.equals(result) || WINDOW_REMOVED.equals(result);
    }

    static boolean isCloseComplete(String result, boolean hasWindows) {
        return STAGE_CLOSED.equals(result) && !hasWindows;
    }

    static String closeStage(int sdkInt, boolean requestedForce, CloseBackend backend) {
        boolean effectiveForce = requestedForce && PlatformCapabilities.usesLegacyForcedCleanup(sdkInt);
        backend.cancelAppLockWatch();
        try {
            backend.restorePausedBeforeHandoff();
            backend.prepareHandoff(effectiveForce);
            String failure = null;
            for (int id : backend.snapshotDisplayIds()) {
                try {
                    String removed = backend.removeDisplay(id, effectiveForce);
                    boolean ok = isWindowRemovedResult(removed) && !backend.containsDisplay(id);
                    if (!ok && failure == null) {
                        failure = (removed != null && !removed.isEmpty() && !isWindowRemovedResult(removed))
                                ? removed
                                : RELEASE_FAILED;
                    }
                } catch (RuntimeException | LinkageError error) {
                    backend.logReleaseFailure(id, error);
                    if (failure == null) failure = RELEASE_FAILED;
                }
            }
            backend.finishHandoff();
            if (!effectiveForce && (failure != null || backend.hasWindows())) {
                backend.resetPartialClose(backend.hasWindows());
                return failure != null ? failure : RELEASE_FAILED;
            }
            backend.resetAllState();
            return STAGE_CLOSED;
        } catch (RuntimeException | LinkageError error) {
            if (!effectiveForce) throw error;
            backend.logUnexpectedForceFailure(error);
            return STAGE_CLOSED;
        } finally {
            if (effectiveForce) {
                for (int id : backend.snapshotDisplayIds()) {
                    try {
                        backend.forceRemoveDisplay(id);
                    } catch (RuntimeException | LinkageError error) {
                        backend.logFinalCleanupFailure(id, error);
                    }
                }
                backend.clearAllWindowsAndResetState();
            }
        }
    }

    static String closeSession(SessionBackend backend) {
        String result = backend.closeLiveEngine(false);
        if (isCloseComplete(result, backend.hasWindows())) {
            backend.detachSession();
        }
        return result;
    }

    static void cleanupTerminal(int sdkInt, SessionBackend backend) {
        boolean force = PlatformCapabilities.usesLegacyForcedCleanup(sdkInt);
        try {
            String result = backend.closeLiveEngine(force);
            if (!isCloseComplete(result, backend.hasWindows())) {
                backend.logCleanupWarning(result, null);
            }
        } catch (RuntimeException | LinkageError error) {
            backend.logCleanupWarning("Unable to complete safe live-stage handoff", error);
        } finally {
            backend.cleanupStageEngine();
            backend.detachSession();
        }
    }

    static final long[] HOST_REMOVAL_RETRY_DELAYS_MS = { 150L, 500L };

    enum HostTaskCheck {
        REMOVED,
        STILL_PRESENT,
        UNVERIFIABLE
    }

    enum HostTaskCleanupOutcome {
        CLEANED,
        IGNORED_STALE,
        RETRY_LATER,
        ABORTED_PRESENT,
        ABORTED_UNVERIFIABLE
    }

    interface HostTaskCleanupBackend {
        boolean matchesSessionAndHost(Object expectedSession, int expectedHostTaskId);
        HostTaskCheck checkHostTaskPresence(int hostTaskId);
        void cleanupTerminalForRemovedHost();
    }

    static final class TaskRootSnapshot {
        final int rootId;
        final int[] childTaskIds;

        TaskRootSnapshot(int rootId, int[] childTaskIds) {
            this.rootId = rootId;
            this.childTaskIds = childTaskIds;
        }
    }

    static boolean containsTaskId(boolean legacyStackApi, int targetTaskId, int rootId, int[] childTaskIds) {
        if (targetTaskId < 0) return false;
        if (childTaskIds != null && childTaskIds.length > 0) {
            for (int child : childTaskIds) {
                if (child == targetTaskId) return true;
            }
            if (legacyStackApi) return false;
        }
        return rootId == targetTaskId;
    }

    static HostTaskCheck evaluateHostTaskPresence(boolean legacyStackApi, int targetTaskId,
                                                  List<TaskRootSnapshot> roots) {
        if (targetTaskId < 0) return HostTaskCheck.REMOVED;
        if (roots == null || roots.isEmpty()) return HostTaskCheck.UNVERIFIABLE;
        boolean sawValidTask = false;
        boolean sawMalformedEntry = false;
        for (TaskRootSnapshot root : roots) {
            if (root == null) {
                sawMalformedEntry = true;
                continue;
            }
            if (containsTaskId(legacyStackApi, targetTaskId, root.rootId, root.childTaskIds)) {
                return HostTaskCheck.STILL_PRESENT;
            }
            if (legacyStackApi) {
                if (root.childTaskIds == null) {
                    sawMalformedEntry = true;
                } else {
                    for (int child : root.childTaskIds) {
                        if (child >= 0) sawValidTask = true;
                        else sawMalformedEntry = true;
                    }
                }
            } else {
                if (root.rootId < 0) {
                    sawMalformedEntry = true;
                } else {
                    sawValidTask = true;
                }
                if (root.childTaskIds != null) {
                    for (int child : root.childTaskIds) {
                        if (child < 0) sawMalformedEntry = true;
                    }
                }
            }
        }
        if (sawMalformedEntry || !sawValidTask) {
            return HostTaskCheck.UNVERIFIABLE;
        }
        return HostTaskCheck.REMOVED;
    }

    static HostTaskCleanupOutcome handleHostTaskRemoved(Object expectedSession, int expectedHostTaskId,
                                                        int attempt, int maxRetries,
                                                        HostTaskCleanupBackend backend) {
        return handleHostTaskRemoved(expectedSession, expectedHostTaskId, attempt, maxRetries, true, backend);
    }

    static HostTaskCleanupOutcome handleHostTaskRemoved(Object expectedSession, int expectedHostTaskId,
                                                        int attempt, int maxRetries, boolean retryOnPresent,
                                                        HostTaskCleanupBackend backend) {
        if (expectedSession == null || expectedHostTaskId < 0 || backend == null) {
            return HostTaskCleanupOutcome.IGNORED_STALE;
        }
        if (!backend.matchesSessionAndHost(expectedSession, expectedHostTaskId)) {
            return HostTaskCleanupOutcome.IGNORED_STALE;
        }
        HostTaskCheck presence = backend.checkHostTaskPresence(expectedHostTaskId);
        if (presence == HostTaskCheck.REMOVED) {
            backend.cleanupTerminalForRemovedHost();
            return HostTaskCleanupOutcome.CLEANED;
        }
        if (presence == HostTaskCheck.STILL_PRESENT) {
            return (retryOnPresent && attempt < maxRetries)
                    ? HostTaskCleanupOutcome.RETRY_LATER
                    : HostTaskCleanupOutcome.ABORTED_PRESENT;
        }
        if (attempt < maxRetries) {
            return HostTaskCleanupOutcome.RETRY_LATER;
        }
        return HostTaskCleanupOutcome.ABORTED_UNVERIFIABLE;
    }

    static void prepareSessionSwitch(SessionBackend backend) {
        if (!backend.hasActiveSession() && !backend.hasWindows()) return;
        String result = backend.closeLiveEngine(false);
        if (!isCloseComplete(result, backend.hasWindows())) {
            String detail = (result != null && !result.isEmpty() && !STAGE_CLOSED.equals(result))
                    ? result
                    : SESSION_SWITCH_CLEANUP_FAILED;
            throw new IllegalStateException(detail);
        }
        backend.cleanupStageEngine();
        backend.detachSession();
    }
}
