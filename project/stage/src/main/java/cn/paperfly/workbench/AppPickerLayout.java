package cn.paperfly.workbench;

import cn.paperfly.workbench.model.AppPickerPreferences;
import cn.paperfly.workbench.model.WorkspaceDefinition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Pure-Java planner that turns app catalog entries, recents, saved combinations, and user
 * customization preferences into a flat sequence of heterogeneous list rows for smooth recycling.
 */
final class AppPickerLayout {
    static final int MAX_RECENT_STRIP = 12;

    enum RowKind {
        COMBO_CHIPS,
        COMBO_CARDS,
        RECENT_STRIP,
        DIVIDER,
        SECTION_HEADER,
        GRID_ROW
    }

    static final class Row<T> {
        final RowKind kind;
        final String label;
        final boolean showGutter;
        final List<T> items;
        final List<WorkspaceDefinition> combos;

        private Row(RowKind kind, String label, boolean showGutter,
                    List<T> items, List<WorkspaceDefinition> combos) {
            this.kind = kind;
            this.label = label == null ? "" : label;
            this.showGutter = showGutter;
            this.items = items;
            this.combos = combos;
        }

        static <T> Row<T> combos(RowKind kind, List<WorkspaceDefinition> combos) {
            return new Row<>(kind, "", false, Collections.emptyList(), combos);
        }

        static <T> Row<T> recent(List<T> items) {
            return new Row<>(RowKind.RECENT_STRIP, "最近使用", false, items, Collections.emptyList());
        }

        static <T> Row<T> divider() {
            return new Row<>(RowKind.DIVIDER, "", false, Collections.emptyList(), Collections.emptyList());
        }

        static <T> Row<T> header(String label) {
            return new Row<>(RowKind.SECTION_HEADER, label, false, Collections.emptyList(), Collections.emptyList());
        }

        static <T> Row<T> grid(String gutter, boolean showGutter, List<T> items) {
            return new Row<>(RowKind.GRID_ROW, gutter, showGutter, items, Collections.emptyList());
        }
    }

    static final class Plan<T> {
        final List<Row<T>> rows;
        final Map<String, List<Row<T>>> sections;
        final boolean showFastIndex;

        Plan(List<Row<T>> rows, Map<String, List<Row<T>>> sections, boolean showFastIndex) {
            this.rows = rows;
            this.sections = sections;
            this.showFastIndex = showFastIndex;
        }

        int restoreRow(Row<T> anchor, Function<T, String> keyOf) {
            return restoreRow("", anchor, keyOf);
        }

        int restoreRow(String section, Row<T> anchor, Function<T, String> keyOf) {
            if (anchor == null || anchor.items.isEmpty()) return 0;
            List<Row<T>> rows = rowsFor(section);
            // An app may appear in both the recents strip (often row zero) and the grid.
            for (T target : anchor.items) {
                String key = keyOf.apply(target);
                if (key == null) continue;
                for (int i = 0; i < rows.size(); i++) {
                    Row<T> row = rows.get(i);
                    if (row.kind != anchor.kind) continue;
                    for (T item : row.items) {
                        if (key.equals(keyOf.apply(item))) return i;
                    }
                }
            }
            return 0;
        }

        List<Row<T>> rowsFor(String section) {
            return showFastIndex ? sections.getOrDefault(section, rows) : rows;
        }
    }

    private AppPickerLayout() {}

