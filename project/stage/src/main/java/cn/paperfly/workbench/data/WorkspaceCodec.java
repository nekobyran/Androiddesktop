package cn.paperfly.workbench.data;

import cn.paperfly.workbench.model.AppDisplayProfile;
import cn.paperfly.workbench.model.AppPickerPreferences;
import cn.paperfly.workbench.model.ScenePreset;
import cn.paperfly.workbench.model.SceneLibrary;
import cn.paperfly.workbench.model.CropRegion;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.DeepPressDragConfig;
import cn.paperfly.workbench.model.DockEntry;
import cn.paperfly.workbench.model.FloatingHubConfig;
import cn.paperfly.workbench.model.ImeWidthCompatChoice;
import cn.paperfly.workbench.model.MenuPreferences;
import cn.paperfly.workbench.model.MenuSlotAction;
import cn.paperfly.workbench.model.MenuSlots;
import cn.paperfly.workbench.model.NotificationTargets;
import cn.paperfly.workbench.model.OpenCanvasPair;
import cn.paperfly.workbench.model.OpenCanvasPreferences;
import cn.paperfly.workbench.model.ParallelLayoutPreferences;
import cn.paperfly.workbench.model.DesktopGestures;
import cn.paperfly.workbench.model.DesktopShortcuts;
import cn.paperfly.workbench.model.DesktopTrayPreferences;
import cn.paperfly.workbench.model.ReloadAppPolicy;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.WorkspaceOptions;
import cn.paperfly.workbench.model.WindowPlacement;
import cn.paperfly.workbench.model.WindowPreferences;
import java.util.Map;
import java.util.LinkedHashMap;
import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import cn.paperfly.workbench.model.WorkspaceLibrary;
import cn.paperfly.workbench.model.WorkspaceStyle;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Versioned local format. New fields require a schema migration, not silent fallback. */
public final class WorkspaceCodec {
    private static final int UNIFIED_PREFERENCES = 27;
    private static final int PARALLEL_LAYOUTS = 30;
    private static final int CUSTOMIZATION_AND_GLOBAL_GESTURES = 31;
    private static final int NOTIFICATION_TARGETS = 32;
    private static final int FLOATING_HUB = 33;
    private static final int APP_PICKER_PREFERENCES = 34;
    private static final int FLOATING_HUB_DEFAULT_ADD_APP = 35;
    private static final int DEFAULT_WORKSPACE_MODE = 36;
    private static final int FLOATING_HUB_QUICK_SWITCH_MODES = 37;
    private static final int DEEP_PRESS_DRAG = 38;
    private static final int FLOATING_HUB_SWITCH_MODE_BEHAVIOR = 39;
    private static final int FLOATING_HUB_RAIL_ACTIVE = 40;
    private static final int HYPER_LANDSCAPE_VERTICAL = 41;
    private static final int FLOATING_HUB_PLACEMENT = 42;
    private static final int FLOATING_HUB_ENLARGE_ACTION = 43;
    private static final int TWO_FINGER_DRAG = 44;
    private static final int DESKTOP_SHORTCUTS = 45;
    private static final int ONE_STEP_SIDE_SLOTS = 46;
    private static final int ONE_STEP_THEME = 47;
    private static final int WINDOW_PREFERENCES = 48;
    private static final int DESKTOP_WINDOW_FORM = 49;
    private static final int SCREEN_ORIENTATION = 50;
    private static final int OPEN_CANVAS_LAYOUT = 51;
    private static final int TASKBAR_HEIGHT = 52;
    private static final int DESKTOP_TRAY = 53;
    private static final int PC_FOUR_FINGER_BACK = 53;
    public static final int SCHEMA_VERSION = DESKTOP_TRAY;

    public WorkspaceLibrary decode(String json) throws IOException {
        return decode(json, (Supplier<Map<Integer, String>>) Collections::emptyMap);
    }

    public WorkspaceLibrary decode(String json, Map<Integer, String> legacyParallelPresets) throws IOException {
        return decode(json, () -> legacyParallelPresets);
    }

    public WorkspaceLibrary decode(String json, Supplier<Map<Integer, String>> legacyParallelPresets) throws IOException {
        try {
            JSONObject root = new JSONObject(json);
            Object rawVersion = root.get("schemaVersion");
            if (!(rawVersion instanceof Integer)) throw new IllegalArgumentException("Invalid schema version");
            int version = (Integer) rawVersion;
            if (version < 1 || version > SCHEMA_VERSION) throw new IOException("工作台数据版本不受支持，请使用对应版本的 App");
            if (version == 25 || version == 26) {
                migrateDevelopmentFields(root, version);
                version = UNIFIED_PREFERENCES;
            }
            JSONObject currentJson = root.getJSONObject("current");
            // The taskbar preview also wrote 51, without any panorama fields.
            if (version == OPEN_CANVAS_LAYOUT && root.getJSONObject("menuPreferences")
                    .getJSONObject("windows").has("taskbarHeight")) {
                JSONArray scenes = root.getJSONArray("saved");
                for (int i = -1; i < scenes.length(); i++) {
                    JSONObject options = (i < 0 ? currentJson : scenes.getJSONObject(i)).getJSONObject("options");
                    if (options.has("openCanvas")) throw new IllegalArgumentException("Ambiguous schema 51");
                    options.put("openCanvas", writeOpenCanvas(OpenCanvasPreferences.DEFAULT));
                }
                version = TASKBAR_HEIGHT;
            }
            if (version == 22) {
                boolean hasImeCompat = root.has("imeWidthCompat");
                boolean hasWorkspaceMode = root.getJSONObject("menuPreferences").has("workspaceMode");
                if (!hasImeCompat && !hasWorkspaceMode) {
                    throw new IllegalArgumentException("Unrecognized schema 22");
                }
            }
            boolean requireTopRail = version >= 24;
            if (version == 23) {
                boolean hasTopRail = currentJson.getJSONObject("style").has("topRail");
                boolean hasWorkspaceMode = root.getJSONObject("menuPreferences").has("workspaceMode");
                if (!hasTopRail && !hasWorkspaceMode) {
                    throw new IllegalArgumentException("Unrecognized schema 23");
                }
                requireTopRail = hasTopRail;
            }
            // Two development builds wrote 44. The desktop preview had pins but no drag option.
            // Accept exactly one of the two shapes, then use the normal strict readers for both.
            if (version == TWO_FINGER_DRAG && root.has("desktopShortcuts")) {
                JSONObject drag = root.getJSONObject("menuPreferences").getJSONObject("deepPressDrag");
                if (drag.has("twoFingerDrag"))
                    throw new IllegalArgumentException("Ambiguous schema 44");
                drag.put("twoFingerDrag", false);
                version = DESKTOP_SHORTCUTS;
            }
            if ((version >= DESKTOP_SHORTCUTS) != root.has("desktopShortcuts"))
                throw new IllegalArgumentException("Unexpected desktop shortcuts");
            SchemaFormat format = SchemaFormat.resolve(root, version);
            if (format.hasScenes != root.has("scenes"))
                throw new IllegalArgumentException("Unexpected scenes format");
            if (format.hasParallelLayouts != root.has("parallelLayouts"))
                throw new IllegalArgumentException("Unexpected parallel layouts");
            List<WorkspaceDefinition> saved = new ArrayList<>();
            JSONArray items = root.getJSONArray("saved");
            for (int i = 0; i < items.length(); i++) saved.add(readDefinition(items.getJSONObject(i), version, requireTopRail, format));
            Map<String, WorkspaceLibrary.PortraitChoice> choices = version >= 11
                    ? readPortraitChoices(root.getJSONObject("portraitChoices")) : Collections.emptyMap();
            Object autoImport = version >= 12 ? root.get("autoImportRecentApps") : false;
            if (!(autoImport instanceof Boolean)) throw new IllegalArgumentException("Invalid automatic import setting");
            MenuPreferences menuPreferences = version >= 14
                    ? readMenuPreferences(root.getJSONObject("menuPreferences"), version, format) : MenuPreferences.DEFAULT;
            if (version < 17) menuPreferences = menuPreferences.withRailKeepActive(false);
            ReloadAppPolicy reloadAppPolicy = version >= 18
                    ? ReloadAppPolicy.valueOf(requiredString(root, "reloadAppPolicy")) : ReloadAppPolicy.DEFAULT;
            Map<String, ImeWidthCompatChoice> imeWidthCompat;
            if (version >= 23) {
                imeWidthCompat = readImeWidthCompat(root.getJSONObject("imeWidthCompat"));
            } else if (version == 22 && root.has("imeWidthCompat")) {
                imeWidthCompat = readImeWidthCompat(root.getJSONObject("imeWidthCompat"));
            } else {
                imeWidthCompat = Collections.emptyMap();
            }
            ParallelLayoutPreferences parallelLayouts = format.hasParallelLayouts
                    ? readParallelLayouts(root.getJSONObject("parallelLayouts"))
                    : ParallelLayoutPreferences.fromLegacyPresets(legacyParallelPresets.get());
            if (version >= 15) {
                Map<String, AppDisplayProfile> profiles = readDisplayProfiles(root.getJSONObject("displayProfiles"), version);
                WorkspaceDefinition current = readDefinition(currentJson, version, requireTopRail, format);
                return new WorkspaceLibrary(current, saved, choices,
                        (Boolean) autoImport, menuPreferences, profiles, reloadAppPolicy, imeWidthCompat,
                        readGestures(root, version, format),
                        format.hasScenes ? readScenes(root.getJSONObject("scenes"), current) : SceneLibrary.EMPTY, parallelLayouts,
                        version >= DESKTOP_SHORTCUTS ? readDesktopShortcuts(root.getJSONArray("desktopShortcuts"))
                                : DesktopShortcuts.EMPTY);
            }
            return new WorkspaceLibrary(readDefinition(currentJson, version, requireTopRail, format), saved, choices,
                    (Boolean) autoImport, menuPreferences).withParallelLayouts(parallelLayouts);
        } catch (JSONException | IllegalArgumentException error) {
            throw new IOException("工作台配置无法读取，原文件已保留", error);
        }
    }

