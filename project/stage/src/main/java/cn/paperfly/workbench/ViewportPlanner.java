package cn.paperfly.workbench;

import cn.paperfly.workbench.model.AppDisplayProfile;

/**
 * Pure-Java viewport and elastic density planner.
 *
 * <p>Plans native viewports and optional scaling for narrow multi-app phone panes:
 * <ul>
 *   <li>Large-screen-first default: opens in full pane so tablet/landscape/splash-launcher apps
 *       are never forced into phone windows, adapting to borderless 3:4 (tablets / short panes)
 *       or 9:16 portrait canvases only when runtime observation confirms actual letterboxing;</li>
 *   <li>Tablet {@code sw600dp} breakpoint rescue when chrome/Dock insets drop a tablet pane into 500–599dp;</li>
 *   <li>Keyboard-safe minimum logical height and comfortable DPI corridor {@code [0.82x, 1.15x]};</li>
 *   <li>Per-app user shape and content scale overrides.</li>
 * </ul>
 */
final class ViewportPlanner {
    static final float PORTRAIT_ASPECT = 9f / 16f;
    static final float MODERATE_ASPECT = 3f / 4f;
    private static final float SNAP_TO_FULL_WIDTH_RATIO = 0.88f;
    private static final int PHONE_WIDTH_DP = 360;
    private static final float MAX_PHONE_SCALE = 2.25f;
    private static final int TABLET_BREAKPOINT_DP = 600;
    private static final int TABLET_RESCUE_FLOOR_DP = 500;
    private static final float TABLET_RESCUE_MIN_DPI_FACTOR = 0.82f;
    private static final float STABILIZE_MIN_DENSITY_RATIO = TABLET_RESCUE_MIN_DPI_FACTOR;
    private static final int PORTRAIT_WINDOW_MIN_WIDTH_DP = 375;
    private static final int PORTRAIT_WINDOW_SAFE_HEIGHT_DP = 560;
    private static final int FULL_PORTRAIT_MIN_HEIGHT_DP = 520;
    private static final int FULL_LANDSCAPE_MIN_HEIGHT_DP = 380;
    private static final int SHORT_LANDSCAPE_THRESHOLD_DP = 420;

    enum Shape {
        FULL_PANE,
        PORTRAIT_9_16,
        LANDSCAPE_16_9,
        MODERATE_3_4
    }

    record Plan(CanvasSize canvas, Shape shape, AppCapabilityProfiler.Tier tier, boolean ignoreSizeRestrictions) {}

    private ViewportPlanner() {}

    // Explicit-aspect modes (Spatial Canvas and Parallel) fill their pane by default
    // and only apply fixed ratios when the user selects an explicit display profile.
    static Shape explicitShape(AppDisplayProfile.Mode mode) {
        return switch (mode) {
            case PORTRAIT -> Shape.PORTRAIT_9_16;
            case MODERATE -> Shape.MODERATE_3_4;
            case LANDSCAPE -> Shape.LANDSCAPE_16_9;
            default -> Shape.FULL_PANE;
        };
    }

    static Shape spatialShape(AppDisplayProfile.Mode mode) {
        return explicitShape(mode);
    }

    static boolean keepSpatialCanvas(boolean hasDisplay, boolean userChange, boolean imeResize,
            AppDisplayProfile.Mode mode, Shape current, AppCapabilityProfiler.Tier tier) {
        if (!hasDisplay || userChange || imeResize) return false;
        Shape requested = spatialShape(mode);
        return requested == Shape.FULL_PANE || requested == current || tier == AppCapabilityProfiler.Tier.SPECIAL_NATIVE;
    }

    static Plan plan(
            int paneWidth,
            int paneHeight,
            int cardWidth,
            int cardHeight,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean nativePixels,
            boolean freeformCard,
            String manufacturer,
            String device,
            int sdk,
            AppCapabilitySignals signals,
            AppDisplayProfile profile,
            PortraitCompatibility.Window runtimeObservation) {
        return plan(paneWidth, paneHeight, cardWidth, cardHeight, deviceWidth, deviceHeight, displayDensity,
                nativePixels, freeformCard, manufacturer, device, sdk, signals, profile, runtimeObservation,
                CanvasSize.DEFAULT_MAX_EDGE);
    }

