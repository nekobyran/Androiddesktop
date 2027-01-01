package cn.paperfly.workbench.data;

import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Per-package overrides, independent of saved workspaces and the phone gesture preset. */
public final class TouchScrollPreferences {
    private static final String KEY = "app_touch_scroll";
    private static final int VERSION = 1;
    private final Map<String, Boolean> overrides = new HashMap<>();
    private boolean protectedData;

    public static TouchScrollPreferences load(SharedPreferences prefs) {
        try {
            return new TouchScrollPreferences(prefs.getString(KEY, null));
        } catch (ClassCastException wrongType) {
            return new TouchScrollPreferences("");
        }
    }

    TouchScrollPreferences(String raw) {
        if (raw == null) return; // Pre-v1 installations have no overrides.
        try {
            JSONObject data = new JSONObject(raw);
            if (!Integer.valueOf(VERSION).equals(data.get("version"))) {
                protectedData = true;
                return;
            }
            JSONObject apps = data.getJSONObject("apps");
            for (Iterator<String> keys = apps.keys(); keys.hasNext();) {
                String key = keys.next();
                overrides.put(key, (Boolean) apps.get(key));
            }
        } catch (JSONException | ClassCastException e) {
            overrides.clear();
            protectedData = true;
        }
    }

    public boolean enabled(String pkg) {
        Boolean value = overrides.get(pkg);
        return value != null ? value : byDefault(pkg);
    }

    private static boolean byDefault(String pkg) {
        return "tv.danmaku.bili".equals(pkg) || "tv.danmaku.bilibilihd".equals(pkg);
    }

    public boolean save(SharedPreferences prefs, String pkg, boolean enabled) {
        String raw = update(pkg, enabled);
        if (raw == null) return false;
        prefs.edit().putString(KEY, raw).apply();
        return true;
    }

    /** Honour the current session even when a damaged or newer document must be preserved. */
    String update(String pkg, boolean enabled) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (enabled == byDefault(pkg)) overrides.remove(pkg);
        else overrides.put(pkg, enabled);
        if (protectedData) return null;
        try {
            return new JSONObject().put("version", VERSION).put("apps", new JSONObject(overrides)).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
