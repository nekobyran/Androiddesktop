package cn.paperfly.workbench;

/**
 * A single UI-thread selection for the current Stage. Window ids are local to this
 * session. A new intent supersedes both the previous target and its continuation.
 * Opening a display is independent of choosing it: a late open can still supply a
 * frame, but only a current request may promote that window.
 */
final class StageSelection {
    private enum Phase { RECLAIM, RETRY_SELECT, RETRY_TOUCH, RESUME, OPEN, RAIL_FRAME, HANDOFF }

    static final class Request {
        final int windowId;
        final Runnable after;
        // Captured on the rail tap. Cold starts and task recovery must never
        // silently turn a single-pane exchange into a whole-card selection.
        final int directedTarget;
        private final Phase phase;

        boolean retryingSurface() {
            return phase == Phase.RETRY_SELECT || phase == Phase.RETRY_TOUCH;
        }

        boolean explicitlySelected() {
            return phase == Phase.RETRY_SELECT || phase == Phase.RECLAIM;
        }

        private Request(int windowId, Runnable after, Phase phase, int directedTarget) {
            this.windowId = windowId;
            this.after = after;
            this.phase = phase;
            this.directedTarget = directedTarget;
        }
    }

    private Request current;

    void defer(int windowId, Runnable after) {
        defer(windowId, after, -1);
    }

    void defer(int windowId, Runnable after, int directedTarget) {
        current = new Request(windowId, after, Phase.RECLAIM, directedTarget);
    }

    void retrySurface(int windowId, Runnable after) {
        retrySurface(windowId, after, -1);
    }

    void retrySurface(int windowId, Runnable after, int directedTarget) {
        current = new Request(windowId, after, Phase.RETRY_SELECT, directedTarget);
    }

    void retryTouch(int windowId) {
        current = new Request(windowId, null, Phase.RETRY_TOUCH, -1);
    }

    Request takeDeferred() {
        return current != null && (in(Phase.RECLAIM) || current.retryingSurface()) ? take() : null;
    }

    void onBackground() {
        // An app lock may temporarily send Stage to the background during launch.
        if (!awaitingOpen()) clear();
        else if (current.after != null) awaitOpen(current.windowId, null, current.directedTarget);
    }

    Request beginResume(int windowId, Runnable after) {
        return beginResume(windowId, after, -1);
    }

    Request beginResume(int windowId, Runnable after, int directedTarget) {
        current = new Request(windowId, after, Phase.RESUME, directedTarget);
        return current;
    }

    // Different resume requests can target the same window. Only the exact request
    // that started this rail operation may complete or cancel it.
    boolean finishResume(Request request) {
        if (current != request || !in(Phase.RESUME)) return false;
        current = null;
        return true;
    }

    enum FirstFrame { PROCEED, WAIT, RETRY }

    // A display can be ready before its first frame. A second rail tap must
    // keep the same destination while the existing load or an explicit retry runs.
    FirstFrame checkFirstFrame(int windowId, Runnable after, int directedTarget, int frames, boolean timedOut) {
        if (directedTarget < 0 || frames > 0) return FirstFrame.PROCEED;
        awaitOpen(windowId, after, directedTarget);
        return timedOut ? FirstFrame.RETRY : FirstFrame.WAIT;
    }

    // While the old mirror hands off, keep the incoming window awake. A
    // second tap (even on the same app) owns a different selection.
    Request beginHandoff(int windowId, Runnable after, int directedTarget) {
        current = new Request(windowId, after, Phase.HANDOFF, directedTarget);
        return current;
    }

    boolean awaitingHandoff() {
        return in(Phase.HANDOFF);
    }

    boolean finishHandoff(Request request) {
        if (current != request || !awaitingHandoff()) return false;
        current = null;
        return true;
    }

    // Never replay a drop, paste or other continuation against a new task.
    boolean canRecoverPaused(int windowId) {
        return in(Phase.RESUME) && current.windowId == windowId && current.after == null;
    }

    void awaitOpen(int windowId, Runnable after) {
        awaitOpen(windowId, after, -1);
    }

    void awaitOpen(int windowId, Runnable after, int directedTarget) {
        current = new Request(windowId, after, Phase.OPEN, directedTarget);
    }

    // A paused task can disappear while the shell is resuming it. Retry the
    // same selection only if the user has not moved on to another window.
    boolean reopen(int windowId) {
        if (!in(Phase.RESUME) || current.windowId != windowId) return false;
        awaitOpen(windowId, null, current.directedTarget);
        return true;
    }

    boolean awaitingOpen() {
        return in(Phase.OPEN) || in(Phase.RAIL_FRAME);
    }

    // A single, visible lazy card can draw its first frame in place. Keep the old primary
    // until then, without redirecting a notification, a paste or a split-pane exchange.
    boolean awaitRailFrame(int windowId) {
        if (!awaitingOpen(windowId) || current.after != null || current.directedTarget >= 0) return false;
        if (!in(Phase.RAIL_FRAME)) current = new Request(windowId, null, Phase.RAIL_FRAME, -1);
        return true;
    }

    boolean needsFirstFrame(int windowId) {
        return awaitingOpen(windowId) && (current.directedTarget >= 0 || in(Phase.RAIL_FRAME));
    }

    // beginResume supersedes the current request. A second ordinary tap on this same
    // still-loading card must not supersede the wait and promote a blank surface.
    boolean keepRailWait(int windowId, Runnable after, int directedTarget) {
        return in(Phase.RAIL_FRAME) && current.windowId == windowId && after == null && directedTarget < 0;
    }

    boolean awaitingOpen(int windowId) {
        return awaitingOpen() && current.windowId == windowId;
    }

    int openingDirectedTarget(int windowId) {
        return awaitingOpen(windowId) ? current.directedTarget : -1;
    }

    int awaitingOpenWindowId() {
        return awaitingOpen() ? current.windowId : -1;
    }

    Request takeOpened(int windowId) {
        return awaitingOpen(windowId) ? take() : null;
    }

    Request takeOpenedIf(java.util.function.IntPredicate matches) {
        return awaitingOpen() && matches != null && matches.test(current.windowId) ? take() : null;
    }

    void openFailed(int windowId, boolean waitingForUnlock) {
        if (!awaitingOpen(windowId)) return;
        // Unlock can retry the window, but must not replay an old interaction.
        if (waitingForUnlock) awaitOpen(windowId, null, current.directedTarget);
        else clear();
    }

    void cancelContinuation(Runnable after) {
        if (after != null && current != null && current.after == after) clear();
    }

    void cancel(int windowId) {
        if (current != null && current.windowId == windowId) clear();
    }

    void clear() {
        current = null;
    }

    private boolean in(Phase phase) {
        return current != null && current.phase == phase;
    }

    private Request take() {
        Request request = current;
        current = null;
        return request;
    }
}
