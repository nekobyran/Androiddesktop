package cn.paperfly.workbench;

/**
 * A lifted pane follows the pointer. Crossed neighbours make room using their existing
 * springs, while the session order stays unchanged until a valid release.
 */
final class HyperRibbonLift {
    private HyperRibbonSession.LayoutSnapshot layout;
    private String foreground;
    private int source, previous, destination;
    private StageMotion x, y;
    private double startX, startY, startCentre, startGrab, inset;
    private float slop;

    boolean active() { return layout != null; }
    boolean showing() { return foreground != null; }
    boolean raised(String id) { return foreground != null && foreground.equals(id); }

    boolean begin(HyperRibbonSession.LayoutSnapshot snapshot, String id, StageMotion x, StageMotion y) {
        if (active() || snapshot.order.size() < 2 || !snapshot.isOnScreen(id)) return false;
        source = previous = destination = snapshot.order.indexOf(id);
        layout = snapshot;
        // Reordering should feel the same regardless of the visible seam width.
        slop = 4.5f * snapshot.density;
        inset = Math.min(22.5 * snapshot.density, snapshot.axisExtent() * .1);
        foreground = id;
        this.x = x;
        this.y = y;
        startX = x.value;
        startY = y.value;
        StageLayout.Bounds pane = bounds(source);
        // A new gesture can catch a pane while its previous placement is still settling.
        if (snapshot.vertical) {
            double displayedTop = pane.top + startY - y.target;
            startCentre = (pane.top + pane.bottom) * .5 + startY - y.target;
            // The three-dot handle sits near the top of the pane, so upward travel to the top
            // screen edge is much shorter than half the pane's height for 84%/92% main panes.
            startGrab = Math.max(1.0, displayedTop + Math.min(12.0 * snapshot.density, pane.height() * .25));
        } else {
            startCentre = (pane.left + pane.right) * .5 + startX - x.target;
            startGrab = startCentre;
        }
        return true;
    }

    /** Returns true only when a new insertion slot needs to be previewed. */
    boolean move(float dx, float dy) {
        if (!active()) return false;
        StageLayout.Bounds original = bounds(source);
        boolean vert = layout.vertical;
        double extent = layout.axisExtent();
        double visualDelta = vert ? dy : dx;
        double visualCentre = startCentre + visualDelta;
        double limited = Math.max(Math.min(inset, startCentre),
                Math.min(Math.max(extent - inset, startCentre), visualCentre));
        double centre = visualCentre;
        if (vert) {
            y.snap(startY + (limited - startCentre));
            double crossRange = original.width() * .06;
            x.snap(startX + Math.max(-crossRange, Math.min(crossRange, dx)));
            // Map pointer travel from the top three-dot grab point monotonically onto centre
            // coordinates so reaching the screen's top or bottom edge always crosses adjacent slots.
            if (dy < 0f) {
                double upAvail = Math.max(1.0, startGrab);
                double upScale = Math.max(1.0, startCentre / upAvail);
                centre = startCentre + dy * upScale;
            } else if (dy > 0f) {
                double downAvail = Math.max(1.0, extent - startGrab);
                double downScale = Math.max(1.0, (extent - startCentre) / downAvail);
                centre = startCentre + dy * downScale;
            }
        } else {
            x.snap(startX + (limited - startCentre));
            double verticalRange = original.height() * .1;
            y.snap(Math.max(0, startY + Math.max(-verticalRange, Math.min(verticalRange, dy))));
        }

        // Always compare with the original row, even after a neighbour has slid
        // across the pointer. A small dead band avoids toggling at a boundary.
        previous = destination;
        while (destination > 0 && visible(destination - 1)
                && centre < boundary(destination - 1) - slop) destination--;
        while (destination + 1 < layout.order.size() && visible(destination + 1)
                && centre > boundary(destination) + slop) destination++;
        return destination != previous;
    }

    private StageLayout.Bounds bounds(int index) {
        return layout.boundsOf(layout.order.get(index));
    }

    private boolean visible(int index) {
        return layout.isOnScreen(layout.order.get(index));
    }

    private float boundary(int first) {
        StageLayout.Bounds a = bounds(first), b = bounds(first + 1);
        // A partly visible neighbour must still be reachable from this display.
        float extent = layout.axisExtent();
        return (Math.max(0f, layout.axisStart(a)) + layout.axisEnd(a)
                + layout.axisStart(b) + Math.min(extent, layout.axisEnd(b))) * .25f;
    }

    private float shift(float pos, int slot) {
        StageLayout.Bounds origin = bounds(source);
        float originStart = layout.axisStart(origin);
        float slotStart = layout.axisStart(bounds(slot));
        float span = layout.axisSize(origin) + layout.gapPx;
        if (pos < originStart && pos >= slotStart) return span;
        if (pos > originStart && pos <= slotStart) return -span;
        return 0f;
    }

    /** Retarget by the delta so app-specific letterboxing and in-flight velocities survive. */
    void shiftSibling(String id, StageMotion motion) {
        shiftSibling(id, motion, motion);
    }

    void shiftSibling(String id, StageMotion motionX, StageMotion motionY) {
        if (!active() || raised(id)) return;
        StageLayout.Bounds b = layout.boundsOf(id);
        if (b == null) return;
        StageMotion target = layout.vertical ? motionY : motionX;
        float pos = layout.axisStart(b);
        target.target(target.target + shift(pos, destination) - shift(pos, previous));
    }

    boolean finish(HyperRibbonSession session, HyperRibbonSession.LayoutSnapshot current, boolean commit) {
        if (!active()) return false;
        boolean changed = commit && layout == current && source != destination
                && session.moveToIndex(foreground, destination);
        // Retain stacking order while the host redirects the springs to the final layout.
        layout = null;
        x = y = null;
        return changed;
    }

    void settled() {
        if (!active()) foreground = null;
    }

    void clear() {
        layout = null;
        x = y = null;
        foreground = null;
    }
}