    static <T> Plan<T> build(List<T> entries,
                             Function<T, String> keyOf,
                             Function<T, String> packageOf,
                             Function<T, String> sectionOf,
                             List<String> recentComponents,
                             List<WorkspaceDefinition> savedCombos,
                             AppPickerPreferences prefs,
                             int columns,
                             String rawQuery,
                             boolean multiSelect,
                             boolean showCustomSections) {
        int safeCols = Math.max(1, columns);
        AppPickerPreferences safePrefs = prefs == null ? AppPickerPreferences.DEFAULT : prefs;
        List<WorkspaceDefinition> combos = savedCombos == null ? Collections.emptyList() : savedCombos;
        String query = rawQuery == null ? "" : rawQuery.trim();
        boolean searching = !query.isEmpty();

        List<Row<T>> rows = new ArrayList<>();
        Map<String, List<Row<T>>> sections = new LinkedHashMap<>();

        if (searching) {
            if (showCustomSections && !multiSelect && !combos.isEmpty()) {
                List<WorkspaceDefinition> matchedCombos = matchCombos(combos, query);
                if (!matchedCombos.isEmpty()) {
                    rows.add(Row.header("匹配组合 · " + matchedCombos.size()));
                    rows.add(Row.combos(RowKind.COMBO_CHIPS, matchedCombos));
                    if (!entries.isEmpty()) rows.add(Row.header("匹配应用 · " + entries.size()));
                }
            }
            appendGridRows(rows, entries, safeCols, "", false);
            return new Plan<>(rows, Collections.emptyMap(), false);
        }

        boolean alphaMode = showCustomSections && safePrefs.libraryLayout == AppPickerPreferences.LibraryLayout.ALPHA_SECTIONS;
        boolean indexByName = safePrefs.effectiveSortOrder() == AppPickerPreferences.SortOrder.NAME;
        boolean emittedTopBlock = false;

        if (showCustomSections) {
            for (AppPickerPreferences.Section section : safePrefs.sectionOrder) {
                if (!safePrefs.isSectionEnabled(section)) continue;
                if (section == AppPickerPreferences.Section.COMBOS) {
                    if (!multiSelect && !combos.isEmpty()) {
                        RowKind kind = safePrefs.comboStyle == AppPickerPreferences.ComboStyle.CARD
                                ? RowKind.COMBO_CARDS : RowKind.COMBO_CHIPS;
                        rows.add(Row.combos(kind, combos));
                        emittedTopBlock = true;
                    }
                } else if (section == AppPickerPreferences.Section.RECENT) {
                    List<T> recentItems = resolveRecents(entries, keyOf, packageOf, recentComponents);
                    if (!recentItems.isEmpty()) {
                        rows.add(Row.recent(recentItems));
                        emittedTopBlock = true;
                    }
                } else if (section == AppPickerPreferences.Section.FAVORITES) {
                    List<T> favorites = resolveFavorites(entries, keyOf, safePrefs.favoriteApps);
                    if (!favorites.isEmpty()) {
                        if (!alphaMode) rows.add(Row.header("★ 常用收藏"));
                        List<Row<T>> stars = new ArrayList<>();
                        appendGridRows(stars, favorites, safeCols, alphaMode ? "★" : "", alphaMode);
                        rows.addAll(stars);
                        if (indexByName) sections.put("★", stars);
                        emittedTopBlock = true;
                    }
                }
            }
            if (emittedTopBlock && !entries.isEmpty()) {
                rows.add(Row.divider());
            }
        }

        if (!alphaMode) appendGridRows(rows, entries, safeCols, "", false);
        if (indexByName) {
            // A flat row can span multiple initials. Pack each filter once, outside touch handling.
            // A live flat grid may keep its pre-index order. Its letter strip still runs A–Z.
            Map<String, List<T>> grouped = alphaMode ? new LinkedHashMap<>()
                    : new TreeMap<>(Comparator.comparing((String letter) -> "#".equals(letter))
                            .thenComparing(Comparator.naturalOrder()));
            for (T item : entries) {
                String letter = sectionOf.apply(item);
                if (letter == null || letter.isEmpty()) letter = "#";
                grouped.computeIfAbsent(letter, k -> new ArrayList<>()).add(item);
            }
            for (Map.Entry<String, List<T>> group : grouped.entrySet()) {
                List<Row<T>> section = new ArrayList<>();
                appendGridRows(section, group.getValue(), safeCols, alphaMode ? group.getKey() : "", alphaMode);
                sections.put(group.getKey(), section);
                if (alphaMode) rows.addAll(section);
            }
        }
        return new Plan<>(rows, sections, sections.size() >= 2);
    }

    static AppListOrder.Mode toListOrderMode(AppPickerPreferences.SortOrder order) {
        if (order == null) return AppListOrder.Mode.NAME;
        switch (order) {
            case RECENT: return AppListOrder.Mode.RECENT;
            case INSTALLED: return AppListOrder.Mode.INSTALLED;
            case NAME:
            default: return AppListOrder.Mode.NAME;
        }
    }

