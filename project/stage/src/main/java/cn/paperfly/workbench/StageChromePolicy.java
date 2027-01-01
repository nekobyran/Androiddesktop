package cn.paperfly.workbench;

import cn.paperfly.workbench.model.FloatingHubConfig;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.WorkspaceOptions;

/**
 * Pure-Java single source of truth for exposed Stage chrome visibility, global anchor ownership,
 * restore-pill visibility, overlay collision avoidance, and edge exclusion bounds.
 */
final class StageChromePolicy {
    enum GlobalControl {
        /** Unified customizable capsule parked in the open space above the left/right Stage rail (normal & fullscreen). */
        STAGE_BAR,
        /** Horizontal Stage rail: edge capsule plus a direct menu on the main app top edge. */
        TOP_HANDLE_WITH_HUB,
        /** Same customizable capsule collapsed to a slim edge bar when no rail space exists (hidden rail or tiled/spatial modes). */
        FLOATING_HUB,
        /** Dedicated OneStep top header strip. */
        ONE_STEP_HEADER,
        /** Chrome suppressed before scene layout settles. */
        NONE;

        boolean hasFloatingHub() {
            return this == FLOATING_HUB || this == TOP_HANDLE_WITH_HUB;
        }
    }

    /** Edge slim-bar gesture exclusion height cap, well within Android's 200dp per-edge budget. */
    static final int EDGE_EXCLUSION_HEIGHT_DP = 68;
    static final int EDGE_EXCLUSION_WIDTH_DP = 28;
    static final float POWER_COLLISION_GAP_DP = 10f;
    static final int MIN_SIDE_BY_SIDE_DOCK_WIDTH_DP = 280;
    /** Top/bottom band fraction [0..0.34] and [0.66..1.0] snap to screen corners when dragging capsules. */
    static final float CORNER_SNAP_BAND = 0.34f;

    /** Result of resolving bottom-corner capsule placement against a visible bottom Dock. */
    static final class BottomDockAvoidance {
        int dockSideMarginPx;
        int capsuleBottomOffsetPx;
        boolean sideBySide;

        BottomDockAvoidance() {}

        BottomDockAvoidance(int dockSideMarginPx, int capsuleBottomOffsetPx, boolean sideBySide) {
            set(dockSideMarginPx, capsuleBottomOffsetPx, sideBySide);
        }

        BottomDockAvoidance set(int dockSideMarginPx, int capsuleBottomOffsetPx, boolean sideBySide) {
            this.dockSideMarginPx = dockSideMarginPx;
            this.capsuleBottomOffsetPx = capsuleBottomOffsetPx;
            this.sideBySide = sideBySide;
            return this;
        }
    }

    /** Resolved snap target while dragging a capsule across the scene. */
    static final class DragSnapTarget {
        FloatingHubConfig.Placement placement = FloatingHubConfig.DEFAULT_PLACEMENT;
        boolean dockedRight;
        float verticalFraction = FloatingHubConfig.DEFAULT_VERTICAL_FRACTION;

        DragSnapTarget() {}

        DragSnapTarget(FloatingHubConfig.Placement placement, boolean dockedRight, float verticalFraction) {
            set(placement, dockedRight, verticalFraction);
        }

        DragSnapTarget set(FloatingHubConfig.Placement placement, boolean dockedRight, float verticalFraction) {
            this.placement = placement == null ? FloatingHubConfig.DEFAULT_PLACEMENT : placement;
            this.dockedRight = dockedRight;
            this.verticalFraction = FloatingHubConfig.clampVerticalFraction(verticalFraction);
            return this;
        }
    }

    private StageChromePolicy() {}

    static GlobalControl globalControl(WorkspaceMode mode, boolean fullscreen,
                                       boolean horizontalRail, boolean railHidden,
                                       boolean chromeReady) {
        return globalControl(mode, fullscreen, horizontalRail, railHidden, false,
                FloatingHubConfig.Placement.AUTO, chromeReady);
    }

