package cn.paperfly.workbench;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import cn.paperfly.workbench.model.FloatingHubConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Unified customizable control capsule docked in the open space at the top or bottom of the
 * left/right Stage rail (both normal and workspace-fullscreen). Renders the exact same 1..4
 * actions configured in {@link FloatingHubConfig} — horizontal on wide rails, vertical on narrow
 * portrait rails — and supports press-and-hold dragging to snap to corners or free edges.
 */
@SuppressLint("ViewConstructor")
final class StageControls extends FrameLayout {
    interface DragListener {
        void onDragStart(float rawX, float rawY);
        void onDragMove(float rawX, float rawY);
        void onDragEnd(float rawX, float rawY, boolean commit);
    }

    private static final int STRIP_HEIGHT_DP = 48;
    private static final int VERTICAL_WIDTH_DP = 44;
    private static final int PILL_RADIUS_DP = 18;
    private static final int BUTTON_RADIUS_DP = 15;
    private static final int STRIP_INSET_X_DP = 2;
    private static final int STRIP_INSET_Y_DP = 6;
    private static final int STRIP_PAD_DP = 5;
    private static final int COMPACT_STRIP_PAD_DP = 3;
    private static final int ACTION_SIZE_DP = 38;
    private static final int NORMAL_MIN_ACTION_DP = 34;
    private static final int MIN_HORIZONTAL_ACTION_DP = 28;
    private static final int ICON_DP = 19;
    private static final int COMPACT_ICON_DP = 17;
    private static final int COMPACT_ICON_THRESHOLD_DP = 32;

    private final LinearLayout strip;
    private final BiConsumer<FloatingHubConfig.Action, View> onAction;
    private final Consumer<View> onOpenEditor;
    private final int chromeDescendantFocusability = getDescendantFocusability();
    private final int touchSlop;
    private final DecelerateInterpolator snapDecel = new DecelerateInterpolator(1.7f);
    private DragListener dragListener;
    private FloatingHubConfig config = FloatingHubConfig.DEFAULT;
    private List<FloatingHubConfig.Action> builtActions;
    private StageChromePolicy.StageBarLayout builtLayout;
    private boolean chromeInteractive = true;
    private boolean verticalLayout;
    private int lastAvailableWidthPx;
    private String currentAppName = "";
    private boolean railActiveOn;
    private boolean railActiveEditable = true;
    private String railActiveDescription = FloatingHubConfig.Action.RAIL_ACTIVE.label;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private boolean multiTouchCancelled;
    private boolean cancellingTouch;
    private boolean buttonTouchActive;
    private boolean buttonHeld;
    private boolean dragging;
    private float downRawX, downRawY, startTx, startTy;
    private float savedTranslationZ = Float.NaN;

    StageControls(Context c, BiConsumer<FloatingHubConfig.Action, View> onAction,
                  Consumer<View> onOpenEditor) {
        super(c);
        this.onAction = onAction;
        this.onOpenEditor = onOpenEditor;
        this.touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        strip = new LinearLayout(c);
        strip.setGravity(Gravity.CENTER);
        strip.setElevation(dp(4));
        addView(strip, new LayoutParams(-2, -2, Gravity.CENTER));
        rebuild(resolveLayout(0));
    }

    void setDragListener(DragListener listener) {
        this.dragListener = listener;
    }

    boolean isDragging() {
        return dragging;
    }

    boolean isHoldingOrDragging() {
        return dragging || buttonHeld;
    }

    void snapTo(float targetX, float targetY, boolean animateMove) {
        animate().cancel();
        if (animateMove) {
            animate().translationX(targetX).translationY(targetY).setDuration(190)
                    .setInterpolator(snapDecel).start();
        } else {
            setTranslationX(targetX);
            setTranslationY(targetY);
        }
    }

    void cancelDrag() {
        cancelActiveTouch();
    }

    void cancelActiveTouch() {
        if (cancellingTouch) return;
        if (!dragging && !buttonHeld && !buttonTouchActive) return;
        boolean needsSyntheticCancel = buttonTouchActive || buttonHeld;
        boolean wasDragging = dragging;
        multiTouchCancelled = true;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        buttonTouchActive = false;
        buttonHeld = false;
        dragging = false;
        restoreDragVisuals();
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        if (needsSyntheticCancel) {
            cancellingTouch = true;
            try {
                long now = android.os.SystemClock.uptimeMillis();
                MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            } finally {
                cancellingTouch = false;
            }
        }
        if (wasDragging && dragListener != null) {
            dragListener.onDragEnd(downRawX, downRawY, false);
        }
    }

