package cn.paperfly.workbench;

import cn.paperfly.workbench.model.MenuPreferences.ScreenOnMode;

/** Mirror visible application requests without inferring playback from audio or frame rate. */
final class ScreenOnPolicy {
    static final int FLAG_KEEP_SCREEN_ON = 0x00000080;
    static final float ONE_STEP_VISIBLE_PROGRESS = 0.02f;
    static final int[] NONE = new int[0];

    private ScreenOnPolicy() {}

    static boolean requestsScreenOn(int flags, int type, int inputConfig, int notVisible,
                                    float alpha, int width, int height) {
        return (flags & FLAG_KEEP_SCREEN_ON) != 0 && (inputConfig & notVisible) == 0
                && alpha > 0 && width > 0 && height > 0
                && ((type >= SecureWindowPolicy.TYPE_FIRST_APPLICATION_WINDOW
                        && type <= SecureWindowPolicy.TYPE_LAST_APPLICATION_WINDOW)
                    || (type >= SecureWindowPolicy.TYPE_FIRST_SUB_WINDOW
                        && type <= SecureWindowPolicy.TYPE_LAST_SUB_WINDOW));
    }

    static boolean requested(int[] displays, int display) {
        if (display <= 0) return false;
        for (int id : displays) if (id == display) return true;
        return false;
    }

    static boolean shouldKeepOn(boolean foreground, ScreenOnMode mode, boolean visibleRequest) {
        return foreground && (mode == ScreenOnMode.ALWAYS || visibleRequest);
    }

    static boolean isOneStepSideVisible(int slotIndex, int maxSideSlots, float openProgress) {
        return slotIndex >= 1 && slotIndex <= maxSideSlots && openProgress > ONE_STEP_VISIBLE_PROGRESS;
    }

    static boolean isSideWindowVisibleForScreenOn(boolean oneStep, boolean keptActive, boolean railHidden,
                                                  boolean iconRail, boolean clippedEmpty,
                                                  int slotIndex, int maxSideSlots, float openProgress) {
        if (!keptActive || railHidden) return false;
        if (oneStep) return isOneStepSideVisible(slotIndex, maxSideSlots, openProgress);
        return !iconRail && !clippedEmpty;
    }
}