    static GlobalControl globalControl(WorkspaceMode mode, boolean fullscreen,
                                       boolean horizontalRail, boolean railHidden,
                                       boolean railRight,
                                       FloatingHubConfig.Placement placement,
                                       boolean chromeReady) {
        if (!chromeReady) return GlobalControl.NONE;
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        if (resolved == WorkspaceMode.PC_DESKTOP) return GlobalControl.NONE;
        if (resolved == WorkspaceMode.ONE_STEP) return GlobalControl.ONE_STEP_HEADER;
        if (resolved == WorkspaceMode.STAGE) {
            FloatingHubConfig.Placement p = placement == null ? FloatingHubConfig.Placement.AUTO : placement;
            if (p == FloatingHubConfig.Placement.FREE_EDGE || railHidden) {
                return GlobalControl.FLOATING_HUB;
            }
            if (horizontalRail) {
                return p == FloatingHubConfig.Placement.AUTO
                        ? GlobalControl.TOP_HANDLE_WITH_HUB : GlobalControl.FLOATING_HUB;
            }
            if (p == FloatingHubConfig.Placement.AUTO || (p.isCorner() && p.isRight() == railRight)) {
                return GlobalControl.STAGE_BAR;
            }
            return GlobalControl.FLOATING_HUB;
        }
        return GlobalControl.FLOATING_HUB;
    }

    static boolean animateRailChange(GlobalControl from, GlobalControl to, FloatingHubConfig config) {
        return config.placement == FloatingHubConfig.Placement.AUTO
                && ((from == GlobalControl.STAGE_BAR && to == GlobalControl.TOP_HANDLE_WITH_HUB)
                || (from == GlobalControl.TOP_HANDLE_WITH_HUB && to == GlobalControl.STAGE_BAR));
    }

    static boolean keepHubCenter(GlobalControl from, GlobalControl to) {
        return (from == GlobalControl.TOP_HANDLE_WITH_HUB && to == GlobalControl.FLOATING_HUB)
                || (from == GlobalControl.FLOATING_HUB && to == GlobalControl.TOP_HANDLE_WITH_HUB);
    }

    /** Only the automatic embedded capsule hands its visible position to the floating view. */
    static boolean handOffAutoCapsule(GlobalControl from, GlobalControl to, FloatingHubConfig config) {
        return from == GlobalControl.STAGE_BAR && to == GlobalControl.FLOATING_HUB
                && config.placement == FloatingHubConfig.Placement.AUTO;
    }

    /** True when the embedded Stage rail control bar sits at the bottom of the vertical side rail. */
    static boolean stageBarAtBottom(FloatingHubConfig.Placement placement) {
        return placement != null && placement.isCorner() && placement.isBottom();
    }

    /** True when the floating hub occupies a top-right screen corner and should be cleared by PowerOverlay. */
    static boolean floatingHubAtTopRight(GlobalControl control, FloatingHubConfig config) {
        if (config == null || !control.hasFloatingHub()) return false;
        return config.placement == FloatingHubConfig.Placement.TOP_RIGHT
                || (config.placement == FloatingHubConfig.Placement.AUTO && config.dockedRight
                && config.verticalFraction == FloatingHubConfig.TOP_CORNER_VERTICAL_FRACTION);
    }

    /**
     * Resolve whether a bottom-corner capsule sits side-by-side with the visible bottom Dock (tablet/wide screens)
     * or lifts above the Dock (phone portrait or narrow screens). When the Dock is hidden or fullscreen is active,
     * the capsule sits directly at the bottom corner with zero extra offset.
     */
    static BottomDockAvoidance resolveBottomDockAvoidance(boolean bottomCornerActive,
                                                          boolean dockVisibleNow,
                                                          boolean phonePortrait,
                                                          int sceneWidthPx,
                                                          int baseDockMarginPx,
                                                          int capsuleReserveWidthPx,
                                                          int gapPx,
                                                          int minSideBySideDockWidthPx,
                                                          int dockLiftOffsetPx) {
        return resolveBottomDockAvoidance(bottomCornerActive, dockVisibleNow, phonePortrait,
                sceneWidthPx, baseDockMarginPx, capsuleReserveWidthPx, gapPx,
                minSideBySideDockWidthPx, dockLiftOffsetPx, new BottomDockAvoidance());
    }

