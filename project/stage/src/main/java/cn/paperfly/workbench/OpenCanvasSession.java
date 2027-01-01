package cn.paperfly.workbench;

import cn.paperfly.workbench.model.OpenCanvasPair;
import cn.paperfly.workbench.model.OpenCanvasPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Session state for up to three live cards in Open Canvas (全景屏).
 *
 * Defaults to the signature 3-slot 2D panoramic skeleton (panoramicTrio = true:
 * Top-Left, Top-Right, Bottom) where every slot holds a full panoramic canvas
 * and unoccupied slots render as interactive "+" cards, avoiding cramped equal splits
 * on phones and giving an immediate panoramic posture on tablets as well.
 *
 * Manual arrangements:
 *   * 2-app pair splits (5:5 / 7:3 / 3:7 / single expanded / pure 2-full without bottom "+");
 *   * 3-app arrangements (3-column equal split, 2+1 T-stack, 2D Left-2-Right-1, 3-full).
 */
final class OpenCanvasSession {
    static final int MAX_VISIBLE = 3;

    enum SplitRatio {
        LEFT_NARROW(.3f), EQUAL(.5f), LEFT_WIDE(.7f);

        final float fraction;

        SplitRatio(float fraction) { this.fraction = fraction; }
    }

    private List<String> available = Collections.emptyList();
    private final String[] slots = new String[MAX_VISIBLE];
    private final boolean[] expanded = new boolean[]{true, true, true};
    private boolean panoramicTrio = true;
    private int focusedSlot = 0;
    private boolean overview = false;
    private OpenCanvasPair pair = OpenCanvasPair.DEFAULT;
    private record Expansion(String target, String focus, String member, boolean[] phoneGrid) {}
    private Expansion expansion;
    private List<String> visibleSnapshot = Collections.emptyList();
    private OpenCanvasLayout restingLayout;

    private OpenCanvasPreferences preferences = OpenCanvasPreferences.DEFAULT;

    /** Seed all slots before the first surface is sized, including any hidden replacement cards. */
    void restore(List<String> orderedCardIds, OpenCanvasPreferences saved) {
        clear();
        preferences = saved;
        if (saved.slots().isEmpty()) {
            sync(orderedCardIds);
            return;
        }
        for (String id : saved.slots()) {
            if (!id.isEmpty() && !orderedCardIds.contains(id)) {
                sync(orderedCardIds);
                return;
            }
        }
        available = new ArrayList<>(orderedCardIds);
        for (int i = 0; i < saved.slots().size(); i++) {
            String id = saved.slots().get(i);
            if (!id.isEmpty()) slots[i] = id;
        }
        applyLayoutPreference();
        focusCard(saved.focus());
    }

    private void applyLayoutPreference() {
        int count = size();
        if (count < 2) return;
        int mask = count == 2 ? preferences.pairMask() : preferences.trioMask();
        String focus = focusedCardId();
        panoramicTrio = mask == OpenCanvasPreferences.PANORAMIC;
        if (!panoramicTrio && slots[2] != null && count == 2) packOccupiedSlots(focus);
        if (count == 2) {
            pair = preferences.pair();
            if (mask != OpenCanvasPreferences.PANORAMIC && !preferences.pairOrder().isEmpty()
                    && preferences.pairOrder().get(1).equals(slots[0]) && preferences.pairOrder().get(0).equals(slots[1])) {
                pair = pair.swapped();
                mask = ((mask & 1) << 1) | ((mask & 2) >> 1);
            }
        }
        for (int i = 0; i < MAX_VISIBLE; i++) expanded[i] = (mask & (1 << i)) != 0;
        clampState();
    }

