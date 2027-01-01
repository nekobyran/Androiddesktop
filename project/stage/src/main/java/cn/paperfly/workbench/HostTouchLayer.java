package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.WindowManager;
import java.util.Collections;
import java.util.List;

/**
 * Non-focusable touch proxy sub-window over StageActivity.
 * Keeps the main StageActivity window focusable for physical-display navigation and ANR safety,
 * while preventing everyday app touches on display 0 from triggering onPointerDownOutsideFocus
 * focus bounces away from the active virtual display.
 */
final class HostTouchLayer implements AutoCloseable {
    interface Target {
        boolean dispatchTouch(MotionEvent event);
        boolean dispatchGenericMotion(MotionEvent event);
        PointerIcon companionPointerIcon(MotionEvent event);
    }

    private final View decor;
    private final WindowManager activityManager;
    private WindowManager manager;
    private final ProxyView surface;
    private final Target target;
    private final int[] layerOrigin = new int[2];
    private final int[] decorOrigin = new int[2];
    private float cachedOffsetX, cachedOffsetY;
    private boolean originValid;
    private final Runnable attach = this::attach;
    private WindowManager.LayoutParams params;
    private boolean closed, attached, interactive = true, dispatching;
    private List<Rect> exclusionRects = Collections.emptyList();
    private List<Rect> appliedExclusionRects = Collections.emptyList();

    private final View.OnLayoutChangeListener invalidateOrigin =
            (v, l, t, r, b, ol, ot, or, ob) -> originValid = false;

    HostTouchLayer(Activity activity, Target target) {
        this.decor = activity.getWindow().getDecorView();
        activityManager = activity.getWindowManager();
        manager = activityManager;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                WindowManager panel = activity.createWindowContext(
                        WindowManager.LayoutParams.TYPE_APPLICATION_PANEL, null)
                        .getSystemService(WindowManager.class);
                if (panel != null) manager = panel;
            } catch (RuntimeException unsupported) {
                // Some window managers accept panels only through their parent Activity.
            }
        }
        this.target = target;
        this.surface = new ProxyView(manager == activityManager ? activity : new PanelContext(activity));
        this.surface.setWillNotDraw(true);
        this.surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        this.surface.addOnLayoutChangeListener(invalidateOrigin);
        this.decor.addOnLayoutChangeListener(invalidateOrigin);
        this.decor.post(attach);
    }

    boolean isAttached() {
        return attached && !closed;
    }

    boolean isDispatching() {
        return dispatching && attached && !closed;
    }

    void requestUnbufferedDispatch(MotionEvent event) {
        if (attached && !closed && event != null) {
            surface.requestUnbufferedDispatch(event);
        }
    }

    void setInteractive(boolean enabled) {
        if (closed || interactive == enabled) return;
        interactive = enabled;
        applyParams();
    }

    void setSystemGestureExclusionRects(List<Rect> rects) {
        List<Rect> normalized = rects == null || rects.isEmpty() ? Collections.emptyList() : rects;
        if (exclusionRects.equals(normalized)) return;
        exclusionRects = normalized;
        applyExclusionRects();
    }

    private void applyExclusionRects() {
        if (!attached || closed) return;
        List<Rect> desired = interactive ? exclusionRects : Collections.emptyList();
        if (appliedExclusionRects.equals(desired)) return;
        appliedExclusionRects = desired;
        surface.setSystemGestureExclusionRects(desired);
    }

    private WindowManager.LayoutParams panelParams() {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                buildFlags(interactive),
                PixelFormat.TRANSPARENT);
        params.token = decor.getWindowToken();
        params.gravity = Gravity.TOP | Gravity.START;
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        WindowCompat.clearFitInsetsTypes(params);
        params.setTitle("Workbench touch layer");
        return params;
    }

    private void attach() {
        if (closed || attached || decor.getWindowToken() == null) return;
        params = panelParams();
        try {
            try {
                manager.addView(surface, params);
            } catch (RuntimeException rejected) {
                if (manager == activityManager || surface.getParent() != null) throw rejected;
                manager = activityManager;
                // addView may have stamped the rejected panel's window context.
                params = panelParams();
                manager.addView(surface, params);
            }
            attached = true;
            originValid = false;
            surface.setVisibility(interactive ? View.VISIBLE : View.GONE);
            applyExclusionRects();
        } catch (RuntimeException ignored) {
            params = null;
            attached = false;
        }
    }

    private static int buildFlags(boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
                | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        return flags;
    }

    private void applyParams() {
        if (!attached || closed || params == null) return;
        params.flags = buildFlags(interactive);
        surface.setVisibility(interactive ? View.VISIBLE : View.GONE);
        applyExclusionRects();
        try {
            manager.updateViewLayout(surface, params);
        } catch (RuntimeException ignored) {}
    }

    private boolean forward(MotionEvent event, boolean generic) {
        if (closed || !interactive) return false;
        int action = event.getActionMasked();
        if (!originValid || action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_HOVER_ENTER) {
            surface.getLocationOnScreen(layerOrigin);
            decor.getLocationOnScreen(decorOrigin);
            cachedOffsetX = layerOrigin[0] - decorOrigin[0];
            cachedOffsetY = layerOrigin[1] - decorOrigin[1];
            originValid = true;
        }
        float dx = cachedOffsetX;
        float dy = cachedOffsetY;
        if (dx != 0f || dy != 0f) event.offsetLocation(dx, dy);
        boolean previous = dispatching;
        dispatching = true;
        try {
            return generic ? target.dispatchGenericMotion(event) : target.dispatchTouch(event);
        } finally {
            dispatching = previous;
            if (dx != 0f || dy != 0f) event.offsetLocation(-dx, -dy);
        }
    }

    @Override public void close() {
        closed = true;
        decor.removeCallbacks(attach);
        decor.removeOnLayoutChangeListener(invalidateOrigin);
        surface.removeOnLayoutChangeListener(invalidateOrigin);
        if (attached) {
            try {
                manager.removeViewImmediate(surface);
            } catch (RuntimeException ignored) {}
            attached = false;
        }
        params = null;
    }

    // The Activity's WindowManager forces hardware acceleration on its subwindows.
    // A separate panel manager still uses the decor token for input/focus, but takes
    // acceleration from the view context. Only this empty proxy needs a CPU surface.
    private static final class PanelContext extends ContextWrapper {
        private final ApplicationInfo info;

        PanelContext(Activity activity) {
            super(activity);
            info = new ApplicationInfo(activity.getApplicationInfo());
            info.flags &= ~ApplicationInfo.FLAG_HARDWARE_ACCELERATED;
        }

        @Override public ApplicationInfo getApplicationInfo() { return info; }
    }

    private final class ProxyView extends View {
        ProxyView(Context context) {
            super(context);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            // This root has no drawing or background. Let ViewRoot report its empty
            // pixels to the compositor without changing the window's input region.
            if (getParent() != null) getParent().requestTransparentRegion(this);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            return forward(event, false);
        }

        @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
            return forward(event, true);
        }

        @Override public PointerIcon onResolvePointerIcon(MotionEvent event, int pointerIndex) {
            // Android asks the window receiving hover, even when its input is
            // forwarded to the touchpad in the underlying activity.
            PointerIcon icon = interactive && !closed ? target.companionPointerIcon(event) : null;
            return icon != null ? icon : super.onResolvePointerIcon(event, pointerIndex);
        }
    }
}
