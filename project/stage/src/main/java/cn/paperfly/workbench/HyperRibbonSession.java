package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java layout and horizontal-ribbon session engine modelled after HyperOS 4 MultipleSplit
 * on tablets, with no upper limit on concurrent windows.
 *
 * Windows sit side by side at uniform height separated by a fixed divider gap.
 * A pair shares the full width. With three or more windows, each column has an independent
 * width and its siblings shift together, extending past the viewport if needed.
 */
final class HyperRibbonSession {
    static final float MIN_WIDTH_FRAC = 0.24f;
    private static final float VERTICAL_FIT_MIN_FRAC = 0.18f;
    static final float MAX_WIDTH_FRAC = 0.95f;
    static final float PRESET_COMPACT = 0.30f;   // Matches HyperOS 4 1-col (960/3200)
    static final float PRESET_HALF = 0.454f;     // Matches HyperOS 4 1.5-col (1452/3200)
    static final float PRESET_WIDE = 0.608f;     // Matches HyperOS 4 2-col (1944/3200)
    static final float PRESET_FULL = 0.915f;     // Matches HyperOS 4 3-col (2928/3200)
    static final float PHONE_PORTRAIT_HALF = 0.50f;
    static final float PHONE_PORTRAIT_WIDE = 0.68f;
    static final float PHONE_PORTRAIT_MAIN = 0.84f;
    static final float PHONE_PORTRAIT_OUTER_MARGIN_DP = 8f;
    static final float VERTICAL_HALF = 0.50f;
    static final float VERTICAL_WIDE = 0.68f;
    static final float VERTICAL_MAIN = 0.84f;
    static final float VERTICAL_OUTER_MARGIN_DP = 8f;
    static final float LANDSCAPE_OUTER_FRAC = 0.042f; // Matches HyperOS 4 134/3200 (~40dp peek safe from back gesture)

    static final class WidthTier {
        final float fraction;
        final String label;
        final String percentText;

        WidthTier(float fraction, String label, String percentText) {
            this.fraction = fraction;
            this.label = label;
            this.percentText = percentText;
        }
    }

    // In a pair the fraction reaches the centre of the gap. Both panes therefore
    // give up exactly half the gap, including at the one-third and two-thirds stops.
    private static final List<WidthTier> PAIR_TIERS = Collections.unmodifiableList(java.util.Arrays.asList(
            new WidthTier(1f / 3f, "窄屏", "33%"),
            new WidthTier(0.5f, "半屏", "50%"),
            new WidthTier(2f / 3f, "宽屏", "67%")));

    private static final List<WidthTier> LANDSCAPE_TIERS = Collections.unmodifiableList(java.util.Arrays.asList(
            new WidthTier(PRESET_COMPACT, "紧凑", "30%"),
            new WidthTier(PRESET_HALF, "半屏", "45%"),
            new WidthTier(PRESET_WIDE, "宽屏", "61%"),
            new WidthTier(PRESET_FULL, "全宽", "92%")));

    private static final List<WidthTier> PORTRAIT_TIERS = Collections.unmodifiableList(java.util.Arrays.asList(
            new WidthTier(PRESET_HALF, "半屏", "45%"),
            new WidthTier(PRESET_WIDE, "宽屏", "61%"),
            new WidthTier(PRESET_FULL, "全宽", "92%")));

    private static final List<WidthTier> PHONE_PORTRAIT_TIERS = Collections.unmodifiableList(java.util.Arrays.asList(
            new WidthTier(PHONE_PORTRAIT_HALF, "半屏", "50%"),
            new WidthTier(PHONE_PORTRAIT_WIDE, "宽屏", "68%"),
            new WidthTier(PHONE_PORTRAIT_MAIN, "主窗", "84%"),
            new WidthTier(PRESET_FULL, "全宽", "92%")));

    private static final List<WidthTier> VERTICAL_TIERS = Collections.unmodifiableList(java.util.Arrays.asList(
            new WidthTier(VERTICAL_HALF, "半屏", "50%"),
            new WidthTier(VERTICAL_WIDE, "较高", "68%"),
            new WidthTier(VERTICAL_MAIN, "主窗", "84%"),
            new WidthTier(PRESET_FULL, "全高", "92%")));

    private static final float TIER_HYSTERESIS = 0.008f;
    private static final float FLICK_MIN_TRAVEL = 0.022f;
    static final float GAP_DP = 4f;
    static final float OUTER_MARGIN_DP = 16f;
    static final int PAIR_CORNER_RADIUS_DP = 6;
    static final float CORNER_RADIUS_DP = 12f;

    // Round the half seam once so pairs and longer rows share pixel-aligned edges.
    private static float gapPx(float density) {
        return 2f * Math.round(GAP_DP * density * .5f);
    }

    static final class DividerHandle {
        /** Index of the window before this handle (left in horizontal, top in vertical), or -1 for the leading outer edge. */
        final int leftWindowIndex;
        /** Index of the window after this handle (right in horizontal, bottom in vertical), or -1 for the trailing outer edge. */
        final int rightWindowIndex;
        /** Screen X centre of this handle in pixels (horizontal axis position, or viewport midpoint when vertical). */
        final float screenX;
        /** Screen Y centre of this handle in pixels (vertical axis position, or viewport midpoint when horizontal). */
        final float screenY;
        final float left;
        final float right;
        final float top;
        final float bottom;

        DividerHandle(int leftWindowIndex, int rightWindowIndex, float screenX, float top, float bottom) {
            this(leftWindowIndex, rightWindowIndex, screenX, (top + bottom) * 0.5f, screenX, screenX, top, bottom);
        }

        static DividerHandle horizontalSeam(int topWindowIndex, int bottomWindowIndex,
                                            float screenY, float left, float right) {
            return new DividerHandle(topWindowIndex, bottomWindowIndex,
                    (left + right) * 0.5f, screenY, left, right, screenY, screenY);
        }

        private DividerHandle(int leftWindowIndex, int rightWindowIndex, float screenX, float screenY,
                              float left, float right, float top, float bottom) {
            this.leftWindowIndex = leftWindowIndex;
            this.rightWindowIndex = rightWindowIndex;
            this.screenX = screenX;
            this.screenY = screenY;
            this.left = left;
            this.right = right;
            this.top = top;
            this.bottom = bottom;
        }

        float screenPos(boolean vertical) {
            return vertical ? screenY : screenX;
        }

        boolean isInner() {
            return leftWindowIndex >= 0 && rightWindowIndex >= 0;
        }

        // When panes touch the seam, follow their moving edges. Letterboxed
        // content can leave a wider, asymmetric gap: use the logical split
        // there. Never place the grip over a pane during a swap.
        float pairGripX(float leftEdge, float rightEdge, float seamWidth) {
            float gap = rightEdge - leftEdge;
            if (!(gap > 0f)) return Float.NaN;
            if (gap <= seamWidth + 3f) return (leftEdge + rightEdge) * .5f;
            // Native pixel centring and aspect fitting can round a pane edge.
            float clearance = Math.max(0f, seamWidth * .5f - 1f);
            return leftEdge <= screenX - clearance && rightEdge >= screenX + clearance
                    ? screenX : Float.NaN;
        }

        boolean matches(int leftIdx, int rightIdx) {
            return leftWindowIndex == leftIdx && rightWindowIndex == rightIdx;
        }
    }

    static final class DragResolution {
        final int windowIndex;
        /** True when dragging the window's left edge (negative deltaX widens; right edge stays anchored). */
        final boolean fromLeftEdge;
        final float previewWidthFrac;
        // Null keeps a non-standard starting width, e.g. after fitting four panes.
        final WidthTier snappedTier;
        final float previewScrollX;
        final int fillIndex;

