package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceStyle;

/** Pure placement policy shared by previews, gestures and fullscreen canvas sizing. All outputs are physical pixels. */
final class StageLayout {
    static final float SIDE_YAW = 28f;
    static final float HORIZONTAL_PITCH = 34f;
    static final float DOCK_INSET_DP = 62;
    static final float PRIMARY_HORIZONTAL_MARGIN_DP = 8;
    private static final float COMPACT_RAIL_SCALE = .75f;
    private static final float COMPACT_GAP_DP = 6f;
    private static final float CUSTOM_SIDE_MARGIN_DP = 2f;
    private static final float CUSTOM_OUTER_MARGIN_DP = 3f;
    private static final float CUSTOM_RAIL_INSET_DP = 2f;
    private static final float CUSTOM_CARD_GAP_DP = 4f;
    private static final float CUSTOM_HORIZONTAL_EDGE_DP = 2f;
    static final float PHONE_PORTRAIT_RAIL_GAP_DP = 3f;
    static final float PHONE_PORTRAIT_RAIL_OUTER_MARGIN_DP = 4f;
    static final float PHONE_PORTRAIT_RAIL_INSET_DP = 4f;
    static final float PHONE_TOP_RAIL_MAX_WIDTH_DP = 600f;
    static final float PHONE_LANDSCAPE_MAX_HEIGHT_DP = 500f;
    static final float PHONE_LANDSCAPE_MAX_STATUS_BAR_DP = 34f;
    static final float PHONE_LANDSCAPE_RAIL_MAX_ASPECT_RATIO = 1.6f;
    static final float SIDE_RAIL_MAX_ASPECT_RATIO = 1.8f;
    static final float TOP_RAIL_HANDLE_GAP_DP = 10f;
    static final float TOP_RAIL_DOCK_GAP_DP = 8f;
    // iQOO reference: far/near vertical edges ≈ 0.917, with a shared vertical vanishing point.
    static final float SIDE_EDGE_RATIO = 11f / 12f;
    static final float SIDE_PROJECTED_SCALE = (float) Math.cos(Math.toRadians(SIDE_YAW)) * SIDE_EDGE_RATIO;
    // Top/bottom cards are narrower than tall side cards, so use a stronger pitch taper for clear 3D depth.
    static final float HORIZONTAL_EDGE_RATIO = .84f;
    static final float HORIZONTAL_PROJECTED_SCALE = (float) Math.cos(Math.toRadians(HORIZONTAL_PITCH)) * HORIZONTAL_EDGE_RATIO;

    /** The normal rail keeps its measured reference across fullscreen, never across host changes. */
    static final class NormalScene {
        private int hostWidth, hostHeight;
        private float density;
        private int width, height;

        boolean resolve(int hostWidth, int hostHeight, float density, boolean immersive,
                        int sceneWidth, int sceneHeight) {
            if (!immersive && sceneWidth > 0 && sceneHeight > 0) {
                this.hostWidth = hostWidth;
                this.hostHeight = hostHeight;
                this.density = density;
                width = sceneWidth;
                height = sceneHeight;
                return true;
            }
            return immersive && width > 0 && this.hostWidth == hostWidth
                    && this.hostHeight == hostHeight && this.density == density;
        }

        void invalidate() { width = height = 0; }

        int width() { return width; }
        int height() { return height; }
    }

    /** Reused per View. All camera geometry is in scene pixels, independent of Android density. */
    static final class CardPose {
        float pivotX, pivotY, translationX, translationY, scale, scaleY, yaw, pitch, cameraDistance;
        void set(float x, float y, float scale, int canvasWidth, float yaw, float horizon) {
            set(x,y,scale,scale,canvasWidth,yaw,horizon);
        }
        void set(float x,float y,float scale,float scaleY,int canvasWidth,float yaw,float horizon){
            float width=canvasWidth*scale;
            setShared(x,y,scale,scaleY,canvasWidth,yaw,horizon,width,yaw<0?x+width:x);
        }
        void setShared(float x,float y,float scale,float scaleY,int canvasWidth,float yaw,float horizon,float groupWidth,float groupPivotX){
            this.scale = scale;
            this.scaleY = scaleY;
            this.yaw = Math.max(-SIDE_YAW, Math.min(SIDE_YAW, yaw));
            this.pitch = 0;
            float progress = Math.abs(this.yaw) / SIDE_YAW;
            float ratio = 1 - (1 - SIDE_EDGE_RATIO) * progress;
            double angle = Math.toRadians(Math.abs(this.yaw));
            float projectedWidth = groupWidth * (float)Math.cos(angle) * ratio;
            float inset = (groupWidth - projectedWidth) / 2;
            pivotX = (groupPivotX-x)/scale;
            // Every card rotates around the same scene horizon, not its own centre.
            pivotY = (horizon - y) / scaleY;
            translationX = x - pivotX * (1 - scale) + (this.yaw < 0 ? -inset : inset);
            translationY = y - pivotY * (1 - scaleY);
            cameraDistance = progress > .0001f
                    ? groupWidth * (float)Math.sin(angle) * ratio / (1 - ratio)
                    : groupWidth * 6;
        }
        void setHorizontal(float x,float y,float scale,float scaleY,int canvasHeight,float pitch,float centerX){
            float height=canvasHeight*scaleY;
            setSharedHorizontal(x,y,scale,scaleY,pitch,centerX,height,pitch>0?y+height:y);
        }
        void setSharedHorizontal(float x,float y,float scale,float scaleY,float pitch,float centerX,float groupHeight,float groupPivotY){
            this.scale = scale;
            this.scaleY = scaleY;
            this.yaw = 0;
            this.pitch = Math.max(-HORIZONTAL_PITCH, Math.min(HORIZONTAL_PITCH, pitch));
            float progress = Math.abs(this.pitch) / HORIZONTAL_PITCH;
            float ratio = 1 - (1 - HORIZONTAL_EDGE_RATIO) * progress;
            double angle = Math.toRadians(Math.abs(this.pitch));
            float projectedHeight = groupHeight * (float)Math.cos(angle) * ratio;
            float inset = (groupHeight - projectedHeight) / 2;
            pivotX = (centerX - x) / scale;
            pivotY = (groupPivotY - y) / scaleY;
            translationX = x - pivotX * (1 - scale);
            translationY = y - pivotY * (1 - scaleY) + (this.pitch < 0 ? inset : -inset);
            cameraDistance = progress > .0001f
                    ? groupHeight * (float)Math.sin(angle) * ratio / (1 - ratio)
                    : groupHeight * 6;
        }
    }
    static final class Bounds {
        final float left, top, right, bottom;
        Bounds(float left, float top, float right, float bottom) {
            this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        }
        float width() { return right - left; }
        float height() { return bottom - top; }
    }

