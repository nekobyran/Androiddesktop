package cn.paperfly.workbench;

import cn.paperfly.workbench.model.TransferPayload;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static cn.paperfly.workbench.OneStepTrayState.ItemKind;
import static cn.paperfly.workbench.OneStepTrayState.TrayItem;

/** Explicit deposits only. The OneStep stash belongs to a live Stage, never to a saved workspace. */
final class TransferShelf {
    private final OneStepTrayState tray = new OneStepTrayState();
    private final Set<String> selected = new LinkedHashSet<>();

    static float halfWidth(int width, float density) {
        return Math.min(76f * density, width * 0.36f);
    }

    static boolean atEdge(float x, float y, int width, float density) {
        return width > 0 && density > 0 && x >= 0 && x <= width
                && Math.abs(x - width * 0.5f) <= halfWidth(width, density)
                && y >= 0 && y <= 44f * density;
    }

    int size() { return tray.countForTab(OneStepTrayState.Tab.STASH); }
    List<TrayItem> items() { return tray.itemsForTab(OneStepTrayState.Tab.STASH); }
    int selectedCount() { return selected.size(); }
    boolean selected(String id) { return selected.contains(id); }
    void deselect() { selected.clear(); }

    void toggle(String id) {
        if (tray.findById(id) != null && !selected.remove(id)) selected.add(id);
    }

    /** Import a whole group or none. Text captions remain independently selectable. */
    boolean deposit(TransferPayload payload, Function<String, String> mimeFor,
                    Function<String, String> nameFor, long now) {
        if (payload == null || payload.isEmpty()) return false;
        Set<String> keys = new LinkedHashSet<>();
        for (TrayItem item : items()) keys.add(item.hasUri() ? "u" + item.contentUri : "t" + item.text);
        if (payload.hasText()) keys.add("t" + payload.text);
        for (String uri : payload.uris) {
            if (!OneStepSharePolicy.isSafeShareUri(uri)) return false;
            keys.add("u" + uri);
        }
        if (keys.size() > OneStepTrayState.MAX_STASH) return false;
        for (int i = payload.uris.size() - 1; i >= 0; i--) {
            String uri = payload.uris.get(i);
            String mime = TransferPolicy.sanitizeMimeType(mimeFor.apply(uri), true);
            ItemKind kind = mime.startsWith("image/") ? ItemKind.IMAGE : ItemKind.FILE;
            String title = nameFor.apply(uri);
            tray.addStashItem(kind, title == null ? payload.summary : title, null, uri, mime,
                    payload.sourcePackage, now);
        }
        if (payload.hasText()) {
            String title = TransferPolicy.summarize(TransferPayload.Kind.TEXT, payload.text, 0, null);
            tray.addStashItem(ItemKind.TEXT, title, payload.text, null, "text/plain", payload.sourcePackage, now);
        }
        deselect();
        return true;
    }

    /** Returns the private copy that can be revoked, if any. */
    String remove(String id) {
        TrayItem item = tray.findById(id);
        selected.remove(id);
        return item != null && tray.removeItem(id) ? item.contentUri : null;
    }

    List<String> clear() {
        List<String> files = new ArrayList<>();
        for (TrayItem item : items()) {
            String uri = remove(item.id);
            if (uri != null) files.add(uri);
        }
        return files;
    }

    /** A non-selected row always sends just that row. Selection order determines text/file order. */
    TransferPayload export(String id) {
        List<TrayItem> group = new ArrayList<>();
        if (id == null || selected(id)) {
            for (String key : selected) group.add(tray.findById(key));
        } else if (tray.findById(id) != null) {
            group.add(tray.findById(id));
        }
        if (group.isEmpty()) return null;
        int textLength = 0;
        int streams = 0;
        String mime = null;
        for (TrayItem item : group) {
            if (item.hasText()) textLength += item.text.length() + (textLength > 0 ? 1 : 0);
            if (item.hasUri()) {
                streams++;
                mime = TransferPolicy.commonMime(mime, item.mimeType);
            }
        }
        if (streams > TransferPayload.MAX_URIS || textLength > TransferPayload.MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("每次最多发送 9 个文件、131072 个字符，请分批选择");
        }
        OneStepSharePolicy.DeliveryPlan plan = OneStepSharePolicy.plan(group,
                OneStepSharePolicy.TargetKind.ACTION_SYSTEM_SHARE, null, false);
        if (plan == null) return null;
        if (mime == null) mime = plan.mimeType;
        TransferPayload.Kind kind = TransferPolicy.classifyKind(plan.uris, mime, plan.text);
        String title = group.size() == 1
                ? TransferPolicy.summarize(kind, plan.text, streams, group.get(0).title)
                : "暂存架 · " + group.size() + " 项";
        return new TransferPayload(UUID.randomUUID().toString(), kind, mime, plan.text,
                plan.uris, title, null, null);
    }
}
