package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.model.FloatingHubConfig;
import java.util.List;

/**
 * Unified edge-docked floating hub with flagship OEM sidebar feel (ColorOS / HyperOS style):
 * - Idle EDGE_BAR: ultra-slim 4.5dp x 48dp dual-contrast bar along left/right screen edge.
 * - Interactive inward pull: capsule smoothly slides out attached to the finger with damped
 *   elasticity, tactile detent haptic at threshold, velocity flick detection, and eased settle/retract.
 * - Keeps edgeBar permanently attached inside row across gestures so Android never cancels active touches.
 * - Expanded outward push or tap: smoothly slides capsule back into the edge bar.
 * - Vertical/cross-screen drag repositions height and snaps to left/right edge with spring ease.
 * - Hold the bar or a button to move freely. Release without moving to edit the buttons.
 * - Temporary enlargement displays a clear silver "回到原布局" pill.
 */
@SuppressLint("ViewConstructor")
final class WorkbenchFloatingHub extends FrameLayout {
    interface Listener {
        void onAction(FloatingHubConfig.Action action, View anchor);
        void onRestoreLayout();
        boolean onDismissStageRestore();
        void onOpenEditor(View anchor);
        void onPositionChanged(boolean dockedRight, float verticalFraction);
        void onExpandedChanged(boolean expanded);
        default void onExpandInput() {}
        default void onBoundsChanged() {}
        default void onPillWidthChanged() {}
        default void onCornerDragStart(float rawX, float rawY) {}
        default void onCornerDragMove(float rawX, float rawY) {}
        default boolean onCornerDragEnd(float rawX, float rawY, boolean commit) { return false; }
    }

    interface QuickNavHost {
        boolean canScrub();
        boolean canFoldOverview();
        boolean onScrubStart(float anchorCenterX, float anchorTopY, float anchorBottomY, float startFingerX);
        void onScrubMove(float localX, float rawY);
        void onScrubEnd(boolean commit);
        void onDoubleTap();
    }

    private static final float EDGE_BAR_WIDTH_DP = 4.5f;
    private static final int EDGE_HIT_W_DP = 28;
    private static final int EDGE_HIT_H_DP = 64;
    private static final int CAPSULE_BTN_DP = 36;
    private static final int SIDE_MARGIN_DP = 8;
    private static final int TOP_SAFE_DP = 58;
    private static final int BOTTOM_SAFE_DP = 76;
    private static final int CORNER_SAFE_DP = 12;

    private final Listener listener;
    private final int touchSlop;
    private final float density;
    private final int leftBarMarginPx, rightBarMarginPx;
    private boolean preferHorizontal;
    private int availableWidthPx;
    private View visiblePill;
    private int pillWidthPx;
    private int capsuleWidthPx;
    private final float leftSlidePx, rightSlidePx;
    private int capsuleHeightPx;
    private final int longPressMs;
    private final DecelerateInterpolator decel = new DecelerateInterpolator(1.7f);

    private final LinearLayout row;
    private final EdgeBarView edgeBar;
    private final LinearLayout capsule;
    private final LinearLayout restorePill;
    private final TextView restoreLabel;
    private final LinearLayout imeExpandPill;

    private FloatingHubConfig config = FloatingHubConfig.DEFAULT;
    private QuickNavHost quickNavHost;
    private boolean railActiveOn;
    private boolean railActiveEditable = true;
    private String railActiveDescription = FloatingHubConfig.Action.RAIL_ACTIVE.label;
    private boolean snapping;
    private boolean expanded;
    private boolean peeking;
    private boolean collapsing;
    private boolean restoreVisible;
    private boolean restoreOnly;
    private boolean imeExpandVisible;
    private int insetTopPx, insetBottomPx, insetLeftPx, insetRightPx;

    private boolean dragging;
    private boolean cornerDragging;
    private boolean snapDeferred;
    private boolean containerDragging;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private boolean multiTouchCancelled;
    private float startReveal;
    private boolean pullingClose;
    private boolean detentArmed;
    private boolean dragMoved;
    private boolean edgeHeld;
    private boolean buttonHeld;
    private boolean buttonTouchActive;
    private boolean secondTap;
    private boolean scrubbing;
    private boolean awaitingSecondTap;
    private float downRawX, downRawY, startTx, startTy;
    private VelocityTracker velocityTracker;
    private final int[] hitLoc = new int[2];
    private final int[] parentLoc = new int[2];
    private final Rect scratchExcl = new Rect();
    private final Rect lastNotifiedExcl = new Rect();
    private final Runnable longPressTask = this::onEdgeHold;
    private final Runnable pendingSingleTap;

    WorkbenchFloatingHub(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        density = getResources().getDisplayMetrics().density;
        leftBarMarginPx = dp(StageChromePolicy.sidebarBarMarginDp(android.os.Build.MANUFACTURER, false));
        rightBarMarginPx = dp(StageChromePolicy.sidebarBarMarginDp(android.os.Build.MANUFACTURER, true));
        int capsuleInsetPx = dp(EDGE_HIT_W_DP) + dp(SIDE_MARGIN_DP);
        leftSlidePx = StageChromePolicy.sidebarSlideDistancePx(capsuleInsetPx, leftBarMarginPx, density);
        rightSlidePx = StageChromePolicy.sidebarSlideDistancePx(capsuleInsetPx, rightBarMarginPx, density);
        this.pendingSingleTap = () -> {
            if (!awaitingSecondTap) return;
            awaitingSecondTap = false;
            setExpanded(!expanded);
        };
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.longPressMs = ViewConfiguration.getLongPressTimeout();
        setClipChildren(false);
        setClipToPadding(false);

        row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);

        edgeBar = new EdgeBarView(context);
        edgeBar.setContentDescription("工作台侧边栏把手，轻点或向内拉展开，长按拖动换边或调高度，长按松手编辑");
        edgeBar.setTooltipText("轻点或内拉展开 · 长按拖动换位");

        capsule = new LinearLayout(context);
        capsule.setOrientation(LinearLayout.VERTICAL);
        capsule.setGravity(Gravity.CENTER);
        capsule.setBackground(WorkbenchUi.glass(context, 22));
        capsule.setElevation(dp(10));
        capsule.setPadding(dp(4), dp(5), dp(4), dp(5));
        capsule.setClickable(true);

