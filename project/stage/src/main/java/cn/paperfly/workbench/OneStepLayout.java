package cn.paperfly.workbench;

import cn.paperfly.workbench.model.MenuPreferences;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java scene geometry for OneStep Craft (0dp pure square windows + 2dp precision dark seams):
 * - Machined single-row top rail on landscape (46dp tablet / 42dp phone) so live apps own 90%+ height;
 *   compact two-row machined rail + recessed icon track on portrait (78dp phone / 84dp tablet).
 * - Aspect-locked side column: w_side / h_side == w_primary / h_primary so swapping any side mini-window
 *   into the primary area preserves exact aspect ratio with zero letterboxing, zero cropping, zero resize.
 * - Continuous openProgress (0 = collapsed fullscreen primary with side-edge handle, 1 = full OneStep view).
 */
final class OneStepLayout {
    static final int MIN_SIDE_SLOTS = MenuPreferences.MIN_ONE_STEP_SLOTS;
    static final int MAX_SIDE_SLOTS = MenuPreferences.MAX_ONE_STEP_SLOTS;
    static final int DEFAULT_SIDE_SLOTS = MIN_SIDE_SLOTS;
    static final int SLOT_GAP_DP = 2;

    enum FormFactor {
        TABLET_LANDSCAPE(46, true, 5, 28),
        TABLET_PORTRAIT(84, false, 5, 30),
        PHONE_PORTRAIT(78, false, 4, 28),
        PHONE_LANDSCAPE(42, true, 4, 24);

        final int headerHeightDp;
        final boolean compactHeader;
        final int maxSideSlots;
        final int launcherIconSizeDp;

        FormFactor(int headerHeightDp, boolean compactHeader, int maxSideSlots, int launcherIconSizeDp) {
            this.headerHeightDp = headerHeightDp;
            this.compactHeader = compactHeader;
            this.maxSideSlots = maxSideSlots;
            this.launcherIconSizeDp = launcherIconSizeDp;
        }
    }

    private static final int CORNER_TRIGGER_SIZE_DP = 56;
    private static final int GESTURE_EXCLUSION_HEIGHT_DP = 196;
    private static final int EDGE_HANDLE_TOUCH_W_DP = 24;
    private static final int EDGE_HANDLE_TOUCH_H_DP = 56;
    private static final float EDGE_HANDLE_TOP_FRACTION = 0.30f;

    private final int width;
    private final int height;
    private final float density;
    private final boolean fullscreen;
    private final boolean sideLeft;
    private final int sideSlotCount;
    private final float dockInsetPx;
    private final FormFactor formFactor;

    private final int headerInset;
    private final StageLayout.Bounds header;
    private final StageLayout.Bounds video;
    private final int videoInset;
    private final StageLayout.Bounds primary;
    private final StageLayout.Bounds sideColumn;
    private final StageLayout.Bounds edgeHandle;
    private final List<StageLayout.Bounds> sideSlots;
    private final List<StageLayout.Bounds> gestureExclusions;
    private final List<StageLayout.Bounds> collapsedGestureExclusions;

    OneStepLayout(int width, int height, float density, boolean fullscreen, boolean sideLeft,
            int sideSlotCount, float dockInsetPx) {
        this(width, height, density, fullscreen, sideLeft, sideSlotCount, dockInsetPx, 0f);
    }

    OneStepLayout(int width, int height, float density, boolean fullscreen, boolean sideLeft,
            int sideSlotCount, float dockInsetPx, float videoRatio) {
        this(width, height, density, fullscreen, sideLeft, sideSlotCount, dockInsetPx, videoRatio, 0);
    }

