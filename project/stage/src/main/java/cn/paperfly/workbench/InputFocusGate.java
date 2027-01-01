package cn.paperfly.workbench;

/** Suppresses redundant cross-process focus IPCs during rapid touch streams on an already focused display. */
final class InputFocusGate {
    // A slow or unrelated focus loss must not be taken as acknowledgement of our request.
    private static final long HANDOFF_TIMEOUT_MS = 500L;
    private int focusedDisplay = -1;
    private long revision;
    private boolean confirmed;

    long revision() { return revision; }

    void confirm(long ticket, int display, boolean focused) {
        if (revision == ticket && display > 0 && focusedDisplay == display) confirmed = focused;
    }

    boolean canKeepFocus(int display, boolean throughPhoneProxy, boolean hostFocused) {
        return confirmed && throughPhoneProxy && !hostFocused && display > 0 && focusedDisplay == display;
    }

    private long handoffStartedAt = -1;

    // The phone pad only points at the remote editor. Let a real phone editor or
    // modal receive its own DOWN directly so Android can give it window focus.
    static boolean proxyTouch(boolean interactive, boolean external, boolean phoneKeyboard,
                              boolean padVisible, boolean editingOnHost) {
        return interactive && (!external || (phoneKeyboard && padVisible && !editingOnHost));
    }

    boolean shouldRequestFocusOnTouch(int displayId) {
        return displayId <= 0 || focusedDisplay != displayId;
    }

    void recordFocusRequested(int displayId) {
        revision++;
        confirmed = false;
        focusedDisplay = displayId >= 0 ? displayId : -1;
        handoffStartedAt = -1;
    }

    void requestFromHost(int displayId, long nowMs) {
        recordFocusRequested(displayId);
        if (focusedDisplay > 0) handoffStartedAt = nowMs;
    }

    void hostFocusChanged(boolean hasFocus, long nowMs) {
        // Only the first expected blur can preserve a virtual focus request. The service
        // processes that request before DOWN and retries there if the display was not focused.
        if (!hasFocus && handoffStartedAt >= 0 && nowMs >= handoffStartedAt
                && nowMs - handoffStartedAt <= HANDOFF_TIMEOUT_MS) {
            handoffStartedAt = -1;
            return;
        }
        invalidate();
    }

    void invalidate() {
        recordFocusRequested(-1);
    }

    int currentDisplay() {
        return focusedDisplay;
    }
}