    /** Save committed geometry only. Overview and temporary zoom must not become a new preset. */
    OpenCanvasPreferences snapshot(OpenCanvasPreferences previous) {
        int count = size();
        if (count < 2) return previous;
        String focus = expansion != null && indexOf(expansion.focus) >= 0 ? expansion.focus : focusedCardId();
        int mask = 0;
        for (int i = 0; i < count; i++) {
            boolean large = expansion == null ? isExpanded(i) : expansion.phoneGrid != null
                    ? expansion.phoneGrid[i] : isExpanded(i) && !expansion.target.equals(slots[i]);
            if (large) mask |= 1 << i;
        }
        if (count == 2 && panoramicTrio) mask = OpenCanvasPreferences.PANORAMIC;
        int pairMask = count == 2 ? mask : previous.pairMask();
        int trioMask = count == 3 ? mask : previous.trioMask();
        OpenCanvasPair sizes = count == 2 ? pair : previous.pair();
        if (pairMask == previous.pairMask() && trioMask == previous.trioMask()
                && sizes.equals(previous.pair()) && previous.focus().equals(focus) && matchesSlots(previous.slots()))
            return previous;
        List<String> ids = new ArrayList<>(displaySlotCount());
        for (int i = 0; i < displaySlotCount(); i++) ids.add(slots[i] == null ? "" : slots[i]);
        preferences = new OpenCanvasPreferences(pairMask, trioMask, sizes, ids, focus,
                count == 2 ? collectOccupied() : previous.pairOrder());
        return preferences;
    }

    private boolean matchesSlots(List<String> ids) {
        if (ids.size() != displaySlotCount()) return false;
        for (int i = 0; i < ids.size(); i++) {
            if (!ids.get(i).equals(slots[i] == null ? "" : slots[i])) return false;
        }
        return true;
    }

    void sync(List<String> orderedCardIds) {
        sync(orderedCardIds, null);
    }

    // A picker replacement or explicit slot placement is registered before its first layout.
    // Do not let the auto-fill pass turn it into an already-visible card prematurely.
    void sync(List<String> orderedCardIds, String pendingPlacementId) {
        if (orderedCardIds == null) orderedCardIds = Collections.emptyList();
        if (available.equals(orderedCardIds)) {
            clampState();
            return;
        }
        String previousFocusedId = focusedCardId();
        List<String> prevVisible = collectOccupied();
        int prevOccupiedCount = prevVisible.size();
        List<String> previouslyAvailable = available;
        available = new ArrayList<>(orderedCardIds);

        // Remove cards no longer present in workspace, preserving surviving cards' slot indices.
        for (int i = 0; i < MAX_VISIBLE; i++) {
            if (slots[i] != null && !available.contains(slots[i])) {
                slots[i] = null;
                if (!panoramicTrio) expanded[i] = false;
            }
        }
        if (!panoramicTrio) {
            packOccupiedSlots(previousFocusedId);
        }

        // Auto-fill newly added cards into empty slots.
        for (String cardId : available) {
            if (size() == MAX_VISIBLE) break;
            if (!cardId.equals(pendingPlacementId)
                    && !previouslyAvailable.contains(cardId)
                    && indexOf(cardId) < 0) {
                int empty = firstEmptySlot();
                if (empty >= 0) {
                    slots[empty] = cardId;
                    expanded[empty] = panoramicTrio;
                }
            }
        }

        // Initial entry: if no slots are occupied yet, populate up to 3 cards from available.
        if (size() == 0 && !available.isEmpty()) {
            int filled = 0;
            for (String cardId : available) {
                if (filled == MAX_VISIBLE) break;
                if (cardId.equals(pendingPlacementId)) continue;
                slots[filled] = cardId;
                expanded[filled] = true;
                filled++;
            }
            if (filled > 0) {
                panoramicTrio = true;
                Arrays.fill(expanded, true);
            }
        }

        int newOccupiedCount = size();
        // Dropping below 2 apps restores the 3-slot panoramic skeleton with "+" placeholders.
        if (newOccupiedCount < 2) {
            panoramicTrio = true;
            Arrays.fill(expanded, true);
        }

        if (previousFocusedId != null) {
            int restored = indexOf(previousFocusedId);
            if (restored >= 0) focusedSlot = restored;
        }
        List<String> nextVisible = collectOccupied();
        if (!prevVisible.equals(nextVisible)) pair = OpenCanvasPair.DEFAULT.withAxis(pair.axis());
        // Removing the third window restores the original pair, never an unrelated pair's widths.
        boolean returningPair = newOccupiedCount == 2 && prevOccupiedCount == MAX_VISIBLE
                && preferences.pairOrder().size() == 2 && nextVisible.containsAll(preferences.pairOrder());
        if (returningPair || prevOccupiedCount < newOccupiedCount) {
            expansion = null;
            applyLayoutPreference();
        }
        if (expansion != null && (newOccupiedCount < 2 || indexOf(expansion.target) < 0
                || (expansion.phoneGrid != null && !prevVisible.equals(nextVisible)))) expansion = null;
        clampState();
        invalidateVisibleSnapshot();
    }

