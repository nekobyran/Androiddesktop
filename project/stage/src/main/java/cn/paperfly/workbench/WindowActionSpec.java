package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java presentation specification for the unified per-window action menu ({@link WindowActionMenu})
 * shared across Stage split, Parallel, Hyper Ribbon, Open Canvas, and Spatial Canvas modes.
 */
final class WindowActionSpec {
    enum QuickCommand {
        DIRECTED_SWITCH,
        ENLARGE,
        RESTORE_LAYOUT,
        SLICE,
        RESTORE_SLICE,
        PIN,
        OPEN_ON_PHYSICAL,
        REPLACE_APP,
        ADD_APP
    }

    static final class QuickItem {
        final QuickCommand command;
        final String label;
        final boolean active;

        QuickItem(QuickCommand command, String label, boolean active) {
            this.command = command;
            this.label = label;
            this.active = active;
        }
    }

    final WorkspaceMode mode;
    final String statusBadge;
    final boolean statusHighlighted;
    final List<QuickItem> quickItems;
    final boolean showHyperWidthTiers;
    final boolean showOpenCanvasOverview;
    final boolean showSwapWithNeighbor;
    final boolean showReplaceTile;
    final boolean showSwitchLayout;
    final boolean showSyncScroll;
    final PairSync sync;
    final boolean showReturnToStage;

    private WindowActionSpec(WorkspaceMode mode, String statusBadge, boolean statusHighlighted,
                             List<QuickItem> quickItems, boolean showHyperWidthTiers,
                             boolean showOpenCanvasOverview, boolean showSwapWithNeighbor,
                             boolean showReplaceTile, boolean showSwitchLayout,
                             boolean showSyncScroll, PairSync sync,
                             boolean showReturnToStage) {
        this.mode = mode;
        this.statusBadge = statusBadge;
        this.statusHighlighted = statusHighlighted;
        this.quickItems = Collections.unmodifiableList(quickItems);
        this.showHyperWidthTiers = showHyperWidthTiers;
        this.showOpenCanvasOverview = showOpenCanvasOverview;
        this.showSwapWithNeighbor = showSwapWithNeighbor;
        this.showReplaceTile = showReplaceTile;
        this.showSwitchLayout = showSwitchLayout;
        this.showSyncScroll = showSyncScroll;
        this.sync = sync;
        this.showReturnToStage = showReturnToStage;
    }

    boolean showWindowAdaptation(boolean nativeCanvas) {
        return (mode == WorkspaceMode.SPATIAL_CANVAS || mode == WorkspaceMode.PARALLEL) && !nativeCanvas;
    }

    static WindowActionSpec stageSplit(boolean directed, boolean enlarged) {
        List<QuickItem> quick = new ArrayList<>(2);
        if (enlarged) {
            quick.add(new QuickItem(QuickCommand.RESTORE_LAYOUT, "回到原布局", true));
        } else {
            quick.add(new QuickItem(QuickCommand.DIRECTED_SWITCH, directed ? "恢复整组切换" : "定向切换", directed));
            quick.add(new QuickItem(QuickCommand.ENLARGE, "临时放大", false));
        }
        return new WindowActionSpec(WorkspaceMode.STAGE, directed ? "定向切换中" : null, directed,
                quick, false, false, false, false, false, false, PairSync.OFF, false);
    }

    static WindowActionSpec build(WorkspaceMode mode, boolean focused, boolean pinned,
                                  boolean enlarged, boolean canEnlarge, boolean cropped,
                                  boolean canSlice, boolean canOpenPhysical,
                                  boolean canReplace, boolean canSwitchLayout,
                                  boolean canOverview, boolean canSwapNeighbor,
                                  boolean showHyperWidths, boolean canSyncScroll,
                                  PairSync sync) {
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        List<QuickItem> quick = new ArrayList<>(4);
        if (enlarged) {
            quick.add(new QuickItem(QuickCommand.RESTORE_LAYOUT, "原布局", true));
        } else if (canEnlarge) {
            quick.add(new QuickItem(QuickCommand.ENLARGE, "放大", false));
        }
        if (resolved == WorkspaceMode.SPATIAL_CANVAS && canSlice) {
            quick.add(new QuickItem(
                    cropped ? QuickCommand.RESTORE_SLICE : QuickCommand.SLICE,
                    cropped ? "还原窗" : "拼装", cropped));
        }
        if (resolved == WorkspaceMode.PARALLEL && !enlarged && canEnlarge && canSwitchLayout) {
            quick.add(new QuickItem(QuickCommand.PIN, pinned ? "已固定" : "固定", pinned));
        }
        boolean quickReplace = resolved == WorkspaceMode.OPEN_CANVAS && canReplace && !pinned;
        if (quickReplace) {
            quick.add(new QuickItem(QuickCommand.REPLACE_APP, "替换应用", false));
        }
        if (canOpenPhysical) {
            quick.add(new QuickItem(QuickCommand.OPEN_ON_PHYSICAL, "原屏", false));
        }

        boolean ribbon = resolved == WorkspaceMode.WORKBENCH_WINDOWS;
        boolean replace = canReplace && !pinned && !enlarged;
        if (ribbon && !enlarged) {
            if (replace) quick.add(new QuickItem(QuickCommand.REPLACE_APP, "替换", false));
            quick.add(new QuickItem(QuickCommand.ADD_APP, "添加", false));
        }

        String badge = enlarged ? "临时放大"
                : pinned ? "已固定"
                : (focused && resolved != WorkspaceMode.WORKBENCH_WINDOWS) ? "聚焦中" : null;
        boolean highlight = enlarged || pinned || (focused && resolved != WorkspaceMode.WORKBENCH_WINDOWS);
        return new WindowActionSpec(
                resolved,
                badge,
                highlight,
                quick,
                ribbon && showHyperWidths && !enlarged,
                resolved == WorkspaceMode.OPEN_CANVAS && canOverview,
                resolved == WorkspaceMode.OPEN_CANVAS && canSwapNeighbor,
                !ribbon && !quickReplace && replace,
                canSwitchLayout,
                canSyncScroll && !enlarged,
                sync,
                !ribbon && resolved != WorkspaceMode.STAGE && resolved != WorkspaceMode.SPATIAL_CANVAS);
    }
}
