package cn.paperfly.workbench;

import cn.paperfly.workbench.model.OpenCanvasPair;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java geometry engine for Open Canvas (全景屏).
 *
 * Logical canvases depend on the scene and chosen arrangement, never focus, overview,
 * or a live preview.
 * - In the default 3-slot panoramic skeleton (useTrioPanoramic), all three slots share
 *   a full panoramic canvas (with unoccupied slots rendered as "+" cards by the overlay).
 * - On compact phones (portrait width < 600dp or landscape height < 500dp), the default
 *   3-slot panoramic mode sizes
 *   each window at 1:1 native pixel clarity while reserving comfortable side (~42dp) and
 *   vertical (~44–50dp) peek strips clear of system edge gestures.
 *   Manual phone layouts instead fit three interactive panes within the viewport.
 * - On wide tablets, authentic OPPO 2-app splits, 3-column, 2+1 T-stack, 2D 2+1, and
 *   3-full arrangements remain available alongside the default panoramic pose.
 */
final class OpenCanvasLayout {
    static final float GAP_DP = 8f;
    static final float EDGE_MARGIN_DP = 8f;
    static final float PHONE_SIDE_PEEK_DP = 42f;
    static final float PHONE_PORTRAIT_VERT_PEEK_DP = 50f;
    static final float PHONE_LANDSCAPE_VERT_PEEK_DP = 44f;
    static final float TRIO_TSTACK_SCALE = 0.908f;
    static final float TRIO_2D_SCALE = 0.920f;
    static final float OVERVIEW_PADDING_DP = 22f;
    static final float OVERVIEW_TOP_BAR_DP = 56f;
    static final float SPLIT_BREAKTHROUGH_LOW = 0.16f;
    static final float SPLIT_BREAKTHROUGH_HIGH = 0.84f;
    static final float TRI_EXPAND_WIDTH_RATIO = 0.58f;
    static final float TSTACK_EXPAND_THRESHOLD = 0.70f;
    static final float SEAM_SHRINK_LOW = 0.25f;
    static final float SEAM_SHRINK_HIGH = 0.75f;
    private static final float PHONE_SEAM_SWITCH_LOW = 0.72f;
    private static final float PHONE_SEAM_SWITCH_HIGH = 0.28f;
    private static final float PEEK_VISIBLE_THRESHOLD = 0.58f;
    private static final float THUMBNAIL_SCALE_THRESHOLD = 0.65f;

    enum PeekEdge { NONE, LEFT, RIGHT, TOP, BOTTOM }

    enum DividerRole {
        SPLIT_2,
        HALF_NEXT_TO_FULL,
        THUMBNAIL_ROW,
        SEAM_EXPANDED,
        TRI_COLUMN,
        TSTACK_TOP_PAIR,
        TSTACK_ROW
    }

    enum DragAction {
        NONE,
        SET_PAIR_POSITION,
        EXPAND_SLOT,
        SHRINK_SLOT,
        FOCUS_SLOT
    }

    static final class DividerSpec {
        final StageLayout.Bounds bounds;
        final int firstSlot;
        final int secondSlot;
        final boolean verticalBar;
        final DividerRole role;

        DividerSpec(StageLayout.Bounds bounds, int firstSlot, int secondSlot,
                    boolean verticalBar, DividerRole role) {
            this.bounds = bounds;
            this.firstSlot = firstSlot;
            this.secondSlot = secondSlot;
            this.verticalBar = verticalBar;
            this.role = role;
        }
    }

    static final class DividerDragOutcome {
        final StageLayout.Bounds[] previewRects;
        final float dividerCoord;
        final String hintText;
        final DragAction action;
        final int targetSlot;
        final float pairPosition;

        DividerDragOutcome(StageLayout.Bounds[] previewRects, float dividerCoord, String hintText,
                           DragAction action, int targetSlot) {
            this(previewRects, dividerCoord, hintText, action, targetSlot, Float.NaN);
        }

        private DividerDragOutcome(StageLayout.Bounds[] previewRects, float dividerCoord, String hintText,
                                   DragAction action, int targetSlot, float pairPosition) {
            this.previewRects = previewRects;
            this.dividerCoord = dividerCoord;
            this.hintText = hintText;
            this.action = action;
            this.targetSlot = targetSlot;
            this.pairPosition = pairPosition;
        }

        boolean highlighted() { return hintText != null && !hintText.isEmpty(); }
    }

    /** Reusable zero-allocation scratch buffer for high-frequency divider drag moves. */
    static final class DividerDragResult {
        int count;
        final float[] left = new float[OpenCanvasSession.MAX_VISIBLE];
        final float[] top = new float[OpenCanvasSession.MAX_VISIBLE];
        final float[] right = new float[OpenCanvasSession.MAX_VISIBLE];
        final float[] bottom = new float[OpenCanvasSession.MAX_VISIBLE];
        float dividerCoord;
        String hintText;
        DragAction action = DragAction.NONE;
        int targetSlot = -1;
        float pairPosition = Float.NaN;

        boolean highlighted() { return hintText != null && !hintText.isEmpty(); }

        void resetFrom(StageLayout.Bounds[] rects, int slotCount, float coord) {
            count = Math.min(OpenCanvasSession.MAX_VISIBLE, slotCount);
            for (int i = 0; i < count; i++) {
                StageLayout.Bounds r = rects[i];
                left[i] = r.left;
                top[i] = r.top;
                right[i] = r.right;
                bottom[i] = r.bottom;
            }
            dividerCoord = coord;
            hintText = null;
            action = DragAction.NONE;
            targetSlot = -1;
            pairPosition = Float.NaN;
        }

        void setRect(int slot, float l, float t, float r, float b) {
            left[slot] = l;
            top[slot] = t;
            right[slot] = r;
            bottom[slot] = b;
        }

        private void moveToward(int slot, float l, float t, float r, float b, float progress) {
            left[slot] += (l - left[slot]) * progress;
            top[slot] += (t - top[slot]) * progress;
            right[slot] += (r - right[slot]) * progress;
            bottom[slot] += (b - bottom[slot]) * progress;
        }

        void finish(float coord, String hint, DragAction nextAction, int target, float pairPos) {
            dividerCoord = coord;
            hintText = hint;
            action = nextAction;
            targetSlot = target;
            pairPosition = pairPos;
        }

        DividerDragOutcome toOutcome() {
            StageLayout.Bounds[] rects = new StageLayout.Bounds[count];
            for (int i = 0; i < count; i++) {
                rects[i] = new StageLayout.Bounds(left[i], top[i], right[i], bottom[i]);
            }
            return new DividerDragOutcome(rects, dividerCoord, hintText, action, targetSlot, pairPosition);
        }
    }

    static boolean isCompactPhone(int width, int height, float density) {
        return width > 0 && height > 0 && density > 0f
                && (StageLayout.isPhonePortrait(width, height, density)
                || StageLayout.isPhoneLandscape(width, height, density));
    }

