package cn.paperfly.workbench;

import android.view.InputDevice;
import android.view.KeyEvent;

/** Cold-path check only. Some receivers report NON_ALPHABETIC even with a letter row. */
final class PhysicalKeyboard {
    private PhysicalKeyboard() {}

    static boolean hasLetters(InputDevice device) {
        if (device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true;
        if (!device.supportsSource(InputDevice.SOURCE_KEYBOARD)) return false;
        boolean[] keys = device.hasKeys(KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_Z);
        return keys[0] && keys[1] && keys[2];
    }
}
