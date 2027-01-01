package cn.paperfly.workbench.external;

/** App-local, symmetric touch pair. Prefer the axis with room on both sides of the pointer. */
final class PinchGeometry {
    float x, y, dx, dy;
    private float baseRadius, maxRadius;
    private boolean horizontal;

    boolean start(float px, float py, int left, int top, int right, int bottom) {
        if (!(px >= left && py >= top && px < right && py < bottom)) return false;
        float mx = Math.min(px - left, right - 1 - px);
        float my = Math.min(py - top, bottom - 1 - py);
        horizontal = mx >= my;
        if (Math.max(mx, my) < 96) horizontal = right - left >= bottom - top;
        int min = horizontal ? left : top;
        int max = (horizontal ? right : bottom) - 1;
        if (max - min < 64) return false;
        // Keep enough travel for a 2x pinch. At corners, shift only along the pinch axis.
        float room = Math.min(160f, (max - min) * .45f);
        float center = Math.max(min + room, Math.min(max - room, horizontal ? px : py));
        x = horizontal ? center : Math.min(px, right - 1);
        y = horizontal ? Math.min(py, bottom - 1) : center;
        maxRadius = Math.min(center - min, max - center);
        baseRadius = Math.min(180f, maxRadius * .45f);
        move(1f);
        return true;
    }

    void move(float scale) {
        float radius = Math.min(maxRadius, baseRadius * Math.max(.1f, scale));
        dx = horizontal ? radius : 0;
        dy = horizontal ? 0 : radius;
    }
}
