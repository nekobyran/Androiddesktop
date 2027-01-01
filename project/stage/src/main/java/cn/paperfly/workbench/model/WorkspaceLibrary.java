package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Auto-saved current draft and explicitly saved recipes have separate ownership. */
public final class WorkspaceLibrary {
    public enum PortraitChoice { FOLLOW, PORTRAIT }

    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*");
    public final WorkspaceDefinition current;
    public final List<WorkspaceDefinition> saved;
    public final Map<String, PortraitChoice> portraitChoices;
    public final Map<String, AppDisplayProfile> displayProfiles;
    public final Map<String, ImeWidthCompatChoice> imeWidthCompat;
    public final boolean autoImportRecentApps;
    public final MenuPreferences menuPreferences;
    public final ReloadAppPolicy reloadAppPolicy;
    public final DesktopGestures desktopGestures;
    public final DesktopShortcuts desktopShortcuts;
    public final SceneLibrary scenes;
    public final ParallelLayoutPreferences parallelLayouts;

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved) {
        this(current, saved, Collections.emptyMap());
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices) {
        this(current, saved, portraitChoices, false);
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps) {
        this(current, saved, portraitChoices, autoImportRecentApps, MenuPreferences.DEFAULT,
                profilesFromChoices(portraitChoices), ReloadAppPolicy.DEFAULT, Collections.emptyMap());
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences) {
        this(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                profilesFromChoices(portraitChoices), ReloadAppPolicy.DEFAULT, Collections.emptyMap());
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences,
                            Map<String, AppDisplayProfile> displayProfiles) {
        this(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                displayProfiles, ReloadAppPolicy.DEFAULT, Collections.emptyMap());
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences,
                            Map<String, AppDisplayProfile> displayProfiles,
                            ReloadAppPolicy reloadAppPolicy) {
        this(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                displayProfiles, reloadAppPolicy, Collections.emptyMap());
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences,
                            Map<String, AppDisplayProfile> displayProfiles,
                            ReloadAppPolicy reloadAppPolicy,
                            Map<String, ImeWidthCompatChoice> imeWidthCompat) {
        this(current, saved, portraitChoices, autoImportRecentApps, menuPreferences, displayProfiles,
                reloadAppPolicy, imeWidthCompat, DesktopGestures.OFF);
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences,
                            Map<String, AppDisplayProfile> displayProfiles,
                            ReloadAppPolicy reloadAppPolicy,
                            Map<String, ImeWidthCompatChoice> imeWidthCompat, DesktopGestures desktopGestures) {
        this(current, saved, portraitChoices, autoImportRecentApps, menuPreferences, displayProfiles,
                reloadAppPolicy, imeWidthCompat, desktopGestures, SceneLibrary.EMPTY);
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences,
                            Map<String, AppDisplayProfile> displayProfiles,
                            ReloadAppPolicy reloadAppPolicy,
                            Map<String, ImeWidthCompatChoice> imeWidthCompat, DesktopGestures desktopGestures,
                            SceneLibrary scenes) {
        this(current, saved, portraitChoices, autoImportRecentApps, menuPreferences, displayProfiles,
                reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, ParallelLayoutPreferences.DEFAULT);
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences,
                            Map<String, AppDisplayProfile> displayProfiles,
                            ReloadAppPolicy reloadAppPolicy,
                            Map<String, ImeWidthCompatChoice> imeWidthCompat, DesktopGestures desktopGestures,
                            SceneLibrary scenes, ParallelLayoutPreferences parallelLayouts) {
        this(current, saved, portraitChoices, autoImportRecentApps, menuPreferences, displayProfiles,
                reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, DesktopShortcuts.EMPTY);
    }

    public WorkspaceLibrary(WorkspaceDefinition current, List<WorkspaceDefinition> saved,
                            Map<String, PortraitChoice> portraitChoices, boolean autoImportRecentApps,
                            MenuPreferences menuPreferences,
                            Map<String, AppDisplayProfile> displayProfiles,
                            ReloadAppPolicy reloadAppPolicy,
                            Map<String, ImeWidthCompatChoice> imeWidthCompat, DesktopGestures desktopGestures,
                            SceneLibrary scenes, ParallelLayoutPreferences parallelLayouts,
                            DesktopShortcuts desktopShortcuts) {
        if (desktopShortcuts == null) throw new IllegalArgumentException("Invalid desktop shortcuts");
        this.desktopShortcuts = desktopShortcuts;
        if (parallelLayouts == null) throw new IllegalArgumentException("Invalid parallel layouts");
        this.parallelLayouts = parallelLayouts;
        this.scenes = scenes.forDraft(current);
        if (desktopGestures == null) throw new IllegalArgumentException("Invalid gesture setting");
        this.desktopGestures = desktopGestures;
        if (!WorkspaceDefinition.CURRENT_ID.equals(current.id)) throw new IllegalArgumentException("Invalid draft ID");
        if (menuPreferences == null) throw new IllegalArgumentException("Invalid menu preferences");
        if (reloadAppPolicy == null) throw new IllegalArgumentException("Invalid reload policy");
        if (imeWidthCompat == null) throw new IllegalArgumentException("Invalid IME compatibility map");
        HashSet<String> ids = new HashSet<>();
        ids.add(current.id);
        for (WorkspaceDefinition definition : saved)
            if (!ids.add(definition.id)) throw new IllegalArgumentException("Duplicate workspace ID");
        this.current = current;
        this.saved = Collections.unmodifiableList(new ArrayList<>(saved));
        Map<String, PortraitChoice> choices = new LinkedHashMap<>();
        for (Map.Entry<String, PortraitChoice> entry : portraitChoices.entrySet()) {
            validatePackageName(entry.getKey());
            if (entry.getValue() == null) throw new IllegalArgumentException("Invalid portrait choice");
            choices.put(entry.getKey(), entry.getValue());
        }
        Map<String, AppDisplayProfile> profiles = new LinkedHashMap<>();
        for (Map.Entry<String, AppDisplayProfile> entry : displayProfiles.entrySet()) {
            validatePackageName(entry.getKey());
            AppDisplayProfile profile = entry.getValue();
            if (profile == null) throw new IllegalArgumentException("Invalid display profile");
            if (!profile.isDefault()) profiles.put(entry.getKey(), profile);
        }
        for (Map.Entry<String, PortraitChoice> entry : choices.entrySet()) {
            profiles.putIfAbsent(entry.getKey(), AppDisplayProfile.fromPortraitChoice(entry.getValue()));
        }
        for (Map.Entry<String, AppDisplayProfile> entry : profiles.entrySet()) {
            PortraitChoice derived = entry.getValue().toPortraitChoice();
            if (derived != null) choices.put(entry.getKey(), derived);
            else choices.remove(entry.getKey());
        }
        Map<String, ImeWidthCompatChoice> imeChoices = new LinkedHashMap<>();
        for (Map.Entry<String, ImeWidthCompatChoice> entry : imeWidthCompat.entrySet()) {
            validatePackageName(entry.getKey());
            ImeWidthCompatChoice choice = entry.getValue();
            if (choice == null) throw new IllegalArgumentException("Invalid IME compatibility choice");
            if (choice != ImeWidthCompatChoice.AUTO) imeChoices.put(entry.getKey(), choice);
        }
        this.portraitChoices = Collections.unmodifiableMap(choices);
        this.displayProfiles = Collections.unmodifiableMap(profiles);
        this.imeWidthCompat = Collections.unmodifiableMap(imeChoices);
        this.autoImportRecentApps = autoImportRecentApps;
        this.menuPreferences = menuPreferences;
        this.reloadAppPolicy = reloadAppPolicy;
    }

    private static Map<String, AppDisplayProfile> profilesFromChoices(Map<String, PortraitChoice> choices) {
        Map<String, AppDisplayProfile> profiles = new LinkedHashMap<>();
        for (Map.Entry<String, PortraitChoice> entry : choices.entrySet()) {
            validatePackageName(entry.getKey());
            if (entry.getValue() == null) throw new IllegalArgumentException("Invalid portrait choice");
            profiles.put(entry.getKey(), AppDisplayProfile.fromPortraitChoice(entry.getValue()));
        }
        return profiles;
    }

    public AppDisplayProfile displayProfile(String packageName) {
        AppDisplayProfile found = displayProfiles.get(packageName);
        return found == null ? AppDisplayProfile.DEFAULT : found;
    }

    public ImeWidthCompatChoice imeWidthCompat(String packageName) {
        if (packageName == null || packageName.isEmpty()) return ImeWidthCompatChoice.AUTO;
        ImeWidthCompatChoice found = imeWidthCompat.get(packageName);
        return found == null ? ImeWidthCompatChoice.AUTO : found;
    }

    public boolean shouldAutoImportRecentApps() {
        return autoImportRecentApps && current.cards.isEmpty();
    }

    public WorkspaceLibrary withDesktopShortcuts(DesktopShortcuts shortcuts) {
        return new WorkspaceLibrary(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                displayProfiles, reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, shortcuts);
    }

    public WorkspaceLibrary withParallelLayouts(ParallelLayoutPreferences layouts) {
        return parallelLayouts.equals(layouts) ? this
                : new WorkspaceLibrary(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                        displayProfiles, reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, layouts, desktopShortcuts);
    }

    public WorkspaceLibrary withScenes(SceneLibrary value) {
        return new WorkspaceLibrary(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                displayProfiles, reloadAppPolicy, imeWidthCompat, desktopGestures, value, parallelLayouts, desktopShortcuts);
    }

    public WorkspaceLibrary withAutoImportRecentApps(boolean enabled) {
        return autoImportRecentApps == enabled
                ? this
                : new WorkspaceLibrary(current, saved, portraitChoices, enabled, menuPreferences,
                        displayProfiles, reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, desktopShortcuts);
    }

    public WorkspaceLibrary withDesktopGestures(DesktopGestures gestures) {
        return desktopGestures == gestures ? this
                : new WorkspaceLibrary(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                        displayProfiles, reloadAppPolicy, imeWidthCompat, gestures, scenes, parallelLayouts, desktopShortcuts);
    }

    public WorkspaceLibrary withReloadAppPolicy(ReloadAppPolicy policy) {
        if (policy == null) throw new IllegalArgumentException("Invalid reload policy");
        return reloadAppPolicy == policy
                ? this
                : new WorkspaceLibrary(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                        displayProfiles, policy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, desktopShortcuts);
    }

    public WorkspaceLibrary withMenuPreferences(MenuPreferences preferences) {
        if (preferences == null) throw new IllegalArgumentException("Invalid menu preferences");
        return menuPreferences.equals(preferences)
                ? this
                : new WorkspaceLibrary(current, saved, portraitChoices, autoImportRecentApps, preferences,
                        displayProfiles, reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, desktopShortcuts);
    }

    public WorkspaceLibrary withCurrent(WorkspaceDefinition draft) {
        return new WorkspaceLibrary(draft, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                displayProfiles, reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, desktopShortcuts);
    }

    public WorkspaceLibrary withSaved(List<WorkspaceDefinition> recipes) {
        return new WorkspaceLibrary(current, recipes, portraitChoices, autoImportRecentApps, menuPreferences,
                displayProfiles, reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, desktopShortcuts);
    }

    /** Choices are shared across the draft and saved recipes. Null restores the undecided state. */
    public WorkspaceLibrary withPortraitChoice(String packageName, PortraitChoice choice) {
        validatePackageName(packageName);
        AppDisplayProfile existing = displayProfile(packageName);
        AppDisplayProfile.Mode nextMode = choice == null
                ? AppDisplayProfile.Mode.AUTO
                : (choice == PortraitChoice.FOLLOW ? AppDisplayProfile.Mode.FILL : AppDisplayProfile.Mode.PORTRAIT);
        return withDisplayProfile(packageName, existing.withMode(nextMode));
    }

    /** Per-app display shape & content scale, shared across workspaces without mutating saved recipes. */
    public WorkspaceLibrary withDisplayProfile(String packageName, AppDisplayProfile profile) {
        validatePackageName(packageName);
        AppDisplayProfile normalized = profile == null ? AppDisplayProfile.DEFAULT : profile;
        if (displayProfile(packageName).equals(normalized)) return this;
        Map<String, AppDisplayProfile> profiles = new LinkedHashMap<>(displayProfiles);
        if (normalized.isDefault()) profiles.remove(packageName);
        else profiles.put(packageName, normalized);
        Map<String, PortraitChoice> choices = new LinkedHashMap<>(portraitChoices);
        PortraitChoice mapped = normalized.toPortraitChoice();
        if (mapped == null) choices.remove(packageName);
        else choices.put(packageName, mapped);
        return new WorkspaceLibrary(current, saved, choices, autoImportRecentApps, menuPreferences,
                profiles, reloadAppPolicy, imeWidthCompat, desktopGestures, scenes, parallelLayouts, desktopShortcuts);
    }

    /** Per-IME width compatibility preference, shared across workspaces without mutating saved recipes. */
    public WorkspaceLibrary withImeWidthCompat(String packageName, ImeWidthCompatChoice choice) {
        validatePackageName(packageName);
        ImeWidthCompatChoice normalized = choice == null ? ImeWidthCompatChoice.AUTO : choice;
        if (imeWidthCompat(packageName) == normalized) return this;
        Map<String, ImeWidthCompatChoice> updated = new LinkedHashMap<>(imeWidthCompat);
        if (normalized == ImeWidthCompatChoice.AUTO) updated.remove(packageName);
        else updated.put(packageName, normalized);
        return new WorkspaceLibrary(current, saved, portraitChoices, autoImportRecentApps, menuPreferences,
                displayProfiles, reloadAppPolicy, updated, desktopGestures, scenes, parallelLayouts, desktopShortcuts);
    }

    static void validatePackageName(String packageName) {
        if (packageName == null || !PACKAGE_NAME.matcher(packageName).matches())
            throw new IllegalArgumentException("Invalid package name");
    }
}