        restorePill = new LinearLayout(context);
        restorePill.setOrientation(LinearLayout.HORIZONTAL);
        restorePill.setGravity(Gravity.CENTER_VERTICAL);
        restorePill.setBackground(WorkbenchUi.touch(context, WorkbenchUi.ACCENT, 18));
        restorePill.setElevation(dp(10));
        restorePill.setPadding(dp(10), dp(7), dp(12), dp(7));
        restorePill.setFocusable(true);
        restorePill.setContentDescription("回到原布局");
        ImageView restoreIcon = WorkbenchUi.icon(context, WorkbenchIcon.Kind.COLLAPSE, WorkbenchUi.ON_ACCENT);
        restorePill.addView(restoreIcon, new LinearLayout.LayoutParams(dp(15), dp(15)));
        restoreLabel = WorkbenchUi.text(context, "回到原布局", 12, WorkbenchUi.ON_ACCENT);
        restoreLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        restoreLabel.setSingleLine(true);
        LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(-2, -2);
        lblLp.leftMargin = dp(5);
        restorePill.addView(restoreLabel, lblLp);
        restorePill.setOnClickListener(v -> listener.onRestoreLayout());
        restorePill.setOnLongClickListener(v -> listener.onDismissStageRestore());
        restorePill.setLongClickable(false);

        imeExpandPill = new LinearLayout(context);
        imeExpandPill.setOrientation(LinearLayout.HORIZONTAL);
        imeExpandPill.setGravity(Gravity.CENTER_VERTICAL);
        imeExpandPill.setBackground(WorkbenchUi.touch(context, WorkbenchUi.ACCENT, 18));
        imeExpandPill.setElevation(dp(10));
        imeExpandPill.setPadding(dp(10), dp(7), dp(12), dp(7));
        imeExpandPill.setFocusable(true);
        imeExpandPill.setContentDescription("临时展开当前输入窗口");
        ImageView expandIcon = WorkbenchUi.icon(context, WorkbenchIcon.Kind.RESIZE, WorkbenchUi.ON_ACCENT);
        imeExpandPill.addView(expandIcon, new LinearLayout.LayoutParams(dp(15), dp(15)));
        TextView expandLabel = WorkbenchUi.text(context, "展开输入", 12, WorkbenchUi.ON_ACCENT);
        expandLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        expandLabel.setSingleLine(true);
        LinearLayout.LayoutParams expandLblLp = new LinearLayout.LayoutParams(-2, -2);
        expandLblLp.leftMargin = dp(5);
        imeExpandPill.addView(expandLabel, expandLblLp);
        imeExpandPill.setOnClickListener(v -> listener.onExpandInput());

