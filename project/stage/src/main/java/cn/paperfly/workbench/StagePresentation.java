package cn.paperfly.workbench;

import cn.paperfly.workbench.model.ParallelLayoutPreferences;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.WorkspaceOptions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Transient presentation only. Never changes card ownership, focus, order or saved configuration. */
final class StagePresentation {
    /** A pause, command, mode change or new window invalidates the posted close action. */
    static final class ClosePicker {
        private final int command, windowSequence;
        private boolean consumed;

        ClosePicker(int command, int windowSequence) {
            this.command = command;
            this.windowSequence = windowSequence;
        }

        boolean consume(int currentCommand, int currentSequence) {
            if (consumed) return false;
            consumed = true;
            return command == currentCommand && windowSequence == currentSequence;
        }
    }

    /** Only after a real removal. Cold entry has its own shortcut and restore rules. */
    static boolean needsPickerAfterClose(WorkspaceMode mode, int remaining, boolean oneStepSlotsVisible) {
        if (remaining != 0) return false;
        switch (mode) {
            case STAGE:
            case SPATIAL_CANVAS:
                return true;
            case ONE_STEP:
                return !oneStepSlotsVisible;
            default:
                // PC desktop and the parallel, ribbon and panoramic "+" slots remain usable.
                return false;
        }
    }

    static final int PRIMARY_CORNER_DP = 18;
    private boolean workspaceFullscreen;
    private boolean stageEnlarged;
    private boolean restorePillDismissed;
    private boolean primaryCanvasRequested;
    private int primaryCanvasVersion;
    private WorkspaceMode workspaceMode=WorkspaceMode.DEFAULT;
    private boolean parallelControlsVisible;
    private boolean parallelMenusPinned = cn.paperfly.workbench.model.MenuPreferences.DEFAULT.parallelMenusPinned;
    enum WindowMenus { HIDDEN, PINNED, WITH_DOCK }
    enum DockShortcutOutcome { TOGGLE_FLOATING_CONTROLS, EXIT_STAGE_ENLARGE, TOGGLE_PERSISTED_DOCK }
    private boolean parallelEdgeHidden;
    private int parallelPairAxis=ParallelLayout.PAIR_AUTO;
    private final ParallelLayout.Preset[] parallelPresets=new ParallelLayout.Preset[5];
    private final float[][] parallelFractions=new float[ParallelLayout.Preset.values().length][ParallelLayout.Axis.values().length];

    StagePresentation() {
        resetAllParallelFractions();
    }

    private void resetAllParallelFractions() {
        for (ParallelLayout.Preset preset : ParallelLayout.Preset.values()) {
            resetFractionsFor(preset);
        }
    }

