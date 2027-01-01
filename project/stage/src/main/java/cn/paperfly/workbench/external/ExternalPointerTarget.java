package cn.paperfly.workbench.external;

import android.graphics.Rect;
import android.view.InputDevice;
import android.view.MotionEvent;

/** Scene views with custom hit regions that cannot be inferred from their rectangular bounds. */
public interface ExternalPointerTarget {
    enum Shape { ARROW, HAND, GRAB, HORIZONTAL, VERTICAL, DIAGONAL_DOWN, DIAGONAL_UP }

    /** Zero belongs to a trackpad drag that already crossed slop, never to the physical mouse. */
    static int mouseDeviceId(int deviceId) { return deviceId == 0 ? -1 : deviceId; }

    static boolean isMouse(MotionEvent event) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return false;
        int count = event.getPointerCount();
        return count == 1 && mouseSource(event.getSource(), event.getToolType(0), count);
    }

    // Some bridges supply a pressed mouse DOWN with no button bits. Android
    // editors filter that DOWN and its UP. Correct only that original sample.
    static boolean missingPrimary(int action, int buttons, int actionButton, int tool, float pressure) {
        return action == MotionEvent.ACTION_DOWN && buttons == 0 && actionButton == 0
                && tool == MotionEvent.TOOL_TYPE_MOUSE && pressure > 0f;
    }

    static boolean mouseSource(int source, int tool, int count) {
        int allowed = InputDevice.SOURCE_MOUSE | InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_TOUCHPAD;
        return count == 1 && (tool == MotionEvent.TOOL_TYPE_MOUSE || tool == MotionEvent.TOOL_TYPE_UNKNOWN)
                && (source & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE && (source & ~allowed) == 0;
    }

    /** Return null on transparent regions so a lower window can handle the point. */
    Shape pointerShape(float x, float y);

    /** Pin both fingers to the same live app, even across window edges. */
    interface App extends ExternalPointerTarget {
        /** Writes the visible app-local area. A negative generation rejects this gesture. */
        long zoomGeneration(Rect area);
        boolean dispatchZoom(long generation, MotionEvent event);
    }
}