    OneStepLayout(int width, int height, float density, boolean fullscreen, boolean sideLeft,
            int sideSlotCount, float dockInsetPx, float videoRatio, int cutoutTop) {
        if (width < 0 || height < 0 || density <= 0 || !Float.isFinite(density)) {
            throw new IllegalArgumentException("Invalid scene dimensions");
        }
        this.width = width;
        this.height = height;
        this.density = density;
        this.fullscreen = fullscreen;
        this.sideLeft = sideLeft;
        this.formFactor = resolveFormFactor(width, height, density);
        this.sideSlotCount = clampSideSlotCount(sideSlotCount, this.formFactor);
        this.dockInsetPx = dockInsetPx;

        // The normal scene already excludes any top camera. Keep the full-bleed material
        // behind the cutout, with both rows of interactive controls below it.
        headerInset = fullscreen ? Math.max(0, Math.min(height, cutoutTop)) : 0;
        int headerH = headerInset + Math.min(height - headerInset, dp(formFactor.headerHeightDp));
        this.header = new StageLayout.Bounds(0, 0, width, headerH);

        float dock = fullscreen || !Float.isFinite(dockInsetPx) ? 0 : Math.max(0, dockInsetPx);
        int videoH = videoHeight(videoRatio);
        videoInset = videoH == 0 ? 0 : videoH + dp(OneStepVideo.BAR_DP);
        video = new StageLayout.Bounds(0, headerH, width, headerH + videoH);
        float contentTop = headerH + videoInset;
        float contentBottom = Math.max(contentTop, height - dock);
        int gap = Math.max(1, dp(SLOT_GAP_DP));

        float totalSlotH = Math.max(0f, contentBottom - contentTop);
        float totalGaps = gap * Math.max(0, this.sideSlotCount - 1);
        float eachH = this.sideSlotCount > 0 ? Math.max(0f, (totalSlotH - totalGaps) / this.sideSlotCount) : 0f;

        // Solve w_side / eachH == w_primary / totalSlotH with w_primary + gap + w_side == width.
        // Keep the exact aspect-locked width without arbitrary min/max clamps so primary<->side swaps
        // never suffer letterboxing, cropping, or distortion on narrow or ultrawide screens.
        float r = totalSlotH > 0f ? (eachH / totalSlotH) : (1f / Math.max(1, this.sideSlotCount));
        int usableW = Math.max(0, width - gap);
        int sideW = Math.min(usableW, Math.max(0, Math.round(usableW * r / (1f + r))));
        // Native buffers round down to even pixels. Keep any spare column inside the side rail.
        if (formFactor == FormFactor.PHONE_LANDSCAPE && (usableW - sideW) % 2 != 0) sideW++;

        if (sideLeft) {
            this.sideColumn = new StageLayout.Bounds(0, contentTop, sideW, contentBottom);
            float mainLeft = Math.min(width, sideW + gap);
            this.primary = new StageLayout.Bounds(mainLeft, contentTop, width, contentBottom);
        } else {
            float sideLeftX = Math.max(0, width - sideW);
            float mainRight = Math.max(0, sideLeftX - gap);
            this.primary = new StageLayout.Bounds(0, contentTop, mainRight, contentBottom);
            this.sideColumn = new StageLayout.Bounds(sideLeftX, contentTop, width, contentBottom);
        }

        List<StageLayout.Bounds> slots = new ArrayList<>(this.sideSlotCount);
        for (int i = 0; i < this.sideSlotCount; i++) {
            float top = contentTop + i * (eachH + gap);
            float bottom = (i == this.sideSlotCount - 1) ? contentBottom : Math.min(contentBottom, top + eachH);
            slots.add(new StageLayout.Bounds(sideColumn.left, top, sideColumn.right, Math.max(top, bottom)));
        }
        this.sideSlots = Collections.unmodifiableList(slots);

        int handleW = Math.min(width, dp(EDGE_HANDLE_TOUCH_W_DP));
        int handleH = Math.min(height, dp(EDGE_HANDLE_TOUCH_H_DP));
        float handleTop = Math.max(0f, Math.min(Math.max(0f, height - handleH), height * EDGE_HANDLE_TOP_FRACTION));
        if (handleW > 0 && handleH > 0) {
            this.edgeHandle = sideLeft
                    ? new StageLayout.Bounds(0, handleTop, handleW, handleTop + handleH)
                    : new StageLayout.Bounds(width - handleW, handleTop, width, handleTop + handleH);
        } else {
            this.edgeHandle = new StageLayout.Bounds(0, 0, 0, 0);
        }

        List<StageLayout.Bounds> exclusions = new ArrayList<>(1);
        addGestureExclusion(exclusions, sideColumn);
        this.gestureExclusions = Collections.unmodifiableList(exclusions);

        List<StageLayout.Bounds> collapsedExclusions = new ArrayList<>(1);
        addGestureExclusion(collapsedExclusions, edgeHandle);
        this.collapsedGestureExclusions = Collections.unmodifiableList(collapsedExclusions);
    }

    static int clampSideSlotCount(int count) {
        return Math.max(MIN_SIDE_SLOTS, Math.min(MAX_SIDE_SLOTS, count));
    }

    static int clampSideSlotCount(int count, FormFactor formFactor) {
        int max = formFactor == null ? MAX_SIDE_SLOTS : formFactor.maxSideSlots;
        return Math.max(MIN_SIDE_SLOTS, Math.min(max, count));
    }

    static String ratioSummary(int sideSlots) {
        int n = clampSideSlotCount(sideSlots);
        int sidePct = Math.round(100f / (n + 1));
        int mainPct = 100 - sidePct;
        return mainPct + ":" + sidePct;
    }

    private static FormFactor resolveFormFactor(int width, int height, float density) {
        if (StageLayout.isPhoneLandscape(width, height, density)) return FormFactor.PHONE_LANDSCAPE;
        if (height > width) {
            return width / density < StageLayout.PHONE_TOP_RAIL_MAX_WIDTH_DP
                    ? FormFactor.PHONE_PORTRAIT : FormFactor.TABLET_PORTRAIT;
        }
        return FormFactor.TABLET_LANDSCAPE;
    }

    private void addGestureExclusion(List<StageLayout.Bounds> exclusions, StageLayout.Bounds region) {
        float maxH = Math.min(region.height(), dp(GESTURE_EXCLUSION_HEIGHT_DP));
        if (maxH <= 0 || region.width() <= 0) return;
        float top = region.top + Math.round((region.height() - maxH) * 0.5f);
        float bottom = Math.min(region.bottom, top + maxH);
        if (bottom > top) exclusions.add(new StageLayout.Bounds(region.left, top, region.right, bottom));
    }

