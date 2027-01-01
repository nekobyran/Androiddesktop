package cn.paperfly.workbench;

import cn.paperfly.workbench.model.AppTarget;
import java.util.LinkedHashMap;

/**
 * Helper-local hints for additional windows handed back on leaving a workspace.
 * A task ID alone is never a match. Nothing here is persisted or supplied by the UI.
 */
final class ReturnedInstanceTasks {
    static final int LIMIT = 48;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    static final class Entry {
        final AppTarget target;
        final int task;
        final Object token;

        Entry(AppTarget target, int task, Object token) {
            this.target = target;
            this.task = task;
            this.token = token;
        }

        boolean matches(int taskId, int user, Object taskToken) {
            return task == taskId && target.userId == user && token.equals(taskToken);
        }

        boolean canResume(int taskId, int user, Object taskToken, int display, boolean visible, boolean focused) {
            return display == 0 && !visible && !focused && matches(taskId, user, taskToken);
        }
    }

    synchronized void remember(AppTarget target, int taskId, Object token) {
        if (!target.additionalInstance() || taskId < 0 || token == null) return;
        attached(target, taskId, token);
        entries.put(target.id, new Entry(target, taskId, token));
        if (entries.size() > LIMIT) entries.remove(entries.keySet().iterator().next());
    }

    synchronized Entry lookup(AppTarget target) {
        Entry entry = entries.get(target.id);
        return entry != null && entry.target.equals(target) ? entry : null;
    }

    synchronized boolean reserved(int taskId, int user, Object token) {
        for (Entry entry : entries.values()) {
            if (entry.matches(taskId, user, token)) return true;
        }
        return false;
    }

    synchronized void attached(AppTarget target, int taskId, Object token) {
        if (entries.isEmpty()) return;
        entries.values().removeIf(e -> e.target.equals(target) || e.matches(taskId, target.userId, token));
    }
}
