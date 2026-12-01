/*
 * Android 12/13 SurfaceControl mirror technique adapted from scrcpy v2.7:
 * https://github.com/Genymobile/scrcpy/blob/v2.7/server/src/main/java/com/genymobile/scrcpy/video/ScreenCapture.java
 * https://github.com/Genymobile/scrcpy/blob/v2.7/server/src/main/java/com/genymobile/scrcpy/wrappers/SurfaceControl.java
 * Licensed under the Apache License, Version 2.0. This adaptation adds centered output geometry
 * and explicit surface/lifecycle operations for Androiddesktop's existing encoder session.
 */
package io.github.androiddesktop;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.Process;
import android.view.Surface;

import java.lang.reflect.Method;

/** SurfaceFlinger mirror output for releases without DisplayManager's mirror API. */
final class LegacyMirrorOutput implements AutoCloseable {
    private final IBinder token;
    private final Class<?> surfaceControl;
    private final Method openTransaction;
    private final Method closeTransaction;
    private final Method setDisplaySurface;
    private final Method setDisplayProjection;
    private final Method setDisplayLayerStack;
    private final Method destroyDisplay;

    private LegacyMirrorOutput(IBinder token, Class<?> surfaceControl) throws Exception {
        this.token = token;
        this.surfaceControl = surfaceControl;
        openTransaction = surfaceControl.getMethod("openTransaction");
        closeTransaction = surfaceControl.getMethod("closeTransaction");
        setDisplaySurface = surfaceControl.getMethod("setDisplaySurface", IBinder.class, Surface.class);
        setDisplayProjection = surfaceControl.getMethod(
                "setDisplayProjection", IBinder.class, int.class, Rect.class, Rect.class);
        setDisplayLayerStack = surfaceControl.getMethod("setDisplayLayerStack", IBinder.class, int.class);
        destroyDisplay = surfaceControl.getMethod("destroyDisplay", IBinder.class);
    }

    static LegacyMirrorOutput create(
            int width, int height, int sourceWidth, int sourceHeight, int layerStack, Surface surface
    ) throws Exception {
        final Class<?> surfaceControl = Class.forName("android.view.SurfaceControl");
        // Android 12+ shell cannot create secure displays, matching scrcpy's legacy path.
        final IBinder token = (IBinder) surfaceControl.getMethod("createDisplay", String.class, boolean.class)
                .invoke(null, "Androiddesktop-legacy-mirror-" + Process.myPid() + "-" + System.nanoTime(), false);
        if (token == null) throw new IllegalStateException("SurfaceControl.createDisplay returned null");
        LegacyMirrorOutput output = null;
        try {
            output = new LegacyMirrorOutput(token, surfaceControl);
            output.configure(width, height, sourceWidth, sourceHeight, layerStack, surface);
            return output;
        } catch (Exception error) {
            if (output != null) {
                try { output.close(); } catch (Exception cleanup) { error.addSuppressed(cleanup); }
            } else {
                try { surfaceControl.getMethod("destroyDisplay", IBinder.class).invoke(null, token); }
                catch (Exception cleanup) { error.addSuppressed(cleanup); }
            }
            throw error;
        }
    }

    void configure(int width, int height, int sourceWidth, int sourceHeight, int layerStack, Surface surface)
            throws Exception {
        final float scale = Math.min((float) width / sourceWidth, (float) height / sourceHeight);
        final int contentWidth = Math.round(sourceWidth * scale);
        final int contentHeight = Math.round(sourceHeight * scale);
        final int left = (width - contentWidth) / 2;
        final int top = (height - contentHeight) / 2;
        final Rect source = new Rect(0, 0, sourceWidth, sourceHeight);
        final Rect target = new Rect(left, top, left + contentWidth, top + contentHeight);
        synchronized (surfaceControl) {
            openTransaction.invoke(null);
            try {
                setDisplaySurface.invoke(null, token, surface);
                setDisplayProjection.invoke(null, token, 0, source, target);
                setDisplayLayerStack.invoke(null, token, layerStack);
            } finally {
                closeTransaction.invoke(null);
            }
        }
    }

    void setSurface(Surface surface) throws Exception {
        synchronized (surfaceControl) {
            openTransaction.invoke(null);
            try {
                setDisplaySurface.invoke(null, token, surface);
            } finally {
                closeTransaction.invoke(null);
            }
        }
    }

    @Override
    public void close() throws Exception {
        destroyDisplay.invoke(null, token);
    }
}
