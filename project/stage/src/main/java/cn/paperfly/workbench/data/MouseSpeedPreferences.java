package cn.paperfly.workbench.data;

import android.content.SharedPreferences;
import cn.paperfly.workbench.model.MouseSpeed;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Independent versioned setting in external_display_prefs, shared across monitors. */
public final class MouseSpeedPreferences {
    private static final String KEY = "mouse_speed";
    private static final String VERSION = "1:";
    private final Consumer<String> write;
    private boolean protectedData;
    private int percent = MouseSpeed.DEFAULT;

    public MouseSpeedPreferences(SharedPreferences prefs) {
        this(() -> prefs.getString(KEY, null), value -> prefs.edit().putString(KEY, value).apply());
    }

    MouseSpeedPreferences(Supplier<String> read, Consumer<String> write) {
        this.write = write;
        try {
            String raw = read.get();
            // Legacy installations only have touchpad_sensitivity. Leave that setting untouched.
            if (raw == null) return;
            if (raw.startsWith(VERSION)) {
                int saved = Integer.parseInt(raw.substring(VERSION.length()));
                if (MouseSpeed.valid(saved) && raw.equals(VERSION + saved)) {
                    percent = saved;
                    return;
                }
            }
        } catch (RuntimeException unreadable) {
            // Wrong type, malformed number or unavailable storage.
        }
        protectedData = true;
    }

    public int percent() { return percent; }

    public boolean select(int value) {
        if (!MouseSpeed.valid(value)) return false;
        percent = value;
        if (protectedData) return false;
        try {
            write.accept(VERSION + value);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
