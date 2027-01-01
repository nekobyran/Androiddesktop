package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java persisted layout and customization preferences for the Add App picker.
 * Shared across workspaces without mutating the current draft or saved recipes.
 */
public final class AppPickerPreferences {
    public static final int MAX_FAVORITES = 48;

    public enum Section {
        COMBOS("应用组合"),
        RECENT("最近使用"),
        FAVORITES("常用收藏");

        public final String label;

        Section(String label) {
            this.label = label;
        }
    }

    public enum ComboStyle {
        CHIP("胶囊"),
        CARD("卡片");

        public final String label;

        ComboStyle(String label) {
            this.label = label;
        }
    }

    public enum LibraryLayout {
        FLAT("连续网格"),
        ALPHA_SECTIONS("A–Z 分组");

        public final String label;

        LibraryLayout(String label) {
            this.label = label;
        }
    }

    public enum GridDensity {
        STANDARD("标准"),
        COMPACT("紧凑");

        public final String label;

        GridDensity(String label) {
            this.label = label;
        }
    }

    public enum SortOrder {
        RECENT("最近"),
        NAME("A–Z"),
        INSTALLED("新装");

        public final String label;

        SortOrder(String label) {
            this.label = label;
        }
    }

    public static final List<Section> DEFAULT_SECTION_ORDER = Collections.unmodifiableList(
            Arrays.asList(Section.COMBOS, Section.RECENT, Section.FAVORITES));

    public static final Set<Section> DEFAULT_ENABLED_SECTIONS = Collections.unmodifiableSet(
            EnumSet.of(Section.COMBOS, Section.RECENT));

    public static final AppPickerPreferences DEFAULT = new AppPickerPreferences(
            DEFAULT_SECTION_ORDER,
            DEFAULT_ENABLED_SECTIONS,
            ComboStyle.CHIP,
            LibraryLayout.FLAT,
            GridDensity.STANDARD,
            SortOrder.NAME,
            Collections.emptyList());

    public final List<Section> sectionOrder;
    public final Set<Section> enabledSections;
    public final ComboStyle comboStyle;
    public final LibraryLayout libraryLayout;
    public final GridDensity gridDensity;
    public final SortOrder sortOrder;
    public final List<String> favoriteApps;

    public AppPickerPreferences(List<Section> sectionOrder,
                                Set<Section> enabledSections,
                                ComboStyle comboStyle,
                                LibraryLayout libraryLayout,
                                GridDensity gridDensity,
                                SortOrder sortOrder,
                                List<String> favoriteApps) {
        Objects.requireNonNull(sectionOrder, "App picker sectionOrder required");
        Objects.requireNonNull(enabledSections, "App picker enabledSections required");
        Objects.requireNonNull(comboStyle, "App picker comboStyle required");
        Objects.requireNonNull(libraryLayout, "App picker libraryLayout required");
        Objects.requireNonNull(gridDensity, "App picker gridDensity required");
        Objects.requireNonNull(sortOrder, "App picker sortOrder required");
        Objects.requireNonNull(favoriteApps, "App picker favoriteApps required");

        LinkedHashSet<Section> uniqueOrder = new LinkedHashSet<>();
        for (Section section : sectionOrder) {
            if (section == null) throw new IllegalArgumentException("Null section in sectionOrder");
            if (!uniqueOrder.add(section)) throw new IllegalArgumentException("Duplicate section in sectionOrder");
        }
        if (uniqueOrder.size() != Section.values().length) {
            throw new IllegalArgumentException("Incomplete app picker sectionOrder");
        }

        EnumSet<Section> enabled = EnumSet.noneOf(Section.class);
        for (Section section : enabledSections) {
            if (section == null) throw new IllegalArgumentException("Null section in enabledSections");
            enabled.add(section);
        }

        if (favoriteApps.size() > MAX_FAVORITES) {
            throw new IllegalArgumentException("Too many favorite apps: " + favoriteApps.size());
        }
        LinkedHashSet<String> uniqueFavorites = new LinkedHashSet<>();
        for (String key : favoriteApps) {
            String normalized = validateFavoriteKey(key);
            if (!uniqueFavorites.add(normalized)) {
                throw new IllegalArgumentException("Duplicate favorite app: " + normalized);
            }
        }

        this.sectionOrder = Collections.unmodifiableList(new ArrayList<>(uniqueOrder));
        this.enabledSections = Collections.unmodifiableSet(enabled);
        this.comboStyle = comboStyle;
        this.libraryLayout = libraryLayout;
        this.gridDensity = gridDensity;
        this.sortOrder = sortOrder;
        this.favoriteApps = Collections.unmodifiableList(new ArrayList<>(uniqueFavorites));
    }

    public static String favoriteKey(int userId, String component) {
        if (userId < 0) throw new IllegalArgumentException("Invalid favorite userId: " + userId);
        AppTarget target = new AppTarget(component, userId);
        return target.userId + ":" + target.component;
    }

    public static String validateFavoriteKey(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Empty favorite app key");
        int colon = key.indexOf(':');
        if (colon <= 0 || colon + 1 >= key.length()) {
            throw new IllegalArgumentException("Invalid favorite app key: " + key);
        }
        int userId;
        try {
            userId = Integer.parseInt(key.substring(0, colon));
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Invalid favorite userId in key: " + key, error);
        }
        return favoriteKey(userId, key.substring(colon + 1));
    }