    private final int sceneWidth;
    private final int sceneHeight;
    private final float density;
    private final boolean portrait;
    private final boolean compactPhone;
    private final boolean stacked;
    private final boolean panoramicTrio;
    private final boolean useTrioPanoramic;
    private final boolean leftStack;
    private final float gap;
    private final float edgeMargin;
    private final int slotCount;
    private final int focusedSlot;
    private final boolean overview;
    private final boolean[] expanded;
    private final boolean[] occupied;
    private final OpenCanvasPair pair;
    private final StageLayout.Bounds[] canvasPanes;
    private final StageLayout.Bounds[] screenRects;
    private final PeekEdge[] peekEdges;
    private final boolean[] thumbnails;
    private final DividerSpec[] dividers;

    OpenCanvasLayout(int width, int height, float density, int slotCount, int focusedSlot,
                     boolean overview, boolean[] expandedFlags, OpenCanvasPair pair) {
        this(width, height, density, slotCount, focusedSlot, overview, expandedFlags, null,
                allExpanded(slotCount, expandedFlags), pair);
    }

    OpenCanvasLayout(int width, int height, float density, int slotCount, int focusedSlot,
                     boolean overview, boolean[] expandedFlags, boolean[] occupiedFlags,
                     boolean panoramicTrio, OpenCanvasPair pair) {
        if (width < 0 || height < 0 || !Float.isFinite(density) || density <= 0f
                || slotCount < 0 || slotCount > OpenCanvasSession.MAX_VISIBLE) {
            throw new IllegalArgumentException("Invalid OpenCanvas dimensions");
        }
        this.sceneWidth = width;
        this.sceneHeight = height;
        this.density = density;
        this.portrait = height > width;
        this.compactPhone = isCompactPhone(width, height, density);
        this.stacked = slotCount == 2 && (compactPhone ? portrait : pair.stacked(width, height));
        this.slotCount = slotCount;
        this.focusedSlot = slotCount == 0 ? -1 : Math.max(0, Math.min(slotCount - 1, focusedSlot));
        this.overview = overview && slotCount >= 2;
        this.pair = pair;
        this.panoramicTrio = panoramicTrio && slotCount == OpenCanvasSession.MAX_VISIBLE;

        this.expanded = new boolean[slotCount];
        this.occupied = new boolean[slotCount];
        int expCount = 0;
        for (int i = 0; i < slotCount; i++) {
            this.occupied[i] = occupiedFlags == null || (i < occupiedFlags.length && occupiedFlags[i]);
            this.expanded[i] = this.panoramicTrio
                    || (expandedFlags != null && i < expandedFlags.length && expandedFlags[i]);
            if (this.expanded[i]) expCount++;
        }
        // Keep expanded[] unmodified so layout caching in matches() stays an exact O(1) hit.
        this.useTrioPanoramic = slotCount == OpenCanvasSession.MAX_VISIBLE
                && (this.panoramicTrio || expCount == OpenCanvasSession.MAX_VISIBLE);
        this.leftStack = !compactPhone && !this.overview && slotCount == 3 && !useTrioPanoramic && expCount == 2;
        int effectiveExpCount = this.useTrioPanoramic ? OpenCanvasSession.MAX_VISIBLE : expCount;

        float minSide = Math.max(0f, Math.min(width, height));
        this.gap = Math.min(Math.round(GAP_DP * density), Math.max(0f, minSide - 4f) / 6f);
        this.edgeMargin = Math.min(Math.round(EDGE_MARGIN_DP * density), Math.max(0f, minSide - 4f) / 6f);

        this.canvasPanes = new StageLayout.Bounds[slotCount];
        this.screenRects = new StageLayout.Bounds[slotCount];
        this.peekEdges = new PeekEdge[slotCount];
        this.thumbnails = new boolean[slotCount];

        float W = Math.max(1f, width);
        float H = Math.max(1f, height);

        // 1. Compute logical canvas sizes (NEVER depends on focusedSlot or overview!)
        computeCanvasPanes(W, H, effectiveExpCount);

        // 2. Compute screen rects, overview rects, and dividers.
        DividerSpec[] builtDividers = new DividerSpec[0];

        if (slotCount == 1) {
            screenRects[0] = new StageLayout.Bounds(0f, 0f, W, H);
        } else if (this.overview && width > 0 && height > 0) {
            computeOverviewRects(W, H, effectiveExpCount);
        } else if (slotCount == 2) {
            float first = extent(canvasPanes[0]), second = extent(canvasPanes[1]);
            // Only the viewport moves on a peek tap. Anchor the focused pane on its outer edge.
            float end = effectiveExpCount == 0 || this.focusedSlot == 0 ? first : (stacked ? H : W) - gap - second;
            screenRects[0] = pairRect(end - first, end);
            screenRects[1] = pairRect(end + gap, end + gap + second);
            if (occupied[0] && occupied[1]) {
                builtDividers = new DividerSpec[]{
                        new DividerSpec(pairRect(end, end + gap), 0, 1, !stacked, DividerRole.SPLIT_2)
                };
            }
        } else if (slotCount == 3) {
            if (this.useTrioPanoramic) {
                builtDividers = layoutTrioPanoramic(W, H);
            } else if (expCount == 0) {
                // 3-column (or 3-row in portrait) equal split at 1.0x with TWO dividers.
                if (portrait) {
                    float h = canvasPanes[0].height();
                    screenRects[0] = new StageLayout.Bounds(0f, 0f, W, h);
                    screenRects[1] = new StageLayout.Bounds(0f, h + gap, W, h * 2f + gap);
                    screenRects[2] = new StageLayout.Bounds(0f, (h + gap) * 2f, W, H);
                    builtDividers = new DividerSpec[]{
                            new DividerSpec(new StageLayout.Bounds(0f, h, W, h + gap), 0, 1, false, DividerRole.TRI_COLUMN),
                            new DividerSpec(new StageLayout.Bounds(0f, h * 2f + gap, W, (h + gap) * 2f), 1, 2, false, DividerRole.TRI_COLUMN)
                    };
                } else {
                    float w = canvasPanes[0].width();
                    screenRects[0] = new StageLayout.Bounds(0f, 0f, w, H);
                    screenRects[1] = new StageLayout.Bounds(w + gap, 0f, w * 2f + gap, H);
                    screenRects[2] = new StageLayout.Bounds((w + gap) * 2f, 0f, W, H);
                    builtDividers = new DividerSpec[]{
                            new DividerSpec(new StageLayout.Bounds(w, 0f, w + gap, H), 0, 1, true, DividerRole.TRI_COLUMN),
                            new DividerSpec(new StageLayout.Bounds(w * 2f + gap, 0f, (w + gap) * 2f, H), 1, 2, true, DividerRole.TRI_COLUMN)
                    };
                }
            } else if (compactPhone) {
                System.arraycopy(canvasPanes, 0, screenRects, 0, slotCount);
            } else if (expCount == 1) {
                // 1 FULL + 2 HALF -> Classic 2+1 T-stack (上二下一) at ~0.908x!
                int bot = firstExpandedSlot();
                int topA = firstNonExpandedSlot(-1);
                int topB = firstNonExpandedSlot(topA);
                float s = TRIO_TSTACK_SCALE;
                float rowW = W * s;
                float rowH = H * s;
                float sideM = (W - rowW) / 2f;
                float halfW = (rowW - gap) / 2f;
                if (this.focusedSlot == bot) {
                    float botTop = H - edgeMargin - rowH;
                    float topBot = botTop - gap;
                    float topTop = topBot - rowH;
                    screenRects[topA] = new StageLayout.Bounds(sideM, topTop, sideM + halfW, topBot);
                    screenRects[topB] = new StageLayout.Bounds(sideM + halfW + gap, topTop, sideM + rowW, topBot);
                    screenRects[bot] = new StageLayout.Bounds(sideM, botTop, sideM + rowW, H - edgeMargin);
                    builtDividers = new DividerSpec[]{
                            new DividerSpec(new StageLayout.Bounds(sideM, topBot, sideM + rowW, botTop),
                                    topA, bot, false, DividerRole.TSTACK_ROW)
                    };
                } else {
                    float topTop = edgeMargin;
                    float topBot = topTop + rowH;
                    float botTop = topBot + gap;
                    screenRects[topA] = new StageLayout.Bounds(sideM, topTop, sideM + halfW, topBot);
                    screenRects[topB] = new StageLayout.Bounds(sideM + halfW + gap, topTop, sideM + rowW, topBot);
                    screenRects[bot] = new StageLayout.Bounds(sideM, botTop, sideM + rowW, botTop + rowH);
                    builtDividers = new DividerSpec[]{
                            new DividerSpec(new StageLayout.Bounds(sideM + halfW, topTop, sideM + halfW + gap, topBot),
                                    topA, topB, true, DividerRole.TSTACK_TOP_PAIR),
                            new DividerSpec(new StageLayout.Bounds(sideM, topBot, sideM + rowW, botTop),
                                    topA, bot, false, DividerRole.TSTACK_ROW)
                    };
                }
            } else {
                // 2 FULL + 1 HALF -> 2D Canvas (左二右一)!
                int rightHalf = firstNonExpandedSlot(-1);
                int leftTop = firstExpandedSlot();
                int leftBot = nextExpandedSlot(leftTop);
                float s = TRIO_2D_SCALE;
                float wExp = W * s;
                float hExp = H * s;

                if (this.focusedSlot == rightHalf) {
                    float padX = Math.max(edgeMargin, W * 0.014f);
                    float padY = edgeMargin;
                    float availH = Math.max(2f, H - padY * 2f);
                    float availW = Math.max(2f, W - padX * 2f - gap);
                    float leftColW = availW * 0.5f;
                    float rightColW = availW - leftColW;
                    float cellH = Math.max(1f, (availH - gap) / 2f);
                    float thumbScale = Math.min(leftColW / W, cellH / H);
                    float thumbW = W * thumbScale;
                    float thumbH = H * thumbScale;
                    float leftX = padX + (leftColW - thumbW) / 2f;
                    float topY = padY + (availH - (thumbH * 2f + gap)) / 2f;
                    screenRects[leftTop] = new StageLayout.Bounds(leftX, topY, leftX + thumbW, topY + thumbH);
                    screenRects[leftBot] = new StageLayout.Bounds(leftX, topY + thumbH + gap, leftX + thumbW, topY + thumbH * 2f + gap);
                    screenRects[rightHalf] = new StageLayout.Bounds(padX + leftColW + gap, padY,
                            padX + leftColW + gap + rightColW, padY + availH);
                    builtDividers = new DividerSpec[]{
                            new DividerSpec(new StageLayout.Bounds(padX + leftColW, padY,
                                    padX + leftColW + gap, padY + availH), leftTop, rightHalf, true, DividerRole.HALF_NEXT_TO_FULL),
                            new DividerSpec(new StageLayout.Bounds(leftX, screenRects[leftTop].bottom,
                                    leftX + thumbW, screenRects[leftBot].top), leftTop, leftBot, false, DividerRole.THUMBNAIL_ROW)
                    };
                } else if (this.focusedSlot == leftTop) {
                    float halfW = canvasPanes[rightHalf].width();
                    screenRects[leftTop] = new StageLayout.Bounds(0f, 0f, wExp, hExp);
                    screenRects[leftBot] = new StageLayout.Bounds(0f, hExp + gap, wExp, hExp * 2f + gap);
                    screenRects[rightHalf] = new StageLayout.Bounds(wExp + gap, 0f, wExp + gap + halfW, H);
                    builtDividers = new DividerSpec[]{
                            new DividerSpec(new StageLayout.Bounds(wExp, 0f, wExp + gap, H),
                                    leftTop, rightHalf, true, DividerRole.SEAM_EXPANDED),
                            new DividerSpec(new StageLayout.Bounds(0f, hExp, wExp, hExp + gap),
                                    leftTop, leftBot, false, DividerRole.TSTACK_ROW)
                    };
                } else {
                    float halfW = canvasPanes[rightHalf].width();
                    float botTop = H - hExp;
                    screenRects[leftBot] = new StageLayout.Bounds(0f, botTop, wExp, H);
                    screenRects[leftTop] = new StageLayout.Bounds(0f, botTop - gap - hExp, wExp, botTop - gap);
                    screenRects[rightHalf] = new StageLayout.Bounds(wExp + gap, 0f, wExp + gap + halfW, H);
                    builtDividers = new DividerSpec[]{
                            new DividerSpec(new StageLayout.Bounds(wExp, 0f, wExp + gap, H),
                                    leftBot, rightHalf, true, DividerRole.SEAM_EXPANDED),
                            new DividerSpec(new StageLayout.Bounds(0f, botTop - gap, wExp, botTop),
                                    leftTop, leftBot, false, DividerRole.TSTACK_ROW)
                    };
                }
            }
        }

        for (int i = 0; i < slotCount; i++) {
            peekEdges[i] = this.overview ? PeekEdge.NONE : detectPeekEdge(screenRects[i], width, height);
            // Even a partly clipped pane that is more than 58% visible needs a way back in.
            if (slotCount == 2 && !this.overview && effectiveExpCount > 0 && i != this.focusedSlot) {
                peekEdges[i] = stacked ? (i == 0 ? PeekEdge.TOP : PeekEdge.BOTTOM)
                        : (i == 0 ? PeekEdge.LEFT : PeekEdge.RIGHT);
            }
            float scaleW = canvasPanes[i].width() > 0f ? screenRects[i].width() / canvasPanes[i].width() : 1f;
            thumbnails[i] = !this.overview && peekEdges[i] == PeekEdge.NONE && scaleW < THUMBNAIL_SCALE_THRESHOLD;
        }

        this.dividers = this.overview ? new DividerSpec[0] : builtDividers;
    }