        DragResolution(int windowIndex, boolean fromLeftEdge, float previewWidthFrac,
                       WidthTier snappedTier, float previewScrollX, int fillIndex) {
            this.windowIndex = windowIndex;
            this.fromLeftEdge = fromLeftEdge;
            this.previewWidthFrac = previewWidthFrac;
            this.snappedTier = snappedTier;
            this.previewScrollX = previewScrollX;
            this.fillIndex = fillIndex;
        }
    }

    static final class LayoutSnapshot {
        final float viewportWidth, viewportHeight, density;
        final float top, bottom, gapPx, outerMarginPx;
        /** Total content span along the primary ribbon axis (width in horizontal, height in vertical). */
        final float contentWidth;
        /** Scroll offset along the primary ribbon axis (X in horizontal, Y in vertical). */
        final float scrollX, maxScroll;
        final boolean scrollable;
        final boolean pairSplit;
        final boolean compactPortrait;
        final boolean vertical;
        final List<String> order;
        final Map<String, StageLayout.Bounds> bounds;
        final List<DividerHandle> handles;
        // An empty slot is a picker target only. It has no window, task, or persisted ID.
        final StageLayout.Bounds addSlot;

        LayoutSnapshot(float viewportWidth, float viewportHeight, float density, float top, float bottom,
                       float gapPx, float outerMarginPx, float contentWidth,
                       float scrollX, float maxScroll, boolean pairSplit, boolean compactPortrait,
                       List<String> order, Map<String, StageLayout.Bounds> bounds,
                       List<DividerHandle> handles, StageLayout.Bounds addSlot) {
            this(viewportWidth, viewportHeight, density, top, bottom, gapPx, outerMarginPx, contentWidth,
                    scrollX, maxScroll, pairSplit, compactPortrait, false, order, bounds, handles, addSlot);
        }

        LayoutSnapshot(float viewportWidth, float viewportHeight, float density, float top, float bottom,
                       float gapPx, float outerMarginPx, float contentWidth,
                       float scrollX, float maxScroll, boolean pairSplit, boolean compactPortrait,
                       boolean vertical, List<String> order, Map<String, StageLayout.Bounds> bounds,
                       List<DividerHandle> handles, StageLayout.Bounds addSlot) {
            this.viewportWidth = viewportWidth;
            this.viewportHeight = viewportHeight;
            this.density = density;
            this.top = top;
            this.bottom = bottom;
            this.gapPx = gapPx;
            this.outerMarginPx = outerMarginPx;
            this.contentWidth = contentWidth;
            this.scrollX = scrollX;
            this.maxScroll = maxScroll;
            this.scrollable = maxScroll > 0.5f;
            this.pairSplit = pairSplit;
            this.compactPortrait = compactPortrait;
            this.vertical = vertical;
            this.order = Collections.unmodifiableList(order);
            this.bounds = Collections.unmodifiableMap(bounds);
            this.handles = Collections.unmodifiableList(handles);
            this.addSlot = addSlot;
        }

        float axisExtent() { return vertical ? viewportHeight : viewportWidth; }

        float axisStart(StageLayout.Bounds b) { return vertical ? b.top : b.left; }

        float axisEnd(StageLayout.Bounds b) { return vertical ? b.bottom : b.right; }

        float axisSize(StageLayout.Bounds b) { return vertical ? b.height() : b.width(); }

        StageLayout.Bounds boundsOf(String windowId) {
            return bounds.get(windowId);
        }

        // Only the clipped portion at either end belongs to the ribbon. A fully visible
        // app owns the entire cross-axis span of its slot, including its edges.
        String peekAt(float x) {
            return peekAt(x, 0f);
        }

        String peekAt(float x, float y) {
            float pos = vertical ? y : x;
            float extent = axisExtent();
            if (!scrollable || pos < 0f || pos >= extent) return null;
            for (int i = 0; i < order.size(); i++) {
                String id = order.get(i);
                StageLayout.Bounds b = boundsOf(id);
                if (pos < axisStart(b)) break;
                if (pos < axisEnd(b)) return isPartiallyOffScreen(id) ? id : null;
            }
            return null;
        }

        boolean inOuterMargin(float x) {
            return inOuterMargin(x, 0f);
        }

        boolean inOuterMargin(float x, float y) {
            if (!scrollable || order.isEmpty()) return false;
            float pos = vertical ? y : x;
            return pos < axisStart(boundsOf(order.get(0)))
                    || pos >= axisEnd(boundsOf(order.get(order.size() - 1)));
        }

        float dividerHitRadius(boolean nearGrip, boolean finger) {
            if (nearGrip) return 24f * density;
            // The keyboard report can arrive after the first edge key is pressed.
            // Keep the gap draggable but avoid claiming the app's content on a phone.
            if (finger && compactPortrait && !vertical) return gapPx * .5f;
            return 20f * density;
        }

        // The extended resize target overlaps narrow peeks and even the entire portrait
        // margin. Only the actual centre grip takes precedence over a ribbon pan.
        boolean prefersPan(float x, float y, float dotsBottom, boolean hitGrip, String peek) {
            if (!scrollable || hitGrip) return false;
            if (vertical) return peek != null || inOuterMargin(x, y);
            return y >= dotsBottom && (peek != null || inOuterMargin(x, y));
        }

        /** True when any visible slice of the window intersects the physical viewport. */
        boolean isOnScreen(String windowId) {
            StageLayout.Bounds b = bounds.get(windowId);
            if (b == null) return false;
            return vertical
                    ? b.bottom > 1f && b.top < viewportHeight - 1f
                    : b.right > 1f && b.left < viewportWidth - 1f;
        }

        // A seam's resize hit area can cover most of a narrow peek. Let a tap reveal it
        // just like tapping its content. With two clipped panes, use the side pressed.
        String dividerPeekTarget(String left, String right, float pos) {
            boolean revealFirst = isPartiallyOffScreen(left) && isOnScreen(left);
            boolean revealSecond = isPartiallyOffScreen(right) && isOnScreen(right);
            if (revealFirst && revealSecond) {
                float seam = (axisEnd(boundsOf(left)) + axisStart(boundsOf(right))) * .5f;
                return pos < seam ? left : right;
            }
            return revealFirst ? left : revealSecond ? right : null;
        }

        /** True when the ribbon is scrollable and a window extends past the physical screen edge. */
        boolean isPartiallyOffScreen(String windowId) {
            if (!scrollable) return false;
            StageLayout.Bounds b = bounds.get(windowId);
            float extent = axisExtent();
            if (b == null || axisSize(b) >= extent - 4f) return false;
            return axisStart(b) < -2f || axisEnd(b) > extent + 2f;
        }
    }

    private final List<String> order = new ArrayList<>();
    private final Map<String, Float> widthFractions = new LinkedHashMap<>();
    private String focusedWindowId;
    private float scrollX;
    private boolean compactPortrait;
    private boolean vertical;
    record Position(String focus, float scrollFraction) {}
    private Position returnPosition;
    private HyperImeLayout.Expansion inputExpansion;
    // A frame can ask about each window separately. Share the immutable geometry until
    // membership, width, scroll position or the viewport changes. Previews stay separate.
    private LayoutSnapshot cachedLayout;
    private float cachedDensity;
    private boolean cachedImmersive;

    static boolean isCompactPortrait(float viewportWidth, float viewportHeight, float density) {
        return StageLayout.isPhonePortrait(Math.round(viewportWidth), Math.round(viewportHeight), density);
    }

    boolean compactPortrait() { return compactPortrait; }

    boolean vertical() { return vertical; }

    /** Modes where one main pane dominates the viewport and neighbours peek from both ends. */
    boolean snapsToMainWindow() { return compactPortrait || vertical; }

    boolean usesPairSplit() { return !compactPortrait && !vertical && size() == 2; }

    boolean usesPairSplitOrSingle() { return !compactPortrait && !vertical && (size() == 1 || size() == 2); }

