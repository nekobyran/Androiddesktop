package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Expansion bits are indexed by slot. An empty string represents the optional "+" slot. */
public record OpenCanvasPreferences(int pairMask, int trioMask, OpenCanvasPair pair,
                                    List<String> slots, String focus, List<String> pairOrder) {
    // Three expanded slots distinguish the panorama from two expanded windows without a "+".
    public static final int PANORAMIC = 7;
    public static final OpenCanvasPreferences DEFAULT = new OpenCanvasPreferences(
            PANORAMIC, PANORAMIC, OpenCanvasPair.DEFAULT, Collections.emptyList(), "", Collections.emptyList());

    public OpenCanvasPreferences {
        if (pair == null || (pairMask != PANORAMIC && (pairMask < 0 || pairMask > 3))
                || trioMask < 0 || trioMask > PANORAMIC || slots == null || focus == null
                || slots.size() > 3 || pairOrder == null)
            throw new IllegalArgumentException("Invalid Open Canvas layout");
        Set<String> ids = new HashSet<>();
        for (String id : slots) {
            if (id == null || (!id.isEmpty() && (id.trim().isEmpty() || !ids.add(id))))
                throw new IllegalArgumentException("Invalid Open Canvas card");
        }
        if (slots.isEmpty() ? !focus.isEmpty() : !ids.contains(focus) || ids.size() < 2)
            throw new IllegalArgumentException("Invalid Open Canvas focus");
        if (!pairOrder.isEmpty() && (pairOrder.size() != 2 || pairOrder.get(0) == null || pairOrder.get(1) == null
                || pairOrder.get(0).equals(pairOrder.get(1))
                || pairOrder.get(0).trim().isEmpty() || pairOrder.get(1).trim().isEmpty()))
            throw new IllegalArgumentException("Invalid Open Canvas pair order");
        if (ids.size() == 2 && ((slots.size() == 3) != (pairMask == PANORAMIC)
                || pairOrder.size() != 2 || !ids.containsAll(pairOrder)
                || slots.indexOf(pairOrder.get(0)) > slots.indexOf(pairOrder.get(1))))
            throw new IllegalArgumentException("Invalid Open Canvas pair slots");
        slots = Collections.unmodifiableList(new ArrayList<>(slots));
        pairOrder = Collections.unmodifiableList(new ArrayList<>(pairOrder));
    }

    public boolean referencesOnly(Set<String> validCards) {
        return validCards.containsAll(pairOrder) && slotsPresent(validCards);
    }

    private boolean slotsPresent(Set<String> validCards) {
        for (String id : slots) if (!id.isEmpty() && !validCards.contains(id)) return false;
        return true;
    }

    OpenCanvasPreferences withoutSlots() {
        return slots.isEmpty() ? this : new OpenCanvasPreferences(pairMask, trioMask, pair,
                Collections.emptyList(), "", pairOrder);
    }

    public OpenCanvasPreferences retain(Set<String> validCards) {
        boolean keepPair = validCards.containsAll(pairOrder);
        boolean keepSlots = slotsPresent(validCards);
        if (keepPair && keepSlots) return this;
        return new OpenCanvasPreferences(pairMask, trioMask, pair,
                keepSlots ? slots : Collections.emptyList(), keepSlots ? focus : "",
                keepPair ? pairOrder : Collections.emptyList());
    }
}