    private final int width, height, windowCount;
    private final float density;
    private final boolean fullscreen;
    final boolean enlarged;
    private final WorkspaceStyle style;
    private final boolean sideActionAllowed;
    final boolean sideActionPair;
    static final int ACTION_BUTTON_DP = 44;
    private static final int PAIR_INSET_DP = 4;
    private static final int PAIR_BOTTOM_DP = 12;
    private final WorkspaceStyle.RailEdge edge;
    float dockInset;
    // Auto-hide keeps the reveal button beside the cards without resizing the app canvas.
    int dockRevealWidth;
    // Vertical side-rail control bar slot:
    //  TOP    = default/legacy top-of-rail control bar (reserves topControlReservePx or base top inset)
    //  BOTTOM = bottom-of-rail control bar (releases top space, reserves bottomControlReservePx)
    //  NONE   = detached floating hub (releases both top and bottom rail control reserves)
    static final int RAIL_CONTROL_TOP = 0;
    static final int RAIL_CONTROL_BOTTOM = 1;
    static final int RAIL_CONTROL_NONE = -1;
    int railControlSlot = RAIL_CONTROL_TOP;
    // Actual top-of-rail control capsule height (+ fullscreen cutout) so vertical capsules never overlap side cards.
    int topControlReservePx;
    // Actual bottom-of-rail control capsule height (+ Dock lift or cutout) when the capsule is docked at the rail bottom.
    int bottomControlReservePx;
    float railAspectRatio;
    float railReferenceHeight;

    StageLayout(int width, int height, float density, boolean fullscreen, int windowCount, WorkspaceStyle style) {
        this(width, height, density, fullscreen, windowCount, style, true);
    }

    StageLayout(int width, int height, float density, boolean fullscreen, int windowCount,
                WorkspaceStyle style, boolean canMoveToPhysicalScreen) {
        this(width, height, density, fullscreen, windowCount, style, canMoveToPhysicalScreen, false);
    }

    StageLayout(int width, int height, float density, boolean fullscreen, int windowCount,
                WorkspaceStyle style, boolean canMoveToPhysicalScreen, boolean enlarged) {
        if (width < 0 || height < 0 || density <= 0 || !Float.isFinite(density)
                || windowCount < 0)
            throw new IllegalArgumentException("Invalid scene dimensions");
        this.width = width; this.height = height; this.density = density; this.fullscreen = fullscreen;
        this.enlarged = enlarged;
        this.windowCount = windowCount; this.style = style;
        this.sideActionAllowed = canMoveToPhysicalScreen;
        edge = (style.railHidden || enlarged) ? WorkspaceStyle.RailEdge.SIDE : style.edgeFor(phonePortrait());
        sideActionPair = canMoveToPhysicalScreen && !enlarged && phonePortraitSideRail();
    }

    boolean matches(int width, int height, float density, boolean fullscreen, int windowCount, WorkspaceStyle style) {
        return matches(width, height, density, fullscreen, windowCount, style, sideActionAllowed, false);
    }

    boolean matches(int width, int height, float density, boolean fullscreen, int windowCount, WorkspaceStyle style,
                    boolean canShowSideActionPair) {
        return matches(width, height, density, fullscreen, windowCount, style, canShowSideActionPair, false);
    }

    boolean matches(int width, int height, float density, boolean fullscreen, int windowCount, WorkspaceStyle style,
                    boolean canShowSideActionPair, boolean enlarged) {
        return this.width == width && this.height == height && this.density == density && this.fullscreen == fullscreen
                && this.enlarged == enlarged
                && this.windowCount == windowCount && this.style == style && this.sideActionAllowed == canShowSideActionPair;
    }

