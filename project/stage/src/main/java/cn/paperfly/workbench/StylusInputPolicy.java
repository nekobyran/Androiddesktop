package cn.paperfly.workbench;

/**
 * Pure-Java policy for stylus/palm stream arbitration, gesture exemption, queue coalescing,
 * and content-crop coordinate inversion.
 */
final class StylusInputPolicy {
    static final int TOOL_TYPE_UNKNOWN = 0;
    static final int TOOL_TYPE_FINGER = 1;
    static final int TOOL_TYPE_STYLUS = 2;
    static final int TOOL_TYPE_MOUSE = 3;
    static final int TOOL_TYPE_ERASER = 4;
    static final int TOOL_TYPE_PALM = 5;

    static final int ACTION_DOWN = 0;
    static final int ACTION_UP = 1;
    static final int ACTION_MOVE = 2;
    static final int ACTION_CANCEL = 3;
    static final int ACTION_POINTER_DOWN = 5;
    static final int ACTION_POINTER_UP = 6;
    static final int ACTION_HOVER_MOVE = 7;

    /**
     * Fallback timeout so a dropped stylus UP/CANCEL can never permanently lock out subsequent
     * finger touches on the same window.
     */
    static final long STYLUS_STALE_TIMEOUT_MS = 2000L;

    enum StreamDecision {
        FORWARD,
        IGNORE
    }

    private StylusInputPolicy() {}

    static boolean isStylusTool(int toolType) {
        return toolType == TOOL_TYPE_STYLUS || toolType == TOOL_TYPE_ERASER;
    }

    static boolean isStylusOrPalmTool(int toolType) {
        return isStylusTool(toolType) || toolType == TOOL_TYPE_PALM;
    }

    static boolean isStylusSource(int source) {
        return (source & InputPolicy.SOURCE_CLASS_POINTER) != 0
                && (source & (InputPolicy.SOURCE_STYLUS & ~InputPolicy.SOURCE_CLASS_POINTER)) != 0;
    }

    /**
     * Classifies a single pointer as stylus using explicit tool type first. Combined digitizers
     * (e.g. SOURCE_TOUCHSCREEN | SOURCE_STYLUS) report stylus capability on finger/palm events too,
     * so source bits are only used as fallback when tool type is TOOL_TYPE_UNKNOWN.
     */
    static boolean isStylusPointer(int toolType, int source) {
        if (isStylusTool(toolType)) return true;
        if (toolType != TOOL_TYPE_UNKNOWN) return false;
        return isStylusSource(source);
    }

    static boolean isStylusOrPalmPointer(int toolType, int source) {
        if (isStylusOrPalmTool(toolType)) return true;
        if (toolType != TOOL_TYPE_UNKNOWN) return false;
        return isStylusSource(source);
    }

    private static boolean fresh(long lastTime, long now) {
        return now - lastTime < STYLUS_STALE_TIMEOUT_MS;
    }

    /**
     * The Activity must reject a second physical DOWN before ViewGroup clears its touch targets.
     * A mixed POINTER_DOWN/UP inside the original gesture still belongs to the same stream.
     * Ownership starts only once an app actually accepts a pen, never on hover or a toolbar tap.
     */
    static final class DispatchGuard {
        private int window = -1;
        private int device;
        private long downTime;
        private long lastTime;
        private int rejectedDevice;
        private long rejectedDownTime = -1L;

        void pen(int windowId, int deviceId, long start, long time) {
            window = windowId;
            device = deviceId;
            downTime = start;
            lastTime = time;
        }

        void finish(int windowId) {
            if (window == windowId) window = -1;
        }

        boolean active(long time) {
            return window >= 0 && fresh(lastTime, time);
        }

        boolean ownedByOther(int windowId, long time) {
            return window != windowId && active(time);
        }

        boolean filtering() {
            return window >= 0 || rejectedDownTime >= 0;
        }

        boolean consume(int action, int deviceId, long start, long time, boolean penDown) {
            if (action == ACTION_DOWN) {
                if (!penDown && active(time)) {
                    rejectedDevice = deviceId;
                    rejectedDownTime = start;
                    return true;
                }
                // The View hierarchy will cancel any old target as this DOWN enters.
                window = -1;
                if (deviceId == rejectedDevice) rejectedDownTime = -1L;
                return false;
            }
            // A palm can lift after the pen. Do not let its tail terminate the next gesture.
            if (deviceId == rejectedDevice && start == rejectedDownTime) {
                if (action == ACTION_CANCEL || action == ACTION_UP) rejectedDownTime = -1L;
                return true;
            }
            return window >= 0 && (deviceId != device || start != downTime);
        }
    }

    /** Remember suppression through invoke even when the pen lifts during predictive back. */
    static final class BackGuard {
        private boolean suppressed;
        boolean start(boolean penActive) {
            suppressed = penActive;
            return suppressed;
        }
        boolean invoke(boolean penActive) {
            boolean skip = suppressed || penActive;
            suppressed = false;
            return skip;
        }
        void cancel() { suppressed = false; }
    }

    /**
     * Arbitrates concurrent physical digitizer streams (e.g. NVTCapacitivePen + NVTCapacitiveTouchScreen)
     * before they merge into a single injected DeviceId(-1) stream on a VirtualDisplay.
     *
     * <p>While a stylus stroke is active, independent non-stylus events (typically palm touches and
     * their subsequent palm-rejection ACTION_CANCEL) are ignored so they neither cancel the ongoing
     * stroke nor clear touching state.
     */
    static StreamDecision decideStream(boolean windowTouching, boolean activeStylus,
            long lastStylusEventTimeMs, boolean incomingStylus, int actionMasked, long eventTimeMs) {
        if (!windowTouching || !activeStylus) {
            return StreamDecision.FORWARD;
        }
        if (incomingStylus) {
            return StreamDecision.FORWARD;
        }
        if (actionMasked == ACTION_DOWN && !fresh(lastStylusEventTimeMs, eventTimeMs)) {
            return StreamDecision.FORWARD;
        }
        return StreamDecision.IGNORE;
    }

    /** Edge back / edge reveal gestures must not hijack strokes started with a stylus or while another stylus stroke is active. */
    static boolean shouldBypassEdgeGesture(int toolType, int source, boolean anyWindowStylusActive) {
        return anyWindowStylusActive || isStylusPointer(toolType, source);
    }

    /** Four/five-finger workspace gestures must never intercept stylus or palm-assisted streams. */
    static boolean shouldBypassMultitouchGesture(boolean eventHasStylusOrPalm,
            boolean anyWindowStylusTouching) {
        return eventHasStylusOrPalm || anyWindowStylusTouching;
    }

    static float clampToCanvas(float coord, int canvasSize) {
        if (canvasSize <= 0) return Math.max(0f, coord);
        float max = Math.max(0f, canvasSize - 1f);
        if (coord < 0f) return 0f;
        if (coord > max) return max;
        return coord;
    }
}