    void clear() {
        cachedLayout = null;
        order.clear();
        widthFractions.clear();
        focusedWindowId = null;
        scrollX = 0f;
        compactPortrait = false;
        vertical = false;
        returnPosition = null;
        inputExpansion = null;
    }

    int size() { return order.size(); }

    List<String> order() { return Collections.unmodifiableList(order); }

    String focusedWindowId() {
        if (focusedWindowId != null && widthFractions.containsKey(focusedWindowId)) return focusedWindowId;
        focusedWindowId = order.isEmpty() ? null : order.get(0);
        return focusedWindowId;
    }

    float widthFraction(String windowId) {
        Float value = widthFractions.get(windowId);
        return value == null ? PRESET_COMPACT : value;
    }

    float scrollX() { return scrollX; }

    Position position(LayoutSnapshot view, String inputWindow) {
        // Panning the ribbon can leave the last explicit selection off-screen while
        // input is already going to a visible fallback. Preserve the effective focus.
        String focus = view.isOnScreen(inputWindow) ? inputWindow : focusedWindowId();
        return new Position(view.isOnScreen(focus) ? focus : null,
                view.scrollable ? view.scrollX / view.maxScroll : 0f);
    }

    boolean enlarged() { return returnPosition != null; }

    boolean expandedForInput() { return inputExpansion != null; }

    boolean restoreInputIfResized(int w, int h, float density, boolean immersive) {
        if (inputExpansion == null || inputExpansion.fits(w, h) || w <= 0 || h <= 0) return false;
        return restore(w, h, density, immersive);
    }

    boolean expandForInput(LayoutSnapshot view, String id, int dpi) {
        if (enlarged() || view != cachedLayout || view == null || id == null || !id.equals(focusedWindowId())) return false;
        HyperImeLayout.Expansion space = HyperImeLayout.expansion(view, id, dpi);
        if (space == null) return false;
        returnPosition = position(view, id);
        inputExpansion = space;
        scrollX = 0f;
        cachedLayout = null;
        return true;
    }

    HyperImeLayout.Expansion inputExpansion(String id, int w, int h) {
        return inputExpansion != null && inputExpansion.fits(w, h) && id.equals(focusedWindowId)
                ? inputExpansion : null;
    }

    boolean enlarge(String target, Position origin) {
        if (enlarged() || origin == null || size() < 2 || !widthFractions.containsKey(target)) return false;
        returnPosition = origin;
        focusedWindowId = target;
        scrollX = 0f;
        cachedLayout = null;
        return true;
    }

    boolean restore(float width, float height, float density, boolean immersive) {
        if (!enlarged()) return false;
        Position origin = returnPosition;
        returnPosition = null;
        inputExpansion = null;
        cachedLayout = null;
        boolean hadFocus = origin.focus != null && widthFractions.containsKey(origin.focus);
        if (hadFocus) focus(origin.focus);
        LayoutSnapshot view = layout(width, height, density, immersive);
        scrollX = view.maxScroll * origin.scrollFraction;
        LayoutSnapshot restored = layout(width, height, density, immersive);
        if (hadFocus && (!restored.isOnScreen(origin.focus)
                || (snapsToMainWindow() && restored.isPartiallyOffScreen(origin.focus)))) {
            scrollToReveal(focusedWindowId(), width, height, density, immersive);
        }
        return true;
    }

    /**
     * Synchronize the ordered ribbon with live window IDs (unlimited count).
     * Preserve custom widths within a ribbon. Entering or leaving the two-pane
     * layout starts the new arrangement at its default widths.
     */
    boolean sync(List<String> activeWindowIds, boolean landscape) {
        return sync(activeWindowIds, landscape, false, false);
    }

    /**
     * Synchronize the ordered ribbon with live window IDs (unlimited count).
     * Preserve custom widths within a ribbon. Entering or leaving the two-pane
     * layout or crossing the phone-portrait breakpoint starts at default widths.
     */
    boolean sync(List<String> activeWindowIds, boolean landscape, boolean compactPortraitMode) {
        return sync(activeWindowIds, landscape, compactPortraitMode, false);
    }

    /**
     * Synchronize the ordered ribbon with live window IDs (unlimited count).
     * {@code verticalMode} is honoured only on landscape viewports (mutually exclusive with
     * {@code compactPortraitMode}) so portrait screens always retain horizontal side-peek cards.
     */
    boolean sync(List<String> activeWindowIds, boolean landscape, boolean compactPortraitMode, boolean verticalMode) {
        Objects.requireNonNull(activeWindowIds, "activeWindowIds");
        Set<String> valid = new LinkedHashSet<>();
        for (String id : activeWindowIds) {
            if (id != null && !id.isEmpty()) valid.add(id);
        }
        boolean effectiveVertical = landscape && !compactPortraitMode && verticalMode;
        boolean wasCompactPortrait = this.compactPortrait;
        boolean wasVertical = this.vertical;
        this.compactPortrait = compactPortraitMode;
        this.vertical = effectiveVertical;
        boolean layoutAxisChanged = wasCompactPortrait != compactPortraitMode || wasVertical != effectiveVertical;
        boolean wasPairOrSmaller = !wasCompactPortrait && !wasVertical && size() <= 2;
        boolean changed = false;
        for (int i = order.size() - 1; i >= 0; i--) {
            String id = order.get(i);
            if (!valid.contains(id)) {
                order.remove(i);
                widthFractions.remove(id);
                changed = true;
            }
        }
        List<String> added = new ArrayList<>();
        for (String id : valid) {
            if (!widthFractions.containsKey(id)) added.add(id);
        }
        if (layoutAxisChanged && !order.isEmpty()) {
            float targetDefault = defaultWidthForCount(order.size() + added.size(), landscape, compactPortraitMode, effectiveVertical);
            for (String existing : order) {
                widthFractions.put(existing, targetDefault);
            }
            scrollX = 0f;
            cachedLayout = null;
        }
        if (!added.isEmpty()) {
            int count = order.size() + added.size();
            float defaultWidth = defaultWidthForCount(count, landscape, compactPortraitMode, effectiveVertical);
            if (!compactPortraitMode && !effectiveVertical && wasPairOrSmaller && count >= 3) {
                for (String existing : order) widthFractions.put(existing, defaultWidth);
            }
            for (String id : added) {
                order.add(id);
                widthFractions.put(id, defaultWidth);
            }
            focusedWindowId = added.get(added.size() - 1);
            changed = true;
        }
        if (enlarged() && (!added.isEmpty() || (expandedForInput() ? changed : size() < 2)
                || !widthFractions.containsKey(focusedWindowId))) {
            if (added.isEmpty()) focusedWindowId = returnPosition.focus;
            returnPosition = null;
            inputExpansion = null;
        }
        if (order.isEmpty()) {
            focusedWindowId = null;
            scrollX = 0f;
        } else if (focusedWindowId == null || !widthFractions.containsKey(focusedWindowId)) {
            focusedWindowId = order.get(0);
        }
        if (changed) {
            cachedLayout = null;
            if ((!compactPortraitMode && !effectiveVertical) || order.size() <= 1) resetOpeningSplit();
        }
        return changed || layoutAxisChanged;
    }

    /** Change the occupant without crossing a pane-count boundary or moving the viewport. */
    boolean replaceWindow(String previous, String incoming) {
        int index = order.indexOf(previous);
        if (index < 0 || incoming == null || incoming.isEmpty() || widthFractions.containsKey(incoming)) {
            return false;
        }
        order.set(index, incoming);
        widthFractions.put(incoming, widthFractions.remove(previous));
        if (previous.equals(focusedWindowId)) focusedWindowId = incoming;
        if (returnPosition != null && previous.equals(returnPosition.focus)) {
            returnPosition = new Position(incoming, returnPosition.scrollFraction);
        }
        cachedLayout = null;
        return true;
    }

