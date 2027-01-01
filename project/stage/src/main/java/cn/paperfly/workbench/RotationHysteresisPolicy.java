package cn.paperfly.workbench;

/**
 * Pure Java hysteresis and debounce policy for Stage screen rotation.
 *
 * Prevents accidental rotations from slight tilts or flat-surface jitter by requiring
 * the device orientation to stay well inside a cardinal angle window for a sustained
 * duration before switching.
 */
final class RotationHysteresisPolicy {
    static final int ORIENTATION_UNKNOWN = -1;
    static final int ROTATION_0 = 0;
    static final int ROTATION_90 = 1;
    static final int ROTATION_180 = 2;
    static final int ROTATION_270 = 3;

    // Phone portrait -> landscape requires >= 70 deg tilt (90 +- 20 deg) and 700 ms hold.
    static final int PHONE_TO_LANDSCAPE_TOLERANCE_DEGREES = 20;
    static final long PHONE_TO_LANDSCAPE_HOLD_MS = 700L;

    // Phone returning from landscape -> portrait is more responsive (0 +- 28 deg, 500 ms hold).
    static final int PHONE_TO_PORTRAIT_TOLERANCE_DEGREES = 28;
    static final long PHONE_TO_PORTRAIT_HOLD_MS = 500L;

    // Tablet uses a wider window (>= 62 deg tilt) and 450 ms hold for responsive large-screen rotation.
    static final int TABLET_TOLERANCE_DEGREES = 28;
    static final long TABLET_HOLD_MS = 450L;

    static final long COOLDOWN_MS = 500L;

    private int currentRotation = -1;
    private int pendingRotation = -1;
    private long pendingSinceMs = -1L;
    private long lastSwitchMs = -1L;

    static boolean isNaturalLandscape(int displayRotation, int width, int height) {
        boolean rotated90or270 = displayRotation == ROTATION_90 || displayRotation == ROTATION_270;
        return rotated90or270 ? height > width : width > height;
    }

    /**
     * Classifies whether the physical display is a compact phone (&lt; 600 dp smallest width).
     * Checks both current density and {@code DENSITY_DEVICE_STABLE} so an 8.8" mini-tablet
     * (e.g. 1904x3040 @ 440 dpi = 692 dp) zoomed to large display size (e.g. 540 dpi = 564 dp)
     * is still recognized as a tablet rather than locking orientation into a letterbox.
     */
    static boolean isCompactPhoneDisplay(int maxWidthPx, int maxHeightPx,
                                         float currentDensity, float stableDensity) {
        int minSidePx = Math.min(Math.max(1, maxWidthPx), Math.max(1, maxHeightPx));
        float curSwDp = minSidePx / Math.max(1f, currentDensity);
        float stableSwDp = stableDensity > 0f ? (minSidePx / Math.max(1f, stableDensity)) : curSwDp;
        return Math.max(curSwDp, stableSwDp) < 600f;
    }

    /**
     * Detects whether a non-multi-window fullscreen Activity has been orientation-letterboxed
     * inside a larger display (either opposite aspect orientation or &gt;10% pillarbox/letterbox).
     * Ignores minor cutout/notch bands (&lt;10% along the same orientation).
     */
    static boolean isOrientationLetterboxed(int currentWidth, int currentHeight,
                                            int maxWidth, int maxHeight) {
        if (currentWidth <= 0 || currentHeight <= 0 || maxWidth <= 0 || maxHeight <= 0) return false;
        if (maxWidth != maxHeight && currentWidth != currentHeight
                && (currentWidth > currentHeight) != (maxWidth > maxHeight)) {
            return true;
        }
        return currentWidth < maxWidth * 0.9f || currentHeight < maxHeight * 0.9f;
    }

    /**
     * Only compact phones (smallest width &lt; 600 dp) without display-level orientation letterboxing
     * should lock Activity requestedOrientation for tilt hysteresis. Large-screen tablets typically
     * enable {@code ignoreOrientationRequest} / OEM compat letterboxing, where requesting a fixed
     * orientation cannot delay display rotation and instead traps the stage in a portrait pillarbox.
     */
    static boolean shouldLockOrientation(boolean autoRotateEnabled, boolean multiWindow,
                                         boolean hasSensor, boolean compactPhone) {
        return shouldLockOrientation(autoRotateEnabled, multiWindow, hasSensor, compactPhone, false);
    }

    static boolean shouldLockOrientation(boolean autoRotateEnabled, boolean multiWindow,
                                         boolean hasSensor, boolean compactPhone,
                                         boolean letterboxDetected) {
        return shouldLockOrientation(autoRotateEnabled, multiWindow, hasSensor, compactPhone,
                letterboxDetected, false);
    }

