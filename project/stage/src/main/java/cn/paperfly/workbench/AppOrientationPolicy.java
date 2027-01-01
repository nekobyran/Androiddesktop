package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WindowPreferences.ScreenOrientation;

/**
 * Pure-Java classification and host rotation override policy for a foreground virtual-display
 * Activity's requested orientation (e.g., video fullscreen requesting landscape on a compact phone).
 */
final class AppOrientationPolicy {
    // Mirror ActivityInfo.SCREEN_ORIENTATION_* constants to keep this policy free of android.* imports.
    static final int SCREEN_ORIENTATION_UNSPECIFIED = -1;
    static final int SCREEN_ORIENTATION_LANDSCAPE = 0;
    static final int SCREEN_ORIENTATION_PORTRAIT = 1;
    static final int SCREEN_ORIENTATION_SENSOR_LANDSCAPE = 6;
    static final int SCREEN_ORIENTATION_SENSOR_PORTRAIT = 7;
    static final int SCREEN_ORIENTATION_REVERSE_LANDSCAPE = 8;
    static final int SCREEN_ORIENTATION_REVERSE_PORTRAIT = 9;
    static final int SCREEN_ORIENTATION_USER_LANDSCAPE = 11;
    static final int SCREEN_ORIENTATION_USER_PORTRAIT = 12;
    static final int SCREEN_ORIENTATION_LOCKED = 14;

    enum Request {
        NONE,
        LANDSCAPE,
        REVERSE_LANDSCAPE,
        SENSOR_LANDSCAPE,
        PORTRAIT,
        MINI_PROGRAM_PORTRAIT,
        LOCKED
    }

    enum Direction {
        AUTO("自动", "跟随系统旋转设置和主窗应用的方向请求"),
        PORTRAIT("竖屏", "工作台保持竖向，横屏应用可能出现留边"),
        LANDSCAPE("横屏", "工作台保持横向，竖屏应用可能出现留边");

        final String label, detail;
        Direction(String label, String detail) {
            this.label = label;
            this.detail = detail;
        }

        int target(boolean naturalLandscape, int currentRotation) {
            if (this == AUTO) return -1;
            if (this == PORTRAIT) return portraitSurfaceRotation(naturalLandscape);
            return targetOverrideRotation(naturalLandscape, Request.SENSOR_LANDSCAPE, currentRotation);
        }
    }

    static boolean directionAvailable(boolean compactPhone, boolean multiWindow, boolean letterboxed) {
        return compactPhone && !multiWindow && !letterboxed;
    }

    private AppOrientationPolicy() {}

    // Same-package top Activity, flattened with ComponentName.flattenToShortString().
    // WeChat's launcher also requests portrait. Only AppBrandUI and its numbered slots
    // need to keep the host upright on a compact screen.
    private static final String APP_BRAND_UI = "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI";