    private static float rawBaseRailWidthFor(int width,int height,float density,WorkspaceStyle style){
        if (style.cardMode == WorkspaceStyle.CARDS_CUSTOM) {
            int customDp = style.customRailDpFor(false, height > width);
            float maxFraction = Math.max(WorkspaceStyle.CUSTOM_MAX_RAIL_FRACTION, style.maxRailFraction);
            float minPx = Math.round(WorkspaceStyle.MIN_CUSTOM_SIDE_RAIL_DP * density);
            return Math.max(minPx, Math.min(Math.round(customDp * density), width * maxFraction));
        }
        return Math.min(Math.round((height > width ? style.portraitRailDp : style.landscapeRailDp) * density),
                width * style.maxRailFraction);
    }
    static int customRailMinDp(boolean horizontal) {
        return horizontal ? WorkspaceStyle.MIN_CUSTOM_HORIZONTAL_RAIL_DP : WorkspaceStyle.MIN_CUSTOM_SIDE_RAIL_DP;
    }
    static int customRailMaxDp(int sceneWidth, int sceneHeight, float density, boolean horizontal) {
        int minDp = customRailMinDp(horizontal);
        int hardMax = horizontal ? WorkspaceStyle.MAX_CUSTOM_HORIZONTAL_RAIL_DP : WorkspaceStyle.MAX_CUSTOM_SIDE_RAIL_DP;
        if (density <= 0f || sceneWidth <= 0 || sceneHeight <= 0) return hardMax;
        float spanDp = (horizontal ? sceneHeight : sceneWidth) / density;
        float fraction = horizontal ? WorkspaceStyle.CUSTOM_MAX_HORIZONTAL_RAIL_FRACTION : WorkspaceStyle.CUSTOM_MAX_RAIL_FRACTION;
        int dynamicMax = Math.round(spanDp * fraction);
        return Math.max(minDp, Math.min(hardMax, dynamicMax));
    }
    private static float baseRailWidthFor(int width,int height,float density,WorkspaceStyle style){
        float raw=rawBaseRailWidthFor(width,height,density,style);
        if(style.cardMode!=WorkspaceStyle.CARDS_CUSTOM&&isPhonePortraitSideRail(width,height,density,style)){
            return Math.min(raw,Math.max(Math.round(56f*density),raw-Math.round(6f*density)));
        }
        return raw;
    }
    static float railWidthFor(int width, int height, float density, WorkspaceStyle style) {
        if (style.railHidden) return 0f;
        if (style.cardMode == WorkspaceStyle.CARDS_CUSTOM) {
            return rawBaseRailWidthFor(width, height, density, style);
        }
        if (isPhonePortraitSideRail(width, height, density, style)) {
            float raw=rawBaseRailWidthFor(width,height,density,style);
            if(style.cardMode==WorkspaceStyle.CARDS_ICONS)return Math.min(raw,(56f+PHONE_PORTRAIT_RAIL_INSET_DP)*density);
            if (style.compactCards) {
                // Keep the former touch width in windows already too narrow for a 52dp rail.
                float compact = raw * COMPACT_RAIL_SCALE - Math.round(4f * density);
                return Math.min(raw * .82f, Math.max(Math.round(52f * density), compact));
            }
            return baseRailWidthFor(width,height,density,style);
        }
        float base=baseRailWidthFor(width,height,density,style);
        if(style.cardMode==WorkspaceStyle.CARDS_ICONS)return Math.min(base,(56+(height>width?8:12))*density);
        return style.compactCards ? base * COMPACT_RAIL_SCALE : base;
    }

    static boolean isPhonePortrait(int width, int height, float density) {
        return density > 0 && height > width && width / density < PHONE_TOP_RAIL_MAX_WIDTH_DP;
    }

    static boolean usesTopRail(int width, int height, float density, WorkspaceStyle style) {
        if (style.railHidden) return false;
        return style.edgeFor(isPhonePortrait(width, height, density)) == WorkspaceStyle.RailEdge.TOP;
    }

    static boolean isPhonePortraitSideRail(int width, int height, float density, WorkspaceStyle style) {
        return !style.railHidden && style.phonePortraitEdge == WorkspaceStyle.RailEdge.SIDE && isPhonePortrait(width, height, density);
    }

    static boolean isPhoneLandscape(int width, int height, float density) {
        return width > height && height / density < PHONE_LANDSCAPE_MAX_HEIGHT_DP;
    }

    static float primaryRailMarginDp(int width, int height, float density, WorkspaceStyle style) {
        if (!style.railHidden && style.cardMode != WorkspaceStyle.CARDS_ICONS) return CUSTOM_SIDE_MARGIN_DP;
        if (isPhonePortraitSideRail(width, height, density, style)) return PHONE_PORTRAIT_RAIL_GAP_DP;
        return PRIMARY_HORIZONTAL_MARGIN_DP;
    }

    static float primaryOuterMarginDp(int width, int height, float density, WorkspaceStyle style) {
        if (!style.railHidden && style.cardMode == WorkspaceStyle.CARDS_CUSTOM) return CUSTOM_OUTER_MARGIN_DP;
        if (isPhonePortraitSideRail(width, height, density, style)) return PHONE_PORTRAIT_RAIL_OUTER_MARGIN_DP;
        return PRIMARY_HORIZONTAL_MARGIN_DP;
    }

    /**
     * Some phone ROMs report portrait cutout height (~46-52 dp) for landscape statusBars even when
     * the cutout rotated to a side edge (cutoutTop == 0). Cap the landscape top bar inset so the
     * primary card sits cleanly beneath the status bar without encroaching on any top cutout.
     */
    static int sceneTopInset(int displayWidth, int displayHeight, float density, int safeTop, int cutoutTop) {
        if (safeTop <= 0 || density <= 0 || !isPhoneLandscape(displayWidth, displayHeight, density)) return safeTop;
        int cap = Math.round(PHONE_LANDSCAPE_MAX_STATUS_BAR_DP * density);
        return Math.min(safeTop, Math.max(cutoutTop, cap));
    }

    static boolean extendOneStepEdges(boolean oneStep, int width, int height, float density) {
        return oneStep && isPhoneLandscape(width, height, density);
    }

    // Draw under a lateral camera strip, but keep space for actual system buttons.
    static int oneStepSideInset(int safe, int cutout, int tappable) {
        return cutout > 0 && safe <= cutout ? tappable : safe;
    }

    static boolean oneStepGestureBar(int bottom, int cutout, int buttonLeft, int buttonRight, int buttonBottom) {
        return bottom > cutout && buttonLeft == 0 && buttonRight == 0 && buttonBottom == 0;
    }

    static int fullPrimaryLeft(int width, int height, float density, WorkspaceStyle style) {
        return style.railHidden || style.edgeFor(isPhonePortrait(width, height, density)) != WorkspaceStyle.RailEdge.SIDE ? 0
                : Math.round(railWidthFor(width, height, density, style)
                        + primaryRailMarginDp(width, height, density, style) * density);
    }

    private int dp(float value) { return Math.round(value * density); }
    int viewportWidth() { return width; }
    int viewportHeight() { return height; }

