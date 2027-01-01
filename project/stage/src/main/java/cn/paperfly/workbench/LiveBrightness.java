package cn.paperfly.workbench;

import android.hardware.display.VirtualDisplayConfig;
import android.os.RemoteException;
import android.util.Log;
import android.view.Display;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One listener per player display. Each instance is scoped to the session that created it. */
final class LiveBrightness {
    // Never query DisplayManager inline on its own Binder callback. One idle-expiring
    // worker serializes the reads and the one-way session notifications.
    private static final Executor WORKER = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private final IStageSession client;
    private final Executor worker;
    private int displayId = -1;
    private boolean queued, resetPending;
    private float latest;
    private final Runnable flush = this::flush;
    // Only the serial worker touches these after binding.
    private TargetReader target;
    private boolean sawWindowTarget;
    private float lastSent = Float.NaN;

    LiveBrightness(IStageSession client) {
        this(client, WORKER);
    }

    LiveBrightness(IStageSession client, Executor serialWorker) {
        this.client = client;
        worker = serialWorker;
    }

    // Use the optional API 36 callback without requiring a newer compile SDK.
    @android.annotation.SuppressLint("PrivateApi") // Public in API 36, absent from compileSdk 34.
    boolean install(VirtualDisplayConfig.Builder builder) {
        try {
            Class<?> type = Class.forName("android.hardware.display.VirtualDisplayConfig$BrightnessListener");
            Object listener = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "onBrightnessChanged": changed((float) args[0]); return null;
                            case "hashCode": return System.identityHashCode(proxy);
                            case "equals": return proxy == args[0];
                            case "toString": return "WorkbenchBrightness";
                            default: return null;
                        }
                    });
            builder.getClass().getMethod("setDefaultBrightness", float.class).invoke(builder, 0f);
            builder.getClass().getMethod("setBrightnessListener", Executor.class, type)
                    .invoke(builder, (Executor) Runnable::run, listener);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Log.i("WorkbenchLive", "Player brightness unavailable", failure);
            return false;
        }
    }

    interface TargetReader {
        float read() throws ReflectiveOperationException;
    }

    // The listener reports the virtual backlight mid-ramp. Android also caches the
    // adjusted *destination* of that ramp, scoped to this exact player display.
    @android.annotation.SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    void bind(Display display) {
        TargetReader reader = null;
        try {
            Method info = Display.class.getMethod("getBrightnessInfo");
            Field adjusted = info.getReturnType().getField("adjustedBrightness");
            Field override = info.getReturnType().getField("isBrightnessOverrideByWindow");
            reader = () -> {
                Object state = info.invoke(display);
                if (state == null) return Float.NaN;
                float value = adjusted.getFloat(state);
                return value == 0f || override.getBoolean(state) ? value : Float.NaN;
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Optional on vendor builds. Keep forwarding the original listener samples.
        }
        bind(display.getDisplayId(), reader);
    }

    synchronized void bind(int id, TargetReader reader) {
        target = reader;
        displayId = id;
    }

    synchronized void changed(float sample) {
        if (displayId <= 0) return;
        latest = sample;
        if (!(sample > 0f && sample <= 1f)) resetPending = true;
        if (queued) return;
        queued = true;
        worker.execute(flush);
    }

    private void flush() {
        float sample;
        boolean reset;
        synchronized (this) {
            sample = latest;
            reset = resetPending;
            queued = resetPending = false;
        }
        // A revocation must survive coalescing, even if another sample followed it.
        if (reset) send(0f);
        if (!(sample > 0f && sample <= 1f)) return;
        if (target != null) {
            try {
                float value = target.read();
                // A vendor stub may always return the display default (zero). Trust
                // an early reset only after observing a real window override.
                if (value > 0f && value <= 1f) sawWindowTarget = true;
                if (sawWindowTarget && value >= 0f && value <= 1f) {
                    if (value != lastSent) send(value);
                    return;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                target = null; // Do not retry a denied or broken API on every frame.
            }
        }
        send(sample);
    }

    private void send(float value) {
        if (value > 0f) {
            synchronized (this) {
                if (resetPending) return; // Revoked during the system read.
            }
        }
        try {
            client.onPlayerBrightness(displayId, value);
            lastSent = value;
        } catch (RemoteException | RuntimeException ignored) {
            // Session death owns cleanup.
        }
    }
}