    private static final class SchemaFormat {
        final boolean requireWorkspaceMode;
        final boolean hasScenes;
        final boolean hasParallelLayouts;
        final boolean hasParallelVisibleCards;
        final boolean hasDockPosition;
        final boolean hasParallelMenusPinned;
        final boolean hasMenuSlots;
        final boolean hasCustomRailDimensions;
        final boolean allowGlobalCorner;
        final boolean allowGlobalPinch;

        private SchemaFormat(boolean requireWorkspaceMode, boolean hasScenes,
                             boolean hasParallelLayouts, boolean hasParallelVisibleCards,
                             boolean hasDockPosition, boolean hasParallelMenusPinned,
                             boolean hasMenuSlots, boolean hasCustomRailDimensions,
                             boolean allowGlobalCorner, boolean allowGlobalPinch) {
            this.requireWorkspaceMode = requireWorkspaceMode;
            this.hasScenes = hasScenes;
            this.hasParallelLayouts = hasParallelLayouts;
            this.hasParallelVisibleCards = hasParallelVisibleCards;
            this.hasDockPosition = hasDockPosition;
            this.hasParallelMenusPinned = hasParallelMenusPinned;
            this.hasMenuSlots = hasMenuSlots;
            this.hasCustomRailDimensions = hasCustomRailDimensions;
            this.allowGlobalCorner = allowGlobalCorner;
            this.allowGlobalPinch = allowGlobalPinch;
        }

        static SchemaFormat resolve(JSONObject root, int version) throws JSONException {
            if (version < 28) {
                return new SchemaFormat(false, false, false, false, false, false, false, false, false, false);
            }
            if (version >= CUSTOMIZATION_AND_GLOBAL_GESTURES) {
                // 1.x and 2.x independently used 31..33. Only 2.x wrote scenes and workspaceMode.
                // Both markers must be absent before accepting the narrower 1.x shapes.
                if (version <= 33 && !root.has("scenes")) {
                    JSONObject menu = root.getJSONObject("menuPreferences");
                    if (!menu.has("workspaceMode")) {
                        // The two 1.x previews at 32 each introduced just one customization.
                        boolean slots = version == 33 || (version == 32 && menu.has("menuSlots"));
                        boolean dimensions = version == 33 || (version == 32 && !slots);
                        return new SchemaFormat(false, false, true, true, true, true,
                                slots, dimensions, true, true);
                    }
                }
                return new SchemaFormat(true, true, true, true, true, true, true, true, true, true);
            }
            JSONObject menu = root.getJSONObject("menuPreferences");
            boolean hasWorkspaceMode = menu.has("workspaceMode");
            boolean hasScenesField = root.has("scenes");
            boolean hasLayoutsField = root.has("parallelLayouts");
            boolean hasDockField = hasDockPosition(menu);
            boolean hasPinnedField = menu.has("parallelMenusPinned");
            if (hasWorkspaceMode || hasScenesField) {
                if (!hasWorkspaceMode) throw new IllegalArgumentException("Missing workspaceMode");
                if (version == 28) {
                    if (hasScenesField) throw new IllegalArgumentException("Unexpected scenes");
                    return new SchemaFormat(true, false, false, false, false, false, false, false, false, false);
                }
                if (version == 29) {
                    if (!hasScenesField) throw new IllegalArgumentException("Missing scenes");
                    return new SchemaFormat(true, true, false, false, false, false, false, false, false, false);
                }
                if (!hasScenesField) throw new IllegalArgumentException("Missing scenes");
                return new SchemaFormat(true, true, true, true, true, true, false, false, false, false);
            }
            // Historical 1.x schemas 28-30 lacked 2.0's workspaceMode and scenes.
            if (version == 28) {
                if (hasPinnedField) throw new IllegalArgumentException("Unexpected parallel menu format");
                if (hasLayoutsField && hasDockField) throw new IllegalArgumentException("Conflicting preview fields");
                if (hasLayoutsField) {
                    return new SchemaFormat(false, false, true, true, false, false, false, false, false, false);
                }
                if (hasDockField) {
                    return new SchemaFormat(false, false, false, false, true, false, false, false, false, false);
                }
                return new SchemaFormat(false, false, false, false, false, false, false, false, true, false);
            }
            if (version == 29) {
                if (hasLayoutsField) throw new IllegalArgumentException("Unexpected parallel layouts");
                if (hasDockField != hasPinnedField) throw new IllegalArgumentException("Unexpected parallel menu format");
                if (hasDockField) {
                    return new SchemaFormat(false, false, false, false, true, true, false, false, false, false);
                }
                return new SchemaFormat(false, false, false, false, false, false, false, false, true, true);
            }
            // Historical 1.x schema 30 (PARALLEL_DOCK_POSITION): dock position without parallelLayouts or pinned menus.
            if (hasLayoutsField) throw new IllegalArgumentException("Unexpected parallel layouts");
            if (hasPinnedField) throw new IllegalArgumentException("Unexpected parallel menu format");
            if (!hasDockField) throw new IllegalArgumentException("Missing Dock position");
            return new SchemaFormat(false, false, false, false, true, false, false, false, true, true);
        }
    }

    private static boolean hasDockPosition(JSONObject menu) {
        return menu.has("parallelDockRight") || menu.has("parallelDockHeightPermille");
    }

    private DesktopGestures readGestures(JSONObject root, int version, SchemaFormat format) throws JSONException {
        if (version < UNIFIED_PREFERENCES) return DesktopGestures.OFF;
        DesktopGestures mode = DesktopGestures.valueOf(requiredString(root, "desktopGestures"));
        // A file predating a gesture's global option cannot confer consent for that scope.
        if ((!format.allowGlobalCorner && mode.cornerScope == DesktopGestures.Scope.GLOBAL)
                || (!format.allowGlobalPinch && mode.pinchScope == DesktopGestures.Scope.GLOBAL))
            throw new IllegalArgumentException("Invalid legacy gesture scope");
        return mode;
    }

    // Three independent development builds used 25. Only the gesture branch advanced to 26.
    // Normalize the parsed document only. The repository commits after validating the entire library.
    private void migrateDevelopmentFields(JSONObject root, int version) throws JSONException {
        JSONObject menu = root.getJSONObject("menuPreferences");
        JSONObject currentStyle = root.getJSONObject("current").getJSONObject("style");
        boolean hasMode = menu.has("screenOnMode");
        boolean hasFlatRail = currentStyle.has("flatRail");
        boolean hasGestures = root.has("desktopGestures");
        if (!hasMode && !hasFlatRail && !hasGestures) {
            throw new IllegalArgumentException("Unrecognized development schema");
        }
        if (!hasMode) {
            MenuPreferences.ScreenOnMode mode = legacyScreenMode(menu, version);
            menu.remove("keepScreenOn");
            menu.put("screenOnMode", mode.name());
        }
        if (!hasFlatRail) {
            currentStyle.put("flatRail", false);
            JSONArray saved = root.getJSONArray("saved");
            for (int i = 0; i < saved.length(); i++) {
                JSONObject style = saved.getJSONObject(i).getJSONObject("style");
                if (style.has("flatRail")) throw new IllegalArgumentException("Inconsistent rail format");
                style.put("flatRail", false);
            }
        }
        if (version == 25) {
            DesktopGestures gestures = DesktopGestures.OFF;
            if (hasGestures) {
                // Retired edge-hold does not grant permission for corner or pinch.
                switch (requiredString(root, "desktopGestures")) {
                    case "OFF": case "EDGE": break;
                    case "THREE": case "BOTH": gestures = DesktopGestures.THREE; break;
                    default: throw new IllegalArgumentException("Invalid legacy desktop gesture");
                }
            }
            root.put("desktopGestures", gestures.name());
        }
    }

