package io.github.androiddesktop;

import android.hardware.display.VirtualDisplay;
import android.view.Surface;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Surface ownership and composition for a local, shell-owned virtual display. */
final class DirectDisplayOutput {
    private final VirtualDisplay display;
    private volatile boolean parked;
    private Surface ownedSurface;
    private SurfaceSwitch surfaceSwitch;

    DirectDisplayOutput(VirtualDisplay display) {
        this.display = display;
    }

    boolean isParked() {
        return parked;
    }

    // The binder service transfers one Surface reference to this display.
    // It stays valid while the compositor is idle and is released on replacement.
    void bind(Surface target) {
        display.setSurface(target);
        if (ownedSurface != target) release();
        ownedSurface = target;
        parked = false;
    }

    void release() {
        if (ownedSurface != null) ownedSurface.release();
        ownedSurface = null;
    }

    void setParked(boolean requested) throws ReflectiveOperationException {
        if (parked == requested) return;
        // VirtualDisplay.setSurface(null) normally also powers the display off.
        // Switch only this display's producer so its task and input window stay up.
        if (surfaceSwitch == null) surfaceSwitch = new SurfaceSwitch(display);
        surfaceSwitch.setSurface(requested ? null : ownedSurface);
        parked = requested;
    }

    private static final class SurfaceSwitch {
        private final Object manager;
        private final Object callback;
        private final Method setSurface;

        SurfaceSwitch(VirtualDisplay display) throws ReflectiveOperationException {
            Class<?> global = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object dm = global.getMethod("getInstance").invoke(null);
            Field service = global.getDeclaredField("mDm");
            service.setAccessible(true);
            manager = service.get(dm);
            Field owner = VirtualDisplay.class.getDeclaredField("mToken");
            owner.setAccessible(true);
            callback = owner.get(display);
            setSurface = Class.forName("android.hardware.display.IDisplayManager").getMethod(
                    "setVirtualDisplaySurface", owner.getType(), Surface.class);
        }

        void setSurface(Surface surface) throws ReflectiveOperationException {
            setSurface.invoke(manager, callback, surface);
        }
    }
}
