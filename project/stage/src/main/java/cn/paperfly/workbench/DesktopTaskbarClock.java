package cn.paperfly.workbench;

/** Wall-clock alignment for the visible PC tray. Hidden windows need no timer. */
final class DesktopTaskbarClock {
    private DesktopTaskbarClock() {}

    static long nextDelayMs(boolean active, boolean attached, boolean visible, long nowMs) {
        if (!active || !attached || !visible) return -1;
        return 60_000L - Math.floorMod(nowMs, 60_000L);
    }
}
