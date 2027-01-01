package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Selects existing workspace cards for the session's tiled view. */
final class ParallelSession {
    static final int MAX_VISIBLE = 4;
    static final String ADD_NEW = "@add-new-slot";
    private static final String INSERT_PREFIX = "@insert-slot-";

    static String insertionTarget(int slot) { return INSERT_PREFIX + slot; }
    static boolean isInsertionTarget(String target) { return target != null && target.startsWith(INSERT_PREFIX); }
    static int insertionSlot(String target) {
        if (!isInsertionTarget(target)) return -1;
        try { return Integer.parseInt(target.substring(INSERT_PREFIX.length())); }
        catch (NumberFormatException ignored) { return -1; }
    }
    static int displayedSlot(int actualSlot, int insertionSlot, int count) {
        if (actualSlot < 0) return -1;
        int displayed = insertionSlot >= 0 && actualSlot >= insertionSlot ? actualSlot + 1 : actualSlot;
        return displayed >= count ? -1 : displayed;
    }

    private List<String> available = Collections.emptyList();
    private final List<String> visible = new ArrayList<>(MAX_VISIBLE);
    private int visibleLimit = MAX_VISIBLE;
    // Pins follow cards, never positions in an array that compacts on removal.
    private final Set<String> pinned = new HashSet<>();
    private String lastUnpinned;
    // The underlying grid stays intact while the user inspects one card.
    private List<String> presented = visible;
    private List<String> visibleSnapshot;
    private int returnFocus = -1;

    // Order stays dense for persistence and card operations. Holes are session-only.
    private int occupied;
    private static final String[] EMPTY = {"@empty-0", "@empty-1", "@empty-2", "@empty-3"};

    static String emptyTarget(int slot) { return EMPTY[slot]; }
    static int emptySlot(String target) {
        if (target != null) for (int i = 0; i < MAX_VISIBLE; i++) if (EMPTY[i].equals(target)) return i;
        return -1;
    }

    int occupiedSlots() { return occupied; }
    boolean vacant(int slot) {
        return !enlarged() && slot >= 0 && slot < MAX_VISIBLE && (occupied & (1 << slot)) == 0;
    }

    private void removeAt(int index) {
        int bits = occupied;
        for (int i = 0; i < index; i++) bits &= bits - 1;
        occupied &= ~Integer.lowestOneBit(bits);
        visible.remove(index);
    }

    private void fill(String id, int slot) {
        int bit = vacant(slot) ? 1 << slot : Integer.lowestOneBit(~occupied);
        visible.add(Integer.bitCount(occupied & (bit - 1)), id);
        occupied |= bit;
    }

    private List<String> restoreTargets;

    private static int clampVisibleLimit(int limit) {
        return Math.max(2, Math.min(MAX_VISIBLE, limit));
    }

    int visibleLimit() { return visibleLimit; }

    void beginRestore(List<String> savedVisibleCardIds) {
        beginRestore(savedVisibleCardIds, MAX_VISIBLE);
    }

    void beginRestore(List<String> savedVisibleCardIds, int restoredVisibleLimit) {
        visibleLimit = clampVisibleLimit(restoredVisibleLimit);
        if (savedVisibleCardIds == null || savedVisibleCardIds.isEmpty()) {
            restoreTargets = null;
            return;
        }
        List<String> targets = new ArrayList<>(Math.min(visibleLimit, savedVisibleCardIds.size()));
        for (String cardId : savedVisibleCardIds) {
            if (cardId != null && !cardId.isEmpty() && !targets.contains(cardId)) {
                targets.add(cardId);
                if (targets.size() == visibleLimit) break;
            }
        }
        visibleSnapshot = null;
        restoreTargets = targets.isEmpty() ? null : targets;
    }

    void finishRestore() {
        if (restoreTargets == null) return;
        restoreTargets = null;
        visibleSnapshot = null;
        // Saved cards have priority. Wait for all windows before filling the remaining slots.
        for (String cardId : available) {
            if (visible.size() >= visibleLimit) break;
            if (!visible.contains(cardId)) visible.add(cardId);
        }
        occupied = (1 << visible.size()) - 1;
    }

    void sync(List<String> orderedCardIds) {
        sync(orderedCardIds, null);
    }

    void sync(List<String> orderedCardIds, String pendingId) {
        sync(orderedCardIds, pendingId, -1);
    }

