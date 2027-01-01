package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Session-local material and selection state for the OneStep tray. */
final class OneStepTrayState {
    enum Tab { CLIPBOARD, IMAGES, STASH }
    enum ItemKind { TEXT, LINK, IMAGE, FILE, CAPTURE }

    static final int MAX_CLIPBOARD = 24;
    static final int MAX_IMAGES = 32;
    static final int MAX_STASH = 20;

    static final class TrayItem {
        final String id;
        final ItemKind kind;
        final String title;
        final String text;
        final String contentUri;
        final String mimeType;
        final long timestampMs;
        final boolean pinned;
        final String sourceLabel;

        TrayItem(String id, ItemKind kind, String title, String text, String contentUri,
                 String mimeType, long timestampMs, boolean pinned, String sourceLabel) {
            this.id = Objects.requireNonNull(id, "id");
            this.kind = Objects.requireNonNull(kind, "kind");
            this.title = title == null ? "" : title;
            this.text = text;
            this.contentUri = contentUri;
            this.mimeType = mimeType;
            this.timestampMs = timestampMs;
            this.pinned = pinned;
            this.sourceLabel = sourceLabel;
        }

        boolean isVisual() { return kind == ItemKind.IMAGE || kind == ItemKind.CAPTURE; }
        boolean hasText() { return text != null && !text.isEmpty(); }
        boolean hasUri() { return contentUri != null && !contentUri.isEmpty(); }

        TrayItem withPinned(boolean pinned) {
            if (this.pinned == pinned) return this;
            return new TrayItem(id, kind, title, text, contentUri, mimeType, timestampMs, pinned, sourceLabel);
        }

        private String contentKey() {
            return hasUri() ? "uri:" + contentUri : "text:" + text;
        }
    }

    private static final Comparator<TrayItem> NEWEST_FIRST =
            Comparator.comparingLong((TrayItem item) -> item.timestampMs).reversed();
    private final List<TrayItem> clipboard = new ArrayList<>();
    private final List<TrayItem> images = new ArrayList<>();
    private final List<TrayItem> stash = new ArrayList<>();
    private final Set<String> selectedImageIds = new LinkedHashSet<>();
    private Tab activeTab = Tab.CLIPBOARD;

    Tab activeTab() { return activeTab; }

    void setActiveTab(Tab tab) {
        activeTab = Objects.requireNonNull(tab, "tab");
    }

    TrayItem addClipboardText(String rawText, String sourceLabel, long nowMs) {
        String text = trimmed(rawText);
        if (text == null) return null;
        boolean link = text.regionMatches(true, 0, "http://", 0, 7)
                || text.regionMatches(true, 0, "https://", 0, 8);
        return add(clipboard, MAX_CLIPBOARD, link ? ItemKind.LINK : ItemKind.TEXT,
                text, text, null, "text/plain", sourceLabel, nowMs);
    }

    TrayItem addClipboardUri(String uri, String mimeType, String label, long nowMs) {
        String contentUri = trimmed(uri);
        if (contentUri == null) return null;
        String type = OneStepSharePolicy.sanitizeMimeType(mimeType);
        boolean image = type.startsWith("image/");
        String title = trimmed(label);
        return add(clipboard, MAX_CLIPBOARD, image ? ItemKind.IMAGE : ItemKind.FILE,
                title != null ? title : image ? "图片" : "文件", null, contentUri, type, label, nowMs);
    }

    void replaceRecentImages(List<TrayItem> recentImages) {
        List<TrayItem> sorted = new ArrayList<>();
        if (recentImages != null) {
            for (TrayItem item : recentImages) {
                if (item != null) sorted.add(item);
            }
        }
        sorted.sort(NEWEST_FIRST);
        images.clear();
        Set<String> retainedIds = new LinkedHashSet<>();
        for (TrayItem item : sorted) {
            if (retainedIds.add(item.id)) images.add(item);
            if (images.size() == MAX_IMAGES) break;
        }
        selectedImageIds.retainAll(retainedIds);
    }

    TrayItem addStashItem(ItemKind kind, String title, String text, String contentUri,
                          String mimeType, String sourceLabel, long nowMs) {
        String body = trimmed(text) == null ? null : text;
        String uri = trimmed(contentUri);
        if (body == null && uri == null) return null;
        return add(stash, MAX_STASH, kind, title, body, uri, mimeType, sourceLabel, nowMs);
    }

