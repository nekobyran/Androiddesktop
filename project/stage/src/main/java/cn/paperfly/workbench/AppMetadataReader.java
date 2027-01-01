package cn.paperfly.workbench;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads and caches static package/activity adaptation metadata from {@link PackageManager}
 * for {@link AppCapabilityProfiler} and {@link ViewportPlanner}.
 */
final class AppMetadataReader {
    private static final int FLAG_IS_GAME_MASK = 0x02000000;
    private static volatile boolean reflectionInitialized;
    private static volatile Field resizeModeField;
    private static volatile Method maxAspectRatioMethod;
    private static volatile Field maxAspectRatioField;

    private final PackageManager packages;
    private final Map<String, AppCapabilitySignals> cache = new ConcurrentHashMap<>();

    AppMetadataReader(Context context) {
        this.packages = context.getPackageManager();
    }

    AppCapabilitySignals read(String component, int userId) {
        return read(component, userId, null);
    }

    AppCapabilitySignals read(String component, int userId, ActivityInfo resolvedInfo) {
        if (component == null || component.isEmpty()) return AppCapabilitySignals.unknown("", "");
        String key = userId + ":" + component;
        return cache.computeIfAbsent(key, ignored -> query(component, resolvedInfo));
    }

    void invalidate(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            cache.clear();
            return;
        }
        cache.entrySet().removeIf(entry -> packageName.equals(entry.getValue().packageName()));
    }

    private AppCapabilitySignals query(String flatComponent, ActivityInfo resolvedInfo) {
        ComponentName saved = ComponentName.unflattenFromString(flatComponent);
        if (saved == null) return AppCapabilitySignals.unknown("", flatComponent);
        String packageName = saved.getPackageName();
        ActivityInfo info = resolvedInfo != null ? resolvedInfo : AppLaunchEntries.find(packages, saved);
        if (info == null || info.applicationInfo == null) {
            return AppCapabilitySignals.unknown(packageName, flatComponent);
        }
        boolean fixedPortrait = isFixedPortraitOrientation(info.screenOrientation);
        boolean fixedLandscape = isFixedLandscapeOrientation(info.screenOrientation);
        boolean resizeable = readResizeable(info);
        boolean hasLargeScreenDeclaration = readLargeScreenDeclaration(packageName);
        ApplicationInfo appInfo = info.applicationInfo;
        boolean isGame = appInfo.category == ApplicationInfo.CATEGORY_GAME
                || (appInfo.flags & FLAG_IS_GAME_MASK) != 0;
        int targetSdk = appInfo.targetSdkVersion;
        float maxAspectRatio = readMaxAspectRatio(info);
        return new AppCapabilitySignals(
                packageName,
                flatComponent,
                fixedPortrait,
                fixedLandscape,
                resizeable,
                hasLargeScreenDeclaration,
                isGame,
                targetSdk,
                maxAspectRatio);
    }

    private static boolean isFixedPortraitOrientation(int orientation) {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                || orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                || orientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                || orientation == ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT;
    }

    private static boolean isFixedLandscapeOrientation(int orientation) {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                || orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                || orientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                || orientation == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE;
    }

    private static void ensureReflection() {
        if (reflectionInitialized) return;
        try {
            Field resize = ActivityInfo.class.getField("resizeMode");
            resize.setAccessible(true);
            resizeModeField = resize;
        } catch (ReflectiveOperationException | SecurityException | LinkageError ignored) {
        }
        try {
            Method method = ActivityInfo.class.getMethod("getMaxAspectRatio");
            method.setAccessible(true);
            maxAspectRatioMethod = method;
        } catch (ReflectiveOperationException | SecurityException | LinkageError ignored) {
            try {
                Field field = ActivityInfo.class.getField("maxAspectRatio");
                field.setAccessible(true);
                maxAspectRatioField = field;
            } catch (ReflectiveOperationException | SecurityException | LinkageError fallbackIgnored) {
            }
        }
        reflectionInitialized = true;
    }

    private static boolean readResizeable(ActivityInfo info) {
        ensureReflection();
        Field field = resizeModeField;
        if (field == null) return true;
        try {
            // RESIZE_MODE_UNRESIZEABLE == 0 in android.content.pm.ActivityInfo.
            return field.getInt(info) != 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return true;
        }
    }

    private static float readMaxAspectRatio(ActivityInfo info) {
        ensureReflection();
        Method method = maxAspectRatioMethod;
        if (method != null) {
            try {
                Object value = method.invoke(info);
                if (value instanceof Float ratio) return ratio;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            }
        }
        Field field = maxAspectRatioField;
        if (field != null) {
            try {
                return field.getFloat(info);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            }
        }
        return 0f;
    }

    private boolean readLargeScreenDeclaration(String packageName) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (hasBooleanProperty(packageName, "android.window.PROPERTY_ACTIVITY_EMBEDDING_SPLITS_ENABLED")
                    || hasBooleanProperty(packageName, "miui.window.CVW_ENABLED")) {
                return true;
            }
        }
        try {
            ApplicationInfo appWithMeta = packages.getApplicationInfo(packageName, PackageManager.GET_META_DATA);
            Bundle meta = appWithMeta.metaData;
            if (meta == null) return false;
            return meta.containsKey("EasyGoClient")
                    || meta.getBoolean("android.allow_multiple_resumed_activities", false)
                    || meta.getBoolean("miui.window.CVW_ENABLED", false)
                    || meta.getBoolean("miui.supportUniversalWindow", false);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    private boolean hasBooleanProperty(String packageName, String propertyName) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false;
        try {
            PackageManager.Property prop = packages.getProperty(propertyName, packageName);
            return prop.isBoolean() && prop.getBoolean();
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }
}
