package cn.paperfly.workbench;

import java.util.List;
import cn.paperfly.workbench.LiveTaskCompat.Root;

/** Moves one verified root between two displays owned by the same live window. */
final class LiveDisplayTransfer implements TaskRestore.Backend {
    interface Visibility {
        void hide() throws Exception;
        void show() throws Exception;
    }

    private final LiveTaskCompat tasks;
    private final Root original;
    private final int replacement;
    private final Visibility visibility;
    private boolean attempted;
    private boolean revealPending;
    private Root arrived;

    LiveDisplayTransfer(LiveTaskCompat tasks, Root original, int replacement, Visibility visibility) {
        this.tasks = tasks;
        this.original = original;
        this.replacement = replacement;
        this.visibility = visibility;
    }

    private Root find(int display) throws Exception {
        List<Root> roots = tasks.rootsOnDisplay(display);
        // Never release the source if another task joined it during the surface wait.
        if (display == original.displayId && roots.size() != 1) return null;
        for (Root root : roots) {
            if (root.displayId == display && root.id == original.id && root.userId == original.userId
                    && original.token != null && original.token.equals(root.token)) return root;
        }
        return null;
    }

    // A failed read is not evidence that a move back was refused. Retry the
    // lookup once, and never retry a move by ID using an earlier snapshot.
    private Root rollbackTarget() throws Exception {
        try {
            return find(replacement);
        } catch (Exception | LinkageError first) {
            try {
                return find(replacement);
            } catch (Exception | LinkageError retry) {
                if (first != retry) first.addSuppressed(retry);
                throw first;
            }
        }
    }

    @Override public void hide() throws Exception {
        revealPending = true;
        visibility.hide();
    }

    @Override public void show() throws Exception {
        visibility.show();
        revealPending = false;
    }

    @Override public void move() throws Exception {
        // Hiding also crosses Binder. Recheck ownership before using the numeric task ID.
        Root current = find(original.displayId);
        if (current == null) throw new IllegalStateException("显示器切换前任务已变化");
        attempted = true;
        tasks.moveRootToDisplay(current, replacement);
        arrived = find(replacement);
        if (arrived == null) throw new IllegalStateException("显示器迁移后未找到目标任务");
    }

    Root run(LiveTaskTransaction.Logger logger) throws Exception {
        if (original.displayId <= 0 || replacement <= 0 || original.displayId == replacement
                || original.token == null) throw new IllegalArgumentException("应用显示器或任务无效");
        // The initial snapshot predates the producer wait. Do not even toggle
        // visibility if the task has since left our display.
        if (find(original.displayId) == null) throw new IllegalStateException("显示器交接时任务已变化");
        try {
            TaskRestore.run(this);
            return arrived;
        } catch (Exception | LinkageError failure) {
            if (!attempted) throw failure;
            // The move can take effect even if Binder throws. Never trust a stale arrival
            // or fall back to a package match. Restore visibility even on a partial rollback.
            Root target;
            try {
                target = rollbackTarget();
            } catch (Exception | LinkageError lookup) {
                if (failure != lookup) failure.addSuppressed(lookup);
                throw failure;
            }
            if (target == null) throw failure;
            try {
                TaskRestore.run(new TaskRestore.Backend() {
                    @Override public void hide() throws Exception { LiveDisplayTransfer.this.hide(); }
                    @Override public void move() throws Exception {
                        Root current = rollbackTarget();
                        if (current == null) throw new IllegalStateException("回退前任务已变化");
                        tasks.moveRootToDisplay(current, original.displayId);
                        if (find(original.displayId) == null)
                            throw new IllegalStateException("未能确认原显示器上的任务");
                    }
                    @Override public void show() throws Exception { LiveDisplayTransfer.this.show(); }
                });
            } catch (Exception | LinkageError rollback) {
                if (rollback != failure) failure.addSuppressed(rollback);
                logger.warn("Display rollback failed", failure);
                // Keep the verified live display when the platform refused to move
                // its task back. If both rollback reveals failed, retry after verifying
                // its identity again. The host must retain the real display for recovery.
                Root retained = rollbackTarget();
                if (retained != null) {
                    if (revealPending) {
                        try { show(); }
                        catch (Exception | LinkageError retry) {
                            logger.warn("Retained display still needs visibility recovery", retry);
                        }
                    }
                    return retained;
                }
            }
            throw failure;
        }
    }
}
