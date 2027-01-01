package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java geometry and progress-mapping math for the HyperOS multi-split floating menu:
 * 1) Long-press scrub preview bar (turns dragging the floating menu into a monotonic ribbon progress bar).
 * 2) Double-tap spatial fold overview (collapses all loaded ribbon windows into one screen for fast jumping).
 */
final class HyperQuickNavMath {
    private static final float EDGE_SAFE_MARGIN_DP = 20f;

    private HyperQuickNavMath() {}

    /** Layout of the floating scrub preview box and its monotonic progress mapping. */
    static final class ScrubTrack {
        final float boxLeft, boxTop, boxRight, boxBottom;
        final float mapLeft, mapTop, mapRight, mapBottom;
        final float barLeft, barRight, barY;
        final float usableLeft, usableRight;
        final float scale;
        final float startScrollX;
        final float maxScroll;
        final float startFingerX;
        final float density;
        final HyperRibbonSession.LayoutSnapshot snapshot;

        ScrubTrack(HyperRibbonSession.LayoutSnapshot snapshot, float anchorCenterX, float anchorTopY,
                   float anchorBottomY, float startFingerX, float density) {
            this.snapshot = snapshot;
            this.startScrollX = snapshot.scrollX;
            this.maxScroll = Math.max(1f, snapshot.maxScroll);
            this.density = Math.max(0.5f, density);

            float vw = Math.max(1f, snapshot.viewportWidth);
            float vh = Math.max(1f, snapshot.viewportHeight);
            float edgeMargin = Math.min(EDGE_SAFE_MARGIN_DP * this.density, vw * 0.1f);
            float clampedRawX = clamp(startFingerX, 0f, vw);
            this.usableLeft = Math.min(edgeMargin, clampedRawX * 0.5f);
            this.usableRight = Math.max(vw - edgeMargin, vw - (vw - clampedRawX) * 0.5f);
            this.startFingerX = clamp(clampedRawX, usableLeft, usableRight);

            float contentW = Math.max(1f, snapshot.contentWidth);
            float contentH = Math.max(1f, snapshot.vertical ? snapshot.viewportWidth * 0.55f : (snapshot.bottom - snapshot.top));

            float maxMapW = Math.min(400f * this.density, vw * 0.82f);
            float maxMapH = Math.min(84f * this.density, (snapshot.bottom - snapshot.top) * 0.20f);
            this.scale = Math.min(maxMapW / contentW, maxMapH / contentH);
            float mapW = Math.max(48f * this.density, contentW * scale);
            float mapH = Math.max(36f * this.density, contentH * scale);

            float padH = 12f * this.density;
            float padTop = 10f * this.density;
            float barAreaH = 18f * this.density;
            float boxW = Math.min(vw - 24f * this.density, mapW + padH * 2f);
            float boxH = padTop + mapH + barAreaH;

            float clampedBoxLeft = Math.max(12f * this.density, (vw - boxW) * 0.5f);
            this.boxLeft = clampedBoxLeft;
            this.boxRight = clampedBoxLeft + boxW;

            float gap = 16f * this.density;
            float safeTop = Math.max(snapshot.top + 12f * this.density, 16f * this.density);
            float safeBottom = Math.min(snapshot.bottom - 12f * this.density, vh - 16f * this.density);
            float desiredTop = anchorTopY - gap - boxH;
            if (desiredTop < safeTop) {
                desiredTop = anchorBottomY + gap;
            }
            if (desiredTop + boxH > safeBottom) {
                desiredTop = Math.max(safeTop, safeBottom - boxH);
            }
            this.boxTop = desiredTop;
            this.boxBottom = desiredTop + boxH;

            this.mapLeft = boxLeft + (boxW - mapW) * 0.5f;
            this.mapRight = mapLeft + mapW;
            this.mapTop = boxTop + padTop;
            this.mapBottom = mapTop + mapH;

            this.barLeft = mapLeft;
            this.barRight = mapRight;
            this.barY = mapBottom + barAreaH * 0.52f;
        }

        float projectPaneX(float screenX) {
            return mapLeft + (screenX + snapshot.scrollX - snapshot.outerMarginPx) * scale;
        }

        float visibleLeft(float scrollX) {
            return clamp(mapLeft + (scrollX - snapshot.outerMarginPx) * scale, mapLeft, mapRight);
        }

        float visibleRight(float scrollX) {
            return clamp(mapLeft + (scrollX - snapshot.outerMarginPx + snapshot.axisExtent()) * scale, mapLeft, mapRight);
        }

        float progressForScroll(float scrollX) {
            return clamp(scrollX / maxScroll, 0f, 1f);
        }