    static Plan plan(int paneWidth, int paneHeight, int cardWidth, int cardHeight,
            int deviceWidth, int deviceHeight, int displayDensity, boolean nativePixels, boolean freeformCard,
            String manufacturer, String device, int sdk, AppCapabilitySignals signals, AppDisplayProfile profile,
            PortraitCompatibility.Window runtimeObservation, int nativeEdge) {
        return plan(paneWidth, paneHeight, cardWidth, cardHeight, deviceWidth, deviceHeight, displayDensity,
                nativePixels, freeformCard, manufacturer, device, sdk, signals, profile, runtimeObservation, nativeEdge, false);
    }

    static Plan plan(int paneWidth, int paneHeight, int cardWidth, int cardHeight,
            int deviceWidth, int deviceHeight, int displayDensity, boolean nativePixels, boolean freeformCard,
            String manufacturer, String device, int sdk, AppCapabilitySignals signals, AppDisplayProfile profile,
            PortraitCompatibility.Window runtimeObservation, int nativeEdge, boolean explicitAspectMode) {
        AppCapabilitySignals safeSignals = signals == null ? AppCapabilitySignals.unknown("", "") : signals;
        AppDisplayProfile safeProfile = profile == null ? AppDisplayProfile.DEFAULT : profile;
        AppCapabilityProfiler.Tier tier = AppCapabilityProfiler.classify(manufacturer, device, sdk, safeSignals);
        boolean ignoreRestrictions = AppCapabilityProfiler.shouldIgnoreActivitySizeRestrictions(
                manufacturer, device, sdk, safeSignals, safeProfile);

        if (tier == AppCapabilityProfiler.Tier.SPECIAL_NATIVE) {
            CanvasSize base = nativePixels
                    ? CanvasSize.nativePaneWithin(paneWidth, paneHeight, displayDensity, cardWidth, cardHeight)
                    : CanvasSize.paneWithin(paneWidth, paneHeight, displayDensity, cardWidth, cardHeight);
            CanvasSize resolved = WindowCanvasPolicy.resolve(
                    manufacturer, safeSignals.component(), base, deviceWidth, deviceHeight, displayDensity);
            return new Plan(resolved, Shape.FULL_PANE, tier, false);
        }

        if ((explicitAspectMode || !freeformCard) && safeProfile.mode == AppDisplayProfile.Mode.LANDSCAPE) {
            // A portrait display can still host a landscape app. Respect the service's
            // 320px short edge without clamping one axis of a small split independently.
            int shortEdge = Math.max(320, Math.min(paneHeight, Math.round(paneWidth * PORTRAIT_ASPECT)));
            int longEdge = Math.round(shortEdge / PORTRAIT_ASPECT);
            CanvasSize landscape = planFullCanvas(longEdge, shortEdge, longEdge, shortEdge,
                    deviceWidth, deviceHeight, displayDensity, nativePixels, safeSignals, safeProfile, nativeEdge);
            return new Plan(landscape, Shape.LANDSCAPE_16_9, tier, ignoreRestrictions);
        }

        Shape shape = explicitAspectMode ? explicitShape(safeProfile.mode) : selectShape(
                paneWidth, paneHeight, deviceWidth, deviceHeight, displayDensity,
                freeformCard, safeProfile, runtimeObservation);
        if (shape != Shape.FULL_PANE) {
            float aspect = shape == Shape.PORTRAIT_9_16 ? PORTRAIT_ASPECT : MODERATE_ASPECT;
            if (explicitAspectMode) {
                int shortEdge = Math.max(320, Math.min(paneWidth, Math.round(paneHeight * aspect)));
                CanvasSize portrait = planPortraitCanvas(shortEdge, Math.round(shortEdge / aspect),
                        displayDensity, nativePixels, safeProfile.scale, nativeEdge);
                return new Plan(portrait, shape, tier, ignoreRestrictions);
            }
            int targetWidth = Math.min(paneWidth, Math.max(320, Math.round(paneHeight * aspect)));
            if (safeProfile.mode == AppDisplayProfile.Mode.AUTO
                    && targetWidth >= paneWidth * SNAP_TO_FULL_WIDTH_RATIO) {
                shape = Shape.FULL_PANE;
            } else {
                CanvasSize portrait = planPortraitCanvas(
                        targetWidth, paneHeight, displayDensity, nativePixels, safeProfile.scale, nativeEdge);
                return new Plan(portrait, shape, tier, ignoreRestrictions);
            }
        }

        CanvasSize full = planFullCanvas(
                paneWidth, paneHeight, cardWidth, cardHeight,
                deviceWidth, deviceHeight, displayDensity, nativePixels, safeSignals, safeProfile, nativeEdge);
        return new Plan(full, Shape.FULL_PANE, tier, ignoreRestrictions);
    }