    private DividerSpec[] layoutTrioPanoramic(float W, float H) {
        // Slot 0 = Top-Left, Slot 1 = Top-Right, Slot 2 = Bottom.
        // Dividers are only placed between two occupied live apps; empty "+" slots stay clean.
        List<DividerSpec> list = new ArrayList<>(2);
        if (compactPhone) {
            float paneW = canvasPanes[0].width();
            float paneH = canvasPanes[0].height();
            if (this.focusedSlot == 2) {
                float sideM = (W - paneW) / 2f;
                float botTop = H - paneH;
                float topBot = botTop - gap;
                float halfW = Math.max(1f, (paneW - gap) / 2f);
                float topScale = halfW / paneW;
                float topH = paneH * topScale;
                screenRects[0] = new StageLayout.Bounds(sideM, topBot - topH, sideM + halfW, topBot);
                screenRects[1] = new StageLayout.Bounds(sideM + halfW + gap, topBot - topH, sideM + paneW, topBot);
                screenRects[2] = new StageLayout.Bounds(sideM, botTop, sideM + paneW, H);
                if (occupied[2] && (occupied[0] || occupied[1])) {
                    int topTarget = occupied[0] ? 0 : 1;
                    list.add(new DividerSpec(new StageLayout.Bounds(sideM, topBot, sideM + paneW, botTop),
                            topTarget, 2, false, DividerRole.TSTACK_ROW));
                }
            } else if (this.focusedSlot == 0) {
                screenRects[0] = new StageLayout.Bounds(0f, 0f, paneW, paneH);
                screenRects[1] = new StageLayout.Bounds(paneW + gap, 0f, paneW * 2f + gap, paneH);
                screenRects[2] = new StageLayout.Bounds(0f, paneH + gap, paneW, paneH * 2f + gap);
                if (occupied[0] && occupied[1]) {
                    list.add(new DividerSpec(new StageLayout.Bounds(paneW, 0f, paneW + gap, paneH),
                            0, 1, true, DividerRole.SEAM_EXPANDED));
                }
                if (occupied[0] && occupied[2]) {
                    list.add(new DividerSpec(new StageLayout.Bounds(0f, paneH, paneW, paneH + gap),
                            0, 2, false, DividerRole.TSTACK_ROW));
                }
            } else {
                float l1 = W - paneW;
                screenRects[1] = new StageLayout.Bounds(l1, 0f, W, paneH);
                screenRects[0] = new StageLayout.Bounds(l1 - gap - paneW, 0f, l1 - gap, paneH);
                screenRects[2] = new StageLayout.Bounds(l1, paneH + gap, W, paneH * 2f + gap);
                if (occupied[0] && occupied[1]) {
                    list.add(new DividerSpec(new StageLayout.Bounds(l1 - gap, 0f, l1, paneH),
                            0, 1, true, DividerRole.SEAM_EXPANDED));
                }
                if (occupied[1] && occupied[2]) {
                    list.add(new DividerSpec(new StageLayout.Bounds(l1, paneH, W, paneH + gap),
                            1, 2, false, DividerRole.TSTACK_ROW));
                }
            }
            return list.toArray(new DividerSpec[0]);
        }

        // Wide tablet / foldable inner screen: preserve authentic OPPO 25b / 25c / 25d proportions.
        if (this.focusedSlot == 2) {
            float s = TRIO_TSTACK_SCALE;
            float rowW = W * s;
            float rowH = H * s;
            float sideM = (W - rowW) / 2f;
            float botTop = H - edgeMargin - rowH;
            float halfW = (rowW - gap) / 2f;
            float topScale = halfW / W;
            float topH = H * topScale;
            float topBot = botTop - gap;
            screenRects[0] = new StageLayout.Bounds(sideM, topBot - topH, sideM + halfW, topBot);
            screenRects[1] = new StageLayout.Bounds(sideM + halfW + gap, topBot - topH, sideM + rowW, topBot);
            screenRects[2] = new StageLayout.Bounds(sideM, botTop, sideM + rowW, H - edgeMargin);
            if (occupied[2] && (occupied[0] || occupied[1])) {
                int topTarget = occupied[0] ? 0 : 1;
                list.add(new DividerSpec(new StageLayout.Bounds(sideM, topBot, sideM + rowW, botTop),
                        topTarget, 2, false, DividerRole.TSTACK_ROW));
            }
        } else if (this.focusedSlot == 0) {
            float s = TRIO_2D_SCALE;
            float wExp = W * s;
            float hExp = H * s;
            screenRects[0] = new StageLayout.Bounds(0f, 0f, wExp, hExp);
            screenRects[1] = new StageLayout.Bounds(wExp + gap, 0f, wExp * 2f + gap, hExp);
            screenRects[2] = new StageLayout.Bounds(0f, hExp + gap, wExp, hExp * 2f + gap);
            if (occupied[0] && occupied[1]) {
                list.add(new DividerSpec(new StageLayout.Bounds(wExp, 0f, wExp + gap, hExp),
                        0, 1, true, DividerRole.SEAM_EXPANDED));
            }
            if (occupied[0] && occupied[2]) {
                list.add(new DividerSpec(new StageLayout.Bounds(0f, hExp, wExp, hExp + gap),
                        0, 2, false, DividerRole.TSTACK_ROW));
            }
        } else {
            float s = TRIO_2D_SCALE;
            float wExp = W * s;
            float hExp = H * s;
            float l1 = W - wExp;
            screenRects[1] = new StageLayout.Bounds(l1, 0f, W, hExp);
            screenRects[0] = new StageLayout.Bounds(l1 - gap - wExp, 0f, l1 - gap, hExp);
            screenRects[2] = new StageLayout.Bounds(l1, hExp + gap, W, hExp * 2f + gap);
            if (occupied[0] && occupied[1]) {
                list.add(new DividerSpec(new StageLayout.Bounds(l1 - gap, 0f, l1, hExp),
                        0, 1, true, DividerRole.SEAM_EXPANDED));
            }
            if (occupied[1] && occupied[2]) {
                list.add(new DividerSpec(new StageLayout.Bounds(l1, hExp, W, hExp + gap),
                        1, 2, false, DividerRole.TSTACK_ROW));
            }
        }
        return list.toArray(new DividerSpec[0]);
    }