    private boolean portrait() { return height > width; }
    boolean railHidden() { return style.railHidden || enlarged; }
    boolean topRail() { return edge == WorkspaceStyle.RailEdge.TOP; }
    boolean bottomRail() { return edge == WorkspaceStyle.RailEdge.BOTTOM; }
    boolean horizontalRail() { return edge != WorkspaceStyle.RailEdge.SIDE; }
    boolean usesTopHandle() { return horizontalRail() || railHidden(); }
    boolean phonePortrait() { return isPhonePortrait(width, height, density); }
    boolean phonePortraitSideRail() { return isPhonePortraitSideRail(width, height, density, style); }
    boolean phoneLandscape() { return isPhoneLandscape(width, height, density); }
    boolean reservesDockCanvas(boolean dockVisible, boolean dockAutoHide) {
        if (fullscreen || enlarged || !dockVisible || dockAutoHide) return false;
        return true;
    }
    float dockInsetDp() {
        return horizontalRail() || phoneLandscape() || phonePortraitSideRail()
                ? DOCK_INSET_DP + TOP_RAIL_DOCK_GAP_DP
                : DOCK_INSET_DP;
    }
    int gap() {
        if (style.cardMode != WorkspaceStyle.CARDS_ICONS) return dp(CUSTOM_RAIL_INSET_DP);
        if (phonePortraitSideRail()) return dp(PHONE_PORTRAIT_RAIL_INSET_DP);
        return dp(portrait() ? 8 : 12);
    }
    private float horizontalEdgeDp() {
        return style.cardMode == WorkspaceStyle.CARDS_CUSTOM ? CUSTOM_HORIZONTAL_EDGE_DP : 4f;
    }
    private float horizontalOuterMarginDp() {
        return style.cardMode == WorkspaceStyle.CARDS_CUSTOM ? CUSTOM_OUTER_MARGIN_DP : PRIMARY_HORIZONTAL_MARGIN_DP;
    }
    float railLeft() {
        if (!horizontalRail()) return style.railRight ? width - railWidth() : 0;
        return dp(horizontalOuterMarginDp()) + (bottomRail() && dockRevealWidth > 0 ? dockRevealWidth + railGap() : 0);
    }
    float railRight() { return horizontalRail() ? Math.max(railLeft() + 1, width - dp(horizontalOuterMarginDp())) : (style.railRight ? width : railWidth()); }
    boolean actionPairHorizontal() {
        return sideActionPair && railWidth() >= 2 * dp(ACTION_BUTTON_DP) + 2 * dp(PAIR_INSET_DP);
    }
    int actionPairWidth() {
        return actionPairHorizontal() ? 2 * dp(ACTION_BUTTON_DP) : Math.min(Math.round(railWidth()), dp(ACTION_BUTTON_DP));
    }
    int actionPairHeight() {
        return actionPairHorizontal() ? dp(ACTION_BUTTON_DP) : 2 * dp(ACTION_BUTTON_DP);
    }
    float actionPairLeft() { return (railLeft() + railRight() - actionPairWidth()) / 2f; }
    int actionPairInset() { return dp(fullscreen ? PAIR_BOTTOM_DP : PAIR_INSET_DP); }
    private int actionPairSpace() { return actionPairHeight() + actionPairInset() + dp(PAIR_INSET_DP); }

