package cn.paperfly.workbench.external;

import android.content.Context;
import android.content.SharedPreferences;
import cn.paperfly.workbench.data.ExternalAppDpiPreferences;
import cn.paperfly.workbench.data.ExternalKeyboardPreferences;
import cn.paperfly.workbench.data.TouchScrollPreferences;
import cn.paperfly.workbench.data.MouseSpeedPreferences;
import cn.paperfly.workbench.data.OutputPreferences;
import cn.paperfly.workbench.data.TrackpadPreferences;
import cn.paperfly.workbench.model.OutputChoice;
import cn.paperfly.workbench.model.TrackpadConfig;
import cn.paperfly.workbench.model.WindowPreferences;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/** Lightweight private preferences for external monitor projection and companion input. */
public final class ExternalDisplayPreferences {
    private static final String PREFS_NAME = "external_display_prefs";
    private static final String KEY_MODE = "preferred_mode";
    private static final String KEY_SCALE = "display_scale";
    private static final String KEY_CUSTOM_DPI = "custom_density_dpi";
    private static final String KEY_ASPECT_MODE = "aspect_mode";
    private static final String KEY_CAP_4K = "cap_4k_canvas";
    private static final String KEY_SENSITIVITY = "touchpad_sensitivity";
    private static final String KEY_NATURAL_SCROLL = "natural_scroll";
    private static final String KEY_PROMPT_ON_CONNECT = "prompt_on_connect";
    private static final String KEY_EXTERNAL_WORKSPACE_MODE = "external_workspace_mode";
    private static final String KEY_APP_SCALE_PREFIX = "app_scale_";

    private static final String KEY_TRACKPAD = "trackpad";
    private final SharedPreferences prefs;
    private final OutputPreferences outputs;
    private ExternalKeyboardPreferences keyboard;
    private MouseSpeedPreferences mouseSpeed;
    private ExternalAppDpiPreferences appDpi;
    private final Map<String, ExternalDisplayPolicy.AppScalePreset> sessionScaleOverrides = new HashMap<>();

    public MouseSpeedPreferences mouseSpeed() {
        if (mouseSpeed == null) mouseSpeed = new MouseSpeedPreferences(prefs);
        return mouseSpeed;
    }

    public ExternalKeyboardPreferences keyboard() {
        if (keyboard == null) keyboard = new ExternalKeyboardPreferences(prefs);
        return keyboard;
    }

    private ExternalAppDpiPreferences appDpi() {
        if (appDpi == null) appDpi = new ExternalAppDpiPreferences(prefs);
        return appDpi;
    }
    private ExternalDisplayPolicy.DisplayInfo keyedInfo;
    private UUID cachedOutputKey;
    private boolean protectedTrackpad;
    private TrackpadConfig trackpad;

    public TrackpadConfig trackpad() {
        if (trackpad == null) {
            try {
                trackpad = TrackpadPreferences.decode(prefs.getString(KEY_TRACKPAD, null));
            } catch (ClassCastException ignored) {
                // A non-string value also belongs to an unknown or damaged format.
            }
            protectedTrackpad = trackpad == null;
            if (protectedTrackpad) trackpad = TrackpadConfig.DEFAULT;
        }
        return trackpad;
    }

    public boolean setTrackpad(TrackpadConfig value) {
        trackpad();
        trackpad = value;
        if (protectedTrackpad) return false;
        prefs.edit().putString(KEY_TRACKPAD, TrackpadPreferences.encode(value)).apply();
        return true;
    }