    private int dp(int value) { return Math.round(value * density); }

    FormFactor formFactor() { return formFactor; }
    boolean compactHeader() { return formFactor.compactHeader; }
    boolean sideLeft() { return sideLeft; }
    boolean fullscreen() { return fullscreen; }
    int sideSlotCount() { return sideSlotCount; }
    int maxSideSlots() { return formFactor.maxSideSlots; }
    int launcherIconSizePx() { return dp(formFactor.launcherIconSizeDp); }

    boolean matches(int width, int height, float density, boolean fullscreen, boolean sideLeft,
            int sideSlotCount, float dockInsetPx, int cutoutTop) {
        FormFactor nextForm = resolveFormFactor(width, height, density);
        return this.width == width && this.height == height && this.density == density
                && this.fullscreen == fullscreen && this.sideLeft == sideLeft
                && headerInset == (fullscreen ? Math.max(0, Math.min(height, cutoutTop)) : 0)
                && this.sideSlotCount == clampSideSlotCount(sideSlotCount, nextForm)
                && Float.compare(this.dockInsetPx, dockInsetPx) == 0;
    }

    int headerInset() { return headerInset; }
    StageLayout.Bounds headerBounds() { return header; }
    StageLayout.Bounds videoBounds(float progress) {
        if (progress >= 1f) return video;
        float y = header.bottom * clamp01(progress);
        return new StageLayout.Bounds(0, y, width, y + video.height());
    }

    int videoHeight(float ratio) {
        int dock = fullscreen || !Float.isFinite(dockInsetPx) ? 0 : Math.max(0, Math.round(dockInsetPx));
        return OneStepVideo.height(width, Math.round(height - header.bottom) - dock, density, ratio);
    }

    float toggledVideoRatio() {
        int expanded = videoHeight(9f / 16);
        int compact = videoHeight(expanded * .6f / Math.max(1, width));
        int next = video.height() > (expanded + compact) * .5f ? compact : expanded;
        return (float) next / Math.max(1, width);
    }

    StageLayout.Bounds primaryBounds() { return primary; }
    StageLayout.Bounds primaryCanvasBounds() { return primary; }
    StageLayout.Bounds sideColumnBounds() { return sideColumn; }
    StageLayout.Bounds edgeHandleBounds() { return edgeHandle; }
    List<StageLayout.Bounds> sideSlotBounds() { return sideSlots; }

    StageLayout.Bounds sideSlotBounds(int index) {
        if (sideSlots.isEmpty()) return sideColumn;
        int clamped = Math.max(0, Math.min(sideSlots.size() - 1, index));
        return sideSlots.get(clamped);
    }

    /** Full-scene primary bounds when OneStep header/side view is collapsed (openProgress == 0). */
    StageLayout.Bounds collapsedPrimaryBounds() {
        float dock = fullscreen || !Float.isFinite(dockInsetPx) ? 0 : Math.max(0, dockInsetPx);
        return new StageLayout.Bounds(0, videoInset, width, Math.max(videoInset, height - dock));
    }

    /**
     * Smoothly interpolates primary window bounds between full-screen (0f) and OneStep view (1f)
     * without resizing the underlying app canvas.
     */
    StageLayout.Bounds primaryBounds(float openProgress) {
        float p = clamp01(openProgress);
        if (p >= 1f) return primary;
        StageLayout.Bounds full = collapsedPrimaryBounds();
        if (p <= 0f) return full;
        return new StageLayout.Bounds(
                full.left + (primary.left - full.left) * p,
                full.top + (primary.top - full.top) * p,
                full.right + (primary.right - full.right) * p,
                full.bottom + (primary.bottom - full.bottom) * p);
    }

    /** Smoothly slides side mini-window slots horizontally off-screen as openProgress approaches 0f. */
    StageLayout.Bounds sideSlotBounds(int index, float openProgress) {
        StageLayout.Bounds base = sideSlotBounds(index);
        float p = clamp01(openProgress);
        if (p >= 1f) return base;
        float shift = (1f - p) * sideColumn.width() * (sideLeft ? -1f : 1f);
        return new StageLayout.Bounds(base.left + shift, base.top, base.right + shift, base.bottom);
    }

    StageLayout.Bounds cornerTriggerBounds(boolean rightCorner) {
        int size = Math.min(Math.min(width, height), dp(CORNER_TRIGGER_SIZE_DP));
        if (size <= 0) return new StageLayout.Bounds(0, 0, 0, 0);
        return rightCorner
                ? new StageLayout.Bounds(width - size, 0, width, size)
                : new StageLayout.Bounds(0, 0, size, size);
    }

    int cornerRadiusDp() { return StagePresentation.cardCornerRadiusDp(WorkspaceMode.ONE_STEP, fullscreen, true, false); }
    List<StageLayout.Bounds> gestureExclusionBounds() { return gestureExclusions; }
    List<StageLayout.Bounds> gestureExclusionBounds(boolean collapsed) {
        return collapsed ? collapsedGestureExclusions : gestureExclusions;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, Float.isFinite(value) ? value : 1f));
    }
}