    /** Re-entering the mode or closing back to a pair starts with both panes visible. */
    void resetOpeningSplit() {
        if (compactPortrait || vertical) {
            float mainFrac = compactPortrait ? PHONE_PORTRAIT_MAIN : VERTICAL_MAIN;
            for (String id : order) widthFractions.put(id, mainFrac);
            scrollX = 0f;
            cachedLayout = null;
            return;
        }
        if (order.size() > 2) return;
        for (String id : order) widthFractions.put(id, 0.5f);
        scrollX = 0f;
        cachedLayout = null;
    }

    boolean focus(String windowId) {
        if (windowId == null || !widthFractions.containsKey(windowId)) return false;
        if (windowId.equals(focusedWindowId)) return false;
        if (enlarged()) {
            returnPosition = null;
            inputExpansion = null;
            cachedLayout = null;
        }
        focusedWindowId = windowId;
        return true;
    }

    /** A two-pane split always commits complementary widths in one operation. */
    boolean setWindowWidth(String windowId, float fraction) {
        if (size() < 2 || !widthFractions.containsKey(windowId) || !Float.isFinite(fraction)) return false;
        if (usesPairSplit()) {
            int tier = nearestTierIndex(fraction, PAIR_TIERS);
            float target = PAIR_TIERS.get(tier).fraction;
            if (widthFraction(windowId) == target) return false;
            String other = order.get(1 - order.indexOf(windowId));
            widthFractions.put(windowId, target);
            widthFractions.put(other, PAIR_TIERS.get(PAIR_TIERS.size() - 1 - tier).fraction);
        } else {
            float clamped = clampWidth(fraction);
            if (Math.abs(widthFraction(windowId) - clamped) < 0.0005f) return false;
            widthFractions.put(windowId, clamped);
        }
        cachedLayout = null;
        return true;
    }

    boolean moveWindow(String windowId, int delta) {
        int idx = order.indexOf(windowId);
        if (idx < 0 || delta == 0) return false;
        return moveToIndex(windowId, Math.max(0, Math.min(size() - 1, idx + delta)));
    }

    /** Index is the final slot after moving. Width and focus stay with the window ID. */
    boolean moveToIndex(String windowId, int index) {
        int idx = order.indexOf(windowId);
        if (idx < 0 || index < 0 || index >= size() || index == idx) return false;
        order.remove(idx);
        order.add(index, windowId);
        cachedLayout = null;
        return true;
    }

    /** Place windowId immediately to the right of anchorWindowId without changing widths. */
    boolean moveAfter(String windowId, String anchorWindowId) {
        if (windowId == null || anchorWindowId == null || windowId.equals(anchorWindowId)) return false;
        int idx = order.indexOf(windowId);
        int anchorIdx = order.indexOf(anchorWindowId);
        if (idx < 0 || anchorIdx < 0) return false;
        int targetIdx = idx < anchorIdx ? anchorIdx : anchorIdx + 1;
        return moveToIndex(windowId, targetIdx);
    }

    /** Restore the default columns for the current window count and orientation. */
    boolean resetToUniformColumns(boolean landscape) {
        if (order.isEmpty()) return false;
        float target = defaultWidthForCount(size(), landscape, compactPortrait, vertical);
        boolean changed = false;
        for (String id : order) {
            if (setWindowWidth(id, target)) changed = true;
        }
        return changed;
    }

    /** Equalize only the two given windows using their combined width; siblings and scrollX stay intact. */
    boolean equalizePair(String firstWindowId, String secondWindowId) {
        if (firstWindowId == null || secondWindowId == null || firstWindowId.equals(secondWindowId)) return false;
        Float first = widthFractions.get(firstWindowId);
        Float second = widthFractions.get(secondWindowId);
        if (first == null || second == null) return false;
        float average = clampWidth((first + second) * 0.5f);
        boolean changed = setWindowWidth(firstWindowId, average);
        changed |= setWindowWidth(secondWindowId, average);
        return changed;
    }

    /** Fit all windows evenly into one screen when count <= 4 (or compact columns if > 4). */
    boolean fitEvenly(float viewportExtent, float density, boolean landscape) {
        int n = order.size();
        if (n < 2 || viewportExtent <= 0) return false;
        if (usesPairSplit()) return resetToUniformColumns(landscape);
        float gapPx = gapPx(density);
        float outerPx = vertical
                ? Math.round(VERTICAL_OUTER_MARGIN_DP * density)
                : outerMarginPx(viewportExtent, landscape ? viewportExtent * 0.65f : viewportExtent * 1.5f, density, compactPortrait);
        float usable = Math.max(1f, viewportExtent - outerPx * 2f - gapPx * Math.max(0, n - 1));
        // Leave any remainder at the outer margins instead of scrolling by one pixel.
        float rawEven = (float) Math.floor(usable / n) / viewportExtent;
        if (vertical && n <= 4 && rawEven >= VERTICAL_FIT_MIN_FRAC && rawEven < MIN_WIDTH_FRAC) {
            boolean changed = false;
            for (String id : order) {
                if (Math.abs(widthFraction(id) - rawEven) >= 0.0005f) {
                    widthFractions.put(id, rawEven);
                    changed = true;
                }
            }
            if (changed) cachedLayout = null;
            scrollX = 0f;
            return changed;
        }
        float evenFrac = clampWidth(rawEven);
        if (n > 4 && evenFrac <= MIN_WIDTH_FRAC) {
            return resetToUniformColumns(landscape);
        }
        boolean changed = false;
        for (String id : order) {
            if (setWindowWidth(id, evenFrac)) changed = true;
        }
        scrollX = 0f;
        return changed;
    }

    private static final float MIN_SCROLL_PX = 0.25f;

    /** Integrate from the last consumed touch position, on the uptime clock shared by input and vsync. */
    static final class Fling {
        private static final long MAX_RELEASE_LEAD_NANOS = 50_000_000L;
        private long lastNanos;
        private float velocity;

        boolean start(float releaseVelocity, long releaseTimeMs) {
            lastNanos = releaseTimeMs * 1_000_000L;
            velocity = Math.abs(releaseVelocity) >= 220f ? releaseVelocity : 0f;
            return running();
        }

        boolean running() { return Math.abs(velocity) >= 40f; }

        void stop() { velocity = 0f; }

        float step(long frameNanos) {
            if (!running()) return 0f;
            if (frameNanos <= lastNanos) {
                // ACTION_UP can legitimately follow this vsync. A far-future timestamp
                // must not keep posting idle frames until the event clock catches up.
                if (lastNanos - frameNanos > MAX_RELEASE_LEAD_NANOS) lastNanos = frameNanos;
                return 0f;
            }
            float dt = Math.min(0.032f, (frameNanos - lastNanos) * 1e-9f);
            float dx = -velocity * dt;
            // Leave the time unconsumed so tiny steps accumulate instead of simulating an edge.
            if (Math.abs(dx) < MIN_SCROLL_PX) return 0f;
            lastNanos = frameNanos;
            velocity *= (float) Math.pow(0.06, dt);
            return dx;
        }
    }

    boolean setScrollX(float value, float viewportWidth, float viewportHeight, float density, boolean immersive) {
        LayoutSnapshot snap = layout(viewportWidth, viewportHeight, density, immersive);
        float clamped = clamp(value, 0f, snap.maxScroll);
        if (Math.abs(clamped - scrollX) < MIN_SCROLL_PX) return false;
        scrollX = clamped;
        return true;
    }

    boolean scrollBy(float dx, float viewportWidth, float viewportHeight, float density, boolean immersive) {
        return setScrollX(scrollX + dx, viewportWidth, viewportHeight, density, immersive);
    }

