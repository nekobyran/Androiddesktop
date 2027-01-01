package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.IBinder;
import android.view.WindowInsets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

/** Reads optional platform layout metadata after the engine has verified the task's ownership. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveActivityLayout {
    private static final Object MISSING = new Object();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Object>> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Object> LETTERBOX_METHOD_CACHE = new ConcurrentHashMap<>();

    private LiveActivityLayout() {}

    // A receiver may replace its root activity several times. Inspect only launch metadata,
    // never the payload. Exact task returns do not depend on this optional field.
    static boolean soleActivity(LiveTaskCompat.Root root) {
        return root.baseActivity != null && root.baseActivity.equals(root.topActivity)
                && Integer.valueOf(1).equals(field(root.taskInfo(), "numActivities"));
    }

    static boolean isLauncherTask(Object task) {
        Object value = field(task, "baseIntent");
        return value instanceof Intent intent && isLauncherRequest(intent.getAction(), intent.getFlags());
    }

    static boolean isLauncherRequest(String action, int flags) {
        return Intent.ACTION_MAIN.equals(action)
                && (flags & (Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_FORWARD_RESULT)) == 0;
    }

    static int readManifestOrientation(Object task) {
        Object activity = field(task, "topActivityInfo");
        return activity instanceof ActivityInfo
                ? ((ActivityInfo) activity).screenOrientation
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    }

    static Bundle read(Object task, ComponentName top, int width, int height, int density) {
        Bundle result = new Bundle();
        Object activity = field(task, "topActivityInfo");
        if (!(activity instanceof ActivityInfo)) return result;
        ActivityInfo info = (ActivityInfo) activity;
        if (!top.getPackageName().equals(info.packageName)) return result;
        Object compat = field(task, "appCompatTaskInfo");
        boolean letterboxed = isLetterboxed(compat);
        result.putBoolean("success", true);
        result.putString("component", top.flattenToShortString());
        result.putInt("manifestOrientation", info.screenOrientation);
        result.putBoolean("fixedPortrait", fixedPortrait(info.screenOrientation));
        result.putBoolean("letterboxed", letterboxed);
        result.putInt("canvasWidth", width);
        result.putInt("canvasHeight", height);
        result.putInt("densityDpi", density);

        if (letterboxed && !Boolean.TRUE.equals(field(task, "isTopActivityTransparent"))) {
            // These coordinates are local to the display. Workbench task areas start at (0, 0).
            Rect bounds = contained(field(compat, "topActivityLetterboxBounds"), width, height);
            if (bounds == null) {
                // Some releases expose app bounds independently of letterbox bounds. Use them
                // only when they agree with the reported inner letterbox dimensions, so that
                // insets inside the Activity never get mistaken for an empty margin.
                Rect appBounds = contained(field(compat, "topActivityAppBounds"), width, height);
                if (appBounds != null
                        && Integer.valueOf(appBounds.width()).equals(field(compat, "topActivityLetterboxWidth"))
                        && Integer.valueOf(appBounds.height()).equals(field(compat, "topActivityLetterboxHeight"))) {
                    bounds = appBounds;
                }
            }
            if (bounds != null) {
                result.putInt("left", bounds.left);
                result.putInt("top", bounds.top);
                result.putInt("right", bounds.right);
                result.putInt("bottom", bounds.bottom);
            }
        }
        return result;
    }

    private static final ConcurrentHashMap<Class<?>, Object> INSETS_REFLECTION_CACHE = new ConcurrentHashMap<>();

    private static final class InsetsReflection {
        final Class<?> stateType;
        final java.lang.reflect.Constructor<?> stateCtor;
        final Method getWindowInsets;
        final Method getDisplayFrame;
        final Method sourceAt;
        final Method sourceSize;
        Method sourceGetType;
        Method sourceIsVisible;
        Object sourceGetFrame;

        InsetsReflection(Class<?> wmType) throws ReflectiveOperationException {
            stateType = Class.forName("android.view.InsetsState");
            stateCtor = stateType.getConstructor();
            getWindowInsets = wmType.getMethod("getWindowInsets", int.class, IBinder.class, stateType);
            getDisplayFrame = stateType.getMethod("getDisplayFrame");
            sourceAt = stateType.getMethod("sourceAt", int.class);
            sourceSize = stateType.getMethod("sourceSize");
        }
    }

    /** Read display-local IME visibility and optional horizontal overflow, including an IME spanning margins. */
    static void reportImeVisibility(Bundle result, Object windowManager, int displayId) {
        Boolean visible = inspectImeInsets(windowManager, displayId, result);
        if (visible != null) {
            result.putBoolean("imeVisible", visible);
        }
    }

    static Boolean readImeVisibility(Object windowManager, int displayId) {
        return inspectImeInsets(windowManager, displayId, null);
    }

    private static Boolean inspectImeInsets(Object windowManager, int displayId, Bundle overflowTarget) {
        if (windowManager == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null;
        try {
            Class<?> wmType = windowManager.getClass();
            Object cached = INSETS_REFLECTION_CACHE.get(wmType);
            if (cached == null) {
                try {
                    cached = new InsetsReflection(wmType);
                } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                    cached = MISSING;
                }
                INSETS_REFLECTION_CACHE.putIfAbsent(wmType, cached);
            }
            if (!(cached instanceof InsetsReflection ref)) return null;
            Object state = ref.stateCtor.newInstance();
            // System bar consumption is returned separately. The filled InsetsState carries
            // visibility for sources on this display, without limiting it to app bounds.
            ref.getWindowInsets.invoke(windowManager, displayId, null, state);
            Object displayFrameObj = ref.getDisplayFrame.invoke(state);
            if (!(displayFrameObj instanceof Rect displayFrame) || displayFrame.isEmpty()) return null;
            int size = (Integer) ref.sourceSize.invoke(state);
            int imeType = WindowInsets.Type.ime();
            for (int index = 0; index < size; index++) {
                Object source = ref.sourceAt.invoke(state, index);
                if (source == null) continue;
                Method getType = ref.sourceGetType;
                Method isVisible = ref.sourceIsVisible;
                if (getType == null || isVisible == null) {
                    Class<?> sourceClass = source.getClass();
                    getType = sourceClass.getMethod("getType");
                    isVisible = sourceClass.getMethod("isVisible");
                    ref.sourceGetType = getType;
                    ref.sourceIsVisible = isVisible;
                }
                int type = (Integer) getType.invoke(source);
                if (type == imeType && Boolean.TRUE.equals(isVisible.invoke(source))) {
                    if (overflowTarget != null) reportImeFrame(ref, source, displayFrame, overflowTarget);
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // OEMs may omit these APIs. Leave the visibility state unknown.
            return null;
        }
    }

    private static void reportImeFrame(InsetsReflection ref, Object source, Rect displayFrame, Bundle result) {
        Object frameMethod = ref.sourceGetFrame;
        if (frameMethod == null) {
            try {
                frameMethod = source.getClass().getMethod("getFrame");
            } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                frameMethod = MISSING;
            }
            ref.sourceGetFrame = frameMethod;
        }
        if (!(frameMethod instanceof Method getFrame)) return;
        try {
            Object frameObj = getFrame.invoke(source);
            if (!(frameObj instanceof Rect imeFrame)) return;
            result.putFloat("imeInsetTop", HyperImeLayout.insetTop(
                    displayFrame.top, displayFrame.bottom, imeFrame.top, imeFrame.bottom));
            if (!imeFrame.isEmpty() && ImeCanvasCompat.isImeFrameOverflowingWidth(
                    displayFrame.left, displayFrame.right, imeFrame.left, imeFrame.right)) {
                result.putBoolean("imeWidthOverflow", true);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Visibility alone is still useful if the OEM does not provide the IME frame.
        }
    }

    private static boolean fixedPortrait(int orientation) {
        switch (orientation) {
            case ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:
            case ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT:
            case ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT:
            case ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT:
                return true;
            default:
                return false;
        }
    }

    private static boolean isLetterboxed(Object compat) {
        if (compat == null) return false;
        Class<?> type = compat.getClass();
        Object cached = LETTERBOX_METHOD_CACHE.get(type);
        if (cached == null) {
            try {
                cached = type.getMethod("isTopActivityLetterboxed");
            } catch (ReflectiveOperationException | SecurityException unavailable) {
                cached = MISSING;
            }
            LETTERBOX_METHOD_CACHE.putIfAbsent(type, cached);
        }
        if (cached instanceof Method method) {
            try {
                return Boolean.TRUE.equals(method.invoke(compat));
            } catch (ReflectiveOperationException | SecurityException unavailable) {
                return Boolean.TRUE.equals(field(compat, "topActivityBoundsLetterboxed"));
            }
        }
        return Boolean.TRUE.equals(field(compat, "topActivityBoundsLetterboxed"));
    }

    private static Rect contained(Object value, int width, int height) {
        if (!(value instanceof Rect)) return null;
        Rect bounds = (Rect) value;
        return !bounds.isEmpty() && bounds.left >= 0 && bounds.top >= 0
                && bounds.right <= width && bounds.bottom <= height ? bounds : null;
    }

    private static Object field(Object target, String name) {
        if (target == null) return null;
        Class<?> type = target.getClass();
        ConcurrentHashMap<String, Object> fields = FIELD_CACHE.computeIfAbsent(type, k -> new ConcurrentHashMap<>());
        Object cached = fields.get(name);
        if (cached == null) {
            try {
                cached = type.getField(name);
            } catch (ReflectiveOperationException | SecurityException unavailable) {
                cached = MISSING;
            }
            fields.putIfAbsent(name, cached);
        }
        if (!(cached instanceof Field)) return null;
        try {
            return ((Field) cached).get(target);
        } catch (IllegalAccessException | RuntimeException unavailable) {
            return null;
        }
    }
}