    void clear() {
        available = Collections.emptyList();
        Arrays.fill(slots, null);
        Arrays.fill(expanded, true);
        panoramicTrio = true;
        focusedSlot = 0;
        overview = false;
        pair = OpenCanvasPair.DEFAULT;
        preferences = OpenCanvasPreferences.DEFAULT;
        expansion = null;
        restingLayout = null;
        invalidateVisibleSnapshot();
    }

    /** Number of live occupied cards (0..3). */
    int size() {
        int count = 0;
        for (int i = 0; i < MAX_VISIBLE; i++) {
            if (slots[i] != null) count++;
        }
        return count;
    }

    /** True when showing the default 3-slot 2D panoramic skeleton (occupied + "+" empty slots). */
    boolean isPanoramicTrio() { return panoramicTrio; }

    /** True when explicitly in pure 2-app pair layout (without the 3rd "+" panoramic slot). */
    boolean isPairMode() { return !panoramicTrio && size() == 2; }

    /** Total visual slot count rendered by OpenCanvasLayout (always 3 in panoramicTrio, else size()). */
    int displaySlotCount() { return panoramicTrio ? MAX_VISIBLE : size(); }

    /** Card ID occupying visual slot {@code slot}, or {@code null} if empty ("+"). */
    String cardAtSlot(int slot) {
        return slot >= 0 && slot < displaySlotCount() ? slots[slot] : null;
    }

    boolean isSlotEmpty(int slot) {
        return slot >= 0 && slot < displaySlotCount() && slots[slot] == null;
    }

    int firstEmptySlot() {
        for (int i = 0; i < MAX_VISIBLE; i++) {
            if (slots[i] == null) return i;
        }
        return -1;
    }

    /** Visual slot index of {@code cardId} (0..displaySlotCount()-1), or -1 if not visible. */
    int indexOf(String cardId) {
        if (cardId == null) return -1;
        int limit = displaySlotCount();
        for (int i = 0; i < limit; i++) {
            if (cardId.equals(slots[i])) return i;
        }
        return -1;
    }

    /** Ordered list of currently visible live card IDs (never contains null). */
    List<String> visibleCardIds() {
        if (visibleSnapshot == null) {
            visibleSnapshot = Collections.unmodifiableList(collectOccupied());
        }
        return visibleSnapshot;
    }

    boolean[] occupiedSlotsSnapshot() {
        int count = displaySlotCount();
        boolean[] occ = new boolean[count];
        for (int i = 0; i < count; i++) occ[i] = slots[i] != null;
        return occ;
    }

    OpenCanvasLayout layout(int width, int height, float density) {
        if (restingLayout == null || !restingLayout.matches(width, height, density, this)) {
            int count = displaySlotCount();
            boolean[] exp = new boolean[count];
            boolean[] occ = new boolean[count];
            for (int i = 0; i < count; i++) {
                exp[i] = panoramicTrio || expanded[i];
                occ[i] = slots[i] != null;
            }
            restingLayout = new OpenCanvasLayout(width, height, density, count, focusedSlot(),
                    isOverview(), exp, occ, panoramicTrio, pair);
        }
        return restingLayout;
    }

    boolean isPhoneGrid(boolean compactPhone) {
        return compactPhone && !panoramicTrio && size() == MAX_VISIBLE;
    }

    int focusedSlot() {
        return displaySlotCount() == 0 ? -1 : focusedSlot;
    }

    String focusedCardId() {
        return focusedSlot >= 0 && focusedSlot < displaySlotCount() ? slots[focusedSlot] : null;
    }

    boolean canOverview() {
        return panoramicTrio ? size() >= 1 : size() >= 2;
    }

    boolean isOverview() { return overview && canOverview(); }

    boolean setOverview(boolean enabled) {
        boolean next = enabled && canOverview();
        if (overview == next) return false;
        overview = next;
        return true;
    }

    boolean toggleOverview() { return setOverview(!isOverview()); }

    boolean isExpanded(int slot) {
        if (slot < 0 || slot >= displaySlotCount()) return false;
        return panoramicTrio || expanded[slot];
    }

    int expandedCount() {
        if (panoramicTrio) return MAX_VISIBLE;
        int n = 0;
        int limit = displaySlotCount();
        for (int i = 0; i < limit; i++) if (expanded[i]) n++;
        return n;
    }

