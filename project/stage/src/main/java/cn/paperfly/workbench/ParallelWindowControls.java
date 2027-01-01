package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.StagePresentation.WindowMenus;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Ultra-slim top-center grabber bars (tap for menu, drag to move live window) and direct visual slot picker. */
@SuppressLint("ViewConstructor")
final class ParallelWindowControls extends FrameLayout {
    interface Actions {
        void menu(String cardId, View anchor);
        void dragStart(String cardId, float rawX, float rawY);
        void dragMove(float rawX, float rawY);
        void dragEnd(float rawX, float rawY, boolean commit);
    }

    private final Actions actions;
    private final ParallelSession session;
    private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pickScrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pickBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GrabberBar[] grabbers = new GrabberBar[ParallelSession.MAX_VISIBLE];
    private final FrameLayout[] slotTargets = new FrameLayout[ParallelSession.MAX_VISIBLE];
    private final TextView[] slotBadges = new TextView[ParallelSession.MAX_VISIBLE];
    private final LinearLayout pickHeader;
    private final TextView pickPrompt;
    private final Button pickCancel;
    private final int touchSlop;
    private ParallelLayout layout;
    private Rect topCutout;
    private List<String> cardIds = Collections.emptyList(), names = Collections.emptyList();
    private WindowMenus menus = WindowMenus.HIDDEN;
    private boolean picking, dragging;
    private int focused = -1;
    private Consumer<String> onPickSlot;
    private Runnable onCancelPick;