    /** Allocation-free overload for hot layout paths. */
    static BottomDockAvoidance resolveBottomDockAvoidance(boolean bottomCornerActive,
                                                          boolean dockVisibleNow,
                                                          boolean phonePortrait,
                                                          int sceneWidthPx,
                                                          int baseDockMarginPx,
                                                          int capsuleReserveWidthPx,
                                                          int gapPx,
                                                          int minSideBySideDockWidthPx,
                                                          int dockLiftOffsetPx,
                                                          BottomDockAvoidance out) {
        int safeBase = Math.max(0, baseDockMarginPx);
        if (!bottomCornerActive || !dockVisibleNow) {
            return out.set(safeBase, 0, false);
        }
        int sideMargin = Math.max(safeBase, Math.max(0, capsuleReserveWidthPx) + Math.max(0, gapPx));
        int remainingDockWidth = sceneWidthPx - 2 * sideMargin;
        if (!phonePortrait && remainingDockWidth >= Math.max(0, minSideBySideDockWidthPx)) {
            return out.set(sideMargin, 0, true);
        }
        return out.set(safeBase, Math.max(0, dockLiftOffsetPx), false);
    }

    /**
     * Classify a finger release coordinate into a corner snap target or mid-edge free-edge target.
     * Top/bottom bands snap cleanly to the four corners; the middle vertical band maps to FREE_EDGE.
     */
    static DragSnapTarget classifyCornerOrEdgeDrag(float fingerX, float fingerY,
                                                   float hostWidth, float hostHeight,
                                                   boolean currentlyRight) {
        return classifyCornerOrEdgeDrag(fingerX, fingerY, hostWidth, hostHeight, currentlyRight,
                new DragSnapTarget());
    }

    /** Allocation-free overload for touch MOVE hot paths. */
    static DragSnapTarget classifyCornerOrEdgeDrag(float fingerX, float fingerY,
                                                   float hostWidth, float hostHeight,
                                                   boolean currentlyRight,
                                                   DragSnapTarget out) {
        boolean right = sidebarDockRight(fingerX, hostWidth, currentlyRight);
        float ratioY = hostHeight > 0f ? Math.max(0f, Math.min(1f, fingerY / hostHeight)) : 0.5f;
        if (ratioY <= CORNER_SNAP_BAND) {
            FloatingHubConfig.Placement corner = FloatingHubConfig.Placement.corner(right, false);
            return out.set(corner, right, FloatingHubConfig.TOP_CORNER_VERTICAL_FRACTION);
        }
        if (ratioY >= 1f - CORNER_SNAP_BAND) {
            FloatingHubConfig.Placement corner = FloatingHubConfig.Placement.corner(right, true);
            return out.set(corner, right, FloatingHubConfig.BOTTOM_CORNER_VERTICAL_FRACTION);
        }
        float freeFrac = FloatingHubConfig.MIN_VERTICAL_FRACTION
                + ratioY * (FloatingHubConfig.MAX_VERTICAL_FRACTION - FloatingHubConfig.MIN_VERTICAL_FRACTION);
        return out.set(FloatingHubConfig.Placement.FREE_EDGE, right, freeFrac);
    }

    /** Human-readable live status label for the floating hub editor & settings summary. */
    static String livePlacementSummary(WorkspaceMode mode, boolean horizontalRail, boolean railHidden,
                                       boolean railRight, FloatingHubConfig config) {
        FloatingHubConfig cfg = config == null ? FloatingHubConfig.DEFAULT : config;
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        GlobalControl ctrl = globalControl(resolved, false, horizontalRail, railHidden, railRight, cfg.placement, true);
        if (ctrl == GlobalControl.STAGE_BAR) {
            String side = railRight ? "右侧栏" : "左侧栏";
            return stageBarAtBottom(cfg.placement) ? side + "底部空档" : side + "顶部空档";
        }
        if (ctrl == GlobalControl.TOP_HANDLE_WITH_HUB) {
            return (cfg.effectiveDockedRight() ? "右侧边缘" : "左侧边缘") + " · 顶部菜单";
        }
        if (ctrl == GlobalControl.ONE_STEP_HEADER) {
            return WorkspaceModeSpec.ONE_STEP_LABEL + "顶栏";
        }
        if (ctrl == GlobalControl.NONE) {
            return "桌面任务栏";
        }
        if (cfg.placement.isCorner()) {
            return cfg.placement.label + " · 贴边悬浮";
        }
        String side = cfg.effectiveDockedRight() ? "右侧边缘" : "左侧边缘";
        return side + (cfg.placement == FloatingHubConfig.Placement.FREE_EDGE
                ? " · 长按可拖动" : " · 自由贴边");
    }