    private MenuPreferences.ScreenOnMode legacyScreenMode(JSONObject menu, int version) throws JSONException {
        return version >= 19 && requiredBoolean(menu, "keepScreenOn")
                ? MenuPreferences.ScreenOnMode.ALWAYS : MenuPreferences.ScreenOnMode.PRIMARY;
    }

    public String encode(WorkspaceLibrary library) throws IOException {
        try {
            JSONArray saved = new JSONArray();
            for (WorkspaceDefinition definition : library.saved) saved.put(writeDefinition(definition));
            JSONObject choices = new JSONObject();
            for (Map.Entry<String, WorkspaceLibrary.PortraitChoice> entry : library.portraitChoices.entrySet())
                choices.put(entry.getKey(), entry.getValue().name());
            JSONObject profiles = new JSONObject();
            for (Map.Entry<String, AppDisplayProfile> entry : library.displayProfiles.entrySet()) {
                AppDisplayProfile profile = entry.getValue();
                profiles.put(entry.getKey(), new JSONObject()
                        .put("mode", profile.mode.name())
                        .put("scale", profile.scale.name()));
            }
            JSONObject imeCompat = new JSONObject();
            for (Map.Entry<String, ImeWidthCompatChoice> entry : library.imeWidthCompat.entrySet()) {
                imeCompat.put(entry.getKey(), entry.getValue().name());
            }
            return new JSONObject().put("schemaVersion", SCHEMA_VERSION)
                    .put("scenes", writeScenes(library.scenes))
                    .put("desktopShortcuts", writeDesktopShortcuts(library.desktopShortcuts))
                    .put("current", writeDefinition(library.current)).put("saved", saved)
                    .put("portraitChoices", choices)
                    .put("displayProfiles", profiles)
                    .put("imeWidthCompat", imeCompat)
                    .put("autoImportRecentApps", library.autoImportRecentApps)
                    .put("desktopGestures", library.desktopGestures.name())
                    .put("reloadAppPolicy", library.reloadAppPolicy.name())
                    .put("menuPreferences", writeMenuPreferences(library.menuPreferences))
                    .put("parallelLayouts", writeParallelLayouts(library.parallelLayouts)).toString();
        } catch (JSONException error) { throw new IOException("工作台配置无法保存", error); }
    }