    private static Shape selectShape(
            int paneWidth,
            int paneHeight,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean freeformCard,
            AppDisplayProfile profile,
            PortraitCompatibility.Window runtimeObservation) {
        if (freeformCard || paneWidth <= paneHeight) return Shape.FULL_PANE;
        switch (profile.mode) {
            case FILL:
                return Shape.FULL_PANE;
            case PORTRAIT:
                return Shape.PORTRAIT_9_16;
            case MODERATE:
                return Shape.MODERATE_3_4;
            case AUTO:
            default:
                // Large-screen first: never preemptively shrink an app based solely on its
                // static launcher manifest (splash activities, OEM non-resizeable tablet apps,
                // or apps that dynamically unlock tablet layout when sw >= 600dp). Only adapt
                // to a borderless portrait canvas once runtime observation confirms the active
                // activity is genuinely letterboxed.
                if (runtimeObservation != null
                        && runtimeObservation.hasLetterboxMargin(paneWidth, paneHeight)) {
                    int deviceSmallestDp = Math.min(deviceWidth, deviceHeight) * 160 / Math.max(100, displayDensity);
                    int paneHeightDp = paneHeight * 160 / Math.max(100, displayDensity);
                    // On physical tablets, use 3:4 moderate portrait rather than narrow 9:16
                    // long displays so tablet OEM split IMEs keep normal key proportions.
                    return deviceSmallestDp >= TABLET_BREAKPOINT_DP || paneHeightDp < SHORT_LANDSCAPE_THRESHOLD_DP
                            ? Shape.MODERATE_3_4
                            : Shape.PORTRAIT_9_16;
                }
                return Shape.FULL_PANE;
        }
    }

    private static CanvasSize planPortraitCanvas(
            int targetWidth,
            int paneHeight,
            int displayDensity,
            boolean nativePixels,
            AppDisplayProfile.Scale scale, int nativeEdge) {
        CanvasSize base = nativePixels
                ? CanvasSize.nativePaneWithin(targetWidth, paneHeight, displayDensity, targetWidth, paneHeight, nativeEdge)
                : CanvasSize.paneWithin(targetWidth, paneHeight, displayDensity, targetWidth, paneHeight);
        float pixelScale = base.height / (float) Math.max(1, paneHeight);
        int scaledNativeDpi = clampDpi(Math.round(displayDensity * pixelScale));

        // Anchor phone portrait windows to at least 375dp width so modern mobile layouts do not wrap.
        int dpi = Math.min(base.density, base.width * 160 / PORTRAIT_WINDOW_MIN_WIDTH_DP);

        // Keyboard-safe vertical room: keep >= 560dp logical height when possible within a safe DPI floor.
        int minSafeDpi = Math.max(120, Math.round(scaledNativeDpi * 0.72f));
        int heightSafeDpi = Math.max(minSafeDpi, base.height * 160 / PORTRAIT_WINDOW_SAFE_HEIGHT_DP);
        dpi = Math.min(dpi, heightSafeDpi);

        dpi = applyUserScale(dpi, base.width, scale);
        return CanvasSize.nativeDisplay(base.width, base.height, dpi).asPortraitCompatibility();
    }