    /**
     * Floating hub is shown whenever it owns global controls (or when Stage split is temporarily
     * enlarged and needs the restore pill), unless suppressed by an active drag/picker.
     * It stays visible alongside a revealed floating Dock so the edge capsule and Dock can expand together.
     */
    static boolean showsFloatingHub(GlobalControl control, boolean floatingControlsMode,
                                    boolean floatingDockOpen, boolean interactionBusy,
                                    boolean restorePillActive) {
        if (control == GlobalControl.NONE || interactionBusy) return false;
        return control.hasFloatingHub() || (control == GlobalControl.STAGE_BAR && restorePillActive);
    }

    /**
     * True when expanding/collapsing the edge slim-bar capsule should automatically reveal/hide
     * the floating Dock in sync:
     * - Applies to all 5 unified-Dock modes (excluding OneStep and PC Desktop).
     * - Requires the edge-bar floating hub (never permanently pins a floating Dock to a translucent capsule).
     * - Active in FOLLOW_CAPSULE mode, and in ALWAYS mode while persistent Dock is temporarily suppressed
     *   (e.g. workspace/immersive fullscreen or Stage temporary enlarge).
     * - Never auto-pops Dock in OFF mode.
     */
    static boolean linksCapsuleToFloatingDock(WorkspaceMode mode,
                                              GlobalControl control,
                                              FloatingHubConfig config,
                                              WorkspaceOptions.DockDisplayMode dockMode,
                                              boolean persistentDockActive) {
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        if (resolved == WorkspaceMode.ONE_STEP || resolved == WorkspaceMode.PC_DESKTOP) return false;
        if (config == null || !control.hasFloatingHub()) return false;
        if (config.idleStyle != FloatingHubConfig.IdleStyle.EDGE_BAR) return false;
        if (persistentDockActive) return false;
        return dockMode == WorkspaceOptions.DockDisplayMode.FOLLOW_CAPSULE
                || dockMode == WorkspaceOptions.DockDisplayMode.ALWAYS;
    }

    static boolean showsRestorePill(WorkspaceMode mode, boolean stageSplitEnlarged,
                                    boolean parallelEnlarged, boolean hyperEnlarged,
                                    boolean openCanvasEnlarged, boolean spatialCanRestore) {
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        switch (resolved) {
            case STAGE: return stageSplitEnlarged;
            case PARALLEL: return parallelEnlarged;
            case WORKBENCH_WINDOWS: return hyperEnlarged;
            case OPEN_CANVAS: return openCanvasEnlarged;
            case SPATIAL_CANVAS: return spatialCanRestore;
            case ONE_STEP:
            default: return false;
        }
    }

    /** Right margin (dp) reserved from scene right edge for PowerOverlayView to avoid Spatial minimap or right Stage bar. */
    static float powerOverlayRightInsetDp(WorkspaceMode mode, boolean spatialMapVisible,
                                          float spatialMapWidthDp) {
        return powerOverlayRightInsetDp(mode, spatialMapVisible, spatialMapWidthDp, false, 0f);
    }

    static float powerOverlayRightInsetDp(WorkspaceMode mode, boolean spatialMapVisible,
                                          float spatialMapWidthDp,
                                          boolean rightStageBarVisible, float rightRailWidthDp) {
        if (mode == WorkspaceMode.SPATIAL_CANVAS && spatialMapVisible && spatialMapWidthDp > 0f) {
            return spatialMapWidthDp + POWER_COLLISION_GAP_DP + 10f;
        }
        if (rightStageBarVisible && rightRailWidthDp > 0f) {
            return rightRailWidthDp + POWER_COLLISION_GAP_DP;
        }
        return 8f;
    }