    void sync(List<String> orderedCardIds, String pendingId, int requestedSlot) {
        if (available.equals(orderedCardIds)) return;
        visibleSnapshot = null;
        List<String> previouslyAvailable = available;
        available = new ArrayList<>(orderedCardIds);
        if (restoreTargets != null) {
            visible.clear();
            for (String cardId : restoreTargets) {
                if (available.contains(cardId) && !visible.contains(cardId)) {
                    visible.add(cardId);
                    if (visible.size() >= visibleLimit) break;
                }
            }
            occupied = (1 << visible.size()) - 1;
            return;
        }
        boolean removedVisible = false;
        for (int i = visible.size() - 1; i >= 0; i--) {
            if (!available.contains(visible.get(i))) {
                removeAt(i);
                removedVisible = true;
            }
        }
        pinned.retainAll(visible);
        if (!visible.contains(lastUnpinned)) lastUnpinned = null;
        for (String cardId : available) {
            if (visible.size() >= visibleLimit) break;
            if (!cardId.equals(pendingId) && !previouslyAvailable.contains(cardId) && !visible.contains(cardId)) fill(cardId, requestedSlot);
        }
        if (removedVisible && visibleLimit < MAX_VISIBLE) {
            for (String cardId : available) {
                if (visible.size() >= visibleLimit) break;
                if (!cardId.equals(pendingId) && !visible.contains(cardId)) fill(cardId, -1);
            }
        }
        if (visible.isEmpty() && !available.isEmpty()) fill(available.get(0), requestedSlot);
        if (visible.size() < 2) pinned.clear();
        if (enlarged() && !visible.contains(presented.get(0))) restore();
    }

    boolean configureScene(List<String> all, List<String> chosen, boolean firstFixed) {
        if (chosen.size() < 2 || chosen.size() > 3 || !all.containsAll(chosen)
                || new HashSet<>(chosen).size() != chosen.size()) return false;
        clear();
        available = new ArrayList<>(all);
        visible.addAll(chosen);
        occupied = (1 << visible.size()) - 1;
        for (int i = 0; i < chosen.size(); i++) {
            if ((i == 0) == firstFixed) pinned.add(chosen.get(i));
            else lastUnpinned = chosen.get(i);
        }
        return true;
    }

    boolean applyTileCount(int targetCount, String focusedCardId, boolean resetToDefaultGrid) {
        if (targetCount < 2 || targetCount > MAX_VISIBLE) return false;
        if (targetCount < visible.size() && pinned.size() > targetCount) return false;
        if (enlarged()) restore();
        if (targetCount < visible.size()) {
            Set<String> keep = new HashSet<>(pinned);
            if (keep.size() < targetCount && focusedCardId != null && visible.contains(focusedCardId)) {
                keep.add(focusedCardId);
            }
            for (String cardId : visible) {
                if (keep.size() >= targetCount) break;
                keep.add(cardId);
            }
            visible.retainAll(keep);
            occupied = (1 << visible.size()) - 1;
            if (!visible.contains(lastUnpinned)) lastUnpinned = null;
            visibleLimit = targetCount;
            visibleSnapshot = null;
            return true;
        }
        visibleLimit = resetToDefaultGrid ? MAX_VISIBLE : targetCount;
        if (targetCount > visible.size()) {
            for (String cardId : available) {
                if (visible.size() >= targetCount) break;
                if (!visible.contains(cardId)) fill(cardId, -1);
            }
        }
        if (!resetToDefaultGrid) occupied = (1 << visible.size()) - 1;
        visibleSnapshot = null;
        return true;
    }

    void clear() {
        restoreTargets = null;
        available = Collections.emptyList();
        visible.clear();
        visibleLimit = MAX_VISIBLE;
        occupied = 0;
        visibleSnapshot = null;
        pinned.clear();
        lastUnpinned = null;
        restore();
    }

    boolean matchesVisible(List<String> expected) {
        return visible.equals(expected);
    }

    boolean canReorder(List<String> ordered) {
        if (enlarged() || ordered == null || ordered.size() != visible.size() || visible.equals(ordered)) return false;
        for (int i = 0; i < visible.size(); i++) {
            String id = visible.get(i);
            if (!ordered.contains(id) || (pinned(id) && !id.equals(ordered.get(i)))) return false;
        }
        return true;
    }

    boolean reorderVisible(List<String> ordered) {
        if (!canReorder(ordered)) return false;
        visible.clear();
        visible.addAll(ordered);
        visibleSnapshot = null;
        return true;
    }

    int indexOf(String cardId) {
        return presented.indexOf(cardId);
    }

    int size() {
        return presented.size();
    }

    boolean enlarged() { return presented != visible; }

    boolean enlarge(String cardId, int focusedWindow) {
        if (enlarged() || !visible.contains(cardId)) return false;
        presented = Collections.singletonList(cardId);
        returnFocus = focusedWindow;
        return true;
    }

    int restore() {
        int previous = returnFocus;
        presented = visible;
        returnFocus = -1;
        return previous;
    }

    boolean pinned(String cardId) { return pinned.contains(cardId); }
    boolean hasPins() { return !pinned.isEmpty(); }
    boolean allPinned() { return hasPins() && pinned.size() == visible.size(); }

    boolean setPinned(String cardId, boolean value) {
        if (enlarged() || !visible.contains(cardId)) return false;
        if (!value) return pinned.remove(cardId);
        if (size() < 2) return false;
        if (cardId.equals(lastUnpinned)) lastUnpinned = null;
        return pinned.add(cardId);
    }

