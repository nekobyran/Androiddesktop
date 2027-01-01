package cn.paperfly.workbench.external;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

/**
 * Bridges local companion virtual keys and IME text (ASCII + Chinese/Unicode) into the
 * focused live app window on the external monitor.
 */
public final class ExternalInputRelay {
    public interface KeySender {
        void focusTarget();
        int currentTargetDisplayId();
        boolean sendKeyEvent(int targetDisplayId, KeyEvent event);
    }

    private static final long CLIPBOARD_RESTORE_DELAY_MS = 480L;
    private static final String RELAY_LABEL_PREFIX = "workbench_relay_";

    private final Context context;
    private final KeySender sender;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final KeyCharacterMap keyMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
    private Runnable pendingRestore;
    private Runnable pendingEnter;
    private ClipData originalClipboard;
    private boolean hasSavedClipboard;
    private String lastRelayLabel;
    private long relaySeq;

    public ExternalInputRelay(Context context, KeySender sender) {
        this.context = context.getApplicationContext();
        this.sender = sender;
    }

    public void sendVirtualKey(int keyCode, int metaState) {
        if (keyCode <= 0 || sender == null) return;
        sender.focusTarget();
        sendVirtualKeyToDisplay(sender.currentTargetDisplayId(), keyCode, metaState);
    }

    private void sendVirtualKeyToDisplay(int targetDisplayId, int keyCode, int metaState) {
        if (keyCode <= 0 || sender == null || targetDisplayId <= 0) return;
        long now = SystemClock.uptimeMillis();
        boolean ctrl = (metaState & ExternalInputCodec.META_CTRL_ON) != 0;
        boolean alt = (metaState & ExternalInputCodec.META_ALT_ON) != 0;
        boolean shift = (metaState & ExternalInputCodec.META_SHIFT_ON) != 0;

        int androidMeta = 0;
        if (ctrl) androidMeta |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        if (alt) androidMeta |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        if (shift) androidMeta |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;

        if (ctrl) sendSingle(targetDisplayId, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
        if (alt) sendSingle(targetDisplayId, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON);
        if (shift) sendSingle(targetDisplayId, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

        sendSingle(targetDisplayId, now, KeyEvent.ACTION_DOWN, keyCode, androidMeta);
        sendSingle(targetDisplayId, now, KeyEvent.ACTION_UP, keyCode, androidMeta);

        if (shift) sendSingle(targetDisplayId, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0);
        if (alt) sendSingle(targetDisplayId, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ALT_LEFT, 0);
        if (ctrl) sendSingle(targetDisplayId, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0);
    }

    public void relayText(String text, boolean appendEnter) {
        if (sender == null) return;
        ExternalInputCodec.RelayStrategy strategy = ExternalInputCodec.classifyRelayText(text);
        if (strategy == ExternalInputCodec.RelayStrategy.EMPTY) {
            if (appendEnter) sendVirtualKey(KeyEvent.KEYCODE_ENTER, 0);
            return;
        }
        sender.focusTarget();
        int targetDisplayId = sender.currentTargetDisplayId();
        if (targetDisplayId <= 0) return;
        if (strategy == ExternalInputCodec.RelayStrategy.DIRECT_ASCII_KEYS) {
            KeyEvent[] events = keyMap.getEvents(text.toCharArray());
            if (events != null && events.length > 0) {
                for (KeyEvent event : events) {
                    sender.sendKeyEvent(targetDisplayId, event);
                }
                if (appendEnter) sendVirtualKeyToDisplay(targetDisplayId, KeyEvent.KEYCODE_ENTER, 0);
                return;
            }
        }
        // Chinese / Unicode / emoji / long text: temporary clipboard paste via Ctrl+V,
        // preserving the user's true original clipboard across bursts and clearing if initially empty.
        relayViaClipboard(targetDisplayId, text, appendEnter);
    }

    private void relayViaClipboard(int targetDisplayId, String text, boolean appendEnter) {
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        if (pendingRestore != null) {
            main.removeCallbacks(pendingRestore);
            pendingRestore = null;
        }
        if (!hasSavedClipboard) {
            originalClipboard = clipboard.hasPrimaryClip() ? clipboard.getPrimaryClip() : null;
            hasSavedClipboard = true;
        }
        final String tokenLabel = RELAY_LABEL_PREFIX + (++relaySeq);
        lastRelayLabel = tokenLabel;
        clipboard.setPrimaryClip(ClipData.newPlainText(tokenLabel, text));
        sendVirtualKeyToDisplay(targetDisplayId, KeyEvent.KEYCODE_V, ExternalInputCodec.META_CTRL_ON);
        cancelPendingEnter();
        if (appendEnter) {
            pendingEnter = () -> {
                pendingEnter = null;
                if (sender != null && sender.currentTargetDisplayId() == targetDisplayId) {
                    sendVirtualKeyToDisplay(targetDisplayId, KeyEvent.KEYCODE_ENTER, 0);
                }
            };
            main.postDelayed(pendingEnter, 80L);
        }
        pendingRestore = () -> {
            pendingRestore = null;
            ClipData toRestore = originalClipboard;
            String expectedLabel = lastRelayLabel;
            originalClipboard = null;
            hasSavedClipboard = false;
            lastRelayLabel = null;
            try {
                ClipDescription currentDesc = clipboard.getPrimaryClipDescription();
                CharSequence currentLabel = currentDesc == null ? null : currentDesc.getLabel();
                // Do not overwrite if the user copied something new while the relay timer was pending.
                if (expectedLabel != null && currentLabel != null && expectedLabel.contentEquals(currentLabel)) {
                    if (toRestore != null) clipboard.setPrimaryClip(toRestore);
                    else clipboard.clearPrimaryClip();
                }
            } catch (RuntimeException ignored) {}
        };
        main.postDelayed(pendingRestore, CLIPBOARD_RESTORE_DELAY_MS);
    }

    private void sendSingle(int targetDisplayId, long downTime, int action, int keyCode, int metaState) {
        KeyEvent event = new KeyEvent(downTime, SystemClock.uptimeMillis(), action, keyCode, 0,
                metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        sender.sendKeyEvent(targetDisplayId, event);
    }

    public void cancelPendingEnter() {
        if (pendingEnter != null) {
            main.removeCallbacks(pendingEnter);
            pendingEnter = null;
        }
    }

    public void close() {
        cancelPendingEnter();
        if (pendingRestore != null) {
            main.removeCallbacks(pendingRestore);
            pendingRestore = null;
        }
        originalClipboard = null;
        hasSavedClipboard = false;
        lastRelayLabel = null;
    }
}
