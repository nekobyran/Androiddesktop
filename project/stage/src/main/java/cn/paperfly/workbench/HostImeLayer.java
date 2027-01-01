package cn.paperfly.workbench;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;

/** Gives fallback IME a host layer. This child has no editor and cannot receive touch. */
final class HostImeLayer implements AutoCloseable {
    private static final int LAYER_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
    private static final long REBIND_TIMEOUT_MS = 1200;
    private static final long HIDE_PENDING_MS = 1000;
    private final View decor, anchor;
    private final WindowManager manager;
    private boolean closed, attached, requested, visible, hiding, hideCommitted;
    private final Runnable attach = this::attach;
    private Runnable afterRebind;
    private java.util.function.BooleanSupplier showOnPhone, hideCheck;
    private final Runnable requestShow = this::showPhoneIme;
    private final Runnable requestHide = this::hidePhoneIme;
    private final Runnable clearHidePending = () -> hideCommitted = false;
    private final Runnable finish = this::finishRebind;

    HostImeLayer(Activity activity, Runnable onImeShown) {
        decor = activity.getWindow().getDecorView();
        manager = activity.getWindowManager();
        anchor = new View(activity) {
            @Override public void onWindowFocusChanged(boolean hasFocus) {
                super.onWindowFocusChanged(hasFocus);
                if (hasFocus && afterRebind != null) {
                    postOnAnimation(showOnPhone != null ? requestShow : (hiding ? requestHide : finish));
                }
            }
        };
        anchor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        anchor.setOnApplyWindowInsetsListener((v, insets) -> {
            boolean shown = WindowCompat.isImeVisible(insets);
            if (!shown && hideCommitted) {
                hideCommitted = false;
                anchor.removeCallbacks(clearHidePending);
            }
            if (shown && !visible) onImeShown.run();
            // A successful recovery leaves this child controlling fallback IME insets.
            // Release its show request when the IME dismisses itself.
            if (requested && visible && !shown && android.os.Build.VERSION.SDK_INT >= 30) {
                requested = false;
                android.view.WindowInsetsController controller = v.getWindowInsetsController();
                if (controller != null) controller.hide(WindowInsets.Type.ime());
            }
            visible = shown;
            return insets;
        });
        decor.post(attach);
    }

