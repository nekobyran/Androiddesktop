package cn.paperfly.workbench;

// The existing app-owned session token also receives changes for its own live displays.
oneway interface IStageSession {
    void onScreenOnRequests(in int[] displayIds) = 0;
    // NAS 1.4.11-1.4.13 used offset 1. Skip it when assigning future callback IDs.
    void onPlayerBrightness(int displayId, float brightness) = 2;
    // A directly reclaimed task bypasses the launcher. Select this session's exact window.
    void onGestureReturn(int displayId) = 3;
    // An owned side/inactive window was externally activated (e.g. system notification tap).
    void onExternalWindowActivated(int displayId, String windowId, boolean resumed, long frameAfterNanos) = 4;
}
