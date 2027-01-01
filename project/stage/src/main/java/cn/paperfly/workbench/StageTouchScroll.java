package cn.paperfly.workbench;

import android.graphics.Rect;
import android.os.Handler;
import android.os.SystemClock;
import android.view.ViewConfiguration;
import android.view.InputDevice;
import android.view.MotionEvent;
import cn.paperfly.workbench.data.TouchScrollPreferences;
import cn.paperfly.workbench.external.ExternalStagePresentation;

/** Only a companion scroll can acquire a stroke. The first wheel uses normal scene hit testing. */
final class StageTouchScroll implements TouchScrollGesture.Sink {
    interface Target {
        long scrollGeneration(Rect bounds);
        boolean sendScrollTouch(int display, MotionEvent event);
    }

    private final TouchScrollGesture stroke = new TouchScrollGesture(this);
    private final TouchScrollPreferences preferences;
    private final Handler main;
    private final Runnable releasePress = stroke::cancel;
    private final Rect bounds = new Rect();
    private final MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
    private final MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
    private boolean acquiring;
    private Target target;
    private long generation, downTime;

    StageTouchScroll(Handler main, TouchScrollPreferences preferences) {
        this.main = main;
        this.preferences = preferences;
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        coords[0].size = 1f;
    }

    void dispatch(ExternalStagePresentation presentation, float x, float y, float h, float v) {
        if (stroke.interrupted()) return; // Never retarget the remainder of a gesture.
        if (target != null) {
            if (target.scrollGeneration(null) != generation || !stroke.advance(v)) interrupt();
            return;
        }
        // A horizontal gesture, a host control or an app using wheel input stays on that path.
        acquiring = stroke.beginWheel(h, v);
        try {
            presentation.dispatchSyntheticScroll(x, y, h, v);
        } finally {
            acquiring = false;
        }
    }

    boolean acquire(Target app, String pkg, int dpi, MotionEvent event) {
        if (!acquiring || !preferences.enabled(pkg)) return false;
        generation = app.scrollGeneration(bounds);
        if (generation < 0 || !bounds.contains((int) event.getX(), (int) event.getY())
                || !stroke.start(event.getY(), bounds.top, bounds.bottom, dpi)) return false;
        acquiring = false;
        target = app;
        coords[0].x = event.getX();
        if (!stroke.advance(event.getAxisValue(MotionEvent.AXIS_VSCROLL))) interrupt();
        return true;
    }

    void interrupt(Target app) {
        if (app == target) interrupt();
    }

    void interrupt() {
        if (target == null) return;
        stroke.interrupt();
        target = null;
    }

    int end() {
        int display = stroke.end();
        target = null;
        acquiring = false;
        return display;
    }

    @Override public int down(float y) {
        downTime = SystemClock.uptimeMillis();
        if (!send(MotionEvent.ACTION_DOWN, y)) return -1;
        // A motionless finger over a non-scrolling view must not become a long press.
        // The next delta restarts the stroke, still pinned to this app and canvas.
        main.postDelayed(releasePress, Math.max(1, ViewConfiguration.getLongPressTimeout() * 3 / 4));
        return (int) (generation >>> 32);
    }

    @Override public boolean move(float y) { return send(MotionEvent.ACTION_MOVE, y); }

    @Override public void cancel(float y) {
        main.removeCallbacks(releasePress);
        send(MotionEvent.ACTION_CANCEL, y);
    }

    private boolean send(int action, float y) {
        coords[0].y = y;
        coords[0].pressure = action == MotionEvent.ACTION_CANCEL ? 0f : 1f;
        MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
                props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            return target.sendScrollTouch((int) (generation >>> 32), event);
        } finally {
            event.recycle();
        }
    }
}