    /** Top safe offset (dp) for PowerOverlayView so it clears top headers and top rails. */
    static float powerOverlayTopInsetDp(WorkspaceMode mode, float topRailBottomDp,
                                        float oneStepHeaderHeightDp, boolean fullscreen) {
        if (mode == WorkspaceMode.ONE_STEP && oneStepHeaderHeightDp > 0f) {
            return oneStepHeaderHeightDp + 8f;
        }
        if (mode == WorkspaceMode.STAGE && topRailBottomDp > 0f) {
            return topRailBottomDp + 6f;
        }
        return fullscreen ? 10f : 8f;
    }

    /** Edge slim-bar move gesture classification for smooth OEM-style sidebar pull vs reposition drag. */
    enum EdgeBarMove { PENDING, EXPAND, DRAG }

    static EdgeBarMove classifyEdgeBarMove(boolean expanded, boolean dockedRight,
                                           float dx, float dy,
                                           float touchSlop, float expandThreshold) {
        float dist = (float) Math.hypot(dx, dy);
        if (dist < touchSlop) return EdgeBarMove.PENDING;
        if (!expanded) {
            float inward = dockedRight ? -dx : dx;
            if (inward > 0f && Math.abs(dx) >= Math.abs(dy) * 0.85f) {
                return inward >= Math.max(touchSlop, expandThreshold)
                        ? EdgeBarMove.EXPAND : EdgeBarMove.PENDING;
            }
        }
        return EdgeBarMove.DRAG;
    }

    /** Interactive sidebar pull/push/reposition gesture classification for the edge slim bar. */
    enum SidebarMove { PENDING, PULL_OPEN, PUSH_CLOSE, DRAG }

    static SidebarMove classifySidebarMove(boolean expanded, boolean dockedRight, boolean held,
                                           float dx, float dy, float touchSlop) {
        if ((float) Math.hypot(dx, dy) < touchSlop) return SidebarMove.PENDING;
        if (held) return SidebarMove.DRAG;
        float inward = dockedRight ? -dx : dx;
        boolean horizontalDominant = Math.abs(dx) >= Math.abs(dy) * 0.85f;
        if (!expanded && inward > 0f && horizontalDominant) return SidebarMove.PULL_OPEN;
        if (expanded && inward < 0f && horizontalDominant) return SidebarMove.PUSH_CLOSE;
        return SidebarMove.DRAG;
    }

    static boolean sidebarDockRight(float fingerX, float hostWidth, boolean currentlyRight) {
        float middle = hostWidth * 0.5f;
        return fingerX > middle || (fingerX == middle && currentlyRight);
    }

    // On OPPO, Smart Sidebar can claim inward swipes beyond its visible edge strip.
    // Keep the 4.5 dp handle centered about 22 dp in, inside the same 28 dp target.
    static int sidebarBarMarginDp(String manufacturer, boolean right) {
        return right && "OPPO".equalsIgnoreCase(manufacturer) ? 20 : 3;
    }

    // Leave room for the silver handle, its dark outline and a small gap, even on OPPO.
    // Use the rounded layout offsets so the resting capsule and its starting pose agree.
    static float sidebarSlideDistancePx(int capsuleInsetPx, int barMarginPx, float density) {
        return Math.max(1f, capsuleInsetPx - barMarginPx - 12f * density);
    }

    // Distances are in dp, velocity is positive in the direction of the current gesture.
    private static final float DETENT_DP = 20f;
    private static final float RELEASE_DP = 14f;
    private static final float FLICK_DP_PER_SECOND = 360f;
    private static final float FULL_TRAVEL_DP = 60f;
    private static final float MAX_OVERDRAG = 1f / 16f;

    static boolean sidebarReady(float travelDp, boolean wasReady) {
        return travelDp >= (wasReady ? RELEASE_DP : DETENT_DP);
    }

    static boolean shouldCommitSidebarPull(float travelDp, float velocityDp, boolean wasReady) {
        if (velocityDp <= -FLICK_DP_PER_SECOND && travelDp < DETENT_DP) return false;
        return sidebarReady(travelDp, wasReady)
                || (travelDp >= 10f && velocityDp >= FLICK_DP_PER_SECOND);
    }

