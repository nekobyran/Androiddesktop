package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.view.Display;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import java.lang.reflect.Method;
import java.util.Collections;

/** Service-side temporary fallback for a wired monitor ignoring the Presentation vote.
 * Never use the one-argument setter: it persists a system preference across disconnects. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class ExternalModeOverride {
    private final Context context;
    private Display held;
    private Method reset;

    ExternalModeOverride(Context context) { this.context = context; }

    // Called with the service session lock and the helper identity.
    boolean request(int displayId, int modeId, int width, int height, float hz) {
        if (displayId <= Display.DEFAULT_DISPLAY) return false;
        if (modeId == 0) return held == null || (held.getDisplayId() == displayId && release());
        if (context == null || modeId < 0) return false;
        try {
            DisplayManager manager = context.getSystemService(DisplayManager.class);
            Display display = manager == null ? null : manager.getDisplay(displayId);
            if (display == null || !display.isValid() || display.getState() != Display.STATE_ON
                    || (int) Display.class.getMethod("getType").invoke(display)
                       != Display.class.getField("TYPE_EXTERNAL").getInt(null)
                    || !ExternalDisplayPolicy.isCandidateDisplay(displayId, display.getName(), display.getFlags(),
                            width, height, true, Collections.emptySet())) return false;
            Display.Mode available = null;
            for (Display.Mode mode : display.getSupportedModes()) {
                if (mode != null && mode.getModeId() == modeId && mode.getPhysicalWidth() == width
                        && mode.getPhysicalHeight() == height && Math.abs(mode.getRefreshRate() - hz) < .01f) {
                    available = mode;
                    break;
                }
            }
            if (available == null) return false;
            // Look up both APIs before making any change. Missing either means window votes only.
            Method apply = Display.class.getMethod("setUserPreferredDisplayMode", Display.Mode.class, boolean.class);
            Method restore = Display.class.getMethod("resetUserPreferredDisplayMode");
            if (held != null && held.getDisplayId() != displayId && !release()) return false;
            if (!display.isValid()) return false;
            apply.invoke(display, available, false);
            held = display;
            reset = restore;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // A rejected request confers no ownership over the system preference.
            return false;
        }
    }

    boolean release() {
        if (held == null) return true;
        long token = Binder.clearCallingIdentity();
        try {
            if (held.isValid()) reset.invoke(held);
            held = null;
            reset = null;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            android.util.Log.w("WorkbenchExternal", "Unable to release temporary monitor mode");
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }
}
