package io.github.androiddesktop;

import android.os.ParcelFileDescriptor;
import android.view.Surface;

interface IShizukuCoreService {
    /**
     * Enqueues core startup. PENDING means the request is owned by the UserService startup
     * lifecycle; callers observe readiness with an authenticated CORE ping.
     */
    String requestCoreStart(String token) = 1;
    int getUid() = 2;
    String getCoreState() = 3;
    String execShell(String command, int timeoutMs) = 4;
    String controlFreeformTask(String packageName, int left, int top, int right, int bottom) = 5;
    /**
     * Blocks up to timeoutMs and returns the state once the core is READY or the start failed.
     * A timeout returns the current state; it does not cancel the UserService start lifecycle.
     */
    String awaitCoreState(int timeoutMs) = 6;
    /** Connect in the authorized shell domain and transfer the connected socket through Binder. */
    ParcelFileDescriptor openCoreSocket(String name, int readTimeoutMs) = 7;
    String createSurfaceDisplay(String token, int width, int height, int density, int fps) = 8;
    boolean bindDisplaySurface(String token, int displayId, in Surface surface) = 9;
    String touchSurface(String token, int displayId, int action, int x, int y,
            long downTime, long eventTime, boolean keepFocus) = 10;
    void destroy() = 16777114;
}