    private static boolean allExpanded(int slotCount, boolean[] expandedFlags) {
        if (slotCount != OpenCanvasSession.MAX_VISIBLE || expandedFlags == null || expandedFlags.length < slotCount) {
            return false;
        }
        for (int i = 0; i < slotCount; i++) {
            if (!expandedFlags[i]) return false;
        }
        return true;
    }

    private StageLayout.Bounds pairRect(float start, float end) {
        return stacked ? new StageLayout.Bounds(0f, start, Math.max(1, sceneWidth), end)
                : new StageLayout.Bounds(start, 0f, end, Math.max(1, sceneHeight));
    }

    private float extent(StageLayout.Bounds rect) {
        return stacked ? rect.height() : rect.width();
    }

    // On phones the expansion flags identify the topology, not a cropped viewport.
    // Use the same cells for app sizes, hit targets and the overview transform.
    private void layoutPhoneGrid(StageLayout.Bounds[] cells, float w, float h, int expCount) {
        w = Math.max(2f, w);
        h = Math.max(2f, h);
        float midX = (w - gap) / 2f;
        float midY = (h - gap) / 2f;
        if (expCount == 1) {
            int first = firstNonExpandedSlot(-1);
            cells[first] = new StageLayout.Bounds(0, 0, midX, midY);
            cells[firstNonExpandedSlot(first)] = new StageLayout.Bounds(midX + gap, 0, w, midY);
            cells[firstExpandedSlot()] = new StageLayout.Bounds(0, midY + gap, w, h);
        } else {
            int first = firstExpandedSlot();
            cells[first] = new StageLayout.Bounds(0, 0, midX, midY);
            cells[nextExpandedSlot(first)] = new StageLayout.Bounds(0, midY + gap, midX, h);
            cells[firstNonExpandedSlot(-1)] = new StageLayout.Bounds(midX + gap, 0, w, h);
        }
    }