    boolean[] expandedSnapshot() {
        int count = displaySlotCount();
        boolean[] copy = new boolean[count];
        for (int i = 0; i < count; i++) copy[i] = panoramicTrio || expanded[i];
        return copy;
    }

    /** Switches back into the default 3-slot 2D panoramic skeleton (with "+" empty slots when < 3 apps). */
    boolean enterPanoramicTrio() {
        boolean changed = !panoramicTrio || overview || expansion != null;
        for (int i = 0; i < MAX_VISIBLE; i++) {
            if (!expanded[i]) {
                expanded[i] = true;
                changed = true;
            }
        }
        panoramicTrio = true;
        overview = false;
        if (changed) expansion = null;
        clampState();
        return changed;
    }

    // Remember just the change made by the window menu. Never replay a list of
    // members over subsequent closes, moves, or an explicit arrangement.
    boolean expandTemporarily(String cardId, String focusedMember) {
        int slot = indexOf(cardId);
        if (slot < 0 || size() < 2 || isExpanded(slot) || isOverview()) return false;
        Expansion origin = new Expansion(cardId, focusedCardId(), focusedMember, null);
        setExpanded(slot, true);
        expansion = origin;
        return true;
    }

    boolean zoomPhoneGrid(String cardId, String focusedMember) {
        int slot = indexOf(cardId);
        if (slot < 0 || panoramicTrio || size() != MAX_VISIBLE || isOverview()) return false;
        Expansion origin = new Expansion(cardId, focusedCardId(), focusedMember, expanded.clone());
        enterPanoramicTrio();
        focusedSlot = slot;
        expansion = origin;
        return true;
    }

    boolean canRestoreExpansion() { return expansion != null; }

    String returnMember() { return expansion == null ? null : expansion.member; }

    boolean restoresExpansion(String cardId) {
        return expansion != null && (expansion.target.equals(cardId)
                || (expansion.phoneGrid != null && indexOf(cardId) >= 0));
    }

    boolean restoreExpansion() {
        Expansion origin = expansion;
        expansion = null;
        if (origin == null) return false;
        if (origin.phoneGrid != null) {
            panoramicTrio = false;
            System.arraycopy(origin.phoneGrid, 0, expanded, 0, MAX_VISIBLE);
        } else if (!setExpanded(indexOf(origin.target), false)) return false;
        overview = false;
        focusCard(origin.focus);
        return true;
    }

    boolean setExpanded(int slot, boolean value) {
        if (slot < 0 || slot >= displaySlotCount() || slots[slot] == null) return false;
        if (panoramicTrio && value) return false;
        if (!panoramicTrio && expanded[slot] == value) return false;
        expansion = null;
        if (panoramicTrio && !value) {
            if (size() < 2) return false;
            String targetId = slots[slot];
            String focusedId = focusedCardId();
            panoramicTrio = false;
            packOccupiedSlots(focusedId);
            int count = size();
            for (int i = 0; i < count; i++) expanded[i] = true;
            for (int i = count; i < MAX_VISIBLE; i++) expanded[i] = false;
            int packedTarget = indexOf(targetId);
            if (packedTarget >= 0) expanded[packedTarget] = false;
            overview = false;
            clampState();
            return true;
        }
        expanded[slot] = value;
        if (value) {
            overview = false;
            focusedSlot = slot;
            if (size() == MAX_VISIBLE && expandedCount() == MAX_VISIBLE) {
                panoramicTrio = true;
            }
        }
        clampState();
        return true;
    }

    boolean toggleExpanded(int slot) {
        if (slot < 0 || slot >= displaySlotCount() || slots[slot] == null) return false;
        return setExpanded(slot, !isExpanded(slot));
    }

