package cn.paperfly.workbench;

import java.util.Set;

/**
 * Pure Java SDK capability gates isolating Android 10 (API 29) fallbacks from Android 11+ (API 30+).
 * Android 11+ behavior must remain completely unchanged.
 */
public final class PlatformCapabilities {
    public static final int ANDROID_10 = 29;
    public static final int ANDROID_11 = 30;

    private PlatformCapabilities() {}

    /** WindowOrganizer / WindowContainerTransaction / WindowContainerToken arrived in Android 11. */
    public static boolean supportsWindowTransactions(int sdkInt) {
        return sdkInt >= ANDROID_11;
    }

    /** Native Android wireless debugging with 6-digit pairing arrived in Android 11. */
    public static boolean supportsWirelessPairing(int sdkInt) {
        return sdkInt >= ANDROID_11;
    }

    /** Android 10 and 11 expose ActivityManager.StackInfo via getAllStackInfos / moveStackToDisplay. */
    public static boolean usesLegacyStackApi(int sdkInt) {
        return sdkInt <= ANDROID_11;
    }

    /** StackInfo.stackToken was introduced alongside WindowOrganizer in Android 11. */
    public static boolean requiresStackToken(int sdkInt) {
        return sdkInt >= ANDROID_11;
    }

    /** IWindowManager.setShouldShowIme(int, boolean) is used on Android 10 and 11; 12+ uses setDisplayImePolicy. */
    public static boolean usesLegacyImeBooleanPolicy(int sdkInt) {
        return sdkInt <= ANDROID_11;
    }

    /** Android 10 and 11 can retain stale compositor projection after in-place VirtualDisplay resize. */
    public static boolean usesLegacyFullscreenSurfaceReattach(int sdkInt) {
        return sdkInt <= ANDROID_11;
    }

    /** Android 10 and 11 need surface detach/reattach across any dimension-changing VirtualDisplay resize. */
    public static boolean usesLegacySurfaceReattachOnResize(int sdkInt) {
        return sdkInt <= ANDROID_11;
    }

    /** Side-rail task hiding relies on WindowContainerTransaction.setHidden. */
    public static boolean supportsRailPause(int sdkInt) {
        return supportsWindowTransactions(sdkInt);
    }

    /**
     * Only Android 10 (API 29) lacks WindowContainerTransaction and synthetic status-bar insets,
     * so only API 29 terminal cleanup may force-release displays without inset-abort protection.
     */
    public static boolean usesLegacyForcedCleanup(int sdkInt) {
        return !supportsWindowTransactions(sdkInt);
    }

    /** Side-rail active toggle is editable only outside parallel mode and when pause transactions exist. */
    public static boolean isRailActivityEditable(boolean parallelMode, int sdkInt) {
        return !parallelMode && supportsRailPause(sdkInt);
    }

    /** Minimum delta above stable bottom inset to classify IME as visible on Android 10. */
    public static final int LEGACY_IME_VISIBLE_THRESHOLD_PX = 80;

    /** IContentProvider.call gained attributionTag in Android 11 (6 args) and AttributionSource in 12+. */
    public static boolean supportsProviderAttributionTag(int sdkInt) {
        return sdkInt >= ANDROID_11;
    }

    /** On Android 10, IME visibility is inferred when system bottom inset significantly exceeds stable inset. */
    public static boolean isLegacyImeVisible(int systemWindowInsetBottom, int stableInsetBottom) {
        return systemWindowInsetBottom - Math.max(0, stableInsetBottom) > LEGACY_IME_VISIBLE_THRESHOLD_PX;
    }

    /**
     * On Android 10, systemWindowInsetBottom already includes the navigation bar when IME is open,
     * matching Android 11+ WindowInsets.Type.ime().bottom measured from the bottom edge of the screen.
     */
    public static int legacyImeBottomOcclusion(int systemWindowInsetBottom, int stableInsetBottom) {
        return isLegacyImeVisible(systemWindowInsetBottom, stableInsetBottom)
                ? Math.max(0, systemWindowInsetBottom)
                : 0;
    }

    public static boolean shouldRestoreLegacyForeground(int savedTaskId, int currentTaskId,
                                                         Set<Integer> movedTaskIds) {
        return savedTaskId >= 0 && savedTaskId != currentTaskId
                && movedTaskIds != null && movedTaskIds.contains(currentTaskId);
    }

    public static boolean shouldLaunchHomeAfterLegacyClose(boolean closeSucceeded,
                                                            boolean hostForeground) {
        return closeSucceeded && hostForeground;
    }

    public static int legacyVisibleBottomOcclusion(int windowTop, int windowBottom,
                                                    int visibleBottom, int visibleHeight) {
        if (visibleHeight <= 0 || visibleBottom > windowBottom) return 0;
        return Math.max(0, windowBottom - Math.max(windowTop, visibleBottom));
    }

    public static boolean isLegacyCloseComplete(String result, boolean serviceDisconnected) {
        return serviceDisconnected || "工作台已退出".equals(result) || "会话已结束".equals(result);
    }

    public static boolean sameLegacyTaskPackage(String expectedPackage, String currentPackage) {
        return expectedPackage != null && expectedPackage.equals(currentPackage);
    }
}