        /**
         * Piecewise-linear monotonic scrub mapping:
         * - Continuous at startFingerX (zero jump on long-press activation).
         * - Strictly non-decreasing with fingerX (dragging right never scrolls left, and vice versa).
         * - Reaches both 0 and maxScroll before the finger hits the viewport safe edges.
         */
        float scrollForFingerX(float fingerX) {
            float clampedX = clamp(fingerX, usableLeft, usableRight);
            float dx = clampedX - startFingerX;
            if (Math.abs(dx) < 0.25f) return startScrollX;

            float barWidth = Math.max(1f, barRight - barLeft);
            float baseRate = maxScroll / barWidth;
            if (dx > 0f) {
                float remRight = Math.max(0f, maxScroll - startScrollX);
                float availRight = Math.max(1f, usableRight - startFingerX);
                float rateRight = Math.max(baseRate, remRight / Math.min(barWidth, availRight));
                return clamp(startScrollX + dx * rateRight, 0f, maxScroll);
            }
            float remLeft = Math.max(0f, startScrollX);
            float availLeft = Math.max(1f, startFingerX - usableLeft);
            float rateLeft = Math.max(baseRate, remLeft / Math.min(barWidth, availLeft));
            return clamp(startScrollX + dx * rateLeft, 0f, maxScroll);
        }

        boolean matches(HyperRibbonSession.LayoutSnapshot next) {
            if (next == snapshot) return true;
            if (next == null || !next.scrollable
                    || next.viewportWidth != snapshot.viewportWidth
                    || next.viewportHeight != snapshot.viewportHeight
                    || next.contentWidth != snapshot.contentWidth
                    || next.order.size() != snapshot.order.size()) return false;
            for (int i = 0; i < snapshot.order.size(); i++) {
                if (!snapshot.order.get(i).equals(next.order.get(i))) return false;
            }
            return true;
        }
    }

    /** One folded card in the double-tap spatial overview. */
    static final class FoldCard {
        final int index;
        final String windowId;
        final float left, top, right, bottom;
        final boolean focused;
        final boolean onScreen;

        FoldCard(int index, String windowId, float left, float top, float right, float bottom,
                 boolean focused, boolean onScreen) {
            this.index = index;
            this.windowId = windowId;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.focused = focused;
            this.onScreen = onScreen;
        }

        float width() { return right - left; }
        float height() { return bottom - top; }

        boolean contains(float x, float y) {
            return x >= left && x <= right && y >= top && y <= bottom;
        }
    }

    /** Complete layout of the double-tap spatial fold overview. */
    static final class FoldOverview {
        final float panelLeft, panelTop, panelRight, panelBottom;
        final float headerHeight;
        final int columns, rows;
        final List<FoldCard> cards;
        final List<String> order;

        FoldOverview(float panelLeft, float panelTop, float panelRight, float panelBottom,
                     float headerHeight, int columns, int rows, List<FoldCard> cards, List<String> order) {
            this.panelLeft = panelLeft;
            this.panelTop = panelTop;
            this.panelRight = panelRight;
            this.panelBottom = panelBottom;
            this.headerHeight = headerHeight;
            this.columns = columns;
            this.rows = rows;
            this.cards = Collections.unmodifiableList(cards);
            this.order = Collections.unmodifiableList(order);
        }

        FoldCard hitCard(float x, float y) {
            for (FoldCard card : cards) {
                if (card.contains(x, y)) return card;
            }
            return null;
        }

        boolean inPanel(float x, float y) {
            return x >= panelLeft && x <= panelRight && y >= panelTop && y <= panelBottom;
        }

        boolean matchesOrder(HyperRibbonSession.LayoutSnapshot snapshot) {
            if (snapshot == null || snapshot.order.size() != order.size()) return false;
            for (int i = 0; i < order.size(); i++) {
                if (!order.get(i).equals(snapshot.order.get(i))) return false;
            }
            return true;
        }
    }

    static boolean canScrub(HyperRibbonSession.LayoutSnapshot snapshot) {
        return snapshot != null && snapshot.scrollable && snapshot.order.size() >= 2
                && snapshot.contentWidth > 0f && snapshot.bottom > snapshot.top;
    }

    static boolean canFoldOverview(HyperRibbonSession.LayoutSnapshot snapshot) {
        return snapshot != null && snapshot.order.size() >= 2
                && snapshot.viewportWidth > 0f && snapshot.viewportHeight > 0f;
    }

