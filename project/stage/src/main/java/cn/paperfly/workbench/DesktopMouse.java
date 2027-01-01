package cn.paperfly.workbench;

import android.graphics.Matrix;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/** PC mouse ownership, shared by the local stage, a physical external screen and its companion. */
final class DesktopMouse<T extends View> {
    interface Sink<T> {
        boolean send(T window, int display, MotionEvent event);
    }

    private final Sink<T> sink;
    private final Matrix toWindow = new Matrix();
    private final MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
    private final MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
    private final Hit<T> hit = new Hit<>();
    private final Press<T> press = new Press<>();
    private T hover;
    private int hoverDisplay, hoverDevice;
    private boolean collecting;

    DesktopMouse(Sink<T> sink) {
        this.sink = sink;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        props[0].id = 0;
    }

    // ViewGroup can send a final MOVE followed by EXIT to the old child, even after
    // visiting the new one. Resolve the sample once, after normal Z/clip/transform dispatch.
    static final class Hit<T> {
        T window;
        int display;
        float x, y;

        void offer(T target, int id, int action, float localX, float localY, int width, int height) {
            if (action == MotionEvent.ACTION_HOVER_EXIT) {
                if (window == target) window = null;
            } else if (window == null && localX >= 0 && localX < width && localY >= 0 && localY < height) {
                window = target;
                display = id;
                x = localX;
                y = localY;
            }
        }
    }

    static boolean hoverAction(int action) {
        return action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_ENTER
                || action == MotionEvent.ACTION_HOVER_EXIT;
    }

    static boolean buttonAction(int action) {
        return action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE;
    }

    // Keep the display from DOWN even if the same view is subsequently rebound.
    static final class Press<T> {
        private T window;
        private int display, device;
        private long downTime;

        void down(T target, int display, int device, long downTime) {
            this.downTime = downTime;
            window = target;
            this.display = display;
            this.device = device;
        }

        T owner(int device, long downTime) {
            return this.device == device && this.downTime == downTime ? window : null;
        }
        int display() { return display; }
        void release(T target) { if (window == target) window = null; }
    }

    void beginHover() {
        collecting = true;
        hit.window = null;
    }

    void offer(T window, int display, MotionEvent local) {
        if (collecting) hit.offer(window, display, local.getActionMasked(), local.getX(), local.getY(),
                window.getWidth(), window.getHeight());
    }

    void finishHover(MotionEvent event) {
        collecting = false;
        T target = hit.window;
        hit.window = null;
        int device = event.getDeviceId();
        if (press.window != null || event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) target = null;
        if (hover != target || hoverDisplay != hit.display || hoverDevice != device) exit();
        if (target == null) return;
        MotionEvent local = MotionEvent.obtainNoHistory(event);
        try {
            local.setLocation(hit.x, hit.y);
            local.setAction(hover == null ? MotionEvent.ACTION_HOVER_ENTER : MotionEvent.ACTION_HOVER_MOVE);
            if (sink.send(target, hit.display, local)) {
                hover = target;
                hoverDisplay = hit.display;
                hoverDevice = device;
                coords[0].x = hit.x;
                coords[0].y = hit.y;
            } else exit();
        } finally {
            local.recycle();
        }
    }

    void exit() {
        if (hover == null) return;
        // An out-of-bounds MOVE can cause InputDispatcher to end hover itself.
        // Close explicitly at the last in-window point, never at the next window's coordinates.
        T target = hover;
        hover = null;
        long now = SystemClock.uptimeMillis();
        MotionEvent exit = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_EXIT, 1, props, coords,
                0, 0, 1, 1, hoverDevice, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            sink.send(target, hoverDisplay, exit);
        } finally {
            exit.recycle();
        }
    }

    void down(T target, int display, MotionEvent event) {
        press.down(target, display, event.getDeviceId(), event.getDownTime());
    }

    boolean button(View root, MotionEvent event) {
        T owner = press.owner(event.getDeviceId(), event.getDownTime());
        if (root == null || owner == null) return false;
        // Button transitions are generic events. Android would hit-test them again
        // even though the corresponding MOVE and UP are captured by the DOWN owner.
        toWindow.reset();
        root.transformMatrixToGlobal(toWindow);
        owner.transformMatrixToLocal(toWindow);
        MotionEvent local = MotionEvent.obtainNoHistory(event);
        try {
            local.transform(toWindow);
            // Generic events outside the decor are discarded. Keep the button pair
            // inside its owner, but leave MOVE and UP unclipped for drag cancellation.
            local.setLocation(StylusInputPolicy.clampToCanvas(local.getX(), owner.getWidth()),
                    StylusInputPolicy.clampToCanvas(local.getY(), owner.getHeight()));
            sink.send(owner, press.display(), local);
        } finally {
            local.recycle();
        }
        return true;
    }

    void release(T target) {
        press.release(target);
    }

    void forget(T target) {
        release(target);
        if (hover == target) exit();
        if (hit.window == target) hit.window = null;
    }
}
