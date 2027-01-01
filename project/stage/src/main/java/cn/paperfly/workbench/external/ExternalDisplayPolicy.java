package cn.paperfly.workbench.external;

import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure Java policy for external monitor detection, desktop scaling, 4K canvas budgeting,
 * and companion mode selection. Independent of Android framework classes.
 */
public final class ExternalDisplayPolicy {
    /** Matches android.view.Display.DEFAULT_DISPLAY. */
    public static final int DEFAULT_DISPLAY_ID = 0;
    /** Matches android.view.Display.FLAG_PRIVATE. */
    public static final int FLAG_PRIVATE = 1 << 2;
    /** Matches android.view.Display.FLAG_PRESENTATION. */
    public static final int FLAG_PRESENTATION = 1 << 3;
    /** Name prefix used by LiveDisplay for OpenWorkbench's own app VirtualDisplays. */
    public static final String OWNED_VIRTUAL_DISPLAY_PREFIX = "OpenWorkbench ";
    /** Minimum usable external display dimensions in pixels. */
    public static final int MIN_DISPLAY_WIDTH = 320;
    public static final int MIN_DISPLAY_HEIGHT = 240;
    /** Default canvas long-edge cap for 4K+ external monitors to protect GPU/RAM bandwidth. */
    public static final int FOUR_K_CANVAS_MAX_EDGE = 2560;
    public static final int UNLIMITED_CANVAS_MAX_EDGE = 3840;
    /** Bounds and fine step for explicit global external display DPI overrides. */
    public static final int MIN_CUSTOM_DPI = 120;
    public static final int MAX_CUSTOM_DPI = 480;
    public static final int CUSTOM_DPI_STEP = 10;

    public record ScreenshotSize(int width, int height) {}

    /** Keep the corrected stage aspect, independently of the per-app canvas budget. */
    public static ScreenshotSize screenshotSize(int stageWidth, int stageHeight) {
        if (stageWidth <= 0 || stageHeight <= 0) throw new IllegalArgumentException("Invalid stage size");
        // At most one 4K UHD bitmap (~32 MiB), also bound extreme panoramic displays.
        double scale = Math.min(1d, Math.min(8192d / Math.max(stageWidth, stageHeight),
                Math.sqrt((3840d * 2160d) / ((long) stageWidth * stageHeight))));
        return new ScreenshotSize(Math.max(1, (int) (stageWidth * scale)),
                Math.max(1, (int) (stageHeight * scale)));
    }

    public enum Mode {
        MIRROR("mirror", "系统镜像"),
        EXTENDED("extended", "扩展大屏");

        public final String key;
        public final String label;

        Mode(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public static Mode fromKey(String key) {
            if (EXTENDED.key.equals(key)) return EXTENDED;
            return MIRROR;
        }
    }

    public enum DeckTab {
        TOUCHPAD("触控板"),
        KEYBOARD("键盘输入"),
        SHORTCUTS("快捷控制");

        public final String label;

        DeckTab(String label) {
            this.label = label;
        }
    }

    /** The stored value is the touchpad multiplier, independent of physical mouse speed. */
    public enum PointerSensitivity {
        FINE("精细", .85f),
        STANDARD("标准", 1.15f),
        FAST("灵敏", 1.55f);

        public final String label;
        public final float touchpad;

        PointerSensitivity(String label, float touchpad) {
            this.label = label;
            this.touchpad = touchpad;
        }

        public static PointerSensitivity fromTouchpad(float value) {
            // Keep both stored midpoints at Standard. Averaging 1.15f and 1.55f rounds below 1.35f.
            if (value < 1f) return FINE;
            if (value > 1.35f) return FAST;
            return STANDARD;
        }
    }

    public enum DisplayScale {
        COMPACT("compact", "小", 0.85f, 160),
        STANDARD("standard", "标准", 1.0f, 181),
        COMFORTABLE("comfortable", "大", 1.25f, 266),
        LARGE("large", "超大", 1.5f, 320);

        public final String key;
        public final String label;
        private final float factor;
        private final int fullHdDpi;

        DisplayScale(String key, String label, float factor, int fullHdDpi) {
            this.key = key;
            this.label = label;
            this.factor = factor;
            this.fullHdDpi = fullHdDpi;
        }

        public String optionLabel(boolean fullHd) {
            return label + " " + (fullHd ? Integer.toString(fullHdDpi) : Math.round(factor * 100) + "%");
        }

        public static DisplayScale fromKey(String key) {
            if (key != null) {
                for (DisplayScale scale : values()) {
                    if (scale.key.equals(key)) return scale;
                }
            }
            return STANDARD;
        }
    }

    /** Per-app density override applied on external displays (e.g. desktop Chrome vs portrait WeChat). */
    public enum AppScalePreset {
        AUTO("auto", "自动", 1.0f),
        DESKTOP("desktop", "桌面 80%", 0.80f),
        TABLET("tablet", "标准 100%", 1.0f),
        LARGE("large", "大字 125%", 1.25f),
        PHONE("phone", "手机 150%", 1.50f);