    void focused(String cardId) {
        if (!enlarged() && visible.contains(cardId) && !pinned(cardId)) lastUnpinned = cardId;
    }

    /** Without an explicit choice, only rotate into a known unfixed destination. */
    String rotationTarget() {
        if (!hasPins() || enlarged()) return null;
        if (lastUnpinned != null) return lastUnpinned;
        if (visible.size() - pinned.size() == 1) {
            for (String id : visible) if (!pinned(id)) return id;
        }
        return null;
    }

    boolean needsReplacementTarget(String cardId) {
        return (hasPins() || visible.size() >= visibleLimit) && !visible.contains(cardId);
    }

    List<String> visibleCardIds() {
        return enlarged() ? presented : gridCardIds();
    }

    List<String> gridCardIds() {
        if (visibleSnapshot == null) visibleSnapshot = Collections.unmodifiableList(new ArrayList<>(visible));
        return visibleSnapshot;
    }

    String replacementTarget(String preferredCardId) {
        if (presented.contains(preferredCardId)) return preferredCardId;
        return presented.isEmpty() ? null : presented.get(0);
    }

    CardPlacement select(String source, String preferred) {
        if (enlarged() && !presented.contains(source)) return null;
        if (hasPins() && !visible.contains(source)) return replace(source, rotationTarget());
        return CardPlacement.select(visible, visibleLimit, source, preferred, false);
    }

    CardPlacement replace(String source, String target) {
        if (enlarged() || pinned(target) || pinned(source)) return null;
        return CardPlacement.select(visible, MAX_VISIBLE, source, target, true);
    }

    boolean acceptsDrop(String source, String destination) {
        if (destination == null || enlarged() || pinned(source) || pinned(destination)) return false;
        int empty = emptySlot(destination);
        if (empty >= 0) return vacant(empty);
        if (isInsertionTarget(destination)) {
            int slot = insertionSlot(destination);
            return canInsertAt(slot) && CardPlacement.acceptsDrop(visible, MAX_VISIBLE, source, null);
        }
        if (ADD_NEW.equals(destination)) return CardPlacement.acceptsDrop(visible, MAX_VISIBLE, source, null);
        return CardPlacement.acceptsDrop(visible, MAX_VISIBLE, source, destination);
    }

    private boolean canInsertAt(int slot) {
        if (slot < 0 || slot > size()) return false;
        // Insertion previews pack cards in reading order. A hole before a pin
        // would shift it even if the insertion itself is after the pin.
        for (int i = 0; i < size(); i++) {
            if (!pinned(visible.get(i))) continue;
            int prefix = (1 << (i + 1)) - 1;
            if (i >= slot || (occupied & prefix) != prefix) return false;
        }
        return true;
    }

    CardPlacement planDrop(String source, String destination) {
        if (!acceptsDrop(source, destination)) return null;
        if (emptySlot(destination) >= 0) return new CardPlacement(CardPlacement.Action.APPEND, source, destination);
        if (isInsertionTarget(destination)) {
            int slot = insertionSlot(destination);
            if (slot == size()) return new CardPlacement(CardPlacement.Action.APPEND, source, destination);
            return CardPlacement.insert(visible, MAX_VISIBLE, source, slot);
        }
        return ADD_NEW.equals(destination) ? CardPlacement.insert(visible, MAX_VISIBLE, source, size())
                : replace(source, destination);
    }

    boolean commit(CardPlacement placement) {
        if (placement == null) return false;
        // A pin or a temporary enlargement can happen while the incoming app opens.
        if (placement.action() == CardPlacement.Action.FOCUS) return presented.contains(placement.source());
        if (enlarged() || pinned(placement.source()) || pinned(placement.target())) return false;
        if (placement.action() == CardPlacement.Action.INSERT_BEFORE
                && !canInsertAt(visible.indexOf(placement.target()))) return false;
        if (placement.action() == CardPlacement.Action.APPEND) {
            int slot = emptySlot(placement.target());
            int from = visible.indexOf(placement.source());
            if (!available.contains(placement.source()) || visible.size() >= MAX_VISIBLE
                    || (slot >= 0 ? !vacant(slot) : from >= 0)) return false;
            if (isInsertionTarget(placement.target())) {
                if (insertionSlot(placement.target()) != size() || !canInsertAt(size())) return false;
                visible.add(placement.source());
                occupied = (1 << visible.size()) - 1;
            } else {
                if (from >= 0) removeAt(from);
                fill(placement.source(), slot);
            }
        } else {
            if (!placement.apply(available, visible, MAX_VISIBLE)) return false;
            if (placement.action() == CardPlacement.Action.INSERT_BEFORE) occupied = (1 << visible.size()) - 1;
        }
        if (visible.size() > visibleLimit) visibleLimit = visible.size();
        visibleSnapshot = null;
        if (!visible.contains(lastUnpinned)) lastUnpinned = null;
        return true;
    }

    boolean place(String source, String target) {
        return !java.util.Objects.equals(source, target) && commit(planDrop(source, target));
    }
}
