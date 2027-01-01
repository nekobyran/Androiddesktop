package cn.paperfly.workbench;

/** Compatibility policies for app canvases on workbench displays. */
final class LiveCanvasPolicy {
    private LiveCanvasPolicy() {}

    // SurfaceFlinger can still own the previous producer after setSurface(null) returns.
    // Allow up to three 60 Hz frames, counting the time spent preparing the other display.
    static long remainingSurfaceHandoffMs(long elapsedMs) {
        return Math.max(0L, 50L - Math.max(0L, elapsedMs));
    }

    static boolean stableCanvasAllowed(String manufacturer,int sdk) {
        return stableCanvasAllowed(manufacturer,null,sdk);
    }
    static boolean stableCanvasAllowed(String manufacturer,String device,int sdk) {
        return stableCanvasAllowed(manufacturer,device,sdk,null);
    }
    static boolean stableCanvasAllowed(String manufacturer,String device,int sdk,String packageName) {
        if(sdk<31)return false;
        // Stable canvas requires a custom TaskDisplayArea plus physical-display fallback IME,
        // which breaks soft keyboard visibility across HyperOS 4, MagicOS, and other OEM builds.
        // Default to ordinary VirtualDisplay (1:1 native pixels + local IME), and only enable
        // stable canvas on combinations verified to keep fallback IME reliable.
        if("lenovo".equalsIgnoreCase(manufacturer)&&sdk==36) {
            if("TB323FU".equalsIgnoreCase(device))return true;
            // On this ZUXOS build the ordinary Bilibili player positions chapters using
            // the display geometry. Keep that geometry equal to its rendered canvas.
            if("TB322FC".equalsIgnoreCase(device))return !"tv.danmaku.bili".equals(packageName);
        }
        return false;
    }
    static boolean needsTaskRevealTransition(String manufacturer, String device, int sdk) {
        return sdk >= 37 && ("xiaomi".equalsIgnoreCase(manufacturer) || "redmi".equalsIgnoreCase(manufacturer));
    }

    /**
     * On HyperOS (Xiaomi/Redmi API 36+), resizing a live {@code VirtualDisplay} while it is
     * {@code STATE_ON} triggers {@code DeferredDisplayUpdater}'s {@code TRANSIT_CHANGE} transition,
     * where {@code ScreenRotationAnimationImpl} reparents {@code transition snapshot: Display{#id}}
     * onto Display 0's layer stack at (0, 0), flashing a ghost snapshot across the physical screen.
     * Keep the surface detached until WM sees the new size while the display
     * is still {@code STATE_OFF}, with a bounded fallback for vendor services.
     */
    static boolean needsSurfaceDetachForResize(String manufacturer, int sdk) {
        return sdk >= 36 && ("xiaomi".equalsIgnoreCase(manufacturer) || "redmi".equalsIgnoreCase(manufacturer));
    }

    // WM can acknowledge the new size before SurfaceFlinger applies the old
    // centered projection. Keep the detached interval bounded on the resize worker.
    static long remainingProjectionWaitMs(long elapsedMs,int sdk) {
        long budget = sdk >= 37 ? 48L : 24L;
        return Math.max(0L,budget-Math.max(0L,elapsedMs));
    }

    /**
     * WindowManager transition type used when revealing a hidden or adopted task on HyperOS 4+.
     * {@code TRANSIT_CHANGE} runs Shell's finish transaction to restore task leash alpha without
     * invoking {@code TRANSIT_TO_FRONT}'s default slide-in animation inside the virtual display.
     */
    static String taskRevealTransitionField() {
        return "TRANSIT_CHANGE";
    }

    static boolean lenovoY700Gen4OnApi36(String manufacturer,String device,int sdk) {
        return sdk==36&&"lenovo".equalsIgnoreCase(manufacturer)&&"TB322FC".equalsIgnoreCase(device);
    }

    static boolean ignoreActivitySizeRestrictions(String manufacturer, String device, int sdk, String packageName) {
        if (sdk < 36) return false;
        if ("tv.danmaku.bilibilihd".equals(packageName) || "tv.danmaku.bili".equals(packageName)) return true;

        // These apps fill the physical landscape display on the 7S Pro, but letterbox on its virtual displays.
        return sdk == 37 && "xiaomi".equalsIgnoreCase(manufacturer) && "violin".equalsIgnoreCase(device)
                && ("com.quark.browser".equals(packageName) || "com.tencent.qqmusic".equals(packageName));
    }

    static final int SYNTHETIC_STATUS_BAR_MIN_SDK = 34;
    static final int SYNTHETIC_STATUS_BAR_INSET_INDEX = 0;
    /** Matches {@code android.view.WindowInsets.Type.statusBars()} (1 << 0). */
    static final int INSET_TYPE_STATUS_BARS = 1;
    /** Matches {@code android.view.WindowInsets.Type.captionBar()} (1 << 2) for fallback diagnostics. */
    static final int INSET_TYPE_CAPTION_BAR = 1 << 2;