    private void computeCanvasPanes(float W, float H, int expCount) {
        if (slotCount == 0) return;
        if (slotCount == 1) {
            canvasPanes[0] = new StageLayout.Bounds(0f, 0f, W, H);
            return;
        }
        if (slotCount == 2) {
            float usable = Math.max(2f, (stacked ? H : W) - gap);
            // Round-trip the complementary share so swapping twice cannot move a
            // native-pixel canvas across a floor/rounding boundary.
            float second = 1f - pair.split();
            canvasPanes[0] = pairRect(0, Math.max(1f, usable * (expanded[0] ? pair.firstLarge() : 1f - second)));
            canvasPanes[1] = pairRect(0, Math.max(1f, usable * (expanded[1] ? pair.secondLarge() : second)));
            return;
        }
        // slotCount == 3
        if (useTrioPanoramic) {
            if (compactPhone) {
                float sidePeek = Math.min(Math.round(PHONE_SIDE_PEEK_DP * density), W * 0.16f);
                float vertPeekDp = portrait ? PHONE_PORTRAIT_VERT_PEEK_DP : PHONE_LANDSCAPE_VERT_PEEK_DP;
                float vertPeek = Math.min(Math.round(vertPeekDp * density), H * 0.14f);
                float paneW = Math.max(1f, W - sidePeek - gap);
                float paneH = Math.max(1f, H - vertPeek - gap);
                for (int i = 0; i < 3; i++) {
                    canvasPanes[i] = new StageLayout.Bounds(0f, 0f, paneW, paneH);
                }
            } else {
                for (int i = 0; i < 3; i++) {
                    canvasPanes[i] = new StageLayout.Bounds(0f, 0f, W, H);
                }
            }
        } else if (expCount == 0) {
            float thirdPrimary = Math.max(1f, ((portrait ? H : W) - gap * 2f) / 3f);
            for (int i = 0; i < 3; i++) {
                canvasPanes[i] = portrait
                        ? new StageLayout.Bounds(0f, 0f, W, thirdPrimary)
                        : new StageLayout.Bounds(0f, 0f, thirdPrimary, H);
            }
        } else if (compactPhone) {
            layoutPhoneGrid(canvasPanes, W, H, expCount);
        } else {
            float halfW = Math.max(1f, (W - gap) / 2f);
            for (int i = 0; i < 3; i++) {
                canvasPanes[i] = new StageLayout.Bounds(0f, 0f, expanded[i] ? W : halfW, H);
            }
        }
    }