    /**
     * Smoothly adjust scrollX so that the target window is fully visible inside the viewport
     * with breathing margin. If the window is already fully visible, scrollX stays unchanged.
     */
    boolean scrollToReveal(String windowId, float viewportWidth, float viewportHeight, float density, boolean immersive) {
        if (windowId == null || !widthFractions.containsKey(windowId)) return false;
        LayoutSnapshot snap = layout(viewportWidth, viewportHeight, density, immersive);
        if (!snap.scrollable) {
            boolean reset = scrollX != 0f;
            scrollX = 0f;
            return reset;
        }
        StageLayout.Bounds b = snap.boundsOf(windowId);
        if (b == null) return false;
        float margin = snap.outerMarginPx;
        float extent = snap.axisExtent();
        float start = snap.axisStart(b);
        float end = snap.axisEnd(b);
        float size = snap.axisSize(b);
        float targetScroll = scrollX;
        int idx = order.indexOf(windowId);
        if ((snap.compactPortrait || snap.vertical) && idx > 0 && idx < order.size() - 1) {
            // Center middle windows so both neighbours stay visible as edge peeks.
            float desiredStart = (extent - size) * 0.5f;
            targetScroll = scrollX + (start - desiredStart);
        } else if (start < margin) {
            targetScroll = scrollX - (margin - start);
        } else if (end > extent - margin) {
            targetScroll = scrollX + (end - (extent - margin));
        }
        targetScroll = clamp(targetScroll, 0f, snap.maxScroll);
        if (Math.abs(targetScroll - scrollX) < 0.5f) return false;
        scrollX = targetScroll;
        return true;
    }

    /**
     * In compact phone-portrait or landscape-vertical mode, snap after pan/fling/scrub settles so
     * the window nearest the viewport center becomes the focused full main pane instead of stopping mid-clip.
     */
    String snapToNearestMainWindow(float viewportWidth, float viewportHeight, float density, boolean immersive) {
        if (!snapsToMainWindow() || enlarged() || order.isEmpty() || viewportWidth <= 0f || viewportHeight <= 0f) return null;
        LayoutSnapshot snap = layout(viewportWidth, viewportHeight, density, immersive);
        float center = snap.axisExtent() * 0.5f;
        String best = null;
        float bestDist = Float.MAX_VALUE;
        for (String id : order) {
            StageLayout.Bounds b = snap.boundsOf(id);
            if (b == null) continue;
            float dist = Math.abs((snap.axisStart(b) + snap.axisEnd(b)) * 0.5f - center);
            if (dist < bestDist) {
                bestDist = dist;
                best = id;
            }
        }
        if (best == null) return null;
        focus(best);
        scrollToReveal(best, viewportWidth, viewportHeight, density, immersive);
        return best;
    }

    LayoutSnapshot layout(float viewportWidth, float viewportHeight, float density, boolean immersive) {
        if (cachedLayout == null || cachedLayout.viewportWidth != viewportWidth
                || cachedLayout.viewportHeight != viewportHeight || cachedDensity != density
                || cachedImmersive != immersive || cachedLayout.scrollX != scrollX) {
            cachedLayout = layoutWithPreview(viewportWidth, viewportHeight, density, immersive,
                    -1, -1f, scrollX);
            cachedDensity = density;
            cachedImmersive = immersive;
        }
        return cachedLayout;
    }

    LayoutSnapshot layoutWithPreview(float viewportWidth, float viewportHeight, float density,
                                     boolean immersive, int previewWindowIndex, float previewWidthFrac,
                                     float overrideScrollX) {
        return layoutWithPreview(viewportWidth, viewportHeight, density, immersive,
                previewWindowIndex, previewWidthFrac, overrideScrollX, -1);
    }

    LayoutSnapshot layoutWithPreview(float viewportWidth, float viewportHeight, float density,
                                     boolean immersive, DragResolution drag) {
        return layoutWithPreview(viewportWidth, viewportHeight, density, immersive,
                drag.windowIndex, drag.previewWidthFrac, drag.previewScrollX, drag.fillIndex);
    }

    private LayoutSnapshot layoutWithPreview(float viewportWidth, float viewportHeight, float density,
                                            boolean immersive, int previewWindowIndex, float previewWidthFrac,
                                            float overrideScrollX, int fillIndex) {
        float w = Math.max(1f, viewportWidth);
        float h = Math.max(1f, viewportHeight);
        float d = Math.max(0.5f, density);
        boolean compact = compactPortrait;
        boolean vert = vertical;
        if (!compact && !vert && (size() == 1 || size() == 2)) return splitLayout(w, h, d, previewWindowIndex, previewWidthFrac);
        float gapPx = gapPx(d);
        float outerPx = vert ? Math.round(VERTICAL_OUTER_MARGIN_DP * d) : outerMarginPx(w, h, d, compact);
        // The host already supplies the usable scene, including system bar and IME insets.
        // Adding a third pane or crossing the overflow threshold must not resize its siblings vertically.
        float top = 0f, bottom = h;

        if (enlarged()) return enlargedLayout(w, h, d, top, bottom, gapPx, outerPx, compact, vert);

        int n = order.size();
        float axisExtent = vert ? h : w;
        float[] spans = new float[n];
        float contentSpan = 0f;
        for (int i = 0; i < n; i++) {
            float frac = (i == previewWindowIndex && previewWidthFrac > 0f)
                    ? clampWidth(previewWidthFrac)
                    : widthFraction(order.get(i));
            if (i == fillIndex) frac = fillFraction(previewWindowIndex, previewWidthFrac);
            spans[i] = Math.max(1f, Math.round(axisExtent * frac));
            contentSpan += spans[i];
            if (i > 0) contentSpan += gapPx;
        }

        float totalWithMargins = contentSpan + outerPx * 2f;
        float maxScroll = Math.max(0f, totalWithMargins - axisExtent);
        float effectiveScroll = clamp(overrideScrollX, 0f, maxScroll);
        if (previewWindowIndex < 0 && overrideScrollX == scrollX) {
            scrollX = effectiveScroll;
        }

        // While dragging, allow the pinned edge to remain where it was, even if part
        // of the pane is off screen. Only the committed scroll is clamped to the strip.
        // With 1 app in compact portrait or vertical mode, anchor at the leading margin and leave a trailing add slot.
        float origin = ((compact || vert) && n == 1) || maxScroll > 0.5f
                ? outerPx : Math.round((axisExtent - contentSpan) * 0.5f);
        float startPos = origin - (previewWindowIndex >= 0 ? overrideScrollX : effectiveScroll);

        Map<String, StageLayout.Bounds> boundsMap = new LinkedHashMap<>(n);
        List<DividerHandle> handles = new ArrayList<>(n + 1);
        float cursor = startPos;
        for (int i = 0; i < n; i++) {
            String id = order.get(i);
            float endPos = cursor + spans[i];
            if (vert) {
                boundsMap.put(id, new StageLayout.Bounds(0f, cursor, w, endPos));
                if (n > 1) {
                    if (i == 0) {
                        handles.add(DividerHandle.horizontalSeam(-1, 0, cursor - gapPx * 0.5f, 0f, w));
                    }
                    handles.add(DividerHandle.horizontalSeam(i, i + 1 < n ? i + 1 : -1, endPos + gapPx * 0.5f, 0f, w));
                }
            } else {
                boundsMap.put(id, new StageLayout.Bounds(cursor, top, endPos, bottom));
                if (!(compact && n == 1)) {
                    if (i == 0) {
                        handles.add(new DividerHandle(-1, 0, cursor - gapPx * 0.5f, top, bottom));
                    }
                    handles.add(new DividerHandle(i, i + 1 < n ? i + 1 : -1, endPos + gapPx * 0.5f, top, bottom));
                }
            }
            cursor = endPos + gapPx;
        }

        StageLayout.Bounds addSlot = null;
        if (n == 0) {
            addSlot = vert
                    ? new StageLayout.Bounds(0f, outerPx, w, h - outerPx)
                    : new StageLayout.Bounds(outerPx, top, w - outerPx, bottom);
        } else if ((compact || vert) && n == 1) {
            float slotStart = cursor;
            float slotEnd = Math.max(slotStart + 1f, axisExtent - Math.round(outerPx * 0.5f));
            if (slotEnd > slotStart + 1f) {
                addSlot = vert
                        ? new StageLayout.Bounds(0f, slotStart, w, slotEnd)
                        : new StageLayout.Bounds(slotStart, top, slotEnd, bottom);
            }
        }
        return new LayoutSnapshot(w, h, d, top, bottom, gapPx, outerPx, contentSpan,
                effectiveScroll, maxScroll, false, compact, vert, new ArrayList<>(order), boundsMap, handles, addSlot);
    }

