package cn.paperfly.workbench;

import java.util.Arrays;
import java.util.Set;

/** UI-owned ticket for one lock. Keep it across unlock into another app until the host resumes. */
final class ScreenOffPolicy {
    static boolean shouldReturnFocus(int sdk,int hostDisplay,boolean interactive) {
        return !interactive && hostDisplay == 0 && PlatformCapabilities.supportsRailPause(sdk);
    }

    private int[] targets = new int[0];
    private boolean wakeStarted;
    private int[] waking;
    private final java.util.List<int[]> activeWakeBatches = new java.util.ArrayList<>();

    /** A late display must not depend on an earlier batch that may contain a stale id. */
    int[] newlyActive(int[] current, int... reactivated) {
        if (wakeStarted) return new int[0];
        int[] delta = new int[current.length];
        int count = 0;
        for (int id : current) {
            if (!contains(targets, id) || contains(reactivated, id)) delta[count++] = id;
        }
        targets = current;
        return count == delta.length ? delta : Arrays.copyOf(delta, count);
    }

    int[] retryTargets(ScreenOffPolicy current, int[] failed, int[] active) {
        if (wakeStarted || this != current) return new int[0];
        return intersection(failed, active);
    }

    /** Never resume a display that has left the session or acquired a rail pause. */
    int[] beginWake(int[] active, Set<Integer> failedReclaims) {
        if (wakeStarted && targets.length == 0) return null;
        wakeStarted = true;
        int[] eligible = intersection(targets, active);
        int[] deferred = new int[failedReclaims.isEmpty() ? 0 : eligible.length];
        int ready = 0, pending = 0;
        for (int id : eligible) {
            // A tap to retry a failed reclaim can make this display available later.
            if (failedReclaims.contains(id)) deferred[pending++] = id;
            else eligible[ready++] = id;
        }
        targets = pending == deferred.length ? deferred : Arrays.copyOf(deferred, pending);
        // A repeated onResume can find only unreclaimed tasks while the prior wake is in flight.
        // Only a real, later transaction may take over responsibility for restoring focus.
        if (ready == 0) return new int[0];
        waking = ready == eligible.length ? eligible : Arrays.copyOf(eligible, ready);
        activeWakeBatches.add(waking);
        return waking;
    }

    boolean hasPendingWake() { return targets.length > 0; }
    boolean wakeInFlight() { return waking != null; }
    boolean hasActiveWakeBatches() { return !activeWakeBatches.isEmpty(); }

    /**
     * Records completion of any batch belonging to this wake cycle (including an earlier batch
     * superseded by a later partial wake) so its per-display failures are never dropped.
     */
    boolean acceptWakeResult(int[] batch) {
        if (batch == null) return false;
        for (int i = 0; i < activeWakeBatches.size(); i++) {
            if (activeWakeBatches.get(i) == batch) {
                activeWakeBatches.remove(i);
                return true;
            }
        }
        return false;
    }

    boolean finishWake(int[] batch) {
        acceptWakeResult(batch);
        if (waking == null || waking != batch) return false;
        waking = null;
        return true;
    }

    interface WakeCall {
        WakeReply setActive(int[] displays);
    }

    static final class WakeReply {
        final boolean success;
        final boolean stateChanged;
        final int[] changedDisplays;
        final int[] emptyDisplays;
        final int[] missingDisplays;

        WakeReply(boolean success, int[] emptyDisplays) {
            this(success, success, null, emptyDisplays, emptyDisplays);
        }

        WakeReply(boolean success, boolean stateChanged, int[] changedDisplays,
                int[] emptyDisplays, int[] missingDisplays) {
            this.success = success;
            this.stateChanged = stateChanged;
            this.changedDisplays = changedDisplays == null ? null : changedDisplays.clone();
            this.emptyDisplays = emptyDisplays == null ? new int[0] : emptyDisplays.clone();
            this.missingDisplays = missingDisplays == null
                    ? this.emptyDisplays.clone()
                    : missingDisplays.clone();
        }

        boolean isEmpty(int display) {
            return contains(emptyDisplays, display);
        }

        boolean isMissing(int display) {
            return contains(missingDisplays, display) || contains(emptyDisplays, display);
        }

        boolean wasWoken(int display) {
            return changedDisplays != null ? contains(changedDisplays, display) : stateChanged;
        }
    }

