package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Sorts a directory snapshot once so searching can filter it without sorting again. */
final class AppListOrder {
    enum Mode {
        RECENT("最近使用"), NAME("名称 A–Z"), INSTALLED("最近安装");

        final String label;
        Mode(String label) { this.label = label; }
    }

    /** Keep visible choices in place when only their pinyin search keys arrive. */
    static List<AppCatalog.Entry> refreshIndex(List<AppCatalog.Entry> shown, List<AppCatalog.Entry> indexed) {
        if (shown.size() != indexed.size()) return null;
        Map<String, AppCatalog.Entry> byKey = new HashMap<>();
        for (AppCatalog.Entry entry : indexed) byKey.put(entry.key, entry);
        List<AppCatalog.Entry> updated = new ArrayList<>(shown.size());
        for (AppCatalog.Entry entry : shown) {
            AppCatalog.Entry next = byKey.remove(entry.key);
            if (next == null || !entry.name.equals(next.name)) return null;
            updated.add(next);
        }
        return updated;
    }

    static List<AppCatalog.Entry> sorted(List<AppCatalog.Entry> entries, Mode mode,
                                         List<String> recent, Map<String, Long> installed) {
        Comparator<AppCatalog.Entry> byName = Comparator
                .comparing((AppCatalog.Entry entry) -> entry.nameKey)
                .thenComparing(entry -> entry.component);
        Comparator<AppCatalog.Entry> order = byName;
        if (mode == Mode.RECENT) {
            Map<String, Integer> ranks = new HashMap<>();
            for (int i = 0; i < recent.size(); i++) {
                String component = recent.get(i);
                int slash = component.indexOf('/');
                if (slash > 0) ranks.putIfAbsent(component.substring(0, slash), i);
            }
            order = Comparator.comparingInt((AppCatalog.Entry entry) ->
                    ranks.getOrDefault(entry.packageName, Integer.MAX_VALUE)).thenComparing(byName);
        } else if (mode == Mode.INSTALLED) {
            order = Comparator.comparingLong((AppCatalog.Entry entry) ->
                    installed.getOrDefault(entry.packageName, 0L)).reversed().thenComparing(byName);
        }
        List<AppCatalog.Entry> result = new ArrayList<>(entries);
        result.sort(order);
        return result;
    }
}
