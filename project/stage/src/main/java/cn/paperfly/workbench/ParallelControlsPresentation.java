package cn.paperfly.workbench;

/** Geometry for parallel window menus, the Dock and its edge handle. */
final class ParallelControlsPresentation {
    private static final float LABELLED_DOCK_MIN_WIDTH_DP = 840;

    static final int HANDLE_WIDTH_DP = 80;
    static final int HANDLE_HEIGHT_DP = 40;
    private static final int APP_TOOLBAR_DP = 52;
    private static final int MIN_DOCK_DP = 220; // add, layout, menu, separator and one app

    private ParallelControlsPresentation() {}

    static float menuTop(float tileTop, float barLeft, int barWidth, int cutoutLeft, int cutoutRight, int cutoutBottom) {
        if (barLeft >= cutoutRight || barLeft + barWidth <= cutoutLeft) return tileTop;
        return Math.max(tileTop, cutoutBottom);
    }

    record Placement(int left, int top, int lastLeft, int lastTop, int handleX, int handleY,
                     int dockLeft, int dockRight, int dockTop, boolean adjacent) {
        int x(float value) { return Math.max(left, Math.min(lastLeft, Math.round(value))); }
        int y(float value) { return Math.max(top, Math.min(lastTop, Math.round(value))); }
        boolean snapRight(float x) { return x > (left + lastLeft) / 2f; }
        int heightPermille(float value) {
            return lastTop == top ? 0 : Math.round(1000f * (lastTop - y(value)) / (lastTop - top));
        }
    }

    static Placement place(int width, int height, float density, int left, int right, int top, int bottom,
                           int dockHeight, boolean onRight, int heightPermille) {
        int handleWidth = Math.round(HANDLE_WIDTH_DP * density);
        int handleHeight = Math.round(HANDLE_HEIGHT_DP * density);
        int gap = Math.round(6 * density);
        int delta = (dockHeight - handleHeight) / 2;
        int firstY = top + Math.max(0, delta);
        int lastY = Math.max(firstY, height - bottom - handleHeight - Math.round(APP_TOOLBAR_DP * density));
        int lastX = Math.max(left, width - right - handleWidth);
        int x = onRight ? lastX : left;
        int y = lastY - Math.round((lastY - firstY) * (heightPermille / 1000f));
        int shift = handleWidth + gap;
        boolean adjacent = width - left - right - shift >= Math.round(MIN_DOCK_DP * density);
        int dockY = y - delta;
        if (!adjacent) {
            // A narrow screen still needs room for the app list and fixed actions.
            int above = y - gap - dockHeight;
            dockY = above >= top ? above : y + handleHeight + gap;
        }
        dockY = Math.max(top, Math.min(height - bottom - dockHeight, dockY));
        return new Placement(left, firstY, lastX, lastY, x, y, left + (adjacent && !onRight ? shift : 0),
                right + (adjacent && onRight ? shift : 0), dockY, adjacent);
    }

    static boolean showsActionLabels(float availableWidthDp) {
        return Float.isFinite(availableWidthDp) && availableWidthDp >= LABELLED_DOCK_MIN_WIDTH_DP;
    }
}
