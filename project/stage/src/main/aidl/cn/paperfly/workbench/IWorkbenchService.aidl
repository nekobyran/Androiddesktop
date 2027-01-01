package cn.paperfly.workbench;

import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.MotionEvent;
import android.view.KeyEvent;

interface IWorkbenchService {
    String diagnostics() = 1;
    String launch(in String[] components, in int[] bounds) = 2;
    Bundle switchStage(in String[] components, int index, in int[] bounds, int hostTask, IBinder session, boolean stableSwitching) = 3;
    String endStage(int hostTask, boolean returnToHost) = 4;
    Bundle openLiveWindow(String component, in Surface surface, int width, int height, int density, int hostTask, IBinder session) = 5;
    oneway void liveTouch(int displayId, in MotionEvent event, IBinder session) = 6;
    oneway void liveKey(int displayId, int keyCode, IBinder session) = 7;
    String closeLiveStage(IBinder session) = 8;
    String closeLiveWindow(int displayId, IBinder session) = 9;
    oneway void focusLiveWindow(int displayId, IBinder session) = 10;
    Bundle liveMemory(IBinder session) = 11;
    Bundle resizeLiveStage(int width, int height, int density, IBinder session) = 12;
    Bundle rebindLiveSurface(String component, in Surface surface, IBinder session) = 13;
    Bundle resizeLiveWindow(int displayId, int width, int height, int density, IBinder session) = 14;
    Bundle backLiveWindow(int displayId, IBinder session) = 15;
    Bundle recentApplications() = 16;
    oneway void liveKeyEvent(int displayId, in KeyEvent event, IBinder session) = 17;
    Bundle openLiveInstance(String windowId, String component, in Surface surface, int width, int height, int density, int hostTask, IBinder session) = 18;
    Bundle rebindInstanceSurface(String windowId, in Surface surface, IBinder session) = 19;
    Bundle setLiveWindowsActive(in int[] displayIds, boolean active, IBinder session) = 20;
    Bundle openLiveInstanceWithBuffer(String windowId, String component, in Surface surface, int width, int height, int density, int hostTask, int bufferEdge, IBinder session) = 24;
    Bundle liveActivityLayout(int displayId, IBinder session) = 23;
    Bundle resizeLiveWindowForFullscreen(int displayId, int width, int height, int density, IBinder session) = 21;
    Bundle setLiveStagePresented(boolean presented, IBinder session) = 25;
    int setLiveImeOnPhone(boolean enabled, IBinder session) = 51;
    boolean recoverLiveWindowFrame(int displayId, IBinder session) = 26;
    Bundle reconcileLiveStage(boolean snapshotOnly, IBinder session) = 27;
    Bundle cloneApplications() = 28;
    Bundle openLiveInstanceForUser(String windowId, String component, int userId, in Surface surface, int width, int height, int density, int hostTask, int bufferEdge, IBinder session) = 29;
    Bundle openLiveInstanceConfigured(String windowId, String component, int userId, in Surface surface, int width, int height, int density, int hostTask, int bufferEdge, boolean ignoreSizeRestrictions, IBinder session) = 30;
    Bundle reconfigureLiveWindow(int displayId, int width, int height, int density, boolean fullscreen, boolean ignoreSizeRestrictions, IBinder session) = 31;
    Bundle liveInputStatus(IBinder session) = 32;
    Bundle runningBackgroundApps() = 33;
    Bundle openLiveWindowOnPhysicalDisplay(int displayId, IBinder session) = 34;
    Bundle liveStageWindows(IBinder session) = 35;
    SurfaceControl mirrorLiveDisplay(int displayId, float cornerRadiusPx, IBinder session) = 36;
    Bundle dispatchLiveShare(int displayId, String packageName, int userId, String action, String mimeType, String text, in String[] uris, IBinder session) = 37;
    Bundle dispatchLiveShareTarget(int displayId, String packageName, String activityClass, int userId, String action, String mimeType, String text, in String[] uris, IBinder session) = 38;
    Bundle recoverPausedLiveWindow(int displayId, String windowId, IBinder session) = 39;
    oneway void liveLinkedTouch(int displayId, int peerDisplayId, int touchSlop, in MotionEvent event, IBinder session) = 40;
    int[] liveSliceBounds(int displayId, String windowId, IBinder session) = 41;
    boolean returnLiveWindow(int displayId, String windowId, IBinder session) = 42;
    Bundle releaseEmptyLiveWindow(int displayId, IBinder session) = 43;
    boolean configureDesktopGestures(boolean three, boolean edge, IBinder owner) = 44;
    boolean setDesktopEntryGestures(boolean three, boolean corner, boolean pinch, IBinder owner) = 45;
    boolean setGlobalCornerGesture(boolean three, boolean pinch, IBinder owner) = 46;
    boolean setGlobalPinchGesture(boolean three, boolean corner, boolean globalCorner, IBinder owner) = 47;
    String takeGestureEntry(String ticket, IBinder owner) = 48;
    Bundle inspectLiveContent(int displayId, String windowId, int x, int y, IBinder session) = 49;
    // -1 inspects, 0 releases, a positive ID requests a temporary pause for an external touchpad.
    int trackpadGestures(int displayId, IBinder session) = 50;
    Bundle openLiveInstanceForOutput(String windowId, String component, int userId, in Surface surface, int width, int height, int density, int hostTask, int bufferEdge, boolean ignoreSizeRestrictions, float outputHz, IBinder session) = 52;
    // Timings must exactly match this wired display's live table. Zero releases our temporary vote.
    boolean temporaryExternalMode(int displayId, int modeId, int width, int height, float hz, IBinder session) = 53;
    // An extended stage can also use the application window's own keyboard.
    int setLiveImeRoute(boolean extended, boolean onPhone, IBinder session) = 54;
    // Verify the former keyboard location once after an explicit switch back to the phone.
    boolean staleWindowIme(int displayId, IBinder session) = 55;
    boolean expandSystemPanel(boolean quickSettings, IBinder session) = 56;
    boolean refreshLiveSurface(int displayId, String windowId, in Surface surface, IBinder session) = 57;
    boolean canGrabLiveContent(int displayId, String windowId, IBinder session) = 58;
    oneway void livePairedTouch(int displayId, int peerDisplayId, int touchSlop, boolean scroll, boolean tapCandidate, in MotionEvent event, IBinder session) = 59;
    // Only the original task pinned inside this session's own VirtualDisplay.
    boolean restoreLivePictureInPicture(int displayId, String windowId, IBinder session) = 60;
    // Transaction 61 was an intermediate single-field prototype; 62 carries tap timestamps.
    Bundle liveActivityLayoutForPhoneIme(int displayId, long tapElapsedMs, long tapWallMs, IBinder session) = 62;
    // Session-scoped physical output only. Device selection stays entirely inside the helper.
    void routeExternalMouse(int displayId, IBinder session) = 63;
    void destroy() = 16777114;
}
