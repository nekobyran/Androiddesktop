package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java draft filter applied on workbench reload according to {@link ReloadAppPolicy}.
 * Preserves stable card/window IDs, relative split weights, placements, options, and style.
 */
public final class DraftReloadFilter {
    private DraftReloadFilter() {}

    /** Canonical identity key combining Android userId and packageName (isolates clone apps). */
    public static String appKey(int userId, String packageName) {
        if (userId < 0) throw new IllegalArgumentException("Invalid userId");
        Objects.requireNonNull(packageName, "packageName");
        return userId + "/" + packageName;
    }

    public static String appKey(AppTarget target) {
        Objects.requireNonNull(target, "target");
        return appKey(target.userId, target.packageName);
    }

    /**
     * Filter {@code draft} for a fresh reload.
     *
     * @param draft       current persisted draft
     * @param policy      active reload policy
     * @param runningKeys set of {@link #appKey(int, String)} currently alive in the system;
     *                    may be {@code null} when policy is not {@link ReloadAppPolicy#KEEP_RUNNING}
     *                    or when background discovery failed (in which case {@code KEEP_RUNNING}
     *                    conservatively keeps {@code draft} intact).
     */
    public static WorkspaceDefinition apply(WorkspaceDefinition draft, ReloadAppPolicy policy,
                                            Set<String> runningKeys) {
        Objects.requireNonNull(draft, "draft");
        ReloadAppPolicy effective = policy == null ? ReloadAppPolicy.DEFAULT : policy;
        if (draft.cards.isEmpty()) return draft;
        if (effective == ReloadAppPolicy.RESTORE_LAST) return draft;
        if (effective == ReloadAppPolicy.START_EMPTY) {
            return draft.withCards(Collections.emptyList());
        }
        // KEEP_RUNNING: if discovery failed (null), conservatively preserve the existing draft.
        if (runningKeys == null) return draft;

        List<WorkspaceCard> keptCards = new ArrayList<>(draft.cards.size());
        boolean changed = false;
        for (WorkspaceCard card : draft.cards) {
            List<AppTarget> keptApps = new ArrayList<>(card.apps.size());
            boolean focusAlive = false;
            for (AppTarget app : card.apps) {
                if (runningKeys.contains(appKey(app))) {
                    keptApps.add(app);
                    if (app.id.equals(card.focusedWindowId)) focusAlive = true;
                }
            }
            if (keptApps.isEmpty()) {
                changed = true;
            } else if (keptApps.size() == card.apps.size()) {
                keptCards.add(card);
            } else {
                changed = true;
                String focus = focusAlive ? card.focusedWindowId : keptApps.get(0).id;
                keptCards.add(card.withApps(keptApps, focus));
            }
        }
        return changed ? draft.withCards(keptCards) : draft;
    }
}