    private static CanvasSize planFullCanvas(
            int paneWidth,
            int paneHeight,
            int cardWidth,
            int cardHeight,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean nativePixels,
            AppCapabilitySignals signals,
            AppDisplayProfile profile, int nativeEdge) {
        CanvasSize base = nativePixels
                ? CanvasSize.nativePaneWithin(paneWidth, paneHeight, displayDensity, cardWidth, cardHeight, nativeEdge)
                : CanvasSize.paneWithin(paneWidth, paneHeight, displayDensity, cardWidth, cardHeight);
        float maxEdge = Math.max(Math.max(cardWidth, cardHeight), Math.max(paneWidth, paneHeight));
        float pixelScale = nativePixels
                ? CanvasSize.nativeScale(paneWidth, paneHeight, cardWidth, cardHeight, nativeEdge)
                : Math.min(1f, 1920f / Math.max(1f, maxEdge));
        int scaledNativeDpi = clampDpi(Math.round(displayDensity * pixelScale));
        int dpi = signals.isGame() ? scaledNativeDpi : base.density;

        // Rule 1: Tablet sw600dp breakpoint rescue when Dock/margins shrink a landscape/square
        // tablet pane into 500–599dp. Tall portrait panes keep native density so portrait apps
        // (e.g. Douyin danmaku) do not experience Activity/Application density mismatch or
        // spurious tablet-mode switching in narrow portrait slots.
        int deviceSmallestDp = Math.min(deviceWidth, deviceHeight) * 160 / Math.max(100, displayDensity);
        if (deviceSmallestDp >= TABLET_BREAKPOINT_DP && !signals.isGame() && base.width >= base.height) {
            int minPaneEdge = Math.min(base.width, base.height);
            int rawSmallestDp = minPaneEdge * 160 / Math.max(100, scaledNativeDpi);
            if (rawSmallestDp >= TABLET_RESCUE_FLOOR_DP && rawSmallestDp < TABLET_BREAKPOINT_DP) {
                int minAllowedDpi = Math.max(120, Math.round(scaledNativeDpi * TABLET_RESCUE_MIN_DPI_FACTOR));
                int rescueDpi = Math.max(minAllowedDpi, minPaneEdge * 160 / TABLET_BREAKPOINT_DP);
                dpi = Math.min(dpi, rescueDpi);
            }
        }

        // Rule 2: Vertical minimum logical height protection for stacked splits and compact panes.
        // Games render directly to viewport pixels and commonly omit density from configChanges;
        // dropping density across pane heights triggers avoidable CONFIG_DENSITY activity recreations.
        if (!signals.isGame()) {
            int minHeightDp = base.height >= base.width ? FULL_PORTRAIT_MIN_HEIGHT_DP : FULL_LANDSCAPE_MIN_HEIGHT_DP;
            int minHeightFloorDpi = Math.max(120, Math.round(scaledNativeDpi * 0.75f));
            int heightProtectedDpi = Math.max(minHeightFloorDpi, base.height * 160 / minHeightDp);
            dpi = Math.min(dpi, heightProtectedDpi);
        }

        // Rule 3: Per-app user content scale.
        dpi = applyUserScale(dpi, base.width, profile.scale);
        return dpi == base.density ? base : CanvasSize.nativeDisplay(base.width, base.height, dpi);
    }

    /**
     * Some apps size controls with the physical phone density even when Android reports a
     * 360dp virtual display. Restore pixels and dpi together, keeping the actual pane aspect
     * and the planned logical viewport. The original object means no extra scaling.
     */
    static CanvasSize compactPhonePane(
            Plan plan, AppDisplayProfile profile, boolean multiPane, boolean nativeLocalCanvas,
            int paneWidth, int paneHeight, int deviceWidth, int deviceHeight,
            int displayDensity, int stableDensity) {
        return compactPhonePane(plan, profile, multiPane, nativeLocalCanvas,
                paneWidth, paneHeight, deviceWidth, deviceHeight, displayDensity, stableDensity, false);
    }