    /**
     * On VirtualDisplays without a system status bar window ({@code WindowInsets.Type.statusBars()}
     * top = 0), WeChat ({@code com.tencent.mm}) shifts {@code LauncherUI}'s outer ActionBar to
     * {@code Y = 0} while its inner conversation list header still offsets by static
     * {@code status_bar_height} resources, exposing two stacked "微信" top bars across OEMs
     * (verified on Honor MagicOS and OPPO ColorOS). Enable synthetic task-level {@code statusBars}
     * inset for {@code com.tencent.mm} on all Android 14+ devices where {@code addInsetsSource} exists.
     */
    static boolean needsSyntheticStatusBarInset(String manufacturer, int sdk, String packageName) {
        return sdk >= SYNTHETIC_STATUS_BAR_MIN_SDK
                && "com.tencent.mm".equals(packageName);
    }

    // An unfocused Android 16 task restored from the background can keep display 0's
    // system bars until the first touch. A real task-level inset already triggers a refresh.
    static boolean refreshInsetsOnResume(int sdk, boolean fromBackground, boolean stableCanvas,
                                         boolean hasStatusBarInset) {
        return sdk == 36 && fromBackground && !stableCanvas && !hasStatusBarInset;
    }

    /**
     * In Honor MagicWindow landscape, WeChat's left {@code LauncherUI} TaskFragment carries a
     * {@code PORTRAIT} override configuration and reads portrait {@code status_bar_height}
     * (e.g. 93 px on YLP-W00 vs 78 px landscape; 120 px on HES-W00 vs 80 px landscape).
     */
    static boolean prefersPortraitStatusBarInset(String manufacturer, int sdk, String packageName) {
        return needsSyntheticStatusBarInset(manufacturer, sdk, packageName)
                && "HONOR".equalsIgnoreCase(manufacturer);
    }

    static int resolveSyntheticStatusBarTopInset(int currentStatusBarPx, int portraitStatusBarPx, int displayHeight) {
        return resolveSyntheticStatusBarTopInset(currentStatusBarPx, portraitStatusBarPx, displayHeight, true);
    }

    static int resolveSyntheticStatusBarTopInset(int currentStatusBarPx, int portraitStatusBarPx,
                                                 int displayHeight, boolean preferPortrait) {
        if (displayHeight <= 0) return 0;
        int current = Math.max(0, currentStatusBarPx);
        int portrait = Math.max(0, portraitStatusBarPx);
        int candidate = preferPortrait
                ? Math.max(current, portrait)
                : (current > 0 ? current : portrait);
        if (candidate <= 0) return 0;
        int maxReasonable = displayHeight / 4;
        return maxReasonable > 0 ? Math.min(candidate, maxReasonable) : 0;
    }

    static String insetTypeName(int insetType) {
        if (insetType == INSET_TYPE_STATUS_BARS) return "statusBars";
        if (insetType == INSET_TYPE_CAPTION_BAR) return "captionBar";
        return "type(" + insetType + ")";
    }

    /**
     * When a tracked synthetic status-bar inset could not be removed from a live task, never release
     * the VirtualDisplay if that task would fall back to Display 0 (keep display for retry instead).
     * If task termination already killed/removed the task ({@code !needsFallbackHandoff}), the dead
     * task cannot pollute Display 0 and the display may be released safely.
     */
    interface CheckedAction {
        void run() throws Exception;
    }

    interface BooleanConsumer {
        void accept(boolean value);
    }

    interface BooleanSupplier {
        boolean getAsBoolean();
    }

    /**
     * Runs the Android 10/11 detach -> resize -> reattach sequence with independent IME restoration
     * and recovery when a prior reattach failed while the surface is still valid.
     */
    static void runLegacyResizeReattach(boolean currentlyAttached, BooleanSupplier surfaceValid,
                                        CheckedAction detach, CheckedAction pause,
                                        CheckedAction resize, CheckedAction reattach,
                                        BooleanConsumer setAttached, Runnable restoreIme) throws Exception {
        boolean detached = false;
        Exception primary = null;
        try {
            if (currentlyAttached) {
                detach.run();
                detached = true;
                setAttached.accept(false);
                pause.run();
            }
            resize.run();
        } catch (Exception e) {
            primary = e;
            throw e;
        } finally {
            try {
                if ((detached || !currentlyAttached) && surfaceValid.getAsBoolean()) {
                    try {
                        reattach.run();
                        setAttached.accept(true);
                    } catch (Exception reattachError) {
                        if (primary != null) {
                            primary.addSuppressed(reattachError);
                        } else {
                            throw reattachError;
                        }
                    }
                }
            } finally {
                if (restoreIme != null) restoreIme.run();
            }
        }
    }

    static boolean shouldAbortDisplayReleaseOnInsetFailure(boolean insetCleared, boolean needsFallbackHandoff) {
        return !insetCleared && needsFallbackHandoff;
    }
}
