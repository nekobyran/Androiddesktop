package cn.paperfly.workbench;

/** Keeps input ownership with the selected card instead of an older virtual display. */
final class LiveFocusPolicy {
    private LiveFocusPolicy() {}

    static int withSharedFocus(int flags,int independentFocusFlag){
        return flags & ~independentFocusFlag;
    }

    static boolean restoreTaskFocusability(String manufacturer,String device,int sdk){
        return sdk==37&&"xiaomi".equalsIgnoreCase(manufacturer)&&"dali".equalsIgnoreCase(device);
    }

    // An interrupted handoff can leave a reused root unable to resume. This only
    // permits focus again on a missed first frame. It never selects an input target.
    static boolean repairMissedFrameFocusability(int sdk, boolean reused, boolean focused,
                                                boolean hasToken, boolean hasActivity) {
        return sdk >= 36 && reused && !focused && hasToken && hasActivity;
    }

    /**
     * Only invalidate a cached focused display from an async layout probe when that display
     * was already focused at probe start and neither the window identity nor the focus
     * generation changed before the probe returned.
     */
    static boolean shouldInvalidateStaleFocus(
            boolean focusedAtProbeStart,
            int probeFocusGeneration,
            int currentFocusGeneration,
            int currentFocusedDisplay,
            int probedDisplayId,
            boolean sameWindow) {
        return focusedAtProbeStart
                && sameWindow
                && probedDisplayId > 0
                && currentFocusedDisplay == probedDisplayId
                && currentFocusGeneration == probeFocusGeneration;
    }

    /**
     * InputDispatcher focus can precede the app's asynchronous HIDE_UNSPECIFIED_WINDOW
     * when focus enters a local-IME or extended-stage virtual display (from another display, the
     * host menu/dialog on display 0, or a reset state after resize/reclaim).
     * Keep DOWN immediate. Give that hide a bounded window to clear before the editor
     * requests SHOW on UP. Only the single input worker touches this one-shot state.
     */
    static final class ImeHandoff {
        static final long SETTLE_MS = 48L;
        static final int TOOL_FINGER = 1;
        static final int TOOL_STYLUS = 2;
        static final int TOOL_MOUSE = 3;
        static final int BUTTON_PRIMARY = 1;
        static final int BUTTON_PRESS = 11, BUTTON_RELEASE = 12; // MotionEvent
        private int mouseDevice;
        private boolean primaryMouse;

        private int display = -1;
        private long deadline, downTime;
        private float x, y, slop;

        static boolean isSupportedPointer(int pointerCount, int toolType, int buttonState) {
            if (pointerCount != 1) return false;
            if (toolType == TOOL_FINGER || toolType == TOOL_STYLUS) return true;
            return toolType == TOOL_MOUSE && (buttonState == 0 || buttonState == BUTTON_PRIMARY);
        }

        void start(int previous, int target, int localDensityDpi, long now) {
            start(previous, target, localDensityDpi, now, false);
        }

        void start(int previous, int target, int localDensityDpi, long now, boolean externalStage) {
            // Touching a Presentation can take *window* focus without changing the focused
            // root task. The app may be the same but its InputConnection still needs to bind.
            if ((!externalStage && previous == target) || target <= 0 || localDensityDpi <= 0) {
                clear();
                return;
            }
            slop = 8f * localDensityDpi / 160f;
            display = target;
            deadline = now + SETTLE_MS;
            primaryMouse = false;
            downTime = -1;
        }

        boolean pending() { return display > 0; }
        void clear() { display = -1; primaryMouse = false; }

        void recordImplicitDown(int target, long down, float px, float py, long now) {
            if (!pending() || target != display || now >= deadline) {
                clear();
                return;
            }
            if (downTime < 0) {
                downTime = down;
                x = px;
                y = py;
            }
        }

        void rememberMouse(int tool, int device) {
            primaryMouse = tool == TOOL_MOUSE;
            mouseDevice = device;
        }

        // Android sends DOWN, BUTTON_PRESS, BUTTON_RELEASE, UP. Button transitions
        // belong to the press but are never delayed or replayed. Only UP may yield.
        long pointerDelayMs(int target, int action, long down, float px, float py, long now,
                            int tool, int device, int actionButton) {
            if (action == LiveTouchTracker.ACTION_DOWN) rememberMouse(tool, device);
            if (action == BUTTON_PRESS || action == BUTTON_RELEASE) {
                if (!primaryMouse || tool != TOOL_MOUSE || device != mouseDevice
                        || actionButton != BUTTON_PRIMARY || !sameTap(target, down, px, py, now)) {
                    clear();
                }
                return 0;
            }
            if (primaryMouse && (tool != TOOL_MOUSE || device != mouseDevice)) clear();
            return delayMs(target, action, down, px, py, now);
        }

        private boolean sameTap(int target, long down, float px, float py, long now) {
            float dx = px - x, dy = py - y;
            return pending() && display == target && now < deadline && downTime >= 0
                    && downTime == down && dx * dx + dy * dy <= slop * slop;
        }

        long delayMs(int target, int action, long down, float px, float py, long now) {
            if (!pending() || target != display || now >= deadline) {
                clear();
                return 0;
            }
            if (action == LiveTouchTracker.ACTION_DOWN && downTime < 0) {
                downTime = down;
                x = px;
                y = py;
                return 0;
            }
            // Allow minor radial pointer jitter, never defer a drag or a different gesture.
            boolean tap = sameTap(target, down, px, py, now);
            if (tap && action == LiveTouchTracker.ACTION_MOVE) return 0;
            clear();
            return tap && action == LiveTouchTracker.ACTION_UP ? deadline - now : 0;
        }
    }
}
