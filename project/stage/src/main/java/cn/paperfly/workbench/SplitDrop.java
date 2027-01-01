package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceCard;
import java.util.List;

/** Insertion choices for one drag. Hit the visible panes, preview the resulting layout. */
final class SplitDrop {
    // Only a rail edge can change the axis. Interior slots and Dock drops keep it.
    record Slot(int index, StageLayout.Bounds bounds, String label, RailSplitDrop side, boolean horizontal) {
        String railLabel() {
            if (side != null) return label;
            return horizontal ? "左右分屏 · 插入中间" : "上下分屏 · 插入中间";
        }
    }

    final WorkspaceCard target;
    private final WorkspaceCard railSource;
    final StageLayout.SplitArea split;
    final int incoming;
    private final Slot[] edges;
    private RailSplitDrop lastEdge;
    private final float[] centers;
    private final Slot[] slots;

    /** A rail drag carries the entire immutable source card. A Dock drag carries one member. */
    SplitDrop(WorkspaceCard target, List<Float> visibleWeights, WorkspaceCard railSource, StageLayout.SplitArea split) {
        this.target = target;
        this.railSource = railSource;
        incoming = railSource == null ? 1 : railSource.apps.size();
        this.split = split;
        boolean horizontal = split.horizontal();
        StageLayout.Bounds area = split.bounds();
        float gap = split.gap();
        int count = target.apps.size();
        if (railSource == null) {
            edges = null;
        } else {
            RailSplitDrop[] sides = RailSplitDrop.values();
            edges = new Slot[sides.length];
            for (RailSplitDrop side : sides) {
                float spacing = side.axis == 1 ? split.gapX() : split.gapY();
                edges[side.ordinal()] = new Slot(side.before ? 0 : count,
                        side.region(area, count, incoming, spacing), side.label, side, side.axis == 1);
            }
        }
        centers = new float[count];
        slots = new Slot[count + 1];
        float origin = horizontal ? area.left : area.top;
        float length = horizontal ? area.width() : area.height();
        float oldSpace = length - gap * (count - 1);
        float newSpace = Math.max(0, length - gap * (count + incoming - 1));
        // SplitWeights.join and reconcile allocate space by member count.
        float retained = count / (float) (count + incoming);
        float span = newSpace * (1 - retained) + gap * (incoming - 1);
        float visibleBefore = 0, before = 0;
        for (int i = 0; i <= count; i++) {
            float offset = origin + i * gap;
            float start = offset + newSpace * retained * before;
            StageLayout.Bounds bounds = horizontal
                    ? new StageLayout.Bounds(start, area.top, start + span, area.bottom)
                    : new StageLayout.Bounds(area.left, start, area.right, start + span);
            String label = i == 0 ? (horizontal ? "放在左侧" : "放在上方")
                    : i == count ? (horizontal ? "放在右侧" : "放在下方") : "插入此处";
            slots[i] = new Slot(i, bounds, label, null, horizontal);
            if (i < count) {
                float weight = visibleWeights.get(i);
                centers[i] = offset + oldSpace * (visibleBefore + weight * .5f);
                visibleBefore += weight;
                before += target.weights.get(i);
            }
        }
    }

    boolean matchesRailCards(WorkspaceCard source, WorkspaceCard primary) {
        return railSource != null && railSource == source && target == primary;
    }

    /** MOVE and UP resolve the same cached choice, even when crossing a diagonal. */
    Slot railAt(float x, float y) {
        if (edges == null) throw new IllegalStateException("Dock drops use the current axis");
        Slot middle = middleAt(x, y);
        if (middle != null) {
            lastEdge = null;
            return middle;
        }
        lastEdge = RailSplitDrop.at(split.bounds(), x, y, lastEdge);
        return edges[lastEdge.ordinal()];
    }

    /** Same group shares as SplitWeights.join. Reuse the output across changes of direction. */
    void railDividers(Slot slot, float[] out) {
        int existing = target.apps.size();
        float retained = existing / (float) (existing + incoming);
        StageLayout.Bounds area = split.bounds();
        float origin = slot.horizontal() ? area.left : area.top;
        float length = slot.horizontal() ? area.width() : area.height();
        float gap = slot.horizontal() ? split.gapX() : split.gapY();
        float available = length - gap * (existing + incoming - 1);
        float sum = 0;
        for (int i = 0; i < existing + incoming - 1; i++) {
            int j = i - slot.index();
            if (j >= 0 && j < incoming) sum += railSource.weights.get(j) * (1 - retained);
            else sum += target.weights.get(j < 0 ? i : i - incoming) * retained;
            out[i] = origin + available * sum + (i + .5f) * gap;
        }
    }

    /** Reserve the outside fifth on all four edges for explicit rail directions.
     * Near a divider the current axis wins, including temporarily emphasized panes. */
    Slot middleAt(float x, float y) {
        StageLayout.Bounds area = split.bounds();
        if (centers.length < 2 || Math.abs(x - area.left - area.width() * .5f) > area.width() * .3f
                || Math.abs(y - area.top - area.height() * .5f) > area.height() * .3f) return null;
        Slot slot = at(x, y);
        return slot.index() == 0 || slot.index() == centers.length ? null : slot;
    }

    Slot at(float x, float y) {
        float position = split.horizontal() ? x : y;
        int index = 0;
        while (index < centers.length && position >= centers[index]) index++;
        return slots[index];
    }
}