    private DesktopShortcuts readDesktopShortcuts(JSONArray entries) throws JSONException {
        List<DesktopShortcuts.Pin> pins = new ArrayList<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            AppTarget app = new AppTarget(requiredString(entry, "component"), requiredInt(entry, "userId"));
            pins.add(new DesktopShortcuts.Pin(app, requiredInt(entry, "column"), requiredInt(entry, "row")));
        }
        return new DesktopShortcuts(pins);
    }

    private JSONArray writeDesktopShortcuts(DesktopShortcuts shortcuts) throws JSONException {
        JSONArray entries = new JSONArray();
        for (DesktopShortcuts.Pin pin : shortcuts.pins) {
            entries.put(new JSONObject().put("component", pin.app.component).put("userId", pin.app.userId)
                    .put("column", pin.column).put("row", pin.row));
        }
        return entries;
    }

    private ParallelLayoutPreferences readParallelLayouts(JSONObject value) throws JSONException {
        JSONObject presetsObj = value.getJSONObject("presets");
        Map<Integer, String> presets = new LinkedHashMap<>();
        for (java.util.Iterator<String> keys = presetsObj.keys(); keys.hasNext();) {
            String key = keys.next();
            int count;
            switch (key) {
                case "2": count = 2; break;
                case "3": count = 3; break;
                case "4": count = 4; break;
                default: throw new IllegalArgumentException("Invalid parallel tile count key");
            }
            presets.put(count, requiredString(presetsObj, key));
        }
        JSONObject fractionsObj = value.getJSONObject("fractions");
        Map<String, List<Float>> fractions = new LinkedHashMap<>();
        for (java.util.Iterator<String> keys = fractionsObj.keys(); keys.hasNext();) {
            String presetName = keys.next();
            JSONArray raw = fractionsObj.getJSONArray(presetName);
            if (raw.length() != ParallelLayoutPreferences.AXIS_COUNT) {
                throw new IllegalArgumentException("Invalid parallel fraction length");
            }
            List<Float> list = new ArrayList<>(ParallelLayoutPreferences.AXIS_COUNT);
            for (int i = 0; i < raw.length(); i++) {
                Object item = raw.get(i);
                if (!(item instanceof Number)) throw new IllegalArgumentException("Expected numeric fraction");
                list.add(((Number) item).floatValue());
            }
            fractions.put(presetName, list);
        }
        return new ParallelLayoutPreferences(presets, fractions);
    }

    private JSONObject writeParallelLayouts(ParallelLayoutPreferences layouts) throws JSONException {
        JSONObject presetsObj = new JSONObject();
        for (Map.Entry<Integer, String> entry : layouts.presets.entrySet()) {
            presetsObj.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        JSONObject fractionsObj = new JSONObject();
        for (Map.Entry<String, List<Float>> entry : layouts.fractions.entrySet()) {
            JSONArray array = new JSONArray();
            for (Float value : entry.getValue()) array.put((double) value);
            fractionsObj.put(entry.getKey(), array);
        }
        return new JSONObject().put("presets", presetsObj).put("fractions", fractionsObj);
    }

    private MenuPreferences readMenuPreferences(JSONObject value, int version, SchemaFormat format) throws JSONException {
        if (version >= UNIFIED_PREFERENCES && value.has("keepScreenOn"))
            throw new IllegalArgumentException("Conflicting screen modes");
        boolean parallelMode = requiredBoolean(value, "parallelMode");
        WorkspaceMode workspaceMode;
        if (format.requireWorkspaceMode || (version >= 22 && version < 28 && value.has("workspaceMode"))) {
            workspaceMode = WorkspaceMode.valueOf(requiredString(value, "workspaceMode"));
            if ((workspaceMode == WorkspaceMode.PARALLEL) != parallelMode) {
                throw new IllegalArgumentException("Inconsistent workspaceMode and parallelMode");
            }
        } else {
            workspaceMode = WorkspaceMode.fromParallelFlag(parallelMode);
        }
        if (format.hasDockPosition != hasDockPosition(value)) {
            throw new IllegalArgumentException("Unexpected parallel Dock position");
        }
        if (format.hasParallelMenusPinned != value.has("parallelMenusPinned")) {
            throw new IllegalArgumentException("Unexpected parallel menu preferences");
        }
        MenuPreferences.DockPosition dockPosition = MenuPreferences.DockPosition.DEFAULT;
        if (format.hasDockPosition) {
            Object height = value.get("parallelDockHeightPermille");
            if (!(height instanceof Integer)) throw new IllegalArgumentException("Expected integer Dock height");
            dockPosition = new MenuPreferences.DockPosition(requiredBoolean(value, "parallelDockRight"), (Integer) height);
        }
        if (format.hasMenuSlots != value.has("menuSlots"))
            throw new IllegalArgumentException("Unexpected menu slots format");
        boolean hasTargets = format.requireWorkspaceMode && version >= NOTIFICATION_TARGETS;
        boolean hasHub = format.requireWorkspaceMode && version >= FLOATING_HUB;
        if (hasTargets != value.has("notificationTargets"))
            throw new IllegalArgumentException("Unexpected notification targets format");
        if (hasHub != value.has("floatingHub"))
            throw new IllegalArgumentException("Unexpected floatingHub format");
        if ((version >= APP_PICKER_PREFERENCES) != value.has("appPicker"))
            throw new IllegalArgumentException("Unexpected appPicker format");
        if ((version >= DEFAULT_WORKSPACE_MODE) != value.has("defaultWorkspaceMode"))
            throw new IllegalArgumentException("Unexpected defaultWorkspaceMode format");
        if ((version >= DEEP_PRESS_DRAG) != value.has("deepPressDrag"))
            throw new IllegalArgumentException("Unexpected deepPressDrag format");
        if ((version >= HYPER_LANDSCAPE_VERTICAL) != value.has("hyperLandscapeVertical"))
            throw new IllegalArgumentException("Unexpected hyperLandscapeVertical format");
        if ((version >= ONE_STEP_SIDE_SLOTS) != value.has("oneStepSideSlots"))
            throw new IllegalArgumentException("Unexpected oneStepSideSlots format");
        if ((version >= WINDOW_PREFERENCES) != value.has("windows"))
            throw new IllegalArgumentException("Unexpected window preferences");
        if ((version >= ONE_STEP_THEME) != value.has("oneStepTheme"))
            throw new IllegalArgumentException("Unexpected oneStepTheme format");
        FloatingHubConfig floatingHub = hasHub
                ? readFloatingHub(value.getJSONObject("floatingHub"), version)
                : FloatingHubConfig.DEFAULT;
        AppPickerPreferences appPicker = version >= APP_PICKER_PREFERENCES
                ? readAppPicker(value.getJSONObject("appPicker"))
                : AppPickerPreferences.DEFAULT;
        WorkspaceMode defaultWorkspaceMode = version >= DEFAULT_WORKSPACE_MODE
                ? readOptionalWorkspaceMode(value, "defaultWorkspaceMode")
                : null;
        DeepPressDragConfig deepPressDrag = version >= DEEP_PRESS_DRAG
                ? readDeepPressDrag(value.getJSONObject("deepPressDrag"), version)
                : DeepPressDragConfig.DEFAULT;
        boolean hyperLandscapeVertical = version >= HYPER_LANDSCAPE_VERTICAL
                && requiredBoolean(value, "hyperLandscapeVertical");
        return new MenuPreferences(
                requiredBoolean(value, "railKeepActive"),
                requiredBoolean(value, "workspaceFullscreen"),
                workspaceMode,
                requiredBoolean(value, "touchGesturesEnabled"),
                version >= UNIFIED_PREFERENCES ? MenuPreferences.ScreenOnMode.valueOf(requiredString(value, "screenOnMode"))
                        : legacyScreenMode(value, version),
                version >= 21 && requiredBoolean(value, "powerOverlay"), dockPosition,
                format.hasParallelMenusPinned ? requiredBoolean(value, "parallelMenusPinned") : MenuPreferences.DEFAULT.parallelMenusPinned,
                format.hasMenuSlots ? readMenuSlots(value.getJSONObject("menuSlots")) : MenuSlots.DEFAULT,
                hasTargets ? readNotificationTargets(value.getJSONArray("notificationTargets"))
                        : NotificationTargets.NONE,
                floatingHub,
                appPicker,
                defaultWorkspaceMode,
                deepPressDrag,
                hyperLandscapeVertical,
                version >= ONE_STEP_SIDE_SLOTS ? requiredInt(value, "oneStepSideSlots")
                        : MenuPreferences.DEFAULT.oneStepSideSlots,
                version >= ONE_STEP_THEME ? MenuPreferences.OneStepTheme.valueOf(requiredString(value, "oneStepTheme"))
                        : MenuPreferences.DEFAULT.oneStepTheme,
                version >= WINDOW_PREFERENCES ? readWindows(value.getJSONObject("windows"), version)
                        : WindowPreferences.DEFAULT);
    }

    private DeepPressDragConfig readDeepPressDrag(JSONObject obj, int version) throws JSONException {
        if ((version >= TWO_FINGER_DRAG) != obj.has("twoFingerDrag"))
            throw new IllegalArgumentException("Unexpected twoFingerDrag format");
        return new DeepPressDragConfig(
                requiredBoolean(obj, "enabled"),
                requiredInt(obj, "holdDurationMs"),
                version >= TWO_FINGER_DRAG && requiredBoolean(obj, "twoFingerDrag"));
    }

    private WorkspaceMode readOptionalWorkspaceMode(JSONObject value, String key) throws JSONException {
        Object raw = value.get(key);
        if (raw == JSONObject.NULL) return null;
        if (!(raw instanceof String)) throw new IllegalArgumentException("Expected workspace mode string or null");
        return WorkspaceMode.valueOf((String) raw);
    }

    private AppPickerPreferences readAppPicker(JSONObject picker) throws JSONException {
        List<String> rawOrder = strings(picker.getJSONArray("sectionOrder"));
        List<AppPickerPreferences.Section> order = new ArrayList<>(rawOrder.size());
        for (String name : rawOrder) {
            order.add(AppPickerPreferences.Section.valueOf(name));
        }
        List<String> rawEnabled = strings(picker.getJSONArray("enabledSections"));
        LinkedHashSet<AppPickerPreferences.Section> enabled = new LinkedHashSet<>();
        for (String name : rawEnabled) {
            AppPickerPreferences.Section section = AppPickerPreferences.Section.valueOf(name);
            if (!enabled.add(section)) throw new IllegalArgumentException("Duplicate enabled app picker section");
        }
        AppPickerPreferences.ComboStyle comboStyle = AppPickerPreferences.ComboStyle.valueOf(requiredString(picker, "comboStyle"));
        AppPickerPreferences.LibraryLayout libraryLayout = AppPickerPreferences.LibraryLayout.valueOf(requiredString(picker, "libraryLayout"));
        AppPickerPreferences.GridDensity gridDensity = AppPickerPreferences.GridDensity.valueOf(requiredString(picker, "gridDensity"));
        AppPickerPreferences.SortOrder sortOrder = AppPickerPreferences.SortOrder.valueOf(requiredString(picker, "sortOrder"));
        List<String> favorites = strings(picker.getJSONArray("favoriteApps"));
        return new AppPickerPreferences(order, enabled, comboStyle, libraryLayout, gridDensity, sortOrder, favorites);
    }

    private NotificationTargets readNotificationTargets(JSONArray items) throws JSONException {
        LinkedHashSet<NotificationTargets.Target> targets = new LinkedHashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            Object user = item.get("userId");
            if (!(user instanceof Integer)) throw new IllegalArgumentException("Invalid notification user");
            if (!targets.add(new NotificationTargets.Target(requiredString(item, "packageName"), (Integer) user)))
                throw new IllegalArgumentException("Repeated notification target");
        }
        return new NotificationTargets(targets);
    }

    private JSONArray writeNotificationTargets(NotificationTargets targets) throws JSONException {
        JSONArray items = new JSONArray();
        for (NotificationTargets.Target target : targets.enabled()) {
            items.put(new JSONObject().put("packageName", target.packageName()).put("userId", target.userId()));
        }
        return items;
    }

    private MenuSlots readMenuSlots(JSONObject value) throws JSONException {
        return new MenuSlots(
                MenuSlotAction.valueOf(requiredString(value, "stageHeroLeft")),
                MenuSlotAction.valueOf(requiredString(value, "stageHeroRight")),
                MenuSlotAction.valueOf(requiredString(value, "parallelHeroLeft")),
                MenuSlotAction.valueOf(requiredString(value, "parallelHeroRight")),
                MenuSlotAction.valueOf(requiredString(value, "phoneSideAction")));
    }

    private JSONObject writeMenuSlots(MenuSlots slots) throws JSONException {
        return new JSONObject()
                .put("stageHeroLeft", slots.stageHeroLeft.name())
                .put("stageHeroRight", slots.stageHeroRight.name())
                .put("parallelHeroLeft", slots.parallelHeroLeft.name())
                .put("parallelHeroRight", slots.parallelHeroRight.name())
                .put("phoneSideAction", slots.phoneSideAction.name());
    }

    private FloatingHubConfig readFloatingHub(JSONObject hub, int version) throws JSONException {
        List<String> rawActions = strings(hub.getJSONArray("actions"));
        List<FloatingHubConfig.Action> actions = new ArrayList<>(rawActions.size());
        for (String name : rawActions) {
            FloatingHubConfig.Action action = FloatingHubConfig.Action.valueOf(name);
            if (version < FLOATING_HUB_RAIL_ACTIVE && action == FloatingHubConfig.Action.RAIL_ACTIVE) {
                throw new IllegalArgumentException("Unexpected floatingHub action for schema version");
            }
            if (version < FLOATING_HUB_ENLARGE_ACTION && action == FloatingHubConfig.Action.ENLARGE) {
                throw new IllegalArgumentException("Unexpected floatingHub action for schema " + version + ": " + name);
            }
            actions.add(action);
        }
        FloatingHubConfig.IdleStyle idleStyle = FloatingHubConfig.IdleStyle.valueOf(requiredString(hub, "idleStyle"));
        boolean dockedRight = requiredBoolean(hub, "dockedRight");
        Object rawVertical = hub.get("verticalFraction");
        if (!(rawVertical instanceof Number)) throw new IllegalArgumentException("Expected verticalFraction number");
        float verticalFraction = ((Number) rawVertical).floatValue();
        List<WorkspaceMode> quickSwitchModes;
        if (version >= FLOATING_HUB_QUICK_SWITCH_MODES) {
            List<String> rawModes = strings(hub.getJSONArray("quickSwitchModes"));
            quickSwitchModes = new ArrayList<>(rawModes.size());
            for (String name : rawModes) {
                quickSwitchModes.add(WorkspaceMode.valueOf(name));
            }
        } else {
            if (hub.has("quickSwitchModes")) {
                throw new IllegalArgumentException("Unexpected floatingHub quickSwitchModes");
            }
            quickSwitchModes = FloatingHubConfig.DEFAULT_QUICK_SWITCH_MODES;
        }
        FloatingHubConfig.SwitchModeBehavior switchModeBehavior;
        if (version >= FLOATING_HUB_SWITCH_MODE_BEHAVIOR) {
            switchModeBehavior = FloatingHubConfig.SwitchModeBehavior.valueOf(
                    requiredString(hub, "switchModeBehavior"));
        } else {
            if (hub.has("switchModeBehavior")) {
                throw new IllegalArgumentException("Unexpected floatingHub switchModeBehavior");
            }
            switchModeBehavior = FloatingHubConfig.DEFAULT_SWITCH_MODE_BEHAVIOR;
        }
        FloatingHubConfig.Placement placement;
        if (version >= FLOATING_HUB_PLACEMENT) {
            placement = FloatingHubConfig.Placement.valueOf(requiredString(hub, "placement"));
        } else {
            if (hub.has("placement")) {
                throw new IllegalArgumentException("Unexpected floatingHub placement");
            }
            placement = FloatingHubConfig.DEFAULT_PLACEMENT;
        }
        FloatingHubConfig parsed = new FloatingHubConfig(
                actions, idleStyle, dockedRight, verticalFraction, quickSwitchModes, switchModeBehavior, placement);
        if (version < FLOATING_HUB_DEFAULT_ADD_APP
                && parsed.actions.size() == 2
                && parsed.actions.get(0) == FloatingHubConfig.Action.MENU
                && parsed.actions.get(1) == FloatingHubConfig.Action.SWITCH_MODE) {
            return parsed.withActions(FloatingHubConfig.DEFAULT_ACTIONS);
        }
        return parsed;
    }

    private JSONObject writeMenuPreferences(MenuPreferences preferences) throws JSONException {
        JSONArray hubActions = new JSONArray();
        for (FloatingHubConfig.Action action : preferences.floatingHub.actions) {
            hubActions.put(action.name());
        }
        JSONArray hubQuickModes = new JSONArray();
        for (WorkspaceMode mode : preferences.floatingHub.quickSwitchModes) {
            hubQuickModes.put(mode.name());
        }
        JSONObject hubJson = new JSONObject()
                .put("actions", hubActions)
                .put("idleStyle", preferences.floatingHub.idleStyle.name())
                .put("dockedRight", preferences.floatingHub.dockedRight)
                .put("verticalFraction", (double) preferences.floatingHub.verticalFraction)
                .put("quickSwitchModes", hubQuickModes)
                .put("switchModeBehavior", preferences.floatingHub.switchModeBehavior.name())
                .put("placement", preferences.floatingHub.placement.name());
        JSONArray sectionOrder = new JSONArray();
        for (AppPickerPreferences.Section section : preferences.appPicker.sectionOrder) {
            sectionOrder.put(section.name());
        }
        JSONArray enabledSections = new JSONArray();
        for (AppPickerPreferences.Section section : preferences.appPicker.sectionOrder) {
            if (preferences.appPicker.isSectionEnabled(section)) enabledSections.put(section.name());
        }
        JSONObject appPickerJson = new JSONObject()
                .put("sectionOrder", sectionOrder)
                .put("enabledSections", enabledSections)
                .put("comboStyle", preferences.appPicker.comboStyle.name())
                .put("libraryLayout", preferences.appPicker.libraryLayout.name())
                .put("gridDensity", preferences.appPicker.gridDensity.name())
                .put("sortOrder", preferences.appPicker.sortOrder.name())
                .put("favoriteApps", new JSONArray(preferences.appPicker.favoriteApps));
        return new JSONObject()
                .put("railKeepActive", preferences.railKeepActive)
                .put("workspaceFullscreen", preferences.workspaceFullscreen)
                .put("workspaceMode", preferences.workspaceMode.name())
                .put("parallelMode", preferences.parallelMode)
                .put("touchGesturesEnabled", preferences.touchGesturesEnabled)
                .put("screenOnMode", preferences.screenOnMode.name())
                .put("powerOverlay", preferences.powerOverlay)
                .put("parallelMenusPinned", preferences.parallelMenusPinned)
                .put("menuSlots", writeMenuSlots(preferences.slots))
                .put("notificationTargets", writeNotificationTargets(preferences.notificationTargets))
                .put("parallelDockRight", preferences.dockPosition.right())
                .put("parallelDockHeightPermille", preferences.dockPosition.heightPermille())
                .put("floatingHub", hubJson)
                .put("appPicker", appPickerJson)
                .put("defaultWorkspaceMode", preferences.defaultWorkspaceMode == null
                        ? JSONObject.NULL : preferences.defaultWorkspaceMode.name())
                .put("deepPressDrag", new JSONObject()
                        .put("enabled", preferences.deepPressDrag.enabled)
                        .put("holdDurationMs", preferences.deepPressDrag.holdDurationMs)
                        .put("twoFingerDrag", preferences.deepPressDrag.twoFingerDrag))
                .put("hyperLandscapeVertical", preferences.hyperLandscapeVertical)
                .put("oneStepSideSlots", preferences.oneStepSideSlots)
                .put("oneStepTheme", preferences.oneStepTheme.name())
                .put("windows", writeWindows(preferences.windows));
    }

    private JSONObject writeWindows(WindowPreferences preferences) throws JSONException {
        JSONArray options = new JSONArray();
        for (WindowPreferences.Option option : preferences.options) options.put(option.name());
        JSONArray ratios = new JSONArray();
        for (Map.Entry<WindowPreferences.AppKey, WindowPreferences.Ratio> entry : preferences.desktopRatios.entrySet()) {
            WindowPreferences.AppKey app = entry.getKey();
            WindowPreferences.Ratio ratio = entry.getValue();
            ratios.put(new JSONObject().put("package", app.packageName()).put("userId", app.userId())
                    .put("aspect", jsonFloat(ratio.aspect())).put("locked", ratio.locked())
                    .put("area", jsonFloat(ratio.areaFraction())).put("form", ratio.form().name()));
        }
        JSONArray preserved = new JSONArray();
        for (WindowPreferences.AppKey app : preferences.preserveLongPress)
            preserved.put(new JSONObject().put("package", app.packageName()).put("userId", app.userId()));
        return new JSONObject().put("options", options).put("iconSize", preferences.iconSize.name())
                .put("screenOrientation", preferences.screenOrientation.name())
                .put("taskbarHeight", preferences.taskbarHeight.name())
                .put("desktopTray", writeDesktopTray(preferences.desktopTray))
                .put("desktopRatios", ratios).put("preserveLongPress", preserved);
    }

    private JSONObject writeDesktopTray(DesktopTrayPreferences tray) throws JSONException {
        JSONObject value = new JSONObject();
        for (DesktopTrayPreferences.Item item : DesktopTrayPreferences.Item.values()) {
            value.put(item.name(), tray.placement(item).name());
        }
        return value;
    }

    private DesktopTrayPreferences readDesktopTray(JSONObject value) throws JSONException {
        java.util.EnumMap<DesktopTrayPreferences.Item, DesktopTrayPreferences.Placement> placements =
                new java.util.EnumMap<>(DesktopTrayPreferences.Item.class);
        if (value.length() != DesktopTrayPreferences.Item.values().length) {
            throw new IllegalArgumentException("Invalid desktop tray format");
        }
        for (java.util.Iterator<String> keys = value.keys(); keys.hasNext(); ) {
            String key = keys.next();
            DesktopTrayPreferences.Item item = DesktopTrayPreferences.Item.valueOf(key);
            DesktopTrayPreferences.Placement placement =
                    DesktopTrayPreferences.Placement.valueOf(requiredString(value, key));
            if (placements.put(item, placement) != null) {
                throw new IllegalArgumentException("Duplicate desktop tray item");
            }
        }
        return new DesktopTrayPreferences(placements);
    }

    private WindowPreferences readWindows(JSONObject value, int version) throws JSONException {
        java.util.EnumSet<WindowPreferences.Option> options = java.util.EnumSet.noneOf(WindowPreferences.Option.class);
        JSONArray choices = value.getJSONArray("options");
        for (int i = 0; i < choices.length(); i++) {
            if (!(choices.get(i) instanceof String name))
                throw new IllegalArgumentException("Invalid window option");
            WindowPreferences.Option option = WindowPreferences.Option.valueOf(name);
            if (option == WindowPreferences.Option.PC_FOUR_FINGER_BACK && version < PC_FOUR_FINGER_BACK)
                throw new IllegalArgumentException("Unexpected window option for schema version");
            if (!options.add(option))
                throw new IllegalArgumentException("Invalid window option");
        }
        Map<WindowPreferences.AppKey, WindowPreferences.Ratio> ratios = new LinkedHashMap<>();
        JSONArray items = value.getJSONArray("desktopRatios");
        boolean hasForm = version >= DESKTOP_WINDOW_FORM;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            WindowPreferences.AppKey app = new WindowPreferences.AppKey(
                    requiredString(item, "package"), requiredInt(item, "userId"));
            if (hasForm != item.has("area") || hasForm != item.has("form"))
                throw new IllegalArgumentException("Unexpected desktop ratio format");
            if (ratios.containsKey(app)) throw new IllegalArgumentException("Invalid desktop ratio");
            double rawAspect = requiredFiniteNumber(item, "aspect");
            boolean validAspect = rawAspect == 0d || rawAspect == (double) .01f
                    || (rawAspect >= .01d && rawAspect <= 100d);
            if (!validAspect) throw new IllegalArgumentException("Invalid desktop ratio");
            boolean locked = requiredBoolean(item, "locked");
            if (hasForm) {
                double rawArea = requiredFiniteNumber(item, "area");
                if (rawArea < 0d || rawArea > 1d || (rawArea > 0d && (float) rawArea == 0f))
                    throw new IllegalArgumentException("Invalid desktop area");
                WindowPreferences.Form form = WindowPreferences.Form.valueOf(requiredString(item, "form"));
                ratios.put(app, new WindowPreferences.Ratio((float) rawAspect, locked, (float) rawArea, form));
            } else {
                ratios.put(app, new WindowPreferences.Ratio((float) rawAspect, locked));
            }
        }
        java.util.Set<WindowPreferences.AppKey> preserved = new java.util.LinkedHashSet<>();
        JSONArray apps = value.getJSONArray("preserveLongPress");
        for (int i = 0; i < apps.length(); i++) {
            JSONObject item = apps.getJSONObject(i);
            if (!preserved.add(new WindowPreferences.AppKey(requiredString(item, "package"), requiredInt(item, "userId"))))
                throw new IllegalArgumentException("Duplicate long press preference");
        }
        if ((version >= SCREEN_ORIENTATION) != value.has("screenOrientation"))
            throw new IllegalArgumentException("Unexpected screen orientation format");
        WindowPreferences.ScreenOrientation orientation = version >= SCREEN_ORIENTATION
                ? WindowPreferences.ScreenOrientation.valueOf(requiredString(value, "screenOrientation"))
                : WindowPreferences.ScreenOrientation.AUTO;
        if ((version >= TASKBAR_HEIGHT) != value.has("taskbarHeight"))
            throw new IllegalArgumentException("Unexpected taskbar height format");
        WindowPreferences.TaskbarHeight taskbarHeight = version >= TASKBAR_HEIGHT
                ? WindowPreferences.TaskbarHeight.valueOf(requiredString(value, "taskbarHeight"))
                : WindowPreferences.DEFAULT.taskbarHeight;
        if ((version >= DESKTOP_TRAY) != value.has("desktopTray"))
            throw new IllegalArgumentException("Unexpected desktop tray format");
        DesktopTrayPreferences desktopTray = version >= DESKTOP_TRAY
                ? readDesktopTray(value.getJSONObject("desktopTray"))
                : DesktopTrayPreferences.DEFAULT;
        return new WindowPreferences(options, WindowPreferences.IconSize.valueOf(requiredString(value, "iconSize")),
                ratios, preserved, orientation, taskbarHeight, desktopTray);
    }

    private static double jsonFloat(float value) {
        return Double.parseDouble(Float.toString(value == 0f ? 0f : value));
    }

    private static double requiredFiniteNumber(JSONObject value, String key) throws JSONException {
        Object item = value.get(key);
        if (!(item instanceof Number number)) throw new IllegalArgumentException("Expected number");
        double raw = number.doubleValue();
        if (!Double.isFinite(raw)) throw new IllegalArgumentException("Expected finite number");
        return raw;
    }

    private boolean requiredBoolean(JSONObject value, String key) throws JSONException {
        Object item = value.get(key);
        if (!(item instanceof Boolean)) throw new IllegalArgumentException("Expected boolean");
        return (Boolean) item;
    }

    private int requiredInt(JSONObject value, String key) throws JSONException {
        Object item = value.get(key);
        if (!(item instanceof Integer)) throw new IllegalArgumentException("Expected integer");
        return (Integer) item;
    }

    private Map<String, WorkspaceLibrary.PortraitChoice> readPortraitChoices(JSONObject value) throws JSONException {
        Map<String, WorkspaceLibrary.PortraitChoice> choices = new LinkedHashMap<>();
        for (java.util.Iterator<String> keys = value.keys(); keys.hasNext();) {
            String packageName = keys.next();
            choices.put(packageName, WorkspaceLibrary.PortraitChoice.valueOf(requiredString(value, packageName)));
        }
        return choices;
    }

    private Map<String, AppDisplayProfile> readDisplayProfiles(JSONObject value, int version) throws JSONException {
        Map<String, AppDisplayProfile> profiles = new LinkedHashMap<>();
        for (java.util.Iterator<String> keys = value.keys(); keys.hasNext();) {
            String packageName = keys.next();
            JSONObject item = value.getJSONObject(packageName);
            AppDisplayProfile.Mode mode = AppDisplayProfile.Mode.valueOf(requiredString(item, "mode"));
            if (mode == AppDisplayProfile.Mode.LANDSCAPE && version < WINDOW_PREFERENCES)
                throw new IllegalArgumentException("Unexpected landscape profile");
            AppDisplayProfile.Scale scale = AppDisplayProfile.Scale.valueOf(requiredString(item, "scale"));
            profiles.put(packageName, new AppDisplayProfile(mode, scale));
        }
        return profiles;
    }

    private Map<String, ImeWidthCompatChoice> readImeWidthCompat(JSONObject value) throws JSONException {
        Map<String, ImeWidthCompatChoice> choices = new LinkedHashMap<>();
        for (java.util.Iterator<String> keys = value.keys(); keys.hasNext();) {
            String packageName = keys.next();
            choices.put(packageName, ImeWidthCompatChoice.valueOf(requiredString(value, packageName)));
        }
        return choices;
    }

    public WorkspaceLibrary migrateLegacy(String components) throws IOException {
        return migrateLegacy(components, Collections.emptyMap());
    }

    public WorkspaceLibrary migrateLegacy(String components, Map<Integer, String> legacyParallelPresets) throws IOException {
        try {
            JSONArray values = new JSONArray(components);
            List<WorkspaceCard> cards = new ArrayList<>();
            HashSet<String> packages = new HashSet<>();
            for (int i = 0; i < values.length(); i++) {
                if (!(values.get(i) instanceof String)) continue;
                AppTarget app;
                try { app = new AppTarget(values.getString(i)); }
                catch (IllegalArgumentException invalid) { continue; }
                if (packages.add(app.packageName)) cards.add(WorkspaceCard.single(UUID.randomUUID().toString(), app));
            }
            return new WorkspaceLibrary(new WorkspaceDefinition(WorkspaceDefinition.CURRENT_ID, "当前工作台",
                    cards, WorkspaceStyle.DEFAULT), Collections.emptyList())
                    .withParallelLayouts(ParallelLayoutPreferences.fromLegacyPresets(legacyParallelPresets));
        } catch (JSONException error) { throw new IOException("旧工作台列表无法读取，原数据已保留", error); }
    }

    private WorkspaceDefinition readDefinition(JSONObject value, int version, boolean requireTopRail, SchemaFormat format) throws JSONException {
        JSONObject style = value.getJSONObject("style");
        int cardMode=version>=9?requiredInt(style,"cardMode"):version>=2&&style.getBoolean("compactCards")?WorkspaceStyle.CARDS_COMPACT:WorkspaceStyle.CARDS_DEFAULT;
        boolean topRailInPhonePortrait=version>=16?requiredBoolean(style,"topRailInPhonePortrait"):true;
        boolean railHidden=version>=20?requiredBoolean(style,"railHidden"):false;
        boolean topRail;
        if (requireTopRail) {
            topRail = requiredBoolean(style, "topRail");
        } else if (version == 23 && style.has("topRail")) {
            throw new IllegalArgumentException("Inconsistent topRail format");
        } else {
            topRail = false;
        }
        boolean bottomRail=version>=24?requiredBoolean(style,"bottomRail"):false;
        boolean bottomRailInPhonePortrait=version>=24?requiredBoolean(style,"bottomRailInPhonePortrait"):false;
        int portraitRailDp = style.getInt("portraitRailDp");
        int landscapeRailDp = style.getInt("landscapeRailDp");
        float maxRailFraction = (float) style.getDouble("maxRailFraction");
        int customPortraitRailDp = portraitRailDp;
        int customLandscapeRailDp = landscapeRailDp;
        int customPortraitHorizontalRailDp = WorkspaceStyle.DEFAULT_HORIZONTAL_RAIL_DP;
        int customLandscapeHorizontalRailDp = WorkspaceStyle.DEFAULT_HORIZONTAL_RAIL_DP;
        if (format.hasCustomRailDimensions) {
            customPortraitRailDp = requiredInt(style, "customPortraitRailDp");
            customLandscapeRailDp = requiredInt(style, "customLandscapeRailDp");
            customPortraitHorizontalRailDp = requiredInt(style, "customPortraitHorizontalRailDp");
            customLandscapeHorizontalRailDp = requiredInt(style, "customLandscapeHorizontalRailDp");
        } else {
            if (cardMode == WorkspaceStyle.CARDS_CUSTOM)
                throw new IllegalArgumentException("Invalid legacy card mode");
            if (style.has("customPortraitRailDp") || style.has("customLandscapeRailDp")
                    || style.has("customPortraitHorizontalRailDp") || style.has("customLandscapeHorizontalRailDp"))
                throw new IllegalArgumentException("Unexpected custom rail dimensions");
            if (!Float.isFinite(maxRailFraction) || maxRailFraction < .1f || maxRailFraction > .4f)
                throw new IllegalArgumentException("Invalid rail dimensions");
            boolean legacyCustomSlider = maxRailFraction >= .35f - .001f
                    && (landscapeRailDp != WorkspaceStyle.DEFAULT_LANDSCAPE_RAIL_DP
                    || portraitRailDp != WorkspaceStyle.DEFAULT_PORTRAIT_RAIL_DP);
            if (legacyCustomSlider) {
                if (cardMode == WorkspaceStyle.CARDS_DEFAULT) cardMode = WorkspaceStyle.CARDS_CUSTOM;
                portraitRailDp = WorkspaceStyle.DEFAULT_PORTRAIT_RAIL_DP;
                landscapeRailDp = WorkspaceStyle.DEFAULT_LANDSCAPE_RAIL_DP;
                maxRailFraction = WorkspaceStyle.DEFAULT_MAX_RAIL_FRACTION;
            }
        }
        WorkspaceStyle preferences = new WorkspaceStyle(style.getInt("backgroundStart"), style.getInt("backgroundMiddle"),
                style.getInt("backgroundEnd"), portraitRailDp, landscapeRailDp,
                maxRailFraction,version>=2&&style.getBoolean("railRight"),cardMode,
                version>=2?(float)style.getDouble("primaryScale"):1f,version>=2?style.getString("backgroundUri"):"",
                version>=3?(float)style.getDouble("aspectRatio"):0,version>=4&&style.getBoolean("wallpaperBackground"),
                WorkspaceStyle.RailEdge.fromFlags(topRailInPhonePortrait,bottomRailInPhonePortrait),railHidden,
                WorkspaceStyle.RailEdge.fromFlags(topRail,bottomRail),
                version >= UNIFIED_PREFERENCES && requiredBoolean(style, "flatRail"),
                customPortraitRailDp, customLandscapeRailDp,
                customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
        List<WorkspaceCard> cards = readCards(value, version);
        WorkspaceOptions options=WorkspaceOptions.DEFAULT;
        if(version>=7) options=readOptions(value.getJSONObject("options"),version,format);
        return new WorkspaceDefinition(value.getString("id"),value.getString("name"),cards,preferences,options);
    }

    private List<String> strings(JSONArray values)throws JSONException {List<String> result=new ArrayList<>();for(int i=0;i<values.length();i++){if(!(values.get(i) instanceof String))throw new IllegalArgumentException("Expected string");result.add(values.getString(i));}return result;}

    private WorkspaceOptions readOptions(JSONObject options, int version, SchemaFormat format) throws JSONException {
        if ((version >= OPEN_CANVAS_LAYOUT) != options.has("openCanvas"))
            throw new IllegalArgumentException("Unexpected Open Canvas layout");
        List<String> recent = strings(options.getJSONArray("recentApps"));
        List<String> minimized = strings(options.getJSONArray("minimizedWindows"));
        LinkedHashSet<String> minimizedIds = new LinkedHashSet<>(minimized);
        if (minimizedIds.size() != minimized.size()) throw new IllegalArgumentException("Duplicate minimized window");
        boolean visible = options.getBoolean("dockVisible"), autoHide = options.getBoolean("dockAutoHide");
        if (version < 10) return new WorkspaceOptions(strings(options.getJSONArray("pinnedApps")), recent, minimizedIds, visible, autoHide);

        List<DockEntry> entries = new ArrayList<>();
        JSONArray items = options.getJSONArray("dockEntries");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            switch (requiredString(item, "kind")) {
                case "app":
                    entries.add(DockEntry.app(requiredString(item, "component")));
                    break;
                case "folder":
                    entries.add(DockEntry.folder(requiredString(item, "id"), requiredString(item, "name"),
                            strings(item.getJSONArray("members"))));
                    break;
                default:
                    throw new IllegalArgumentException("Invalid Dock entry kind");
            }
        }
        if (!format.hasParallelVisibleCards && options.has("parallelVisibleCards"))
            throw new IllegalArgumentException("Unexpected parallel card list");
        List<String> parallelVisible = format.hasParallelVisibleCards
                ? strings(options.getJSONArray("parallelVisibleCards")) : Collections.emptyList();
        WorkspaceOptions result = WorkspaceOptions.fromDockEntries(entries, recent, minimizedIds, visible, autoHide, parallelVisible);
        return version < OPEN_CANVAS_LAYOUT ? result : result.withOpenCanvas(readOpenCanvas(options.getJSONObject("openCanvas")));
    }

    private OpenCanvasPreferences readOpenCanvas(JSONObject value) throws JSONException {
        OpenCanvasPair pair = new OpenCanvasPair(OpenCanvasPair.Axis.valueOf(requiredString(value, "axis")),
                (float) requiredFiniteNumber(value, "split"), (float) requiredFiniteNumber(value, "firstLarge"),
                (float) requiredFiniteNumber(value, "secondLarge"));
        return new OpenCanvasPreferences(requiredInt(value, "pairMask"), requiredInt(value, "trioMask"), pair,
                strings(value.getJSONArray("slots")), requiredString(value, "focus"), strings(value.getJSONArray("pairOrder")));
    }

    private JSONObject writeOpenCanvas(OpenCanvasPreferences value) throws JSONException {
        OpenCanvasPair pair = value.pair();
        return new JSONObject().put("pairMask", value.pairMask()).put("trioMask", value.trioMask())
                .put("slots", new JSONArray(value.slots())).put("focus", value.focus())
                .put("pairOrder", new JSONArray(value.pairOrder()))
                .put("axis", pair.axis().name()).put("split", jsonFloat(pair.split()))
                .put("firstLarge", jsonFloat(pair.firstLarge())).put("secondLarge", jsonFloat(pair.secondLarge()));
    }

    private String requiredString(JSONObject value, String key) throws JSONException {
        Object item = value.get(key);
        if (!(item instanceof String)) throw new IllegalArgumentException("Expected string");
        return (String) item;
    }

    private JSONObject writeOptions(WorkspaceOptions options) throws JSONException {
        JSONArray entries = new JSONArray();
        for (DockEntry entry : options.dockEntries) {
            if (entry.isFolder()) {
                entries.put(new JSONObject().put("kind", "folder").put("id", entry.id).put("name", entry.name)
                        .put("members", new JSONArray(entry.members)));
            } else {
                entries.put(new JSONObject().put("kind", "app").put("component", entry.component));
            }
        }
        return new JSONObject().put("dockEntries", entries).put("recentApps", new JSONArray(options.recentApps))
                .put("parallelVisibleCards", new JSONArray(options.parallelVisibleCards))
                .put("openCanvas", writeOpenCanvas(options.openCanvas))
                .put("minimizedWindows", new JSONArray(options.minimizedWindows))
                .put("dockVisible", options.dockVisible).put("dockAutoHide", options.dockAutoHide);
    }

    private JSONObject writeDefinition(WorkspaceDefinition definition) throws JSONException {
        WorkspaceStyle style = definition.style;
        JSONObject preferences = new JSONObject().put("backgroundStart", style.backgroundStart)
                .put("backgroundMiddle", style.backgroundMiddle).put("backgroundEnd", style.backgroundEnd)
                .put("portraitRailDp", style.portraitRailDp).put("landscapeRailDp", style.landscapeRailDp)
                .put("maxRailFraction", (double) style.maxRailFraction).put("railRight",style.railRight)
                .put("cardMode",style.cardMode).put("primaryScale",(double)style.primaryScale).put("backgroundUri",style.backgroundUri).put("aspectRatio",(double)style.aspectRatio)
                .put("wallpaperBackground",style.wallpaperBackground).put("topRailInPhonePortrait",style.topRailInPhonePortrait)
                .put("flatRail",style.flatRail).put("railHidden",style.railHidden).put("topRail",style.topRail)
                .put("bottomRail",style.railEdge==WorkspaceStyle.RailEdge.BOTTOM)
                .put("bottomRailInPhonePortrait",style.phonePortraitEdge==WorkspaceStyle.RailEdge.BOTTOM)
                .put("customPortraitRailDp",style.customPortraitRailDp)
                .put("customLandscapeRailDp",style.customLandscapeRailDp)
                .put("customPortraitHorizontalRailDp",style.customPortraitHorizontalRailDp)
                .put("customLandscapeHorizontalRailDp",style.customLandscapeHorizontalRailDp);
        JSONArray cards = writeCards(definition.cards);
        return new JSONObject().put("id", definition.id).put("name", definition.name).put("cards", cards)
                .put("style", preferences).put("options", writeOptions(definition.options));
    }

    private List<WorkspaceCard> readCards(JSONObject value, int version) throws JSONException {
        List<WorkspaceCard> cards = new ArrayList<>();
        JSONArray items = value.getJSONArray("cards");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            List<AppTarget> apps = new ArrayList<>();
            JSONArray targets = item.getJSONArray("apps");
            for (int j = 0; j < targets.length(); j++) {
                if(version>=6){JSONObject target=targets.getJSONObject(j);apps.add(new AppTarget(target.getString("id"),target.getString("component"),version>=13?target.optInt("userId",0):0));}
                else apps.add(new AppTarget(targets.getString(j)));
            }
            Map<String,WindowPlacement> placements=new LinkedHashMap<>();
            if(version>=5){
                JSONObject positions=item.getJSONObject("placements");
                for(java.util.Iterator<String> keys=positions.keys();keys.hasNext();){
                    String key=keys.next();
                    JSONObject p=positions.getJSONObject(key);
                    placements.put(key,new WindowPlacement((float)p.getDouble("x"),(float)p.getDouble("y"),(float)p.getDouble("width"),(float)p.getDouble("height"),version>=6?p.getInt("order"):0));
                }
                if(placements.size()!=apps.size())throw new IllegalArgumentException("Missing window placement");
            }
            Map<String,Float> weights;
            if(version>=8){weights=new LinkedHashMap<>();JSONObject panes=item.getJSONObject("paneWeights");
                for(java.util.Iterator<String> keys=panes.keys();keys.hasNext();){String key=keys.next();weights.put(key,(float)panes.getDouble(key));}}
            else weights=cn.paperfly.workbench.model.SplitWeights.legacy(apps,version>=2?(float)item.getDouble("firstWeight"):.5f);
            cards.add(new WorkspaceCard(item.getString("id"), apps, version>=6?item.getString("focusedWindowId"):new AppTarget(item.getString("focusedComponent")).id,
                    weights,version>=2?item.getInt("axis"):0,version>=5&&item.getBoolean("freeform"),placements));
        }
        return cards;
    }

    private JSONArray writeCards(List<WorkspaceCard> members) throws JSONException {
        JSONArray cards = new JSONArray();
        for (WorkspaceCard card : members) {
            JSONArray apps = new JSONArray();
            for (AppTarget app : card.apps) {
                JSONObject target = new JSONObject().put("id",app.id).put("component",app.component);
                if (app.userId != 0) target.put("userId",app.userId);
                apps.put(target);
            }
            JSONObject positions=new JSONObject();
            for(Map.Entry<String,WindowPlacement> entry:card.placements.entrySet()){
                WindowPlacement p=entry.getValue();positions.put(entry.getKey(),new JSONObject().put("x",(double)p.x).put("y",(double)p.y).put("width",(double)p.width).put("height",(double)p.height).put("order",p.order));
            }
            JSONObject weights=new JSONObject();for(Map.Entry<String,Float> entry:card.paneWeights.entrySet())weights.put(entry.getKey(),(double)entry.getValue());
            cards.put(new JSONObject().put("id", card.id).put("apps", apps).put("focusedWindowId", card.focusedWindowId).put("paneWeights",weights).put("axis",card.axis).put("freeform",card.freeform).put("placements",positions));
        }
        return cards;
    }

    private SceneLibrary readScenes(JSONObject value, WorkspaceDefinition current) throws JSONException {
        List<ScenePreset> saved = new ArrayList<>();
        JSONArray list = value.getJSONArray("saved");
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            saved.add(readScene(item, readCards(item, SCHEMA_VERSION)));
        }
        ScenePreset active = null;
        if (value.get("active") != JSONObject.NULL) {
            JSONObject item = value.getJSONObject("active");
            List<WorkspaceCard> cards = new ArrayList<>();
            for (String id : strings(item.getJSONArray("cardIds"))) {
                WorkspaceCard match = null;
                for (WorkspaceCard c : current.cards) if (id.equals(c.id)) match = c;
                if (match == null) throw new IllegalArgumentException("Missing scene card");
                cards.add(match);
            }
            active = readScene(item, cards);
        }
        JSONObject regions = value.getJSONObject("crops");
        Map<String,CropRegion> crops = new LinkedHashMap<>();
        for (java.util.Iterator<String> keys = regions.keys(); keys.hasNext();) {
            String key = keys.next();
            JSONArray box = regions.getJSONArray(key);
            if (box.length() != 4) throw new IllegalArgumentException("Invalid crop");
            for (int i = 0; i < 4; i++)
                if (!(box.get(i) instanceof Number)) throw new IllegalArgumentException("Invalid crop coordinate");
            crops.put(key, new CropRegion((float) box.getDouble(0), (float) box.getDouble(1),
                    (float) box.getDouble(2), (float) box.getDouble(3)));
        }
        return new SceneLibrary(saved, active, crops);
    }

    private ScenePreset readScene(JSONObject item, List<WorkspaceCard> cards) throws JSONException {
        if (!(item.get("slots") instanceof Integer) || !(item.get("percent") instanceof Integer))
            throw new IllegalArgumentException("Invalid scene proportions");
        return new ScenePreset(requiredString(item, "id"), requiredString(item, "name"),
                ScenePreset.Kind.valueOf(requiredString(item, "kind")), item.getInt("slots"),
                item.getInt("percent"), cards);
    }

    private JSONObject writeScene(ScenePreset scene) throws JSONException {
        return new JSONObject().put("id", scene.id).put("name", scene.name).put("kind", scene.kind.name())
                .put("slots", scene.slots).put("percent", scene.percent);
    }

    private JSONObject writeScenes(SceneLibrary scenes) throws JSONException {
        JSONArray list = new JSONArray();
        for (ScenePreset scene : scenes.saved)
            list.put(writeScene(scene).put("cards", writeCards(scene.cards)));
        Object active = JSONObject.NULL;
        if (scenes.active != null) {
            JSONArray ids = new JSONArray();
            for (WorkspaceCard card : scenes.active.cards) ids.put(card.id);
            active = writeScene(scenes.active).put("cardIds", ids);
        }
        JSONObject crops = new JSONObject();
        for (Map.Entry<String,CropRegion> entry : scenes.crops.entrySet()) {
            CropRegion r = entry.getValue();
            crops.put(entry.getKey(), new JSONArray().put((double) r.left).put((double) r.top)
                    .put((double) r.right).put((double) r.bottom));
        }
        return new JSONObject().put("saved", list).put("active", active).put("crops", crops);
    }
}
