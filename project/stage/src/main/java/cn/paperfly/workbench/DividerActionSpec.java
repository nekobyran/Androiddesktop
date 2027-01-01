package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceMode;

/**
 * Pure-Java presentation specification for the unified adjacent-window divider menu
 * ({@link DividerActionMenu}) shared across Stage split, Parallel, Hyper Ribbon, and Open Canvas.
 */
final class DividerActionSpec {
    final WorkspaceMode mode;
    final boolean horizontal;
    /** Stage and One Step share the two-pane controls for a split card. */
    final boolean compactRelationshipOnly;
    final boolean canSwap;
    final boolean canSyncScroll;
    final PairSync sync;
    final String secondaryCardTitle;
    final String secondaryCardSubtitle;
    final boolean hasSecondaryCard;
    final boolean showReturnToRailHint;
    final boolean enlarged;

    private DividerActionSpec(WorkspaceMode mode, boolean horizontal, boolean compactRelationshipOnly,
                              boolean canSwap, boolean canSyncScroll, PairSync sync,
                              String secondaryCardTitle, String secondaryCardSubtitle,
                              boolean hasSecondaryCard, boolean showReturnToRailHint, boolean enlarged) {
        this.mode = mode;
        this.horizontal = horizontal;
        this.compactRelationshipOnly = compactRelationshipOnly;
        this.canSwap = canSwap;
        this.canSyncScroll = canSyncScroll;
        this.sync = sync;
        this.secondaryCardTitle = secondaryCardTitle;
        this.secondaryCardSubtitle = secondaryCardSubtitle;
        this.hasSecondaryCard = hasSecondaryCard;
        this.showReturnToRailHint = showReturnToRailHint;
        this.enlarged = enlarged;
    }

    static DividerActionSpec build(WorkspaceMode mode, boolean horizontal, boolean canSwap,
                                   boolean canSyncScroll, PairSync sync,
                                   boolean canResetRatio, boolean canEditSplitLayout,
                                   boolean showReturnToRailHint, boolean enlarged) {
        return build(mode, horizontal, canSwap, canSyncScroll, sync,
                canResetRatio, true, canEditSplitLayout, showReturnToRailHint, enlarged);
    }

    static DividerActionSpec build(WorkspaceMode mode, boolean horizontal, boolean canSwap,
                                   boolean canSyncScroll, PairSync sync,
                                   boolean canResetRatio, boolean equalPairSplit,
                                   boolean canEditSplitLayout, boolean showReturnToRailHint,
                                   boolean enlarged) {
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        boolean compact = resolved != WorkspaceMode.STAGE && resolved != WorkspaceMode.ONE_STEP;
        String secTitle;
        String secSub;
        boolean hasSec;
        if (!compact && canEditSplitLayout) {
            secTitle = "分屏布局";
            secSub = "比例 / 方向";
            hasSec = true;
        } else if (canResetRatio) {
            secTitle = equalPairSplit ? "50/50 均分" : "恢复默认比例";
            secSub = equalPairSplit ? (horizontal ? "等宽对齐" : "等高对齐") : "重置此轴比例";
            hasSec = true;
        } else {
            secTitle = null;
            secSub = null;
            hasSec = false;
        }
        return new DividerActionSpec(
                resolved, horizontal, compact, canSwap, canSyncScroll, sync,
                secTitle, secSub, hasSec, resolved == WorkspaceMode.STAGE && showReturnToRailHint, enlarged);
    }

    static boolean supportsDoubleTapSwap(WorkspaceMode mode) {
        return mode == WorkspaceMode.STAGE;
    }

    boolean hasPaneMenus() {
        return mode != WorkspaceMode.ONE_STEP;
    }

    String firstPositionLabel() {
        return horizontal ? "左侧" : "上方";
    }

    String swapLabel() {
        return horizontal ? "交换左右" : "交换上下";
    }

    String secondPositionLabel() {
        return horizontal ? "右侧" : "下方";
    }
}