        addView(row, new LayoutParams(-2, -2));
        buildRow();
        rebuildCapsuleButtons();
        updateCapsuleLayout(true);
        syncVisibility();
    }

    void setQuickNavHost(QuickNavHost host) {
        this.quickNavHost = host;
    }

    // The edge hit box, buttons, pill labels and slide distances share one display density.
    // Carry presentation state across display changes, never a partial gesture or snap.
    WorkbenchFloatingHub forDisplay(Context context) {
        WorkbenchFloatingHub next = new WorkbenchFloatingHub(context, listener);
        next.setQuickNavHost(quickNavHost);
        next.setHorizontal(preferHorizontal);
        next.expanded = expanded;
        next.applyConfig(config);
        next.setRailActiveState(railActiveOn, railActiveEditable, railActiveDescription);
        next.setRestoreState(restoreVisible, restoreOnly, restorePill.isLongClickable());
        next.setImeExpandVisible(imeExpandVisible);
        next.resetCapsuleTransforms();
        next.syncVisibility();
        next.setVisibility(getVisibility());
        return next;
    }

    void setImeExpandVisible(boolean visible) {
        if (imeExpandVisible == visible) return;
        imeExpandVisible = visible;
        syncVisibility();
        if (!dragging) snapToConfig(false);
    }

    private void onEdgeHold() {
        if (!edgeBar.pressed || dragMoved || peeking || pullingClose || restoreOnly) return;
        settleInterruptedTransition();
        // A single hold always belongs to positioning, including on a scrollable ribbon.
        if (secondTap && !expanded && quickNavHost != null && quickNavHost.canScrub()
                && startQuickNavScrub()) {
            scrubbing = true;
        } else {
            edgeHeld = true;
            edgeBar.invalidate();
        }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    void finishScrubFromHost() {
        removeCallbacks(longPressTask);
        removeCallbacks(pendingSingleTap);
        awaitingSecondTap = false;
        if (scrubbing) {
            scrubbing = false;
            secondTap = false;
            edgeBar.pressed = false;
            edgeBar.invalidate();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
    }

    @Override public void setVisibility(int visibility) {
        if (visibility != VISIBLE) {
            cancelActiveTouch();
            finishScrubFromHost();
        }
        super.setVisibility(visibility);
        notifyBoundsIfChanged();
    }

    private boolean startQuickNavScrub() {
        ViewParent parent = getParent();
        if (!(parent instanceof View) || quickNavHost == null) return false;
        View host = (View) parent;
        host.getLocationOnScreen(parentLoc);
        edgeBar.getLocationOnScreen(hitLoc);
        float anchorCenterX = (hitLoc[0] - parentLoc[0]) + edgeBar.getWidth() * 0.5f;
        float anchorTopY = hitLoc[1] - parentLoc[1];
        float anchorBottomY = anchorTopY + edgeBar.getHeight();
        float localFingerX = downRawX - parentLoc[0];
        return quickNavHost.onScrubStart(anchorCenterX, anchorTopY, anchorBottomY, localFingerX);
    }

    static WorkbenchIcon.Kind iconFor(FloatingHubConfig.Action action) {
        if (action == null) return WorkbenchIcon.Kind.MENU;
        switch (action) {
            case DOCK: return WorkbenchIcon.Kind.DOCK;
            case SWITCH_MODE: return WorkbenchIcon.Kind.MULTITASK;
            case OPEN_ON_PHYSICAL: return WorkbenchIcon.Kind.PHYSICAL_SCREEN;
            case ENLARGE: return WorkbenchIcon.Kind.ENLARGE;
            case ADD_APP: return WorkbenchIcon.Kind.PLUS;
            case FULLSCREEN: return WorkbenchIcon.Kind.FULLSCREEN;
            case RAIL_ACTIVE: return WorkbenchIcon.Kind.LIVE;
            case BACK_APP: return WorkbenchIcon.Kind.BACK;
            case TRANSFER_SHELF: return WorkbenchIcon.Kind.CLIPBOARD;
            case HOME: return WorkbenchIcon.Kind.EXIT;
            case MENU:
            default: return WorkbenchIcon.Kind.MENU;
        }
    }

    FloatingHubConfig config() {
        return config;
    }

    boolean isExpanded() {
        return expanded;
    }

    boolean isDragging() {
        return dragging;
    }

    void cancelDrag() {
        if (!dragging && !containerDragging && !cornerDragging && !edgeBar.pressed && !buttonTouchActive) return;
        multiTouchCancelled = true;
        cancelActiveTouch();
    }

    void snapToCurrent(boolean animate) {
        snapDeferred = false;
        if (!dragging) snapToConfig(animate);
    }

    void applyConfigDeferred(FloatingHubConfig next) {
        snapDeferred = true;
        applyConfigInternal(next, false);
    }

    void commitDeferredSnap(boolean animate) {
        snapDeferred = false;
        if (!dragging) snapToConfig(animate);
    }

    int cornerDockReserveWidthPx() {
        if (restoreOnly) return pillWidthPx;
        int capsuleW = capsuleWidthPx + 2 * dp(SIDE_MARGIN_DP);
        return StageChromePolicy.hubRowWidth(capsuleW, handleWidthPx(), pillWidthPx);
    }

    private int handleWidthPx() {
        if (config.idleStyle != FloatingHubConfig.IdleStyle.EDGE_BAR) return 0;
        int barSide = config.effectiveDockedRight() ? rightBarMarginPx : leftBarMarginPx;
        return dp(EDGE_HIT_W_DP) + Math.max(0, barSide - dp(3));
    }

    private boolean effectiveDockedRight() {
        return config.effectiveDockedRight();
    }

    private float effectiveVerticalFraction() {
        return config.effectiveVerticalFraction();
    }

    private int topSafeMarginDp() {
        return config.placement == FloatingHubConfig.Placement.AUTO ? TOP_SAFE_DP : CORNER_SAFE_DP;
    }

    private int bottomSafeMarginDp() {
        return config.placement == FloatingHubConfig.Placement.AUTO ? BOTTOM_SAFE_DP : CORNER_SAFE_DP;
    }

    View anchorView() {
        if (capsule.getVisibility() == VISIBLE) return capsule;
        if (restorePill.getVisibility() == VISIBLE) return restorePill;
        return edgeBar;
    }

    void setSafeInsets(int left, int top, int right, int bottom) {
        if (insetLeftPx == left && insetTopPx == top && insetRightPx == right && insetBottomPx == bottom) return;
        insetLeftPx = left;
        insetTopPx = top;
        insetRightPx = right;
        insetBottomPx = bottom;
        if (!dragging && !snapDeferred) snapToConfig(false);
    }

    void applyConfig(FloatingHubConfig next) {
        applyConfigInternal(next, true);
    }

    private void applyConfigInternal(FloatingHubConfig next, boolean snapImmediately) {
        if (next == null) next = FloatingHubConfig.DEFAULT;
        boolean wasRight = config.effectiveDockedRight();
        boolean nextRight = next.effectiveDockedRight();
        boolean actionsChanged = !config.actions.equals(next.actions);
        boolean styleChanged = config.idleStyle != next.idleStyle;
        boolean sideChanged = wasRight != nextRight;
        boolean placementChanged = config.placement != next.placement;
        if (!snapImmediately && sideChanged && row.getWidth() > 0) {
            float shift = capsule.getVisibility() == VISIBLE
                    ? capsule.getLeft() + capsule.getRight() - row.getWidth()
                    : (nextRight ? -1f : 1f) * (row.getWidth() - leftBarMarginPx - rightBarMarginPx
                            - EDGE_BAR_WIDTH_DP * density);
            setTranslationX(getTranslationX() + shift);
        }
        config = next;
        if (actionsChanged || styleChanged || sideChanged || placementChanged) {
            capsule.animate().cancel();
            endSlideTracking();
            collapsing = false;
            resetCapsuleTransforms();
            if (actionsChanged) rebuildCapsuleButtons();
            if (actionsChanged || styleChanged || sideChanged) updateCapsuleLayout(actionsChanged);
            syncVisibility();
        }
        if (snapImmediately && !dragging && !snapDeferred) snapToConfig(false);
    }

    void setRestoreState(boolean showRestore, boolean onlyRestore, boolean canDismiss) {
        if (restorePill.isLongClickable() != canDismiss) {
            restorePill.setLongClickable(canDismiss);
            restorePill.setContentDescription(canDismiss ? "回到原布局，长按收起本次按钮" : "回到原布局");
        }
        if (restoreVisible == showRestore && restoreOnly == onlyRestore) return;
        if (onlyRestore) cancelActiveTouch();
        restoreVisible = showRestore;
        restoreOnly = onlyRestore;
        if (onlyRestore) {
            capsule.animate().cancel();
            expanded = false;
            endSlideTracking();
            collapsing = false;
            resetCapsuleTransforms();
        }
        syncVisibility();
        if (!dragging) snapToConfig(false);
    }

    // The previous capsule was already visible. Do not replay the edge reveal on the first tiled frame.
    void showExpandedFromStageBar() {
        if (restoreOnly) return;
        capsule.animate().cancel();
        endSlideTracking();
        collapsing = false;
        expanded = true;
        resetCapsuleTransforms();
        syncVisibility();
        listener.onExpandedChanged(true);
    }

    void setExpanded(boolean value) {
        if (restoreOnly) value = false;
        if (expanded == value && !peeking && !pullingClose) return;
        settleCapsule(value, 0f);
    }

    // Tap, pull, reversal and cancellation all start from the currently displayed pose.
    private void settleCapsule(boolean open, float towardTargetDpPerSecond) {
        boolean changed = expanded != open;
        boolean wasHidden = capsule.getVisibility() != VISIBLE;
        capsule.animate().cancel();
        expanded = open;
        endSlideTracking();
        collapsing = !open && !wasHidden && config.idleStyle == FloatingHubConfig.IdleStyle.EDGE_BAR;
        if (wasHidden && open) {
            syncVisibility();
            capsule.setTranslationX(collapsedTranslationX());
            capsule.setAlpha(0f);
        } else if (!open && !collapsing) {
            syncVisibility();
        } else {
            // A preview disables every button. Enable them on release without resetting translation.
            syncCapsuleInteractivity();
        }
        if (open || collapsing) {
            float collapsedX = collapsedTranslationX();
            float target = open ? 0f : collapsedX;
            float remaining = (target - capsule.getTranslationX()) / collapsedX;
            capsule.animate()
                    .translationX(target)
                    .alpha(open ? 1f : 0f)
                    .setDuration(StageChromePolicy.sidebarSettleMillis(remaining, towardTargetDpPerSecond))
                    .setInterpolator(decel)
                    .withEndAction(open ? null : this::finishCollapse)
                    .start();
        }
        if (changed) listener.onExpandedChanged(open);
    }

    private void finishCollapse() {
        if (!collapsing) return;
        collapsing = false;
        syncVisibility();
        resetCapsuleTransforms();
    }

    // The host also requests collapse when another finger lands outside this view.
    // Cancel through the hierarchy so pressed buttons and delayed holds are cleared too.
    private void cancelActiveTouch() {
        if (!edgeBar.pressed && !buttonTouchActive && !containerDragging && !pullingClose) return;
        long now = android.os.SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    boolean collapse() {
        cancelActiveTouch();
        if (!expanded && !peeking) return false;
        setExpanded(false);
        return true;
    }

    /** Cleanly settle any cancelled expand/collapse animation back to a deterministic state. */
    private void settleInterruptedTransition() {
        capsule.animate().cancel();
        if (collapsing || (!expanded && peeking)) {
            collapsing = false;
            peeking = false;
            resetCapsuleTransforms();
            syncVisibility();
            snapToConfig(false);
        } else if (expanded) {
            pullingClose = false;
            resetCapsuleTransforms();
            syncCapsuleInteractivity();
        }
    }

    /** Reserve only the edge beside visible controls, including the full stack of draggable buttons. */
    boolean exclusionRect(Rect out, int sceneWidth, int sceneHeight) {
        if (getVisibility() != VISIBLE || sceneWidth <= 0 || sceneHeight <= 0 || restoreOnly) return false;
        int w = dp(StageChromePolicy.EDGE_EXCLUSION_WIDTH_DP);
        int h = dp(StageChromePolicy.EDGE_EXCLUSION_HEIGHT_DP);
        if (isCapsuleInteractive()) {
            w = dp(EDGE_HIT_W_DP) + dp(SIDE_MARGIN_DP) + capsuleWidthPx;
            if (config.idleStyle == FloatingHubConfig.IdleStyle.TRANSLUCENT_CAPSULE) w -= dp(EDGE_HIT_W_DP);
            h = Math.max(h, capsuleHeightPx);
        }
        boolean dockedRight = effectiveDockedRight();
        w += dockedRight ? insetRightPx : insetLeftPx;
        int centerY = Math.round(getTranslationY() + Math.max(dp(EDGE_HIT_H_DP), getHeight()) * 0.5f);
        int[] range = StageChromePolicy.edgeExclusionVerticalRange(centerY, h, sceneHeight);
        if (range[1] <= range[0]) return false;
        if (dockedRight) {
            out.set(Math.max(0, sceneWidth - w), range[0], sceneWidth, range[1]);
        } else {
            out.set(0, range[0], Math.min(sceneWidth, w), range[1]);
        }
        return !out.isEmpty();
    }

    private float collapsedTranslationX() {
        return effectiveDockedRight() ? rightSlidePx : -leftSlidePx;
    }

    private void resetCapsuleTransforms() {
        capsule.setTranslationX(0f);
        capsule.setAlpha(1f);
    }

    private void beginSlide(boolean closing) {
        capsule.animate().cancel();
        startReveal = capsule.getVisibility() == VISIBLE
                ? 1f - capsule.getTranslationX() / collapsedTranslationX() : 0f;
        pullingClose = closing;
        peeking = !closing;
        collapsing = detentArmed = false;
        syncVisibility();
    }

    private void endSlideTracking() {
        recycleVelocityTracker();
        peeking = pullingClose = detentArmed = false;
    }

    private float inwardTravel(MotionEvent event) {
        float dx = (event.getRawX() - downRawX) / density;
        return effectiveDockedRight() ? -dx : dx;
    }

    private void updateSlide(MotionEvent event) {
        float inward = inwardTravel(event);
        float travel = pullingClose ? -inward : inward;
        boolean ready = StageChromePolicy.sidebarReady(travel, detentArmed);
        if (ready && !detentArmed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        detentArmed = ready;

        float reveal = StageChromePolicy.sidebarReveal(startReveal, travel, touchSlop / density, pullingClose);
        capsule.setTranslationX(collapsedTranslationX() * (1f - reveal));
        capsule.setAlpha(Math.min(1f, reveal));
    }

    private void finishSlide(MotionEvent event) {
        finishSlide(event.getActionMasked(), event);
    }

    private void finishSlide(int effectiveAction, MotionEvent event) {
        float velocity = 0f;
        if (velocityTracker != null && effectiveAction == MotionEvent.ACTION_UP) {
            velocityTracker.addMovement(event);
            velocityTracker.computeCurrentVelocity(1000);
            float vx = velocityTracker.getXVelocity() / density;
            velocity = effectiveDockedRight() ? -vx : vx;
        }
        float travel = inwardTravel(event);
        if (pullingClose) {
            travel = -travel;
            velocity = -velocity;
        }
        boolean commit = effectiveAction == MotionEvent.ACTION_UP
                && StageChromePolicy.shouldCommitSidebarPull(travel, velocity, detentArmed);
        boolean open = pullingClose ? !commit : commit;
        settleCapsule(open, commit ? velocity : -velocity);
    }

    private void notifyBoundsIfChanged() {
        ViewParent parent = getParent();
        if (!(parent instanceof View)) return;
        View host = (View) parent;
        boolean hasExcl = exclusionRect(scratchExcl, host.getWidth(), host.getHeight());
        if (!hasExcl) scratchExcl.setEmpty();
        if (!scratchExcl.equals(lastNotifiedExcl)) {
            lastNotifiedExcl.set(scratchExcl);
            listener.onBoundsChanged();
        }
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (restoreOnly || edgeBar.getVisibility() == VISIBLE && !expanded && !peeking
                && config.idleStyle == FloatingHubConfig.IdleStyle.EDGE_BAR) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            activePointerId = event.getPointerId(0);
            multiTouchCancelled = false;
            buttonTouchActive = true;
            buttonHeld = false;
            downRawX = event.getRawX();
            downRawY = event.getRawY();
            containerDragging = false;
            // A short flick may only produce one MOVE beyond slop. Include the button's
            // initial samples, before we know whether the child click will be intercepted.
            if (expanded && config.idleStyle == FloatingHubConfig.IdleStyle.EDGE_BAR) {
                startVelocityTracking(event);
            }
            return false;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            multiTouchCancelled = true;
            buttonHeld = false;
            buttonTouchActive = false;
            recycleVelocityTracker();
            return false;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            if (event.getPointerId(event.getActionIndex()) == activePointerId) {
                multiTouchCancelled = true;
                buttonHeld = false;
                buttonTouchActive = false;
                recycleVelocityTracker();
            }
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (multiTouchCancelled || activePointerId == MotionEvent.INVALID_POINTER_ID) return false;
            int idx = event.findPointerIndex(activePointerId);
            if (idx < 0 || event.getPointerCount() > 1) return false;
            if (velocityTracker != null) velocityTracker.addMovement(event);
            float rawX = pointerRawX(event, idx);
            float rawY = pointerRawY(event, idx);
            float dx = rawX - downRawX;
            float dy = rawY - downRawY;
            StageChromePolicy.SidebarMove move = StageChromePolicy.classifySidebarMove(
                    expanded, effectiveDockedRight(), buttonHeld, dx, dy, touchSlop);
            if (!containerDragging && move != StageChromePolicy.SidebarMove.PENDING) {
                buttonTouchActive = false;
                // The visible handle is only a few dp from the edge. Allow pushing the menu
                // itself back, while keeping vertical and cross-screen repositioning intact.
                if (config.idleStyle == FloatingHubConfig.IdleStyle.EDGE_BAR
                        && move == StageChromePolicy.SidebarMove.PUSH_CLOSE) {
                    beginSlide(true);
                    updateSlide(event);
                    return true;
                }
                containerDragging = true;
                beginReposition(buttonHeld);
                buttonHeld = false;
                updatePosition(rawX, rawY);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            recycleVelocityTracker();
            boolean edit = !multiTouchCancelled && buttonHeld && action == MotionEvent.ACTION_UP && isCapsuleInteractive();
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            multiTouchCancelled = false;
            buttonTouchActive = false;
            buttonHeld = false;
            if (edit) listener.onOpenEditor(anchorView());
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (pullingClose) {
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                multiTouchCancelled = true;
                finishSlide(MotionEvent.ACTION_CANCEL, event);
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (velocityTracker != null) velocityTracker.addMovement(event);
                updateSlide(event);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                finishSlide(multiTouchCancelled ? MotionEvent.ACTION_CANCEL : action, event);
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                multiTouchCancelled = false;
            }
            return true;
        }
        if (!containerDragging) {
            // No button accepted DOWN (for example the space between two actions).
            if (action == MotionEvent.ACTION_DOWN) {
                buttonTouchActive = false;
                recycleVelocityTracker();
            }
            return super.onTouchEvent(event);
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            multiTouchCancelled = true;
            containerDragging = false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            finishReposition(MotionEvent.ACTION_CANCEL, downRawX, downRawY);
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            if (event.getPointerId(event.getActionIndex()) == activePointerId) {
                multiTouchCancelled = true;
                containerDragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                finishReposition(MotionEvent.ACTION_CANCEL, downRawX, downRawY);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            int idx = event.findPointerIndex(activePointerId);
            if (!multiTouchCancelled && idx >= 0) {
                updatePosition(pointerRawX(event, idx), pointerRawY(event, idx));
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            int idx = event.findPointerIndex(activePointerId);
            int finalAction = (!multiTouchCancelled && action == MotionEvent.ACTION_UP && idx >= 0)
                    ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL;
            float rawX = idx >= 0 ? pointerRawX(event, idx) : downRawX;
            float rawY = idx >= 0 ? pointerRawY(event, idx) : downRawY;
            containerDragging = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            multiTouchCancelled = false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            finishReposition(finalAction, rawX, rawY);
        }
        return true;
    }

    private static float pointerRawX(MotionEvent event, int index) {
        return event.getRawX() + (event.getX(index) - event.getX(0));
    }

    private static float pointerRawY(MotionEvent event, int index) {
        return event.getRawY() + (event.getY(index) - event.getY(0));
    }

    private void beginReposition(boolean held) {
        cancelSnap();
        recycleVelocityTracker();
        settleInterruptedTransition();
        // A snap can advance between DOWN and the first drag sample. Pick up the
        // current pose, but keep the finger's travel through touch slop.
        startTx = getTranslationX();
        startTy = getTranslationY();
        dragging = true;
        cornerDragging = config.placement.isCorner();
        if (cornerDragging) {
            listener.onCornerDragStart(downRawX, downRawY);
        }
        if (!held) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    private void updatePosition(float rawX, float rawY) {
        if (!(getParent() instanceof View)) return;
        View host = (View) getParent();
        float maxX = Math.max(0f, host.getWidth() - getWidth());
        float maxY = Math.max(0f, host.getHeight() - getHeight());
        setTranslationX(Math.max(0f, Math.min(maxX, startTx + rawX - downRawX)));
        setTranslationY(Math.max(0f, Math.min(maxY, startTy + rawY - downRawY)));
        if (cornerDragging) {
            listener.onCornerDragMove(rawX, rawY);
        }
    }

    private void finishReposition(int finalAction, float rawX, float rawY) {
        dragging = false;
        boolean wasCornerDrag = cornerDragging;
        cornerDragging = false;
        if (finalAction == MotionEvent.ACTION_UP) {
            updatePosition(rawX, rawY);
            if (wasCornerDrag && listener.onCornerDragEnd(rawX, rawY, true)) {
                return;
            }
            handleEdgeDragEnd(rawX, getTranslationY());
        } else {
            if (wasCornerDrag) {
                listener.onCornerDragEnd(rawX, rawY, false);
            }
            snapToConfig(true);
        }
    }

    /** Mirror only the row. Its children stay attached and retain their own reading direction. */
    private void buildRow() {
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(EDGE_HIT_W_DP), dp(EDGE_HIT_H_DP));
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(-2, -2);
        capLp.leftMargin = dp(SIDE_MARGIN_DP);
        capLp.rightMargin = dp(SIDE_MARGIN_DP);
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(-2, dp(36));
        resLp.leftMargin = dp(6);
        resLp.rightMargin = dp(6);
        LinearLayout.LayoutParams imeLp = new LinearLayout.LayoutParams(-2, dp(36));
        imeLp.leftMargin = dp(6);
        imeLp.rightMargin = dp(6);
        row.addView(edgeBar, barLp);
        row.addView(capsule, capLp);
        row.addView(imeExpandPill, imeLp);
        row.addView(restorePill, resLp);
        for (int i = 0; i < row.getChildCount(); i++) {
            row.getChildAt(i).setLayoutDirection(LAYOUT_DIRECTION_LOCALE);
        }
    }

    void setHorizontal(boolean enabled) {
        if (preferHorizontal == enabled) return;
        preferHorizontal = enabled;
        cancelActiveTouch();
        updateCapsuleLayout(false);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // The WRAP_CONTENT hub gets the scene's upper bound before its layout
        // callback. Resolve a width change now so that callback need not relayout
        // the row. Never use the measured width of the capsule itself.
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.AT_MOST) {
            setAvailableWidth(MeasureSpec.getSize(widthSpec) - insetLeftPx - insetRightPx);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    // Also used before reserving Dock space, including while the hub is hidden.
    void setAvailableWidth(int width) {
        if (availableWidthPx == width) return;
        availableWidthPx = width;
        updateCapsuleLayout(false);
    }

    private void updateCapsuleLayout(boolean buttonsChanged) {
        int count = config.actions.size();
        int button = dp(CAPSULE_BTN_DP);
        int line = Math.max(1, dp(.75f)), margin = dp(2);
        int gap = line + 2 * margin;
        int padding = capsule.getPaddingLeft() + capsule.getPaddingRight();
        boolean horizontal = StageChromePolicy.horizontalHubFits(preferHorizontal, availableWidthPx,
                count, button, gap, padding + 2 * dp(SIDE_MARGIN_DP), handleWidthPx(), pillWidthPx);
        int orientation = horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
        if (!buttonsChanged && capsule.getOrientation() == orientation) return;
        int span = StageChromePolicy.hubActionSpan(count, button, gap);
        capsuleWidthPx = padding + (horizontal ? span : button);
        capsuleHeightPx = capsule.getPaddingTop() + capsule.getPaddingBottom() + (horizontal ? button : span);
        capsule.setOrientation(orientation);
        // Orientation changes and newly added buttons already request row layout.
        // Update the existing margins in place and keep the buttons and their focus.
        for (int i = 1; i < capsule.getChildCount(); i += 2) {
            View sep = capsule.getChildAt(i);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) sep.getLayoutParams();
            lp.width = horizontal ? line : dp(18);
            lp.height = horizontal ? dp(18) : line;
            lp.leftMargin = lp.rightMargin = horizontal ? margin : 0;
            lp.topMargin = lp.bottomMargin = horizontal ? 0 : margin;
        }
    }

    private void rebuildCapsuleButtons() {
        List<FloatingHubConfig.Action> actions = config.verticalOrderedActions();
        capsule.removeAllViews();
        Context c = getContext();
        int btnSize = dp(CAPSULE_BTN_DP);
        for (int i = 0; i < actions.size(); i++) {
            FloatingHubConfig.Action act = actions.get(i);
            if (i > 0) {
                View sep = new View(c);
                sep.setBackgroundColor(0x22ffffff);
                capsule.addView(sep, new LinearLayout.LayoutParams(0, 0));
            }
            FrameLayout btn = new FrameLayout(c);
            btn.setTag(act);
            boolean isMenu = act == FloatingHubConfig.Action.MENU;
            btn.setBackground(WorkbenchUi.touch(c, isMenu ? 0x24ffffff : 0, 18));
            btn.setFocusable(true);
            btn.setContentDescription(act.label);
            btn.setTooltipText(act.label);
            ImageView iv = WorkbenchUi.icon(c, iconFor(act), WorkbenchUi.INK);
            btn.addView(iv, new LayoutParams(dp(18), dp(18), Gravity.CENTER));
            btn.setOnClickListener(v -> {
                if (!isCapsuleInteractive()) return;
                if (config.idleStyle == FloatingHubConfig.IdleStyle.EDGE_BAR && expanded
                        && StageChromePolicy.shouldCollapseHubOnAction(act)) {
                    setExpanded(false);
                }
                listener.onAction(act, anchorView());
            });
            btn.setOnLongClickListener(v -> {
                if (!isCapsuleInteractive() || multiTouchCancelled) return false;
                // Defer touch editing until UP so a held button can become a drag.
                // Keyboard and accessibility actions have no touch UP to wait for.
                if (buttonTouchActive) buttonHeld = true;
                else listener.onOpenEditor(anchorView());
                return true;
            });
            capsule.addView(btn, new LinearLayout.LayoutParams(btnSize, btnSize));
        }
        applyRailActiveStateToButton();
    }

    void setRailActiveState(boolean active, boolean editable, String description) {
        String resolvedDesc = description == null || description.isEmpty()
                ? FloatingHubConfig.Action.RAIL_ACTIVE.label : description;
        if (railActiveOn == active && railActiveEditable == editable
                && java.util.Objects.equals(railActiveDescription, resolvedDesc)) {
            return;
        }
        railActiveOn = active;
        railActiveEditable = editable;
        railActiveDescription = resolvedDesc;
        applyRailActiveStateToButton();
    }

    private void applyRailActiveStateToButton() {
        Context c = getContext();
        boolean highlighted = railActiveEditable && railActiveOn;
        int tint = highlighted ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK;
        int fill = highlighted ? WorkbenchUi.ACCENT : 0;
        for (int i = 0; i < capsule.getChildCount(); i++) {
            View child = capsule.getChildAt(i);
            if (child.getTag() != FloatingHubConfig.Action.RAIL_ACTIVE || !(child instanceof FrameLayout)) continue;
            FrameLayout btn = (FrameLayout) child;
            btn.setBackground(WorkbenchUi.touch(c, fill, 18));
            btn.setAlpha(railActiveEditable ? 1f : 0.45f);
            btn.setContentDescription(railActiveDescription);
            btn.setTooltipText(railActiveDescription);
            if (btn.getChildCount() > 0 && btn.getChildAt(0) instanceof ImageView) {
                ((ImageView) btn.getChildAt(0)).setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.LIVE, tint));
            }
        }
    }

    private boolean isCapsuleInteractive() {
        if (restoreOnly || peeking || collapsing || pullingClose) return false;
        return expanded || config.idleStyle == FloatingHubConfig.IdleStyle.TRANSLUCENT_CAPSULE;
    }

    private void syncCapsuleInteractivity() {
        boolean interactive = isCapsuleInteractive();
        for (int i = 0; i < capsule.getChildCount(); i++) {
            View child = capsule.getChildAt(i);
            if (child instanceof FrameLayout) {
                // Interception disables the button before its CANCEL arrives. Clear the press
                // now so the ripple cannot restart when the capsule next becomes interactive.
                if (!interactive && child.isPressed()) child.setPressed(false);
                child.setEnabled(interactive);
                child.setClickable(interactive);
                child.setLongClickable(interactive);
            }
        }
    }

    private void syncVisibility() {
        row.setLayoutDirection(effectiveDockedRight() ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
        boolean showCapsule = !restoreOnly
                && (expanded || peeking || collapsing || config.idleStyle == FloatingHubConfig.IdleStyle.TRANSLUCENT_CAPSULE);
        boolean showEdgeBar = !restoreOnly && (config.idleStyle == FloatingHubConfig.IdleStyle.EDGE_BAR || !showCapsule);
        boolean showRestorePill = restoreVisible && !expanded && !peeking && !collapsing;
        boolean showImeExpandPill = imeExpandVisible && !restoreVisible && !restoreOnly && !expanded && !peeking && !collapsing;

        if (showCapsule) {
            if (!expanded && !peeking && !collapsing && !pullingClose) {
                capsule.setTranslationX(0f);
                capsule.setAlpha(0.62f);
            }
            syncCapsuleInteractivity();
            if (capsule.getVisibility() != VISIBLE) capsule.setVisibility(VISIBLE);
        } else if (capsule.getVisibility() != GONE) {
            capsule.setVisibility(GONE);
        }

        int barVis = showEdgeBar ? VISIBLE : GONE;
        if (edgeBar.getVisibility() != barVis) edgeBar.setVisibility(barVis);
        int resVis = showRestorePill ? VISIBLE : GONE;
        if (restorePill.getVisibility() != resVis) restorePill.setVisibility(resVis);
        int imeVis = showImeExpandPill ? VISIBLE : GONE;
        if (imeExpandPill.getVisibility() != imeVis) imeExpandPill.setVisibility(imeVis);
        updatePillWidth(showRestorePill ? restorePill : showImeExpandPill ? imeExpandPill : null);
        edgeBar.invalidate();
    }

    private void updatePillWidth(View pill) {
        if (visiblePill == pill) return;
        visiblePill = pill;
        int width = 0;
        if (pill != null) {
            // Measure only when a different pill appears. A previous row measurement
            // can already have clipped the label to the remaining horizontal space.
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) pill.getLayoutParams();
            pill.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY));
            width = pill.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
        }
        if (width == pillWidthPx) return;
        pillWidthPx = width;
        updateCapsuleLayout(false);
        listener.onPillWidthChanged();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // Mirroring the row requests layout during the edge snap, with unchanged bounds.
        if (!dragging && !snapDeferred && (!snapping || changed)) snapToConfig(false);
    }

    @Override protected void onDetachedFromWindow() {
        if (cornerDragging) {
            cornerDragging = false;
            listener.onCornerDragEnd(downRawX, downRawY, false);
        }
        cancelActiveTouch();
        removeCallbacks(longPressTask);
        removeCallbacks(pendingSingleTap);
        awaitingSecondTap = false;
        scrubbing = false;
        recycleVelocityTracker();
        capsule.animate().cancel();
        cancelSnap();
        super.onDetachedFromWindow();
    }

    private void startVelocityTracking(MotionEvent down) {
        // EdgeBarView may take over the same DOWN in its own local coordinates.
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
        else velocityTracker.clear();
        velocityTracker.addMovement(down);
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    // Normalize the center of the handle, not the top of a row whose height changes mid-pull.
    private float dockInset(int marginDp, int safeInsetPx, int height) {
        if (restoreOnly || config.idleStyle != FloatingHubConfig.IdleStyle.EDGE_BAR) {
            return Math.max(dp(marginDp), safeInsetPx) + height * 0.5f;
        }
        int handleHeight = dp(EDGE_HIT_H_DP);
        return StageChromePolicy.sidebarCenterInset(dp(marginDp), safeInsetPx,
                handleHeight, Math.max(handleHeight, capsuleHeightPx));
    }

    private void cancelSnap() {
        animate().cancel();
        snapping = false;
    }

    private void snapToConfig(boolean animateMove) {
        ViewParent parent = getParent();
        if (!(parent instanceof View)) return;
        View host = (View) parent;
        int hostW = host.getWidth();
        int hostH = host.getHeight();
        int selfW = getWidth() > 0 ? getWidth() : getMeasuredWidth();
        int selfH = getHeight() > 0 ? getHeight() : getMeasuredHeight();
        if (hostW <= 0 || hostH <= 0 || selfW <= 0 || selfH <= 0) return;

        float minX = insetLeftPx;
        float maxX = Math.max(minX, hostW - selfW - insetRightPx);
        float targetX = effectiveDockedRight() ? maxX : minX;

        float minY = dockInset(topSafeMarginDp(), insetTopPx, selfH) - selfH * 0.5f;
        float maxY = Math.max(minY, hostH - dockInset(bottomSafeMarginDp(), insetBottomPx, selfH) - selfH * 0.5f);
        float spanY = Math.max(0f, maxY - minY);
        float normalized = (effectiveVerticalFraction() - FloatingHubConfig.MIN_VERTICAL_FRACTION)
                / (FloatingHubConfig.MAX_VERTICAL_FRACTION - FloatingHubConfig.MIN_VERTICAL_FRACTION);
        float targetY = minY + spanY * Math.max(0f, Math.min(1f, normalized));

        cancelSnap();
        if (animateMove) {
            snapping = true;
            animate().translationX(targetX).translationY(targetY).setDuration(220)
                    .setInterpolator(decel)
                    .withEndAction(() -> {
                        snapping = false;
                        notifyBoundsIfChanged();
                    }).start();
        } else {
            setTranslationX(targetX);
            setTranslationY(targetY);
            notifyBoundsIfChanged();
        }
    }

    // Rebase only the visible pose. The horizontal rail changes the available vertical span.
    void restoreCenterAfterModeSwitch(float centerY) {
        if (!(getParent() instanceof View host) || host.getHeight() <= 0 || getHeight() <= 0
                || dragging || config.placement != FloatingHubConfig.Placement.AUTO) return;
        float top = centerY - getTop() - getHeight() * 0.5f;
        applyConfig(config.withPosition(config.dockedRight, fractionForTop(top, host.getHeight())));
    }

    private float fractionForTop(float finalTy, int hostH) {
        int height = getHeight();
        float minY = dockInset(topSafeMarginDp(), insetTopPx, height) - height * 0.5f;
        float maxY = Math.max(minY, hostH - dockInset(bottomSafeMarginDp(), insetBottomPx, height) - height * 0.5f);
        float spanY = Math.max(1f, maxY - minY);
        float ratio = Math.max(0f, Math.min(1f, (finalTy - minY) / spanY));
        return FloatingHubConfig.MIN_VERTICAL_FRACTION
                + ratio * (FloatingHubConfig.MAX_VERTICAL_FRACTION - FloatingHubConfig.MIN_VERTICAL_FRACTION);
    }

    private void handleEdgeDragEnd(float rawX, float finalTy) {
        ViewParent parent = getParent();
        if (!(parent instanceof View)) return;
        View host = (View) parent;
        int hostW = host.getWidth();
        int hostH = host.getHeight();
        if (hostW <= 0 || hostH <= 0) return;

        host.getLocationOnScreen(parentLoc);
        boolean wasRight = effectiveDockedRight();
        boolean nextRight = StageChromePolicy.sidebarDockRight(rawX - parentLoc[0], hostW, wasRight);
        float nextFrac = fractionForTop(finalTy, hostH);
        if (nextRight != wasRight) {
            // Mirroring moves children inside the row. Keep the visible control at the
            // release point, otherwise the first snap frame goes back against the drag.
            float shift = capsule.getVisibility() == VISIBLE
                    ? capsule.getLeft() + capsule.getRight() - row.getWidth()
                    : (nextRight ? -1f : 1f) * (row.getWidth() - leftBarMarginPx - rightBarMarginPx
                            - EDGE_BAR_WIDTH_DP * density);
            setTranslationX(getTranslationX() + shift);
        }
        config = config.withPosition(nextRight, nextFrac);
        syncVisibility();
        snapToConfig(true);
        listener.onPositionChanged(config.dockedRight, config.verticalFraction);
    }

    private final class EdgeBarView extends View {
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean pressed;

        EdgeBarView(Context context) {
            super(context);
            setFocusable(true);
            haloPaint.setStyle(Paint.Style.FILL);
            barPaint.setStyle(Paint.Style.FILL);
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = density;
            // Keep the handle stationary through a tap or pull. Only a hold signals repositioning.
            float stretch = edgeHeld ? 1.65f : 0f;
            float barW = (EDGE_BAR_WIDTH_DP + 1.8f * stretch) * d;
            float barH = (48f + 9f * stretch) * d;
            float cy = getHeight() * 0.5f;
            float haloPad = (1.35f + 0.35f * stretch) * d;
            float left = effectiveDockedRight()
                    ? Math.max(haloPad, getWidth() - rightBarMarginPx - barW)
                    : leftBarMarginPx;
            haloPaint.setColor(edgeHeld ? 0x990a0e14 : 0x780a0e14);
            barPaint.setColor(edgeHeld ? 0xf8ffffff : 0xeef5f7fa);
            canvas.drawRoundRect(left - haloPad, cy - barH * 0.5f - haloPad,
                    left + barW + haloPad, cy + barH * 0.5f + haloPad,
                    (barW + haloPad * 2f) * 0.5f, (barW + haloPad * 2f) * 0.5f, haloPaint);
            canvas.drawRoundRect(left, cy - barH * 0.5f, left + barW, cy + barH * 0.5f,
                    barW * 0.5f, barW * 0.5f, barPaint);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                activePointerId = event.getPointerId(0);
                multiTouchCancelled = false;
                buttonTouchActive = false;
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                dragging = false;
                dragMoved = false;
                edgeHeld = false;
                scrubbing = false;
                pressed = true;
                startVelocityTracking(event);
                removeCallbacks(longPressTask);
                secondTap = awaitingSecondTap;
                if (secondTap) {
                    removeCallbacks(pendingSingleTap);
                    awaitingSecondTap = false;
                }
                postDelayed(longPressTask, longPressMs);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                if (pressed) {
                    multiTouchCancelled = true;
                    abortEdgeTouch(event);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_POINTER_UP) {
                if (pressed && event.getPointerId(event.getActionIndex()) == activePointerId) {
                    multiTouchCancelled = true;
                    abortEdgeTouch(event);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (!pressed || multiTouchCancelled) return true;
                int idx = event.findPointerIndex(activePointerId);
                if (idx < 0 || event.getPointerCount() > 1) return true;
                float rawX = pointerRawX(event, idx);
                float rawY = pointerRawY(event, idx);
                if (scrubbing) {
                    ViewParent parent = WorkbenchFloatingHub.this.getParent();
                    if (parent instanceof View && quickNavHost != null) {
                        ((View) parent).getLocationOnScreen(parentLoc);
                        quickNavHost.onScrubMove(rawX - parentLoc[0], rawY);
                    }
                    return true;
                }
                if (velocityTracker != null) velocityTracker.addMovement(event);
                float dx = rawX - downRawX;
                float dy = rawY - downRawY;

                if (!dragMoved) {
                    StageChromePolicy.SidebarMove move = StageChromePolicy.classifySidebarMove(
                            expanded, effectiveDockedRight(), edgeHeld, dx, dy, touchSlop);
                    if (move == StageChromePolicy.SidebarMove.PENDING) return true;
                    removeCallbacks(longPressTask);
                    dragMoved = true;
                    if (move == StageChromePolicy.SidebarMove.DRAG) {
                        beginReposition(edgeHeld);
                    } else {
                        beginSlide(move == StageChromePolicy.SidebarMove.PUSH_CLOSE);
                    }
                }

                if (peeking || pullingClose) {
                    updateSlide(event);
                    return true;
                }

                if (dragging) updatePosition(rawX, rawY);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                removeCallbacks(longPressTask);
                int idx = event.findPointerIndex(activePointerId);
                int effectiveAction = (!multiTouchCancelled && action == MotionEvent.ACTION_UP && idx >= 0)
                        ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL;
                float rawX = idx >= 0 ? pointerRawX(event, idx) : downRawX;
                float rawY = idx >= 0 ? pointerRawY(event, idx) : downRawY;
                boolean wasScrubbing = scrubbing;
                boolean wasDragging = dragging;
                if (!peeking && !pullingClose) recycleVelocityTracker();
                boolean wasMoved = dragMoved;
                boolean wasHeld = edgeHeld;
                boolean wasSecondTap = secondTap;
                boolean released = pressed && effectiveAction == MotionEvent.ACTION_UP;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                multiTouchCancelled = false;
                scrubbing = false;
                dragging = false;
                dragMoved = false;
                edgeHeld = false;
                secondTap = false;
                pressed = false;
                if (wasHeld) invalidate();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);

                if (wasScrubbing) {
                    if (quickNavHost != null) quickNavHost.onScrubEnd(effectiveAction == MotionEvent.ACTION_UP);
                } else if (peeking || pullingClose) {
                    finishSlide(effectiveAction, event);
                } else if (wasDragging) {
                    finishReposition(effectiveAction, rawX, rawY);
                } else if (!wasMoved && released) {
                    if (wasHeld) {
                        listener.onOpenEditor(anchorView());
                    } else if (wasSecondTap && quickNavHost != null && quickNavHost.canFoldOverview()) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        quickNavHost.onDoubleTap();
                    } else {
                        performClick();
                    }
                } else if (effectiveAction == MotionEvent.ACTION_CANCEL) {
                    settleInterruptedTransition();
                }
                return true;
            }
            return super.onTouchEvent(event);
        }

        private void abortEdgeTouch(MotionEvent event) {
            removeCallbacks(longPressTask);
            boolean wasScrubbing = scrubbing;
            boolean wasDragging = dragging;
            if (!peeking && !pullingClose) recycleVelocityTracker();
            scrubbing = false;
            dragging = false;
            dragMoved = false;
            edgeHeld = false;
            secondTap = false;
            pressed = false;
            invalidate();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (wasScrubbing) {
                if (quickNavHost != null) quickNavHost.onScrubEnd(false);
            } else if (peeking || pullingClose) {
                finishSlide(MotionEvent.ACTION_CANCEL, event);
            } else if (wasDragging) {
                finishReposition(MotionEvent.ACTION_CANCEL, downRawX, downRawY);
            } else {
                settleInterruptedTransition();
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            if (!expanded && quickNavHost != null && quickNavHost.canFoldOverview()) {
                awaitingSecondTap = true;
                removeCallbacks(pendingSingleTap);
                postDelayed(pendingSingleTap, 220L);
                return true;
            }
            setExpanded(!expanded);
            return true;
        }
    }

    private int dp(float value) {
        return WorkbenchUi.dp(getContext(), value);
    }
}
