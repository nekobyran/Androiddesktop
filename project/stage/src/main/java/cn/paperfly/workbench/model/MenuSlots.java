package cn.paperfly.workbench.model;

import java.util.Objects;

/** Immutable customization for Stage/Parallel hero cards and the phone portrait side-rail secondary button. */
public final class MenuSlots {
    public static final MenuSlots DEFAULT = new MenuSlots(
            MenuSlotAction.OPEN_ON_PHYSICAL,
            MenuSlotAction.RAIL_ACTIVITY,
            MenuSlotAction.WORKSPACE_FULLSCREEN,
            MenuSlotAction.PIN_PARALLEL_MENUS,
            MenuSlotAction.OPEN_ON_PHYSICAL);

    public final MenuSlotAction stageHeroLeft;
    public final MenuSlotAction stageHeroRight;
    public final MenuSlotAction parallelHeroLeft;
    public final MenuSlotAction parallelHeroRight;
    public final MenuSlotAction phoneSideAction;

    public MenuSlots(MenuSlotAction stageHeroLeft, MenuSlotAction stageHeroRight,
                     MenuSlotAction parallelHeroLeft, MenuSlotAction parallelHeroRight,
                     MenuSlotAction phoneSideAction) {
        this.stageHeroLeft = Objects.requireNonNull(stageHeroLeft, "stageHeroLeft");
        this.stageHeroRight = Objects.requireNonNull(stageHeroRight, "stageHeroRight");
        this.parallelHeroLeft = Objects.requireNonNull(parallelHeroLeft, "parallelHeroLeft");
        this.parallelHeroRight = Objects.requireNonNull(parallelHeroRight, "parallelHeroRight");
        this.phoneSideAction = Objects.requireNonNull(phoneSideAction, "phoneSideAction");
        if (!stageHeroLeft.isValidForStageHero() || !stageHeroRight.isValidForStageHero()) {
            throw new IllegalArgumentException("Invalid stage hero action");
        }
        if (stageHeroLeft != MenuSlotAction.EMPTY && stageHeroLeft == stageHeroRight) {
            throw new IllegalArgumentException("Duplicate stage hero action");
        }
        if (!parallelHeroLeft.isValidForParallelHero() || !parallelHeroRight.isValidForParallelHero()) {
            throw new IllegalArgumentException("Invalid parallel hero action");
        }
        if (parallelHeroLeft != MenuSlotAction.EMPTY && parallelHeroLeft == parallelHeroRight) {
            throw new IllegalArgumentException("Duplicate parallel hero action");
        }
        if (!phoneSideAction.isValidForPhoneSide()) {
            throw new IllegalArgumentException("Invalid phone side action");
        }
    }

    public MenuSlotAction stageHero(int index) {
        if (index == 0) return stageHeroLeft;
        if (index == 1) return stageHeroRight;
        throw new IllegalArgumentException("Invalid hero slot index: " + index);
    }

    public MenuSlotAction parallelHero(int index) {
        if (index == 0) return parallelHeroLeft;
        if (index == 1) return parallelHeroRight;
        throw new IllegalArgumentException("Invalid hero slot index: " + index);
    }

    /** Assigns a stage hero slot, swapping automatically if the action already occupies the sibling slot. */
    public MenuSlots withStageHero(int index, MenuSlotAction action) {
        Objects.requireNonNull(action, "action");
        if (!action.isValidForStageHero()) throw new IllegalArgumentException("Invalid stage hero action: " + action);
        MenuSlotAction left = stageHeroLeft;
        MenuSlotAction right = stageHeroRight;
        if (index == 0) {
            if (left == action) return this;
            if (action != MenuSlotAction.EMPTY && right == action) right = left;
            left = action;
        } else if (index == 1) {
            if (right == action) return this;
            if (action != MenuSlotAction.EMPTY && left == action) left = right;
            right = action;
        } else {
            throw new IllegalArgumentException("Invalid hero slot index: " + index);
        }
        return new MenuSlots(left, right, parallelHeroLeft, parallelHeroRight, phoneSideAction);
    }

    /** Assigns a parallel hero slot, swapping automatically if the action already occupies the sibling slot. */
    public MenuSlots withParallelHero(int index, MenuSlotAction action) {
        Objects.requireNonNull(action, "action");
        if (!action.isValidForParallelHero()) throw new IllegalArgumentException("Invalid parallel hero action: " + action);
        MenuSlotAction left = parallelHeroLeft;
        MenuSlotAction right = parallelHeroRight;
        if (index == 0) {
            if (left == action) return this;
            if (action != MenuSlotAction.EMPTY && right == action) right = left;
            left = action;
        } else if (index == 1) {
            if (right == action) return this;
            if (action != MenuSlotAction.EMPTY && left == action) left = right;
            right = action;
        } else {
            throw new IllegalArgumentException("Invalid hero slot index: " + index);
        }
        return new MenuSlots(stageHeroLeft, stageHeroRight, left, right, phoneSideAction);
    }

    public MenuSlots withPhoneSideAction(MenuSlotAction action) {
        Objects.requireNonNull(action, "action");
        if (!action.isValidForPhoneSide()) throw new IllegalArgumentException("Invalid phone side action: " + action);
        if (phoneSideAction == action) return this;
        return new MenuSlots(stageHeroLeft, stageHeroRight, parallelHeroLeft, parallelHeroRight, action);
    }

    public MenuSlots resetStageHeroes() {
        return new MenuSlots(DEFAULT.stageHeroLeft, DEFAULT.stageHeroRight,
                parallelHeroLeft, parallelHeroRight, phoneSideAction);
    }

    public MenuSlots resetParallelHeroes() {
        return new MenuSlots(stageHeroLeft, stageHeroRight,
                DEFAULT.parallelHeroLeft, DEFAULT.parallelHeroRight, phoneSideAction);
    }

    public MenuSlots resetPhoneSideAction() {
        return withPhoneSideAction(DEFAULT.phoneSideAction);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof MenuSlots)) return false;
        MenuSlots that = (MenuSlots) other;
        return stageHeroLeft == that.stageHeroLeft
                && stageHeroRight == that.stageHeroRight
                && parallelHeroLeft == that.parallelHeroLeft
                && parallelHeroRight == that.parallelHeroRight
                && phoneSideAction == that.phoneSideAction;
    }

    @Override
    public int hashCode() {
        int result = stageHeroLeft.hashCode();
        result = 31 * result + stageHeroRight.hashCode();
        result = 31 * result + parallelHeroLeft.hashCode();
        result = 31 * result + parallelHeroRight.hashCode();
        return 31 * result + phoneSideAction.hashCode();
    }
}
