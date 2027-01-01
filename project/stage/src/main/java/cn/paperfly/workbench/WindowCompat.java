package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/**
 * UI-layer compatibility helpers isolating Android 10 (API 29) fallbacks from Android 11+ (API 30+).
 * Every API 30+ branch executes the exact original WindowMetrics / WindowInsetsController path.
 */
public final class WindowCompat {
    private WindowCompat() {}

    @SuppressWarnings("deprecation")
    public static Rect currentWindowBounds(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return activity.getWindowManager().getCurrentWindowMetrics().getBounds();
        }
        if (activity.isInMultiWindowMode()) {
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            if (decor != null && decor.getWidth() > 0 && decor.getHeight() > 0) {
                return new Rect(0, 0, decor.getWidth(), decor.getHeight());
            }
        }
        return currentWindowBounds((Context) activity);
    }

    @SuppressWarnings("deprecation")
    public static Rect currentWindowBounds(Context context) {
        WindowManager wm = context.getSystemService(WindowManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            return wm.getCurrentWindowMetrics().getBounds();
        }
        if (wm != null) {
            Display display = wm.getDefaultDisplay();
            if (display != null) {
                Point size = new Point();
                display.getRealSize(size);
                if (size.x > 0 && size.y > 0) return new Rect(0, 0, size.x, size.y);
            }
        }
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return new Rect(0, 0, dm.widthPixels, dm.heightPixels);
    }

    @SuppressWarnings("deprecation")
    public static Rect maximumWindowBounds(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return activity.getWindowManager().getMaximumWindowMetrics().getBounds();
        }
        WindowManager wm = activity.getWindowManager();
        if (wm != null) {
            Display display = wm.getDefaultDisplay();
            if (display != null) {
                Point size = new Point();
                display.getRealSize(size);
                if (size.x > 0 && size.y > 0) return new Rect(0, 0, size.x, size.y);
            }
        }
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        return new Rect(0, 0, dm.widthPixels, dm.heightPixels);
    }

    /**
     * Reads the physical/logical display bounds from {@link DisplayManager} using the application
     * context so Android 12+ fixed-orientation or size-compat letterboxing on foldable inner
     * screens cannot sandbox {@code maximumWindowBounds()} down to the letterboxed Activity frame.
     */
    @SuppressWarnings("deprecation")
    public static Rect unsandboxedDisplayBounds(Activity activity) {
        Display raw = rawDisplay(activity);
        if (raw != null) {
            Point size = new Point();
            raw.getRealSize(size);
            if (size.x > 0 && size.y > 0) {
                return new Rect(0, 0, size.x, size.y);
            }
        }
        return maximumWindowBounds(activity);
    }

    /**
     * Reads the unsandboxed display density matching {@link #unsandboxedDisplayBounds(Activity)},
     * falling back to the Activity resources density when unavailable.
     */
    @SuppressWarnings("deprecation")
    public static float unsandboxedDisplayDensity(Activity activity) {
        Display raw = rawDisplay(activity);
        if (raw != null) {
            DisplayMetrics dm = new DisplayMetrics();
            raw.getRealMetrics(dm);
            if (dm.density > 0f) {
                return dm.density;
            }
        }
        return Math.max(1f, activity.getResources().getDisplayMetrics().density);
    }

    private static Display rawDisplay(Activity activity) {
        try {
            DisplayManager dm = activity.getApplicationContext().getSystemService(DisplayManager.class);
            if (dm == null) return null;
            Display active = activityDisplay(activity);
            int displayId = active != null ? active.getDisplayId() : Display.DEFAULT_DISPLAY;
            return dm.getDisplay(displayId);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static WindowInsets currentWindowInsets(Context context, View fallbackView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager wm = context.getSystemService(WindowManager.class);
            return wm == null ? null : wm.getCurrentWindowMetrics().getWindowInsets();
        }
        return fallbackView == null ? null : fallbackView.getRootWindowInsets();
    }

    @SuppressWarnings("deprecation")
    public static Insets systemBarsAndCutoutInsetsIgnoringVisibility(WindowInsets insets) {
        if (insets == null) return Insets.NONE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        }
        Insets stable = Insets.of(
                insets.getStableInsetLeft(),
                insets.getStableInsetTop(),
                insets.getStableInsetRight(),
                insets.getStableInsetBottom());
        if (stable.equals(Insets.NONE)) {
            stable = Insets.of(
                    insets.getSystemWindowInsetLeft(),
                    insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(),
                    insets.getSystemWindowInsetBottom());
        }
        return Insets.max(stable, legacyCutoutInsets(insets));
    }

    @SuppressWarnings("deprecation")
    public static Insets systemBarsAndCutoutInsets(WindowInsets insets) {
        if (insets == null) return Insets.NONE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        }
        Insets system = Insets.of(
                insets.getSystemWindowInsetLeft(),
                insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(),
                insets.getSystemWindowInsetBottom());
        return Insets.max(system, legacyCutoutInsets(insets));
    }

    @SuppressWarnings("deprecation")
    static Insets tappableInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsetsIgnoringVisibility(WindowInsets.Type.tappableElement());
        }
        return insets.getTappableElementInsets();
    }

    public static Insets displayCutoutInsetsIgnoringVisibility(WindowInsets insets) {
        if (insets == null) return Insets.NONE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout());
        }
        return legacyCutoutInsets(insets);
    }

    @SuppressWarnings("deprecation")
    public static Insets navigationBarsAndCutoutInsetsIgnoringVisibility(WindowInsets insets) {
        if (insets == null) return Insets.NONE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout());
        }
        Insets nav = Insets.of(
                insets.getStableInsetLeft(),
                0,
                insets.getStableInsetRight(),
                insets.getStableInsetBottom());
        if (nav.equals(Insets.NONE)) {
            nav = Insets.of(
                    insets.getSystemWindowInsetLeft(),
                    0,
                    insets.getSystemWindowInsetRight(),
                    insets.getSystemWindowInsetBottom());
        }
        return Insets.max(nav, legacyCutoutInsets(insets));
    }

    @SuppressWarnings("deprecation")
    public static Insets imeInsets(WindowInsets insets) {
        if (insets == null) return Insets.NONE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsets(WindowInsets.Type.ime());
        }
        int bottom = PlatformCapabilities.legacyImeBottomOcclusion(
                insets.getSystemWindowInsetBottom(), insets.getStableInsetBottom());
        return Insets.of(0, 0, 0, bottom);
    }

    /**
     * Reads IME bottom occlusion for a host window. On Android 10 (API 29), windows using
     * adjustPan or floating Dialogs do not receive IME height in WindowInsets.systemWindowInsetBottom,
     * so the host decor's visible display frame is also inspected against its screen-coordinate bounds.
     * On Android 11+ (API 30+), delegates directly to {@link #imeInsets(WindowInsets)}.
     */
    @SuppressWarnings("deprecation")
    public static Insets imeInsets(WindowInsets insets, View hostView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return imeInsets(insets);
        }
        int systemBottom = insets == null ? 0 : insets.getSystemWindowInsetBottom();
        int stableBottom = insets == null ? 0 : insets.getStableInsetBottom();
        if (stableBottom <= 0 && hostView != null) {
            WindowInsets hostInsets = hostView.getRootWindowInsets();
            if (hostInsets != null) stableBottom = hostInsets.getStableInsetBottom();
        }
        if (stableBottom <= 0 && hostView != null && hostView.getDisplay() != null) {
            Point displaySize = new Point();
            hostView.getDisplay().getRealSize(displaySize);
            int[] location = new int[2];
            hostView.getLocationOnScreen(location);
            if (hostView.getHeight() > 0 && displaySize.y > 0
                    && location[1] + hostView.getHeight() >= displaySize.y) {
                android.content.res.Resources resources = hostView.getResources();
                boolean landscape = resources.getConfiguration().orientation
                        == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
                int navigationBarHeight = resources.getIdentifier(
                        landscape ? "navigation_bar_height_landscape" : "navigation_bar_height", "dimen", "android");
                if (navigationBarHeight > 0) stableBottom = resources.getDimensionPixelSize(navigationBarHeight);
            }
        }
        int visibleOcclusion = 0;
        if (hostView != null && hostView.getHeight() > 0) {
            Rect visible = new Rect();
            hostView.getWindowVisibleDisplayFrame(visible);
            int[] location = new int[2];
            hostView.getLocationOnScreen(location);
            visibleOcclusion = PlatformCapabilities.legacyVisibleBottomOcclusion(
                    location[1], location[1] + hostView.getHeight(), visible.bottom, visible.height());
        }
        int bottom = PlatformCapabilities.legacyImeBottomOcclusion(
                Math.max(systemBottom, visibleOcclusion), stableBottom);
        return Insets.of(0, 0, 0, bottom);
    }

    @SuppressWarnings("deprecation")
    public static boolean isImeVisible(WindowInsets insets) {
        if (insets == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.isVisible(WindowInsets.Type.ime());
        }
        return PlatformCapabilities.isLegacyImeVisible(
                insets.getSystemWindowInsetBottom(), insets.getStableInsetBottom());
    }

    @SuppressWarnings("deprecation")
    public static boolean isImeVisible(WindowInsets insets, View hostView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return isImeVisible(insets);
        }
        return imeInsets(insets, hostView).bottom > 0;
    }

    @SuppressWarnings("deprecation")
    public static boolean areSystemBarsHidden(Window window) {
        if (window == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsets hostInsets = window.getDecorView().getRootWindowInsets();
            return hostInsets != null && !hostInsets.isVisible(WindowInsets.Type.systemBars());
        }
        int flags = window.getDecorView().getSystemUiVisibility();
        return (flags & View.SYSTEM_UI_FLAG_FULLSCREEN) != 0;
    }

    @SuppressWarnings("deprecation")
    public static void setDecorFitsSystemWindows(Window window, boolean decorFits) {
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(decorFits);
            return;
        }
        View decor = window.getDecorView();
        int layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        int current = decor.getSystemUiVisibility();
        decor.setSystemUiVisibility(decorFits ? (current & ~layoutFlags) : (current | layoutFlags));
        View content = window.findViewById(android.R.id.content);
        if (content != null) {
            ViewParent parent = content.getParent();
            while (parent instanceof View && parent != decor) {
                ((View) parent).setFitsSystemWindows(decorFits);
                parent = parent.getParent();
            }
            content.setFitsSystemWindows(decorFits);
        }
        decor.requestApplyInsets();
    }

    public static void clearFitInsetsTypes(WindowManager.LayoutParams attrs) {
        if (attrs == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            attrs.setFitInsetsTypes(0);
        }
    }

    public static void setSystemBarsVisible(Window window, boolean visible) {
        setSystemBarsVisible(window, visible, false);
    }

    @SuppressWarnings("deprecation")
    static void setSystemBarsVisible(Window window, boolean visible, boolean hideGestureBar) {
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (!visible) controller.hide(WindowInsets.Type.systemBars());
                else if (hideGestureBar) {
                    controller.show(WindowInsets.Type.statusBars() | WindowInsets.Type.captionBar());
                    controller.hide(WindowInsets.Type.navigationBars());
                } else controller.show(WindowInsets.Type.systemBars());
            }
            return;
        }
        View decor = window.getDecorView();
        int immersiveFlags = View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        int current = decor.getSystemUiVisibility();
        int next = visible ? (current & ~immersiveFlags) : (current | immersiveFlags);
        if (hideGestureBar) next |= View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        decor.setSystemUiVisibility(next);
    }

    @SuppressWarnings("deprecation")
    public static void setSystemBarsAppearance(Window window, boolean lightStatus, boolean lightNav) {
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller == null) return;
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            int value = (lightStatus ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS : 0)
                    | (lightNav ? WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS : 0);
            controller.setSystemBarsAppearance(value, mask);
            return;
        }
        View decor = window.getDecorView();
        int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        int value = (lightStatus ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : 0)
                | (lightNav ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~mask) | value);
    }

    @SuppressWarnings("deprecation")
    public static void setLightStatusBar(Window window, boolean lightStatus) {
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller == null) return;
            controller.setSystemBarsAppearance(
                    lightStatus ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS : 0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
            return;
        }
        View decor = window.getDecorView();
        int current = decor.getSystemUiVisibility();
        decor.setSystemUiVisibility(lightStatus
                ? (current | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                : (current & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
    }

    @SuppressWarnings("deprecation")
    public static int readSystemBarsAppearance(Window window) {
        if (window == null) return 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            return controller == null ? 0 : controller.getSystemBarsAppearance();
        }
        int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        return window.getDecorView().getSystemUiVisibility() & mask;
    }

    @SuppressWarnings("deprecation")
    public static void applySystemBarsAppearance(Window window, int appearance) {
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller == null) return;
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            controller.setSystemBarsAppearance(appearance & mask, mask);
            return;
        }
        View decor = window.getDecorView();
        int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~mask) | (appearance & mask));
    }

    @SuppressWarnings("deprecation")
    public static Display activityDisplay(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return activity.getDisplay();
        }
        WindowManager wm = activity.getWindowManager();
        return wm == null ? null : wm.getDefaultDisplay();
    }

    public static void setOutlinePath(Outline outline, Path path, int width, int height, float rx, float ry) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            outline.setPath(path);
        } else {
            outline.setRoundRect(0, 0, width, height, (float) Math.sqrt(rx * ry));
        }
    }

    private static Insets legacyCutoutInsets(WindowInsets insets) {
        DisplayCutout cutout = insets.getDisplayCutout();
        if (cutout == null) return Insets.NONE;
        return Insets.of(
                cutout.getSafeInsetLeft(),
                cutout.getSafeInsetTop(),
                cutout.getSafeInsetRight(),
                cutout.getSafeInsetBottom());
    }
}
