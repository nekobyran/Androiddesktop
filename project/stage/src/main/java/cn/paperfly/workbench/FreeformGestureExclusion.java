package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java planner for system back-gesture exclusion rectangles around freeform resize grips.
 * Keeps edge-adjacent resize handles draggable while leaving the rest of the screen edges free for
 * Android system back navigation.
 */
final class FreeformGestureExclusion {
    static final int EDGE_BAND_DP = 40;
    static final int GRIP_SIZE_DP = 32;
    static final int GRIP_PAD_DP = 8;
    static final int MAX_EDGE_HEIGHT_DP = 200;

    static final class RectInt {
        final int left, top, right, bottom;

        RectInt(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        int height() {
            return Math.max(0, bottom - top);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof RectInt)) return false;
            RectInt that = (RectInt) other;
            return left == that.left && top == that.top && right == that.right && bottom == that.bottom;
        }

        @Override
        public int hashCode() {
            int result = left;
            result = 31 * result + top;
            result = 31 * result + right;
            result = 31 * result + bottom;
            return result;
        }
    }

    private FreeformGestureExclusion() {}

    /**
     * Computes screen-space exclusion rectangles for freeform window resize grips (bottom-right
     * corner of each window) that intersect the left or right system back-gesture edge band.
     */
    static List<RectInt> compute(
            List<RectInt> windowBoundsInScreen,
            int screenWidth,
            int screenHeight,
            int edgeBandPx,
            int gripSizePx,
            int padPx,
            int maxPerEdgeHeightPx) {
        if (windowBoundsInScreen == null || windowBoundsInScreen.isEmpty()
                || screenWidth <= 0 || screenHeight <= 0
                || edgeBandPx <= 0 || gripSizePx <= 0 || maxPerEdgeHeightPx <= 0) {
            return Collections.emptyList();
        }
        int pad = Math.max(0, padPx);
        int rightEdgeStart = Math.max(0, screenWidth - edgeBandPx);
        int leftEdgeEnd = Math.min(screenWidth, edgeBandPx);
        int usedRightHeight = 0;
        int usedLeftHeight = 0;
        List<RectInt> result = new ArrayList<>();
        for (RectInt window : windowBoundsInScreen) {
            if (window == null || window.right <= window.left || window.bottom <= window.top) continue;
            int gripLeft = window.right - gripSizePx - pad;
            int gripRight = window.right + pad;
            int gripTop = clamp(window.bottom - gripSizePx - pad, 0, screenHeight);
            int gripBottom = clamp(window.bottom + pad, 0, screenHeight);
            int height = gripBottom - gripTop;
            if (height <= 0) continue;

            if (gripRight >= rightEdgeStart) {
                int remaining = maxPerEdgeHeightPx - usedRightHeight;
                if (remaining > 0) {
                    int clampedTop = gripBottom - Math.min(height, remaining);
                    int left = clamp(Math.min(gripLeft, rightEdgeStart), 0, screenWidth);
                    if (screenWidth > left && gripBottom > clampedTop) {
                        result.add(new RectInt(left, clampedTop, screenWidth, gripBottom));
                        usedRightHeight += (gripBottom - clampedTop);
                    }
                }
            }
            if (gripLeft <= leftEdgeEnd) {
                int remaining = maxPerEdgeHeightPx - usedLeftHeight;
                if (remaining > 0) {
                    int clampedTop = gripBottom - Math.min(height, remaining);
                    int right = clamp(Math.max(gripRight, leftEdgeEnd), 0, screenWidth);
                    if (right > 0 && gripBottom > clampedTop) {
                        result.add(new RectInt(0, clampedTop, right, gripBottom));
                        usedLeftHeight += (gripBottom - clampedTop);
                    }
                }
            }
        }
        return result.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(result);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
