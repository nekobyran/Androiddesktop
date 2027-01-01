package cn.paperfly.workbench.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Global display choices. Neither a saved combination nor a task owns these preferences. */
public final class WindowPreferences {
    public enum Option {
        ONE_STEP_LEFT, HIDE_RAIL_ADD, HIDE_RAIL_BADGES, HORIZONTAL_HUB,
        HIDE_DESKTOP_ADD, COMPACT_DESKTOP_TITLE, LIGHTEN_WALLPAPER,
        PC_FOUR_FINGER_BACK
    }

    public enum ScreenOrientation { AUTO, LANDSCAPE, PORTRAIT }

    public enum IconSize { SMALL, STANDARD, LARGE }

    public enum TaskbarHeight {
        COMPACT(48), STANDARD(60), TALL(72);

        public final int dp;
        TaskbarHeight(int dp) { this.dp = dp; }
    }

    public record AppKey(String packageName, int userId) {
        public AppKey {
            WorkspaceLibrary.validatePackageName(packageName);
            if (userId < 0) throw new IllegalArgumentException("Invalid app user");
        }

        /** Earlier component lists accept names that cannot safely key a preference. */
        public static AppKey forTarget(AppTarget target) {
            try {
                return new AppKey(target.packageName, target.userId);
            } catch (IllegalArgumentException legacyName) {
                return null;
            }
        }
    }

    public enum Form { FREE, LEFT, RIGHT, FULL }

    /** Remembered PC window form and free-window content geometry, excluding title bar and position. */
    public record Ratio(float aspect, boolean locked, float areaFraction, Form form) {
        public static final float UNSET_AREA = 0f;

        public Ratio(float aspect, boolean locked) {
            this(aspect, locked, UNSET_AREA, Form.FREE);
        }

        public Ratio {
            Objects.requireNonNull(form, "Invalid desktop form");
            if (!Float.isFinite(aspect)) throw new IllegalArgumentException("Invalid desktop aspect");
            if (!Float.isFinite(areaFraction) || areaFraction < 0f || areaFraction > 1f)
                throw new IllegalArgumentException("Invalid desktop area");
            if (aspect == 0f) aspect = 0f;
            if (areaFraction == 0f) areaFraction = 0f;
            if (aspect == 0f) {
                if (form == Form.FREE || locked || areaFraction != 0f)
                    throw new IllegalArgumentException("Invalid desktop aspect");
            } else if (aspect < .01f || aspect > 100f) {
                throw new IllegalArgumentException("Invalid desktop aspect");
            }
        }

        public boolean hasAspect() { return aspect > 0f; }
        public boolean hasArea() { return areaFraction > 0f; }
    }

    public static final WindowPreferences DEFAULT = new WindowPreferences(
            Collections.emptySet(), IconSize.STANDARD, Collections.emptyMap(), Collections.emptySet());

    public final Set<Option> options;
    public final IconSize iconSize;
    public final TaskbarHeight taskbarHeight;
    public final ScreenOrientation screenOrientation;
    public final DesktopTrayPreferences desktopTray;
    public final Map<AppKey, Ratio> desktopRatios;
    public final Set<AppKey> preserveLongPress;

    public WindowPreferences(Set<Option> options, IconSize iconSize, Map<AppKey, Ratio> ratios,
                             Set<AppKey> preserveLongPress) {
        this(options, iconSize, ratios, preserveLongPress, ScreenOrientation.AUTO, TaskbarHeight.STANDARD,
                DesktopTrayPreferences.DEFAULT);
    }

    public WindowPreferences(Set<Option> options, IconSize iconSize, Map<AppKey, Ratio> ratios,
                             Set<AppKey> preserveLongPress, ScreenOrientation screenOrientation,
                             TaskbarHeight taskbarHeight) {
        this(options, iconSize, ratios, preserveLongPress, screenOrientation, taskbarHeight,
                DesktopTrayPreferences.DEFAULT);
    }

