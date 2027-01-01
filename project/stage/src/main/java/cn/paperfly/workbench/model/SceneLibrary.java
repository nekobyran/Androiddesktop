package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Separate from app combinations. Active scene membership is bound to current card IDs only. */
public final class SceneLibrary {
    public static final SceneLibrary EMPTY = new SceneLibrary(Collections.emptyList(), null, Collections.emptyMap());
    public final List<ScenePreset> saved;
    public final ScenePreset active;
    public final Map<String,CropRegion> crops;

    public SceneLibrary(List<ScenePreset> saved, ScenePreset active, Map<String,CropRegion> crops) {
        HashSet<String> ids = new HashSet<>();
        for (ScenePreset scene : saved)
            if (!ids.add(scene.id) || "game".equals(scene.id) || "video".equals(scene.id))
                throw new IllegalArgumentException("Invalid scene ID");
        if (active != null && active.cards.isEmpty()) throw new IllegalArgumentException("Unbound active scene");
        for (Map.Entry<String,CropRegion> entry : crops.entrySet())
            if (entry.getKey().trim().isEmpty() || entry.getValue() == null)
                throw new IllegalArgumentException("Invalid scene crop");
        this.saved = Collections.unmodifiableList(new ArrayList<>(saved));
        this.active = active;
        this.crops = Collections.unmodifiableMap(new LinkedHashMap<>(crops));
    }

    public SceneLibrary withActive(ScenePreset scene) {
        return active == scene ? this : new SceneLibrary(saved, scene, crops);
    }

    public SceneLibrary add(ScenePreset preset) {
        List<ScenePreset> next = new ArrayList<>(saved);
        next.add(preset);
        return new SceneLibrary(next, active, crops);
    }

    public SceneLibrary remove(String id) {
        List<ScenePreset> next = new ArrayList<>(saved);
        next.removeIf(scene -> scene.id.equals(id));
        if (next.size() == saved.size()) return this;
        Map<String,CropRegion> retained = new LinkedHashMap<>(crops);
        retained.keySet().removeIf(key -> key.startsWith(prefix(id)));
        return new SceneLibrary(next, active != null && active.id.equals(id) ? null : active, retained);
    }

    private static String prefix(String id) { return id.length() + ":" + id + ":"; }

    public String cropKey(String component, int user, int orientation) {
        return prefix(active == null ? "" : active.id) + orientation + ":" + user + ":" + component;
    }

    public SceneLibrary crop(String key, CropRegion region) {
        Map<String,CropRegion> next = new LinkedHashMap<>(crops);
        if (region == null) next.remove(key);
        else next.put(key, region);
        return new SceneLibrary(saved, active, next);
    }

    public SceneLibrary forDraft(WorkspaceDefinition draft) {
        if (active == null) return this;
        for (WorkspaceCard member : active.cards) {
            boolean present = false;
            for (WorkspaceCard card : draft.cards)
                if (card.id.equals(member.id)) { present = true; break; }
            if (!present) return withActive(null);
        }
        return this;
    }
}
