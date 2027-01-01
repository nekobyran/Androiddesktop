package cn.paperfly.workbench.external;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-bleed Presentation window hosted on an external monitor.
 * Reparents the existing Workbench scene container directly onto the external display so
 * all active app VirtualDisplays seamlessly rebind without restarting tasks.
 */
public final class ExternalStagePresentation extends Presentation {
    public interface HostCallbacks {
        boolean dispatchExternalTouch(MotionEvent event);
        boolean dispatchExternalGenericMotion(MotionEvent event);
        boolean dispatchExternalKey(KeyEvent event);
        void onPresentationSizeChanged(ExternalStagePresentation source, int width, int height);
        void onPresentationClosed(ExternalStagePresentation source);
        void onNativePress(boolean mouse);
        void onNativeScroll();
    }

    private final HostCallbacks callbacks;
    private final float uiDensity;
    private float preferredRefreshRate;
    private int preferredDisplayModeId;
    private ExternalDisplayPolicy.ViewportSpec viewportSpec;
    private FrameLayout root;
    private FrameLayout stageSlot;
    private ExternalCursorOverlay cursorOverlay;
    private FrameLayout privacyCurtain;
    private View attachedStage;
    private final MotionEvent.PointerProperties[] ptrProps = new MotionEvent.PointerProperties[] { new MotionEvent.PointerProperties() };
    private final MotionEvent.PointerCoords[] ptrCoords = new MotionEvent.PointerCoords[] { new MotionEvent.PointerCoords() };
    private final ExternalPointerHit pointerHit = new ExternalPointerHit();
    private final ExternalPinch pinch = new ExternalPinch();
    private final Matrix inverseViewportMatrix = new Matrix();

    private long activeDragDownTime;
    private boolean dragging;
    private int dragSource, dragDeviceId;
    private boolean privacyEnabled;
    private boolean closingExplicitly;

