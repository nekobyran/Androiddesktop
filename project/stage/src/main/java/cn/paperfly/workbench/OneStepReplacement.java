package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceCard;

/** One launch attempt. CardSession exchanges a new primary with the previous one. */
final class OneStepReplacement {
    final int previous;
    final int incoming;
    private final WorkspaceCard original;

    OneStepReplacement(int previous, WorkspaceCard original, int incoming) {
        this.previous = previous;
        this.original = original;
        this.incoming = incoming;
    }

    boolean involves(int window) {
        return previous == window || incoming == window;
    }

    boolean canRelease(CardSession slots, int sideCapacity) {
        // Never dissolve a split group or remove a card edited during launch.
        return original != null && original.apps.size() == 1 && slots.card(previous) == original
                && slots.primary() == incoming && slots.slotOf(previous) > sideCapacity
                && slots.card(incoming).apps.size() == 1;
    }
}