    boolean workspaceFullscreen() { return workspaceFullscreen; }
    static boolean loadingAspectChanged(float previousX,float previousY,float x,float y) {
        if(x<=0f||y<=0f)return false;
        if(previousX<=0f||previousY<=0f)return true;
        float a=previousX*y,b=previousY*x;
        return Math.abs(a-b)>Math.max(a,b)*.01f;
    }
    boolean stageEnlarged() { return workspaceMode == WorkspaceMode.STAGE && stageEnlarged; }
    boolean restorePillDismissed() { return restorePillDismissed && stageEnlarged(); }
    boolean dismissStageRestorePill() {
        if (!stageEnlarged() || restorePillDismissed) return false;
        restorePillDismissed = true;
        return true;
    }
    boolean setStageEnlarged(boolean value) {
        boolean resolved = workspaceMode == WorkspaceMode.STAGE && value;
        if (stageEnlarged == resolved) return false;
        stageEnlarged = resolved;
        restorePillDismissed = false;
        if (resolved) parallelControlsVisible = false;
        clearPrimaryCanvasRequest();
        return true;
    }
    static boolean parkBackgroundSurfaces(String manufacturer,String device,int sdk) {
        // ZUXOS can freeze the host while its virtual displays still write to its buffers.
        return LiveCanvasPolicy.lenovoY700Gen4OnApi36(manufacturer,device,sdk);
    }
    static boolean reclaimTasksAfterStop(boolean ending,boolean started,boolean changingConfigurations) {
        return !ending&&started&&!changingConfigurations;
    }
    static boolean retainExitFrame(boolean ending,boolean stopped,boolean changingConfigurations,long elapsedMs) {
        // Never hold drawing indefinitely if the remote close or the transition stalls.
        return ending&&!stopped&&!changingConfigurations&&elapsedMs>=0&&elapsedMs<350;
    }
    static boolean deferUserLeaveHandoff(int sdk,boolean minimizedDesktop) {
        // On Android 16+ a member returned during Home's first transition can flash over
        // the launcher despite being hidden, and an immediate handoff on a transient
        // same-app/launcher bounce collides with immediate reclaim on Android 17.
        return minimizedDesktop||sdk>=36;
    }
    static boolean shouldPrepareBackgroundHandoff(boolean ending,boolean started,boolean changingConfigurations,
            boolean externalPicker,boolean alreadyPrepared,boolean parkSurfaces) {
        return !alreadyPrepared&&!externalPicker&&!parkSurfaces
                &&reclaimTasksAfterStop(ending,started,changingConfigurations);
    }
    /**
     * Screen-off or Keyguard lock stops StageActivity without onUserLeaveHint. Pausing active
     * tasks in place avoids un-hiding every rail app and migrating all N tasks to Display 0 and
     * back on every lock/unlock, including when the screen briefly wakes on Keyguard before onStop.
     */
    static boolean shouldPauseForScreenOff(boolean ending,boolean started,boolean changingConfigurations,
            boolean externalPicker,boolean alreadyPrepared,boolean parkSurfaces,boolean interactive) {
        return shouldPauseForScreenOff(ending,started,changingConfigurations,
                externalPicker,alreadyPrepared,parkSurfaces,interactive,false);
    }
    static boolean shouldPauseForScreenOff(boolean ending,boolean started,boolean changingConfigurations,
            boolean externalPicker,boolean alreadyPrepared,boolean parkSurfaces,boolean interactive,
            boolean keyguardLocked) {
        return (!interactive||keyguardLocked)&&shouldPrepareBackgroundHandoff(
                ending,started,changingConfigurations,externalPicker,alreadyPrepared,parkSurfaces);
    }
    static boolean shouldSnapshotOnStop(boolean ending,boolean started,boolean changingConfigurations,
            boolean externalPicker,boolean alreadyPrepared,boolean parkSurfaces,boolean interactive) {
        return shouldSnapshotOnStop(ending,started,changingConfigurations,
                externalPicker,alreadyPrepared,parkSurfaces,interactive,false);
    }
    static boolean shouldSnapshotOnStop(boolean ending,boolean started,boolean changingConfigurations,
            boolean externalPicker,boolean alreadyPrepared,boolean parkSurfaces,boolean interactive,
            boolean keyguardLocked) {
        return interactive&&!keyguardLocked&&shouldPrepareBackgroundHandoff(
                ending,started,changingConfigurations,externalPicker,alreadyPrepared,parkSurfaces);
    }

    enum DeferredUnlockAction { NONE, REARM_UNLOCK_LISTENER, HANDOFF_TO_BACKGROUND }