    // One real app reserves the same right half as a new pair.
    private LayoutSnapshot splitLayout(float w, float h, float density, int previewIndex, float previewFrac) {
        // Limit the gap if a transient viewport is narrower than the divider.
        float halfGap = Math.min(gapPx(density) * 0.5f, Math.max(0f, w * MIN_WIDTH_FRAC - 1f));
        float gap = halfGap * 2f;
        if (enlarged()) return enlargedLayout(w, h, density, 0f, h, gap, 0f, false, false);
        boolean pair = size() == 2;
        float centre;
        if (pair && (previewIndex == 0 || previewIndex == 1) && previewFrac > 0f) {
            float fraction = clamp(previewIndex == 0 ? previewFrac : 1f - previewFrac, MIN_WIDTH_FRAC, 1f - MIN_WIDTH_FRAC);
            centre = w * fraction;
        } else {
            centre = splitCentre(w, widthFraction(order.get(0)), halfGap);
        }
        Map<String, StageLayout.Bounds> bounds = new LinkedHashMap<>(2);
        bounds.put(order.get(0), new StageLayout.Bounds(0f, 0f, centre - halfGap, h));
        StageLayout.Bounds right = new StageLayout.Bounds(centre + halfGap, 0f, w, h);
        if (pair) bounds.put(order.get(1), right);
        List<DividerHandle> handles = pair ? Collections.singletonList(new DividerHandle(0, 1, centre, 0f, h))
                : Collections.emptyList();
        return new LayoutSnapshot(w, h, density, 0f, h, gap, 0f, w, 0f, 0f, pair, false,
                new ArrayList<>(order), bounds, handles, pair ? null : right);
    }

    private static float splitCentre(float width, float fraction, float halfGap) {
        if (fraction == .5f || width * MIN_WIDTH_FRAC < 1f) return width * fraction;
        // Native canvases round down to even pixels. At the two asymmetric stops
        // round the narrow pane once and mirror it, or both panes can lose a pixel
        // into the seam. Keep exact halves and unconstrained drag previews above.
        if (width % 2f != 0f || width * MIN_WIDTH_FRAC < halfGap + 2f) return Math.round(width * fraction);
        float narrow = Math.round((width / 3f - halfGap) * .5f) * 2f;
        return fraction < .5f ? narrow + halfGap : width - narrow - halfGap;
    }

    private float hiddenSpan(float axisExtent, String id, float gap) {
        float fraction = widthFraction(id);
        return usesPairSplit() ? splitCentre(axisExtent, fraction, gap * .5f) - gap * .5f
                : Math.max(1f, Math.round(axisExtent * fraction));
    }

    // Project the focused window over the ribbon without editing its size or
    // dropping siblings. Off-screen bounds keep gesture, pause and render tests aligned.
    private LayoutSnapshot enlargedLayout(float w, float h, float density, float top, float bottom,
                                          float gap, float margin, boolean compact, boolean vert) {
        if (vert) {
            float t = Math.min(margin, (h - 1f) / 2f);
            float b = h - t;
            Map<String, StageLayout.Bounds> bounds = new LinkedHashMap<>(order.size());
            float before = -gap, after = h + gap;
            int target = order.indexOf(focusedWindowId);
            for (int i = target; i >= 0; i--) {
                String id = order.get(i);
                if (i == target) bounds.put(id, new StageLayout.Bounds(0f, t, w, b));
                else {
                    float span = hiddenSpan(h, id, gap);
                    bounds.put(id, new StageLayout.Bounds(0f, before - span, w, before));
                    before -= span + gap;
                }
            }
            for (int i = target + 1; i < order.size(); i++) {
                String id = order.get(i);
                float span = hiddenSpan(h, id, gap);
                bounds.put(id, new StageLayout.Bounds(0f, after, w, after + span));
                after += span + gap;
            }
            return new LayoutSnapshot(w, h, density, top, bottom, gap, t, b - t,
                    0f, 0f, false, compact, true, new ArrayList<>(order), bounds, Collections.emptyList(), null);
        }
        float left = Math.min(margin, (w - 1f) / 2f);
        float right = w - left;
        boolean typing = inputExpansion != null && inputExpansion.fits(w, h);
        if (typing) {
            if (inputExpansion.right()) left = right - inputExpansion.width();
            else right = left + inputExpansion.width();
        }
        Map<String, StageLayout.Bounds> bounds = new LinkedHashMap<>(order.size());
        // Keep the neighbour's original canvas. Only slide it aside, without resizing it.
        float before = (typing ? left : 0f) - gap, after = (typing ? right : w) + gap;
        int target = order.indexOf(focusedWindowId);
        for (int i = target; i >= 0; i--) {
            String id = order.get(i);
            if (i == target) bounds.put(id, new StageLayout.Bounds(left, top, right, bottom));
            else {
                float width = hiddenSpan(w, id, gap);
                bounds.put(id, new StageLayout.Bounds(before - width, top, before, bottom));
                before -= width + gap;
            }
        }
        for (int i = target + 1; i < order.size(); i++) {
            String id = order.get(i);
            float width = hiddenSpan(w, id, gap);
            bounds.put(id, new StageLayout.Bounds(after, top, after + width, bottom));
            after += width + gap;
        }
        return new LayoutSnapshot(w, h, density, top, bottom, gap, typing ? margin : left, right - left,
                0f, 0f, false, compact, false, new ArrayList<>(order), bounds, Collections.emptyList(), null);
    }

    /**
     * Pick the moving edge once. A fully revealed, selected pane expands into
     * the drag even if its neighbour could shrink. A peek stays a peek until
     * selected, so pulling its divider back can still undo the previous resize.
     */
    DragResolution resolveDividerDrag(int leftWindowIndex, int rightWindowIndex, float deltaX,
                                      LayoutSnapshot startSnap, boolean landscape) {
        return resolveDividerDrag(leftWindowIndex, rightWindowIndex, deltaX, 0f, startSnap, landscape);
    }