    /** Preset: set exact expanded count (0..size()), prioritizing focusedSlot first. */
    boolean applyExpandedCount(int targetCount) {
        int count = size();
        if (count < 2) return false;
        int clamped = Math.max(0, Math.min(count, targetCount));
        if (count == MAX_VISIBLE && clamped == MAX_VISIBLE) {
            return enterPanoramicTrio();
        }
        String focusedId = focusedCardId();
        boolean wasPanoramic = panoramicTrio;
        boolean wasOverview = overview;
        boolean[] prevExpanded = expanded.clone();
        panoramicTrio = false;
        packOccupiedSlots(focusedId);
        int packedFocus = focusedSlot;
        boolean[] next = new boolean[MAX_VISIBLE];
        int remaining = clamped;
        if (remaining > 0 && packedFocus >= 0 && packedFocus < count) {
            next[packedFocus] = true;
            remaining--;
        }
        for (int i = 0; i < count && remaining > 0; i++) {
            if (!next[i]) {
                next[i] = true;
                remaining--;
            }
        }
        boolean changed = wasPanoramic || wasOverview;
        for (int i = 0; i < MAX_VISIBLE; i++) {
            if (expanded[i] != next[i]) {
                expanded[i] = next[i];
                changed = true;
            }
        }
        if (clamped == 0 && pair.split() != .5f) {
            pair = pair.at(.5f);
            changed = true;
        }
        overview = false;
        if (changed) expansion = null;
        clampState();
        return changed || !Arrays.equals(prevExpanded, expanded);
    }

    boolean expandAll() {
        return size() == MAX_VISIBLE ? enterPanoramicTrio() : applyExpandedCount(size());
    }

    boolean shrinkAll() { return applyExpandedCount(0); }

    OpenCanvasPair pair() { return pair; }

    boolean setPairAxis(OpenCanvasPair.Axis axis) {
        if (size() != 2 || axis == null) return false;
        if (panoramicTrio) {
            String focusedId = focusedCardId();
            panoramicTrio = false;
            packOccupiedSlots(focusedId);
            expanded[0] = false;
            expanded[1] = false;
            expanded[2] = false;
            pair = pair.withAxis(axis);
            overview = false;
            expansion = null;
            clampState();
            return true;
        }
        if (pair.axis() == axis) return false;
        pair = pair.withAxis(axis);
        overview = false;
        return true;
    }

    boolean setSplitRatio(SplitRatio ratio) {
        return ratio != null && setDividerPosition(ratio.fraction);
    }

    // The layout has already applied the magnetic stops, exactly once.
    boolean setDividerPosition(float position) {
        if (size() != 2 || !Float.isFinite(position)) return false;
        position = Math.max(OpenCanvasPair.MIN_PEEK, Math.min(1f - OpenCanvasPair.MIN_PEEK, position));
        boolean exitedTrio = false;
        if (panoramicTrio) {
            String focusedId = focusedCardId();
            panoramicTrio = false;
            packOccupiedSlots(focusedId);
            expanded[0] = false;
            expanded[1] = false;
            expanded[2] = false;
            exitedTrio = true;
        }
        OpenCanvasPair next = pair.at(position);
        int large = position > OpenCanvasPair.MAX_SPLIT ? 0 : position < OpenCanvasPair.MIN_SPLIT ? 1 : -1;
        boolean changed = exitedTrio || overview || !next.equals(pair);
        if (large < 0) {
            changed |= expanded[0] || expanded[1];
            expanded[0] = expanded[1] = false;
        } else {
            changed |= !expanded[large] || focusedSlot != large;
            expanded[large] = true;
            focusedSlot = large;
        }
        if (changed) {
            pair = next;
            overview = false;
            expansion = null;
        }
        clampState();
        return changed;
    }

    String layoutSummary() {
        int count = size();
        if (panoramicTrio) {
            if (count == 0) return "全景空画布";
            if (count == 1) return "全景三格（1/3）";
            if (count == 2) return "全景三格（2/3）";
            return "三大窗全景";
        }
        if (count <= 1) return "单窗全景";
        int expCount = expandedCount();
        if (count == 2) {
            if (expCount == 2) return "双大窗虚拟屏";
            if (expCount == 1) return "单窗展开";
            if (pair.split() == .5f) return "5:5 等分";
            if (pair.split() == .3f) return "3:7 分屏";
            if (pair.split() == .7f) return "7:3 分屏";
            return "自由比例分屏";
        }
        if (expCount == 0) return "三窗等分";
        if (expCount == 1) return "品字 2+1";
        if (expCount == 2) return "左二右一";
        return "三大窗全景";
    }

    boolean acceptsInput(String cardId) {
        return !isOverview() && cardId != null && cardId.equals(focusedCardId());
    }

    // A Dock drop with room adds a hidden card, even when released over another tile.
    String dropTarget(String sourceId, String hitId) {
        return size() < MAX_VISIBLE && indexOf(sourceId) < 0 ? null : hitId;
    }

    boolean acceptsDrop(String sourceId, String targetId) {
        return CardPlacement.acceptsDrop(visibleCardIds(), MAX_VISIBLE, sourceId, targetId);
    }

