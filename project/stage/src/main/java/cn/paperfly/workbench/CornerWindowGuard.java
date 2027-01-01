package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.view.InputWindowHandle;
import android.window.WindowInfosListener;
import cn.paperfly.workbench.LiveSecureWindowWatcher.BridgeReflection;
import java.lang.reflect.Field;

/** One registration per foreground interval. Never poll the window manager from the touch loop. */
@android.annotation.TargetApi(33)
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class CornerWindowGuard extends WindowInfosListener {
    // Object identity invalidates an in-flight swipe even if a protected window opens and closes
    // before the main looper can reconcile the two callbacks.
    record Window(String packageName, int uid) {}

    // Cache only the metadata, and only when global scope is first requested.
    private static final Field PACKAGE_NAME = BridgeReflection.optionalField(InputWindowHandle.class, "packageName");
    private static final Field OWNER_UID = BridgeReflection.optionalField(InputWindowHandle.class, "ownerUid");

    private final BridgeReflection fields;
    private Runnable changed;
    private boolean callbackReceived, detached;
    private volatile Window window;

    CornerWindowGuard(Runnable changed) throws ReflectiveOperationException {
        if (PACKAGE_NAME == null || OWNER_UID == null) throw new NoSuchFieldException("Window owner unavailable");
        fields = BridgeReflection.get();
        this.changed = changed;
    }

    void attach() throws ReflectiveOperationException {
        try {
            Object initial = fields.registerMethod.invoke(this);
            if (initial != null) publish(LiveSecureWindowWatcher.Bridge.extractInitialHandles(initial), false);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            close();
            throw error;
        }
    }

    // Only the monitor closes a guard. Never hold the callback lock across unregister().
    boolean close() {
        if (detached) return true;
        synchronized (this) {
            changed = null;
            window = null;
        }
        try {
            fields.unregisterMethod.invoke(this);
            detached = true;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Inert even if the vendor listener cannot be unregistered immediately.
            return false;
        }
    }

    Window current() { return window; }

    @Override public void onWindowInfosChanged(InputWindowHandle[] handles, DisplayInfo[] displays) {
        publish(handles, true);
    }

    private synchronized void publish(InputWindowHandle[] handles, boolean callback) {
        if (changed == null || (!callback && callbackReceived)) return;
        callbackReceived |= callback;
        Window previous = window;
        Window next;
        try { next = inspect(handles, previous); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { next = null; }
        if (next != previous) {
            window = next;
            changed.run();
        }
    }

    private Window inspect(InputWindowHandle[] handles, Window previous) throws IllegalAccessException {
        if (handles == null) return null;
        String app = null;
        int uid = -1;
        for (InputWindowHandle handle : handles) {
            if (handle == null || fields.displayIdField.getInt(handle) != 0) continue;
            int config = fields.inputConfigField.getInt(handle);
            if ((config & fields.notVisibleFlag) != 0) continue;
            int flags = fields.layoutParamsFlagsField.getInt(handle);
            int type = fields.layoutParamsTypeField.getInt(handle);
            if ((flags & SecureWindowPolicy.FLAG_SECURE) != 0
                    || (config & fields.sensitiveForPrivacyFlag) != 0
                    || SecureWindowPolicy.isImeWindowType(type)) return null;
            // Wallpaper containers may lack NOT_FOCUSABLE but have no input channel.
            // Do this only after checking protection flags and keyboard windows.
            if ((config & (fields.notFocusableFlag | fields.noInputChannelFlag)) != 0) continue;
            // Only a normal application window can own focus. No shade, permission prompt,
            // focusable overlay, starting window, secondary user or ambiguous transition.
            if (type != 1 && type != 2) return null;
            String pkg = (String) PACKAGE_NAME.get(handle);
            int owner = OWNER_UID.getInt(handle);
            if (owner < 0 || owner >= 100000 || pkg == null || pkg.isEmpty()
                    || (app != null && (owner != uid || !pkg.equals(app)))) return null;
            app = pkg;
            uid = owner;
        }
        if (app == null) return null;
        if (previous != null && previous.uid == uid && previous.packageName.equals(app)) return previous;
        return new Window(app, uid);
    }
}