    DragResolution resolveDividerDrag(int leftWindowIndex, int rightWindowIndex, float deltaX,
                                      float velocityX, LayoutSnapshot startSnap, boolean landscape) {
        int n = order.size();
        if (startSnap == null || startSnap.viewportWidth <= 0f || n < 2 || enlarged()) return null;
        if (startSnap.pairSplit) {
            return leftWindowIndex == 0 && rightWindowIndex == 1
                    ? resolveEdgeDrag(0, false, deltaX, velocityX, startSnap, landscape) : null;
        }
        if (leftWindowIndex < 0 && rightWindowIndex >= 0 && rightWindowIndex < n) {
            return resolveEdgeDrag(rightWindowIndex, true, deltaX, velocityX, startSnap, landscape);
        }
        if (rightWindowIndex < 0 && leftWindowIndex >= 0 && leftWindowIndex < n) {
            return resolveEdgeDrag(leftWindowIndex, false, deltaX, velocityX, startSnap, landscape);
        }
        if (leftWindowIndex < 0 || rightWindowIndex < 0
                || leftWindowIndex >= n || rightWindowIndex >= n) {
            return null;
        }
        float minTier = widthTiers(landscape, n, startSnap.compactPortrait, startSnap.vertical).get(0).fraction;
        float eps = 0.015f;
        String leftId = order.get(leftWindowIndex);
        String rightId = order.get(rightWindowIndex);
        boolean leftWide = widthFraction(leftId) > minTier + eps;
        boolean rightWide = widthFraction(rightId) > minTier + eps;

        boolean growRight = rightId.equals(focusedWindowId) && !startSnap.isPartiallyOffScreen(rightId);
        boolean growLeft = leftId.equals(focusedWindowId) && !startSnap.isPartiallyOffScreen(leftId);
        int targetIndex;
        boolean fromLeftEdge;
        if (deltaX < 0f) {
            if (leftWide && !growRight) {
                targetIndex = leftWindowIndex;
                fromLeftEdge = false;
            } else {
                targetIndex = rightWindowIndex;
                fromLeftEdge = true;
            }
        } else {
            StageLayout.Bounds leftBounds = startSnap.boundsOf(leftId);
            StageLayout.Bounds rightBounds = startSnap.boundsOf(rightId);
            float extent = startSnap.axisExtent();
            boolean leftClippedOffLeft = leftBounds != null && startSnap.axisStart(leftBounds) < -2f;
            boolean rightAtViewportEdge = rightBounds != null
                    && startSnap.axisEnd(rightBounds) >= extent - startSnap.outerMarginPx - 4f
                    && startSnap.axisEnd(rightBounds) <= extent + 4f;
            boolean shrinkRight = rightWide && !growLeft
                    && (rightWindowIndex == n - 1 || leftClippedOffLeft || rightAtViewportEdge);
            if (shrinkRight) {
                targetIndex = rightWindowIndex;
                fromLeftEdge = true;
            } else {
                targetIndex = leftWindowIndex;
                fromLeftEdge = false;
            }
        }
        return resolveEdgeDrag(targetIndex, fromLeftEdge, deltaX, velocityX, startSnap, landscape);
    }

    /**
     * In a pair the two inner edges follow the same movement. In a ribbon the target
     * edge stays locked for the entire drag:
     * - {@code fromLeftEdge == true}: dragging left widens {@code windowIndex} while shifting
     *   all windows to its left rigidly leftward without changing their widths; dragging right
     *   shrinks {@code windowIndex} down to its minimum tier (never expands the left neighbor).
     * - {@code fromLeftEdge == false}: dragging right pushes trailing panes right. When
     *   shrinking next to the pinned end, the last pane fills the space released.
     */
    DragResolution resolveEdgeDrag(int windowIndex, boolean fromLeftEdge, float deltaX,
                                   LayoutSnapshot startSnap, boolean landscape) {
        return resolveEdgeDrag(windowIndex, fromLeftEdge, deltaX, 0f, startSnap, landscape);
    }

    DragResolution resolveEdgeDrag(int windowIndex, boolean fromLeftEdge, float deltaX,
                                   float velocityX, LayoutSnapshot startSnap, boolean landscape) {
        return resolveEdgeDrag(windowIndex, fromLeftEdge, deltaX, velocityX, startSnap, landscape, null);
    }

    DragResolution resolveEdgeDrag(int windowIndex, boolean fromLeftEdge, float deltaX,
                                   float velocityX, LayoutSnapshot startSnap, boolean landscape,
                                   WidthTier previousTier) {
        if (windowIndex < 0 || windowIndex >= size() || size() < 2 || enlarged() || startSnap == null
                || startSnap.viewportWidth <= 0f || startSnap.order.size() != size()
                || !order.get(windowIndex).equals(startSnap.order.get(windowIndex))) return null;
        boolean pair = startSnap.pairSplit;
        if (pair && windowIndex != (fromLeftEdge ? 1 : 0)) return null;
        float w = startSnap.axisExtent();
        float startFrac = widthFraction(order.get(windowIndex));
        float travel = fromLeftEdge ? -deltaX : deltaX;
        float widthDelta = travel;
        if (!pair) {
            // A centred ribbon moves both edges by half the width change. Invert that
            // mapping only for the portion of the gesture where the ribbon fits.
            float slack = w - startSnap.contentWidth - 2f * startSnap.outerMarginPx;
            widthDelta += slack >= 0f ? Math.min(travel, slack * 0.5f) : Math.min(0f, travel - slack);
        }
        List<WidthTier> tiers = widthTiers(landscape, size(), startSnap.compactPortrait, startSnap.vertical);
        float raw = startFrac + widthDelta / w;
        float previewFrac = clampDragWidth(raw, tiers, startFrac, pair);
        float velocity = (fromLeftEdge ? -velocityX : velocityX) / w;
        WidthTier nearest = tiers.get(nearestTierIndex(raw, tiers));
        WidthTier snapped = velocity == 0f || Math.abs(travel) < w * FLICK_MIN_TRAVEL
                ? nearest : snapTierWithVelocity(raw, startFrac, velocity, tiers);
        // Keep the indicated tier on release and suppress repeated ticks at a midpoint.
        if (previousTier != null && snapped == nearest && snapped != previousTier
                && Math.abs(raw - previousTier.fraction) - Math.abs(raw - snapped.fraction) < 2f * TIER_HYSTERESIS) {
            snapped = previousTier;
        }
        if (startFrac < tiers.get(0).fraction && snapped == nearest
                && Math.abs(raw - startFrac) < Math.abs(raw - nearest.fraction)) {
            snapped = null;
        }
        float previewScroll = pair ? 0f : anchoredScrollForResize(windowIndex, fromLeftEdge, previewFrac, startSnap);
        return new DragResolution(windowIndex, fromLeftEdge, previewFrac, snapped, previewScroll,
                fillIndex(windowIndex, fromLeftEdge, previewFrac, startSnap));
    }

    // Once the last pane is pinned to the right margin, shrinking the pane
    // immediately before it must not pull blank space in from the right.
    int fillIndex(int index, boolean fromLeftEdge, float fraction, LayoutSnapshot start) {
        if (fromLeftEdge || start.pairSplit || size() < 3 || index != size() - 2 || !start.scrollable
                || start.maxScroll - start.scrollX > 1f || fraction >= widthFraction(order.get(index))
                || start.isPartiallyOffScreen(order.get(index))) return -1;
        return index + 1;
    }

    private float fillFraction(int index, float fraction) {
        return clampWidth(widthFraction(order.get(index + 1)) + (widthFraction(order.get(index)) - fraction));
    }

    /** Use the gesture's original coordinates, never the focus or a newly revealed edge. */
    private float anchoredScrollForResize(int windowIndex, boolean fromLeftEdge, float targetWidthFrac,
                                          LayoutSnapshot start) {
        if (!fromLeftEdge) return start.scrollX;
        StageLayout.Bounds old = start.boundsOf(order.get(windowIndex));
        if (old == null) return start.scrollX;
        float extent = start.axisExtent();
        float change = Math.round(extent * targetWidthFrac) - start.axisSize(old);
        // A centred strip absorbs the change symmetrically. Only the change in
        // overflow translates the strip when its trailing edge is the stationary one.
        float excess = start.contentWidth + 2f * start.outerMarginPx - extent;
        return start.scrollX + Math.max(0f, excess + change) - start.maxScroll;
    }