    /**
     * Re-checks lock state when the 350ms post-unlock handoff timer fires. If the user locked the
     * device again while StageActivity stayed stopped, preserve in-place screen-off pause and
     * re-arm the unlock receiver instead of releasing rotation lock or migrating tasks to display 0.
     */
    static DeferredUnlockAction deferredUnlockAction(boolean stopped, boolean restartingFromStop,
            boolean screenOffPaused, boolean ending, boolean interactive, boolean keyguardLocked) {
        if (!stopped || restartingFromStop || !screenOffPaused || ending) {
            return DeferredUnlockAction.NONE;
        }
        return (!interactive || keyguardLocked)
                ? DeferredUnlockAction.REARM_UNLOCK_LISTENER
                : DeferredUnlockAction.HANDOFF_TO_BACKGROUND;
    }
    boolean immersive() { return workspaceFullscreen || workspaceMode == WorkspaceMode.PC_DESKTOP; }
    boolean usesUnifiedDock() {
        return workspaceMode != WorkspaceMode.ONE_STEP && workspaceMode != WorkspaceMode.PC_DESKTOP;
    }
    boolean dockSupportedByMode() { return usesUnifiedDock(); }
    boolean persistentDockActive(WorkspaceOptions.DockDisplayMode dockMode) {
        return usesUnifiedDock() && dockMode == WorkspaceOptions.DockDisplayMode.ALWAYS
                && !workspaceFullscreen && !stageEnlarged();
    }
    boolean showsDock() { return !workspaceFullscreen && !stageEnlarged() && dockSupportedByMode(); }
    DockShortcutOutcome dockShortcutOutcome() {
        if (usesFloatingControls()) return DockShortcutOutcome.TOGGLE_FLOATING_CONTROLS;
        if (stageEnlarged()) return DockShortcutOutcome.EXIT_STAGE_ENLARGE;
        return DockShortcutOutcome.TOGGLE_PERSISTED_DOCK;
    }
    DockShortcutOutcome dockShortcutOutcome(WorkspaceOptions.DockDisplayMode dockMode) {
        if (!usesUnifiedDock()) return DockShortcutOutcome.TOGGLE_FLOATING_CONTROLS;
        if (persistentDockActive(dockMode)) return DockShortcutOutcome.TOGGLE_PERSISTED_DOCK;
        return DockShortcutOutcome.TOGGLE_FLOATING_CONTROLS;
    }
    WorkspaceMode workspaceMode() { return workspaceMode; }
    WorkspaceModeSpec modeSpec() { return WorkspaceModeSpec.of(workspaceMode); }
    boolean parallelMode() { return workspaceMode==WorkspaceMode.PARALLEL; }
    boolean openCanvasMode() { return workspaceMode==WorkspaceMode.OPEN_CANVAS; }
    boolean oneStepMode() { return workspaceMode==WorkspaceMode.ONE_STEP; }
    boolean usesFloatingControls() { return modeSpec().usesFloatingControls; }
    boolean floatingControlsVisible() { return usesUnifiedDock() && parallelControlsVisible; }
    boolean setFloatingControlsVisible(boolean visible) {
        if (!usesUnifiedDock() || parallelControlsVisible == visible) return false;
        parallelControlsVisible = visible;
        return true;
    }
    boolean parallelControlsVisible() { return floatingControlsVisible(); }
    boolean parallelMenusPinned() { return parallelMenusPinned; }
    void setParallelMenusPinned(boolean pinned) { parallelMenusPinned = pinned; }
    WindowMenus windowMenus() {
        if (!parallelMode()) return WindowMenus.HIDDEN;
        if (parallelControlsVisible) return WindowMenus.WITH_DOCK;
        return parallelMenusPinned ? WindowMenus.PINNED : WindowMenus.HIDDEN;
    }
    boolean setParallelControlsVisible(boolean visible) {
        return setFloatingControlsVisible(visible);
    }
    boolean parallelEdgeHidden() { return parallelEdgeHidden; }
    void toggleParallelEdge() { parallelEdgeHidden=!parallelEdgeHidden; }
    // An adaptive scene uses logical axes and never overwrites a saved template.
    private final float[] sceneFractions = {.5f, .5f, .5f, 2f/3f, 2f/3f};
    float sceneFraction(ParallelLayout.Axis axis) { return sceneFractions[axis.ordinal()]; }
    boolean setSceneFraction(ParallelLayout.Axis axis, float value) {
        float fraction = ParallelLayout.clampFraction(value);
        if (sceneFraction(axis) == fraction) return false;
        sceneFractions[axis.ordinal()] = fraction;
        return true;
    }
    // The same logical split must follow its role when the adaptive three-tile grid rotates.
    static ParallelLayout.Axis sceneAxis(ParallelLayout.Axis axis, boolean portrait, int sceneSlots) {
        if (!portrait || sceneSlots != 3) return axis;
        if (axis == ParallelLayout.Axis.ROWS) return ParallelLayout.Axis.COLUMNS;
        if (axis == ParallelLayout.Axis.COLUMNS) return ParallelLayout.Axis.TRAILING_ROWS;
        return axis;
    }
    float parallelFraction(ParallelLayout.Preset preset, ParallelLayout.Axis axis) {
        if (preset == null) return ParallelLayout.defaultFraction(null, axis);
        return parallelFractions[preset.ordinal()][axis.ordinal()];
    }
    void copyParallelFractions(ParallelLayout.Preset preset, float[] out) {
        if (preset == null) {
            for (ParallelLayout.Axis axis : ParallelLayout.Axis.values()) {
                out[axis.ordinal()] = ParallelLayout.defaultFraction(null, axis);
            }
            return;
        }
        System.arraycopy(parallelFractions[preset.ordinal()], 0, out, 0, out.length);
    }
    int parallelPairAxis() { return parallelPairAxis; }
    ParallelLayout.Preset parallelPreset(int tileCount) {
        return tileCount>=2&&tileCount<=4?parallelPresets[tileCount]:null;
    }
    boolean useDefaultGrid(int count, boolean portrait, boolean enlarged, boolean adaptive) {
        if (enlarged || adaptive || count >= ParallelSession.MAX_VISIBLE || parallelPreset(count) != null) return false;
        if (count < 2) return true;
        // Older versions also saved divider adjustments without an explicit preset.
        ParallelLayout.Preset preset = ParallelLayout.defaultPreset(count, portrait, parallelPairAxis);
        for (ParallelLayout.Axis axis : PARALLEL_AXES) {
            if (parallelFraction(preset, axis) != ParallelLayout.defaultFraction(preset, axis)) return false;
        }
        return true;
    }
    private static final ParallelLayout.Axis[] PARALLEL_AXES = ParallelLayout.Axis.values();