    boolean needsReplacementTarget(String cardId) {
        return CardPlacement.needsTarget(visibleCardIds(), MAX_VISIBLE, cardId);
    }

    boolean focusSlot(int slot) {
        if (slot < 0 || slot >= displaySlotCount()) return false;
        if (size() > 0 && slots[slot] == null) return false;
        boolean changed = focusedSlot != slot;
        focusedSlot = slot;
        return changed;
    }

    boolean focusCard(String cardId) {
        int slot = indexOf(cardId);
        return slot >= 0 && focusSlot(slot);
    }

    boolean selectFromOverview(int slot) {
        if (slot < 0 || slot >= displaySlotCount() || slots[slot] == null) return false;
        boolean wasOverview = overview;
        overview = false;
        boolean focusChanged = focusSlot(slot);
        return wasOverview || focusChanged;
    }

    /** Returns the adjacent occupied slot in {@code direction} (+1 or -1), or -1 if none. */
    int stepOccupiedSlot(int direction) {
        if (size() < 2 || direction == 0) return -1;
        int limit = displaySlotCount();
        int step = direction > 0 ? 1 : -1;
        for (int i = focusedSlot + step; i >= 0 && i < limit; i += step) {
            if (slots[i] != null) return i;
        }
        return -1;
    }

    boolean cycleFocus(boolean reverse) {
        if (size() < 2) return false;
        int limit = displaySlotCount();
        int step = reverse ? limit - 1 : 1;
        for (int offset = 1; offset < limit; offset++) {
            int candidate = (focusedSlot + offset * step) % limit;
            if (slots[candidate] != null) {
                overview = false;
                return focusSlot(candidate);
            }
        }
        return false;
    }

    /** Places {@code cardId} directly into visual slot {@code targetSlot} (empty or occupied). */
    boolean placeInSlot(String cardId, int targetSlot) {
        if (cardId == null || !available.contains(cardId)
                || targetSlot < 0 || targetSlot >= displaySlotCount()) {
            return false;
        }
        int existing = indexOf(cardId);
        if (existing == targetSlot) {
            overview = false;
            focusedSlot = targetSlot;
            return false;
        }
        if (existing >= 0) {
            boolean swapped = swapSlots(existing, targetSlot);
            overview = false;
            focusedSlot = targetSlot;
            return swapped;
        }
        boolean wasPair = !panoramicTrio && size() == 2;
        boolean filling = slots[targetSlot] == null;
        slots[targetSlot] = cardId;
        if (panoramicTrio || (wasPair && size() == MAX_VISIBLE)) {
            panoramicTrio = true;
            Arrays.fill(expanded, true);
        }
        overview = false;
        expansion = null;
        focusedSlot = targetSlot;
        if (filling) applyLayoutPreference();
        clampState();
        invalidateVisibleSnapshot();
        return true;
    }

    boolean reveal(String cardId, String preferredId) {
        if (cardId == null || !available.contains(cardId)) return false;
        int existing = indexOf(cardId);
        if (existing >= 0) {
            overview = false;
            focusedSlot = existing;
            return false;
        }
        int empty = firstEmptySlot();
        if (empty >= 0) {
            boolean wasPair = !panoramicTrio && size() == 2;
            slots[empty] = cardId;
            if (panoramicTrio || (wasPair && size() == MAX_VISIBLE)) {
                panoramicTrio = true;
                Arrays.fill(expanded, true);
            } else {
                expanded[empty] = false;
            }
            overview = false;
            expansion = null;
            focusedSlot = empty;
            pair = OpenCanvasPair.DEFAULT.withAxis(pair.axis());
            applyLayoutPreference();
            clampState();
            invalidateVisibleSnapshot();
            return true;
        }
        int target = indexOf(preferredId);
        if (target < 0) target = focusedSlot;
        if (target < 0 || target >= displaySlotCount() || !replaceSlot(cardId, slots[target])) return false;
        // A normal reveal can evict a card. Only an explicit in-place replacement keeps a phone grid.
        expansion = null;
        return true;
    }