    static AppPickerPreferences.SortOrder fromListOrderMode(AppListOrder.Mode mode) {
        if (mode == null) return AppPickerPreferences.SortOrder.NAME;
        switch (mode) {
            case RECENT: return AppPickerPreferences.SortOrder.RECENT;
            case INSTALLED: return AppPickerPreferences.SortOrder.INSTALLED;
            case NAME:
            default: return AppPickerPreferences.SortOrder.NAME;
        }
    }

    static List<WorkspaceDefinition> matchCombos(List<WorkspaceDefinition> combos, String query) {
        String needle = query.toLowerCase(Locale.ROOT);
        List<WorkspaceDefinition> matched = new ArrayList<>();
        for (WorkspaceDefinition definition : combos) {
            if (definition != null && definition.name != null
                    && definition.name.toLowerCase(Locale.ROOT).contains(needle)) {
                matched.add(definition);
            }
        }
        return matched;
    }

    private static <T> List<T> resolveRecents(List<T> entries,
                                              Function<T, String> keyOf,
                                              Function<T, String> packageOf,
                                              List<String> recentComponents) {
        if (entries.isEmpty() || recentComponents == null || recentComponents.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, T> byKey = new HashMap<>(entries.size());
        Map<String, T> byUserPkg = new HashMap<>(entries.size());
        for (T entry : entries) {
            String key = keyOf.apply(entry);
            if (key == null) continue;
            byKey.putIfAbsent(key, entry);
            String userPkg = AppPickerPreferences.userPackageOf(key);
            if (userPkg != null) byUserPkg.putIfAbsent(userPkg, entry);
        }
        List<T> result = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        Set<String> seenUserPackages = new LinkedHashSet<>();
        for (String raw : recentComponents) {
            if (raw == null || raw.isEmpty()) continue;
            String exactKey;
            String userPkg;
            int colon = raw.indexOf(':');
            if (colon > 0 && colon + 1 < raw.length()) {
                exactKey = raw;
                userPkg = AppPickerPreferences.userPackageOf(raw);
            } else {
                // Legacy/recent strings without userId always belong to primary user 0; never cross-match clones.
                exactKey = "0:" + raw;
                int slash = raw.indexOf('/');
                String pkg = slash > 0 ? raw.substring(0, slash) : raw;
                userPkg = "0:" + pkg;
            }
            T found = byKey.get(exactKey);
            if (found == null && userPkg != null) {
                found = byUserPkg.get(userPkg);
            }
            if (found != null) {
                String resolvedKey = keyOf.apply(found);
                String resolvedUserPkg = AppPickerPreferences.userPackageOf(resolvedKey);
                if (seenKeys.add(resolvedKey)
                        && (resolvedUserPkg == null || seenUserPackages.add(resolvedUserPkg))) {
                    result.add(found);
                    if (result.size() >= MAX_RECENT_STRIP) break;
                }
            }
        }
        return result;
    }

    private static <T> List<T> resolveFavorites(List<T> entries,
                                                Function<T, String> keyOf,
                                                List<String> favoriteKeys) {
        if (entries.isEmpty() || favoriteKeys == null || favoriteKeys.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, T> byKey = new HashMap<>(entries.size());
        Map<String, T> byUserPkg = new HashMap<>(entries.size());
        for (T entry : entries) {
            String key = keyOf.apply(entry);
            byKey.putIfAbsent(key, entry);
            String userPkg = AppPickerPreferences.userPackageOf(key);
            if (userPkg != null) byUserPkg.putIfAbsent(userPkg, entry);
        }
        List<T> result = new ArrayList<>();
        Set<String> addedKeys = new LinkedHashSet<>();
        for (String key : favoriteKeys) {
            T found = byKey.get(key);
            if (found == null) {
                String userPkg = AppPickerPreferences.userPackageOf(key);
                if (userPkg != null) found = byUserPkg.get(userPkg);
            }
            if (found != null && addedKeys.add(keyOf.apply(found))) result.add(found);
        }
        return result;
    }

    private static <T> void appendGridRows(List<Row<T>> rows,
                                           List<T> items,
                                           int columns,
                                           String firstRowGutter,
                                           boolean showGutter) {
        for (int i = 0; i < items.size(); i += columns) {
            int end = Math.min(items.size(), i + columns);
            List<T> slice = new ArrayList<>(items.subList(i, end));
            rows.add(Row.grid(i == 0 ? firstRowGutter : "", showGutter, slice));
        }
    }
}
