package cn.paperfly.workbench.external;

import android.content.Context;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import cn.paperfly.workbench.WindowCompat;

/** Binds only the two workbench-owned search fields for the lifetime of the visible picker. */
final class PickerSearchInput implements TextWatcher {
    final EditText phone;
    final EditText monitor;
    private final Runnable focusPhone;
    private boolean awaitingHost;
    private int keyboardRequest;

    PickerSearchInput(Context context, EditText target, Runnable showTouchpad, Runnable focusHost) {
        monitor = target;
        phone = new EditText(context) {
            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if (focused && awaitingHost) {
                    awaitingHost = false;
                    if (hasFocus() && isShown()) requestPhoneKeyboard();
                }
            }
        };
        phone.setOnApplyWindowInsetsListener((v, insets) -> {
            // Even a brief successful show ends the attempt. Back must not reopen it.
            if (WindowCompat.isImeVisible(insets)) keyboardRequest++;
            return v.onApplyWindowInsets(insets);
        });
        phone.setSingleLine();
        phone.setHint("搜索应用、拼音");
        phone.setTextSize(15);
        phone.setSaveEnabled(false);
        phone.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        phone.setText(monitor.getText().toString());
        phone.setSelection(phone.length());
        phone.addTextChangedListener(this);
        monitor.addTextChangedListener(this);
        focusPhone = () -> {
            if (!monitor.isShown() || !phone.isAttachedToWindow()) return;
            showTouchpad.run();
            // A real pointer can give the Presentation window focus. View.requestFocus()
            // alone only moves the cursor inside the phone's inactive view hierarchy.
            boolean alreadyFocused = phone.hasFocus();
            if (!alreadyFocused && !phone.requestFocus()) return;
            awaitingHost = !phone.hasWindowFocus();
            focusHost.run();
            if (!awaitingHost && alreadyFocused) requestPhoneKeyboard();
            int start = monitor.getSelectionStart(), end = monitor.getSelectionEnd();
            if (start >= 0 && end >= 0 && Math.max(start, end) <= phone.length()) phone.setSelection(start, end);
        };
        monitor.setOnClickListener(v -> {
            // Wait for the original tap to position the cursor before copying the selection.
            monitor.removeCallbacks(focusPhone);
            monitor.postOnAnimation(focusPhone);
        });
    }

    void editorFocusChanged(boolean focused) {
        if (focused) requestPhoneKeyboard();
        else {
            awaitingHost = false;
            keyboardRequest++;
        }
    }

    private void requestPhoneKeyboard() {
        int ticket = ++keyboardRequest;
        phone.postOnAnimation(() -> phone.post(() -> requestPhoneKeyboard(ticket, true)));
    }

    private void requestPhoneKeyboard(int ticket, boolean first) {
        if (ticket != keyboardRequest || !phone.hasFocus() || !phone.isShown() || !phone.isAttachedToWindow()
                || !monitor.isShown() || !phone.hasWindowFocus()) return;
        InputMethodManager imm = phone.getContext().getSystemService(InputMethodManager.class);
        if (imm == null) return;
        boolean visible = WindowCompat.isImeVisible(phone.getRootWindowInsets(), phone);
        if (visible && imm.isActive(phone)) return;
        if (!first && !imm.isActive(phone)) imm.restartInput(phone);
        imm.showSoftInput(phone, 0);
        // True from showSoftInput only acknowledges submission. Check the visible
        // result once and only for the still-active search field.
        if (first) phone.postDelayed(() -> requestPhoneKeyboard(ticket, false), 200L);
    }

    // The host clears ALT_FOCUSABLE_IM on focus. Ask after that frame's window update.
    static void showKeyboard(EditText field) {
        field.postOnAnimation(() -> field.post(() -> requestKeyboard(field, true)));
    }

    private static void requestKeyboard(EditText field, boolean allowRetry) {
        if (!field.hasFocus() || !field.isShown() || !field.isAttachedToWindow()) return;
        InputMethodManager imm = field.getContext().getSystemService(InputMethodManager.class);
        if (imm == null) return;
        if (field.hasWindowFocus()) {
            if (!allowRetry && !imm.isActive(field)) imm.restartInput(field);
            if (imm.showSoftInput(field, 0)) return;
        }
        // The external app can still own input during the first relayout. Retry once,
        // and only while this editor is still the user's visible input target.
        if (allowRetry) field.postDelayed(() -> requestKeyboard(field, false), 100L);
    }

    @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
    @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}

    @Override public void afterTextChanged(Editable text) {
        EditText other = text == phone.getText() ? monitor : phone;
        // Leave composing spans and IME state on the field that owns the edit.
        if (TextUtils.equals(text, other.getText())) return;
        other.setText(text.toString());
        other.setSelection(other.length());
    }

    void detach() {
        keyboardRequest++;
        awaitingHost = false;
        monitor.removeCallbacks(focusPhone);
        monitor.setOnClickListener(null);
        monitor.removeTextChangedListener(this);
        phone.removeTextChangedListener(this);
    }
}
