package cn.paperfly.workbench;

import android.graphics.Matrix;
import android.os.Build;
import android.view.Display;
import android.view.MotionEvent;

/** Maps TextureView input on the UI thread. The caller owns the returned event. */
final class CanvasMotionMapper {
    private MotionEvent.PointerProperties[] properties;
    private MotionEvent.PointerCoords[] coords;

    MotionEvent obtain(MotionEvent event, Matrix inverseCrop, int width, int height) {
        int count = event.getPointerCount();
        if (count == 0) return null;
        MotionEvent mapped = MotionEvent.obtain(event);
        mapped.transform(inverseCrop);
        int history = mapped.getHistorySize();
        if (count == 1 && history == 0) {
            // In particular, keep the original actionButton on button press/release.
            float x = mapped.getX(), y = mapped.getY();
            if (outside(x, y, width, height)) {
                mapped.setLocation(StylusInputPolicy.clampToCanvas(x, width),
                        StylusInputPolicy.clampToCanvas(y, height));
            }
            return mapped;
        }
        for (int i = 0; i < count; i++) {
            boolean needsClamp = outside(mapped.getX(i), mapped.getY(i), width, height);
            for (int h = 0; h < history && !needsClamp; h++) {
                needsClamp = outside(mapped.getHistoricalX(i, h), mapped.getHistoricalY(i, h), width, height);
            }
            if (needsClamp) {
                try {
                    return clampBatch(mapped, count, history, width, height);
                } finally {
                    mapped.recycle();
                }
            }
        }
        return mapped;
    }

    private static boolean outside(float x, float y, int width, int height) {
        return x < 0 || x > width - 1 || y < 0 || y > height - 1;
    }

    // A global offset would move the in-bounds fingers and samples too. Rebuild only
    // when individual coordinates need clipping, retaining each sample's axes and time.
    private MotionEvent clampBatch(MotionEvent event, int count, int history, int width, int height) {
        if (coords == null || coords.length < count) {
            properties = new MotionEvent.PointerProperties[count];
            coords = new MotionEvent.PointerCoords[count];
            for (int i = 0; i < count; i++) {
                properties[i] = new MotionEvent.PointerProperties();
                coords[i] = new MotionEvent.PointerCoords();
            }
        }
        for (int i = 0; i < count; i++) event.getPointerProperties(i, properties[i]);
        MotionEvent result = null;
        for (int h = 0; h <= history; h++) {
            long time = h < history ? event.getHistoricalEventTime(h) : event.getEventTime();
            for (int i = 0; i < count; i++) {
                MotionEvent.PointerCoords point = coords[i];
                if (h < history) event.getHistoricalPointerCoords(i, h, point);
                else event.getPointerCoords(i, point);
                point.x = StylusInputPolicy.clampToCanvas(point.x, width);
                point.y = StylusInputPolicy.clampToCanvas(point.y, height);
            }
            if (h > 0) {
                result.addBatch(time, coords, event.getMetaState());
            } else if (Build.VERSION.SDK_INT >= 34) {
                // The service sets the actual owned display immediately before injection.
                result = MotionEvent.obtain(event.getDownTime(), time, event.getAction(), count,
                        properties, coords, event.getMetaState(), event.getButtonState(),
                        event.getXPrecision(), event.getYPrecision(), event.getDeviceId(), event.getEdgeFlags(),
                        event.getSource(), Display.DEFAULT_DISPLAY, event.getFlags(), event.getClassification());
            } else {
                result = MotionEvent.obtain(event.getDownTime(), time, event.getAction(), count,
                        properties, coords, event.getMetaState(), event.getButtonState(),
                        event.getXPrecision(), event.getYPrecision(), event.getDeviceId(), event.getEdgeFlags(),
                        event.getSource(), event.getFlags());
            }
        }
        return result;
    }
}
