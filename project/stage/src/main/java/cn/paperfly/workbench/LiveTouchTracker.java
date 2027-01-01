package cn.paperfly.workbench;

import java.util.HashMap;
import java.util.Map;

/**
 * Pure-Java per-display pointer state tracker for injected touch streams.
 *
 * <p>Android's InputDispatcher/InputVerifier tracks active pointers per (displayId, DeviceId(-1)).
 * If an injected stream loses its closing UP/CANCEL or receives an ACTION_CANCEL with stale pointer
 * IDs (e.g. a pointer that already lifted in ACTION_POINTER_UP), InputVerifier can reject
 * future DOWN/MOVE/UP events on that display. Only transitions change the pointer set.
 * MOVE can refresh an accepted pen stroke without rebuilding the pointer snapshot.
 */
final class LiveTouchTracker {
    static final int MAX_POINTERS = 10;
    static final int ACTION_DOWN = 0;
    static final int ACTION_UP = 1;
    static final int ACTION_MOVE = 2;
    static final int ACTION_CANCEL = 3;
    static final int ACTION_POINTER_DOWN = 5;
    static final int ACTION_POINTER_UP = 6;

    enum Action {
        IGNORE,
        INJECT,
        SYNTHESIZE_CANCEL_ONLY,
        SYNTHESIZE_CANCEL_THEN_INJECT
    }

    interface EventReader {
        int pointerCount();
        int actionIndex();
        long downTime();
        int source();
        int metaState();
        int buttonState();
        int pointerId(int index);
        float x(int index);
        float y(int index);
        int toolType(int index);
    }

    interface PointerIdReader {
        int pointerId(int index);
    }

    interface CancelInjector {
        boolean injectCancel(CancelSpec spec) throws Exception;
    }

    static final class CancelSpec {
        final long downTime;
        final int source;
        final int metaState;
        final int buttonState;
        final int count;
        final int[] pointerIds;
        final float[] xs;
        final float[] ys;
        final int[] toolTypes;

        CancelSpec(long downTime, int source, int metaState, int buttonState,
                int count, int[] pointerIds, float[] xs, float[] ys, int[] toolTypes) {
            this.downTime = downTime;
            this.source = source;
            this.metaState = metaState;
            this.buttonState = buttonState;
            this.count = count;
            this.pointerIds = pointerIds;
            this.xs = xs;
            this.ys = ys;
            this.toolTypes = toolTypes;
        }
    }

    private static final class DisplayState {
        final int[] pointerIds = new int[MAX_POINTERS];
        final float[] xs = new float[MAX_POINTERS];
        final float[] ys = new float[MAX_POINTERS];
        final int[] toolTypes = new int[MAX_POINTERS];
        final int displayId;
        DisplayState(int displayId) { this.displayId = displayId; }

        int count;
        boolean stylus;
        long downTime;
        long lastStylusEventTime;
        int source;
        int metaState;
        int buttonState;
    }

    private final Map<Integer, DisplayState> displays = new HashMap<>();

    // All calls are serialized by LiveWindowEngine. Avoid boxing the display key on every MOVE.
    private DisplayState recent;

    private DisplayState lookup(int displayId) {
        if (recent == null || recent.displayId != displayId) recent = displays.get(displayId);
        return recent;
    }

    static boolean isTrackedTransition(int actionMasked) {
        return actionMasked == ACTION_DOWN
                || actionMasked == ACTION_POINTER_DOWN
                || actionMasked == ACTION_POINTER_UP
                || actionMasked == ACTION_UP
                || actionMasked == ACTION_CANCEL;
    }

    static boolean isTerminalAction(int actionMasked) {
        return actionMasked == ACTION_UP || actionMasked == ACTION_CANCEL;
    }