    /** Commit a snapped width and its anchored scroll position atomically. */
    boolean commitResizedWidth(int windowIndex, boolean fromLeftEdge, float targetWidthFrac,
                               LayoutSnapshot startSnap, float viewportWidth, float viewportHeight,
                               float density, boolean immersive) {
        if (windowIndex < 0 || windowIndex >= size() || enlarged() || startSnap == null
                || viewportWidth != startSnap.viewportWidth || viewportHeight != startSnap.viewportHeight
                || !order.equals(startSnap.order)) return false;
        String id = order.get(windowIndex);
        if (startSnap.pairSplit) {
            if (windowIndex != (fromLeftEdge ? 1 : 0)) return false;
            return setWindowWidth(id, targetWidthFrac);
        }
        int fill = fillIndex(windowIndex, fromLeftEdge, targetWidthFrac, startSnap);
        float otherWidth = fill < 0 ? 0f : fillFraction(windowIndex, targetWidthFrac);
        if (!setWindowWidth(id, targetWidthFrac)) return false;
        if (fill >= 0) setWindowWidth(order.get(fill), otherWidth);
        focus(id);
        float anchored = anchoredScrollForResize(windowIndex, fromLeftEdge, widthFraction(id), startSnap);
        LayoutSnapshot next = layout(viewportWidth, viewportHeight, density, immersive);
        scrollX = clamp(anchored, 0f, next.maxScroll);
        LayoutSnapshot committed = layout(viewportWidth, viewportHeight, density, immersive);
        if (!committed.isOnScreen(id) || (snapsToMainWindow() && committed.isPartiallyOffScreen(id))) {
            scrollToReveal(id, viewportWidth, viewportHeight, density, immersive);
        }
        return true;
    }

    static List<WidthTier> widthTiers(boolean landscape) {
        return landscape ? LANDSCAPE_TIERS : PORTRAIT_TIERS;
    }

    static List<WidthTier> widthTiers(boolean landscape, int count) {
        return widthTiers(landscape, count, false);
    }

    static List<WidthTier> widthTiers(boolean landscape, int count, boolean compactPortrait) {
        return widthTiers(landscape, count, compactPortrait, false);
    }

    static List<WidthTier> widthTiers(boolean landscape, int count, boolean compactPortrait, boolean vertical) {
        if (vertical) return VERTICAL_TIERS;
        if (compactPortrait) return PHONE_PORTRAIT_TIERS;
        return count == 2 ? PAIR_TIERS : widthTiers(landscape);
    }

    static WidthTier snapTier(float rawFraction, boolean landscape) {
        return snapTier(rawFraction, landscape, 3, false, false);
    }

    static WidthTier snapTier(float rawFraction, boolean landscape, int count) {
        return snapTier(rawFraction, landscape, count, false, false);
    }

    static WidthTier snapTier(float rawFraction, boolean landscape, int count, boolean compactPortrait) {
        return snapTier(rawFraction, landscape, count, compactPortrait, false);
    }

    static WidthTier snapTier(float rawFraction, boolean landscape, int count,
                              boolean compactPortrait, boolean vertical) {
        List<WidthTier> tiers = widthTiers(landscape, count, compactPortrait, vertical);
        return tiers.get(nearestTierIndex(rawFraction, tiers));
    }

    /**
     * Snap with release-velocity awareness: a brisk flick (> 0.32 viewport-widths/sec after moving
     * at least 2.2% in that direction) advances or retreats to the next tier instead of snapping
     * sluggishly back to the starting tier.
     */
    static WidthTier snapTierWithVelocity(float rawFraction, float startFraction,
                                          float effectiveVelocityFracPerSec, boolean landscape) {
        return snapTierWithVelocity(rawFraction, startFraction, effectiveVelocityFracPerSec, widthTiers(landscape));
    }

    private static WidthTier snapTierWithVelocity(float rawFraction, float startFraction,
                                                 float effectiveVelocityFracPerSec, List<WidthTier> tiers) {
        int nearestIdx = nearestTierIndex(rawFraction, tiers);
        WidthTier nearest = tiers.get(nearestIdx);
        float flickThreshold = 0.32f;
        if (Math.abs(effectiveVelocityFracPerSec) < flickThreshold) return nearest;
        float moved = rawFraction - startFraction;
        if (effectiveVelocityFracPerSec > 0f && moved < FLICK_MIN_TRAVEL) return nearest;
        if (effectiveVelocityFracPerSec < 0f && moved > -FLICK_MIN_TRAVEL) return nearest;

        int startIdx = nearestTierIndex(startFraction, tiers);
        if (effectiveVelocityFracPerSec > 0f && nearestIdx <= startIdx && startIdx + 1 < tiers.size()) {
            return tiers.get(startIdx + 1);
        }
        if (effectiveVelocityFracPerSec < 0f && nearestIdx >= startIdx && startIdx - 1 >= 0) {
            return tiers.get(startIdx - 1);
        }
        return nearest;
    }

    private static int nearestTierIndex(float fraction, List<WidthTier> tiers) {
        int best = 0;
        float minDiff = Math.abs(fraction - tiers.get(0).fraction);
        for (int i = 1; i < tiers.size(); i++) {
            float diff = Math.abs(fraction - tiers.get(i).fraction);
            if (diff < minDiff) {
                minDiff = diff;
                best = i;
            }
        }
        return best;
    }

    static float snapWidth(float rawFraction, boolean landscape) {
        return snapTier(rawFraction, landscape).fraction;
    }

    /**
     * Clamp live drag width with gentle rubber-band travel beyond the first/last tier
     * and subtle monotonic magnetic detent near each discrete tier so crossing a tier feels crisp.
     */
    static float clampDragWidth(float rawFraction, boolean landscape) {
        return clampDragWidth(rawFraction, widthTiers(landscape), PRESET_HALF, false);
    }

    private static float clampDragWidth(float rawFraction, List<WidthTier> tiers, float startFraction, boolean pair) {
        // A compact pane can survive rotation or an even-fit command.
        float minTier = Math.min(startFraction, tiers.get(0).fraction);
        float maxTier = Math.max(startFraction, tiers.get(tiers.size() - 1).fraction);
        if (rawFraction < minTier) {
            return Math.max(Math.min(MIN_WIDTH_FRAC, minTier), minTier - (minTier - rawFraction) * 0.35f);
        }
        if (rawFraction > maxTier) {
            float limit = pair ? 1f - MIN_WIDTH_FRAC : MAX_WIDTH_FRAC;
            return Math.min(limit, maxTier + (rawFraction - maxTier) * 0.35f);
        }
        // A shared seam tracks the finger exactly between stops, snapping only on release.
        if (pair) return rawFraction;
        // Subtle monotonic magnetic pull within ±2.6% of any tier (zero jump, zero dead-zone).
        float magnetRadius = 0.026f;
        float magnetStrength = 0.38f;
        for (int i = 0; i < tiers.size(); i++) {
            float center = tiers.get(i).fraction;
            float dist = rawFraction - center;
            float abs = Math.abs(dist);
            if (abs < magnetRadius) {
                float t = abs / magnetRadius; // 0..1
                // Smooth cubic ease: slope stays strictly positive everywhere (monotonic).
                float smooth = t * (1f - magnetStrength * (1f - t) * (1f - t));
                return center + Math.copySign(smooth * magnetRadius, dist);
            }
        }
        return rawFraction;
    }

    static float defaultWidthForCount(int count, boolean landscape) {
        return defaultWidthForCount(count, landscape, false, false);
    }

    static float defaultWidthForCount(int count, boolean landscape, boolean compactPortrait) {
        return defaultWidthForCount(count, landscape, compactPortrait, false);
    }

    static float defaultWidthForCount(int count, boolean landscape, boolean compactPortrait, boolean vertical) {
        if (vertical) return VERTICAL_MAIN;
        if (compactPortrait) return PHONE_PORTRAIT_MAIN;
        if (count <= 2) return 0.5f;
        return landscape ? PRESET_COMPACT : PRESET_HALF;
    }

    private static float outerMarginPx(float viewportWidth, float viewportHeight, float density, boolean compact) {
        if (compact) {
            return Math.round(PHONE_PORTRAIT_OUTER_MARGIN_DP * density);
        }
        float base = Math.round(OUTER_MARGIN_DP * density);
        if (viewportWidth >= viewportHeight) {
            return Math.max(base, Math.round(viewportWidth * LANDSCAPE_OUTER_FRAC));
        }
        return base;
    }

    static float clampWidth(float fraction) {
        return clamp(fraction, MIN_WIDTH_FRAC, MAX_WIDTH_FRAC);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