        public final String key;
        public final String label;
        public final float factor;

        AppScalePreset(String key, String label, float factor) {
            this.key = key;
            this.label = label;
            this.factor = factor;
        }

        public static AppScalePreset fromKey(String key) {
            if (key != null) {
                for (AppScalePreset preset : values()) {
                    if (preset.key.equals(key)) return preset;
                }
            }
            return AUTO;
        }
    }

    public static final String FOLLOW_PHONE_MODE_KEY = "follow";

    /** Resolves stored external default WorkspaceMode; null means follow the phone's current mode. */
    public static WorkspaceMode resolveExternalWorkspaceMode(String key) {
        if (FOLLOW_PHONE_MODE_KEY.equals(key)) return null;
        if (key == null || key.isEmpty()) return WorkspaceMode.PC_DESKTOP;
        try {
            return WorkspaceMode.valueOf(key);
        } catch (IllegalArgumentException ignored) {
            return WorkspaceMode.PC_DESKTOP;
        }
    }

    public static String workspaceModeKey(WorkspaceMode mode) {
        return mode == null ? FOLLOW_PHONE_MODE_KEY : mode.name();
    }

    public static final int APP_DPI_MIN = 100;
    public static final int APP_DPI_MAX = 640;
    public static final int APP_DPI_STEP = 10;

    public static int clampAppDpi(int dpi) {
        return Math.max(APP_DPI_MIN, Math.min(APP_DPI_MAX, dpi));
    }

    public static int snapAppDpi(int dpi) {
        int clamped = clampAppDpi(dpi);
        return clampAppDpi(Math.round(clamped / (float) APP_DPI_STEP) * APP_DPI_STEP);
    }

    public static int stepAppDpi(int currentDpi, int direction) {
        if (direction == 0) return clampAppDpi(currentDpi);
        return clampAppDpi(snapAppDpi(currentDpi) + Integer.signum(direction) * APP_DPI_STEP);
    }

    public static int applyAppScaleDpi(int baseDensityDpi, AppScalePreset preset) {
        int clampedBase = clampAppDpi(baseDensityDpi);
        if (preset == null || preset == AppScalePreset.AUTO) return clampedBase;
        return clampAppDpi(Math.round(clampedBase * preset.factor));
    }

    /** Exact per-app DPI overrides percentage presets when set within [APP_DPI_MIN, APP_DPI_MAX]. */
    public static int resolveAppDpi(int baseDensityDpi, int customDpi, AppScalePreset preset) {
        if (customDpi >= APP_DPI_MIN && customDpi <= APP_DPI_MAX) return customDpi;
        return applyAppScaleDpi(baseDensityDpi, preset);
    }

    public record ScaledCanvas(int width, int height, int density) {}

    private static final int LIVE_CANVAS_MIN_EDGE = 320;
    private static final long LIVE_CANVAS_MAX_UHD_PIXELS = 3840L * 2160L;

    /**
     * Scales canvas pixels inversely with the requested DPI change whenever live-display bounds
     * and session pixel budget permit, spilling any remaining ratio into VirtualDisplay density.
     * This keeps logical dp exact for standard Android apps while also scaling apps (such as
     * WeChat) that read Display-0 / Application density instead of the VirtualDisplay's densityDpi.
     */
    public static ScaledCanvas applyAppDpiCanvas(
            int baseWidth, int baseHeight, int baseDensityDpi,
            int customDpi, AppScalePreset preset,
            boolean allowPixelScale, int maxEdge, long maxPixels) {
        int clampedBase = clampAppDpi(baseDensityDpi);
        int targetDpi = resolveAppDpi(clampedBase, customDpi, preset);
        if (targetDpi == clampedBase) {
            return new ScaledCanvas(baseWidth, baseHeight, clampedBase);
        }
        if (!allowPixelScale || baseWidth < LIVE_CANVAS_MIN_EDGE || baseHeight < LIVE_CANVAS_MIN_EDGE) {
            return new ScaledCanvas(baseWidth, baseHeight, targetDpi);
        }
        float idealScale = clampedBase / (float) targetDpi;
        int edgeLimit = Math.min(UNLIMITED_CANVAS_MAX_EDGE, Math.max(LIVE_CANVAS_MIN_EDGE, maxEdge));
        int width;
        int height;
        if (idealScale > 1f) {
            int maxBaseEdge = Math.max(baseWidth, baseHeight);
            float maxScale = edgeLimit / (float) maxBaseEdge;
            if (edgeLimit > 3200) {
                float uhdAreaScale = (float) Math.sqrt(
                        (double) LIVE_CANVAS_MAX_UHD_PIXELS / Math.max(1d, (double) baseWidth * baseHeight));
                // Match CanvasSize.nativeScale: only edges beyond 3200px are bounded by UHD area.
                maxScale = Math.min(maxScale, Math.max(3200f / maxBaseEdge, uhdAreaScale));
            }
            if (maxPixels > 0L) {
                float budgetScale = (float) Math.sqrt(
                        (double) maxPixels / Math.max(1d, (double) baseWidth * baseHeight));
                maxScale = Math.min(maxScale, budgetScale);
            }
            float scale = Math.max(1f, Math.min(idealScale, maxScale));
            width = Math.max(LIVE_CANVAS_MIN_EDGE, (((int) Math.floor(baseWidth * scale)) / 2) * 2);
            height = Math.max(LIVE_CANVAS_MIN_EDGE, (((int) Math.floor(baseHeight * scale)) / 2) * 2);
            if (Math.max(width, height) > edgeLimit
                    || (Math.max(width, height) > 3200 && (long) width * height > LIVE_CANVAS_MAX_UHD_PIXELS)
                    || (maxPixels > 0L && (long) width * height > maxPixels && (long) baseWidth * baseHeight <= maxPixels)) {
                width = baseWidth;
                height = baseHeight;
            }
        } else {
            float minScale = Math.max(
                    LIVE_CANVAS_MIN_EDGE / (float) baseWidth,
                    LIVE_CANVAS_MIN_EDGE / (float) baseHeight);
            float scale = Math.min(1f, Math.max(idealScale, minScale));
            width = Math.min(baseWidth, Math.max(LIVE_CANVAS_MIN_EDGE,
                    (((int) Math.ceil(baseWidth * scale) + 1) / 2) * 2));
            height = Math.min(baseHeight, Math.max(LIVE_CANVAS_MIN_EDGE,
                    (((int) Math.ceil(baseHeight * scale) + 1) / 2) * 2));
        }
        double actualScale = Math.sqrt(((double) width * height) / Math.max(1d, (double) baseWidth * baseHeight));
        int effectiveDensity = clampAppDpi((int) Math.round(targetDpi * actualScale));
        return new ScaledCanvas(width, height, effectiveDensity);
    }

