package cn.paperfly.workbench;

/** Choose the closest edge in normalized main-card coordinates. */
enum RailSplitDrop {
    LEFT(1, true, "左右分屏 · 放在左侧"), RIGHT(1, false, "左右分屏 · 放在右侧"),
    TOP(2, true, "上下分屏 · 放在上方"), BOTTOM(2, false, "上下分屏 · 放在下方");

    final int axis;
    final boolean before;
    final String label;

    RailSplitDrop(int axis, boolean before, String label) {
        this.axis = axis;
        this.before = before;
        this.label = label;
    }

    static RailSplitDrop at(StageLayout.Bounds area,float x,float y){
        return at(area, x, y, null);
    }

    static RailSplitDrop at(StageLayout.Bounds area, float x, float y, RailSplitDrop previous) {
        float dx = (x - area.left) / area.width() - .5f;
        float dy = (y - area.top) / area.height() - .5f;
        // Near the crossing of the diagonals a tiny offset can flash the perpendicular split.
        // Retain the axis, but still cross from left to right (or top to bottom) at the center.
        boolean horizontal;
        if (previous != null && Math.max(Math.abs(dx), Math.abs(dy)) < .04f) {
            horizontal = previous.axis == 1;
        } else {
            horizontal = Math.abs(dx) == Math.abs(dy) ? area.width() >= area.height() : Math.abs(dx) > Math.abs(dy);
        }
        if (horizontal) return dx < 0 ? LEFT : RIGHT;
        return dy < 0 ? TOP : BOTTOM;
    }

    StageLayout.Bounds region(StageLayout.Bounds area,int existing,int incoming,float gap){
        boolean horizontal=axis==1;
        int count=existing+incoming;
        float length=horizontal?area.width():area.height();
        float span=(length-gap*(count-1))*incoming/count+gap*(incoming-1);
        float start=before?0:length-span;
        return horizontal
                ?new StageLayout.Bounds(area.left+start,area.top,area.left+start+span,area.bottom)
                :new StageLayout.Bounds(area.left,area.top+start,area.right,area.top+start+span);
    }
}
