package cn.paperfly.workbench;

/**
 * Pure-Java policy deciding when a window's live surface is visually distorted by an active
 * resize drag or awaiting a new-size canvas commit, so the host can cover the stretched surface
 * with an unstretched frosted veil and centered app icon across all workspace modes.
 */
final class ResizeVeilPolicy {
    /** Minimum aspect-ratio skew (|scaleX/scaleY - 1|) during active drag before showing veil. */
    static final float DRAG_DISTORTION_THRESHOLD = 0.02f;
    /** Minimum dimension mismatch ratio (|w - canvasW| / canvasW) during active drag. */
    static final float DRAG_SIZE_THRESHOLD = 0.025f;

    private ResizeVeilPolicy() {}

    /**
     * Decide whether the resize veil should cover this window on the current frame.
     *
     * <ul>
     *   <li>Never covers a remaining member during close-refill (keeps live content per AGENTS.md).</li>
     *   <li>Covers a window being actively resized once its displayed size diverges from its canvas.</li>
     *   <li>Holds seamlessly while awaiting the resized canvas frame commit &amp; settle window.</li>
     *   <li>Never triggers on uniform scale-only transforms (e.g., side rail, display-ratio zoom,
     *       freeform move, or unchanged sibling windows).</li>
     * </ul>
     */
    static boolean shouldShowVeil(boolean activelyResizingThisWindow,
                                  boolean awaitingResizeCommit,
                                  boolean closeRefill,
                                  float displayedWidth,
                                  float displayedHeight,
                                  int canvasWidth,
                                  int canvasHeight) {
        if (closeRefill || displayedWidth <= 1f || displayedHeight <= 1f
                || canvasWidth <= 0 || canvasHeight <= 0) {
            return false;
        }
        if (awaitingResizeCommit) return true;
        if (!activelyResizingThisWindow) return false;
        return isDistorted(displayedWidth, displayedHeight, canvasWidth, canvasHeight,
                DRAG_DISTORTION_THRESHOLD, DRAG_SIZE_THRESHOLD);
    }

    static boolean isDistorted(float displayedWidth, float displayedHeight,
                               int canvasWidth, int canvasHeight,
                               float aspectThreshold, float sizeThreshold) {
        if (displayedWidth <= 1f || displayedHeight <= 1f || canvasWidth <= 0 || canvasHeight <= 0) {
            return false;
        }
        float scaleX = displayedWidth / canvasWidth;
        float scaleY = displayedHeight / canvasHeight;
        if (scaleY > 0.0001f && Math.abs(scaleX / scaleY - 1f) >= aspectThreshold) {
            return true;
        }
        return Math.abs(scaleX - 1f) >= sizeThreshold || Math.abs(scaleY - 1f) >= sizeThreshold;
    }
}
