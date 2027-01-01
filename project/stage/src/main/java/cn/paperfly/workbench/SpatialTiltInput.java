package cn.paperfly.workbench;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Display;

/** Main-thread sensor adapter. Sensor samples set velocity, only display frames move the camera. */
final class SpatialTiltInput implements SensorEventListener, Choreographer.FrameCallback,
        DisplayManager.DisplayListener {
    private final SpatialCanvasController view;
    private final SpatialCanvasSession board;
    private final SpatialTilt tilt = new SpatialTilt();
    private final SensorManager sensors;
    private final DisplayManager displays;
    private Sensor source;
    private int rotation;
    private boolean posted;
    private long lastFrame;

    SpatialTiltInput(SpatialCanvasController view, SpatialCanvasSession board) {
        this.view = view;
        this.board = board;
        sensors = view.getContext().getSystemService(SensorManager.class);
        displays = view.getContext().getSystemService(DisplayManager.class);
    }

    boolean supported() {
        return sensors != null && (sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) != null
                || sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null);
    }

    boolean start() {
        if (source != null) return true;
        // Estimate gravity directly when possible. Some fused gravity sensors keep reporting
        // a tilt well after the user has returned to neutral.
        if (!listen(Sensor.TYPE_ACCELEROMETER) && !listen(Sensor.TYPE_GRAVITY)) return false;
        rotation = view.getDisplay().getRotation();
        displays.registerDisplayListener(this, null);
        return true;
    }

    private boolean listen(int type) {
        if (sensors == null) return false;
        Sensor sensor = sensors.getDefaultSensor(type);
        if (sensor == null) return false;
        try {
            if (!sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)) return false;
            source = sensor;
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    void stop() {
        if (source == null) return;
        source = null;
        sensors.unregisterListener(this);
        displays.unregisterDisplayListener(this);
        reset();
    }

    void reset() {
        if (posted) Choreographer.getInstance().removeFrameCallback(this);
        posted = false;
        lastFrame = 0;
        tilt.reset();
    }

    @Override public void onDisplayChanged(int id) {
        Display display = view.getDisplay();
        if (source == null || display == null || display.getDisplayId() != id) return;
        int next = display.getRotation();
        if (next == rotation) return;
        rotation = next;
        reset();
        view.finishTilt();
    }
    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayRemoved(int id) {}
    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override public void onSensorChanged(SensorEvent event) {
        if (source != event.sensor) return;
        if (!view.canTilt()) {
            tilt.reset();
            return;
        }
        // Use one clock for calibration, filtering and expiry, including after deep sleep.
        long now = SystemClock.elapsedRealtimeNanos();
        tilt.sample(now, rotation, event.values[0], event.values[1], event.values[2]);
        if (!posted && tilt.moving(now)) postFrame();
    }

    private void postFrame() {
        posted = true;
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override public void doFrame(long time) {
        posted = false;
        if (source == null || !view.canTilt() || !tilt.moving(SystemClock.elapsedRealtimeNanos())) {
            lastFrame = 0;
            view.finishTilt();
            return;
        }
        if (lastFrame != 0) {
            if (!tilt.advance(board, time - lastFrame)) {
                lastFrame = 0;
                view.finishTilt();
                return;
            }
            view.drawTilt();
        }
        lastFrame = time;
        postFrame();
    }
}