    public static float effectiveRefreshRate(DisplayInfo info, float fallbackRate) {
        if (info != null && info.refreshRate >= 24f && info.refreshRate <= 480f) {
            return info.refreshRate;
        }
        return fallbackRate > 0f ? fallbackRate : 0f;
    }

    public static String rateLabel(float hz) {
        if (!Float.isFinite(hz) || hz <= 0f) return "";
        return java.math.BigDecimal.valueOf(Math.round(hz * 100f), 2)
                .stripTrailingZeros().toPlainString() + " Hz";
    }

    private static String signalLabel(int width, int height, float hz) {
        String rate = rateLabel(hz);
        return width + "×" + height + (rate.isEmpty() ? "" : " · " + rate);
    }

    public enum AspectMode {
        AUTO("auto", "自动校正", 0f),
        SYSTEM("system", "系统原样", 0f),
        RATIO_16_9("16:9", "16:9", 16f / 9f),
        RATIO_16_10("16:10", "16:10", 16f / 10f),
        RATIO_21_9("21:9", "21:9", 21f / 9f),
        RATIO_3_2("3:2", "3:2", 3f / 2f);

        public final String key;
        public final String label;
        public final float targetRatio;

        AspectMode(String key, String label, float targetRatio) {
            this.key = key;
            this.label = label;
            this.targetRatio = targetRatio;
        }

        public static AspectMode fromKey(String key) {
            if (key != null) {
                for (AspectMode mode : values()) {
                    if (mode.key.equals(key)) return mode;
                }
            }
            return AUTO;
        }
    }

    /**
     * Distortion-free logical stage viewport mapped onto the external Presentation window.
     * When an OEM HDMI timing has non-square pixels or a monitor stretches a 16:9 signal onto
     * a 21:9/3:2 panel, the stage renders at stageWidth x stageHeight and scales to fill the
     * window so the final physical pixels on the monitor stay 1:1 square and edge-to-edge.
     */
    public static final class ViewportSpec {
        public final int stageWidth;
        public final int stageHeight;
        public final int windowWidth;
        public final int windowHeight;
        public final float scaleX;
        public final float scaleY;
        public final boolean compensated;

        public ViewportSpec(int stageWidth, int stageHeight, int windowWidth, int windowHeight,
                float scaleX, float scaleY, boolean compensated) {
            this.stageWidth = stageWidth;
            this.stageHeight = stageHeight;
            this.windowWidth = windowWidth;
            this.windowHeight = windowHeight;
            this.scaleX = scaleX;
            this.scaleY = scaleY;
            this.compensated = compensated;
        }
    }

    public static final class DisplayModeInfo {
        public final int modeId;
        public final int width;
        public final int height;
        public final float refreshRate;

        public DisplayModeInfo(int modeId, int width, int height, float refreshRate) {
            this.modeId = modeId;
            this.width = width;
            this.height = height;
            this.refreshRate = refreshRate;
        }

        public String label() {
            return signalLabel(width, height, refreshRate);
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof DisplayModeInfo)) return false;
            DisplayModeInfo that = (DisplayModeInfo) other;
            return modeId == that.modeId && width == that.width && height == that.height
                    && Float.compare(refreshRate, that.refreshRate) == 0;
        }

