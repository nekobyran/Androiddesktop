package cn.paperfly.workbench.data;

import android.content.SharedPreferences;
import cn.paperfly.workbench.model.WindowPreferences;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Per-app custom DPI overrides for external projection, independent of workspace combinations. */
public final class ExternalAppDpiPreferences {
    public static final int UNSET = 0;
    public static final int MIN_DPI = 100;
    public static final int MAX_DPI = 640;

    public static final String PREF_KEY = "app_custom_dpi";
    private static final int VERSION = 1;

    private final Supplier<String> read;
    private final Consumer<String> write;
    private final LinkedHashMap<WindowPreferences.AppKey, Integer> persisted = new LinkedHashMap<>();
    private final LinkedHashMap<WindowPreferences.AppKey, Integer> sessionOverrides = new LinkedHashMap<>();
    private boolean loaded;
    private boolean protectedData;

    public ExternalAppDpiPreferences(SharedPreferences prefs) {
        this(() -> prefs.getString(PREF_KEY, null), value -> prefs.edit().putString(PREF_KEY, value).apply());
    }

    ExternalAppDpiPreferences(Supplier<String> read, Consumer<String> write) {
        this.read = read;
        this.write = write;
    }

    public static boolean isValidDpi(int dpi) {
        return dpi >= MIN_DPI && dpi <= MAX_DPI;
    }

    /** Returns the effective DPI in [100, 640], or UNSET (0) when following automatic scaling. */
    public int get(WindowPreferences.AppKey key) {
        if (key == null) return UNSET;
        load();
        if (sessionOverrides.containsKey(key)) return sessionOverrides.get(key);
        Integer value = persisted.get(key);
        return value == null ? UNSET : value;
    }

    /**
     * Saves or clears (when dpi == UNSET) a per-app external DPI override.
     * Keeps the session choice in memory even when damaged/newer disk data must be preserved or
     * when the commit callback throws, without leaking failed edits into later saves of other apps.
     */
    public boolean set(WindowPreferences.AppKey key, int dpi) {
        return set(key, dpi, write);
    }

    public boolean set(WindowPreferences.AppKey key, int dpi, Consumer<String> commit) {
        if (key == null) return false;
        if (dpi != UNSET && !isValidDpi(dpi)) throw new IllegalArgumentException("Invalid app DPI");
        load();
        sessionOverrides.put(key, dpi);
        if (protectedData) return false;
        LinkedHashMap<WindowPreferences.AppKey, Integer> candidate = new LinkedHashMap<>(persisted);
        if (dpi == UNSET) candidate.remove(key);
        else candidate.put(key, dpi);
        try {
            JSONArray items = new JSONArray();
            for (Map.Entry<WindowPreferences.AppKey, Integer> entry : candidate.entrySet()) {
                WindowPreferences.AppKey app = entry.getKey();
                items.put(new JSONObject()
                        .put("package", app.packageName())
                        .put("userId", app.userId())
                        .put("dpi", entry.getValue()));
            }
            commit.accept(new JSONObject().put("version", VERSION).put("apps", items).toString());
            if (dpi == UNSET) persisted.remove(key);
            else persisted.put(key, dpi);
            sessionOverrides.remove(key);
            return true;
        } catch (JSONException | RuntimeException failed) {
            return false;
        }
    }

    private void load() {
        if (loaded) return;
        loaded = true;
        try {
            String raw = read.get();
            if (raw == null) return; // Pre-v1 installations have no custom DPI overrides.
            JSONTokener input = new JSONTokener(raw);
            Object parsed = input.nextValue();
            if (!(parsed instanceof JSONObject root) || input.nextClean() != 0
                    || !Integer.valueOf(VERSION).equals(root.get("version"))) {
                protectedData = true;
                return;
            }
            JSONArray items = root.getJSONArray("apps");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                Object rawPkg = item.get("package");
                Object rawUser = item.get("userId");
                Object rawDpi = item.get("dpi");
                if (!(rawPkg instanceof String pkg) || !(rawUser instanceof Integer userId)
                        || !(rawDpi instanceof Integer dpi) || !isValidDpi(dpi)) {
                    throw new JSONException("Invalid app DPI entry");
                }
                WindowPreferences.AppKey key = new WindowPreferences.AppKey(pkg, userId);
                if (persisted.containsKey(key)) throw new JSONException("Duplicate app DPI entry");
                persisted.put(key, dpi);
            }
        } catch (JSONException | RuntimeException damaged) {
            persisted.clear();
            protectedData = true;
        }
    }
}
