package cn.paperfly.workbench;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DeviceProductInfo;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.view.Display;
import android.widget.Toast;

/** Only the host task moves. Observe detach while on an external monitor, never during ordinary use. */
final class StageExternalDisplay implements DisplayManager.DisplayListener {
    private final Activity host;
    private final DisplayManager manager;
    private final Intent intent;
    private int watching = Display.INVALID_DISPLAY;
    private int requested = Display.INVALID_DISPLAY;
    private boolean active;
    private final Runnable verifyMove = this::verifyMove;

    StageExternalDisplay(Activity host) {
        this.host = host;
        manager = host.getSystemService(DisplayManager.class);
        intent = new Intent(host, StageActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    static boolean authorized(Context context, int id) {
        if (id <= Display.DEFAULT_DISPLAY || Build.VERSION.SDK_INT < 31) return false;
        try {
            DisplayManager dm = context.getSystemService(DisplayManager.class);
            return dm != null && wired(dm.getDisplay(id));
        } catch (SecurityException | IllegalArgumentException unavailable) {
            return false;
        }
    }

    private static boolean wired(Display display) {
        if (Build.VERSION.SDK_INT < 31 || display == null || !display.isValid()) return false;
        DeviceProductInfo info = display.getDeviceProductInfo();
        if (info == null) return false;
        int connection = info.getConnectionToSinkType();
        int flags = display.getFlags();
        return SpatialDisplayPolicy.allowed(display.getDisplayId(), display.getState() == Display.STATE_ON,
                (flags & Display.FLAG_PRESENTATION) != 0, (flags & Display.FLAG_PRIVATE) != 0,
                display.getName(),
                connection == DeviceProductInfo.CONNECTION_TO_SINK_DIRECT
                        || connection == DeviceProductInfo.CONNECTION_TO_SINK_TRANSITIVE);
    }

    boolean canMove(Display candidate) {
        if (Build.VERSION.SDK_INT < 31 || manager == null) return false;
        try {
            ActivityManager tasks = host.getSystemService(ActivityManager.class);
            return tasks != null && wired(candidate)
                    && tasks.isActivityStartAllowedOnDisplay(host, candidate.getDisplayId(), intent);
        } catch (SecurityException | IllegalArgumentException unavailable) {
            return false;
        }
    }

    void setActive(boolean active) {
        this.active = active;
        if (!active || Build.VERSION.SDK_INT < 31 || manager == null) return;
        Display display = host.getDisplay();
        if (display != null && display.getDisplayId() > 0) {
            if (authorized(host, display.getDisplayId())) watch(display.getDisplayId());
            else if (watching == display.getDisplayId() && !display.isValid()) move(Display.DEFAULT_DISPLAY);
        } else if (watching > 0 && requested == Display.INVALID_DISPLAY) close();
    }

    void move(int id) {
        if (host.isFinishing() || host.isDestroyed() || manager == null) return;
        try {
            if (id == Display.DEFAULT_DISPLAY || canMove(manager.getDisplay(id))) {
                host.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle());
                requested = id;
                if (id > 0) watch(id);
                host.getWindow().getDecorView().removeCallbacks(verifyMove);
                host.getWindow().getDecorView().postDelayed(verifyMove, 1500);
                return;
            }
        } catch (SecurityException | IllegalArgumentException | android.content.ActivityNotFoundException unavailable) {
            // OEM policy may still reject a move after preflight.
        }
        unavailable();
    }

    private void unavailable() {
        Toast.makeText(host, "无法移动工作台，请检查外屏连接与系统显示设置", Toast.LENGTH_SHORT).show();
    }

    private void verifyMove() {
        if (Build.VERSION.SDK_INT < 31 || host.isDestroyed() || host.isFinishing()) return;
        Display actual = host.getDisplay();
        if (actual == null || actual.getDisplayId() != requested) unavailable();
        requested = Display.INVALID_DISPLAY;
        if (actual == null || actual.getDisplayId() == Display.DEFAULT_DISPLAY) close();
        else if (authorized(host, actual.getDisplayId())) watch(actual.getDisplayId());
    }

    private void watch(int id) {
        if (watching == Display.INVALID_DISPLAY) manager.registerDisplayListener(this, null);
        watching = id;
    }

    void close() {
        host.getWindow().getDecorView().removeCallbacks(verifyMove);
        if (watching != Display.INVALID_DISPLAY) manager.unregisterDisplayListener(this);
        requested = Display.INVALID_DISPLAY;
        watching = Display.INVALID_DISPLAY;
    }

    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayChanged(int id) {}
    @Override public void onDisplayRemoved(int id) {
        if (id != watching || Build.VERSION.SDK_INT < 31) return;
        if (!active) return; // Do not bring a background workspace to the foreground.
        close();
        if (!host.isFinishing() && !host.isDestroyed()) {
            Display actual = host.getDisplay();
            if (actual == null || actual.getDisplayId() == id) move(Display.DEFAULT_DISPLAY);
        }
    }
}