    float railTop() {
        if (bottomRail()) return railBottom() - horizontalRailHeight();
        if (topRail()) return dp(horizontalEdgeDp());
        if (railControlSlot != RAIL_CONTROL_TOP) {
            return fullscreen ? dp(4) : dp(phoneLandscape() || phonePortraitSideRail() ? 0 : 8);
        }
        if (sideActionPair && !fullscreen) return Math.max(actionPairSpace(), topControlReservePx);
        float base = dp(phoneLandscape() || phonePortraitSideRail() ? 48 : 56);
        return Math.max(base, topControlReservePx);
    }
    float railBottom() {
        if (bottomRail()) return height - dockInset - dp(horizontalEdgeDp());
        if (topRail()) return railTop() + horizontalRailHeight();
        if (railControlSlot == RAIL_CONTROL_BOTTOM) {
            int base = dp(phoneLandscape() || phonePortraitSideRail() ? 48 : 56);
            int reserve = Math.max(base, bottomControlReservePx);
            return Math.max(railTop() + dp(60), height - reserve);
        }
        if (railControlSlot == RAIL_CONTROL_NONE) {
            return height - dp(phoneLandscape() || phonePortraitSideRail() ? 0 : 8);
        }
        if (sideActionPair && fullscreen) return height - actionPairSpace();
        return height - dp(phoneLandscape() || phonePortraitSideRail() ? 0 : 8);
    }
    float menuHandleTop(float presentedRailBottom, int touchHeight, int safeTop) {
        // Only a top strip displaces the menu. Keep the whole touch target off the app's bottom edge.
        if (!topRail()) return safeTop;
        return presentedRailBottom + horizontalRailGap() + dp(10) - touchHeight / 2f;
    }
    boolean insideMainFromRail(float y) { return bottomRail() ? y < railTop() : y > railBottom(); }
    boolean inHorizontalRail(float y, float innerPad) {
        // Keep the Dock drop target out of the main app when the strip sits close to primary.
        innerPad = Math.min(innerPad, horizontalRailGap());
        return bottomRail() ? y >= railTop() - innerPad && y <= railBottom() : y >= railTop() && y <= railBottom() + innerPad;
    }
    float perspectiveHorizon() { return (railTop() + railBottom()) / 2; }
    float perspectiveCenterX() { return (railLeft() + railRight()) / 2; }
    float railHeight() { return horizontalRail() ? horizontalRailHeight() : Math.max(dp(100), railBottom() - railTop()); }
    float railViewport() { return horizontalRail() ? Math.max(dp(100), railRight() - railLeft()) : railHeight(); }
    float railWidth() { return enlarged ? 0f : railWidthFor(width, height, density, style); }
    private boolean showRailAdd = true;
    // Keep an entry when the rail is empty or the Dock is unavailable. A hidden
    // add tile occupies neither a hit target nor a scroll or centering slot.
    void configureRailAdd(boolean hideWhenPossible, boolean dockAvailable) {
        showRailAdd = !hideWhenPossible || requiresRailAdd(windowCount, fullscreen, dockAvailable);
    }
    static boolean requiresRailAdd(int windowCount, boolean fullscreen, boolean dockAvailable) {
        return windowCount <= 1 || fullscreen || !dockAvailable;
    }
    boolean showsRailAdd() { return showRailAdd; }
    int railEntries() { return Math.max(1, windowCount) - (showRailAdd ? 0 : 1); }
    float railGap() {
        if (style.cardMode == WorkspaceStyle.CARDS_CUSTOM) return dp(CUSTOM_CARD_GAP_DP);
        return dp(style.compactCards ? COMPACT_GAP_DP : 12);
    }
    private int horizontalRailGap() {
        if (style.cardMode == WorkspaceStyle.CARDS_ICONS) return dp(TOP_RAIL_HANDLE_GAP_DP);
        return dp(CUSTOM_CARD_GAP_DP);
    }
    float railBadgeSize() { return horizontalRail() ? horizontalRailHeight() : railCardHeight(); }
    float railItem() { return (horizontalRail() ? horizontalRailCardWidth() : railCardHeight()) + railGap(); }
    private float horizontalRailBaseHeight() {
        return Math.max(dp(72), Math.min(dp(116), Math.round(height * .145f)));
    }
    private float horizontalRailHeight() {
        float base = horizontalRailBaseHeight();
        if (style.cardMode == WorkspaceStyle.CARDS_ICONS) return Math.min(base, dp(56));
        if (style.cardMode == WorkspaceStyle.CARDS_CUSTOM) {
            float custom = dp(style.customRailDpFor(true, portrait()));
            float minHeight = dp(WorkspaceStyle.MIN_CUSTOM_HORIZONTAL_RAIL_DP);
            float maxHeight = Math.max(minHeight, Math.round(height * WorkspaceStyle.CUSTOM_MAX_HORIZONTAL_RAIL_FRACTION));
            return Math.max(minHeight, Math.min(maxHeight, custom));
        }
        // Even on short screens, reserve more than the icons-only strip (56dp + 10dp).
        return style.compactCards ? Math.max(dp(63), Math.round(base * COMPACT_RAIL_SCALE)) : base;
    }
    private float horizontalRailCardWidth() {
        return horizontalRailCardWidthFor(railViewport(), horizontalRailHeight());
    }
    private float horizontalRailCardWidthFor(float viewport, float h) {
        if (style.cardMode == WorkspaceStyle.CARDS_ICONS) return h;
        float ratio = railCardRatio();
        float widthCapFraction = style.cardMode == WorkspaceStyle.CARDS_CUSTOM ? .65f : .42f;
        float maxCardWidth = Math.max(dp(48), viewport * widthCapFraction);
        return Math.max(dp(40), Math.min(maxCardWidth, h * ratio));
    }
    private float railCardRatio() {
        if (railAspectRatio > 0 && Float.isFinite(railAspectRatio)) return railAspectRatio;
        Bounds ref = normalPrimaryCanvas();
        return ref.width() / ref.height();
    }
    private float sideRailCardRatio(float ratio) {
        float maxRatio = phoneLandscape() ? PHONE_LANDSCAPE_RAIL_MAX_ASPECT_RATIO : SIDE_RAIL_MAX_ASPECT_RATIO;
        return Math.min(ratio, maxRatio);
    }
    static int railPreviewBadgeSize(float cardHeight, float density, boolean horizontalRail) {
        int preferred = Math.round((horizontalRail ? 24f : 30f) * density);
        if (cardHeight <= 0f || !Float.isFinite(cardHeight)) return Math.max(1, preferred);
        int maxBadge = Math.max(Math.round(16f * density), Math.round(cardHeight * (horizontalRail ? .5f : .62f)));
        return Math.max(1, Math.min(preferred, maxBadge));
    }
    static float addCardCornerRadiusPx(int cardWidth, int cardHeight, float density) {
        float minEdge = Math.max(1, Math.min(cardWidth, cardHeight));
        return Math.min(Math.round(18f * density), minEdge * .28f);
    }
    static int addCardBadgeSizePx(int cardWidth, int cardHeight, float density) {
        int preferred = Math.round(38f * density);
        int minEdge = Math.max(1, Math.min(cardWidth, cardHeight));
        int maxDiameter = Math.max(1, Math.round(minEdge * .68f));
        return Math.max(1, Math.min(preferred, maxDiameter));
    }
    private Bounds horizontalPrimary(float margin, float reserveDock) {
        float strip = dp(horizontalEdgeDp()) + horizontalRailHeight() + horizontalRailGap();
        float top = bottomRail() ? 0 : strip;
        float bottom = height - reserveDock - (bottomRail() ? strip : 0);
        return new Bounds(margin, top, Math.max(margin + 1, width - margin), Math.max(top + 1, bottom));
    }
    private Bounds normalPrimaryCanvas() {
        Bounds result;
        if (horizontalRail()) {
            result = horizontalPrimary(dp(horizontalOuterMarginDp()), fullscreen ? dp(dockInsetDp()) : dockInset);
        } else {
            float rail = railWidth();
            float railMargin = dp(primaryRailMarginDp(width, height, density, style));
            float outerMargin = dp(primaryOuterMarginDp(width, height, density, style));
            float verticalMargin = phoneLandscape() || phonePortraitSideRail() ? 0 : dp(8);
            float reserveDock = fullscreen ? dp(dockInsetDp()) : dockInset;
            result = new Bounds(rail + railMargin, verticalMargin,
                    Math.max(rail + railMargin + 1, width - outerMargin),
                    Math.max(verticalMargin + 1, height - verticalMargin - reserveDock));
        }
        if (style.aspectRatio > 0) {
            float w = Math.min(result.width(), result.height() * style.aspectRatio);
            float h = w / style.aspectRatio;
            result = new Bounds(result.left + (result.width() - w) / 2, result.top + (result.height() - h) / 2,
                    result.left + (result.width() + w) / 2, result.top + (result.height() + h) / 2);
        }
        return result;
    }
    float sideTilt() {
        if (style.flatRail || style.cardMode == WorkspaceStyle.CARDS_ICONS) return 0;
        if (horizontalRail()) return bottomRail() ? HORIZONTAL_PITCH : -HORIZONTAL_PITCH;
        return style.railRight ? -SIDE_YAW : SIDE_YAW;
    }
    private float railCardHeight() {
        if(style.cardMode==WorkspaceStyle.CARDS_ICONS){
            float railW=railHidden()?baseRailWidthFor(width,height,density,style):railWidth();
            return Math.max(1,Math.min(dp(56),railW-gap()));
        }
        float ratio=railCardRatio();
        float railW=railHidden()?baseRailWidthFor(width,height,density,style):railWidth();
        float available=Math.max(1f,railW-gap());
        float referenceHeight=railReferenceHeight>0&&Float.isFinite(railReferenceHeight)
                ?Math.min(railHeight(),railReferenceHeight):railHeight();
        // Match the canvas before perspective projection. Extra cards scroll instead
        // of reducing the height of every preview to fit a fixed number of rows.
        float contentWidth=sideTilt()==0f?available:available/SIDE_PROJECTED_SCALE;
        float naturalHeight=Math.max(available/sideRailCardRatio(ratio),contentWidth/ratio);
        return Math.max(1f,Math.min(naturalHeight,referenceHeight-railGap()));
    }
    float clampOffset(float offset) {
        if (enlarged) return Math.max(0f, Float.isFinite(offset) ? offset : 0f);
        return RailLayout.clamp(offset, railEntries(), railItem(), railViewport());
    }
    boolean railScrollable() { return RailLayout.maxOffset(railEntries(), railItem(), railViewport()) > 0.5f; }

