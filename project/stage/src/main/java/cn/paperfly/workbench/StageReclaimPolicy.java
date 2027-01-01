package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure policy for deciding retry backoff, pending retention, and failure display fallback when
 * reclaiming workspace tasks after stop/screen-off.
 */
final class StageReclaimPolicy {
    static final int MAX_HOST_PENDING_ATTEMPTS = 12;
    static final long FAST_RETRY_DELAY_MS = 120L;
    static final long MEDIUM_RETRY_DELAY_MS = 200L;
    static final long SLOW_RETRY_DELAY_MS = 300L;
    static final long BACKGROUND_HANDOFF_SETTLE_MS = 180L;
    static final long BACKGROUND_HIBERNATE_DELAY_MS = 1500L;

    static boolean shouldScheduleBackgroundHibernate(int sdkInt, boolean externalStage,
                                                     boolean stagePresented, boolean hasLiveWindows) {
        return PlatformCapabilities.supportsWindowTransactions(sdkInt)
                && !externalStage
                && stagePresented
                && hasLiveWindows;
    }

    static boolean shouldRunScheduledHibernate(boolean sessionMatches, boolean epochMatches,
                                               boolean stagePresented, boolean externalStage,
                                               boolean hostVisible, boolean rootsValid) {
        return sessionMatches
                && epochMatches
                && stagePresented
                && !externalStage
                && !hostVisible
                && rootsValid;
    }

    static boolean canHibernateWindow(boolean hasLiveDisplay, boolean hasStableArea,
                                      boolean restorePending, boolean restoringPhysicalRoot,
                                      boolean physicalHandoffInProgress, boolean hasTrackedTopInset,
                                      boolean hasVerifiedTaskIdentity, boolean displayEmpty,
                                      boolean surfaceValid) {
        return hasLiveDisplay
                && !hasStableArea
                && restorePending
                && !restoringPhysicalRoot
                && !physicalHandoffInProgress
                && !hasTrackedTopInset
                && hasVerifiedTaskIdentity
                && displayEmpty
                && surfaceValid;
    }

    /**
     * Pure-Java dual-table tracker for live virtual displays and hibernated background windows.
     * Keeps live lookups lock-free while guaranteeing idempotent display-ID snapshots,
     * rollback on failed rebind, peer enumeration across both tables, and leak-free cleanup.
     */
    static final class HibernationState<W> {
        static final class Entry<W> {
            final String windowId;
            final int oldDisplayId;
            final W window;

            Entry(String windowId, int oldDisplayId, W window) {
                this.windowId = windowId;
                this.oldDisplayId = oldDisplayId;
                this.window = window;
            }
        }

        private final Map<Integer, W> liveByDisplay = new ConcurrentHashMap<>();
        private final Map<Integer, String> liveWindowIdByDisplay = new ConcurrentHashMap<>();
        private final Map<String, Entry<W>> hibernatedByWindowId = new LinkedHashMap<>();
        private final java.util.Set<String> droppedWindowIds = new java.util.LinkedHashSet<>();

        void putLive(int displayId, String windowId, W window) {
            if (displayId <= 0 || windowId == null || window == null) return;
            hibernatedByWindowId.remove(windowId);
            droppedWindowIds.remove(windowId);
            liveByDisplay.put(displayId, window);
            liveWindowIdByDisplay.put(displayId, windowId);
        }

        W getLive(int displayId) {
            return liveByDisplay.get(displayId);
        }

        W removeLive(int displayId) {
            liveWindowIdByDisplay.remove(displayId);
            return liveByDisplay.remove(displayId);
        }

        Map<Integer, W> liveMap() {
            return liveByDisplay;
        }

        boolean hasLive() {
            return !liveByDisplay.isEmpty();
        }

        boolean hasHibernated() {
            return !hibernatedByWindowId.isEmpty();
        }

        boolean hasAny() {
            return !liveByDisplay.isEmpty() || !hibernatedByWindowId.isEmpty();
        }

        int totalCount() {
            return liveByDisplay.size() + hibernatedByWindowId.size();
        }

        boolean containsWindowId(String windowId) {
            if (windowId == null) return false;
            if (hibernatedByWindowId.containsKey(windowId)) return true;
            for (String liveId : liveWindowIdByDisplay.values()) {
                if (windowId.equals(liveId)) return true;
            }
            return false;
        }