    private void attach() {
        if (closed || attached || decor.getWindowToken() == null) return;
        // In steady state both flags make this child a layering target only.
        // The actual host remains focusable + ALT_FOCUSABLE_IM for physical navigation.
        // Without an eligible child, fallback IME can stay parented to the hidden home Activity.
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(1, 1,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                LAYER_FLAGS | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        params.token = decor.getWindowToken();
        params.gravity = Gravity.TOP | Gravity.START;
        params.setTitle("Workbench IME layer");
        manager.addView(anchor, params);
        attached = true;
    }

    // Background probe only. A mouse's media keys do not make it a text keyboard.
    static boolean allowSoftKeyboard(Activity host) {
        try {
            android.hardware.input.InputManager inputs = host.getSystemService(android.hardware.input.InputManager.class);
            if (inputs == null) return false;
            for (int id : inputs.getInputDeviceIds()) {
                android.view.InputDevice d = inputs.getInputDevice(id);
                if (d == null || d.isVirtual() || !d.isEnabled()
                        || !PhysicalKeyboard.hasLetters(d)) continue;
                if (d.isExternal() || host.getResources().getConfiguration().hardKeyboardHidden
                        == Configuration.HARDKEYBOARDHIDDEN_NO) {
                    return android.provider.Settings.Secure.getInt(host.getContentResolver(),
                            "show_ime_with_hard_keyboard", 0) != 0;
                }
            }
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    boolean rebinding() { return afterRebind != null; }

    boolean hidePending() { return hideCommitted && visible; }

    // A fallback IME can keep the old cutout offset, clipping its edge after rotation.
    boolean needsRotationRefresh(int orientation) {
        if (orientation == Configuration.ORIENTATION_UNDEFINED || decor.getWidth() == 0
                || (orientation == Configuration.ORIENTATION_PORTRAIT) == (decor.getHeight() > decor.getWidth()))
            return false;
        WindowInsets insets = decor.getRootWindowInsets();
        return WindowCompat.isImeVisible(insets) && insets.getDisplayCutout() != null;
    }

    // A focused editor can keep its old IME token across a display policy change. Briefly
    // make the existing non-touchable child a non-editor target so Android drops that binding.
    boolean rebind(Runnable restoreFocus) {
        return rebind(null, restoreFocus);
    }

    boolean rebind(java.util.function.BooleanSupplier show, Runnable restoreFocus) {
        if (closed || !attached || !anchor.isAttachedToWindow() || afterRebind != null) return false;
        afterRebind = restoreFocus;
        showOnPhone = show;
        hiding = false;
        setRebinding(true);
        // Some ROMs never deliver window focus. Never leave the child focusable.
        anchor.postDelayed(finish, REBIND_TIMEOUT_MS);
        return true;
    }

    // Dismisses fallback phone IME when the user taps outside all external app windows.
    boolean dismissPhoneIme(java.util.function.BooleanSupplier shouldHide, Runnable afterDismiss) {
        if (closed || !attached || !anchor.isAttachedToWindow() || afterRebind != null) return false;
        afterRebind = afterDismiss != null ? afterDismiss : () -> {};
        showOnPhone = null;
        hideCheck = shouldHide;
        hiding = true;
        setRebinding(true);
        anchor.postDelayed(finish, REBIND_TIMEOUT_MS);
        return true;
    }

    private void hidePhoneIme() {
        if (!hiding || afterRebind == null) return;
        hiding = false;
        java.util.function.BooleanSupplier check = hideCheck;
        hideCheck = null;
        if ((check != null && !check.getAsBoolean()) || !anchor.hasWindowFocus()) {
            finishRebind();
            return;
        }
        requested = false;
        hideCommitted = true;
        anchor.removeCallbacks(clearHidePending);
        anchor.postDelayed(clearHidePending, HIDE_PENDING_MS);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController controller = anchor.getWindowInsetsController();
            if (controller != null) controller.hide(WindowInsets.Type.ime());
        } else {
            android.view.inputmethod.InputMethodManager imm =
                    anchor.getContext().getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(anchor.getWindowToken(), 0);
        }
        anchor.postOnAnimation(finish);
    }

    // Let the phone control IME visibility for one frame, then return the input connection
    // to the actual editor. The anchor never accepts text or forwards a second click.
    private void showPhoneIme() {
        if (showOnPhone == null || afterRebind == null) return;
        if (!showOnPhone.getAsBoolean()) {
            finishRebind();
            return;
        }
        showOnPhone = null;
        hideCommitted = false;
        anchor.removeCallbacks(clearHidePending);
        if (android.os.Build.VERSION.SDK_INT >= 30 && anchor.hasWindowFocus()) {
            android.view.WindowInsetsController controller = anchor.getWindowInsetsController();
            if (controller != null) {
                requested = true;
                controller.show(WindowInsets.Type.ime());
            }
        }
        anchor.postOnAnimation(finish);
    }

    private void setRebinding(boolean rebinding) {
        WindowManager.LayoutParams params = (WindowManager.LayoutParams) anchor.getLayoutParams();
        params.flags = rebinding ? params.flags & ~LAYER_FLAGS : params.flags | LAYER_FLAGS;
        params.softInputMode = !rebinding ? WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
                : showOnPhone != null ? WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        manager.updateViewLayout(anchor, params);
    }

    void cancelRebind() {
        if (afterRebind == null) return;
        afterRebind = null;
        showOnPhone = null;
        hideCheck = null;
        hiding = false;
        anchor.removeCallbacks(requestShow);
        anchor.removeCallbacks(requestHide);
        anchor.removeCallbacks(finish);
        if (anchor.isAttachedToWindow()) setRebinding(false);
    }

    private void finishRebind() {
        Runnable callback = afterRebind;
        if (callback == null) return;
        cancelRebind();
        callback.run();
    }

    @Override public void close() {
        closed = true;
        showOnPhone = null;
        hideCheck = null;
        hiding = false;
        hideCommitted = false;
        afterRebind = null;
        anchor.removeCallbacks(requestShow);
        anchor.removeCallbacks(requestHide);
        anchor.removeCallbacks(clearHidePending);
        anchor.removeCallbacks(finish);
        decor.removeCallbacks(attach);
        if (attached) { manager.removeViewImmediate(anchor); attached = false; }
    }
}