    static CanvasSize compactPhonePane(
            Plan plan, AppDisplayProfile profile, boolean multiPane, boolean nativeLocalCanvas,
            int paneWidth, int paneHeight, int deviceWidth, int deviceHeight,
            int displayDensity, int stableDensity, boolean isGame) {
        CanvasSize base = plan.canvas();
        if (isGame || !multiPane || !nativeLocalCanvas || (profile != null && !profile.isDefault())
                || plan.shape() != Shape.FULL_PANE || plan.tier() == AppCapabilityProfiler.Tier.SPECIAL_NATIVE
                || paneWidth <= 0 || paneHeight <= 0 || deviceWidth <= 0 || deviceHeight <= 0
                || paneWidth * 160L >= PHONE_WIDTH_DP * displayDensity
                || !RotationHysteresisPolicy.isCompactPhoneDisplay(
                        deviceWidth, deviceHeight, displayDensity / 160f, stableDensity / 160f)) {
            return base;
        }

        int targetDpi = clampDpi(displayDensity);
        int targetWidth = (int) Math.ceil(PHONE_WIDTH_DP * targetDpi / 320f) * 2;
        float scale = Math.min(targetWidth / (float) paneWidth,
                Math.min(MAX_PHONE_SCALE, 3200f / Math.max(paneWidth, paneHeight)));
        if (scale <= 1f) return base;
        int width = Math.round(paneWidth * scale / 2f) * 2;
        int height = Math.round(paneHeight * scale / 2f) * 2;
        if (width <= base.width || height < base.height) return base;
        // Preserve any stricter height protection already selected for a short pane.
        int dpi = Math.min(targetDpi, width * 160 / PHONE_WIDTH_DP);
        if (base.density < base.width * 160 / PHONE_WIDTH_DP) {
            dpi = Math.min(dpi, Math.round(base.density * width / (float) base.width));
        }
        return CanvasSize.nativeDisplay(width, height, clampDpi(dpi));
    }

    private static int applyUserScale(int dpi, int canvasWidth, AppDisplayProfile.Scale scale) {
        if (scale == null || scale == AppDisplayProfile.Scale.STANDARD) return clampDpi(dpi);
        int scaled = Math.round(dpi * scale.densityFactor);
        int maxForMinWidth = Math.max(100, canvasWidth * 160 / 320);
        return clampDpi(Math.min(scaled, maxForMinWidth));
    }

    static boolean shouldPromptExpandToFill(
            AppCapabilityProfiler.Tier tier,
            Shape shape,
            boolean hasExplicitUserProfile,
            StageLayout.Bounds outerPane,
            StageLayout.Bounds contentBounds) {
        if (hasExplicitUserProfile || tier != AppCapabilityProfiler.Tier.LOCKED_RESIZABLE) return false;
        if (shape != Shape.PORTRAIT_9_16 && shape != Shape.MODERATE_3_4) return false;
        if (outerPane == null || contentBounds == null) return false;
        float sideGap = Math.max(contentBounds.left - outerPane.left, outerPane.right - contentBounds.right);
        return sideGap >= 170f;
    }

    /**
     * Keeps an already-running virtual display's densityDpi stable across rotations, fullscreen
     * toggles, and layout reflows so Android does not dispatch {@code CONFIG_DENSITY} and destroy/
     * recreate activities that only handle orientation/screenSize/screenLayout changes.
     *
     * <p>Density is allowed to change when:
     * <ul>
     *   <li>the user explicitly updated the app's display profile (content scale/mode);</li>
     *   <li>keeping a higher previous density would crush a narrowed or shortened pane below the
     *       readability width floor ({@code 360dp}) or vertical logical height floor
     *       ({@code 520dp} portrait / {@code 380dp} landscape / {@code 560dp} portrait-compat),
     *       preserving normal phone landscape and stacked-split presentation;</li>
     *   <li>keeping a lower previous density on a phone ({@code sw < 600dp}) would push a
     *       phone-sized pane across the {@code sw600dp} tablet breakpoint (triggering unintended
     *       tablet layouts and tiny text); or</li>
     *   <li>keeping a lower previous density falls below the comfortable density corridor
     *       ({@code < 0.82x} of {@code planned.density}), except during tablet split-neighbor
     *       expansion where preserving the existing density avoids unnecessary relaunches.</li>
     * </ul>
     */
    static CanvasSize stabilizeDensity(
            CanvasSize planned,
            int previousDensity,
            boolean allowDensityChange,
            boolean preserveExpansionDensity,
            int deviceWidth,
            int deviceHeight,
            int displayDensity) {
        return stabilizeDensity(planned, previousDensity, allowDensityChange, preserveExpansionDensity,
                deviceWidth, deviceHeight, displayDensity, false);
    }