    /**
     * MotionEvent.getDownTime() floors a native timestamp to milliseconds. When the pointer
     * set must be rebuilt, the next whole millisecond is the first value guaranteed not to
     * precede the accepted DOWN. Only use this for a terminal CANCEL, never a live stream.
     */
    static long rebuiltCancelDownTime(long downTimeMs) {
        return downTimeMs + 1L;
    }

    /**
     * Returns the pointer indices from a saved MotionEvent snapshot that are still touching and
     * therefore valid to include in a synthesized ACTION_CANCEL.
     */
    static int[] cancelIndicesForSnapshot(int actionMasked, int pointerCount, int actionIndex) {
        if (pointerCount <= 0 || actionMasked == ACTION_UP || actionMasked == ACTION_CANCEL) {
            return new int[0];
        }
        if (actionMasked == ACTION_POINTER_UP) {
            int skip = (actionIndex >= 0 && actionIndex < pointerCount) ? actionIndex : -1;
            int remaining = skip >= 0 ? pointerCount - 1 : pointerCount;
            if (remaining <= 0) return new int[0];
            int[] indices = new int[remaining];
            int out = 0;
            for (int i = 0; i < pointerCount; i++) {
                if (i != skip) indices[out++] = i;
            }
            return indices;
        }
        int[] indices = new int[pointerCount];
        for (int i = 0; i < pointerCount; i++) {
            indices[i] = i;
        }
        return indices;
    }

    boolean hasActivePointers(int displayId) {
        DisplayState state = lookup(displayId);
        return state != null && state.count > 0;
    }

    boolean ownsSingleTouch(int displayId, long downTime) {
        DisplayState state = lookup(displayId);
        return state != null && state.count == 1 && state.downTime == downTime
                && state.pointerIds[0] == 0 && state.toolTypes[0] == StylusInputPolicy.TOOL_TYPE_FINGER;
    }

    boolean hasActiveStylus(int displayId) {
        DisplayState state = lookup(displayId);
        return state != null && state.stylus;
    }

    boolean ignoresTouch(int displayId, boolean incomingStylus, int action, long eventTime) {
        if (incomingStylus) return false;
        DisplayState state = lookup(displayId);
        return state != null && StylusInputPolicy.decideStream(state.count > 0, state.stylus,
                state.lastStylusEventTime, false, action, eventTime) == StylusInputPolicy.StreamDecision.IGNORE;
    }

    long lastStylusEventTime(int displayId) {
        DisplayState state = lookup(displayId);
        return state != null ? state.lastStylusEventTime : 0L;
    }

    void noteStylusActivity(int displayId, long eventTimeMs) {
        DisplayState state = lookup(displayId);
        if (state != null && state.stylus) {
            state.lastStylusEventTime = eventTimeMs;
        }
    }

    boolean needsCancelBefore(int displayId, int actionMasked) {
        return actionMasked == ACTION_DOWN && hasActivePointers(displayId);
    }

    /**
     * Decides how an incoming touch event should be handled without allocating on the hot path.
     */
    Action decide(int displayId, int actionMasked, boolean activePresentable,
            int pointerCount, PointerIdReader ids) {
        if (!activePresentable) {
            return (isTerminalAction(actionMasked) && hasActivePointers(displayId))
                    ? Action.SYNTHESIZE_CANCEL_ONLY
                    : Action.IGNORE;
        }
        if (actionMasked == ACTION_MOVE) {
            return Action.INJECT;
        }
        if (actionMasked == ACTION_CANCEL) {
            if (!hasActivePointers(displayId)) return Action.IGNORE;
            return matchesActivePointers(displayId, pointerCount, ids)
                    ? Action.INJECT
                    : Action.SYNTHESIZE_CANCEL_ONLY;
        }
        if (needsCancelBefore(displayId, actionMasked)) {
            return Action.SYNTHESIZE_CANCEL_THEN_INJECT;
        }
        return Action.INJECT;
    }

