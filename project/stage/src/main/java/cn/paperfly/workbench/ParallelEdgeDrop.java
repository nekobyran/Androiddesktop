package cn.paperfly.workbench;

/** Edge-only insertion hit testing and slot selection for the parallel layout. */
final class ParallelEdgeDrop {
    private static final float EDGE_DP = 28;
    enum Edge { LEFT, TOP, RIGHT, BOTTOM }

    private ParallelEdgeDrop() {}

    static Edge at(float x, float y, int width, int height, float density) {
        if (width <= 0 || height <= 0 || x < 0 || y < 0 || x > width || y > height) return null;
        float limit = EDGE_DP * density, nearest = limit;
        Edge result = null;
        if (x <= nearest) { result = Edge.LEFT; nearest = x; }
        if (y < nearest) { result = Edge.TOP; nearest = y; }
        if (width - x < nearest) { result = Edge.RIGHT; nearest = width - x; }
        if (height - y < nearest) result = Edge.BOTTOM;
        return result;
    }

    static int slot(Edge edge, float x, float y, int width, int height, int nextCount, int pairAxis) {
        if (nextCount <= 1) return 0;
        boolean portrait = height > width, leftHalf = x < width / 2f, topHalf = y < height / 2f;
        if (nextCount >= 4) return (topHalf ? 0 : 2) + (leftHalf ? 0 : 1);
        if (nextCount == 3) {
            if (portrait) {
                if (edge == Edge.TOP) return 0;
                if (edge == Edge.BOTTOM) return leftHalf ? 1 : 2;
                if (edge == Edge.LEFT) return topHalf ? 0 : 1;
                return topHalf ? 0 : 2;
            }
            if (edge == Edge.LEFT) return 0;
            if (edge == Edge.RIGHT) return topHalf ? 1 : 2;
            if (edge == Edge.TOP) return leftHalf ? 0 : 1;
            return leftHalf ? 0 : 2;
        }
        boolean stacked = pairAxis == ParallelLayout.PAIR_STACKED || pairAxis == ParallelLayout.PAIR_AUTO && portrait;
        if (stacked) {
            if (edge == Edge.TOP) return 0;
            if (edge == Edge.BOTTOM) return 1;
            return topHalf ? 0 : 1;
        }
        if (edge == Edge.LEFT) return 0;
        if (edge == Edge.RIGHT) return 1;
        return leftHalf ? 0 : 1;
    }
}