    static boolean isMiniProgram(String windowPackage, String component) {
        if (!"com.tencent.mm".equals(windowPackage) || component == null
                || !component.startsWith(APP_BRAND_UI)) return false;
        for (int i = APP_BRAND_UI.length(); i < component.length(); i++) {
            char c = component.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    static Request classify(int screenOrientation) {
        switch (screenOrientation) {
            case SCREEN_ORIENTATION_LANDSCAPE:
                return Request.LANDSCAPE;
            case SCREEN_ORIENTATION_REVERSE_LANDSCAPE:
                return Request.REVERSE_LANDSCAPE;
            case SCREEN_ORIENTATION_SENSOR_LANDSCAPE:
            case SCREEN_ORIENTATION_USER_LANDSCAPE:
                return Request.SENSOR_LANDSCAPE;
            case SCREEN_ORIENTATION_PORTRAIT:
            case SCREEN_ORIENTATION_SENSOR_PORTRAIT:
            case SCREEN_ORIENTATION_REVERSE_PORTRAIT:
            case SCREEN_ORIENTATION_USER_PORTRAIT:
                return Request.PORTRAIT;
            case SCREEN_ORIENTATION_LOCKED:
                return Request.LOCKED;
            default:
                return Request.NONE;
        }
    }

    // A manual choice takes precedence over app requests and auto-rotate, including on tablets.
    // Keep the current side when already on the chosen axis.
    static int manualRotation(ScreenOrientation choice, boolean naturalLandscape, int currentRotation,
                              boolean multiWindow, boolean letterboxed) {
        if (choice == ScreenOrientation.AUTO || multiWindow || letterboxed) return -1;
        boolean landscape = choice == ScreenOrientation.LANDSCAPE;
        if (isLandscapeSurfaceRotation(naturalLandscape, currentRotation) == landscape) return currentRotation;
        return landscape ? (naturalLandscape ? RotationHysteresisPolicy.ROTATION_0
                : RotationHysteresisPolicy.ROTATION_90) : portraitSurfaceRotation(naturalLandscape);
    }

    static boolean isLandscapeRequest(Request request) {
        return request == Request.LANDSCAPE
                || request == Request.REVERSE_LANDSCAPE
                || request == Request.SENSOR_LANDSCAPE;
    }

    static boolean changesAxis(int from, int to) {
        return from >= 0 && to >= 0 && ((from ^ to) & 1) != 0;
    }

    static boolean isLandscapeSurfaceRotation(boolean naturalLandscape, int surfaceRotation) {
        if (naturalLandscape) {
            return surfaceRotation == RotationHysteresisPolicy.ROTATION_0
                    || surfaceRotation == RotationHysteresisPolicy.ROTATION_180;
        }
        return surfaceRotation == RotationHysteresisPolicy.ROTATION_90
                || surfaceRotation == RotationHysteresisPolicy.ROTATION_270;
    }

    static int portraitSurfaceRotation(boolean naturalLandscape) {
        return naturalLandscape
                ? RotationHysteresisPolicy.ROTATION_270
                : RotationHysteresisPolicy.ROTATION_0;
    }

    /**
     * Resolves an incoming orientation request against the active request state.
     * When the same foreground window requests {@code SCREEN_ORIENTATION_LOCKED} while already in
     * landscape (either from a prior landscape request or physical sensor rotation), lock the
     * current landscape side instead of dropping back to portrait.
     * Switching to a different card that cached {@code LOCKED} never inherits the previous card's landscape.
     */
    static Request resolveRequestTransition(Request previous, boolean sameWindow, Request incoming,
                                            boolean naturalLandscape, int currentSurfaceRotation) {
        if (incoming != Request.LOCKED) {
            return incoming;
        }
        if (sameWindow && (isLandscapeRequest(previous)
                || isLandscapeSurfaceRotation(naturalLandscape, currentSurfaceRotation))) {
            if (naturalLandscape) {
                return currentSurfaceRotation == RotationHysteresisPolicy.ROTATION_180
                        ? Request.REVERSE_LANDSCAPE
                        : Request.LANDSCAPE;
            }
            return currentSurfaceRotation == RotationHysteresisPolicy.ROTATION_270
                    ? Request.REVERSE_LANDSCAPE
                    : Request.LANDSCAPE;
        }
        return Request.NONE;
    }

    /**
     * Compact phones honor video landscape and mini-program portrait requests even
     * when auto-rotate is off.
     * Large-screen tablets remain on UNSPECIFIED to avoid OEM orientation letterboxing.
     */
    static boolean shouldApplyAppOverride(boolean compactPhone, boolean multiWindow,
                                          boolean letterboxDetected, Request request) {
        return directionAvailable(compactPhone, multiWindow, letterboxDetected)
                && (request == Request.MINI_PROGRAM_PORTRAIT || isLandscapeRequest(request));
    }

    /**
     * Resolves the target Surface.ROTATION_* or -1 for an ordinary app request.
     */
    static int targetOverrideRotation(boolean naturalLandscape, Request request,
                                       int currentSurfaceRotation) {
        if (request == Request.MINI_PROGRAM_PORTRAIT) return portraitSurfaceRotation(naturalLandscape);
        if (!isLandscapeRequest(request)) return -1;
        if (naturalLandscape) {
            if (request == Request.REVERSE_LANDSCAPE) {
                return RotationHysteresisPolicy.ROTATION_180;
            }
            if (request == Request.SENSOR_LANDSCAPE
                    && currentSurfaceRotation == RotationHysteresisPolicy.ROTATION_180) {
                return RotationHysteresisPolicy.ROTATION_180;
            }
            return RotationHysteresisPolicy.ROTATION_0;
        }
        if (request == Request.REVERSE_LANDSCAPE) {
            return RotationHysteresisPolicy.ROTATION_270;
        }
        if (request == Request.SENSOR_LANDSCAPE
                && currentSurfaceRotation == RotationHysteresisPolicy.ROTATION_270) {
            return RotationHysteresisPolicy.ROTATION_270;
        }
        return RotationHysteresisPolicy.ROTATION_90;
    }

    /**
     * Whether a sensor-proposed surface rotation is allowed while {@code activeRequest} is in effect.
     */
    static boolean allowsSensorTarget(boolean naturalLandscape, Request activeRequest,
                                      int candidateSurfaceRotation) {
        if (activeRequest == Request.MINI_PROGRAM_PORTRAIT) return false;
        if (!isLandscapeRequest(activeRequest)) return true;
        if (activeRequest == Request.SENSOR_LANDSCAPE) {
            return isLandscapeSurfaceRotation(naturalLandscape, candidateSurfaceRotation);
        }
        return false;
    }

    /**
     * Computes the surface rotation to apply on a compact phone with auto-rotate enabled when
     * a video or mini-program orientation override ends.
     */
    static int rotationAfterOverrideCleared(boolean naturalLandscape, Request newRequest,
                                            int preOverrideRotation, int currentSurfaceRotation,
                                            int lastSensorRotation) {
        int portrait = portraitSurfaceRotation(naturalLandscape);
        // A player can release fullscreen with PORTRAIT even when it did not turn the
        // workspace sideways. Don't resize it twice as the sensor takes control again.
        if (newRequest == Request.PORTRAIT
                && isLandscapeSurfaceRotation(naturalLandscape, preOverrideRotation)
                && isLandscapeSurfaceRotation(naturalLandscape, currentSurfaceRotation)
                && isLandscapeSurfaceRotation(naturalLandscape, lastSensorRotation)) {
            return currentSurfaceRotation;
        }
        // A mini program can open in landscape and leave the phone upright. Replaying
        // the old landscape side here would cause a second rotation a moment later.
        if (newRequest == Request.PORTRAIT
                || (currentSurfaceRotation == portrait && lastSensorRotation == portrait)) {
            return portrait;
        }
        if (isLandscapeSurfaceRotation(naturalLandscape, lastSensorRotation)) {
            return isLandscapeSurfaceRotation(naturalLandscape, currentSurfaceRotation)
                    ? currentSurfaceRotation
                    : lastSensorRotation;
        }
        if (preOverrideRotation >= RotationHysteresisPolicy.ROTATION_0
                && preOverrideRotation <= RotationHysteresisPolicy.ROTATION_270) {
            return preOverrideRotation;
        }
        return portrait;
    }

    /**
     * Stateful per-window orientation tracker that combines manifest orientation, dynamic
     * {@code ITaskStackListener} callbacks, and temporary cross-package overlays (e.g. share sheet,
     * payment, or auth) without losing the underlying player's dynamic landscape state on return.
     */
    static final class TaskTracker {
        private String lastTopComponent;
        private long lastConsumedSeq;
        private String ownedDynamicComponent;
        private int ownedDynamicOrientation = SCREEN_ORIENTATION_UNSPECIFIED;

        int observe(String topComponent, boolean sameTopPackage, int manifestOrientation,
                    boolean hasDynamicRecord, int dynamicOrientation, long dynamicSeq,
                    boolean fromTaskLevel) {
            boolean dynamicUpdated = hasDynamicRecord && dynamicSeq > lastConsumedSeq;
            if (dynamicUpdated) {
                lastConsumedSeq = dynamicSeq;
            }
            if (!sameTopPackage) {
                // Temporarily yield to the foreign foreground Activity (share/payment/auth)
                // without erasing ownedDynamicComponent so returning to the player restores it.
                lastTopComponent = topComponent;
                return manifestOrientation;
            }
            boolean sameComponent = topComponent != null && topComponent.equals(lastTopComponent);
            lastTopComponent = topComponent;

            if (dynamicUpdated) {
                // On a component transition, ignore a stale Activity-level non-landscape callback
                // (e.g. outgoing MainActivity calling PORTRAIT right before launching a
                // manifest-landscape PlayerActivity), while honoring onCreate() landscape requests
                // and task-level updates.
                boolean stalePortraitForLandscapeManifest = !sameComponent && !fromTaskLevel
                        && isLandscapeRequest(classify(manifestOrientation))
                        && !isLandscapeRequest(classify(dynamicOrientation));
                if (!stalePortraitForLandscapeManifest) {
                    ownedDynamicComponent = topComponent;
                    ownedDynamicOrientation = dynamicOrientation;
                    return dynamicOrientation;
                }
            }

            if (topComponent != null && topComponent.equals(ownedDynamicComponent)) {
                return ownedDynamicOrientation;
            }

            // Moved to a different in-package Activity (e.g. VideoActivity finished back to MainActivity):
            // clear the old Activity's dynamic orientation and use the new Activity's manifest value.
            ownedDynamicComponent = null;
            ownedDynamicOrientation = SCREEN_ORIENTATION_UNSPECIFIED;
            return manifestOrientation;
        }
    }
}