    boolean setParallelPreset(int tileCount, ParallelLayout.Preset preset) {
        if (tileCount<2||tileCount>4) return false;
        if (preset!=null&&preset.tileCount!=tileCount) return false;
        if (parallelPresets[tileCount]==preset) return false;
        parallelPresets[tileCount]=preset;
        if (tileCount==2) {
            parallelPairAxis=preset==null?ParallelLayout.PAIR_AUTO
                    :preset==ParallelLayout.Preset.PAIR_TOP_BOTTOM
                    ?ParallelLayout.PAIR_STACKED:ParallelLayout.PAIR_SIDE_BY_SIDE;
        }
        return true;
    }
    void restoreParallelPreset(int tileCount, ParallelLayout.Preset preset) {
        if (tileCount<2||tileCount>4) return;
        if (preset!=null&&preset.tileCount!=tileCount) return;
        parallelPresets[tileCount]=preset;
        if (tileCount==2) {
            parallelPairAxis=preset==null?ParallelLayout.PAIR_AUTO
                    :preset==ParallelLayout.Preset.PAIR_TOP_BOTTOM
                    ?ParallelLayout.PAIR_STACKED:ParallelLayout.PAIR_SIDE_BY_SIDE;
        }
    }
    void restoreParallelLayouts(ParallelLayoutPreferences preferences) {
        for (int count = 2; count <= 4; count++) parallelPresets[count] = null;
        parallelPairAxis = ParallelLayout.PAIR_AUTO;
        resetAllParallelFractions();
        if (preferences == null) return;
        for (int count = 2; count <= 4; count++) {
            ParallelLayout.Preset saved = ParallelLayout.Preset.byName(preferences.presetFor(count), count);
            if (saved != null) restoreParallelPreset(count, saved);
        }
        for (ParallelLayout.Preset preset : ParallelLayout.Preset.values()) {
            if (preferences.fractions.containsKey(preset.name())) {
                setParallelFractions(preset, preferences.fractionsFor(preset.name()));
            }
        }
    }
    ParallelLayoutPreferences parallelLayoutPreferences() {
        Map<Integer, String> savedPresets = new LinkedHashMap<>();
        for (int count = 2; count <= 4; count++) {
            if (parallelPresets[count] != null) savedPresets.put(count, parallelPresets[count].name());
        }
        Map<String, List<Float>> savedFractions = new LinkedHashMap<>();
        for (ParallelLayout.Preset preset : ParallelLayout.Preset.values()) {
            float[] row = parallelFractions[preset.ordinal()];
            List<Float> list = new ArrayList<>(row.length);
            for (float v : row) list.add(v);
            savedFractions.put(preset.name(), list);
        }
        return new ParallelLayoutPreferences(savedPresets, savedFractions);
    }
    void resetFractionsFor(ParallelLayout.Preset preset) {
        if (preset == null) return;
        float[] row = parallelFractions[preset.ordinal()];
        for (ParallelLayout.Axis axis : ParallelLayout.Axis.values()) {
            row[axis.ordinal()]=ParallelLayout.defaultFraction(preset, axis);
        }
    }
    boolean setWorkspaceMode(WorkspaceMode mode) {
        WorkspaceMode resolved=WorkspaceModeSpec.resolveAvailable(mode);
        if(workspaceMode==resolved)return false;
        workspaceMode=resolved;
        parallelControlsVisible=false;
        stageEnlarged=false;
        restorePillDismissed=false;
        clearPrimaryCanvasRequest();
        return true;
    }
    boolean setParallelMode(boolean enabled) {
        return setWorkspaceMode(WorkspaceMode.fromParallelFlag(enabled));
    }
    boolean setParallelFraction(ParallelLayout.Preset preset, ParallelLayout.Axis axis, float value) {
        if (preset == null) return false;
        float[] row = parallelFractions[preset.ordinal()];
        boolean changed = false;
        if (preset.usesTriColumns() && axis == ParallelLayout.Axis.COLUMNS) {
            float first = ParallelLayout.clampTriFirst(value);
            float second = ParallelLayout.clampTriSecond(row[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()], first);
            if (row[ParallelLayout.Axis.COLUMNS.ordinal()] != first) {
                row[ParallelLayout.Axis.COLUMNS.ordinal()] = first;
                changed = true;
            }
            if (row[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] != second) {
                row[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] = second;
                changed = true;
            }
            return changed;
        }
        if (preset.usesTriColumns() && axis == ParallelLayout.Axis.SECOND_COLUMNS) {
            float second = ParallelLayout.clampTriSecond(value, row[ParallelLayout.Axis.COLUMNS.ordinal()]);
            if (row[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] == second) return false;
            row[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] = second;
            return true;
        }
        if (preset == ParallelLayout.Preset.FOUR_LEFT_MAIN && axis == ParallelLayout.Axis.TRAILING_ROWS) {
            float first = ParallelLayout.clampTriFirst(value);
            float second = ParallelLayout.clampTriSecond(row[ParallelLayout.Axis.SECOND_ROWS.ordinal()], first);
            if (row[ParallelLayout.Axis.TRAILING_ROWS.ordinal()] != first) {
                row[ParallelLayout.Axis.TRAILING_ROWS.ordinal()] = first;
                changed = true;
            }
            if (row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] != second) {
                row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] = second;
                changed = true;
            }
            return changed;
        }
        if (preset == ParallelLayout.Preset.FOUR_RIGHT_MAIN && axis == ParallelLayout.Axis.ROWS) {
            float first = ParallelLayout.clampTriFirst(value);
            float second = ParallelLayout.clampTriSecond(row[ParallelLayout.Axis.SECOND_ROWS.ordinal()], first);
            if (row[ParallelLayout.Axis.ROWS.ordinal()] != first) {
                row[ParallelLayout.Axis.ROWS.ordinal()] = first;
                changed = true;
            }
            if (row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] != second) {
                row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] = second;
                changed = true;
            }
            return changed;
        }
        if (preset.usesTriRows() && axis == ParallelLayout.Axis.SECOND_ROWS) {
            float firstRow = preset == ParallelLayout.Preset.FOUR_LEFT_MAIN
                    ? row[ParallelLayout.Axis.TRAILING_ROWS.ordinal()]
                    : row[ParallelLayout.Axis.ROWS.ordinal()];
            float second = ParallelLayout.clampTriSecond(value, firstRow);
            if (row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] == second) return false;
            row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] = second;
            return true;
        }
        float fraction = ParallelLayout.clampFraction(value);
        if (row[axis.ordinal()] == fraction) return false;
        row[axis.ordinal()] = fraction;
        return true;
    }
    boolean resetParallelAxis(ParallelLayout.Preset preset, ParallelLayout.Axis axis) {
        if (preset == null || axis == null) return false;
        if (preset.usesTriColumns() && axis.isColumn()) {
            boolean changed = setParallelFraction(preset, ParallelLayout.Axis.COLUMNS,
                    ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.COLUMNS));
            changed |= setParallelFraction(preset, ParallelLayout.Axis.SECOND_COLUMNS,
                    ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.SECOND_COLUMNS));
            return changed;
        }
        if (preset.usesTriRows() && !axis.isColumn()) {
            ParallelLayout.Axis firstRow = preset == ParallelLayout.Preset.FOUR_LEFT_MAIN
                    ? ParallelLayout.Axis.TRAILING_ROWS : ParallelLayout.Axis.ROWS;
            boolean changed = setParallelFraction(preset, firstRow, ParallelLayout.defaultFraction(preset, firstRow));
            changed |= setParallelFraction(preset, ParallelLayout.Axis.SECOND_ROWS,
                    ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.SECOND_ROWS));
            return changed;
        }
        return setParallelFraction(preset, axis, ParallelLayout.defaultFraction(preset, axis));
    }
    boolean setParallelFractions(ParallelLayout.Preset preset, float[] values) {
        if (preset == null || values == null || values.length != ParallelLayout.Axis.values().length) return false;
        boolean changed = false;
        changed |= setParallelFraction(preset, ParallelLayout.Axis.COLUMNS, values[ParallelLayout.Axis.COLUMNS.ordinal()]);
        changed |= setParallelFraction(preset, ParallelLayout.Axis.ROWS, values[ParallelLayout.Axis.ROWS.ordinal()]);
        changed |= setParallelFraction(preset, ParallelLayout.Axis.TRAILING_ROWS, values[ParallelLayout.Axis.TRAILING_ROWS.ordinal()]);
        if (preset.usesTriColumns()) {
            changed |= setParallelFraction(preset, ParallelLayout.Axis.SECOND_COLUMNS, values[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()]);
        } else {
            float fallback = ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.SECOND_COLUMNS);
            float[] row = parallelFractions[preset.ordinal()];
            if (row[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] != fallback) {
                row[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] = fallback;
                changed = true;
            }
        }
        if (preset.usesTriRows()) {
            changed |= setParallelFraction(preset, ParallelLayout.Axis.SECOND_ROWS, values[ParallelLayout.Axis.SECOND_ROWS.ordinal()]);
        } else {
            float fallback = ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.SECOND_ROWS);
            float[] row = parallelFractions[preset.ordinal()];
            if (row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] != fallback) {
                row[ParallelLayout.Axis.SECOND_ROWS.ordinal()] = fallback;
                changed = true;
            }
        }
        return changed;
    }
    // One Step displays side panes even when Stage's own rail uses icons.
    boolean showsRailPreview(boolean iconRail,boolean hidden) {
        return !hidden && (oneStepMode() || workspaceMode==WorkspaceMode.STAGE && !iconRail);
    }
    static float previewAlpha(float gestureAlpha,boolean visible,boolean iconCard,boolean activityPaused) { return visible&&!iconCard?gestureAlpha:0; }
    static boolean describesRailPause(boolean visible,boolean side,boolean iconCard,boolean activityPaused) { return visible&&side&&!iconCard&&activityPaused; }
    static int cardCornerRadiusDp(boolean parallelMode, boolean immersive, boolean primaryCard, boolean localImeVisible) {
        return cardCornerRadiusDp(WorkspaceMode.fromParallelFlag(parallelMode), immersive, primaryCard, localImeVisible);
    }
    static int cardCornerRadiusDp(WorkspaceMode mode, boolean immersive, boolean primaryCard, boolean localImeVisible) {
        return cardCornerRadiusDp(mode, immersive, primaryCard, localImeVisible, false);
    }
    static int cardCornerRadiusDp(WorkspaceMode mode, boolean immersive, boolean primaryCard,
                                  boolean localImeVisible, boolean stageEnlarged) {
        WorkspaceMode resolved = mode == null ? WorkspaceMode.DEFAULT : mode;
        if (resolved == WorkspaceMode.STAGE && (immersive || stageEnlarged) && primaryCard) return 0;
        if (resolved == WorkspaceMode.ONE_STEP) return 0;
        // Local virtual displays have no navigation-bar bottom inset; a large 18dp corner shaves
        // the bottom-left and bottom-right keys of docked keyboards.
        if (localImeVisible && (primaryCard || resolved != WorkspaceMode.STAGE)) return 4;
        switch (resolved) {
            case PC_DESKTOP: return DesktopSession.CORNER_DP;
            case PARALLEL: return 10;
            case WORKBENCH_WINDOWS: return Math.round(HyperRibbonSession.CORNER_RADIUS_DP);
            case OPEN_CANVAS: return 16;
            case SPATIAL_CANVAS: return 12;
            case STAGE:
            default: return primaryCard ? PRIMARY_CORNER_DP : 14;
        }
    }
    void deferPrimaryCanvas(boolean wasPrimary) {
        deferPrimaryCanvas(wasPrimary, false);
    }
    void deferPrimaryCanvas(boolean wasPrimary, boolean hasStaleCanvas) {
        if(!wasPrimary)primaryCanvasVersion++;
        if((workspaceFullscreen||stageEnlarged()||hasStaleCanvas)&&!wasPrimary)primaryCanvasRequested=true;
    }
    int awaitPrimaryRotation() {
        clearPrimaryCanvasRequest();
        return primaryCanvasVersion;
    }
    boolean resumeIfRotationIgnored(int version) {
        if(version!=primaryCanvasVersion)return false;
        deferPrimaryCanvas(false,true);
        return true;
    }
    boolean takePrimaryCanvasRequest() {
        if(!primaryCanvasRequested)return false;
        clearPrimaryCanvasRequest();
        return true;
    }
    void clearPrimaryCanvasRequest() { primaryCanvasRequested=false;primaryCanvasVersion++; }

    boolean setWorkspaceFullscreen(boolean value) {
        if (workspaceFullscreen == value) return false;
        workspaceFullscreen = value;
        parallelControlsVisible = false;
        clearPrimaryCanvasRequest();
        return true;
    }
}