    private void computeOverviewRects(float W, float H, int expCount) {
        // Place all windows (including empty "+" slots in panoramic trio) in their virtual 2D layout,
        // then fit cleanly into the Overview viewport.
        StageLayout.Bounds[] virtual = new StageLayout.Bounds[slotCount];
        if (slotCount == 2) {
            float start = extent(canvasPanes[0]) + gap;
            virtual[0] = canvasPanes[0];
            virtual[1] = pairRect(start, start + extent(canvasPanes[1]));
        } else if (useTrioPanoramic) {
            float vw = canvasPanes[0].width();
            float vh = canvasPanes[0].height();
            virtual[0] = new StageLayout.Bounds(0f, 0f, vw, vh);
            virtual[1] = new StageLayout.Bounds(vw + gap, 0f, vw * 2f + gap, vh);
            float botLeft = (vw * 2f + gap - vw) / 2f;
            virtual[2] = new StageLayout.Bounds(botLeft, vh + gap, botLeft + vw, vh * 2f + gap);
        } else if (expCount == 0) {
            float cursor = 0f;
            for (int i = 0; i < 3; i++) {
                if (portrait) {
                    float h = canvasPanes[i].height();
                    virtual[i] = new StageLayout.Bounds(0f, cursor, W, cursor + h);
                    cursor += h + gap;
                } else {
                    float w = canvasPanes[i].width();
                    virtual[i] = new StageLayout.Bounds(cursor, 0f, cursor + w, H);
                    cursor += w + gap;
                }
            }
        } else if (compactPhone) {
            System.arraycopy(canvasPanes, 0, virtual, 0, slotCount);
        } else if (expCount == 1) {
            int bot = firstExpandedSlot();
            int topA = firstNonExpandedSlot(-1);
            int topB = firstNonExpandedSlot(topA);
            float halfW = (W - gap) / 2f;
            virtual[topA] = new StageLayout.Bounds(0f, 0f, halfW, H);
            virtual[topB] = new StageLayout.Bounds(halfW + gap, 0f, W, H);
            virtual[bot] = new StageLayout.Bounds(0f, H + gap, W, H * 2f + gap);
        } else {
            int rightHalf = firstNonExpandedSlot(-1);
            int leftTop = firstExpandedSlot();
            int leftBot = nextExpandedSlot(leftTop);
            float totalH = H * 2f + gap;
            float rightW = totalH * (canvasPanes[rightHalf].width() / H);
            virtual[leftTop] = new StageLayout.Bounds(0f, 0f, W, H);
            virtual[leftBot] = new StageLayout.Bounds(0f, H + gap, W, totalH);
            virtual[rightHalf] = new StageLayout.Bounds(W + gap, 0f, W + gap + rightW, totalH);
        }

        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < slotCount; i++) {
            if (virtual[i].left < minX) minX = virtual[i].left;
            if (virtual[i].top < minY) minY = virtual[i].top;
            if (virtual[i].right > maxX) maxX = virtual[i].right;
            if (virtual[i].bottom > maxY) maxY = virtual[i].bottom;
        }
        float unionW = Math.max(1f, maxX - minX);
        float unionH = Math.max(1f, maxY - minY);
        float pad = Math.min(Math.round(OVERVIEW_PADDING_DP * density), Math.min(W, H) * 0.1f);
        float topBar = Math.min(Math.round(OVERVIEW_TOP_BAR_DP * density), H * 0.22f);
        float availW = Math.max(1f, W - pad * 2f);
        float availH = Math.max(1f, H - topBar - pad * 2f);
        float scale = Math.min(0.86f, Math.min(availW / unionW, availH / unionH));
        float scaledW = unionW * scale;
        float scaledH = unionH * scale;
        float originX = (W - scaledW) / 2f;
        float originY = topBar + pad + (availH - scaledH) / 2f;
        for (int i = 0; i < slotCount; i++) {
            StageLayout.Bounds vr = virtual[i];
            screenRects[i] = new StageLayout.Bounds(
                    originX + (vr.left - minX) * scale,
                    originY + (vr.top - minY) * scale,
                    originX + (vr.right - minX) * scale,
                    originY + (vr.bottom - minY) * scale);
        }
    }

    /**
     * Resolves live preview geometry + commit action while dragging divider {@code dividerIndex}
     * to screen-local coordinate {@code pointerCoord} (X for vertical bar, Y for horizontal bar).
     */
    DividerDragOutcome resolveDividerDrag(int dividerIndex, float pointerCoord) {
        DividerDragResult result = new DividerDragResult();
        resolveDividerDragInto(dividerIndex, pointerCoord, result);
        return result.toOutcome();
    }

    /** Zero-allocation divider drag resolution into a caller-owned {@link DividerDragResult}. */
    void resolveDividerDragInto(int dividerIndex, float pointerCoord, DividerDragResult out) {
        out.resetFrom(screenRects, slotCount, pointerCoord);
        if (dividerIndex < 0 || dividerIndex >= dividers.length || slotCount < 2) {
            return;
        }
        DividerSpec div = dividers[dividerIndex];
        float primary = div.verticalBar ? Math.max(1f, sceneWidth) : Math.max(1f, sceneHeight);
        float clampedCoord = Math.max(gap, Math.min(primary - gap, pointerCoord));
        float rawFrac = clampedCoord / primary;
        float halfGap = gap / 2f;

        switch (div.role) {
            case SPLIT_2: {
                float usable = Math.max(2f, primary - gap);
                float position = OpenCanvasPair.position((clampedCoord - halfGap) / usable);
                float end = position * usable;
                float min = usable * OpenCanvasPair.MIN_SPLIT;
                float firstMin = isPeeking(0) ? extent(canvasPanes[0]) : min;
                float secondMin = isPeeking(1) ? extent(canvasPanes[1]) : min;
                float s0 = Math.min(0f, end - firstMin);
                float e1 = Math.max(primary, end + gap + secondMin);
                if (stacked) {
                    float w = Math.max(1, sceneWidth);
                    out.setRect(0, 0f, s0, w, end);
                    out.setRect(1, 0f, end + gap, w, e1);
                } else {
                    float h = Math.max(1, sceneHeight);
                    out.setRect(0, s0, 0f, end, h);
                    out.setRect(1, end + gap, 0f, e1, h);
                }
                String hint = position == .3f ? "3 : 7" : position == .5f ? "5 : 5" : position == .7f ? "7 : 3" : null;
                out.finish(end + halfGap, hint, DragAction.SET_PAIR_POSITION, -1, position);
                return;
            }
            case HALF_NEXT_TO_FULL: {
                int rightHalf = div.secondSlot;
                float delta = clampedCoord - (div.bounds.left + div.bounds.right) / 2f;
                for (int i = 0; i < 3; i++) {
                    StageLayout.Bounds r = screenRects[i];
                    if (i == rightHalf) {
                        out.setRect(i, Math.max(gap, r.left + delta), r.top, r.right, r.bottom);
                    } else {
                        out.setRect(i, r.left + delta, r.top, r.right + delta, r.bottom);
                    }
                }
                if (rawFrac <= SPLIT_BREAKTHROUGH_LOW) {
                    out.finish(clampedCoord, "松手放大窗口", DragAction.EXPAND_SLOT, rightHalf, Float.NaN);
                } else if (rawFrac >= SPLIT_BREAKTHROUGH_HIGH) {
                    out.finish(clampedCoord, "松手切换大窗", DragAction.FOCUS_SLOT, div.firstSlot, Float.NaN);
                } else {
                    out.finish(clampedCoord, null, DragAction.NONE, -1, Float.NaN);
                }
                return;
            }
            case THUMBNAIL_ROW: {
                // Neither thumbnail has focus. Follow the seam toward the same geometry as
                // tapping the growing window, leaving a neutral zone around the folded pose.
                float center = (div.bounds.top + div.bounds.bottom) * .5f;
                boolean down = clampedCoord > center;
                float w = sceneWidth * TRIO_2D_SCALE, h = sceneHeight * TRIO_2D_SCALE;
                float end = down ? h + halfGap : sceneHeight - h - halfGap;
                float progress = Math.min(1f, Math.abs(clampedCoord - center) / Math.max(1f, Math.abs(end - center)));
                float y = end - halfGap;
                out.moveToward(div.firstSlot, 0f, y - h, w, y, progress);
                out.moveToward(div.secondSlot, 0f, y + gap, w, y + gap + h, progress);
                out.moveToward(focusedSlot, w + gap, 0f, w + gap + canvasPanes[focusedSlot].width(), sceneHeight, progress);
                float seam = center + (end - center) * progress;
                if (rawFrac >= TSTACK_EXPAND_THRESHOLD) {
                    out.finish(seam, "松手切换上方窗口", DragAction.FOCUS_SLOT, div.firstSlot, Float.NaN);
                } else if (rawFrac <= 1f - TSTACK_EXPAND_THRESHOLD) {
                    out.finish(seam, "松手切换下方窗口", DragAction.FOCUS_SLOT, div.secondSlot, Float.NaN);
                } else {
                    out.finish(seam, null, DragAction.NONE, -1, Float.NaN);
                }
                return;
            }
            case SEAM_EXPANDED: {
                int first = div.firstSlot;
                int second = div.secondSlot;
                boolean focusedIsFirst = focusedSlot == first;
                int neighbor = focusedIsFirst ? second : first;
                if (compactPhone) {
                    // Compact phones never squash a panoramic window along the seam axis:
                    // translate all slots together at exact 1:1 width & height to preview switching.
                    float origCenter = div.verticalBar
                            ? (div.bounds.left + div.bounds.right) * 0.5f
                            : (div.bounds.top + div.bounds.bottom) * 0.5f;
                    float delta = clampedCoord - origCenter;
                    if (div.verticalBar) {
                        for (int i = 0; i < slotCount; i++) {
                            StageLayout.Bounds r = screenRects[i];
                            out.setRect(i, r.left + delta, r.top, r.right + delta, r.bottom);
                        }
                    } else {
                        for (int i = 0; i < slotCount; i++) {
                            StageLayout.Bounds r = screenRects[i];
                            out.setRect(i, r.left, r.top + delta, r.right, r.bottom + delta);
                        }
                    }
                    boolean switchNeighbor = focusedIsFirst
                            ? rawFrac <= PHONE_SEAM_SWITCH_LOW
                            : rawFrac >= PHONE_SEAM_SWITCH_HIGH;
                    out.finish(clampedCoord,
                            switchNeighbor ? "松手切换大窗" : null,
                            switchNeighbor ? DragAction.FOCUS_SLOT : DragAction.NONE,
                            switchNeighbor ? neighbor : -1,
                            Float.NaN);
                    return;
                }
                StageLayout.Bounds rFirst = screenRects[first];
                StageLayout.Bounds rSecond = screenRects[second];
                if (div.verticalBar) {
                    if (focusedIsFirst) {
                        float wSecond = rSecond.width();
                        float newRight = Math.max(rFirst.left + primary * 0.2f, clampedCoord - halfGap);
                        out.setRect(first, rFirst.left, rFirst.top, newRight, rFirst.bottom);
                        out.setRect(second, newRight + gap, rSecond.top, newRight + gap + wSecond, rSecond.bottom);
                    } else {
                        float wFirst = rFirst.width();
                        float newLeft = Math.min(rSecond.right - primary * 0.2f, clampedCoord + halfGap);
                        out.setRect(second, newLeft, rSecond.top, rSecond.right, rSecond.bottom);
                        out.setRect(first, newLeft - gap - wFirst, rFirst.top, newLeft - gap, rFirst.bottom);
                    }
                } else {
                    if (focusedIsFirst) {
                        float hSecond = rSecond.height();
                        float newBot = Math.max(rFirst.top + primary * 0.2f, clampedCoord - halfGap);
                        out.setRect(first, rFirst.left, rFirst.top, rFirst.right, newBot);
                        out.setRect(second, rSecond.left, newBot + gap, rSecond.right, newBot + gap + hSecond);
                    } else {
                        float hFirst = rFirst.height();
                        float newTop = Math.min(rSecond.bottom - primary * 0.2f, clampedCoord + halfGap);
                        out.setRect(second, rSecond.left, newTop, rSecond.right, rSecond.bottom);
                        out.setRect(first, rFirst.left, newTop - gap - hFirst, rFirst.right, newTop - gap);
                    }
                }
                boolean crossedOpposite = focusedIsFirst ? rawFrac <= SPLIT_BREAKTHROUGH_LOW : rawFrac >= SPLIT_BREAKTHROUGH_HIGH;
                boolean neighborExpanded = useTrioPanoramic || expanded[neighbor];
                if (crossedOpposite) {
                    out.finish(clampedCoord,
                            neighborExpanded ? "松手切换大窗" : "松手进入虚拟屏",
                            neighborExpanded ? DragAction.FOCUS_SLOT : DragAction.EXPAND_SLOT,
                            neighbor, Float.NaN);
                } else if (rawFrac >= SEAM_SHRINK_LOW && rawFrac <= SEAM_SHRINK_HIGH) {
                    out.finish(clampedCoord, "松手恢复半屏", DragAction.SHRINK_SLOT, focusedSlot, Float.NaN);
                } else {
                    out.finish(clampedCoord, null, DragAction.NONE, -1, Float.NaN);
                }
                return;
            }
            case TRI_COLUMN: {
                float origDivCenter = div.verticalBar
                        ? (div.bounds.left + div.bounds.right) / 2f
                        : (div.bounds.top + div.bounds.bottom) / 2f;
                float delta = clampedCoord - origDivCenter;
                int leftSlot = div.firstSlot;
                int rightSlot = div.secondSlot;
                if (delta >= 0f) {
                    if (div.verticalBar) {
                        out.setRect(leftSlot, screenRects[leftSlot].left, 0f,
                                screenRects[leftSlot].right + delta, sceneHeight);
                        for (int i = leftSlot + 1; i < 3; i++) {
                            out.setRect(i, screenRects[i].left + delta, 0f,
                                    screenRects[i].right + delta, sceneHeight);
                        }
                    } else {
                        out.setRect(leftSlot, 0f, screenRects[leftSlot].top,
                                sceneWidth, screenRects[leftSlot].bottom + delta);
                        for (int i = leftSlot + 1; i < 3; i++) {
                            out.setRect(i, 0f, screenRects[i].top + delta,
                                    sceneWidth, screenRects[i].bottom + delta);
                        }
                    }
                    float newExtent = div.verticalBar
                            ? out.right[leftSlot] - out.left[leftSlot]
                            : out.bottom[leftSlot] - out.top[leftSlot];
                    if (newExtent >= primary * TRI_EXPAND_WIDTH_RATIO) {
                        out.finish(clampedCoord, "松手放大窗口", DragAction.EXPAND_SLOT, leftSlot, Float.NaN);
                        return;
                    }
                } else {
                    if (div.verticalBar) {
                        out.setRect(rightSlot, screenRects[rightSlot].left + delta, 0f,
                                screenRects[rightSlot].right, sceneHeight);
                        for (int i = 0; i < rightSlot; i++) {
                            out.setRect(i, screenRects[i].left + delta, 0f,
                                    screenRects[i].right + delta, sceneHeight);
                        }
                    } else {
                        out.setRect(rightSlot, 0f, screenRects[rightSlot].top + delta,
                                sceneWidth, screenRects[rightSlot].bottom);
                        for (int i = 0; i < rightSlot; i++) {
                            out.setRect(i, 0f, screenRects[i].top + delta,
                                    sceneWidth, screenRects[i].bottom + delta);
                        }
                    }
                    float newExtent = div.verticalBar
                            ? out.right[rightSlot] - out.left[rightSlot]
                            : out.bottom[rightSlot] - out.top[rightSlot];
                    if (newExtent >= primary * TRI_EXPAND_WIDTH_RATIO) {
                        out.finish(clampedCoord, "松手放大窗口", DragAction.EXPAND_SLOT, rightSlot, Float.NaN);
                        return;
                    }
                }
                out.finish(clampedCoord, null, DragAction.NONE, -1, Float.NaN);
                return;
            }
            case TSTACK_TOP_PAIR: {
                int topA = div.firstSlot;
                int topB = div.secondSlot;
                float origDivCenter = (div.bounds.left + div.bounds.right) / 2f;
                float delta = clampedCoord - origDivCenter;
                StageLayout.Bounds rA = screenRects[topA];
                StageLayout.Bounds rB = screenRects[topB];
                if (delta >= 0f) {
                    out.setRect(topA, rA.left, rA.top, rA.right + delta, rA.bottom);
                    out.setRect(topB, rB.left + delta, rB.top, rB.right + delta, rB.bottom);
                    if (rawFrac >= TSTACK_EXPAND_THRESHOLD) {
                        out.finish(clampedCoord, "松手放大窗口", DragAction.EXPAND_SLOT, topA, Float.NaN);
                        return;
                    }
                } else {
                    out.setRect(topB, rB.left + delta, rB.top, rB.right, rB.bottom);
                    out.setRect(topA, rA.left + delta, rA.top, rA.right + delta, rA.bottom);
                    if (rawFrac <= 1f - TSTACK_EXPAND_THRESHOLD) {
                        out.finish(clampedCoord, "松手放大窗口", DragAction.EXPAND_SLOT, topB, Float.NaN);
                        return;
                    }
                }
                out.finish(clampedCoord, null, DragAction.NONE, -1, Float.NaN);
                return;
            }
            case TSTACK_ROW: {
                float origDivY = (div.bounds.top + div.bounds.bottom) / 2f;
                float deltaY = clampedCoord - origDivY;
                boolean topRowFocused = focusedSlot != div.secondSlot;
                for (int i = 0; i < slotCount; i++) {
                    StageLayout.Bounds r = screenRects[i];
                    if (!useTrioPanoramic && expandedCount() == 2 && !expanded[i]) continue;
                    out.setRect(i, r.left, r.top + deltaY, r.right, r.bottom + deltaY);
                }
                if (topRowFocused && rawFrac <= 0.72f) {
                    out.finish(clampedCoord, "松手切换下方大窗", DragAction.FOCUS_SLOT, div.secondSlot, Float.NaN);
                } else if (!topRowFocused && rawFrac >= 0.28f) {
                    out.finish(clampedCoord, "松手切换上方窗口", DragAction.FOCUS_SLOT, div.firstSlot, Float.NaN);
                } else {
                    out.finish(clampedCoord, null, DragAction.NONE, -1, Float.NaN);
                }
                return;
            }
            default:
                out.finish(clampedCoord, null, DragAction.NONE, -1, Float.NaN);
        }
    }

    private int expandedCount() {
        int n = 0;
        for (boolean e : expanded) if (e) n++;
        return n;
    }

    private int firstExpandedSlot() {
        for (int i = 0; i < slotCount; i++) if (expanded[i]) return i;
        return 0;
    }

    private int nextExpandedSlot(int after) {
        for (int i = after + 1; i < slotCount; i++) if (expanded[i]) return i;
        return firstExpandedSlot();
    }

    private int firstNonExpandedSlot(int exclude) {
        for (int i = 0; i < slotCount; i++) if (i != exclude && !expanded[i]) return i;
        return 0;
    }

    private static PeekEdge detectPeekEdge(StageLayout.Bounds rect, int sceneW, int sceneH) {
        if (sceneW <= 0 || sceneH <= 0 || rect.width() <= 0f || rect.height() <= 0f) return PeekEdge.NONE;
        float visL = Math.max(0f, rect.left);
        float visT = Math.max(0f, rect.top);
        float visR = Math.min(sceneW, rect.right);
        float visB = Math.min(sceneH, rect.bottom);
        float visW = Math.max(0f, visR - visL);
        float visH = Math.max(0f, visB - visT);
        float visArea = visW * visH;
        float fullArea = rect.width() * rect.height();
        if (visArea <= 0f) return PeekEdge.NONE;
        if (visArea / fullArea >= PEEK_VISIBLE_THRESHOLD) return PeekEdge.NONE;

        float overflowLeft = Math.max(0f, -rect.left);
        float overflowRight = Math.max(0f, rect.right - sceneW);
        float overflowTop = Math.max(0f, -rect.top);
        float overflowBottom = Math.max(0f, rect.bottom - sceneH);
        float maxOverflow = Math.max(Math.max(overflowLeft, overflowRight), Math.max(overflowTop, overflowBottom));
        if (maxOverflow <= 1f) return PeekEdge.NONE;
        if (maxOverflow == overflowLeft) return PeekEdge.LEFT;
        if (maxOverflow == overflowRight) return PeekEdge.RIGHT;
        if (maxOverflow == overflowTop) return PeekEdge.TOP;
        return PeekEdge.BOTTOM;
    }

    int slotCount() { return slotCount; }

    int sceneWidth() { return sceneWidth; }

    int sceneHeight() { return sceneHeight; }

    int focusedSlot() { return focusedSlot; }

    boolean isOverview() { return overview; }

    boolean isPortrait() { return portrait; }

    boolean isCompactPhone() { return compactPhone; }

    boolean isPanoramicTrio() { return panoramicTrio; }

    boolean isTrioPanoramic() { return useTrioPanoramic; }

    // The two equally sized left slots keep their centers even when an app is
    // letterboxed. Compare centers and check for overlap, not equal content edges.
    static final class StackGrips {
        float rowX, rowY, columnX;
    }

    boolean trackLeftStack(float[] left, float[] top, float[] right, float[] bottom, StackGrips out) {
        if (!leftStack) return false;
        int a = dividers[1].firstSlot, b = dividers[1].secondSlot, side = dividers[0].secondSlot;
        float ax = (left[a] + right[a]) * .5f, bx = (left[b] + right[b]) * .5f;
        if (Math.abs(ax - bx) > 1f || top[b] - bottom[a] < gap - 1f
                || left[side] - Math.max(right[a], right[b]) < gap - 1f) return false;
        out.rowX = (ax + bx) * .5f;
        out.rowY = (top[a] + bottom[a] + top[b] + bottom[b]) * .25f;
        out.columnX = left[side] - gap * .5f;
        return true;
    }

    boolean isSlotOccupied(int slot) {
        return slot >= 0 && slot < slotCount && occupied[slot];
    }

    boolean isSlotEmpty(int slot) {
        return slot >= 0 && slot < slotCount && !occupied[slot];
    }

    StageLayout.Bounds canvasPane(int slot) { return canvasPanes[slot]; }

    StageLayout.Bounds screenBounds(int slot) { return screenRects[slot]; }

    PeekEdge peekEdge(int slot) { return peekEdges[slot]; }

    boolean isPeeking(int slot) {
        return !overview && slot >= 0 && slot < slotCount && peekEdges[slot] != PeekEdge.NONE;
    }

    /** True when a slot is shown fully on screen as a scaled-down live thumbnail (e.g. left column in 2-expanded 24b). */
    boolean isThumbnail(int slot) {
        return !overview && slot >= 0 && slot < slotCount && thumbnails[slot];
    }

    int dividerCount() { return dividers.length; }

    DividerSpec divider(int index) { return dividers[index]; }

    boolean hasDivider() { return dividers.length > 0; }

    StageLayout.Bounds visibleSlice(int slot) {
        StageLayout.Bounds r = screenRects[slot];
        float l = Math.max(0f, Math.min(sceneWidth, r.left));
        float t = Math.max(0f, Math.min(sceneHeight, r.top));
        float ri = Math.max(l, Math.min(sceneWidth, r.right));
        float b = Math.max(t, Math.min(sceneHeight, r.bottom));
        return new StageLayout.Bounds(l, t, ri, b);
    }

    int slotAt(float x, float y) {
        for (int i = 0; i < slotCount; i++) {
            StageLayout.Bounds r = screenRects[i];
            if (x >= r.left && x < r.right && y >= r.top && y < r.bottom) return i;
        }
        return -1;
    }

    /**
     * Resolves the panoramic drop slot during a Dock drag. Once the Dock hides after the pointer
     * leaves it, the bottom peeking slot (44–50dp on compact phones) becomes directly targetable.
     */
    int dockDropSlot(float x, float y, boolean dockStillCovering) {
        if (dockStillCovering || x < 0f || x >= sceneWidth || y < 0f || y >= sceneHeight) return -1;
        return slotAt(x, y);
    }

    OpenCanvasLayout focusedOn(int slot) {
        return new OpenCanvasLayout(sceneWidth, sceneHeight, density, slotCount, slot,
                false, expanded, occupied, panoramicTrio, pair);
    }

    boolean matches(int width, int height, float density, OpenCanvasSession session) {
        if (sceneWidth != width || sceneHeight != height || this.density != density
                || slotCount != session.displaySlotCount() || focusedSlot != session.focusedSlot()
                || overview != session.isOverview() || panoramicTrio != session.isPanoramicTrio()
                || !pair.equals(session.pair())) return false;
        for (int i = 0; i < slotCount; i++) {
            if (expanded[i] != session.isExpanded(i) || occupied[i] == session.isSlotEmpty(i)) {
                return false;
            }
        }
        return true;
    }
}