    boolean matchesActivePointers(int displayId, int pointerCount, PointerIdReader ids) {
        DisplayState state = lookup(displayId);
        if (state == null || state.count <= 0 || state.count != pointerCount || ids == null) {
            return false;
        }
        int matchedMask = 0;
        for (int i = 0; i < pointerCount; i++) {
            int id = ids.pointerId(i);
            int found = indexOf(state, id);
            if (found < 0) return false;
            int bit = 1 << found;
            if ((matchedMask & bit) != 0) return false;
            matchedMask |= bit;
        }
        return true;
    }

    CancelSpec snapshotCancel(int displayId) {
        DisplayState state = lookup(displayId);
        if (state == null || state.count <= 0) return null;
        int n = state.count;
        int[] ids = new int[n];
        float[] xs = new float[n];
        float[] ys = new float[n];
        int[] tools = new int[n];
        System.arraycopy(state.pointerIds, 0, ids, 0, n);
        System.arraycopy(state.xs, 0, xs, 0, n);
        System.arraycopy(state.ys, 0, ys, 0, n);
        System.arraycopy(state.toolTypes, 0, tools, 0, n);
        return new CancelSpec(state.downTime, state.source, state.metaState, state.buttonState,
                n, ids, xs, ys, tools);
    }

    /**
     * Synthesizes and injects an ACTION_CANCEL for active pointers on {@code displayId}.
     * Only clears tracked state when the injector confirms acceptance; rejected or failed
     * injections retain state so subsequent events can retry recovery.
     */
    boolean cancelActive(int displayId, CancelInjector injector) throws Exception {
        CancelSpec spec = snapshotCancel(displayId);
        if (spec == null) return true;
        boolean accepted = injector.injectCancel(spec);
        if (accepted) {
            clear(displayId);
        }
        return accepted;
    }

    void recordInjected(int displayId, int actionMasked, EventReader event) {
        if (!isTrackedTransition(actionMasked)) return;
        if (isTerminalAction(actionMasked)) {
            clear(displayId);
            return;
        }
        if (event == null) return;
        int pointerCount = Math.min(event.pointerCount(), MAX_POINTERS);
        if (pointerCount <= 0) return;

        DisplayState state = lookup(displayId);
        if (state == null) {
            state = new DisplayState(displayId);
            recent = state;
            displays.put(displayId, state);
        }

        if (actionMasked == ACTION_DOWN || state.count == 0) {
            state.downTime = event.downTime();
            state.lastStylusEventTime = 0L;
        }
        state.source = event.source();
        state.metaState = event.metaState();
        state.buttonState = event.buttonState();
        int skip = actionMasked == ACTION_POINTER_UP ? event.actionIndex() : -1;
        if (actionMasked == ACTION_DOWN) pointerCount = 1;
        int out = 0;
        state.stylus = false;
        for (int i = 0; i < pointerCount; i++) {
            if (i == skip) continue;
            state.pointerIds[out] = event.pointerId(i);
            state.xs[out] = event.x(i);
            state.ys[out] = event.y(i);
            state.toolTypes[out] = event.toolType(i);
            state.stylus |= StylusInputPolicy.isStylusPointer(state.toolTypes[out], state.source);
            out++;
        }
        state.count = out;
        if (!state.stylus) state.lastStylusEventTime = 0L;
        else if (state.lastStylusEventTime == 0L) state.lastStylusEventTime = state.downTime;
    }

    void clear(int displayId) {
        DisplayState state = lookup(displayId);
        if (state != null) {
            state.count = 0;
            state.stylus = false;
            state.lastStylusEventTime = 0L;
        }
    }

    void forget(int displayId) {
        if (recent != null && recent.displayId == displayId) recent = null;
        displays.remove(displayId);
    }

    void clearAll() {
        recent = null;
        displays.clear();
    }

    private static int indexOf(DisplayState state, int pointerId) {
        for (int i = 0; i < state.count; i++) {
            if (state.pointerIds[i] == pointerId) return i;
        }
        return -1;
    }
}