    private boolean horizontalSplit(int axis) {
        return axis == 1 || (axis == 0 && !portrait());
    }
    record SplitArea(Bounds bounds, boolean horizontal, float gapX, float gapY) {
        SplitArea(Bounds bounds, boolean horizontal, float gap) {
            this(bounds, horizontal, gap, gap);
        }

        float gap() { return horizontal ? gapX : gapY; }

        boolean sameGeometry(SplitArea other) {
            return other != null && horizontal == other.horizontal
                    && gapX == other.gapX && gapY == other.gapY
                    && bounds.left == other.bounds.left && bounds.top == other.bounds.top
                    && bounds.right == other.bounds.right && bounds.bottom == other.bounds.bottom;
        }

        // Keep each button inside its pane and leave the actual seam draggable.
        // A global menu can already occupy the top center with a horizontal rail.
        Bounds menuTarget(java.util.List<Float> weights, int index, float density, int safeTop,
                          float globalLeft, float globalRight, float globalBottom) {
            Bounds pane = PaneLayout.member(bounds, index, weights, horizontal ? 1 : 2, gap());
            float width = Math.min(56 * density, pane.width());
            float left = (pane.left + pane.right - width) / 2;
            float top = Math.max(safeTop, pane.top + (!horizontal && index > 0 ? 4 * density : 0));
            if (top < globalBottom && left < globalRight && left + width > globalLeft) {
                float pad = 6 * density;
                if (globalRight + pad + width <= pane.right) left = globalRight + pad;
                else if (globalLeft - pad - width >= pane.left) left = globalLeft - pad - width;
                else top = globalBottom;
            }
            float height = Math.min(22 * density, pane.bottom - top);
            if (width < 20 * density || height < 12 * density) return null;
            return new Bounds(left, top, left + width, top + height);
        }
    }
    SplitArea splitArea(Bounds target, int axis) {
        Bounds reference = canvasTarget(0, 0);
        Bounds area = fullscreen || enlarged ? target : mapMember(target, reference, reference);
        return new SplitArea(area, horizontalSplit(axis),
                dp(4) * area.width() / reference.width(), dp(4) * area.height() / reference.height());
    }
    Bounds member(Bounds card, int index, int count, float firstWeight, int axis) {
        return PaneLayout.member(card, index, count, firstWeight, horizontalSplit(axis) ? 1 : 2, dp(4));
    }
    Bounds member(Bounds card,int index,java.util.List<Float> weights,int axis) {
        return PaneLayout.member(card,index,weights,horizontalSplit(axis)?1:2,dp(4));
    }

    /** Map a whole split card together, so fullscreen/rail previews cannot add gaps per member. */
    static Bounds mapMember(Bounds target, Bounds reference, Bounds member) {
        float scale = Math.min(target.width() / reference.width(), target.height() / reference.height());
        float left = target.left + (target.width() - reference.width() * scale) / 2;
        float top = target.top + (target.height() - reference.height() * scale) / 2;
        return new Bounds(left + (member.left - reference.left) * scale,
                top + (member.top - reference.top) * scale,
                left + (member.right - reference.left) * scale,
                top + (member.bottom - reference.top) * scale);
    }

    static Bounds mapMemberFill(Bounds target, Bounds reference, Bounds member) {
        float scaleX=target.width()/reference.width(),scaleY=target.height()/reference.height();
        return new Bounds(target.left+(member.left-reference.left)*scaleX,
                target.top+(member.top-reference.top)*scaleY,
                target.left+(member.right-reference.left)*scaleX,
                target.top+(member.bottom-reference.top)*scaleY);
    }

    Bounds freeMember(Bounds card,cn.paperfly.workbench.model.WindowPlacement p){
        float left=card.left+p.x*card.width(),top=card.top+p.y*card.height();
        float caption=Math.min(dp(28),card.height()*.07f);
        return new Bounds(left,top+caption,left+card.width()*p.width,Math.max(top+caption+1,top+card.height()*p.height));
    }

    static boolean fitsAtNativeScale(Bounds pane,int canvasWidth,int canvasHeight){
        float extraX=pane.width()-canvasWidth,extraY=pane.height()-canvasHeight;
        return extraX>=0&&extraX<2f&&extraY>=0&&extraY<2f;
    }
    static Bounds fitCanvasAtNativeScale(Bounds pane,int canvasWidth,int canvasHeight){
        return fitsAtNativeScale(pane,canvasWidth,canvasHeight)
                ?centerNativeCanvas(pane,canvasWidth,canvasHeight):fitCanvas(pane,canvasWidth,canvasHeight);
    }

