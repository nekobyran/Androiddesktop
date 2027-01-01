package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WindowPreferences.ScreenOrientation;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.OrientationEventListener;
import android.view.Surface;

/**
 * Applies {@link RotationHysteresisPolicy} to {@link StageActivity} on compact phones (&lt; 600 dp)
 * so slight tilts do not trigger expensive full-stage rotations, while by default leaving large-screen tablets
 * on {@code SCREEN_ORIENTATION_UNSPECIFIED} to avoid {@code ignoreOrientationRequest} letterboxing.
 */
final class StageRotationController {
    private static final String TAG = "WorkbenchRotation";

    private final Activity activity;
    private final RotationHysteresisPolicy policy = new RotationHysteresisPolicy();
    private final RotationHysteresisPolicy.SyncGuard syncGuard = new RotationHysteresisPolicy.SyncGuard();
    private final OrientationEventListener sensorListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ContentObserver autoRotateObserver;
    private final DisplayManager displayManager;
    private final DisplayManager.DisplayListener displayListener;
    private final boolean foldableDevice;
    private final Runnable verifyManualRotation = this::onConfigurationChanged;

    private ScreenOrientation choice = ScreenOrientation.AUTO;
    private boolean active;
    private boolean observerRegistered;
    private boolean displayListenerRegistered;
    private boolean lockedByController;
    private final Rect lastDisplayBounds = new Rect();
    private int lastDisplayRotation = -1;
    private float lastDisplayDensity = -1f;
    private boolean autoRotateEnabled;
    private boolean inMultiWindow;
    private AppOrientationPolicy.Request appRequest = AppOrientationPolicy.Request.NONE;
    private int lastAppWindowId = -1;
    private boolean appOverrideActive;
    private int appAxisChangeVersion;

    int appAxisChangeVersion() { return appAxisChangeVersion; }
    private int preOverrideRotation = -1;
    private int lastSensorRotation = -1;