    static final class WakeOutcome {
        final int[] restored;
        final int[] woken;
        final int[] empty;
        final int[] missing;
        final int[] failed;

        WakeOutcome(int[] restored, int[] woken, int[] empty, int[] missing, int[] failed) {
            this.restored = restored;
            this.woken = woken;
            this.empty = empty;
            this.missing = missing;
            this.failed = failed;
        }

        int[] succeededDisplays() { return restored.clone(); }
        int[] wokenDisplays() { return woken.clone(); }
        int[] emptyDisplays() { return empty.clone(); }
        int[] missingDisplays() { return missing.clone(); }
        int[] failedDisplays() { return failed.clone(); }
    }

    /**
     * Wake screen-off paused displays with a single batch call on the happy path, and classify
     * per-display outcomes on failure so empty/missing displays reopen cleanly, actually-woken
     * displays keep blank-hole protection until their first new frame, and non-empty failures
     * remain tracked for retry instead of stranding the primary window inactive.
     */
    static WakeOutcome wakeDisplays(int[] displays, WakeCall call) {
        if (displays == null || displays.length == 0) {
            return new WakeOutcome(new int[0], new int[0], new int[0], new int[0], new int[0]);
        }
        WakeReply batch = call.setActive(displays);
        if (batch != null && batch.success) {
            int[] woken = new int[displays.length];
            int wokenCount = 0;
            for (int id : displays) {
                if (batch.wasWoken(id)) woken[wokenCount++] = id;
            }
            return new WakeOutcome(displays.clone(), Arrays.copyOf(woken, wokenCount),
                    new int[0], new int[0], new int[0]);
        }
        if (displays.length == 1) {
            int only = displays[0];
            if (batch != null && batch.isMissing(only)) {
                int[] empty = batch.isEmpty(only) ? new int[]{only} : new int[0];
                return new WakeOutcome(new int[0], new int[0], empty, new int[]{only}, new int[0]);
            }
            boolean wokenBeforeRetry = batch != null && batch.wasWoken(only);
            WakeReply retry = call.setActive(displays);
            if (retry != null && retry.success) {
                int[] woken = (wokenBeforeRetry || retry.wasWoken(only)) ? new int[]{only} : new int[0];
                return new WakeOutcome(new int[]{only}, woken, new int[0], new int[0], new int[0]);
            }
            if (retry != null && retry.isMissing(only)) {
                int[] empty = retry.isEmpty(only) ? new int[]{only} : new int[0];
                return new WakeOutcome(new int[0], new int[0], empty, new int[]{only}, new int[0]);
            }
            return new WakeOutcome(new int[0], new int[0], new int[0], new int[0], new int[]{only});
        }
        int[] restored = new int[displays.length];
        int[] woken = new int[displays.length];
        int[] empty = new int[displays.length];
        int[] missing = new int[displays.length];
        int[] failed = new int[displays.length];
        int restoredCount = 0, wokenCount = 0, emptyCount = 0, missingCount = 0, failedCount = 0;
        for (int id : displays) {
            if (batch != null && batch.isMissing(id)) {
                if (batch.isEmpty(id)) empty[emptyCount++] = id;
                missing[missingCount++] = id;
                continue;
            }
            boolean wokenBeforeRetry = batch != null && batch.wasWoken(id);
            WakeReply single = call.setActive(new int[]{id});
            if (single != null && single.success) {
                restored[restoredCount++] = id;
                if (wokenBeforeRetry || single.wasWoken(id)) woken[wokenCount++] = id;
            } else if (single != null && single.isMissing(id)) {
                if (single.isEmpty(id)) empty[emptyCount++] = id;
                missing[missingCount++] = id;
            } else {
                failed[failedCount++] = id;
            }
        }
        return new WakeOutcome(
                Arrays.copyOf(restored, restoredCount),
                Arrays.copyOf(woken, wokenCount),
                Arrays.copyOf(empty, emptyCount),
                Arrays.copyOf(missing, missingCount),
                Arrays.copyOf(failed, failedCount));
    }

    private static int[] intersection(int[] requested, int[] active) {
        int[] result = new int[requested.length];
        int count = 0;
        for (int id : requested) if (contains(active, id)) result[count++] = id;
        return count == result.length ? result : Arrays.copyOf(result, count);
    }

    private static boolean contains(int[] ids, int id) {
        for (int item : ids) if (item == id) return true;
        return false;
    }
}