    ParallelWindowControls(Context context, ParallelSession session, Actions actions) {
        super(context);
        this.actions = actions;
        this.session = session;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setWillNotDraw(false);
        float density = getResources().getDisplayMetrics().density;
        focusPaint.setStyle(Paint.Style.STROKE);
        focusPaint.setColor(0x70f2f4f7);
        focusPaint.setStrokeWidth(1.5f * density);
        pickScrim.setStyle(Paint.Style.FILL);
        pickScrim.setColor(0x66080a0e);
        pickBorder.setStyle(Paint.Style.STROKE);
        pickBorder.setColor(0x99f2f4f7);
        pickBorder.setStrokeWidth(1.5f * density);

        for (int index = 0; index < ParallelSession.MAX_VISIBLE; index++) {
            int slot = index;
            GrabberBar bar = new GrabberBar(context, slot);
            grabbers[index] = bar;
            addView(bar, new LayoutParams(dp(56), dp(26)));

            FrameLayout target = new FrameLayout(context);
            target.setVisibility(GONE);
            target.setFocusable(true);
            target.setBackground(WorkbenchUi.touch(context, 0x00000000, 10));
            TextView badge = WorkbenchUi.text(context, "", 13, WorkbenchUi.ON_ACCENT);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badge.setGravity(Gravity.CENTER);
            badge.setSingleLine(true);
            badge.setEllipsize(TextUtils.TruncateAt.END);
            badge.setPadding(dp(16), dp(9), dp(16), dp(9));
            badge.setBackground(WorkbenchUi.shape(context, WorkbenchUi.ACCENT, 20));
            badge.setElevation(dp(6));
            target.addView(badge, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            target.setOnClickListener(v -> {
                if (!picking || slot >= cardIds.size()) return;
                String chosen = cardIds.get(slot);
                if (session.pinned(chosen)) return;
                Consumer<String> callback = onPickSlot;
                cancelSlotPick(false);
                if (callback != null) callback.accept(chosen);
            });
            slotTargets[index] = target;
            slotBadges[index] = badge;
            addView(target, new LayoutParams(1, 1));
        }

        pickHeader = new LinearLayout(context);
        pickHeader.setOrientation(LinearLayout.HORIZONTAL);
        pickHeader.setGravity(Gravity.CENTER_VERTICAL);
        pickHeader.setPadding(dp(16), dp(8), dp(10), dp(8));
        pickHeader.setBackground(WorkbenchUi.glass(context, 22));
        pickHeader.setElevation(dp(12));
        pickHeader.setVisibility(GONE);
        pickPrompt = WorkbenchUi.text(context, "", 13, WorkbenchUi.INK);
        pickPrompt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pickPrompt.setSingleLine(true);
        pickPrompt.setEllipsize(TextUtils.TruncateAt.END);
        pickHeader.addView(pickPrompt, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        pickCancel = WorkbenchUi.button(context, "取消", false);
        pickCancel.setTextSize(12);
        pickCancel.setMinHeight(dp(34));
        pickCancel.setMinimumHeight(dp(34));
        pickCancel.setPadding(dp(12), dp(4), dp(12), dp(4));
        pickCancel.setBackground(WorkbenchUi.touchBorder(context, WorkbenchUi.TILE, WorkbenchUi.LINE, 17));
        pickCancel.setOnClickListener(v -> cancelSlotPick(true));
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(34));
        cancelLp.setMarginStart(dp(12));
        pickHeader.addView(pickCancel, cancelLp);
        LayoutParams headerLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        headerLp.bottomMargin = dp(24);
        addView(pickHeader, headerLp);
        setVisibility(GONE);
    }

    // Resolve screen coordinates once per insets change, outside the drag/update path.
    void setTopCutout(DisplayCutout cutout, int sceneLeft, int sceneTop) {
        Rect next = cutout == null ? null : cutout.getBoundingRectTop();
        if (next != null) {
            if (next.isEmpty() || next.bottom <= sceneTop) next = null;
            else next.offset(-sceneLeft, -sceneTop);
        }
        if (java.util.Objects.equals(topCutout, next)) return;
        topCutout = next;
        if (layout != null) layoutControls();
    }

    boolean isPickingSlot() {
        return picking;
    }

    void startSlotPick(String incomingAppName, Consumer<String> onPick, Runnable onCancel) {
        picking = true;
        onPickSlot = onPick;
        onCancelPick = onCancel;
        pickPrompt.setText(incomingAppName == null || incomingAppName.isEmpty()
                ? "轻点要替换的窗口" : "轻点要替换的窗口，放入「" + incomingAppName + "」");
        setClickable(true);
        setOnClickListener(v -> cancelSlotPick(true));
        layoutControls();
    }

    boolean cancelSlotPick(boolean notify) {
        if (!picking) return false;
        picking = false;
        Runnable cancel = onCancelPick;
        onPickSlot = null;
        onCancelPick = null;
        // Clearing the listener can implicitly enable clicks. Let the apps receive touches outside a bar.
        setOnClickListener(null);
        setClickable(false);
        layoutControls();
        if (notify && cancel != null) cancel.run();
        return true;
    }

    void update(ParallelLayout layout, List<String> cardIds, List<String> names, WindowMenus menus, int focused) {
        if (layout == null && this.layout == null && getVisibility() == GONE && !picking && !dragging) return;
        this.layout = layout;
        this.cardIds = cardIds;
        this.names = names;
        if (this.menus != menus || this.focused != focused) {
            this.menus = menus;
            if (this.focused >= 0 && this.focused < grabbers.length) grabbers[this.focused].invalidate();
            this.focused = focused;
            if (focused >= 0 && focused < grabbers.length) grabbers[focused].invalidate();
            invalidate();
        }
        if (picking && (layout == null || cardIds.isEmpty())) cancelSlotPick(false);
        layoutControls();
    }

    private void layoutControls() {
        boolean show = menus != WindowMenus.HIDDEN;
        boolean visibleRoot = layout != null && (show || picking || dragging);
        int rootVisibility = visibleRoot ? VISIBLE : GONE;
        boolean rootChanged = getVisibility() != rootVisibility;
        if (rootChanged) setVisibility(rootVisibility);
        int pickHeaderVis = picking && layout != null ? VISIBLE : GONE;
        if (pickHeader.getVisibility() != pickHeaderVis) { pickHeader.setVisibility(pickHeaderVis); rootChanged = true; }
        int barW = dp(56), topMargin = dp(1);
        for (int index = 0; index < ParallelSession.MAX_VISIBLE; index++) {
            boolean hasTile = layout != null && index < layout.tileCount() && index < cardIds.size();
            boolean showBar = show && !picking && !dragging && hasTile;
            boolean showPick = picking && hasTile;
            GrabberBar bar = grabbers[index];
            int barVis = showBar || bar.activeDrag ? VISIBLE : GONE;
            if (bar.getVisibility() != barVis) { bar.setVisibility(barVis); rootChanged = true; }
            float barAlpha = bar.activeDrag ? 0f : 1f;
            if (bar.getAlpha() != barAlpha) { bar.setAlpha(barAlpha); rootChanged = true; }
            FrameLayout target = slotTargets[index];
            int targetVis = showPick ? VISIBLE : GONE;
            if (target.getVisibility() != targetVis) { target.setVisibility(targetVis); rootChanged = true; }
            if (!hasTile) continue;
            StageLayout.Bounds tile = layout.tile(index);
            String name = index < names.size() ? names.get(index) : "该格位";
            boolean pinned = (showBar || showPick) && session.pinned(cardIds.get(index));
            if (showBar) {
                bar.describe(name, pinned, session.enlarged());
                float bx = tile.left + (tile.width() - barW) / 2f;
                float by = topMargin + (topCutout == null ? tile.top :
                        ParallelControlsPresentation.menuTop(tile.top, bx, barW,
                                topCutout.left, topCutout.right, topCutout.bottom));
                if (Math.abs(bar.getTranslationX() - bx) > 0.25f) { bar.setTranslationX(bx); rootChanged = true; }
                if (Math.abs(bar.getTranslationY() - by) > 0.25f) { bar.setTranslationY(by); rootChanged = true; }
            }
            if (showPick) {
                LayoutParams lp = (LayoutParams) target.getLayoutParams();
                int w = Math.max(1, Math.round(tile.width())), h = Math.max(1, Math.round(tile.height()));
                if (lp.width != w || lp.height != h) {
                    lp.width = w;
                    lp.height = h;
                    target.setLayoutParams(lp);
                    rootChanged = true;
                }
                if (Math.abs(target.getTranslationX() - tile.left) > 0.25f) { target.setTranslationX(tile.left); rootChanged = true; }
                if (Math.abs(target.getTranslationY() - tile.top) > 0.25f) { target.setTranslationY(tile.top); rootChanged = true; }
                target.setEnabled(!pinned);
                slotBadges[index].setAlpha(pinned ? .62f : 1f);
                String replaceLabel = (pinned ? "已固定 " : "替换 ") + name;
                if (!replaceLabel.contentEquals(slotBadges[index].getText())) {
                    slotBadges[index].setText(replaceLabel);
                    target.setContentDescription(replaceLabel);
                    rootChanged = true;
                }
            }
        }
        if (rootChanged) invalidate();
    }

    boolean hitsAction(StageControlHit hit, float x, float y) {
        return picking || dragging || hit.any(grabbers, x, y);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (layout == null || dragging) return;
        float density = getResources().getDisplayMetrics().density;
        float inset = 1.5f * density, radius = 10 * density;
        if (picking) {
            canvas.drawRect(0, 0, getWidth(), getHeight(), pickScrim);
            for (int index = 0; index < layout.tileCount() && index < cardIds.size(); index++) {
                StageLayout.Bounds tile = layout.tile(index);
                canvas.drawRoundRect(tile.left + inset, tile.top + inset, tile.right - inset,
                        tile.bottom - inset, radius, radius, pickBorder);
            }
            return;
        }
        if (menus != WindowMenus.WITH_DOCK || focused < 0 || focused >= layout.tileCount()) return;
        StageLayout.Bounds tile = layout.tile(focused);
        canvas.drawRoundRect(tile.left + inset, tile.top + inset, tile.right - inset,
                tile.bottom - inset, radius, radius, focusPaint);
    }

    private final class GrabberBar extends View {
        private final int slot;
        private final WindowHandleRenderer handleRenderer = new WindowHandleRenderer();
        private final int pinnedHalfWidth = dp(22);
        private final int pinnedHeight = dp(20);
        private float downX, downY;
        private boolean pressed, activeDrag, pinned, enlarged;
        private String describedName;

        void describe(String name, boolean fixed, boolean zoomed) {
            if (pinned == fixed && enlarged == zoomed && name.equals(describedName)) return;
            if (pinned != fixed) invalidate();
            pinned = fixed;
            enlarged = zoomed;
            describedName = name;
            setContentDescription((enlarged ? "操作已放大的 " : pinned ? "操作已固定的 " : "操作或拖动 ") + name);
            setTooltipText(enlarged ? "轻点操作" : pinned ? "已固定 · 轻点操作" : "轻点操作 · 拖动交换位置");
        }

        GrabberBar(Context context, int slot) {
            super(context);
            this.slot = slot;
            setClickable(true);
            setFocusable(true);
            setVisibility(GONE);
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            handleRenderer.draw(canvas, getWidth() / 2f, 9f * d, d, slot == focused, pressed, pinned);
        }

        @Override public boolean performClick() {
            super.performClick();
            if (slot < cardIds.size()) actions.menu(cardIds.get(slot), this);
            return true;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (picking || slot >= cardIds.size()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                // Outside the compact target, pass the whole gesture to the app underneath.
                if (menus == WindowMenus.PINNED && (event.getY() >= pinnedHeight
                        || Math.abs(event.getX() - getWidth() / 2f) >= pinnedHalfWidth)) return false;
                downX = event.getRawX();
                downY = event.getRawY();
                pressed = true;
                activeDrag = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float rx = event.getRawX(), ry = event.getRawY();
                if (!activeDrag && Math.hypot(rx - downX, ry - downY) > touchSlop) {
                    if (pinned || session.enlarged()) { pressed = false; invalidate(); return true; }
                    activeDrag = true;
                    dragging = true;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    actions.dragStart(cardIds.get(slot), downX, downY);
                    layoutControls();
                }
                if (activeDrag) actions.dragMove(rx, ry);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean wasDrag = activeDrag;
                boolean tap = pressed && action == MotionEvent.ACTION_UP;
                pressed = false;
                activeDrag = false;
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (wasDrag) {
                    actions.dragEnd(event.getRawX(), event.getRawY(), action == MotionEvent.ACTION_UP);
                    layoutControls();
                } else if (tap) {
                    performClick();
                }
                invalidate();
                return true;
            }
            return super.onTouchEvent(event);
        }
    }

    private int dp(float value) {
        return WorkbenchUi.dp(getContext(), value);
    }
}