    /** Dual pill in phone portrait side rail: fixed menu button + customizable shortcut (auto-orients when wide enough). */
    @SuppressLint("ViewConstructor")
    static final class PhoneActionPair extends LinearLayout {
        private final ImageButton open;
        private final ImageButton secondary;
        private WorkbenchIcon.Kind boundIcon;
        private String boundLabel;
        private boolean boundActive;
        private boolean boundEnabled = true;
        private boolean horizontal;

        PhoneActionPair(Context context, Runnable menu, Runnable secondaryAction, Runnable secondaryLongPress) {
            super(context);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            addActionDivider(this);
            setClipToOutline(true);
            setBackground(WorkbenchUi.glass(context, StageLayout.ACTION_BUTTON_DP / 2f));
            setElevation(WorkbenchUi.dp(context, 4));
            open = action(context, WorkbenchIcon.Kind.MENU, R.string.stage_menu_description, menu);
            secondary = action(context, WorkbenchIcon.Kind.PHYSICAL_SCREEN, R.string.stage_physical, secondaryAction);
            if (secondaryLongPress != null) {
                secondary.setOnLongClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    secondaryLongPress.run();
                    return true;
                });
            }
            addView(open, new LayoutParams(-1, 0, 1));
            addView(secondary, new LayoutParams(-1, 0, 1));
        }

        void setHorizontal(boolean value) {
            if (horizontal == value) return;
            horizontal = value;
            setOrientation(value ? HORIZONTAL : VERTICAL);
            addActionDivider(this);
            updateChildOrientation(open, value);
            updateChildOrientation(secondary, value);
        }

        private static void updateChildOrientation(View child, boolean horizontal) {
            LayoutParams lp = (LayoutParams) child.getLayoutParams();
            int width = horizontal ? 0 : LayoutParams.MATCH_PARENT;
            int height = horizontal ? LayoutParams.MATCH_PARENT : 0;
            if (lp.width != width || lp.height != height || lp.weight != 1f) {
                lp.width = width;
                lp.height = height;
                lp.weight = 1f;
                child.setLayoutParams(lp);
            }
        }

        void bindSecondary(WorkbenchIcon.Kind icon, String label, boolean active, boolean enabled) {
            if (icon == boundIcon && active == boundActive && enabled == boundEnabled
                    && java.util.Objects.equals(label, boundLabel)) {
                return;
            }
            boundIcon = icon;
            boundLabel = label;
            boundActive = active;
            boundEnabled = enabled;
            Context c = getContext();
            int tint = active && enabled ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK;
            secondary.setImageDrawable(new WorkbenchIcon(icon, tint));
            Drawable bg = active && enabled
                    ? new InsetDrawable(WorkbenchUi.touch(c, WorkbenchUi.ACCENT, 15),
                            WorkbenchUi.dp(c, 5), WorkbenchUi.dp(c, 5), WorkbenchUi.dp(c, 5), WorkbenchUi.dp(c, 5))
                    : WorkbenchUi.touch(c, 0, 20);
            secondary.setBackground(bg);
            secondary.setAlpha(enabled ? 1f : .4f);
            secondary.setContentDescription(label);
            secondary.setTooltipText(label);
        }
    }

    /** Keep both actions inside the rail, including the narrow icon-only layout. */
    static PhoneActionPair phoneActions(Context context, Runnable menu, Runnable secondary) {
        return phoneActions(context, menu, secondary, null);
    }

    static PhoneActionPair phoneActions(Context context, Runnable menu, Runnable secondary, Runnable secondaryLongPress) {
        return new PhoneActionPair(context, menu, secondary, secondaryLongPress);
    }

    static void addActionDivider(LinearLayout pair) {
        Context context = pair.getContext();
        int length = WorkbenchUi.dp(context, 20);
        int thickness = Math.max(1, WorkbenchUi.dp(context, .75f));
        GradientDrawable divider = WorkbenchUi.shape(context, WorkbenchUi.RIM, 1);
        if (pair.getOrientation() == LinearLayout.VERTICAL) divider.setSize(length, thickness);
        else divider.setSize(thickness, length);
        pair.setForegroundGravity(Gravity.CENTER);
        pair.setForeground(divider);
    }

    static ImageButton action(Context context, WorkbenchIcon.Kind icon, int label, Runnable command) {
        ImageButton button = WorkbenchUi.iconButton(context, icon, context.getString(label));
        button.setBackground(WorkbenchUi.touch(context, 0, 20));
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int padding = WorkbenchUi.dp(context, 10);
        button.setPadding(0, padding, 0, padding);
        button.setOnClickListener(view -> command.run());
        return button;
    }

    View menuAnchor() { return strip; }

    void applyConfig(FloatingHubConfig next) {
        FloatingHubConfig resolved = next == null ? FloatingHubConfig.DEFAULT : next;
        if (resolved.actions.equals(config.actions)) {
            config = resolved;
            return;
        }
        config = resolved;
        if (lastAvailableWidthPx > 0) fit(lastAvailableWidthPx);
        else rebuild(resolveLayout(0));
    }

    // Animate the strip independently of layout and corner snapping on its parent.
    private ObjectAnimator railSlide;

    void present(boolean embedded, float edgeOffsetPx) {
        setChromeInteractive(embedded);
        boolean reversing = railSlide != null;
        if (reversing) railSlide.cancel();
        if (edgeOffsetPx == 0f || !isAttachedToWindow()) {
            strip.setTranslationX(0f);
            strip.setAlpha(1f);
            setVisibility(embedded ? VISIBLE : GONE);
            return;
        }
        setVisibility(VISIBLE);
        if (!reversing && embedded) {
            strip.setTranslationX(edgeOffsetPx);
            strip.setAlpha(0f);
        }
        railSlide = ObjectAnimator.ofPropertyValuesHolder(strip,
                PropertyValuesHolder.ofFloat(TRANSLATION_X, embedded ? 0f : edgeOffsetPx),
                PropertyValuesHolder.ofFloat(ALPHA, embedded ? 1f : 0f));
        railSlide.setDuration(190);
        railSlide.setInterpolator(snapDecel);
        railSlide.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationCancel(Animator animation) {
                railSlide = null;
            }
            @Override public void onAnimationEnd(Animator animation) {
                if (railSlide != animation) return;
                railSlide = null;
                if (!embedded) setVisibility(GONE);
            }
        });
        railSlide.start();
    }

    void setChromeInteractive(boolean value) {
        if (chromeInteractive == value) return;
        chromeInteractive = value;
        if (!value) {
            cancelDrag();
            clearFocus();
        }
        setDescendantFocusability(value ? chromeDescendantFocusability : FOCUS_BLOCK_DESCENDANTS);
        setImportantForAccessibility(value ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    @Override public void setVisibility(int visibility) {
        if (visibility != VISIBLE) cancelDrag();
        super.setVisibility(visibility);
    }

    @Override protected void onDetachedFromWindow() {
        cancelDrag();
        if (railSlide != null) railSlide.end();
        super.onDetachedFromWindow();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return chromeInteractive && super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return chromeInteractive && super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (cancellingTouch || !chromeInteractive) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            activePointerId = event.getPointerId(0);
            multiTouchCancelled = false;
            buttonTouchActive = true;
            buttonHeld = false;
            dragging = false;
            downRawX = event.getRawX();
            downRawY = event.getRawY();
            return false;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelActiveTouch();
            return false;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            int liftedId = event.getPointerId(event.getActionIndex());
            if (liftedId == activePointerId) {
                cancelActiveTouch();
            }
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (multiTouchCancelled || activePointerId == MotionEvent.INVALID_POINTER_ID) return false;
            int idx = event.findPointerIndex(activePointerId);
            if (idx < 0 || event.getPointerCount() > 1) return false;
            if (buttonHeld && dragListener != null && !dragging) {
                float rawX = pointerRawX(event, idx);
                float rawY = pointerRawY(event, idx);
                float dx = rawX - downRawX;
                float dy = rawY - downRawY;
                if (Math.hypot(dx, dy) >= touchSlop) {
                    animate().cancel();
                    dragging = true;
                    buttonTouchActive = false;
                    buttonHeld = false;
                    startTx = getTranslationX();
                    startTy = getTranslationY();
                    savedTranslationZ = getTranslationZ();
                    setTranslationZ(dp(70));
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    dragListener.onDragStart(rawX, rawY);
                    updateDragTranslation(rawX, rawY);
                    dragListener.onDragMove(rawX, rawY);
                    return true;
                }
            }
            return false;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean openEditor = !multiTouchCancelled && buttonHeld && !dragging && action == MotionEvent.ACTION_UP;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            multiTouchCancelled = false;
            buttonTouchActive = false;
            buttonHeld = false;
            restoreDragVisuals();
            if (openEditor && onOpenEditor != null) {
                onOpenEditor.accept(strip);
            }
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!dragging) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            multiTouchCancelled = true;
            cancelDrag();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            int liftedId = event.getPointerId(event.getActionIndex());
            if (liftedId == activePointerId) {
                multiTouchCancelled = true;
                cancelDrag();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            int idx = event.findPointerIndex(activePointerId);
            if (multiTouchCancelled || idx < 0) return true;
            float rawX = pointerRawX(event, idx);
            float rawY = pointerRawY(event, idx);
            updateDragTranslation(rawX, rawY);
            if (dragListener != null) dragListener.onDragMove(rawX, rawY);
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            int idx = event.findPointerIndex(activePointerId);
            boolean commit = !multiTouchCancelled && action == MotionEvent.ACTION_UP && idx >= 0;
            float rawX = idx >= 0 ? pointerRawX(event, idx) : downRawX;
            float rawY = idx >= 0 ? pointerRawY(event, idx) : downRawY;
            if (commit) updateDragTranslation(rawX, rawY);
            dragging = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            multiTouchCancelled = false;
            buttonTouchActive = false;
            buttonHeld = false;
            restoreDragVisuals();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (dragListener != null) dragListener.onDragEnd(rawX, rawY, commit);
            return true;
        }
        return true;
    }

    private static float pointerRawX(MotionEvent event, int index) {
        return event.getRawX() + (event.getX(index) - event.getX(0));
    }

    private static float pointerRawY(MotionEvent event, int index) {
        return event.getRawY() + (event.getY(index) - event.getY(0));
    }

    private void updateDragTranslation(float rawX, float rawY) {
        ViewParent parent = getParent();
        if (!(parent instanceof View)) return;
        View host = (View) parent;
        float maxX = Math.max(0f, host.getWidth() - getWidth());
        float maxY = Math.max(0f, host.getHeight() - getHeight());
        setTranslationX(Math.max(0f, Math.min(maxX, startTx + rawX - downRawX)));
        setTranslationY(Math.max(0f, Math.min(maxY, startTy + rawY - downRawY)));
    }

    private void restoreDragVisuals() {
        strip.animate().cancel();
        strip.setScaleX(1f);
        strip.setScaleY(1f);
        if (!Float.isNaN(savedTranslationZ)) {
            setTranslationZ(savedTranslationZ);
            savedTranslationZ = Float.NaN;
        }
    }

    void appName(String name) {
        currentAppName = name == null ? "" : name;
        for (int i = 0; i < strip.getChildCount(); i++) {
            View child = strip.getChildAt(i);
            if (child.getTag() == FloatingHubConfig.Action.MENU) {
                if (currentAppName.isEmpty()) {
                    child.setContentDescription(getContext().getString(R.string.stage_menu_description));
                    child.setTooltipText(getContext().getString(R.string.stage_menu_description));
                } else {
                    child.setContentDescription(getContext().getString(R.string.stage_menu_current_app, currentAppName));
                    child.setTooltipText(getContext().getString(R.string.stage_menu_tooltip, currentAppName));
                }
            }
        }
    }

    int desiredHeightPx(int availableWidthPx) {
        boolean vertical = StageChromePolicy.shouldStackStageBarVertically(
                availableWidthPx, config.actions.size(), dp(MIN_HORIZONTAL_ACTION_DP), dp(COMPACT_STRIP_PAD_DP));
        if (!vertical) return dp(STRIP_HEIGHT_DP);
        int count = config.actions.size();
        return count * dp(ACTION_SIZE_DP) + dp(STRIP_PAD_DP * 2 + 8);
    }

    void fit(int widthPx) {
        lastAvailableWidthPx = widthPx;
        rebuild(resolveLayout(widthPx));
    }

    private StageChromePolicy.StageBarLayout resolveLayout(int availableWidthPx) {
        return StageChromePolicy.resolveStageBarLayout(
                availableWidthPx, config.actions.size(),
                dp(ACTION_SIZE_DP), dp(MIN_HORIZONTAL_ACTION_DP), dp(NORMAL_MIN_ACTION_DP),
                dp(STRIP_PAD_DP), dp(COMPACT_STRIP_PAD_DP),
                dp(ICON_DP), dp(COMPACT_ICON_DP), dp(COMPACT_ICON_THRESHOLD_DP));
    }

    private void rebuild(StageChromePolicy.StageBarLayout layout) {
        if (builtActions != null && builtActions.equals(config.actions) && layout.sameMetrics(builtLayout)) {
            return;
        }
        builtActions = new ArrayList<>(config.actions);
        builtLayout = layout;
        boolean vertical = layout.vertical;
        verticalLayout = vertical;
        Context c = getContext();
        strip.removeAllViews();
        strip.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (vertical) {
            strip.setBackground(insetChrome(WorkbenchUi.glassBorderless(c, PILL_RADIUS_DP), 0, 2));
            strip.setPadding(dp(3), dp(STRIP_PAD_DP), dp(3), dp(STRIP_PAD_DP));
            strip.setLayoutParams(new LayoutParams(dp(VERTICAL_WIDTH_DP), -2, Gravity.CENTER));
        } else {
            strip.setBackground(insetChrome(WorkbenchUi.glassBorderless(c, PILL_RADIUS_DP),
                    layout.stripInsetXDp, STRIP_INSET_Y_DP));
            strip.setPadding(layout.stripPadXPx, 0, layout.stripPadXPx, 0);
            strip.setLayoutParams(new LayoutParams(-2, dp(STRIP_HEIGHT_DP), Gravity.CENTER));
        }

        List<FloatingHubConfig.Action> actions = vertical ? config.verticalOrderedActions() : config.actions;
        boolean single = actions.size() == 1;
        int btnW = layout.buttonWidthPx;
        int btnH = vertical ? dp(ACTION_SIZE_DP) : dp(STRIP_HEIGHT_DP);
        for (int i = 0; i < actions.size(); i++) {
            FloatingHubConfig.Action action = actions.get(i);
            boolean isMenu = action == FloatingHubConfig.Action.MENU;
            FrameLayout btn = new FrameLayout(c);
            btn.setTag(action);
            int fill = (isMenu && !single) ? 0x1cffffff : 0;
            btn.setBackground(vertical
                    ? WorkbenchUi.touch(c, fill, BUTTON_RADIUS_DP)
                    : insetChrome(WorkbenchUi.touch(c, fill, BUTTON_RADIUS_DP), layout.buttonInsetXDp, 9));
            btn.setFocusable(true);
            String desc = action.label;
            if (isMenu && !currentAppName.isEmpty()) {
                desc = c.getString(R.string.stage_menu_current_app, currentAppName);
            }
            btn.setContentDescription(desc);
            btn.setTooltipText(action.label);
            ImageView icon = WorkbenchUi.icon(c, WorkbenchFloatingHub.iconFor(action), WorkbenchUi.INK);
            btn.addView(icon, new LayoutParams(layout.iconSizePx, layout.iconSizePx, Gravity.CENTER));
            btn.setOnClickListener(v -> {
                if (onAction != null) onAction.accept(action, strip);
            });
            if (onOpenEditor != null || dragListener != null) {
                btn.setOnLongClickListener(v -> {
                    if (multiTouchCancelled) return true;
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    if (buttonTouchActive && dragListener != null) {
                        buttonHeld = true;
                        strip.animate().scaleX(1.06f).scaleY(1.06f).setDuration(110).start();
                    } else if (onOpenEditor != null) {
                        onOpenEditor.accept(strip);
                    }
                    return true;
                });
            }
            strip.addView(btn, new LinearLayout.LayoutParams(btnW, btnH));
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
        for (int i = 0; i < strip.getChildCount(); i++) {
            View child = strip.getChildAt(i);
            if (child.getTag() != FloatingHubConfig.Action.RAIL_ACTIVE || !(child instanceof FrameLayout)) continue;
            FrameLayout btn = (FrameLayout) child;
            int btnInsetX = builtLayout != null ? builtLayout.buttonInsetXDp : STRIP_INSET_X_DP;
            btn.setBackground(verticalLayout
                    ? WorkbenchUi.touch(c, fill, BUTTON_RADIUS_DP)
                    : insetChrome(WorkbenchUi.touch(c, fill, BUTTON_RADIUS_DP), btnInsetX, 9));
            btn.setAlpha(railActiveEditable ? 1f : 0.45f);
            btn.setContentDescription(railActiveDescription);
            btn.setTooltipText(railActiveDescription);
            if (btn.getChildCount() > 0 && btn.getChildAt(0) instanceof ImageView) {
                ((ImageView) btn.getChildAt(0)).setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.LIVE, tint));
            }
        }
    }

    private Drawable insetChrome(Drawable drawable, int insetX, int insetY) {
        return new InsetDrawable(drawable, dp(insetX), dp(insetY), dp(insetX), dp(insetY));
    }

    private int dp(float value) { return WorkbenchUi.dp(getContext(), value); }
}