        @Override public int hashCode() {
            return Objects.hash(modeId, width, height, refreshRate);
        }
    }

    public static final class DisplayInfo {
        public final int displayId;
        public final String name;
        public final int width;
        public final int height;
        public final int signalWidth;
        public final int signalHeight;
        public final int nativeDensityDpi;
        public final float refreshRate;
        public final int activeModeId;
        public final int recommendedModeId;
        public final List<DisplayModeInfo> supportedModes;
        // Derived from the display snapshot, never from subsequent Presentation relayouts.
        final float panelRatio;

        public DisplayInfo(int displayId, String name, int width, int height,
                int nativeDensityDpi, float refreshRate) {
            this(displayId, name, width, height, width, height, nativeDensityDpi, refreshRate,
                    0, java.util.Collections.emptyList());
        }

        public DisplayInfo(int displayId, String name, int width, int height,
                int signalWidth, int signalHeight,
                int nativeDensityDpi, float refreshRate,
                int activeModeId, List<DisplayModeInfo> supportedModes) {
            this(displayId, name, width, height, signalWidth, signalHeight, nativeDensityDpi, refreshRate,
                    activeModeId, 0, supportedModes);
        }

        public DisplayInfo(int displayId, String name, int width, int height,
                int signalWidth, int signalHeight, int nativeDensityDpi, float refreshRate,
                int activeModeId, int recommendedModeId, List<DisplayModeInfo> supportedModes) {
            this(displayId, name, width, height, signalWidth, signalHeight, nativeDensityDpi, refreshRate,
                    activeModeId, recommendedModeId, supportedModes, 0f, 0f);
        }

        public DisplayInfo(int displayId, String name, int width, int height,
                int signalWidth, int signalHeight, int nativeDensityDpi, float refreshRate,
                int activeModeId, int recommendedModeId, List<DisplayModeInfo> supportedModes,
                float xdpi, float ydpi) {
            this(displayId, name, width, height, signalWidth, signalHeight, nativeDensityDpi, refreshRate,
                    activeModeId, recommendedModeId, supportedModes,
                    panelRatio(width, height, signalWidth, signalHeight, refreshRate, xdpi, ydpi, supportedModes));
        }

        private DisplayInfo(int displayId, String name, int width, int height,
                int signalWidth, int signalHeight, int nativeDensityDpi, float refreshRate,
                int activeModeId, int recommendedModeId, List<DisplayModeInfo> supportedModes,
                float panelRatio) {
            this.panelRatio = panelRatio;
            this.displayId = displayId;
            this.name = name == null ? "" : name;
            this.width = width;
            this.height = height;
            this.signalWidth = signalWidth > 0 ? signalWidth : width;
            this.signalHeight = signalHeight > 0 ? signalHeight : height;
            this.nativeDensityDpi = nativeDensityDpi;
            this.refreshRate = refreshRate;
            this.activeModeId = activeModeId;
            this.recommendedModeId = recommendedModeId;
            this.supportedModes = supportedModes == null
                    ? java.util.Collections.emptyList()
                    : java.util.Collections.unmodifiableList(supportedModes);
        }

        static DisplayInfo detected(int displayId, String name, int width, int height,
                int signalWidth, int signalHeight, int density, float refresh,
                int activeModeId, List<DisplayModeInfo> modes, float xdpi, float ydpi) {
            DisplayInfo info = new DisplayInfo(displayId, name, width, height, signalWidth, signalHeight,
                    density, refresh, activeModeId, 0, modes, xdpi, ydpi);
            if (matchesRatio(signalWidth, signalHeight, info.panelRatio)) return info;
            DisplayModeInfo chosen = chooseOutputMode(info, false);
            if (chosen == null || chosen.modeId == activeModeId) return info;
            return new DisplayInfo(displayId, name, width, height, signalWidth, signalHeight,
                    density, refresh, activeModeId, chosen.modeId, modes, info.panelRatio);
        }

        public DisplayInfo withWindowSize(int width, int height) {
            if (this.width == width && this.height == height) return this;
            return new DisplayInfo(displayId, name, width, height, signalWidth, signalHeight,
                    nativeDensityDpi, refreshRate, activeModeId, recommendedModeId, supportedModes, panelRatio);
        }

        /** Preserve an existing one-axis system correction on connection, including rotated displays. */
        public boolean hasAdjustedCanvas() {
            if (width <= 0 || height <= 0 || signalWidth <= 0 || signalHeight <= 0) return false;
            boolean rotated = (width > height) != (signalWidth > signalHeight);
            int w = rotated ? height : width, h = rotated ? width : height;
            return ((w > signalWidth && h == signalHeight) || (h > signalHeight && w == signalWidth))
                    && !matchesRatio(w, h, signalWidth / (float) signalHeight);
        }

        public boolean hasAnisotropicSignal() {
            if (width <= 0 || height <= 0 || signalWidth <= 0 || signalHeight <= 0) return false;
            float logicalRatio = width / (float) height;
            float signalRatio = (width > height) == (signalWidth > signalHeight)
                    ? signalWidth / (float) signalHeight : signalHeight / (float) signalWidth;
            return Math.abs(logicalRatio - signalRatio) / logicalRatio > 0.04f;
        }

        public String signalLabel() {
            return ExternalDisplayPolicy.signalLabel(signalWidth, signalHeight, refreshRate);
        }

        public String summary() { return signalLabel(); }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof DisplayInfo)) return false;
            DisplayInfo that = (DisplayInfo) other;
            return displayId == that.displayId && width == that.width && height == that.height
                    && signalWidth == that.signalWidth && signalHeight == that.signalHeight
                    && nativeDensityDpi == that.nativeDensityDpi
                    && activeModeId == that.activeModeId
                    && recommendedModeId == that.recommendedModeId
                    && Float.compare(panelRatio, that.panelRatio) == 0
                    && Float.compare(refreshRate, that.refreshRate) == 0
                    && Objects.equals(name, that.name)
                    && Objects.equals(supportedModes, that.supportedModes);
        }

        @Override public int hashCode() {
            return Objects.hash(displayId, name, width, height, signalWidth, signalHeight,
                    nativeDensityDpi, refreshRate, activeModeId, recommendedModeId, supportedModes, panelRatio);
        }
    }

    /**
     * Computes the stage dimensions and Presentation container scale that keep circles round
     * across square-pixel monitors, OEM anisotropy-corrected timings, and stretched ultrawide panels.
     */
    public static ViewportSpec computeViewport(int windowWidth, int windowHeight,
            int signalWidth, int signalHeight, AspectMode mode) {
        int winW = Math.max(1, windowWidth);
        int winH = Math.max(1, windowHeight);
        int sigW = signalWidth > 0 ? signalWidth : winW;
        int sigH = signalHeight > 0 ? signalHeight : winH;
        // Display.Mode uses the natural orientation. The Presentation has already been rotated.
        if ((winW > winH) != (sigW > sigH)) {
            int swap = sigW;
            sigW = sigH;
            sigH = swap;
        }
        AspectMode chosen = mode == null ? AspectMode.AUTO : mode;

        if (chosen == AspectMode.SYSTEM) {
            return new ViewportSpec(winW, winH, winW, winH, 1f, 1f, false);
        }
        if (chosen == AspectMode.AUTO) {
            float winRatio = winW / (float) winH;
            float sigRatio = sigW / (float) sigH;
            if (Math.abs(winRatio - sigRatio) / winRatio <= 0.04f) {
                return new ViewportSpec(winW, winH, winW, winH, 1f, 1f, false);
            }
            // Cancel OEM anisotropy squish (logicalFrame -> physicalFrame) so physical 1:1 pixels
            // stay undistorted on monitors that display the HDMI signal at its native aspect.
            int stageW = Math.max(MIN_DISPLAY_WIDTH, (sigW / 2) * 2);
            int stageH = Math.max(MIN_DISPLAY_HEIGHT, (sigH / 2) * 2);
            return new ViewportSpec(stageW, stageH, winW, winH,
                    winW / (float) stageW, winH / (float) stageH, true);
        }

        float targetRatio = chosen.targetRatio;
        if (winH > winW && targetRatio > 1f) targetRatio = 1f / targetRatio;
        int maxStageEdge = 3840;
        int stageH = winH;
        int stageW = Math.round(stageH * targetRatio);
        int longest = Math.max(stageW, stageH);
        if (longest > maxStageEdge) {
            float down = maxStageEdge / (float) longest;
            stageW = Math.round(stageW * down);
            stageH = Math.round(stageH * down);
        }
        stageW = Math.max(MIN_DISPLAY_WIDTH, (stageW / 2) * 2);
        stageH = Math.max(MIN_DISPLAY_HEIGHT, (stageH / 2) * 2);
        float sx = winW / (float) stageW;
        float sy = winH / (float) stageH;
        boolean compensated = Math.abs(sx - sy) > 0.01f || stageW != winW || stageH != winH;
        return new ViewportSpec(stageW, stageH, winW, winH, sx, sy, compensated);
    }

    private static boolean matchesRatio(int width, int height, float ratio) {
        return height > 0 && ratio > 0f && Math.abs(width / (float) height - ratio) <= 0.045f * ratio;
    }

    static boolean usable(DisplayModeInfo mode) {
        return mode != null && mode.modeId > 0 && mode.width >= MIN_DISPLAY_WIDTH
                && mode.height >= MIN_DISPLAY_HEIGHT && mode.refreshRate >= 23f && mode.refreshRate <= 480f;
    }

    /**
     * Some devices expose the corrected dimensions as real metrics. Others leave those
     * dimensions equal to the HDMI timing but report the panel size through non-square
     * pixel densities. Only trust a DPI correction corroborated by the mode table.
     */
    private static float panelRatio(int width, int height, int signalWidth, int signalHeight,
            float refresh, float xdpi, float ydpi, List<DisplayModeInfo> modes) {
        if (signalWidth <= 0 || signalHeight <= 0) return height > 0 ? width / (float) height : 0f;
        float signal = signalWidth / (float) signalHeight;
        if (width > 0 && height > 0) {
            // Mode dimensions are in natural orientation, real metrics can be rotated.
            float logical = (width > height) == (signalWidth > signalHeight)
                    ? width / (float) height : height / (float) width;
            if (!matchesRatio(signalWidth, signalHeight, logical)) return logical;
        }
        if (modes == null) return signal;
        float correction = ydpi / xdpi;
        if (xdpi > 0f && correction >= 0.5f && correction <= 2f) {
            float physical = signal * correction;
            if (!matchesRatio(signalWidth, signalHeight, physical) && hasSquareTiming(modes, physical)) {
                return physical;
            }
        }
        // Some ROMs mask both DPI axes. Require an odd-axis derivative of this timing
        // AND an independent square-pixel output of the same aspect before switching.
        for (DisplayModeInfo mode : modes) {
            if (usable(mode) && isOddCorrection(mode, signalWidth, signalHeight, refresh)) {
                float ratio = mode.width / (float) mode.height;
                if (hasSquareTiming(modes, ratio)) return ratio;
            }
        }
        return signal;
    }

    private static boolean hasSquareTiming(List<DisplayModeInfo> modes, float ratio) {
        for (DisplayModeInfo m : modes) {
            if (usable(m) && ((m.width | m.height) & 1) == 0
                    && matchesRatio(m.width, m.height, ratio)) return true;
        }
        return false;
    }

    private static boolean isOddCorrection(DisplayModeInfo mode, int width, int height, float refresh) {
        if (Math.abs(refresh - mode.refreshRate) >= 0.01f || ((width | height) & 1) != 0) return false;
        boolean expandsOneAxis = (mode.width % 2 != 0 && mode.width > width && mode.height == height)
                || (mode.height % 2 != 0 && mode.height > height && mode.width == width);
        return expandsOneAxis && !matchesRatio(width, height, mode.width / (float) mode.height);
    }

    // Android can advertise a second logical width/height for the same physical timing.
    // Choosing it would retain the black bars. Exclude derivatives even after the physical
    // output has changed and their parent timing is no longer active.
    private static boolean correctedSibling(DisplayInfo info, DisplayModeInfo mode) {
        if (mode.modeId == info.activeModeId) return false;
        if (((mode.width | mode.height) & 1) != 0) {
            for (DisplayModeInfo parent : info.supportedModes) {
                if (usable(parent) && isOddCorrection(mode, parent.width, parent.height, parent.refreshRate)) {
                    return true;
                }
            }
        }
        boolean rotated = (info.width > info.height) != (info.signalWidth > info.signalHeight);
        return info.hasAnisotropicSignal() && Math.abs(mode.refreshRate - info.refreshRate) < 0.01f
                && mode.width == (rotated ? info.height : info.width)
                && mode.height == (rotated ? info.width : info.height)
                && (mode.width == info.signalWidth || mode.height == info.signalHeight)
                && matchesRatio(mode.width, mode.height, info.panelRatio);
    }

    /** Valid manual timings, ordered by pixel count and refresh, one entry per visible label. */
    public static List<DisplayModeInfo> outputModes(DisplayInfo info) {
        if (info == null || info.supportedModes.isEmpty()) return Collections.emptyList();
        List<DisplayModeInfo> modes = new ArrayList<>();
        for (DisplayModeInfo mode : info.supportedModes) {
            if (usable(mode) && !correctedSibling(info, mode)) modes.add(mode);
        }
        modes.sort(Comparator.<DisplayModeInfo>comparingLong(m -> (long) m.width * m.height).reversed()
                .thenComparingInt(m -> -m.width)
                .thenComparingDouble(m -> -m.refreshRate)
                .thenComparingInt(m -> m.modeId));
        for (int i = modes.size() - 1; i > 0; i--) {
            DisplayModeInfo a = modes.get(i - 1), b = modes.get(i);
            if (a.width == b.width && a.height == b.height
                    && Math.abs(a.refreshRate - b.refreshRate) < 0.01f) {
                if (b.modeId == info.activeModeId) modes.set(i - 1, b);
                modes.remove(i);
            }
        }
        return Collections.unmodifiableList(modes);
    }

    /**
     * Automatic keeps the negotiated native resolution unless there is evidence of a
     * mismatched panel aspect. High refresh can trade resolution for Hz within that
     * aspect, but never drops below Full HD when a Full HD or better mode exists.
     */
    public static DisplayModeInfo chooseOutputMode(DisplayInfo info, boolean preferRefresh) {
        if (info == null) return null;
        boolean correctAspect = !matchesRatio(info.signalWidth, info.signalHeight, info.panelRatio);
        DisplayModeInfo best = null;
        for (DisplayModeInfo mode : outputModes(info)) {
            if (!matchesRatio(mode.width, mode.height, info.panelRatio)) continue;
            if (!correctAspect && !preferRefresh
                    && (mode.width != info.signalWidth || mode.height != info.signalHeight)) continue;
            // Already sorted by area, then Hz. Keep the larger mode on a refresh tie.
            if (best == null) best = mode;
            if (!preferRefresh) break;
            if (Math.min(best.width, best.height) >= 1080 && Math.min(mode.width, mode.height) < 1080) continue;
            if (Math.round(mode.refreshRate) > Math.round(best.refreshRate)) best = mode;
        }
        return best;
    }

    /** Legacy geometry-only call. A zero mode ID means no aspect correction is needed. */
    public static int chooseSquarePixelMode(int activeModeId, int activeModeWidth, int activeModeHeight,
            int realWidth, int realHeight, List<DisplayModeInfo> supportedModes) {
        if (activeModeWidth <= 0 || activeModeHeight <= 0 || realWidth <= 0 || realHeight <= 0) return 0;
        if (supportedModes == null || supportedModes.isEmpty()) return 0;
        float refresh = 0f;
        for (DisplayModeInfo mode : supportedModes) {
            if (usable(mode) && mode.modeId == activeModeId) {
                refresh = mode.refreshRate;
                break;
            }
        }
        return DisplayInfo.detected(0, "", realWidth, realHeight, activeModeWidth, activeModeHeight,
                0, refresh, activeModeId, supportedModes, 0f, 0f).recommendedModeId;
    }

    private ExternalDisplayPolicy() {}

    /**
     * Strictly accepts only non-default, non-private presentation displays that do not belong
     * to OpenWorkbench's own app VirtualDisplays.
     */
    public static boolean isCandidateDisplay(int displayId, String name, int flags,
            int width, int height, boolean activeState, Set<Integer> ownedDisplayIds) {
        if (displayId <= DEFAULT_DISPLAY_ID || !activeState) return false;
        if (width < MIN_DISPLAY_WIDTH || height < MIN_DISPLAY_HEIGHT) return false;
        if ((flags & FLAG_PRESENTATION) == 0) return false;
        if ((flags & FLAG_PRIVATE) != 0) return false;
        if (name != null && name.startsWith(OWNED_VIRTUAL_DISPLAY_PREFIX)) return false;
        if (ownedDisplayIds != null && ownedDisplayIds.contains(displayId)) return false;
        return true;
    }

    /**
     * Picks the preferred connected external monitor: keeps the previously active monitor if still
     * present, otherwise selects the highest-pixel-count candidate (breaking ties by lower displayId).
     */
    public static DisplayInfo choosePreferredDisplay(List<DisplayInfo> candidates, int preferredDisplayId) {
        if (candidates == null || candidates.isEmpty()) return null;
        if (preferredDisplayId > DEFAULT_DISPLAY_ID) {
            for (DisplayInfo info : candidates) {
                if (info != null && info.displayId == preferredDisplayId) return info;
            }
        }
        DisplayInfo best = null;
        long bestArea = -1L;
        for (DisplayInfo info : candidates) {
            if (info == null) continue;
            long area = (long) info.width * info.height;
            if (best == null || area > bestArea || (area == bestArea && info.displayId < best.displayId)) {
                best = info;
                bestArea = area;
            }
        }
        return best;
    }

    public static boolean isFullHdViewport(int width, int height) {
        return Math.max(width, height) == 1920 && Math.min(width, height) == 1080;
    }

    /** 0 means automatic (follow DisplayScale preset); positive values clamp to [MIN_CUSTOM_DPI, MAX_CUSTOM_DPI]. */
    public static int clampCustomDpi(int dpi) {
        if (dpi <= 0) return 0;
        return Math.max(MIN_CUSTOM_DPI, Math.min(MAX_CUSTOM_DPI, dpi));
    }

    /** Steps DPI by an exact delta while clamping within [MIN_CUSTOM_DPI, MAX_CUSTOM_DPI]. */
    public static int stepCustomDpi(int currentDpi, int delta) {
        int clamped = Math.max(MIN_CUSTOM_DPI, Math.min(MAX_CUSTOM_DPI, currentDpi));
        if (delta == 0) return clamped;
        return Math.max(MIN_CUSTOM_DPI, Math.min(MAX_CUSTOM_DPI, clamped + delta));
    }

    public static int customDpiSliderMax() {
        return (MAX_CUSTOM_DPI - MIN_CUSTOM_DPI) / CUSTOM_DPI_STEP;
    }

    public static int customDpiToProgress(int dpi) {
        int clamped = Math.max(MIN_CUSTOM_DPI, Math.min(MAX_CUSTOM_DPI, dpi));
        return Math.max(0, Math.min(customDpiSliderMax(),
                Math.round((clamped - MIN_CUSTOM_DPI) / (float) CUSTOM_DPI_STEP)));
    }

    public static int customDpiFromProgress(int progress) {
        int clamped = Math.max(0, Math.min(customDpiSliderMax(), progress));
        return clampCustomDpi(MIN_CUSTOM_DPI + clamped * CUSTOM_DPI_STEP);
    }

    public static int defaultDensityDpi(int width, int height) {
        return effectiveDensityDpi(width, height, 160, DisplayScale.STANDARD);
    }

    /** Resolution-aware one-tap global DPI presets, including lower desktop densities and the standard default. */
    public static int[] quickDpiOptions(int width, int height) {
        if (isFullHdViewport(width, height)) {
            return new int[] { 120, 140, 160, 181, 240 };
        }
        int maxEdge = Math.max(Math.max(1, width), Math.max(1, height));
        int minEdge = Math.min(Math.max(1, width), Math.max(1, height));
        if (maxEdge <= 1366 && minEdge <= 800) {
            return new int[] { 120, 140, 160, 200, 240 };
        }
        if (maxEdge <= 2048 && minEdge <= 1200) {
            return new int[] { 120, 160, 181, 213, 266 };
        }
        if (maxEdge <= 3500 && minEdge <= 1650) {
            return new int[] { 160, 200, 240, 280, 320 };
        }
        return new int[] { 200, 240, 280, 320, 384 };
    }

    /** Use the corrected stage dimensions, honoring any explicit custom global DPI override. */
    public static int effectiveDensityDpi(int width, int height, int nativeDensityDpi,
            DisplayScale scale, int customDpi) {
        int explicit = clampCustomDpi(customDpi);
        if (explicit > 0) return explicit;
        return effectiveDensityDpi(width, height, nativeDensityDpi, scale);
    }

    /** Use the corrected stage dimensions, including for rotated external displays. */
    public static int effectiveDensityDpi(int width, int height, int nativeDensityDpi, DisplayScale scale) {
        DisplayScale chosen = scale == null ? DisplayScale.STANDARD : scale;
        // Full HD has independently tuned steps. Keep its two larger presets at their old densities.
        if (isFullHdViewport(width, height)) return chosen.fullHdDpi;
        int maxEdge = Math.max(Math.max(1, width), Math.max(1, height));
        int minEdge = Math.min(Math.max(1, width), Math.max(1, height));
        int baseDpi;
        if (maxEdge <= 1366 && minEdge <= 800) {
            baseDpi = 160;
        } else if (maxEdge <= 2048 && minEdge <= 1200) {
            baseDpi = 213;
        } else if (maxEdge <= 2880 && minEdge <= 1650) {
            baseDpi = 280;
        } else if (maxEdge <= 3500 && minEdge <= 1650) {
            // Ultrawide 3440x1440 matches 2K vertical height.
            baseDpi = 280;
        } else {
            // 4K (3840x2160) and above.
            baseDpi = 384;
        }
        int scaled = Math.round(baseDpi * chosen.factor);
        return Math.max(160, Math.min(480, scaled));
    }

    /**
     * Caps per-app VirtualDisplay canvas long edge on 4K+ monitors when memory protection is on,
     * while keeping 1080p/2K monitors at full 1:1 native pixel crispness.
     */
    public static int canvasMaxEdge(int displayWidth, int displayHeight, boolean capFourKCanvas) {
        int maxEdge = Math.max(Math.max(1, displayWidth), Math.max(1, displayHeight));
        if (capFourKCanvas && maxEdge > FOUR_K_CANVAS_MAX_EDGE) {
            return FOUR_K_CANVAS_MAX_EDGE;
        }
        return Math.min(UNLIMITED_CANVAS_MAX_EDGE, maxEdge);
    }

    public static boolean isFourKOrHigher(int width, int height) {
        return Math.max(width, height) > FOUR_K_CANVAS_MAX_EDGE
                && Math.min(width, height) > 1650;
    }

    public static String aspectLabel(int width, int height) {
        if (width <= 0 || height <= 0) return "";
        float ratio = Math.max(width, height) / (float) Math.min(width, height);
        boolean portrait = height > width;
        String landscape;
        if (Math.abs(ratio - 16f / 9f) < 0.06f) landscape = "16:9";
        else if (Math.abs(ratio - 16f / 10f) < 0.05f) landscape = "16:10";
        else if (Math.abs(ratio - 21f / 9f) < 0.10f) landscape = "21:9";
        else if (Math.abs(ratio - 32f / 9f) < 0.12f) landscape = "32:9";
        else if (Math.abs(ratio - 3f / 2f) < 0.05f) landscape = "3:2";
        else if (Math.abs(ratio - 4f / 3f) < 0.05f) landscape = "4:3";
        else {
            int g = gcd(width, height);
            int rw = width / g;
            int rh = height / g;
            if (rw <= 32 && rh <= 32) return rw + ":" + rh;
            return String.format(java.util.Locale.ROOT, "%.2f:1", width / (float) height);
        }
        if (!portrait) return landscape;
        int colon = landscape.indexOf(':');
        return landscape.substring(colon + 1) + ":" + landscape.substring(0, colon);
    }

    private static int gcd(int a, int b) {
        int x = Math.abs(a), y = Math.abs(b);
        while (y != 0) {
            int t = x % y;
            x = y;
            y = t;
        }
        return Math.max(1, x);
    }
}