    /**
     * Hinge foldables must keep {@code SCREEN_ORIENTATION_UNSPECIFIED} on their outer screen when
     * no explicit direction or foreground app override is active, otherwise unfolding to the inner
     * display can trigger OEM/AOSP fixed-orientation letterboxing or size-compat sandboxing.
     */
    static boolean shouldLockOrientation(boolean autoRotateEnabled, boolean multiWindow,
                                         boolean hasSensor, boolean compactPhone,
                                         boolean letterboxDetected, boolean foldableDevice) {
        return compactPhone && !letterboxDetected && !foldableDevice
                && autoRotateEnabled && !multiWindow && hasSensor;
    }

    /**
     * Pure-Java transition guard shared with {@link StageRotationController} so mid-rotation
     * callbacks (where {@code display.getRotation()} and {@code WindowMetrics} update in different
     * ticks) cannot corrupt {@code naturalLandscape}, falsely latch {@code letterboxDetected}, or
     * revert an in-flight orientation switch.
     */
    static final class SyncGuard {
        static final long IN_FLIGHT_SWITCH_TIMEOUT_MS = 600L;

        boolean naturalLandscape;
        boolean compactPhone;
        boolean letterboxDetected;
        int lastDisplayMinPx;
        int lastDisplayMaxPx;
        int inFlightTargetRotation = -1;
        long inFlightUntilUptimeMs = -1L;

        void markInFlight(int targetRotation, long nowUptimeMs) {
            inFlightTargetRotation = targetRotation;
            inFlightUntilUptimeMs = nowUptimeMs + IN_FLIGHT_SWITCH_TIMEOUT_MS;
        }

        void clearInFlight() {
            inFlightTargetRotation = -1;
            inFlightUntilUptimeMs = -1L;
        }

        /**
         * Updates display classification and returns the effective surface rotation to lock,
         * or {@code -1} when orientation locking should be disabled/released.
         */
        int sync(int surfaceRotation, long nowUptimeMs,
                 int maxWidth, int maxHeight, int curWidth, int curHeight,
                 float currentDensity, float stableDensity,
                 boolean autoRotateEnabled, boolean multiWindow,
                 boolean hasSensor, boolean lockedByController) {
            return sync(surfaceRotation, nowUptimeMs, maxWidth, maxHeight, curWidth, curHeight,
                    currentDensity, stableDensity, autoRotateEnabled, multiWindow, hasSensor,
                    lockedByController, false, false);
        }

        int sync(int surfaceRotation, long nowUptimeMs,
                 int maxWidth, int maxHeight, int curWidth, int curHeight,
                 float currentDensity, float stableDensity,
                 boolean autoRotateEnabled, boolean multiWindow,
                 boolean hasSensor, boolean lockedByController,
                 boolean appOverrideActive) {
            return sync(surfaceRotation, nowUptimeMs, maxWidth, maxHeight, curWidth, curHeight,
                    currentDensity, stableDensity, autoRotateEnabled, multiWindow, hasSensor,
                    lockedByController, appOverrideActive, false);
        }

        int sync(int surfaceRotation, long nowUptimeMs,
                 int maxWidth, int maxHeight, int curWidth, int curHeight,
                 float currentDensity, float stableDensity,
                 boolean autoRotateEnabled, boolean multiWindow,
                 boolean hasSensor, boolean lockedByController,
                 boolean appOverrideActive, boolean foldableDevice) {
            return sync(surfaceRotation, nowUptimeMs, maxWidth, maxHeight, curWidth, curHeight,
                    currentDensity, stableDensity, autoRotateEnabled, multiWindow, hasSensor,
                    lockedByController, appOverrideActive, foldableDevice, false);
        }

        int sync(int surfaceRotation, long nowUptimeMs,
                 int maxWidth, int maxHeight, int curWidth, int curHeight,
                 float currentDensity, float stableDensity,
                 boolean autoRotateEnabled, boolean multiWindow,
                 boolean hasSensor, boolean lockedByController,
                 boolean appOverrideActive, boolean foldableDevice, boolean manualLock) {
            int width = Math.max(1, maxWidth);
            int height = Math.max(1, maxHeight);
            int minPx = Math.min(width, height);
            int maxPx = Math.max(width, height);
            boolean displayChanged = minPx != lastDisplayMinPx || maxPx != lastDisplayMaxPx;
            if (displayChanged) {
                lastDisplayMinPx = minPx;
                lastDisplayMaxPx = maxPx;
                letterboxDetected = false;
                clearInFlight();
            }

            boolean inFlight = false;
            if (inFlightTargetRotation >= 0) {
                boolean timedOut = nowUptimeMs >= inFlightUntilUptimeMs;
                boolean rotationLanded = surfaceRotation == inFlightTargetRotation;
                // DisplayListener can report the new rotation and display bounds before the
                // Activity window finishes relayouting. Keep the transition guard alive until
                // curBounds catches up or the in-flight timeout expires.
                boolean windowLagging = !multiWindow
                        && isOrientationLetterboxed(curWidth, curHeight, width, height);
                if (timedOut || (rotationLanded && !windowLagging)) {
                    clearInFlight();
                } else {
                    inFlight = true;
                }
            }

            compactPhone = isCompactPhoneDisplay(width, height, currentDensity, stableDensity);
            if (!inFlight) {
                naturalLandscape = isNaturalLandscape(surfaceRotation, width, height);
                if (lockedByController && !multiWindow
                        && isOrientationLetterboxed(curWidth, curHeight, width, height)) {
                    letterboxDetected = true;
                }
            }

            if (manualLock || appOverrideActive) {
                if ((!manualLock && !compactPhone) || multiWindow || letterboxDetected) {
                    clearInFlight();
                    return -1;
                }
                return inFlight ? inFlightTargetRotation : surfaceRotation;
            }
            if (!shouldLockOrientation(autoRotateEnabled, multiWindow, hasSensor,
                    compactPhone, letterboxDetected, foldableDevice)) {
                clearInFlight();
                return -1;
            }
            return inFlight ? inFlightTargetRotation : surfaceRotation;
        }
    }