        Entry<W> hibernate(int displayId, String windowId) {
            W window = liveByDisplay.remove(displayId);
            String recordedId = liveWindowIdByDisplay.remove(displayId);
            if (window == null) return null;
            String effectiveId = windowId != null ? windowId : recordedId;
            if (effectiveId == null) return null;
            Entry<W> entry = new Entry<>(effectiveId, displayId, window);
            hibernatedByWindowId.put(effectiveId, entry);
            return entry;
        }

        Entry<W> materialize(String windowId, int newDisplayId) {
            if (windowId == null || newDisplayId <= 0) return null;
            Entry<W> entry = hibernatedByWindowId.remove(windowId);
            if (entry == null) return null;
            liveByDisplay.put(newDisplayId, entry.window);
            liveWindowIdByDisplay.put(newDisplayId, windowId);
            return entry;
        }

        boolean rollbackMaterialize(String windowId, int newDisplayId, int oldDisplayId) {
            if (windowId == null || newDisplayId <= 0) return false;
            W window = liveByDisplay.remove(newDisplayId);
            liveWindowIdByDisplay.remove(newDisplayId);
            if (window == null) return false;
            hibernatedByWindowId.put(windowId, new Entry<>(windowId, oldDisplayId, window));
            return true;
        }

        Entry<W> getHibernatedByWindowId(String windowId) {
            return windowId == null ? null : hibernatedByWindowId.get(windowId);
        }

        Entry<W> findHibernated(int oldDisplayId, String expectedWindowId) {
            if (expectedWindowId != null && !expectedWindowId.isEmpty()) {
                Entry<W> entry = hibernatedByWindowId.get(expectedWindowId);
                if (entry == null) return null;
                if (oldDisplayId > 0 && entry.oldDisplayId != oldDisplayId) return null;
                return entry;
            }
            if (oldDisplayId <= 0) return null;
            for (Entry<W> entry : hibernatedByWindowId.values()) {
                if (entry.oldDisplayId == oldDisplayId) return entry;
            }
            return null;
        }

        Entry<W> removeHibernated(String windowId) {
            if (windowId == null) return null;
            droppedWindowIds.remove(windowId);
            return hibernatedByWindowId.remove(windowId);
        }

        Entry<W> recordDropped(String windowId) {
            if (windowId == null || windowId.isEmpty()) return null;
            Entry<W> removed = hibernatedByWindowId.remove(windowId);
            droppedWindowIds.add(windowId);
            return removed;
        }

        void clearDropped(String windowId) {
            if (windowId != null) droppedWindowIds.remove(windowId);
        }

        List<String> droppedWindowIdsSnapshot() {
            return droppedWindowIds.isEmpty()
                    ? Collections.emptyList()
                    : new ArrayList<>(droppedWindowIds);
        }

        List<Entry<W>> hibernatedSnapshot() {
            return hibernatedByWindowId.isEmpty()
                    ? Collections.emptyList()
                    : new ArrayList<>(hibernatedByWindowId.values());
        }

        List<Entry<W>> drainHibernated() {
            droppedWindowIds.clear();
            if (hibernatedByWindowId.isEmpty()) return Collections.emptyList();
            List<Entry<W>> drained = new ArrayList<>(hibernatedByWindowId.values());
            hibernatedByWindowId.clear();
            return drained;
        }

        List<W> allWindows() {
            List<W> result = new ArrayList<>(totalCount());
            result.addAll(liveByDisplay.values());
            for (Entry<W> entry : hibernatedByWindowId.values()) {
                result.add(entry.window);
            }
            return result;
        }

        Map<String, Integer> liveWindowDisplays() {
            if (liveWindowIdByDisplay.isEmpty()) return Collections.emptyMap();
            Map<String, Integer> result = new LinkedHashMap<>();
            for (Map.Entry<Integer, String> entry : liveWindowIdByDisplay.entrySet()) {
                Integer displayId = entry.getKey();
                String windowId = entry.getValue();
                if (displayId != null && displayId > 0 && windowId != null && !windowId.isEmpty()) {
                    result.put(windowId, displayId);
                }
            }
            return result;
        }

        void clearLive() {
            liveByDisplay.clear();
            liveWindowIdByDisplay.clear();
        }
    }

    static final class Decision {
        final boolean retry;
        final long retryDelayMs;
        final boolean keepPending;
        final int[] failureDisplays;