    boolean replaceSlot(String cardId, String targetCardId) {
        if (cardId == null || targetCardId == null || !available.contains(cardId)) return false;
        int targetSlot = indexOf(targetCardId);
        if (targetSlot < 0) return false;
        int sourceSlot = indexOf(cardId);
        if (sourceSlot == targetSlot) {
            overview = false;
            focusedSlot = targetSlot;
            return false;
        }
        if (sourceSlot >= 0) {
            boolean swapped = swapSlots(sourceSlot, targetSlot);
            overview = false;
            focusedSlot = targetSlot;
            return swapped;
        }
        slots[targetSlot] = cardId;
        overview = false;
        Expansion origin = expansion;
        if (origin != null && origin.phoneGrid != null) {
            // Grid geometry belongs to the slot. Never refocus a member of the displaced card.
            boolean replaceFocus = targetCardId.equals(origin.focus);
            expansion = new Expansion(targetCardId.equals(origin.target) ? cardId : origin.target,
                    replaceFocus ? cardId : origin.focus, replaceFocus ? null : origin.member, origin.phoneGrid);
        } else {
            expansion = null;
        }
        focusedSlot = targetSlot;
        clampState();
        invalidateVisibleSnapshot();
        return true;
    }

    boolean swapSlots(int firstSlot, int secondSlot) {
        int limit = displaySlotCount();
        if (firstSlot < 0 || secondSlot < 0 || firstSlot >= limit
                || secondSlot >= limit || firstSlot == secondSlot) {
            return false;
        }
        if (slots[firstSlot] == null && slots[secondSlot] == null) return false;
        expansion = null;
        String tmpCard = slots[firstSlot];
        slots[firstSlot] = slots[secondSlot];
        slots[secondSlot] = tmpCard;

        // In 2-app non-trio mode, preserve each app's own expanded size as it moves left <-> right (OPPO 14c).
        // In 3-app 2D topologies (panoramicTrio or 1/2-expanded), expanded[] stays anchored to the slot so
        // dragging a window onto a different slot genuinely moves it into that slot's geometry!
        if (isPairMode()) {
            pair = pair.swapped();
            boolean tmp = expanded[firstSlot];
            expanded[firstSlot] = expanded[secondSlot];
            expanded[secondSlot] = tmp;
        }
        if (focusedSlot == firstSlot) focusedSlot = secondSlot;
        else if (focusedSlot == secondSlot) focusedSlot = firstSlot;
        clampState();
        invalidateVisibleSnapshot();
        return true;
    }

    boolean swapWithNeighbor(int slot) {
        int limit = displaySlotCount();
        if (size() < 2 || slot < 0 || slot >= limit || slots[slot] == null) return false;
        // Prefer swapping with another occupied slot so "与邻窗交换位置" always trades with a live app.
        for (int offset = 1; offset < limit; offset++) {
            int next = (slot + offset) % limit;
            if (slots[next] != null) return swapSlots(slot, next);
        }
        return false;
    }

    private void packOccupiedSlots(String preferredFocusId) {
        String[] packed = new String[MAX_VISIBLE];
        boolean[] packedExp = new boolean[MAX_VISIBLE];
        int write = 0;
        for (int i = 0; i < MAX_VISIBLE; i++) {
            if (slots[i] != null) {
                packed[write] = slots[i];
                packedExp[write] = expanded[i];
                write++;
            }
        }
        System.arraycopy(packed, 0, slots, 0, MAX_VISIBLE);
        System.arraycopy(packedExp, 0, expanded, 0, MAX_VISIBLE);
        if (preferredFocusId != null) {
            int idx = indexOf(preferredFocusId);
            if (idx >= 0) focusedSlot = idx;
        }
        invalidateVisibleSnapshot();
    }

    private List<String> collectOccupied() {
        List<String> list = new ArrayList<>(MAX_VISIBLE);
        for (int i = 0; i < MAX_VISIBLE; i++) {
            if (slots[i] != null) list.add(slots[i]);
        }
        return list;
    }

    private void invalidateVisibleSnapshot() {
        visibleSnapshot = null;
    }

    private void clampState() {
        int limit = displaySlotCount();
        if (limit == 0) {
            focusedSlot = 0;
            overview = false;
            return;
        }
        if (focusedSlot < 0) focusedSlot = 0;
        if (focusedSlot >= limit) focusedSlot = limit - 1;
        if (size() > 0 && slots[focusedSlot] == null) {
            for (int i = 0; i < limit; i++) {
                if (slots[i] != null) {
                    focusedSlot = i;
                    break;
                }
            }
        } else if (size() == 0) {
            focusedSlot = 0;
        }
        if (!canOverview()) overview = false;
    }
}