    /** Returns whether an item in the clipboard or stash was changed. */
    boolean togglePin(String id) {
        return togglePin(clipboard, id) || togglePin(stash, id);
    }

    boolean removeItem(String id) {
        boolean removed = clipboard.removeIf(item -> item.id.equals(id))
                || stash.removeIf(item -> item.id.equals(id))
                || images.removeIf(item -> item.id.equals(id));
        if (removed) selectedImageIds.remove(id);
        return removed;
    }

    int clearUnpinnedClipboard() {
        int before = clipboard.size();
        clipboard.removeIf(item -> !item.pinned);
        return before - clipboard.size();
    }

    /** Returns whether a current image's selection changed. */
    boolean toggleImageSelection(String id) {
        if (find(images, id) == null) return false;
        if (!selectedImageIds.remove(id)) selectedImageIds.add(id);
        return true;
    }

    void clearImageSelection() { selectedImageIds.clear(); }

    Set<String> selectedImageIds() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(selectedImageIds));
    }

    List<TrayItem> selectedOrSingle(TrayItem dragged) {
        if (dragged == null) return Collections.emptyList();
        if (!selectedImageIds.contains(dragged.id)) return Collections.singletonList(dragged);
        List<TrayItem> selected = new ArrayList<>();
        for (TrayItem item : images) {
            if (selectedImageIds.contains(item.id)) selected.add(item);
        }
        return Collections.unmodifiableList(selected);
    }

    List<TrayItem> itemsForTab(Tab tab) {
        switch (tab) {
            case CLIPBOARD: return Collections.unmodifiableList(new ArrayList<>(clipboard));
            case IMAGES: return Collections.unmodifiableList(new ArrayList<>(images));
            case STASH:
                List<TrayItem> combined = new ArrayList<>(stash);
                for (TrayItem item : clipboard) {
                    if (item.pinned) combined.add(item);
                }
                combined.sort(NEWEST_FIRST);
                Set<String> seen = new LinkedHashSet<>();
                combined.removeIf(item -> !seen.add(item.contentKey()));
                return Collections.unmodifiableList(combined);
            default: throw new AssertionError(tab);
        }
    }

    TrayItem findById(String id) {
        TrayItem item = find(clipboard, id);
        if (item == null) item = find(stash, id);
        return item != null ? item : find(images, id);
    }

    int countForTab(Tab tab) {
        switch (tab) {
            case CLIPBOARD: return clipboard.size();
            case IMAGES: return images.size();
            case STASH: return itemsForTab(tab).size();
            default: throw new AssertionError(tab);
        }
    }

    private static TrayItem find(List<TrayItem> items, String id) {
        for (TrayItem item : items) {
            if (item.id.equals(id)) return item;
        }
        return null;
    }

    private static boolean togglePin(List<TrayItem> items, String id) {
        for (int i = 0; i < items.size(); i++) {
            TrayItem item = items.get(i);
            if (!item.id.equals(id)) continue;
            items.set(i, item.withPinned(!item.pinned));
            return true;
        }
        return false;
    }

    private static TrayItem add(List<TrayItem> items, int limit, ItemKind kind, String title,
                                String text, String uri, String mimeType, String sourceLabel, long nowMs) {
        String id = null;
        boolean pinned = false;
        for (int i = 0; i < items.size(); i++) {
            TrayItem item = items.get(i);
            boolean duplicate = uri != null ? uri.equals(item.contentUri)
                    : !item.hasUri() && Objects.equals(text, item.text);
            if (!duplicate) continue;
            id = item.id;
            pinned = item.pinned;
            items.remove(i);
            break;
        }
        if (items.size() == limit) {
            int oldest = items.size() - 1;
            while (oldest >= 0 && items.get(oldest).pinned) oldest--;
            if (oldest < 0) return null;
            items.remove(oldest);
        }
        TrayItem item = new TrayItem(id != null ? id : UUID.randomUUID().toString(),
                kind, title, text, uri, mimeType, nowMs, pinned, sourceLabel);
        items.add(0, item);
        return item;
    }

    private static String trimmed(String text) {
        if (text == null) return null;
        String value = text.trim();
        return value.isEmpty() ? null : value;
    }
}
