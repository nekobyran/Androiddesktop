package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.IBinder;
import android.view.Display;
import cn.paperfly.workbench.external.ExternalCanvasPlan;
import cn.paperfly.workbench.external.ExternalDisplayMonitor;

/** Separate opt-in calibration capability of the ADB helper. Never used on connection or mode change. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class ExternalCanvasCalibration extends IExternalCanvas.Stub {
    private final Context context;
    private final WorkbenchService owner;
    private ExternalCanvasPlan pending;
    private IBinder pendingSession;

    ExternalCanvasCalibration(Context context, WorkbenchService owner) {
        this.context = context;
        this.owner = owner;
    }

    @Override public synchronized int[] inspect(int displayId, int modeId, IBinder session) {
        if (displayId <= Display.DEFAULT_DISPLAY || modeId <= 0 || !owner.ownsSession(session)) return null;
        long identity = Binder.clearCallingIdentity();
        try {
            pending = evaluate(displayId, modeId, null);
            pendingSession = pending == null ? null : session;
            return pending == null ? null : pending.preview();
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public synchronized boolean confirm(int displayId, int modeId, boolean reset, IBinder session) {
        if (!owner.ownsSession(session) || pending == null || !session.equals(pendingSession)) return false;
        ExternalCanvasPlan reviewed = pending;
        pending = null;
        pendingSession = null;
        if (reviewed.displayId != displayId || reviewed.modeId != modeId || reviewed.reset != reset) return false;
        long identity = Binder.clearCallingIdentity();
        try {
            return evaluate(displayId, modeId, reviewed) != null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private ExternalCanvasPlan evaluate(int displayId, int modeId, ExternalCanvasPlan reviewed) {
        try {
            DisplayManager manager = context.getSystemService(DisplayManager.class);
            Display display = manager == null ? null : manager.getDisplay(displayId);
            // Product connection metadata can be UNKNOWN even on wired monitors.
            if (display == null || display.getState() != Display.STATE_ON
                    || (int) Display.class.getMethod("getType").invoke(display)
                       != Display.class.getField("TYPE_EXTERNAL").getInt(null)) return null;
            Display.Mode correction = correction(display, modeId);
            ExternalCanvasPlan plan = ExternalDisplayMonitor.canvasPlan(display,
                    correction == null ? 0 : correction.getPhysicalWidth(),
                    correction == null ? 0 : correction.getPhysicalHeight());
            if (plan == null || plan.displayId != displayId || plan.modeId != modeId) return null;
            Object wm = LiveWindowEngine.windowManager();
            if (wm == null) return null;
            Class<?> api = Class.forName("android.view.IWindowManager");
            Point initial = size(api, wm, "getInitialDisplaySize", displayId);
            Point base = size(api, wm, "getBaseDisplaySize", displayId);
            Display.Mode mode = display.getMode();
            if (!base.equals(plan.beforeWidth, plan.beforeHeight)
                    || !display.isValid() || mode == null || mode.getModeId() != modeId
                    || !initial.equals(mode.getPhysicalWidth(), mode.getPhysicalHeight())) return null;
            if (reviewed == null) return plan;
            if (!plan.matches(reviewed)) return null;
            if (plan.reset) {
                if (base.equals(initial) || !initial.equals(plan.width, plan.height)) return null;
                api.getMethod("clearForcedDisplaySize", int.class).invoke(wm, displayId);
            } else {
                if (!base.equals(initial)) return null;
                api.getMethod("setForcedDisplaySize", int.class, int.class, int.class)
                        .invoke(wm, displayId, plan.width, plan.height);
            }
            Point result = size(api, wm, "getBaseDisplaySize", displayId);
            if (result.equals(plan.width, plan.height)) return plan;
            // Some implementations clamp oversized requests. Undo only our own clamped value.
            if (!plan.reset && display.isValid() && !result.equals(initial)
                    && display.getMode().getModeId() == modeId
                    && result.equals(size(api, wm, "getBaseDisplaySize", displayId))) {
                api.getMethod("clearForcedDisplaySize", int.class).invoke(wm, displayId);
            }
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** Newer systems explicitly link a square-pixel derivative to its physical mode. */
    private static Display.Mode correction(Display display, int activeModeId) {
        try {
            int flag = Display.Mode.class.getField("FLAG_ANISOTROPY_CORRECTION").getInt(null);
            java.lang.reflect.Method flags = Display.Mode.class.getMethod("getFlags");
            java.lang.reflect.Method parent = Display.Mode.class.getMethod("getParentModeId");
            Class<?> type = Class.forName("android.view.DisplayInfo");
            Object info = type.getConstructor().newInstance();
            if (!(boolean) Display.class.getMethod("getDisplayInfo", type).invoke(display, info)) return null;
            Display.Mode[] modes = (Display.Mode[]) type.getField("supportedModes").get(info);
            for (Display.Mode mode : modes) {
                if (mode != null && ((int) flags.invoke(mode) & flag) != 0
                        && (int) parent.invoke(mode) == activeModeId) return mode;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Older releases expose only public metrics and display timings.
        }
        return null;
    }

    private static Point size(Class<?> api, Object wm, String name, int id) throws ReflectiveOperationException {
        Point result = new Point();
        api.getMethod(name, int.class, Point.class).invoke(wm, id, result);
        return result;
    }
}