    static int toleranceDegrees(boolean compactPhone, int targetRotation) {
        if (!compactPhone) return TABLET_TOLERANCE_DEGREES;
        return targetRotation == ROTATION_0
                ? PHONE_TO_PORTRAIT_TOLERANCE_DEGREES
                : PHONE_TO_LANDSCAPE_TOLERANCE_DEGREES;
    }

    static long holdDurationMs(boolean compactPhone, int targetRotation) {
        if (!compactPhone) return TABLET_HOLD_MS;
        return targetRotation == ROTATION_0
                ? PHONE_TO_PORTRAIT_HOLD_MS
                : PHONE_TO_LANDSCAPE_HOLD_MS;
    }

    /**
     * Maps Android OrientationEventListener degrees [0, 359] to a target Surface.ROTATION_* value
     * if within the cardinal angle window, otherwise returns -1 (dead zone / flat).
     *
     * Note on Android sensor convention:
     * - 0 deg   -> device upright          -> Surface.ROTATION_0
     * - 90 deg  -> clockwise 90 deg        -> Surface.ROTATION_270
     * - 180 deg -> upside down             -> Surface.ROTATION_180
     * - 270 deg -> counter-clockwise 90deg -> Surface.ROTATION_90
     */
    static int sensorToSurfaceRotation(int orientationDegrees, boolean compactPhone) {
        if (orientationDegrees == ORIENTATION_UNKNOWN || orientationDegrees < 0) return -1;
        int deg = ((orientationDegrees % 360) + 360) % 360;
        if (angularDistance(deg, 0) <= toleranceDegrees(compactPhone, ROTATION_0)) return ROTATION_0;
        if (angularDistance(deg, 270) <= toleranceDegrees(compactPhone, ROTATION_90)) return ROTATION_90;
        if (angularDistance(deg, 90) <= toleranceDegrees(compactPhone, ROTATION_270)) return ROTATION_270;
        if (!compactPhone && angularDistance(deg, 180) <= toleranceDegrees(compactPhone, ROTATION_180)) {
            return ROTATION_180;
        }
        return -1;
    }

    static int angularDistance(int a, int b) {
        int diff = Math.abs(a - b) % 360;
        return diff > 180 ? 360 - diff : diff;
    }

    void syncCurrentRotation(int surfaceRotation) {
        if (surfaceRotation < ROTATION_0 || surfaceRotation > ROTATION_270) return;
        currentRotation = surfaceRotation;
        clearPending();
    }

    void reset() {
        clearPending();
    }

    int currentRotation() {
        return currentRotation;
    }

    int pendingRotation() {
        return pendingRotation;
    }

    /**
     * Evaluates a sensor orientation sample.
     *
     * @return the new {@code ROTATION_*} to switch to, or {@code -1} if no rotation should occur.
     */
    int onSensorOrientation(int orientationDegrees, long uptimeMs,
                            boolean autoRotateEnabled, boolean compactPhone) {
        if (!autoRotateEnabled || currentRotation < 0) {
            clearPending();
            return -1;
        }
        if (lastSwitchMs >= 0 && uptimeMs - lastSwitchMs < COOLDOWN_MS) {
            clearPending();
            return -1;
        }
        int target = sensorToSurfaceRotation(orientationDegrees, compactPhone);
        if (target < 0 || target == currentRotation) {
            clearPending();
            return -1;
        }
        if (target != pendingRotation) {
            pendingRotation = target;
            pendingSinceMs = uptimeMs;
            return -1;
        }
        if (pendingSinceMs >= 0 && uptimeMs - pendingSinceMs >= holdDurationMs(compactPhone, target)) {
            currentRotation = target;
            clearPending();
            lastSwitchMs = uptimeMs;
            return target;
        }
        return -1;
    }

    private void clearPending() {
        pendingRotation = -1;
        pendingSinceMs = -1L;
    }
}