    public ExternalStagePresentation(Context outerContext, Display display,
            float uiDensity, int preferredDisplayModeId, float preferredRefreshRate, HostCallbacks callbacks) {
        super(outerContext, display, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        this.uiDensity = uiDensity;
        this.preferredDisplayModeId = preferredDisplayModeId;
        this.preferredRefreshRate = preferredRefreshRate;
        this.callbacks = callbacks;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        if (window != null) {
            window.requestFeature(Window.FEATURE_NO_TITLE);
            window.setBackgroundDrawableResource(android.R.color.black);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false);
            }
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.format = android.graphics.PixelFormat.OPAQUE;
            attrs.width = WindowManager.LayoutParams.MATCH_PARENT;
            attrs.height = WindowManager.LayoutParams.MATCH_PARENT;
            attrs.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                attrs.setFitInsetsTypes(0);
            }
            if (preferredDisplayModeId > 0) {
                attrs.preferredDisplayModeId = preferredDisplayModeId;
            }
            if (preferredRefreshRate > 0f) {
                attrs.preferredRefreshRate = preferredRefreshRate;
            }
            window.setAttributes(attrs);
        }

        root = new FrameLayout(getContext());
        android.graphics.drawable.GradientDrawable backdrop = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[] { 0xFF121826, 0xFF0C1018 });
        root.setBackground(backdrop);
        stageSlot = new FrameLayout(getContext());
        stageSlot.setPivotX(0f);
        stageSlot.setPivotY(0f);
        root.addView(stageSlot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        cursorOverlay = new ExternalCursorOverlay(getContext(), pointerHit);
        cursorOverlay.setDensityScale(uiDensity);
        cursorOverlay.setTranslationZ(200f * uiDensity);
        stageSlot.addView(cursorOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != or - ol || h != ob - ot) && callbacks != null) {
                callbacks.onPresentationSizeChanged(this, w, h);
            }
        });

        setContentView(root);
        hideExternalSystemBars();
        if (viewportSpec != null) applyViewportInternal(viewportSpec);
        if (attachedStage != null) mountStageInternal(attachedStage);
        if (privacyEnabled) applyPrivacyCurtainInternal(true);
    }

    public boolean isPrivacyCurtainEnabled() {
        return privacyEnabled;
    }

    public void setPrivacyCurtain(boolean enabled) {
        if (privacyEnabled == enabled) return;
        if (enabled) cancelSyntheticInput();
        privacyEnabled = enabled;
        if (root != null) applyPrivacyCurtainInternal(enabled);
    }

    private void applyPrivacyCurtainInternal(boolean enabled) {
        if (!enabled) {
            if (privacyCurtain != null) privacyCurtain.setVisibility(View.GONE);
            return;
        }
        if (privacyCurtain == null) {
            privacyCurtain = new FrameLayout(getContext());
            privacyCurtain.setBackgroundColor(0xFF0A0D14);
            privacyCurtain.setClickable(true);
            privacyCurtain.setTranslationZ(250f * uiDensity);
            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            TextView title = new TextView(getContext());
            title.setText("隐私遮屏已开启");
            title.setTextColor(0xFFF2F5FA);
            title.setTextSize(22);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setGravity(Gravity.CENTER);
            TextView sub = new TextView(getContext());
            sub.setText("纸飞工作台仍在后台保持运行 · 请在手机伴侣控制台解除遮屏");
            sub.setTextColor(0x99C8D0DC);
            sub.setTextSize(13);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, Math.round(10 * uiDensity), 0, 0);
            col.addView(title);
            col.addView(sub);
            privacyCurtain.addView(col, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            root.addView(privacyCurtain, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        privacyCurtain.setVisibility(View.VISIBLE);
    }

    public void applyViewport(ExternalDisplayPolicy.ViewportSpec spec) {
        if (viewportSpec != null && spec != null
                && (spec.stageWidth != viewportSpec.stageWidth || spec.stageHeight != viewportSpec.stageHeight)) {
            cancelSyntheticInput();
        }
        viewportSpec = spec;
        if (stageSlot != null && spec != null) applyViewportInternal(spec);
    }

    public void updateDisplayMode(int modeId, float refreshRate) {
        preferredDisplayModeId = modeId;
        preferredRefreshRate = refreshRate;
        Window window = getWindow();
        if (window == null) return;
        WindowManager.LayoutParams attrs = window.getAttributes();
        boolean changed = false;
        if (modeId >= 0 && attrs.preferredDisplayModeId != modeId) {
            attrs.preferredDisplayModeId = modeId;
            changed = true;
        }
        float targetRate = refreshRate > 0f ? refreshRate : 0f;
        if (Math.abs(attrs.preferredRefreshRate - targetRate) >= 0.05f) {
            attrs.preferredRefreshRate = targetRate;
            changed = true;
        }
        if (changed) window.setAttributes(attrs);
    }

    /** A live window can request a fresh composition without a gap that mirrors the phone. */
    public boolean refreshSystemOutput() {
        if (closingExplicitly || !isShowing() || root == null || !root.isAttachedToWindow()) return false;
        try {
            updateDisplayMode(0, 0f);
            hideExternalSystemBars();
            root.requestApplyInsets();
            root.requestLayout();
            root.invalidate();
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void applyViewportInternal(ExternalDisplayPolicy.ViewportSpec spec) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) stageSlot.getLayoutParams();
        int targetW = spec.compensated ? spec.stageWidth : ViewGroup.LayoutParams.MATCH_PARENT;
        int targetH = spec.compensated ? spec.stageHeight : ViewGroup.LayoutParams.MATCH_PARENT;
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW;
            lp.height = targetH;
            stageSlot.setLayoutParams(lp);
        }
        stageSlot.setPivotX(0f);
        stageSlot.setPivotY(0f);
        stageSlot.setScaleX(spec.compensated ? spec.scaleX : 1f);
        stageSlot.setScaleY(spec.compensated ? spec.scaleY : 1f);
        inverseViewportMatrix.reset();
        if (spec.compensated && spec.scaleX > 0f && spec.scaleY > 0f) {
            inverseViewportMatrix.setScale(1f / spec.scaleX, 1f / spec.scaleY);
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && !closingExplicitly) hideExternalSystemBars();
    }

    @Override public void onDisplayChanged() {
        super.onDisplayChanged();
        if (isShowing() && !closingExplicitly) hideExternalSystemBars();
    }

    private void hideExternalSystemBars() {
        Window window = getWindow();
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    public void attachStageView(View stageView) {
        if (attachedStage != stageView) cancelSyntheticInput();
        attachedStage = stageView;
        pointerHit.stage = stageView;
        if (stageSlot != null) mountStageInternal(stageView);
    }

    private void mountStageInternal(View stageView) {
        if (stageView == null || stageSlot == null) return;
        if (stageView.getParent() instanceof ViewGroup) {
            ((ViewGroup) stageView.getParent()).removeView(stageView);
        }
        stageSlot.addView(stageView, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public View detachStageView() {
        cancelSyntheticInput();
        View view = attachedStage;
        attachedStage = null;
        pointerHit.stage = null;
        pointerHit.app = null;
        if (view != null && view.getParent() == stageSlot && stageSlot != null) {
            stageSlot.removeView(view);
        }
        return view;
    }

    public void updateCursorScale(float density) {
        if (cursorOverlay != null) cursorOverlay.setDensityScale(density);
    }

    public void updateCursor(float x, float y, boolean dragActive) {
        if (cursorOverlay != null) cursorOverlay.updatePosition(x, y, dragActive);
    }

    public void dispatchSyntheticPinch(float x, float y, float scale, int phase) {
        if (attachedStage == null || privacyEnabled || dragging) return;
        switch (phase) {
            case 0:
                pointerHit.at(x, y);
                pinch.start(pointerHit, false);
                if (cursorOverlay != null) cursorOverlay.updatePosition(x, y, false);
                break;
            case 1: pinch.move(scale); break;
            case 2: pinch.finish(); break;
            default: pinch.cancel(); break;
        }
    }

    public void dispatchSmartZoom(float x, float y) {
        if (attachedStage == null || privacyEnabled || dragging) return;
        pointerHit.at(x, y);
        // Send a bounded pinch, never two taps that could activate unrelated app actions.
        pinch.start(pointerHit, true);
        if (cursorOverlay != null) cursorOverlay.updatePosition(x, y, false);
    }

    public void dispatchSyntheticClick(float x, float y) {
        if (attachedStage == null || privacyEnabled || dragging) return;
        pinch.cancel();
        if (cursorOverlay != null) {
            cursorOverlay.updatePosition(x, y, false);
            cursorOverlay.pulseClick(false);
        }
        long now = SystemClock.uptimeMillis();
        dispatchTouchEventToStage(now, now, MotionEvent.ACTION_DOWN, x, y, InputDevice.SOURCE_TOUCHSCREEN, 0);
        dispatchTouchEventToStage(now, now + 16L, MotionEvent.ACTION_UP, x, y, InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    // Keep the real button transitions. Chromium consumes BUTTON_PRESS / BUTTON_RELEASE,
    // whereas ordinary Android views also need DOWN / UP. Never replay a second click.
    public void dispatchCompanionMouse(MotionEvent event, float x, float y) {
        if (attachedStage == null || privacyEnabled || callbacks == null) return;
        int action = event.getActionMasked();
        boolean hover = action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE;
        if (hover || action == MotionEvent.ACTION_HOVER_EXIT || action == MotionEvent.ACTION_SCROLL
                || action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            if (hover) updateCursor(x, y, false);
            else if (action == MotionEvent.ACTION_SCROLL && cursorOverlay != null) cursorOverlay.onScroll(x, y);
            // Use the same stage coordinates as DOWN. Keep actionButton and both wheel axes.
            // ViewGroup then resolves app, caption and modal hits in normal drawing order.
            MotionEvent mapped = MotionEvent.obtainNoHistory(event);
            try {
                mapped.setLocation(x, y);
                callbacks.dispatchExternalGenericMotion(mapped);
            } finally {
                mapped.recycle();
            }
            return;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            cancelSyntheticInput();
            dragging = true;
            dragDeviceId = event.getDeviceId();
            dragSource = InputDevice.SOURCE_MOUSE;
            activeDragDownTime = event.getDownTime();
        } else if (!dragging) return;
        if (action == MotionEvent.ACTION_UP) dragging = false;
        // Keep the mouse tip stable over text. Only actual grab handles close into a fist.
        if (cursorOverlay != null) cursorOverlay.updatePosition(x, y, dragging, true);
        int buttons = missingPrimary(event) ? MotionEvent.BUTTON_PRIMARY : event.getButtonState();
        dispatchTouchEventToStage(activeDragDownTime, event.getEventTime(), action,
                x, y, dragSource, buttons, dragDeviceId, event.getMetaState());
    }

    public void dispatchSyntheticDragStart(float x, float y, boolean mouse, int deviceId) {
        if (attachedStage == null || privacyEnabled) return;
        cancelSyntheticInput();
        dragging = true;
        // Pin the source until UP/CANCEL, even if the cursor crosses a window edge.
        dragDeviceId = deviceId;
        dragSource = mouse ? InputDevice.SOURCE_MOUSE : InputDevice.SOURCE_TOUCHSCREEN;
        activeDragDownTime = SystemClock.uptimeMillis();
        if (cursorOverlay != null) cursorOverlay.updatePosition(x, y, true);
        dispatchTouchEventToStage(activeDragDownTime, activeDragDownTime,
                MotionEvent.ACTION_DOWN, x, y, dragSource, mouse ? MotionEvent.BUTTON_PRIMARY : 0, dragDeviceId, 0);
    }

    public void dispatchSyntheticDragMove(float x, float y) {
        if (attachedStage == null || !dragging) return;
        if (cursorOverlay != null) cursorOverlay.updatePosition(x, y, true);
        dispatchTouchEventToStage(activeDragDownTime, SystemClock.uptimeMillis(),
                MotionEvent.ACTION_MOVE, x, y, dragSource,
                dragSource == InputDevice.SOURCE_MOUSE ? MotionEvent.BUTTON_PRIMARY : 0, dragDeviceId, 0);
    }

    public void dispatchSyntheticDragEnd(float x, float y, boolean cancel) {
        if (attachedStage == null || !dragging) return;
        dragging = false;
        if (cursorOverlay != null) cursorOverlay.updatePosition(x, y, false);
        dispatchTouchEventToStage(activeDragDownTime, SystemClock.uptimeMillis(),
                cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP, x, y, dragSource, 0, dragDeviceId, 0);
    }

    public void dispatchSyntheticSecondaryClick(float x, float y) {
        if (attachedStage == null || privacyEnabled || dragging) return;
        pinch.cancel();
        if (cursorOverlay != null) {
            cursorOverlay.updatePosition(x, y, false);
            cursorOverlay.pulseClick(true);
        }
        long now = SystemClock.uptimeMillis();
        // Mouse secondary click triggers DockPopover right-click menus and app context menus.
        dispatchTouchEventToStage(now, now, MotionEvent.ACTION_DOWN, x, y,
                InputDevice.SOURCE_MOUSE, MotionEvent.BUTTON_SECONDARY);
        dispatchTouchEventToStage(now, now + 16L, MotionEvent.ACTION_UP, x, y,
                InputDevice.SOURCE_MOUSE, 0);
    }

    public void dispatchSyntheticScroll(float x, float y, float hScroll, float vScroll) {
        if (attachedStage == null || privacyEnabled || dragging) return;
        pinch.cancel();
        if (cursorOverlay != null) cursorOverlay.onScroll(x, y);
        long now = SystemClock.uptimeMillis();
        ptrProps[0].clear();
        ptrProps[0].id = 0;
        ptrProps[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        ptrCoords[0].clear();
        ptrCoords[0].x = x;
        ptrCoords[0].y = y;
        ptrCoords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, -hScroll);
        ptrCoords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
        MotionEvent scroll = MotionEvent.obtain(
                now, now, MotionEvent.ACTION_SCROLL, 1, ptrProps, ptrCoords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            if (callbacks != null) callbacks.dispatchExternalGenericMotion(scroll);
            else attachedStage.dispatchGenericMotionEvent(scroll);
        } finally {
            scroll.recycle();
        }
    }

    public void closeExplicitly() {
        closingExplicitly = true;
        detachStageView();
        if (isShowing()) {
            try { dismiss(); } catch (RuntimeException ignored) {}
        }
    }

    @Override public void onDisplayRemoved() {
        super.onDisplayRemoved();
        if (!closingExplicitly && callbacks != null) callbacks.onPresentationClosed(this);
    }

    @Override protected void onStop() {
        cancelSyntheticInput();
        super.onStop();
        if (!closingExplicitly && callbacks != null) callbacks.onPresentationClosed(this);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (callbacks != null && callbacks.dispatchExternalKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (privacyEnabled) return true;
        if (cursorOverlay != null && ExternalPointerTarget.isMouse(event)
                && event.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT) cursorOverlay.hideForNativeMouse();
        if (callbacks != null && attachedStage != null) {
            if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) callbacks.onNativeScroll();
            return dispatchNativeMotionToStage(event, true);
        }
        return super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (privacyEnabled) return true;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (callbacks != null) callbacks.onNativePress(ExternalPointerTarget.isMouse(event));
            cancelSyntheticInput();
            if (cursorOverlay != null && ExternalPointerTarget.isMouse(event)) cursorOverlay.hideForNativeMouse();
        }
        if (callbacks != null && attachedStage != null) {
            return dispatchNativeMotionToStage(event, false);
        }
        return super.dispatchTouchEvent(event);
    }

    private static boolean missingPrimary(MotionEvent event) {
        return event.getActionMasked() == MotionEvent.ACTION_DOWN && ExternalPointerTarget.isMouse(event)
                && ExternalPointerTarget.missingPrimary(event.getActionMasked(), event.getButtonState(),
                        event.getActionButton(), event.getToolType(0), event.getPressure());
    }

    private boolean dispatchNativeMotionToStage(MotionEvent event, boolean generic) {
        boolean compensated = viewportSpec != null && viewportSpec.compensated;
        MotionEvent target;
        if (!generic && missingPrimary(event)) {
            event.getPointerProperties(0, ptrProps[0]);
            event.getPointerCoords(0, ptrCoords[0]);
            target = MotionEvent.obtain(event.getDownTime(), event.getEventTime(), MotionEvent.ACTION_DOWN,
                    1, ptrProps, ptrCoords, event.getMetaState(), MotionEvent.BUTTON_PRIMARY,
                    event.getXPrecision(), event.getYPrecision(), event.getDeviceId(),
                    event.getEdgeFlags(), event.getSource(), event.getFlags());
        } else target = compensated ? MotionEvent.obtain(event) : event;
        try {
            if (compensated) target.transform(inverseViewportMatrix);
            return generic
                    ? callbacks.dispatchExternalGenericMotion(target)
                    : callbacks.dispatchExternalTouch(target);
        } finally {
            if (target != event) target.recycle();
        }
    }

    public void cancelSyntheticInput() {
        pinch.cancel();
        if (!dragging) return;
        dragging = false;
        if (cursorOverlay != null) cursorOverlay.cancelDrag();
        if (attachedStage != null) {
            dispatchTouchEventToStage(activeDragDownTime, SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_CANCEL, 0f, 0f, dragSource, 0, dragDeviceId, 0);
        }
    }

    private void dispatchTouchEventToStage(long downTime, long eventTime, int action,
            float x, float y, int source, int buttonState) {
        dispatchTouchEventToStage(downTime, eventTime, action, x, y, source, buttonState, 0, 0);
    }

    private void dispatchTouchEventToStage(long downTime, long eventTime, int action,
            float x, float y, int source, int buttonState, int deviceId, int metaState) {
        if (privacyEnabled && action != MotionEvent.ACTION_CANCEL) return;
        ptrProps[0].clear();
        ptrProps[0].id = 0;
        ptrProps[0].toolType = source == InputDevice.SOURCE_MOUSE
                ? MotionEvent.TOOL_TYPE_MOUSE : MotionEvent.TOOL_TYPE_FINGER;
        ptrCoords[0].clear();
        ptrCoords[0].x = x;
        ptrCoords[0].y = y;
        ptrCoords[0].pressure = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) ? 0f : 1f;
        ptrCoords[0].size = 1f;
        MotionEvent event = MotionEvent.obtain(
                downTime, eventTime, action, 1, ptrProps, ptrCoords,
                metaState, buttonState, 1f, 1f, deviceId, 0, source, 0);
        try {
            if (callbacks != null) callbacks.dispatchExternalTouch(event);
            else if (attachedStage != null) attachedStage.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }
}