    public WindowPreferences(Set<Option> options, IconSize iconSize, Map<AppKey, Ratio> ratios,
                             Set<AppKey> preserveLongPress, ScreenOrientation screenOrientation,
                             TaskbarHeight taskbarHeight, DesktopTrayPreferences desktopTray) {
        this.taskbarHeight = Objects.requireNonNull(taskbarHeight);
        this.screenOrientation = Objects.requireNonNull(screenOrientation);
        this.desktopTray = Objects.requireNonNull(desktopTray);
        EnumSet<Option> copy = EnumSet.noneOf(Option.class);
        copy.addAll(options);
        this.options = Collections.unmodifiableSet(copy);
        this.iconSize = Objects.requireNonNull(iconSize);
        Map<AppKey, Ratio> entries = new LinkedHashMap<>();
        for (Map.Entry<AppKey, Ratio> entry : ratios.entrySet())
            entries.put(Objects.requireNonNull(entry.getKey()), Objects.requireNonNull(entry.getValue()));
        desktopRatios = Collections.unmodifiableMap(entries);
        LinkedHashSet<AppKey> protectedApps = new LinkedHashSet<>();
        for (AppKey app : preserveLongPress) protectedApps.add(Objects.requireNonNull(app));
        this.preserveLongPress = Collections.unmodifiableSet(protectedApps);
    }

    public boolean enabled(Option option) { return options.contains(option); }

    public WindowPreferences with(Option option, boolean enabled) {
        if (enabled(option) == enabled) return this;
        EnumSet<Option> next = EnumSet.noneOf(Option.class);
        next.addAll(options);
        if (enabled) next.add(option);
        else next.remove(option);
        return new WindowPreferences(next, iconSize, desktopRatios, preserveLongPress, screenOrientation, taskbarHeight,
                desktopTray);
    }

    public WindowPreferences withScreenOrientation(ScreenOrientation value) {
        return value == screenOrientation ? this
                : new WindowPreferences(options, iconSize, desktopRatios, preserveLongPress, value, taskbarHeight,
                desktopTray);
    }

    public WindowPreferences withTaskbarHeight(TaskbarHeight value) {
        return value == taskbarHeight ? this
                : new WindowPreferences(options, iconSize, desktopRatios, preserveLongPress, screenOrientation, value,
                desktopTray);
    }

    public WindowPreferences withDesktopTray(DesktopTrayPreferences value) {
        Objects.requireNonNull(value);
        return value.equals(desktopTray) ? this
                : new WindowPreferences(options, iconSize, desktopRatios, preserveLongPress, screenOrientation,
                taskbarHeight, value);
    }

    public WindowPreferences withIconSize(IconSize value) {
        return value == iconSize ? this : new WindowPreferences(options, value, desktopRatios, preserveLongPress,
                screenOrientation, taskbarHeight, desktopTray);
    }

    public WindowPreferences withRatio(AppKey key, Ratio value) {
        Objects.requireNonNull(key);
        if (Objects.equals(desktopRatios.get(key), value)) return this;
        Map<AppKey, Ratio> next = new LinkedHashMap<>(desktopRatios);
        if (value == null) next.remove(key);
        else next.put(key, value);
        return new WindowPreferences(options, iconSize, next, preserveLongPress, screenOrientation, taskbarHeight,
                desktopTray);
    }

    public WindowPreferences withPreservedLongPress(AppKey key, boolean preserve) {
        Objects.requireNonNull(key);
        if (preserveLongPress.contains(key) == preserve) return this;
        Set<AppKey> next = new LinkedHashSet<>(preserveLongPress);
        if (preserve) next.add(key);
        else next.remove(key);
        return new WindowPreferences(options, iconSize, desktopRatios, next, screenOrientation, taskbarHeight,
                desktopTray);
    }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof WindowPreferences that
                && screenOrientation == that.screenOrientation && taskbarHeight == that.taskbarHeight
                && desktopTray.equals(that.desktopTray)
                && options.equals(that.options) && iconSize == that.iconSize
                && desktopRatios.equals(that.desktopRatios) && preserveLongPress.equals(that.preserveLongPress);
    }

    @Override public int hashCode() {
        return Objects.hash(options, iconSize, desktopRatios, preserveLongPress, screenOrientation, taskbarHeight,
                desktopTray);
    }
}
