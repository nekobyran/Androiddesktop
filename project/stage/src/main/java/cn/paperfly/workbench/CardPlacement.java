package cn.paperfly.workbench;

import java.util.Collections;
import java.util.List;

/**
 * A single selection expressed in stable card ids. Resolve the intent before opening a
 * window, then recheck membership on the UI thread when the open finishes. A swap must
 * never turn into a replacement just because the source disappeared in the meantime.
 */
record CardPlacement(Action action, String source, String target) {
    enum Action { FOCUS, APPEND, INSERT_BEFORE, REPLACE, SWAP }

    static boolean needsTarget(List<String> visible, int capacity, String source) {
        return visible.size() >= capacity && (source == null || !visible.contains(source));
    }

    static boolean acceptsDrop(List<String> visible, int capacity, String source, String target) {
        if (target != null) return visible.contains(target) && !target.equals(source);
        return visible.size() < capacity && (source == null || !visible.contains(source));
    }

    /** A regular selection may append. An explicit destination always names the affected card. */
    static CardPlacement select(List<String> visible, int capacity, String source,
                                String target, boolean explicit) {
        if (source == null) return null;
        if (explicit && (target == null || !visible.contains(target))) return null;
        if (visible.contains(source)) {
            if (!explicit || source.equals(target)) return new CardPlacement(Action.FOCUS, source, null);
            return new CardPlacement(Action.SWAP, source, target);
        }
        if (!explicit && visible.size() < capacity) return new CardPlacement(Action.APPEND, source, null);
        if (target == null || !visible.contains(target)) return null;
        return new CardPlacement(Action.REPLACE, source, target);
    }

    static CardPlacement insert(List<String> visible, int capacity, String source, int slot) {
        if (source == null || slot < 0 || slot > visible.size() || !acceptsDrop(visible, capacity, source, null)) return null;
        if (slot == visible.size()) return new CardPlacement(Action.APPEND, source, null);
        return new CardPlacement(Action.INSERT_BEFORE, source, visible.get(slot));
    }

    /** Returns true for an accepted focus-only selection as well as a membership change. */
    boolean apply(List<String> available, List<String> visible, int capacity) {
        if (source == null || !available.contains(source)) return false;
        int from = visible.indexOf(source);
        int to = target == null ? -1 : visible.indexOf(target);
        switch (action) {
            case FOCUS:
                return from >= 0;
            case APPEND:
            case INSERT_BEFORE:
                if (from >= 0 || visible.size() >= capacity) return false;
                if (action == Action.INSERT_BEFORE && to < 0) return false;
                visible.add(action == Action.APPEND ? visible.size() : to, source);
                return true;
            case REPLACE:
                if (from >= 0 || to < 0) return false;
                visible.set(to, source);
                return true;
            case SWAP:
                if (from < 0 || to < 0 || from == to) return false;
                Collections.swap(visible, from, to);
                return true;
            default:
                throw new AssertionError(action);
        }
    }
}