        Decision(boolean retry, long retryDelayMs, boolean keepPending, int[] failureDisplays) {
            this.retry = retry;
            this.retryDelayMs = retryDelayMs;
            this.keepPending = keepPending;
            this.failureDisplays = failureDisplays;
        }
    }

    private StageReclaimPolicy() {}

    enum InterruptedResume { NONE, TASKS, SURFACES }

    static InterruptedResume interruptedOnStop(boolean reclaimRunning, boolean surfaceResumePending) {
        if (surfaceResumePending) return InterruptedResume.SURFACES;
        return reclaimRunning ? InterruptedResume.TASKS : InterruptedResume.NONE;
    }

    static long retryDelayMs(int attempt) {
        if (attempt < 4) return FAST_RETRY_DELAY_MS;
        if (attempt < 8) return MEDIUM_RETRY_DELAY_MS;
        return SLOW_RETRY_DELAY_MS;
    }

    static Decision decide(boolean success, boolean hostPending, int attempt,
                           int[] failedDisplays, int[] openDisplays) {
        return decide(success, hostPending, false, attempt, failedDisplays, openDisplays);
    }

    static Decision decide(boolean success, boolean hostPending, boolean physicalRootPending,
                           int attempt, int[] failedDisplays, int[] openDisplays) {
        if ((hostPending || physicalRootPending) && attempt < MAX_HOST_PENDING_ATTEMPTS) {
            return new Decision(true, retryDelayMs(attempt), true, new int[0]);
        }
        int[] failures;
        if (failedDisplays != null && failedDisplays.length > 0) {
            failures = Arrays.copyOf(failedDisplays, failedDisplays.length);
        } else if (!success || hostPending) {
            failures = openDisplays == null ? new int[0] : Arrays.copyOf(openDisplays, openDisplays.length);
        } else {
            failures = new int[0];
        }
        return new Decision(false, 0L, hostPending, failures);
    }

    static boolean shouldResumeOnWindowFocus(boolean hasFocus, boolean ending, boolean stopped,
                                             boolean paused, boolean serviceReady,
                                             boolean pending, boolean running) {
        return hasFocus && !ending && !stopped && !paused && serviceReady && pending && !running;
    }

    enum PhysicalHandoffAction {
        NONE,
        MARK_PENDING,
        RECONCILE_NOW
    }

    static PhysicalHandoffAction afterPhysicalHandoff(
            boolean success, boolean movedToMain, boolean sameGeneration, boolean surfacesParked,
            boolean hasFocus, boolean ending, boolean stopped, boolean paused,
            boolean serviceReady, boolean reclaimRunning) {
        if (!sameGeneration || surfacesParked) return PhysicalHandoffAction.NONE;
        if (success) return PhysicalHandoffAction.MARK_PENDING;
        if (!movedToMain) return PhysicalHandoffAction.NONE;
        if (shouldResumeOnWindowFocus(hasFocus, ending, stopped, paused, serviceReady, true, reclaimRunning)) {
            return PhysicalHandoffAction.RECONCILE_NOW;
        }
        return PhysicalHandoffAction.MARK_PENDING;
    }

    static boolean shouldWakeReconciledDisplay(boolean active, boolean surfaceAttached, boolean restorePending) {
        return active && surfaceAttached && !restorePending;
    }

    // A task moved back while hidden can hold the entire WAKE transition open for five seconds.
    static boolean needsRevealBeforePause(String manufacturer, String device, int sdk, boolean pending) {
        return pending && sdk == 35 && "marble".equalsIgnoreCase(device)
                && "Xiaomi".equalsIgnoreCase(manufacturer);
    }

    /**
     * After a background handoff moves owned tasks onto display 0, Android 16+ Shell transitions
     * and OEM ActivityEmbedding/MultiLands transitions can still be reparenting those task layers
     * asynchronously. Deferring reclaim briefly avoids moving the task back to its virtual display
     * while the outgoing display-0 reparent transaction is still in flight.
     */
    static long handoffSettleRemainingMs(int sdk, long lastHandoffUptimeMs, long nowUptimeMs) {
        if (sdk < 36 || lastHandoffUptimeMs <= 0L) return 0L;
        long elapsed = nowUptimeMs - lastHandoffUptimeMs;
        if (elapsed < 0L || elapsed >= BACKGROUND_HANDOFF_SETTLE_MS) return 0L;
        return BACKGROUND_HANDOFF_SETTLE_MS - elapsed;
    }
}
