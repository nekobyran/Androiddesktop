package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Slots hold whole cards. An empty card list is an intentionally unbound layout. */
public final class ScenePreset {
    public enum Kind { VIDEO, GAME }

    public final String id, name;
    public final Kind kind;
    public final int slots, percent;
    public final List<WorkspaceCard> cards;

    public ScenePreset(String id, String name, Kind kind, int slots, int percent, List<WorkspaceCard> cards) {
        if (kind == null || slots < 2 || slots > (kind == Kind.GAME ? 3 : 2)
                || percent < 28 || percent > 72 || (!cards.isEmpty() && cards.size() != slots))
            throw new IllegalArgumentException("Invalid scene layout");
        this.id = WorkspaceCard.requireId(id);
        this.name = WorkspaceCard.requireId(name).trim();
        this.kind = kind;
        this.slots = slots;
        this.percent = percent;
        // Also validate ownership and duplicate windows for saved split cards.
        this.cards = new WorkspaceDefinition(id, name, cards, WorkspaceStyle.DEFAULT).cards;
    }

    public static ScenePreset template(Kind kind) {
        boolean game = kind == Kind.GAME;
        return new ScenePreset(game ? "game" : "video", game ? "游戏挂机" : "追剧", kind,
                2, game ? 70 : 60, Collections.emptyList());
    }

    public boolean fixed(int position) {
        return kind == Kind.VIDEO ? position == 0 : position > 0;
    }

    public ScenePreset saveAs(String label, boolean includeApps) {
        if (includeApps && cards.isEmpty()) throw new IllegalArgumentException("Missing apps");
        return new ScenePreset(UUID.randomUUID().toString(), label, kind, slots, percent,
                includeApps ? cards : Collections.emptyList());
    }

    /** Never split an existing group, reuse a missing id for a different app, or silently drop peers. */
    public WorkspaceDefinition applyTo(WorkspaceDefinition current) {
        if (cards.isEmpty()) throw new IllegalArgumentException("Missing apps");
        List<WorkspaceCard> ordered = new ArrayList<>();
        List<WorkspaceCard> rest = new ArrayList<>(current.cards);
        for (WorkspaceCard wanted : cards) {
            WorkspaceCard matched = null;
            for (WorkspaceCard existing : current.cards) {
                if (!overlaps(wanted, existing)) continue;
                if (matched != null || !existing.apps.containsAll(wanted.apps))
                    throw new IllegalArgumentException("Conflicting split cards");
                matched = existing;
            }
            if (matched == null) ordered.add(wanted);
            else {
                if (!rest.remove(matched)) throw new IllegalArgumentException("Repeated card");
                ordered.add(matched);
            }
        }
        ordered.addAll(rest);
        return current.withCards(ordered);
    }

    private static boolean overlaps(WorkspaceCard a, WorkspaceCard b) {
        for (AppTarget app : a.apps)
            for (AppTarget member : b.apps)
                if (app.id.equals(member.id) || (!app.additionalInstance() && !member.additionalInstance()
                        && app.userId == member.userId && app.packageName.equals(member.packageName))) return true;
        return false;
    }
}