    static Bounds fitPortraitCanvas(Bounds pane,int canvasWidth,int canvasHeight,boolean nativePixels){
        return nativePixels&&pane.width()>=canvasWidth&&pane.height()>=canvasHeight
                ?centerNativeCanvas(pane,canvasWidth,canvasHeight):fitCanvas(pane,canvasWidth,canvasHeight);
    }

    private static Bounds centerNativeCanvas(Bounds pane,int canvasWidth,int canvasHeight){
        float left=Math.round(pane.left+(pane.width()-canvasWidth)/2f);
        float top=Math.round(pane.top+(pane.height()-canvasHeight)/2f);
        return new Bounds(left,top,left+canvasWidth,top+canvasHeight);
    }

    /** Preserve an old local frame inside the new scene without covering the returning Dock. */
    Bounds transitionFrame(Bounds pane, int canvasWidth, int canvasHeight) {
        float left = Math.max(0, pane.left), right = Math.min(width, pane.right);
        float top = Math.max(0, pane.top), bottom = Math.min(height - dockInset, pane.bottom);
        if (right <= left || bottom <= top || canvasWidth <= 0 || canvasHeight <= 0) return null;
        return fitCanvas(new Bounds(left, top, right, bottom), canvasWidth, canvasHeight);
    }

    /** Fit the existing canvas without stretching, cropping or changing application configuration. */
    static float fitScale(float width, float height, int canvasWidth, int canvasHeight) {
        return Math.min(width / canvasWidth, height / canvasHeight);
    }

    static Bounds fitCanvas(Bounds pane, int canvasWidth, int canvasHeight) {
        float scale = fitScale(pane.width(), pane.height(), canvasWidth, canvasHeight);
        float width = canvasWidth * scale, height = canvasHeight * scale;
        float x = pane.left + (pane.width() - width) / 2, y = pane.top + (pane.height() - height) / 2;
        return new Bounds(x, y, x + width, y + height);
    }

    Bounds target(int slot,float railOffset){
        return target(slot,railOffset,false);
    }
    /** When flatCard is true (freeform cards, 2D overlays, hit bounds), omit 3D perspective inflation. */
    Bounds target(int slot,float railOffset,boolean flatCard){
        Bounds result=canvasTarget(slot,railOffset,flatCard);
        if(slot==0&&!fullscreen&&!enlarged&&style.primaryScale<1f){float w=result.width()*style.primaryScale,h=result.height()*style.primaryScale;
            result=new Bounds(result.left+(result.width()-w)/2,result.top+(result.height()-h)/2,result.left+(result.width()+w)/2,result.top+(result.height()+h)/2);}
        return result;
    }
    /** App configuration ignores the display-only scale; aspect ratio still defines the logical canvas. */
    Bounds canvasTarget(int slot,float railOffset){
        return canvasTarget(slot,railOffset,false);
    }
    Bounds canvasTarget(int slot,float railOffset,boolean flatCard){
        Bounds result=leftTarget(slot,railOffset,flatCard);
        if(slot==0&&!horizontalRail()&&!enlarged&&dockInset>0)result=new Bounds(result.left,result.top,result.right,Math.max(result.top+1,result.bottom-dockInset));
        if(slot==0&&!fullscreen&&!enlarged&&style.aspectRatio>0){float w=Math.min(result.width(),result.height()*style.aspectRatio),h=w/style.aspectRatio;
            result=new Bounds(result.left+(result.width()-w)/2,result.top+(result.height()-h)/2,result.left+(result.width()+w)/2,result.top+(result.height()+h)/2);}
        boolean parkedHorizontal=enlarged&&slot>0&&!style.railHidden
                &&style.edgeFor(phonePortrait())!=WorkspaceStyle.RailEdge.SIDE;
        return !horizontalRail() && style.railRight && !parkedHorizontal
                ? new Bounds(width - result.right, result.top, width - result.left, result.bottom) : result;
    }
    private Bounds leftTarget(int slot, float railOffset, boolean flatCard) {
        if (slot < 0) throw new IllegalArgumentException("Unknown slot");
        if (enlarged && slot == 0) {
            return new Bounds(0, 0, width, height);
        }
        if (enlarged && slot > 0 && !style.railHidden) {
            WorkspaceStyle.RailEdge originalEdge = style.edgeFor(phonePortrait());
            if (originalEdge != WorkspaceStyle.RailEdge.SIDE) {
                float margin = dp(horizontalOuterMarginDp());
                float hLeft = margin;
                float hRight = Math.max(hLeft + 1, width - margin);
                float hViewport = Math.max(dp(100), hRight - hLeft);
                float visualH = horizontalRailHeight();
                float w = horizontalRailCardWidthFor(hViewport, visualH);
                float item = w + railGap();
                float x = hLeft + RailLayout.itemTop(slot - 1, railEntries(), item, hViewport, railOffset) + railGap() / 2;
                float y = originalEdge == WorkspaceStyle.RailEdge.BOTTOM ? height : -visualH;
                return new Bounds(x, y, x + w, y + visualH);
            }
        }
        if (horizontalRail()) {
            if (slot == 0) return horizontalPrimary(fullscreen ? 0 : dp(horizontalOuterMarginDp()), dockInset);
            float visualH = horizontalRailHeight(), w = horizontalRailCardWidth(), item = railItem();
            boolean tilted = !flatCard && style.cardMode != WorkspaceStyle.CARDS_ICONS && sideTilt() != 0f;
            float h = tilted ? visualH / HORIZONTAL_PROJECTED_SCALE : visualH;
            float x = railLeft() + RailLayout.itemTop(slot - 1, railEntries(), item, railViewport(), railOffset) + railGap() / 2;
            float y = railTop() + (visualH - h) / 2f;
            return new Bounds(x, y, x + w, y + h);
        }
        if (fullscreen && slot == 0)
            return new Bounds(fullPrimaryLeft(width, height, density, style), 0, width, height);
        float top = railTop(), gap = gap(), rail = railWidth(), ah = railHeight();
        float railMargin = dp(primaryRailMarginDp(width, height, density, style));
        float outerMargin = dp(primaryOuterMarginDp(width, height, density, style));
        if (slot == 0) {
            float verticalMargin = phoneLandscape() || phonePortraitSideRail() ? 0 : dp(8);
            return new Bounds(rail + railMargin, verticalMargin,
                    Math.max(rail + railMargin + 1, width - outerMargin),
                    Math.max(verticalMargin + 1, height - verticalMargin));
        }
        float item=railItem(),h=railCardHeight();
        float w;
        if(style.cardMode==WorkspaceStyle.CARDS_ICONS){
            w=h;
        }else{
            // Fill the rail's visual width (minus inner inset) and compensate 3D foreshortening when tilted
            // so default, compact and custom share the same tight visual gap to primary even on short screens.
            float visualRail = railHidden() ? baseRailWidthFor(width, height, density, style) : rail;
            float visualW=Math.max(1f,visualRail-gap);
            w=!flatCard&&sideTilt()!=0f?visualW/SIDE_PROJECTED_SCALE:visualW;
        }
        float x=railHidden()?-w:(style.cardMode!=WorkspaceStyle.CARDS_ICONS||phonePortraitSideRail()?(rail-w)/2:(rail+gap-w)/2);
        float y = top + RailLayout.itemTop(slot - 1, railEntries(), item, ah, railOffset)+railGap()/2;
        return new Bounds(x, y, x + w, y + h);
    }

