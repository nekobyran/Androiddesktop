package cn.paperfly.workbench.data;

import android.content.SharedPreferences;
import cn.paperfly.workbench.model.OutputChoice;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Confirmed output choices in external_display_prefs, independent of workspace drafts and presets. */
public final class OutputPreferences {
    private static final String KEY = "output_choices";
    private static final int VERSION = 1;
    static final int MAX_PROFILES = 16;

    private final Supplier<String> read;
    private final Consumer<String> write;
    private final LinkedHashMap<UUID, OutputChoice> profiles = new LinkedHashMap<>();
    private boolean loaded, protectedData;

    public OutputPreferences(SharedPreferences prefs) {
        this(() -> prefs.getString(KEY, null), value -> prefs.edit().putString(KEY, value).apply());
    }

    OutputPreferences(Supplier<String> read, Consumer<String> write) {
        this.read = read;
        this.write = write;
    }

    /** A missing value means this monitor still needs its first confirmation. */
    public OutputChoice get(UUID key) {
        load();
        return profiles.get(key);
    }

    /** Keep the session choice even if writing is unavailable. Never replace an unknown schema. */
    public boolean set(UUID key, OutputChoice choice) {
        if (choice.kind == OutputChoice.Kind.ECO) return false;
        load();
        profiles.remove(key);
        profiles.put(key, choice);
        if (profiles.size() > MAX_PROFILES) profiles.remove(profiles.keySet().iterator().next());
        if (protectedData) return false;
        try {
            JSONArray items = new JSONArray();
            for (Map.Entry<UUID, OutputChoice> entry : profiles.entrySet()) {
                OutputChoice value = entry.getValue();
                JSONObject item = new JSONObject().put("key", entry.getKey().toString())
                        .put("kind", value.kind.name());
                if (value.kind == OutputChoice.Kind.MANUAL) {
                    item.put("width", value.width).put("height", value.height)
                            .put("hz", value.refreshRate);
                }
                items.put(item);
            }
            write.accept(new JSONObject().put("version", VERSION).put("profiles", items).toString());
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
            if (raw == null) return; // No output key in previous versions.
            JSONTokener input = new JSONTokener(raw);
            JSONObject root = (JSONObject) input.nextValue();
            if (input.nextClean() != 0 || !Integer.valueOf(VERSION).equals(root.get("version"))) {
                protectedData = true;
                return;
            }
            JSONArray items = root.getJSONArray("profiles");
            if (items.length() > MAX_PROFILES) throw new JSONException("Too many output profiles");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String id = item.getString("key");
                UUID key = UUID.fromString(id);
                if (!key.toString().equals(id) || profiles.containsKey(key)) {
                    throw new JSONException("Invalid output profile key");
                }
                profiles.put(key, decode(item));
            }
        } catch (JSONException | RuntimeException damaged) {
            profiles.clear();
            protectedData = true;
        }
    }

    private static OutputChoice decode(JSONObject item) throws JSONException {
        switch (OutputChoice.Kind.valueOf(item.getString("kind"))) {
            case AUTO: return OutputChoice.AUTO;
            case HIGH_REFRESH: return OutputChoice.HIGH_REFRESH;
            case SYSTEM: return OutputChoice.SYSTEM;
            case MANUAL:
                return OutputChoice.manual((Integer) item.get("width"), (Integer) item.get("height"),
                        ((Number) item.get("hz")).floatValue());
            default: throw new JSONException("Unknown output choice");
        }
    }
}