    public boolean isSectionEnabled(Section section) {
        return section != null && enabledSections.contains(section);
    }

    public boolean isFavorite(String key) {
        return matchingFavoriteKey(key) != null;
    }

    /**
     * Resolves the persisted favorite key matching an installed entry key: exact userId:component
     * match first, then same userId:packageName fallback (for dynamic launcher icon changes).
     */
    public String matchingFavoriteKey(String key) {
        if (key == null || key.isEmpty()) return null;
        if (favoriteApps.contains(key)) return key;
        String userPkg = userPackageOf(key);
        if (userPkg == null) return null;
        for (String existing : favoriteApps) {
            if (userPkg.equals(userPackageOf(existing))) return existing;
        }
        return null;
    }

    public static String userPackageOf(String key) {
        if (key == null) return null;
        int colon = key.indexOf(':');
        if (colon <= 0 || colon + 1 >= key.length()) return null;
        int slash = key.indexOf('/', colon + 1);
        return slash > colon ? key.substring(0, slash) : key;
    }

    public AppPickerPreferences resetLayoutKeepingFavorites() {
        return DEFAULT.withFavoriteApps(favoriteApps);
    }

    public SortOrder effectiveSortOrder() {
        return libraryLayout == LibraryLayout.ALPHA_SECTIONS ? SortOrder.NAME : sortOrder;
    }

    public AppPickerPreferences withSectionEnabled(Section section, boolean enabled) {
        Objects.requireNonNull(section, "Section required");
        if (enabledSections.contains(section) == enabled) return this;
        EnumSet<Section> next = EnumSet.noneOf(Section.class);
        next.addAll(enabledSections);
        if (enabled) next.add(section);
        else next.remove(section);
        return new AppPickerPreferences(sectionOrder, next, comboStyle, libraryLayout, gridDensity, sortOrder, favoriteApps);
    }

    public AppPickerPreferences moveSection(Section section, int delta) {
        Objects.requireNonNull(section, "Section required");
        int from = sectionOrder.indexOf(section);
        int to = from + delta;
        if (Math.abs(delta) != 1 || from < 0 || to < 0 || to >= sectionOrder.size()) return this;
        List<Section> next = new ArrayList<>(sectionOrder);
        Collections.swap(next, from, to);
        return new AppPickerPreferences(next, enabledSections, comboStyle, libraryLayout, gridDensity, sortOrder, favoriteApps);
    }

    public AppPickerPreferences withComboStyle(ComboStyle value) {
        Objects.requireNonNull(value, "ComboStyle required");
        return comboStyle == value ? this
                : new AppPickerPreferences(sectionOrder, enabledSections, value, libraryLayout, gridDensity, sortOrder, favoriteApps);
    }

    public AppPickerPreferences withLibraryLayout(LibraryLayout value) {
        Objects.requireNonNull(value, "LibraryLayout required");
        return libraryLayout == value ? this
                : new AppPickerPreferences(sectionOrder, enabledSections, comboStyle, value, gridDensity, sortOrder, favoriteApps);
    }

    public AppPickerPreferences withGridDensity(GridDensity value) {
        Objects.requireNonNull(value, "GridDensity required");
        return gridDensity == value ? this
                : new AppPickerPreferences(sectionOrder, enabledSections, comboStyle, libraryLayout, value, sortOrder, favoriteApps);
    }

    public AppPickerPreferences withSortOrder(SortOrder value) {
        Objects.requireNonNull(value, "SortOrder required");
        return sortOrder == value ? this
                : new AppPickerPreferences(sectionOrder, enabledSections, comboStyle, libraryLayout, gridDensity, value, favoriteApps);
    }

    public AppPickerPreferences toggleFavorite(String key) {
        String normalized = validateFavoriteKey(key);
        List<String> next = new ArrayList<>(favoriteApps);
        EnumSet<Section> nextEnabled = EnumSet.noneOf(Section.class);
        nextEnabled.addAll(enabledSections);
        String matched = matchingFavoriteKey(normalized);
        if (matched != null) {
            next.remove(matched);
        } else {
            if (next.size() >= MAX_FAVORITES) return this;
            next.add(normalized);
            nextEnabled.add(Section.FAVORITES);
        }
        return new AppPickerPreferences(sectionOrder, nextEnabled, comboStyle, libraryLayout, gridDensity, sortOrder, next);
    }

    public AppPickerPreferences withFavoriteApps(List<String> favorites) {
        return new AppPickerPreferences(sectionOrder, enabledSections, comboStyle, libraryLayout, gridDensity, sortOrder, favorites);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof AppPickerPreferences)) return false;
        AppPickerPreferences that = (AppPickerPreferences) other;
        return sectionOrder.equals(that.sectionOrder)
                && enabledSections.equals(that.enabledSections)
                && comboStyle == that.comboStyle
                && libraryLayout == that.libraryLayout
                && gridDensity == that.gridDensity
                && sortOrder == that.sortOrder
                && favoriteApps.equals(that.favoriteApps);
    }

    @Override
    public int hashCode() {
        int result = sectionOrder.hashCode();
        result = 31 * result + enabledSections.hashCode();
        result = 31 * result + comboStyle.hashCode();
        result = 31 * result + libraryLayout.hashCode();
        result = 31 * result + gridDensity.hashCode();
        result = 31 * result + sortOrder.hashCode();
        result = 31 * result + favoriteApps.hashCode();
        return result;
    }
}