    public ExternalDisplayPreferences(Context context) {
        this(context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE));
    }

    ExternalDisplayPreferences(SharedPreferences prefs) {
        this.prefs = prefs;
        this.outputs = new OutputPreferences(prefs);
    }

    public OutputChoice outputChoice(ExternalDisplayPolicy.DisplayInfo info) {
        return info == null ? null : outputs.get(outputKey(info));
    }

    public boolean setOutputChoice(ExternalDisplayPolicy.DisplayInfo info, OutputChoice choice) {
        return info != null && choice != null && outputs.set(outputKey(info), choice);
    }

    private UUID outputKey(ExternalDisplayPolicy.DisplayInfo info) {
        if (info != keyedInfo) {
            cachedOutputKey = profileKey(info);
            keyedInfo = info;
        }
        return cachedOutputKey;
    }

    // Keep the same profile across hot plugs and active timing changes. Identical monitor
    // models with the same capabilities intentionally share a profile, without hardware IDs.
    static UUID profileKey(ExternalDisplayPolicy.DisplayInfo info) {
        TreeSet<String> timings = new TreeSet<>();
        for (ExternalDisplayPolicy.DisplayModeInfo mode : info.supportedModes) {
            if (mode != null && mode.width > 0 && mode.height > 0 && Float.isFinite(mode.refreshRate)
                    && mode.refreshRate > 0f) {
                timings.add(mode.width + "x" + mode.height + "@" + Math.round(mode.refreshRate));
            }
        }
        String signature = info.name + "\n" + String.join(",", timings);
        return UUID.nameUUIDFromBytes(signature.getBytes(StandardCharsets.UTF_8));
    }

    public ExternalDisplayPolicy.Mode preferredMode() {
        return ExternalDisplayPolicy.Mode.fromKey(prefs.getString(KEY_MODE, ExternalDisplayPolicy.Mode.EXTENDED.key));
    }

    public void setPreferredMode(ExternalDisplayPolicy.Mode mode) {
        prefs.edit().putString(KEY_MODE, (mode == null ? ExternalDisplayPolicy.Mode.EXTENDED : mode).key).apply();
    }

    public ExternalDisplayPolicy.DisplayScale displayScale() {
        return ExternalDisplayPolicy.DisplayScale.fromKey(
                prefs.getString(KEY_SCALE, ExternalDisplayPolicy.DisplayScale.STANDARD.key));
    }

    public void setDisplayScale(ExternalDisplayPolicy.DisplayScale scale) {
        prefs.edit()
                .putString(KEY_SCALE, (scale == null ? ExternalDisplayPolicy.DisplayScale.STANDARD : scale).key)
                .remove(KEY_CUSTOM_DPI)
                .apply();
    }

    /** 0 means follow the DisplayScale preset; positive values are an explicit global DPI in [120, 480]. */
    public int customDensityDpi() {
        try {
            return ExternalDisplayPolicy.clampCustomDpi(prefs.getInt(KEY_CUSTOM_DPI, 0));
        } catch (ClassCastException ignored) {
            return 0;
        }
    }

    public void setCustomDensityDpi(int dpi) {
        int clamped = ExternalDisplayPolicy.clampCustomDpi(dpi);
        SharedPreferences.Editor editor = prefs.edit();
        if (clamped <= 0) {
            editor.remove(KEY_CUSTOM_DPI);
        } else {
            editor.putInt(KEY_CUSTOM_DPI, clamped);
        }
        editor.apply();
    }

    public ExternalDisplayPolicy.AspectMode aspectMode() {
        return ExternalDisplayPolicy.AspectMode.fromKey(
                prefs.getString(KEY_ASPECT_MODE, ExternalDisplayPolicy.AspectMode.AUTO.key));
    }

    public void setAspectMode(ExternalDisplayPolicy.AspectMode mode) {
        prefs.edit().putString(KEY_ASPECT_MODE, (mode == null ? ExternalDisplayPolicy.AspectMode.AUTO : mode).key).apply();
    }

    public boolean capFourKCanvas() {
        return prefs.getBoolean(KEY_CAP_4K, true);
    }

    public void setCapFourKCanvas(boolean enabled) {
        prefs.edit().putBoolean(KEY_CAP_4K, enabled).apply();
    }

    public float touchpadSensitivity() {
        return Math.max(0.5f, Math.min(2.0f, prefs.getFloat(KEY_SENSITIVITY,
                ExternalDisplayPolicy.PointerSensitivity.STANDARD.touchpad)));
    }

    public void setTouchpadSensitivity(float value) {
        prefs.edit().putFloat(KEY_SENSITIVITY, Math.max(0.5f, Math.min(2.0f, value))).apply();
    }

    private TouchScrollPreferences touchScroll;

    public TouchScrollPreferences touchScroll() {
        if (touchScroll == null) touchScroll = TouchScrollPreferences.load(prefs);
        return touchScroll;
    }

    public boolean setTouchScroll(String pkg, boolean enabled) {
        return touchScroll().save(prefs, pkg, enabled);
    }

    public boolean naturalScroll() {
        return prefs.getBoolean(KEY_NATURAL_SCROLL, true);
    }

    public void setNaturalScroll(boolean natural) {
        prefs.edit().putBoolean(KEY_NATURAL_SCROLL, natural).apply();
    }

    public boolean promptOnConnect() {
        return prefs.getBoolean(KEY_PROMPT_ON_CONNECT, true);
    }

    public void setPromptOnConnect(boolean prompt) {
        prefs.edit().putBoolean(KEY_PROMPT_ON_CONNECT, prompt).apply();
    }

    /** Null means follow the phone's current mode; otherwise auto-switch on extended connect. */
    public WorkspaceMode externalWorkspaceMode() {
        return ExternalDisplayPolicy.resolveExternalWorkspaceMode(
                prefs.getString(KEY_EXTERNAL_WORKSPACE_MODE, WorkspaceMode.PC_DESKTOP.name()));
    }

    public void setExternalWorkspaceMode(WorkspaceMode mode) {
        prefs.edit().putString(KEY_EXTERNAL_WORKSPACE_MODE,
                ExternalDisplayPolicy.workspaceModeKey(mode)).apply();
    }

    public ExternalDisplayPolicy.AppScalePreset appScalePreset(String packageName) {
        return appScalePreset(packageName, 0);
    }

    public ExternalDisplayPolicy.AppScalePreset appScalePreset(String packageName, int userId) {
        String key = appScaleKey(packageName, userId);
        if (key == null) return ExternalDisplayPolicy.AppScalePreset.AUTO;
        ExternalDisplayPolicy.AppScalePreset sessionOverride = sessionScaleOverrides.get(key);
        if (sessionOverride != null) return sessionOverride;
        return ExternalDisplayPolicy.AppScalePreset.fromKey(
                prefs.getString(key, ExternalDisplayPolicy.AppScalePreset.AUTO.key));
    }

    public boolean setAppScalePreset(String packageName, ExternalDisplayPolicy.AppScalePreset preset) {
        return setAppScalePreset(packageName, 0, preset);
    }

    public boolean setAppScalePreset(String packageName, int userId, ExternalDisplayPolicy.AppScalePreset preset) {
        String scaleKey = appScaleKey(packageName, userId);
        if (scaleKey == null) return false;
        ExternalDisplayPolicy.AppScalePreset normalized = preset == null
                ? ExternalDisplayPolicy.AppScalePreset.AUTO : preset;
        WindowPreferences.AppKey key = appKey(packageName, userId);
        if (key == null) {
            SharedPreferences.Editor editor = prefs.edit();
            if (normalized == ExternalDisplayPolicy.AppScalePreset.AUTO) editor.remove(scaleKey);
            else editor.putString(scaleKey, normalized.key);
            editor.apply();
            sessionScaleOverrides.remove(scaleKey);
            return true;
        }
        boolean saved = appDpi().set(key, ExternalAppDpiPreferences.UNSET, encoded -> {
            SharedPreferences.Editor editor = prefs.edit()
                    .putString(ExternalAppDpiPreferences.PREF_KEY, encoded);
            if (normalized == ExternalDisplayPolicy.AppScalePreset.AUTO) editor.remove(scaleKey);
            else editor.putString(scaleKey, normalized.key);
            editor.apply();
        });
        if (saved) sessionScaleOverrides.remove(scaleKey);
        else sessionScaleOverrides.put(scaleKey, normalized);
        return saved;
    }

    public int appCustomDpi(String packageName, int userId) {
        WindowPreferences.AppKey key = appKey(packageName, userId);
        return key == null ? ExternalAppDpiPreferences.UNSET : appDpi().get(key);
    }

    public boolean setAppCustomDpi(String packageName, int userId, int dpi) {
        WindowPreferences.AppKey key = appKey(packageName, userId);
        if (key == null) return false;
        String scaleKey = appScaleKey(packageName, userId);
        boolean saved = appDpi().set(key, dpi, encoded -> {
            SharedPreferences.Editor editor = prefs.edit()
                    .putString(ExternalAppDpiPreferences.PREF_KEY, encoded);
            if (scaleKey != null) editor.remove(scaleKey);
            editor.apply();
        });
        if (scaleKey != null) {
            if (saved) sessionScaleOverrides.remove(scaleKey);
            else sessionScaleOverrides.put(scaleKey, ExternalDisplayPolicy.AppScalePreset.AUTO);
        }
        return saved;
    }

    private static String appScaleKey(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty() || userId < 0) return null;
        return userId == 0 ? KEY_APP_SCALE_PREFIX + packageName : KEY_APP_SCALE_PREFIX + userId + "_" + packageName;
    }

    private static WindowPreferences.AppKey appKey(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty() || userId < 0) return null;
        try {
            return new WindowPreferences.AppKey(packageName, userId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
