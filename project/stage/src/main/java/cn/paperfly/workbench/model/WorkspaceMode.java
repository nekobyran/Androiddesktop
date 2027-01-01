package cn.paperfly.workbench.model;

/** Top-level multitasking layout mode persisted across stage sessions. */
public enum WorkspaceMode {
    /** Classic Stage Manager rail + primary card (single or split/freeform group). */
    STAGE,
    /** Direct 1-4 tile grid multitasking (ParallelLayout presets). */
    PARALLEL,
    /** Horizontally scrollable ribbon of independently resizable windows. */
    WORKBENCH_WINDOWS,
    /** ColorOS-style Open Canvas virtual viewport extending beyond physical screen bounds. */
    OPEN_CANVAS,
    /** Primary app with a launcher strip and configurable side slots. */
    ONE_STEP,
    /** Free 2D placement, continuous pan/zoom and viewport-bound app activity. */
    SPATIAL_CANVAS,
    /** Overlapping windows on a bounded desktop with a shared taskbar. */
    PC_DESKTOP;

    public static final WorkspaceMode DEFAULT = STAGE;

    public static WorkspaceMode fromParallelFlag(boolean parallelMode) {
        return parallelMode ? PARALLEL : STAGE;
    }

    public boolean isParallel() {
        return this == PARALLEL;
    }

    public boolean isStage() {
        return this == STAGE;
    }

    public boolean isOneStep() {
        return this == ONE_STEP;
    }
}
