package cn.paperfly.workbench.model;

/** Stable action identifiers bindable to customizable Stage menu hero slots and the phone side-rail action button. */
public enum MenuSlotAction {
    OPEN_ON_PHYSICAL,
    RAIL_ACTIVITY,
    WORKSPACE_FULLSCREEN,
    PIN_PARALLEL_MENUS,
    DOCK_VISIBLE,
    POWER_OVERLAY,
    KEEP_SCREEN_ON,
    SPLIT_OR_LAYOUT,
    NEW_WINDOW,
    APP_COMBINATIONS,
    APPEARANCE,
    DOCK_SETTINGS,
    SHORTCUTS,
    BACK_APP,
    WORKSPACE_MODE,
    EMPTY;

    public boolean isValidForStageHero() {
        switch (this) {
            case OPEN_ON_PHYSICAL:
            case RAIL_ACTIVITY:
            case WORKSPACE_FULLSCREEN:
            case DOCK_VISIBLE:
            case POWER_OVERLAY:
            case KEEP_SCREEN_ON:
            case SPLIT_OR_LAYOUT:
            case NEW_WINDOW:
            case APP_COMBINATIONS:
            case APPEARANCE:
            case DOCK_SETTINGS:
            case SHORTCUTS:
            case EMPTY:
                return true;
            default:
                return false;
        }
    }

    public boolean isValidForParallelHero() {
        switch (this) {
            case WORKSPACE_FULLSCREEN:
            case PIN_PARALLEL_MENUS:
            case OPEN_ON_PHYSICAL:
            case DOCK_VISIBLE:
            case POWER_OVERLAY:
            case KEEP_SCREEN_ON:
            case APP_COMBINATIONS:
            case APPEARANCE:
            case DOCK_SETTINGS:
            case SHORTCUTS:
            case EMPTY:
                return true;
            default:
                return false;
        }
    }

    public boolean isValidForPhoneSide() {
        switch (this) {
            case OPEN_ON_PHYSICAL:
            case WORKSPACE_FULLSCREEN:
            case BACK_APP:
            case RAIL_ACTIVITY:
            case DOCK_VISIBLE:
            case POWER_OVERLAY:
            case KEEP_SCREEN_ON:
            case SPLIT_OR_LAYOUT:
            case NEW_WINDOW:
            case WORKSPACE_MODE:
            case APP_COMBINATIONS:
            case APPEARANCE:
            case DOCK_SETTINGS:
            case SHORTCUTS:
            case EMPTY:
                return true;
            default:
                return false;
        }
    }
}
