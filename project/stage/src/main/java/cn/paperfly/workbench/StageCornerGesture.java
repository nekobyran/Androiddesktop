package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceStyle;

/** Geometry comes from the presented card. All the distances below are in dp. */
final class StageCornerGesture {
    static final float TARGET = 44;
    private static final float ARM = 32, DISARM = 21;

    /** A bent target leaves the inside of the corner to the app's bottom toolbar. */
    static final class Corner {
        final int sign;
        float x, y, density, reach, outside, below, stem, lip;

        Corner(boolean right) { sign = right ? -1 : 1; }

        void place(float anchor, float bottom, float width, float sideSpace, float bottomSpace,
                   float dockLeft, float dockRight, float dockTop, float density) {
            this.density = density;
            x = anchor;
            y = bottom;
            float narrow = Math.min(1, Math.max(0, (212 - width / density) / 88));
            reach = 27 - 9 * narrow;
            stem = 18 - 5 * narrow;
            lip = 15 - 5 * narrow;
            outside = Math.max(0, Math.min(sideSpace / density - 2, 12 + 10 * narrow));
            float left = left();
            if (left < dockRight && right() > dockLeft) bottomSpace = Math.min(bottomSpace, dockTop - bottom);
            below = Math.max(0, Math.min(16, bottomSpace / density));
        }

        float left() { return x - (sign > 0 ? outside : TARGET - outside) * density; }
        float right() { return left() + TARGET * density; }
        float top() { return y - (TARGET - below) * density; }
        float bottom() { return y + below * density; }

        boolean onMark(float px, float py) {
            float u = sign * (px - x) / density, v = (y - py) / density;
            return u <= reach + 2 && v <= reach + 2 && Math.min(u, v) <= 12;
        }

        boolean hit(float px, float py) {
            float u = sign * (px - x) / density, v = (y - py) / density;
            return u >= -outside && u <= TARGET - outside && v >= -below && v <= TARGET - below
                    && (u <= stem || v <= lip || u + v <= stem + lip + 4);
        }
    }

    static boolean enoughTravel(float sceneHeight, float centerY, float height, float scale, float density) {
        // Measure the final bottom edge. The current gap includes the unused space at smaller zooms.
        return sceneHeight - centerY - height / (2 * scale) >= ARM * density;
    }

    private final WorkspaceStyle start;
    private final boolean horizontal, portrait, physicalAllowed;
    private final int initialRail, maxRail, minRail, initialPercent;
    private final float halfWidth, halfHeight;
    final boolean rail;
    int size;
    boolean armed;
    private boolean decided, pullingDown;

    StageCornerGesture(WorkspaceStyle start, boolean rail, boolean physicalAllowed,
                       float widthDp, float heightDp, StageLayout layout, float density) {
        this.start = start;
        this.rail = rail;
        this.physicalAllowed = physicalAllowed;
        horizontal = layout.horizontalRail();
        portrait = layout.viewportHeight() > layout.viewportWidth();
        initialPercent = Math.round(start.primaryScale * 100);
        halfWidth = widthDp / (2 * start.primaryScale);
        halfHeight = heightDp / (2 * start.primaryScale);
        minRail = StageLayout.customRailMinDp(horizontal);
        maxRail = StageLayout.customRailMaxDp(layout.viewportWidth(), layout.viewportHeight(), density, horizontal);
        initialRail = Math.round((horizontal ? layout.railHeight() : layout.railWidth()) / density);
        size = rail ? initialRail : initialPercent;
    }

    // Work from the original grip, never from the growing/shrinking preview.
    void move(float dx, float dy) {
        if (!decided) {
            decided = true;
            pullingDown = physicalAllowed && initialPercent == 100 && dy > Math.abs(dx) * 1.3f && !(rail && horizontal);
        }
        if (dy < 0) pullingDown = false;
        float over = dy;
        if (rail) {
            // Top and bottom strips share the left grip. Pull up to make the strip taller.
            float change = horizontal ? -dy : (start.railRight ? -dx : dx) * 2 / (1 + start.primaryScale);
            size = pullingDown ? initialRail : Math.max(minRail, Math.min(maxRail, initialRail + Math.round(change)));
            if (horizontal) over -= initialRail - minRail;
        } else {
            if (!horizontal && start.railRight) dx = -dx;
            // Weight each axis continuously by travel. Both an axial drag and a drag
            // along the diagonal track the edge, without switching formulas mid-stroke.
            float distance = dx * dx + dy * dy;
            float delta = distance == 0 ? 0 : (dx * dx * (dx / halfWidth) + dy * dy * (dy / halfHeight)) / distance;
            size = pullingDown ? initialPercent : Math.max(60, Math.min(100, initialPercent + Math.round(delta * 100)));
            over -= halfHeight * (1 - start.primaryScale);
        }
        boolean atLimit = rail ? initialPercent == 100 && (horizontal ? size == minRail : pullingDown)
                : size == 100;
        armed = physicalAllowed && atLimit && over >= (armed ? DISARM : ARM)
                && (pullingDown || dy > Math.abs(dx) * .65f || initialPercent < 100);
    }

    boolean changed() { return size != (rail ? initialRail : initialPercent); }

    WorkspaceStyle result() {
        if (!changed()) return start;
        return rail ? start.withCustomRailDimension(horizontal, portrait, size)
                : start.withPrimaryScale(size / 100f);
    }
}