    /**
     * Collapses all loaded ribbon windows into a single-screen spatial strip (up to 6 per row
     * on landscape tablets, up to 3 per row on portrait screens) so the user sees 1..N at once
     * and can tap any card to jump directly to it. Always fits strictly inside the viewport.
     */
    static FoldOverview foldOverview(HyperRibbonSession.LayoutSnapshot snapshot, String focusedWindowId,
                                     float density) {
        int count = snapshot.order.size();
        float d = Math.max(0.5f, density);
        float vw = Math.max(1f, snapshot.viewportWidth);
        float vh = Math.max(1f, snapshot.viewportHeight);
        boolean landscape = vw >= vh;

        float outerMargin = Math.min(20f * d, Math.min(vw, vh) * 0.06f);
        float maxPanelW = Math.max(1f, Math.min(vw - outerMargin * 2f, (landscape ? 920f : 560f) * d));
        float maxPanelH = Math.max(1f, Math.min(vh - outerMargin * 2f, vh * (count <= (landscape ? 6 : 3) ? 0.58f : 0.78f)));

        float panelPadX = Math.min(16f * d, maxPanelW * 0.06f);
        float panelPadTop = Math.min(44f * d, Math.max(24f * d, maxPanelH * 0.18f));
        float panelPadBottom = Math.min(16f * d, maxPanelH * 0.07f);
        float gapX = Math.min(10f * d, maxPanelW * 0.025f);
        float gapY = Math.min(12f * d, maxPanelH * 0.03f);

        float contentBudgetW = Math.max(1f, maxPanelW - panelPadX * 2f);
        float contentBudgetH = Math.max(1f, maxPanelH - panelPadTop - panelPadBottom);

        int preferredMaxCols = landscape ? 6 : 3;
        float minReadableW = 44f * d;
        int fitCols = Math.max(1, (int) Math.floor((contentBudgetW + gapX) / (minReadableW + gapX)));
        int cols = Math.max(1, Math.min(count, Math.min(preferredMaxCols, fitCols)));
        int rows = Math.max(1, (count + cols - 1) / cols);

        // If too many rows squeeze cards below height budget on wide viewports, allow extra columns up to preferredMaxCols.
        while (rows > 1 && cols < Math.min(count, preferredMaxCols)) {
            float curCellH = (contentBudgetH - gapY * (rows - 1)) / rows;
            float nextCellW = (contentBudgetW - gapX * cols) / (cols + 1);
            if (curCellH < 64f * d && nextCellW >= 32f * d) {
                cols++;
                rows = (count + cols - 1) / cols;
            } else {
                break;
            }
        }

        float availW = Math.max(1f, contentBudgetW - gapX * Math.max(0, cols - 1));
        float availH = Math.max(1f, contentBudgetH - gapY * Math.max(0, rows - 1));

        float idealAspect = snapshot.vertical ? 1.55f : (landscape ? 0.68f : 0.62f);
        float cellW = Math.min(availW / cols, (landscape ? 176f : 148f) * d);
        float cellH = Math.min(availH / rows, (landscape ? 280f : 230f) * d);
        float cardW = Math.min(cellW, cellH * idealAspect);
        float cardH = Math.min(cellH, cardW / idealAspect);
        // Never exceed cellW/cellH so cards always remain strictly inside the panel bounds.
        cardW = Math.max(1f, Math.min(cellW, cardW));
        cardH = Math.max(1f, Math.min(cellH, cardH));

        float gridW = cols * cardW + Math.max(0, cols - 1) * gapX;
        float gridH = rows * cardH + Math.max(0, rows - 1) * gapY;
        float panelW = Math.min(maxPanelW, Math.max(gridW + panelPadX * 2f, Math.min(maxPanelW, 220f * d)));
        float panelH = Math.min(maxPanelH, gridH + panelPadTop + panelPadBottom);

        float panelLeft = (vw - panelW) * 0.5f;
        float panelTop = (vh - panelH) * 0.5f;
        float panelRight = panelLeft + panelW;
        float panelBottom = panelTop + panelH;

        List<FoldCard> cards = new ArrayList<>(count);
        for (int r = 0; r < rows; r++) {
            int rowStart = r * cols;
            int rowCount = Math.min(cols, count - rowStart);
            float rowW = rowCount * cardW + Math.max(0, rowCount - 1) * gapX;
            float rowLeft = panelLeft + (panelW - rowW) * 0.5f;
            float cardTop = panelTop + panelPadTop + r * (cardH + gapY);
            for (int c = 0; c < rowCount; c++) {
                int idx = rowStart + c;
                String id = snapshot.order.get(idx);
                float left = rowLeft + c * (cardW + gapX);
                boolean focused = id.equals(focusedWindowId);
                boolean onScreen = snapshot.isOnScreen(id);
                cards.add(new FoldCard(idx, id, left, cardTop, left + cardW, cardTop + cardH,
                        focused, onScreen));
            }
        }
        return new FoldOverview(panelLeft, panelTop, panelRight, panelBottom,
                panelPadTop, cols, rows, cards, new ArrayList<>(snapshot.order));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