    /** Ease into the stop, matching the slope of the rubber band at full travel. */
    static float dampedSidebarProgress(float travelDp, float fullTravelDp) {
        if (fullTravelDp <= 0f || travelDp <= 0f) return 0f;
        float raw = travelDp / fullTravelDp;
        if (raw <= 1f) return raw + 0.8f * raw * raw * (1f - raw);
        float extra = raw - 1f;
        return 1f + extra / (5f + extra / MAX_OVERDRAG);
    }

    /** A button owns its touch until interception. Don't replay that slop as a jump. */
    static float sidebarReveal(float start, float travelDp, float slopDp, boolean closing) {
        if (closing) return Math.max(0f, start - dampedSidebarProgress(travelDp - slopDp, FULL_TRAVEL_DP));
        return Math.min(1f + MAX_OVERDRAG, start + dampedSidebarProgress(travelDp, FULL_TRAVEL_DP));
    }

    /** Keep short releases short. A flick towards the target can shorten the remaining settle. */
    static long sidebarSettleMillis(float remaining, float towardTargetDpPerSecond) {
        float fraction = Math.min(1f, Math.abs(remaining));
        float speed = Math.max(0f, Math.min(1f, towardTargetDpPerSecond / 900f));
        return Math.round((80f + 120f * fraction) * (1f - 0.35f * speed));
    }

    /** The handle and the taller menu share one center range, including near cutouts. */
    static float sidebarCenterInset(float margin, float safeInset, float handleHeight, float menuHeight) {
        return Math.max(margin + handleHeight * 0.5f, safeInset + menuHeight * 0.5f);
    }

    /** Keep the expanded sidebar capsule open after mode switch, rail-active, or Dock toggle so StageActivity owns its transition. */
    static boolean shouldCollapseHubOnAction(FloatingHubConfig.Action action) {
        return action != FloatingHubConfig.Action.SWITCH_MODE
                && action != FloatingHubConfig.Action.RAIL_ACTIVE
                && action != FloatingHubConfig.Action.DOCK;
    }

    /** Side-rail active shortcut is editable only in modes with a rail activity toggle on Android 11+. */
    static boolean isRailActiveActionEditable(WorkspaceMode mode, int sdkInt) {
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        return WorkspaceModeSpec.of(resolved).railActivityEditable
                && PlatformCapabilities.supportsRailPause(sdkInt);
    }

    static String railActiveUnavailableNotice(WorkspaceMode mode, int sdkInt) {
        if (!PlatformCapabilities.supportsRailPause(sdkInt)) {
            return "当前系统默认保持实时运行";
        }
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        if (WorkspaceModeSpec.of(resolved).requiresAllDisplaysActive()) {
            return "当前模式已保持全部应用实时运行";
        }
        if (resolved == WorkspaceMode.SPATIAL_CANVAS) {
            return "当前模式按可视区域自动管理活跃状态";
        }
        return "当前模式无侧栏，切回台前调度后可切换";
    }

    static String railActiveActionDescription(boolean active, boolean editable, WorkspaceMode mode, int sdkInt) {
        if (editable) {
            return active ? "侧栏活跃 · 已开启" : "侧栏活跃 · 已关闭";
        }
        if (!PlatformCapabilities.supportsRailPause(sdkInt)) {
            return "侧栏活跃 · 当前系统常开";
        }
        WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailable(mode);
        if (WorkspaceModeSpec.of(resolved).requiresAllDisplaysActive()) {
            return "侧栏活跃 · 当前模式常开";
        }
        return "侧栏活跃 · 当前模式不可切换";
    }

    static int hubActionSpan(int buttons, int buttonSize, int gap) {
        return buttons * buttonSize + Math.max(0, buttons - 1) * gap;
    }

    // With an edge handle the pill and the expanded buttons alternate. The
    // translucent capsule, on the other hand, shares the row with the pill.
    static int hubRowWidth(int capsule, int handle, int pill) {
        return handle > 0 ? handle + Math.max(capsule, pill) : capsule + pill;
    }

    /** Never shrink button hit areas. All widths include their horizontal margins. */
    static boolean horizontalHubFits(boolean requested, int available, int buttons, int buttonSize,
                                     int gap, int padding, int handle, int pill) {
        return requested && buttons > 0
                && available >= hubRowWidth(hubActionSpan(buttons, buttonSize, gap) + padding, handle, pill);
    }

