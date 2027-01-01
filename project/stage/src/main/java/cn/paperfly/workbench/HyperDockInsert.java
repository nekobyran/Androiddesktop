package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.List;

/** A Dock drop only changes the presentation until a new window is actually accepted. */
final class HyperDockInsert {
    private static final float HYSTERESIS_DP = 10f;
    private static final float DOCK_ZONE_DP = 72f;

    private HyperRibbonSession.LayoutSnapshot start;
    private HyperRibbonSession.LayoutSnapshot preview;
    private HyperRibbonSession projection;
    private String vacant;
    private StageLayout.Bounds fallback;
    private int index = -1;
    private float density;
    private boolean immersive, adding, settling, arming;

    void begin(HyperRibbonSession live, HyperRibbonSession.LayoutSnapshot layout,
               float density, boolean immersive, boolean adding) {
        clear();
        this.start = layout;
        this.density = density;
        this.immersive = immersive;
        this.adding = adding;
        fallback = adding && layout.addSlot != null ? layout.addSlot
                : new StageLayout.Bounds(0, layout.top, layout.viewportWidth, layout.bottom);
        if (!adding || layout.order.size() < 2 || live.enlarged()) return;

        // Project the real layout rules in isolation. The placeholder must never enter
        // live membership, a View, the app selection, or a saved workspace.
        vacant = "dock-insert";
        while (layout.order.contains(vacant)) vacant += "-";
        List<String> order = new ArrayList<>(layout.order);
        order.add(vacant);
        // The first MOVE may still be above the Dock icon, before a valid
        // insertion slot. Cover the mirror handoff in this same frame.
        arming = true;
        projection = new HyperRibbonSession();
        projection.sync(order, layout.viewportWidth >= layout.viewportHeight, layout.compactPortrait, layout.vertical);
        if (!layout.pairSplit) {
            for (String id : layout.order) projection.setWindowWidth(id, live.widthFraction(id));
        }
    }

    // Hit-test the original pane centres, never the moving preview. Otherwise the
    // incoming pane can push its own drop zone out from under a stationary finger.
    private int slot(HyperRibbonSession.LayoutSnapshot layout, float x, float y) {
        if (start == null || layout != start || !(x >= 0 && x <= start.viewportWidth
                && y >= 0 && y <= start.viewportHeight - Math.round(DOCK_ZONE_DP * density))) return -1;
        int size = start.order.size();
        if (projection == null) return size;
        float pos = start.vertical ? y : x;
        for (int i = 0; i < size; i++) {
            StageLayout.Bounds pane = start.boundsOf(start.order.get(i));
            float mid = (start.axisStart(pane) + start.axisEnd(pane)) * .5f;
            float slop = Math.min(density * HYSTERESIS_DP, start.axisSize(pane) * .1f);
            if (index == i) mid += slop;
            else if (index == i + 1) mid -= slop;
            if (pos < mid) return i;
        }
        return size;
    }

    /** True only when the host needs to retarget the existing window springs. */
    boolean move(HyperRibbonSession.LayoutSnapshot layout, float x, float y) {
        int next = slot(layout, x, y);
        if (next == index) return false;
        index = next;
        if (next < 0 || projection == null) return retract();
        arming = false;
        projection.moveToIndex(vacant, next);
        float width = start.viewportWidth, height = start.viewportHeight;
        projection.setScrollX(start.scrollX, width, height, density, immersive);
        projection.scrollToReveal(vacant, width, height, density, immersive);
        preview = projection.layout(width, height, density, immersive);
        return true;
    }

    StageLayout.Bounds target() {
        if (index < 0) return null;
        return preview == null ? fallback : preview.boundsOf(vacant);
    }

    String label() {
        if (!adding) return "切换到此应用";
        return preview == null ? "添加到分屏" : "插入此处";
    }

    StageLayout.Bounds presentation(String windowId) {
        return preview == null ? null : preview.boundsOf(windowId);
    }

    boolean previewing() {
        return preview != null;
    }

    boolean arming() { return arming; }

    boolean covering(boolean moving) {
        if (!moving) settling = false;
        return arming || previewing() || settling;
    }

    /** Recheck the final coordinates, including a last move delivered only in UP. */
    int finish(HyperRibbonSession.LayoutSnapshot layout, float x, float y) {
        int result = slot(layout, x, y);
        clear();
        return result;
    }

    private boolean retract() {
        if (preview == null) return false;
        preview = null;
        settling = true;
        return true;
    }

    boolean clear() {
        arming = false;
        start = null;
        projection = null;
        vacant = null;
        fallback = null;
        index = -1;
        return retract();
    }
}
