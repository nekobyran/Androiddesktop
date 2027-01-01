package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceCard;
import java.util.ArrayList;
import java.util.List;

/** A temporary redistribution inside a split card. No draft or recipe is replaced. */
final class SplitEmphasis {
    static final float MAX_WEIGHT = .92f;
    static final float MIN_TARGET_WEIGHT = .73f;
    private static final float MIN_MEANINGFUL_GAIN = .01f;
    private static final float MIN_FALLBACK_PEER_DP = 72f;
    private static final float MIN_FALLBACK_PEER_PX = 180f;

    final WorkspaceCard original, enlarged;
    final String returnFocus;
    final int targetIndex;

    SplitEmphasis(WorkspaceCard card, int index) {
        this(card, index, 0f, 0f);
    }

    SplitEmphasis(WorkspaceCard card, int index, float availableSpanPx, float minPeerPx) {
        if (card.effectiveFreeform() || card.apps.size() < 2 || index < 0 || index >= card.apps.size())
            throw new IllegalArgumentException("Invalid split member");
        List<Float> weights = computeWeights(card.weights, index, availableSpanPx, minPeerPx);
        if (weights == null) throw new IllegalArgumentException("Already at maximum");
        original = card;
        returnFocus = card.focusedWindowId;
        targetIndex = index;
        enlarged = card.withSplit(weights, card.axis);
    }

    /**
     * Recomputes temporary weights for a new scene geometry (e.g., fold/unfold or rotation while
     * enlarged). Returns {@code this} when unchanged, a refitted copy when peer floors tighten or
     * relax, or {@code null} when the smaller screen can no longer enlarge meaningfully.
     */
    SplitEmphasis refit(float availableSpanPx, float minPeerPx) {
        List<Float> weights = computeWeights(original.weights, targetIndex, availableSpanPx, minPeerPx);
        if (weights == null) return null;
        if (weights.equals(enlarged.weights)) return this;
        return new SplitEmphasis(original, weights, returnFocus, targetIndex);
    }

    /**
     * Prefers keeping every peer pane at or above {@code 320px} (the live VirtualDisplay minimum
     * edge) whenever doing so still allows the focused pane to expand to at least half the card,
     * preventing narrow peers from shrinking vertically into floating mid-air strips. On compact
     * phone widths where {@code 320px} peers would leave almost no room to enlarge, falls back to
     * a smaller tappable strip that still satisfies {@code ceil(crossSpan * 320 / maxEdge) + 2}
     * so {@link CanvasSize} can preserve full pane aspect within the service edge limit.
     */
    static float preferredMinPeerPx(float availableSpanPx, int count, float density) {
        return preferredMinPeerPx(availableSpanPx, 0f, count, density, CanvasSize.DEFAULT_MAX_EDGE);
    }

    static float preferredMinPeerPx(float availableSpanPx, float crossSpanPx, int count,
                                    float density, int maxEdge) {
        if (availableSpanPx <= 0f || count < 2) return 0f;
        int peers = count - 1;
        float d = density > 0f && Float.isFinite(density) ? density : 1f;
        float baseMin = availableSpanPx >= 320f * 2f * peers
                ? 320f
                : Math.min(320f, Math.max(MIN_FALLBACK_PEER_PX, MIN_FALLBACK_PEER_DP * d));
        if (crossSpanPx > 0f && maxEdge >= 320) {
            float aspectSafe = (float) Math.ceil(crossSpanPx * 320.0 / maxEdge) + 2f;
            return Math.max(baseMin, aspectSafe);
        }
        return baseMin;
    }

    static boolean canEnlarge(WorkspaceCard card, int index, float availableSpanPx, float minPeerPx) {
        if (card == null || card.effectiveFreeform() || card.apps.size() < 2
                || index < 0 || index >= card.apps.size()) return false;
        return computeWeights(card.weights, index, availableSpanPx, minPeerPx) != null;
    }

    private static List<Float> computeWeights(List<Float> source, int index,
                                              float availableSpanPx, float minPeerPx) {
        float old = source.get(index);
        float desired = Math.min(MAX_WEIGHT, Math.max(MIN_TARGET_WEIGHT, old + (1f - old) * .35f));
        if (desired <= old) return null;

        float minPeerFraction = availableSpanPx > 0f && minPeerPx > 0f
                ? Math.min(1f, minPeerPx / availableSpanPx) : 0f;
        int count = source.size();
        float[] floors = new float[count];
        float sumFloors = 0f;
        for (int i = 0; i < count; i++) {
            if (i == index) continue;
            floors[i] = minPeerFraction > 0f ? Math.min(source.get(i), minPeerFraction) : 0f;
            sumFloors += floors[i];
        }
        float maxChosen = Math.max(old, Math.min(MAX_WEIGHT, 1f - sumFloors));
        float chosen = Math.min(desired, maxChosen);
        if (chosen <= old + (minPeerFraction > 0f ? MIN_MEANINGFUL_GAIN : 0f)) return null;

        List<Float> weights = new ArrayList<>(source);
        weights.set(index, chosen);
        float remaining = 1f - chosen;

        // First try pure proportional scaling if every peer still clears its floor.
        boolean proportionalFits = true;
        if (1f - old > 0f) {
            float scale = remaining / (1f - old);
            for (int i = 0; i < count; i++) {
                if (i == index) continue;
                float candidate = source.get(i) * scale;
                if (candidate + 1e-6f < floors[i]) {
                    proportionalFits = false;
                    break;
                }
                weights.set(i, candidate);
            }
        } else {
            proportionalFits = false;
        }
        if (proportionalFits) return weights;

        // Otherwise hold peers at their floors and distribute surplus proportionally to reducible weight.
        float surplus = Math.max(0f, remaining - sumFloors);
        float sumExcess = 0f;
        for (int i = 0; i < count; i++) {
            if (i == index) continue;
            sumExcess += Math.max(0f, source.get(i) - floors[i]);
        }
        for (int i = 0; i < count; i++) {
            if (i == index) continue;
            float share = sumExcess > 0f
                    ? surplus * Math.max(0f, source.get(i) - floors[i]) / sumExcess
                    : 0f;
            weights.set(i, floors[i] + share);
        }
        return weights;
    }

    // Only one pane changed occupants. Keep both the displayed proportions
    // and the pane that will regain focus when the user restores the layout.
    SplitEmphasis afterExchange(WorkspaceCard card) {
        String focus = returnFocus;
        for (int i = 0; i < original.apps.size(); i++) {
            if (original.apps.get(i).id.equals(returnFocus)) focus = card.apps.get(i).id;
        }
        return new SplitEmphasis(card, enlarged.weights, focus, targetIndex);
    }

    private SplitEmphasis(WorkspaceCard card, List<Float> weights, String focus, int targetIndex) {
        original = card;
        enlarged = card.withSplit(weights, card.axis);
        returnFocus = focus;
        this.targetIndex = targetIndex;
    }

    boolean applies(WorkspaceCard card) {
        return card != null && !card.effectiveFreeform() && card.id.equals(original.id)
                && card.axis == original.axis && card.apps.equals(original.apps)
                && card.paneWeights.equals(original.paneWeights);
    }
}
