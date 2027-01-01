package cn.paperfly.workbench.data;

import android.content.SharedPreferences;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** An independent, versioned preference. Missing in older builds means the original phone route. */
public final class ExternalKeyboardPreferences {
    private static final String KEY = "external_keyboard";
    private static final String PHONE = "1:phone", WINDOW = "1:window";
    private final Consumer<String> write;
    private boolean onPhone = true;
    private boolean protectedData;

    public ExternalKeyboardPreferences(SharedPreferences prefs) {
        this(() -> prefs.getString(KEY, null), value -> prefs.edit().putString(KEY, value).apply());
    }

    ExternalKeyboardPreferences(Supplier<String> read, Consumer<String> write) {
        this.write = write;
        try {
            String value = read.get();
            onPhone = !WINDOW.equals(value);
            protectedData = value != null && !PHONE.equals(value) && !WINDOW.equals(value);
        } catch (RuntimeException unreadable) {
            protectedData = true;
        }
    }

    public boolean onPhone() { return onPhone; }

    public boolean select(boolean phone) {
        onPhone = phone;
        if (protectedData) return false;
        try {
            write.accept(phone ? PHONE : WINDOW);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