    static CanvasSize stabilizeDensity(
            CanvasSize planned,
            int previousDensity,
            boolean allowDensityChange,
            boolean preserveExpansionDensity,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean isGame) {
        if (planned == null || allowDensityChange || previousDensity < 100) return planned;
        int clampedPrevious = clampDpi(previousDensity);
        if (planned.density == clampedPrevious) return planned;
        if (isGame) {
            return planned.portraitCompatibility
                    ? CanvasSize.nativeDisplay(planned.width, planned.height, clampedPrevious).asPortraitCompatibility()
                    : CanvasSize.nativeDisplay(planned.width, planned.height, clampedPrevious);
        }
        if (clampedPrevious > planned.density) {
            int minHeightDp = planned.portraitCompatibility
                    ? PORTRAIT_WINDOW_SAFE_HEIGHT_DP
                    : (planned.height >= planned.width ? FULL_PORTRAIT_MIN_HEIGHT_DP : FULL_LANDSCAPE_MIN_HEIGHT_DP);
            if (planned.width * 160 / clampedPrevious < PHONE_WIDTH_DP
                    || planned.height * 160 / clampedPrevious < minHeightDp) {
                return planned;
            }
        } else {
            int deviceSmallestDp = deviceWidth > 0 && deviceHeight > 0 && displayDensity > 0
                    ? Math.min(deviceWidth, deviceHeight) * 160 / Math.max(100, displayDensity)
                    : 0;
            boolean phoneDevice = deviceSmallestDp > 0 && deviceSmallestDp < TABLET_BREAKPOINT_DP;
            int minPaneEdge = Math.min(planned.width, planned.height);
            int plannedSmallestDp = minPaneEdge * 160 / Math.max(100, planned.density);
            int previousSmallestDp = minPaneEdge * 160 / clampedPrevious;
            if (phoneDevice && plannedSmallestDp < TABLET_BREAKPOINT_DP && previousSmallestDp >= TABLET_BREAKPOINT_DP) {
                return planned;
            }
            boolean keepForTabletExpansion = preserveExpansionDensity && !phoneDevice;
            if (!keepForTabletExpansion && clampedPrevious < Math.round(planned.density * STABILIZE_MIN_DENSITY_RATIO)) {
                return planned;
            }
        }
        return planned.portraitCompatibility
                ? CanvasSize.nativeDisplay(planned.width, planned.height, clampedPrevious).asPortraitCompatibility()
                : CanvasSize.nativeDisplay(planned.width, planned.height, clampedPrevious);
    }

    static boolean canRetainAlignedDensity(CanvasSize size, int previous, int width, int height, int dpi) {
        return size != null && !size.portraitCompatibility && previous >= 100 && dpi > 0
                && width > 0 && height > 0 && Math.min(width, height) * 160L < TABLET_BREAKPOINT_DP * (long) dpi
                && Math.abs(size.density - previous) * 10L <= previous
                && size.width * 160L >= PHONE_WIDTH_DP * (long) previous
                && size.height * 160L >= (size.width > size.height
                        ? FULL_LANDSCAPE_MIN_HEIGHT_DP : FULL_PORTRAIT_MIN_HEIGHT_DP) * (long) previous;
    }

    private static int clampDpi(int dpi) {
        return Math.max(100, Math.min(640, dpi));
    }
}