    static final float MAX_HORIZONTAL_COVER_CROP = 1.6f;

    static final class CoverCrop {
        float scaleX, scaleY, translateX, translateY;
        boolean opaque;

        CoverCrop() {
            setIdentity();
        }

        CoverCrop(float scaleX, float scaleY, float translateX, float translateY, boolean opaque) {
            set(scaleX, scaleY, translateX, translateY, opaque);
        }

        void setIdentity() {
            set(1f, 1f, 0f, 0f, true);
        }

        void set(float scaleX, float scaleY, float translateX, float translateY, boolean opaque) {
            this.scaleX = scaleX;
            this.scaleY = scaleY;
            this.translateX = translateX;
            this.translateY = translateY;
            this.opaque = opaque;
        }

        boolean isIdentity() {
            return scaleX == 1f && scaleY == 1f && translateX == 0f && translateY == 0f && opaque;
        }
    }

    // A paused app retains the old split or orientation buffer. Fit its contents
    // inside the whole slot so its card and the rail hit area still agree.
    static void fitSidePreview(float width, float height, int canvasWidth, int canvasHeight, CoverCrop out) {
        if (!needsCoverCrop(width, height, canvasWidth, canvasHeight)) {
            out.setIdentity();
            return;
        }
        float scale = fitScale(width, height, canvasWidth, canvasHeight);
        float sx = Math.min(1f, scale * canvasWidth / width);
        float sy = Math.min(1f, scale * canvasHeight / height);
        out.set(sx, sy, canvasWidth * (1f - sx) / 2f, canvasHeight * (1f - sy) / 2f, false);
    }

    static boolean needsCoverCrop(float targetWidth, float targetHeight, int canvasWidth, int canvasHeight) {
        if (targetWidth <= 0f || targetHeight <= 0f || canvasWidth <= 0 || canvasHeight <= 0) {
            return false;
        }
        float sx = targetWidth / canvasWidth;
        float sy = targetHeight / canvasHeight;
        float maxScale = Math.max(sx, sy);
        return maxScale > 0f && Math.abs(sx - sy) > 0.02f * maxScale;
    }

    /**
     * Computes a local content transform inside a non-uniformly scaled card so that a canvas
     * from the previous orientation renders cleanly without stretching:
     * - Portrait canvas in landscape slot: fills width and top-aligns (shows app header/content).
     * - Landscape canvas in portrait slot: caps horizontal crop at {@link #MAX_HORIZONTAL_COVER_CROP}
     *   and centers vertically over the card surface so wide content is not zoomed into a narrow slice.
     */
    static CoverCrop coverCrop(float targetWidth, float targetHeight, int canvasWidth, int canvasHeight) {
        CoverCrop out = new CoverCrop();
        computeCoverCrop(targetWidth, targetHeight, canvasWidth, canvasHeight, out);
        return out;
    }

    /** Allocation-free variant for hot animation frames. Writes result into {@code out}. */
    static void computeCoverCrop(float targetWidth, float targetHeight, int canvasWidth, int canvasHeight, CoverCrop out) {
        if (!needsCoverCrop(targetWidth, targetHeight, canvasWidth, canvasHeight)) {
            out.setIdentity();
            return;
        }
        float sx = targetWidth / canvasWidth;
        float sy = targetHeight / canvasHeight;
        if (sx >= sy) {
            float my = sx / sy;
            out.set(1f, my, 0f, 0f, true);
            return;
        }
        float s = Math.min(sy, sx * MAX_HORIZONTAL_COVER_CROP);
        float mx = s / sx;
        float my = s / sy;
        float tx = canvasWidth * (1f - mx) * 0.5f;
        float ty = canvasHeight * (1f - my) * 0.5f;
        out.set(mx, my, tx, ty, my >= 0.999f);
    }

    /**
     * Allocation-free full-cover transform that fills the entire card with zero letterboxing
     * and uniform scale (no stretching):
     * - Portrait canvas in landscape slot: fills width and top-aligns.
     * - Landscape canvas in portrait slot: fills height and centers horizontally.
     */
    static void computeFullCoverCrop(float targetWidth, float targetHeight, int canvasWidth, int canvasHeight, CoverCrop out) {
        if (!needsCoverCrop(targetWidth, targetHeight, canvasWidth, canvasHeight)) {
            out.setIdentity();
            return;
        }
        float sx = targetWidth / canvasWidth;
        float sy = targetHeight / canvasHeight;
        if (sx >= sy) {
            out.set(1f, sx / sy, 0f, 0f, true);
            return;
        }
        float mx = sy / sx;
        out.set(mx, 1f, canvasWidth * (1f - mx) * 0.5f, 0f, true);
    }
}
