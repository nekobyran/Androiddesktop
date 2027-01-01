package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Global user preferences for Multitask (Parallel) tiling presets and per-preset divider ratios. */
public final class ParallelLayoutPreferences {
    public static final int AXIS_COUNT = 5;
    public static final float MIN_FRACTION = 0.28f;
    public static final float MAX_FRACTION = 0.72f;
    public static final float TRI_MIN = 0.18f;
    public static final float TRI_MAX = 0.82f;
    public static final float TRI_FIRST_MAX = 0.56f;
    public static final float TRI_SECOND_MIN_FLOOR = 0.36f;
    public static final float FRACTION_EPSILON = 1e-4f;

    public static final ParallelLayoutPreferences DEFAULT =
            new ParallelLayoutPreferences(Collections.emptyMap(), Collections.emptyMap());

    public final Map<Integer, String> presets;
    public final Map<String, List<Float>> fractions;

    public ParallelLayoutPreferences(Map<Integer, String> presets, Map<String, List<Float>> fractions) {
        if (presets == null || fractions == null) {
            throw new IllegalArgumentException("Invalid parallel layout preferences");
        }
        Map<Integer, String> validatedPresets = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> entry : presets.entrySet()) {
            Integer count = entry.getKey();
            String presetName = entry.getValue();
            if (count == null || count < 2 || count > 4) {
                throw new IllegalArgumentException("Invalid parallel tile count");
            }
            if (tileCountForPreset(presetName) != count) {
                throw new IllegalArgumentException("Invalid parallel preset for tile count");
            }
            validatedPresets.put(count, presetName);
        }
        Map<String, List<Float>> validatedFractions = new LinkedHashMap<>();
        for (Map.Entry<String, List<Float>> entry : fractions.entrySet()) {
            String presetName = entry.getKey();
            List<Float> raw = entry.getValue();
            if (tileCountForPreset(presetName) < 2 || raw == null || raw.size() != AXIS_COUNT) {
                throw new IllegalArgumentException("Invalid parallel fraction entry");
            }
            float[] values = new float[AXIS_COUNT];
            for (int i = 0; i < AXIS_COUNT; i++) {
                Float v = raw.get(i);
                if (v == null || !Float.isFinite(v)) {
                    throw new IllegalArgumentException("Invalid parallel fraction value");
                }
                values[i] = v;
            }
            validateFractions(presetName, values);
            if (!isDefaultFractions(presetName, values)) {
                List<Float> copy = new ArrayList<>(AXIS_COUNT);
                for (float v : values) copy.add(v);
                validatedFractions.put(presetName, Collections.unmodifiableList(copy));
            }
        }
        this.presets = Collections.unmodifiableMap(validatedPresets);
        this.fractions = Collections.unmodifiableMap(validatedFractions);
    }

    public static ParallelLayoutPreferences fromLegacyPresets(Map<Integer, String> rawPresets) {
        if (rawPresets == null || rawPresets.isEmpty()) return DEFAULT;
        Map<Integer, String> valid = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> entry : rawPresets.entrySet()) {
            Integer count = entry.getKey();
            String name = entry.getValue();
            if (count != null && count >= 2 && count <= 4 && tileCountForPreset(name) == count) {
                valid.put(count, name);
            }
        }
        return valid.isEmpty() ? DEFAULT : new ParallelLayoutPreferences(valid, Collections.emptyMap());
    }

    public static int tileCountForPreset(String presetName) {
        if (presetName == null) return -1;
        switch (presetName) {
            case "PAIR_LEFT_RIGHT":
            case "PAIR_TOP_BOTTOM":
                return 2;
            case "THREE_LEFT_MAIN":
            case "THREE_RIGHT_MAIN":
            case "THREE_TOP_MAIN":
            case "THREE_BOTTOM_MAIN":
            case "THREE_COLUMNS":
                return 3;
            case "FOUR_GRID":
            case "FOUR_TOP_THREE":
            case "FOUR_BOTTOM_THREE":
            case "FOUR_LEFT_MAIN":
            case "FOUR_RIGHT_MAIN":
                return 4;
            default:
                return -1;
        }
    }

    public static boolean usesTriColumns(String presetName) {
        return "THREE_COLUMNS".equals(presetName)
                || "FOUR_TOP_THREE".equals(presetName)
                || "FOUR_BOTTOM_THREE".equals(presetName);
    }

    public static boolean usesTriRows(String presetName) {
        return "FOUR_LEFT_MAIN".equals(presetName) || "FOUR_RIGHT_MAIN".equals(presetName);
    }

    public static float[] defaultFractions(String presetName) {
        if (tileCountForPreset(presetName) < 2) {
            throw new IllegalArgumentException("Unknown parallel preset");
        }
        boolean triCols = usesTriColumns(presetName);
        boolean triRows = usesTriRows(presetName);
        return new float[]{
                triCols ? 1f / 3f : 0.5f,
                triRows ? 1f / 3f : 0.5f,
                triRows ? 1f / 3f : 0.5f,
                2f / 3f,
                2f / 3f
        };
    }

    private static void validateFractions(String presetName, float[] values) {
        boolean triCols = usesTriColumns(presetName);
        boolean triRows = usesTriRows(presetName);
        checkRange(values[0], triCols ? TRI_MIN : MIN_FRACTION, triCols ? TRI_FIRST_MAX : MAX_FRACTION);
        if ("FOUR_RIGHT_MAIN".equals(presetName)) {
            checkRange(values[1], TRI_MIN, TRI_FIRST_MAX);
        } else {
            checkRange(values[1], MIN_FRACTION, MAX_FRACTION);
        }
        if ("FOUR_LEFT_MAIN".equals(presetName)) {
            checkRange(values[2], TRI_MIN, TRI_FIRST_MAX);
        } else {
            checkRange(values[2], MIN_FRACTION, MAX_FRACTION);
        }
        if (triCols) {
            float minSecond = Math.min(TRI_MAX, Math.max(values[0] + TRI_MIN, TRI_SECOND_MIN_FLOOR));
            checkRange(values[3], minSecond, TRI_MAX);
        } else {
            checkRange(values[3], TRI_MIN, TRI_MAX);
        }
        if (triRows) {
            float firstRow = "FOUR_LEFT_MAIN".equals(presetName) ? values[2] : values[1];
            float minSecond = Math.min(TRI_MAX, Math.max(firstRow + TRI_MIN, TRI_SECOND_MIN_FLOOR));
            checkRange(values[4], minSecond, TRI_MAX);
        } else {
            checkRange(values[4], TRI_MIN, TRI_MAX);
        }
    }

    private static void checkRange(float value, float min, float max) {
        if (!Float.isFinite(value) || value < min - FRACTION_EPSILON || value > max + FRACTION_EPSILON) {
            throw new IllegalArgumentException("Parallel fraction out of range");
        }
    }

    private static boolean isDefaultFractions(String presetName, float[] values) {
        float[] defaults = defaultFractions(presetName);
        for (int i = 0; i < AXIS_COUNT; i++) {
            if (Math.abs(values[i] - defaults[i]) > FRACTION_EPSILON) return false;
        }
        return true;
    }

    public boolean isDefault() {
        return presets.isEmpty() && fractions.isEmpty();
    }

    public String presetFor(int tileCount) {
        return presets.get(tileCount);
    }

    public float[] fractionsFor(String presetName) {
        float[] defaults = defaultFractions(presetName);
        List<Float> saved = fractions.get(presetName);
        if (saved == null) return defaults;
        float[] result = new float[AXIS_COUNT];
        for (int i = 0; i < AXIS_COUNT; i++) result[i] = saved.get(i);
        return result;
    }

    public ParallelLayoutPreferences withPreset(int tileCount, String presetName) {
        if (tileCount < 2 || tileCount > 4) throw new IllegalArgumentException("Invalid parallel tile count");
        if (presetName != null && tileCountForPreset(presetName) != tileCount) {
            throw new IllegalArgumentException("Invalid parallel preset for tile count");
        }
        String current = presets.get(tileCount);
        if (Objects.equals(current, presetName)) return this;
        Map<Integer, String> updated = new LinkedHashMap<>(presets);
        if (presetName == null) updated.remove(tileCount);
        else updated.put(tileCount, presetName);
        return new ParallelLayoutPreferences(updated, fractions);
    }

    public ParallelLayoutPreferences withFractions(String presetName, float[] values) {
        if (tileCountForPreset(presetName) < 2 || values == null || values.length != AXIS_COUNT) {
            throw new IllegalArgumentException("Invalid parallel fraction entry");
        }
        List<Float> list = new ArrayList<>(AXIS_COUNT);
        for (float v : values) list.add(v);
        Map<String, List<Float>> updated = new LinkedHashMap<>(fractions);
        updated.put(presetName, list);
        ParallelLayoutPreferences candidate = new ParallelLayoutPreferences(presets, updated);
        return equals(candidate) ? this : candidate;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ParallelLayoutPreferences)) return false;
        ParallelLayoutPreferences that = (ParallelLayoutPreferences) other;
        return presets.equals(that.presets) && fractions.equals(that.fractions);
    }

    @Override
    public int hashCode() {
        return 31 * presets.hashCode() + fractions.hashCode();
    }
}