    /** Resolved layout metrics for the embedded Stage rail control capsule. */
    static final class StageBarLayout {
        final boolean vertical;
        final int buttonWidthPx;
        final int stripPadXPx;
        final int stripInsetXDp;
        final int buttonInsetXDp;
        final int iconSizePx;

        StageBarLayout(boolean vertical, int buttonWidthPx, int stripPadXPx,
                       int stripInsetXDp, int buttonInsetXDp, int iconSizePx) {
            this.vertical = vertical;
            this.buttonWidthPx = buttonWidthPx;
            this.stripPadXPx = stripPadXPx;
            this.stripInsetXDp = stripInsetXDp;
            this.buttonInsetXDp = buttonInsetXDp;
            this.iconSizePx = iconSizePx;
        }

        boolean sameMetrics(StageBarLayout other) {
            return other != null
                    && vertical == other.vertical
                    && buttonWidthPx == other.buttonWidthPx
                    && stripPadXPx == other.stripPadXPx
                    && stripInsetXDp == other.stripInsetXDp
                    && buttonInsetXDp == other.buttonInsetXDp
                    && iconSizePx == other.iconSizePx;
        }
    }

    /**
     * Zero-allocation check matching {@link #resolveStageBarLayout}: only stack the rail capsule
     * vertically when the rail cannot fit the actions horizontally even at compact button width.
     */
    static boolean shouldStackStageBarVertically(int availableWidthPx, int actionCount,
                                                 int minButtonPx, int compactPadXPx) {
        int count = Math.max(1, actionCount);
        return count > 1 && availableWidthPx > 0
                && availableWidthPx < count * minButtonPx + compactPadXPx * 2;
    }

    static StageBarLayout resolveStageBarLayout(
            int availableWidthPx, int actionCount,
            int maxButtonPx, int minButtonPx, int normalMinButtonPx,
            int normalPadXPx, int compactPadXPx,
            int iconPx, int compactIconPx, int compactIconThresholdPx) {
        int count = Math.max(1, actionCount);
        if (availableWidthPx <= 0) {
            return new StageBarLayout(false, maxButtonPx, normalPadXPx, 2, 2, iconPx);
        }
        int normalWidth = (availableWidthPx - normalPadXPx * 2) / count;
        if (normalWidth >= normalMinButtonPx) {
            int btnW = Math.min(maxButtonPx, normalWidth);
            return new StageBarLayout(false, btnW, normalPadXPx, 2, 2, iconPx);
        }
        int compactWidth = (availableWidthPx - compactPadXPx * 2) / count;
        if (compactWidth >= minButtonPx) {
            int btnW = Math.min(maxButtonPx, compactWidth);
            int icon = btnW < compactIconThresholdPx ? compactIconPx : iconPx;
            return new StageBarLayout(false, btnW, compactPadXPx, 1, 1, icon);
        }
        if (count == 1) {
            int pad = Math.min(compactPadXPx, Math.max(0, (availableWidthPx - 1) / 2));
            int btnW = Math.max(1, Math.min(maxButtonPx, availableWidthPx - pad * 2));
            int icon = Math.min(btnW < compactIconThresholdPx ? compactIconPx : iconPx, btnW);
            int insetX = pad >= compactPadXPx ? 1 : 0;
            return new StageBarLayout(false, btnW, pad, insetX, insetX, icon);
        }
        return new StageBarLayout(true, maxButtonPx, 0, 0, 0, iconPx);
    }

    /** Clamp vertical exclusion band for the slim edge bar inside [0, sceneHeightPx]. */
    static int[] edgeExclusionVerticalRange(int centerY, int exclusionHeightPx, int sceneHeightPx) {
        if (sceneHeightPx <= 0 || exclusionHeightPx <= 0) return new int[]{0, 0};
        int clampedH = Math.min(exclusionHeightPx, sceneHeightPx);
        int half = clampedH / 2;
        int top = Math.max(0, Math.min(sceneHeightPx - clampedH, centerY - half));
        return new int[]{top, top + clampedH};
    }
}