    StageRotationController(Activity activity) {
        this.activity = activity;
        this.foldableDevice = detectFoldableHardware(activity);
        this.displayManager = activity.getApplicationContext().getSystemService(DisplayManager.class);
        this.sensorListener = new OrientationEventListener(activity, SensorManager.SENSOR_DELAY_NORMAL) {
            @Override
            public void onOrientationChanged(int orientation) {
                handleSensorSample(orientation);
            }
        };
        this.autoRotateObserver = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                if (active) syncState();
            }
        };
        this.displayListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {
                if (!active) return;
                Display current = WindowCompat.activityDisplay(activity);
                int activeId = current != null ? current.getDisplayId() : Display.DEFAULT_DISPLAY;
                if (displayId != activeId) return;
                // Ignore non-geometric display changes (e.g., VRR refresh rate or brightness)
                // so pending tilt hysteresis timers on phones are never interrupted.
                Rect nextBounds = WindowCompat.unsandboxedDisplayBounds(activity);
                int nextRotation = currentSurfaceRotation();
                float nextDensity = Math.max(1f, WindowCompat.unsandboxedDisplayDensity(activity));
                if (nextRotation == lastDisplayRotation
                        && nextBounds.equals(lastDisplayBounds)
                        && Float.compare(nextDensity, lastDisplayDensity) == 0) {
                    return;
                }
                syncState();
            }
        };
    }

    private static boolean detectFoldableHardware(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;
        try {
            if (activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)) {
                return true;
            }
        } catch (Exception ignored) {
        }
        try {
            SensorManager sm = activity.getSystemService(SensorManager.class);
            return sm != null && sm.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    void onResume() {
        active = true;
        if (!observerRegistered) {
            try {
                activity.getContentResolver().registerContentObserver(
                        Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION),
                        false,
                        autoRotateObserver);
                observerRegistered = true;
            } catch (Exception ignored) {
            }
        }
        if (!displayListenerRegistered && displayManager != null) {
            try {
                displayManager.registerDisplayListener(displayListener, mainHandler);
                displayListenerRegistered = true;
            } catch (Exception ignored) {
            }
        }
        syncState();
    }

    void onPause() {
        active = false;
        mainHandler.removeCallbacks(verifyManualRotation);
        syncGuard.clearInFlight();
        sensorListener.disable();
        policy.reset();
        if (observerRegistered) {
            try {
                activity.getContentResolver().unregisterContentObserver(autoRotateObserver);
            } catch (Exception ignored) {
            }
            observerRegistered = false;
        }
        if (displayListenerRegistered && displayManager != null) {
            try {
                displayManager.unregisterDisplayListener(displayListener);
            } catch (Exception ignored) {
            }
            displayListenerRegistered = false;
        }
    }

    void onStop(boolean changingConfigurations) {
        onStop(changingConfigurations, false);
    }

    void onStop(boolean changingConfigurations, boolean preserveForLock) {
        if (changingConfigurations) return;
        if (preserveForLock) {
            syncGuard.clearInFlight();
            lastSensorRotation = -1;
            return;
        }
        appOverrideActive = false;
        if (appRequest == AppOrientationPolicy.Request.MINI_PROGRAM_PORTRAIT) {
            appRequest = AppOrientationPolicy.Request.NONE;
        }
        lastAppWindowId = -1;
        preOverrideRotation = -1;
        lastSensorRotation = -1;
        releaseOrientationLock();
    }

    void setScreenOrientation(ScreenOrientation next, boolean fromMenu) {
        // Only an explicit tap may retry a choice suspended by the system.
        boolean retry = fromMenu && next != ScreenOrientation.AUTO && syncGuard.letterboxDetected;
        if (choice == next && !retry) return;
        choice = next;
        mainHandler.removeCallbacks(verifyManualRotation);
        if (choice != ScreenOrientation.AUTO) syncGuard.letterboxDetected = false;
        appOverrideActive = false;
        preOverrideRotation = lastSensorRotation = -1;
        syncGuard.clearInFlight();
        policy.reset();
        if (active) syncState();
    }

    void setAppRequestedOrientation(int windowId, AppOrientationPolicy.Request incoming) {
        boolean sameWindow = windowId >= 0 && windowId == lastAppWindowId;
        lastAppWindowId = windowId;
        AppOrientationPolicy.Request next = AppOrientationPolicy.resolveRequestTransition(
                appRequest, sameWindow, incoming, syncGuard.naturalLandscape, currentSurfaceRotation());
        if (next == appRequest) return;
        appRequest = next;
        // Remember the current app for a later return to Auto, without rotating during a switch.
        if (active && choice == ScreenOrientation.AUTO) syncState();
    }

    void onConfigurationChanged() {
        if (!active) return;
        syncState();
    }

    void onDestroy() {
        onPause();
        releaseOrientationLock();
    }

    private void syncState() {
        refreshControlState();
        Rect maxBounds = WindowCompat.unsandboxedDisplayBounds(activity);
        Rect curBounds = WindowCompat.currentWindowBounds(activity);
        float currentDensity = Math.max(1f, WindowCompat.unsandboxedDisplayDensity(activity));
        float stableDensity = DisplayMetrics.DENSITY_DEVICE_STABLE / (float) DisplayMetrics.DENSITY_DEFAULT;
        boolean wasLetterboxed = syncGuard.letterboxDetected;
        long now = SystemClock.uptimeMillis();
        int currentRotation = currentSurfaceRotation();
        lastDisplayBounds.set(maxBounds);
        lastDisplayRotation = currentRotation;
        lastDisplayDensity = currentDensity;
        boolean preserveInFlight = appOverrideActive
                || appRequest == AppOrientationPolicy.Request.MINI_PROGRAM_PORTRAIT
                || AppOrientationPolicy.isLandscapeRequest(appRequest);
        int effectiveRotation = syncGuard.sync(
                currentRotation,
                now,
                maxBounds.width(),
                maxBounds.height(),
                curBounds.width(),
                curBounds.height(),
                currentDensity,
                stableDensity,
                autoRotateEnabled,
                inMultiWindow,
                sensorListener.canDetectOrientation(),
                lockedByController,
                preserveInFlight, foldableDevice, choice != ScreenOrientation.AUTO);
        if (!wasLetterboxed && syncGuard.letterboxDetected) {
            Log.w(TAG, "LETTERBOX_DETECTED cur=" + curBounds + " max=" + maxBounds + " -> unlocking");
        }
        if (choice != ScreenOrientation.AUTO) {
            sensorListener.disable();
            int target = AppOrientationPolicy.manualRotation(choice, syncGuard.naturalLandscape,
                    currentRotation, inMultiWindow, syncGuard.letterboxDetected);
            if (target < 0) {
                releaseOrientationLock();
                if (!wasLetterboxed && syncGuard.letterboxDetected) {
                    android.widget.Toast.makeText(activity, "系统限制了屏幕方向，已暂时解除锁定",
                            android.widget.Toast.LENGTH_SHORT).show();
                }
            } else {
                if (target == currentRotation) {
                    mainHandler.removeCallbacks(verifyManualRotation);
                } else if (activity.getRequestedOrientation() != screenOrientationFor(syncGuard.naturalLandscape, target)) {
                    // An OEM may shrink the Activity instead of rotating and never send a final callback.
                    // Check once after the transition. Intermediate callbacks must not renew the deadline.
                    syncGuard.markInFlight(target, now);
                    mainHandler.removeCallbacks(verifyManualRotation);
                    mainHandler.postAtTime(verifyManualRotation, syncGuard.inFlightUntilUptimeMs);
                }
                applySurfaceRotation(target);
            }
            return;
        }
        boolean overrideNow = AppOrientationPolicy.shouldApplyAppOverride(
                syncGuard.compactPhone, inMultiWindow, syncGuard.letterboxDetected, appRequest);
        if (overrideNow) {
            if (!appOverrideActive) {
                appOverrideActive = true;
                preOverrideRotation = currentRotation;
            }
            int target = AppOrientationPolicy.targetOverrideRotation(
                    syncGuard.naturalLandscape, appRequest, currentRotation);
            if (target >= 0) {
                if (currentRotation != target) {
                    if (AppOrientationPolicy.changesAxis(currentRotation, target)) appAxisChangeVersion++;
                    syncGuard.markInFlight(target, now);
                    Log.i(TAG, (appRequest == AppOrientationPolicy.Request.MINI_PROGRAM_PORTRAIT
                            ? "MINI_PROGRAM_PORTRAIT req=" : "APP_LANDSCAPE_OVERRIDE req=") + appRequest
                            + " target=" + target + " cur=" + currentRotation
                            + " autoRotate=" + autoRotateEnabled);
                }
                policy.syncCurrentRotation(target);
                applySurfaceRotation(target);
                if (autoRotateEnabled && sensorListener.canDetectOrientation()) {
                    sensorListener.enable();
                } else {
                    sensorListener.disable();
                }
                return;
            }
        }
        if (appOverrideActive) {
            appOverrideActive = false;
            int restoreFrom = preOverrideRotation;
            preOverrideRotation = -1;
            if (!shouldControlRotationCached()) {
                if (AppOrientationPolicy.changesAxis(currentRotation, restoreFrom)) appAxisChangeVersion++;
                Log.i(TAG, "APP_ORIENTATION_CLEAR releaseLock req=" + appRequest);
                sensorListener.disable();
                policy.reset();
                releaseOrientationLock();
                return;
            }
            int restoreTarget = AppOrientationPolicy.rotationAfterOverrideCleared(
                    syncGuard.naturalLandscape, appRequest, restoreFrom, currentRotation, lastSensorRotation);
            Log.i(TAG, "APP_ORIENTATION_CLEAR restore=" + restoreTarget
                    + " cur=" + currentRotation + " pre=" + restoreFrom
                    + " sensor=" + lastSensorRotation + " req=" + appRequest);
            if (restoreTarget != currentRotation) {
                if (AppOrientationPolicy.changesAxis(currentRotation, restoreTarget)) appAxisChangeVersion++;
                syncGuard.markInFlight(restoreTarget, now);
            }
            policy.syncCurrentRotation(restoreTarget);
            applySurfaceRotation(restoreTarget);
            sensorListener.enable();
            return;
        }
        if (effectiveRotation < 0 || !shouldControlRotationCached()) {
            sensorListener.disable();
            policy.reset();
            releaseOrientationLock();
            return;
        }
        policy.syncCurrentRotation(effectiveRotation);
        applySurfaceRotation(effectiveRotation);
        sensorListener.enable();
    }

    private void handleSensorSample(int orientation) {
        if (!active || choice != ScreenOrientation.AUTO) return;
        int mapped = RotationHysteresisPolicy.sensorToSurfaceRotation(orientation, syncGuard.compactPhone);
        if (mapped >= 0) {
            lastSensorRotation = mapped;
        }
        if (appOverrideActive) {
            if (!autoRotateEnabled
                    || !syncGuard.compactPhone
                    || inMultiWindow
                    || syncGuard.letterboxDetected) {
                sensorListener.disable();
                return;
            }
            if (choice != ScreenOrientation.AUTO
                    || appRequest != AppOrientationPolicy.Request.SENSOR_LANDSCAPE) {
                // Keep sampling lastSensorRotation while an override is active so exiting
                // to UNSPECIFIED honors the user's current physical hold without double-rotating.
                return;
            }
            long now = SystemClock.uptimeMillis();
            int next = policy.onSensorOrientation(orientation, now, true, syncGuard.compactPhone);
            if (next >= 0 && AppOrientationPolicy.allowsSensorTarget(syncGuard.naturalLandscape, appRequest, next)) {
                Log.i(TAG, "APP_LANDSCAPE_FLIP rotation=" + next + " deg=" + orientation);
                syncGuard.markInFlight(next, now);
                applySurfaceRotation(next);
            }
            return;
        }
        if (!shouldControlRotationCached()) {
            syncGuard.clearInFlight();
            sensorListener.disable();
            policy.reset();
            releaseOrientationLock();
            return;
        }
        long now = SystemClock.uptimeMillis();
        int next = policy.onSensorOrientation(orientation, now, true, syncGuard.compactPhone);
        if (next >= 0) {
            Log.i(TAG, "SWITCH rotation=" + next + " deg=" + orientation
                    + " phone=" + syncGuard.compactPhone + " naturalLandscape=" + syncGuard.naturalLandscape);
            syncGuard.markInFlight(next, now);
            applySurfaceRotation(next);
        }
    }

    private void refreshControlState() {
        autoRotateEnabled = isAutoRotateEnabled();
        inMultiWindow = activity.isInMultiWindowMode();
    }

    private boolean shouldControlRotationCached() {
        return RotationHysteresisPolicy.shouldLockOrientation(
                autoRotateEnabled,
                inMultiWindow,
                sensorListener.canDetectOrientation(),
                syncGuard.compactPhone,
                syncGuard.letterboxDetected,
                foldableDevice);
    }

    private boolean isAutoRotateEnabled() {
        try {
            return Settings.System.getInt(
                    activity.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
        } catch (Exception ignored) {
            return false;
        }
    }

    private int currentSurfaceRotation() {
        Display display = WindowCompat.activityDisplay(activity);
        if (display == null) return RotationHysteresisPolicy.ROTATION_0;
        switch (display.getRotation()) {
            case Surface.ROTATION_90:
                return RotationHysteresisPolicy.ROTATION_90;
            case Surface.ROTATION_180:
                return RotationHysteresisPolicy.ROTATION_180;
            case Surface.ROTATION_270:
                return RotationHysteresisPolicy.ROTATION_270;
            case Surface.ROTATION_0:
            default:
                return RotationHysteresisPolicy.ROTATION_0;
        }
    }

    private void applySurfaceRotation(int surfaceRotation) {
        int requested = screenOrientationFor(syncGuard.naturalLandscape, surfaceRotation);
        lockedByController = true;
        if (activity.getRequestedOrientation() != requested) {
            activity.setRequestedOrientation(requested);
        }
    }

    private void releaseOrientationLock() {
        mainHandler.removeCallbacks(verifyManualRotation);
        syncGuard.clearInFlight();
        if (!lockedByController) return;
        lockedByController = false;
        if (activity.getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
    }

    static int screenOrientationFor(boolean naturalLandscape, int surfaceRotation) {
        if (naturalLandscape) {
            switch (surfaceRotation) {
                case RotationHysteresisPolicy.ROTATION_90:
                    return ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
                case RotationHysteresisPolicy.ROTATION_180:
                    return ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
                case RotationHysteresisPolicy.ROTATION_270:
                    return ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
                case RotationHysteresisPolicy.ROTATION_0:
                default:
                    return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
            }
        }
        switch (surfaceRotation) {
            case RotationHysteresisPolicy.ROTATION_90:
                return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
            case RotationHysteresisPolicy.ROTATION_180:
                return ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
            case RotationHysteresisPolicy.ROTATION_270:
                return ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
            case RotationHysteresisPolicy.ROTATION_0:
            default:
                return ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        }
    }
}
