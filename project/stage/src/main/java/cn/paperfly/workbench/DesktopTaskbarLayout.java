package cn.paperfly.workbench;

/** Space for the optional PC status, in measured pixels on the current output. */
final class DesktopTaskbarLayout {
    static final int COMPACT_BUTTON_DP = 31;
    static final int COMPACT_TASK_DP = 34;

    /** Fit up to three complete targets before scrolling, without shrinking below compact size. */
    static int taskSlot(int available, int tasks, int regular, int compact) {
        int target = Math.min(3, tasks);
        if (target < 1 || target * regular <= available) return regular;
        int slots = Math.min(target, available / Math.max(1, compact));
        return slots > 0 ? Math.min(regular, available / slots) : compact;
    }

    static int taskViewport(int available, int tasks, int slot) {
        if (tasks <= 0 || available <= 0 || slot <= 0) return 0;
        if (available < slot) return available;
        return Math.min(tasks, available / slot) * slot;
    }

    // Leave one task reachable; additional running and pinned icons scroll.
    static int trayBudget(int width, int margins, int controls, int firstTask) {
        return Math.max(0, width - margins - controls - firstTask);
    }

    // The bell sits beside the clock on wide screens and below it on narrow ones.
    static int clockLines(boolean wide, int height, int time, int date, int bell) {
        if (!wide) return time + bell <= height ? 1 : 0;
        if (time > height) return 0;
        return time + date <= height ? 2 : 1;
    }

    enum Status { HIDDEN, TITLE, COUNT, FULL }

    private DesktopTaskbarLayout() {}

    static Status status(int available, int height, int titleWidth, int titleHeight,
                         int subtitleHeight, int countWidth, int fullWidth) {
        if (titleWidth > available || titleHeight > height) return Status.HIDDEN;
        if (titleHeight + subtitleHeight > height || countWidth > available) return Status.TITLE;
        return fullWidth <= available ? Status.FULL : Status.COUNT;
    }

    // Keep the task buttons reachable before granting space to power and temperature.
    static int leftBudget(int width, int tray, int margins, int buttons, int taskSlot, int tasks) {
        int remaining = width - tray - margins - buttons - Math.min(3, tasks) * taskSlot;
        return Math.max(0, Math.min(width / 4, remaining));
    }

    enum ExtendedTrayFit { HIDDEN, CHEVRON_ONLY, FULL }

    /** Decide how much of the right-side extended tray fits after reserving system controls. */
    static ExtendedTrayFit extendedTrayFit(int extraBudget, boolean anyEnabled,
                                           int chevronWidth, int barWidth, int dividerWidth) {
        if (!anyEnabled || extraBudget <= 0) return ExtendedTrayFit.HIDDEN;
        int fullNeeded = chevronWidth + barWidth + dividerWidth;
        if (barWidth > 0 && fullNeeded <= extraBudget) return ExtendedTrayFit.FULL;
        int chevronNeeded = chevronWidth + dividerWidth;
        return chevronNeeded <= extraBudget ? ExtendedTrayFit.CHEVRON_ONLY : ExtendedTrayFit.HIDDEN;
    }
}
