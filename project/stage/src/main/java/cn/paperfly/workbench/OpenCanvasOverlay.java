package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Interactive overlay for Open Canvas (全景屏):
 * - Clean live peeking edges (subtle 1dp rim only — no dark scrim covering live app content);
 * - Interactive "+" placeholder cards for unoccupied slots in the 3-slot panoramic skeleton
 *   (hero card when empty, peeking glass strips along edges, and full cards in Panoramic Overview);
 * - Up to 2 simultaneous slim DividerHandles (vertical & horizontal) between live windows;
 * - Top-center bare three-dot GrabberPill on each occupied visible window;
 * - Panoramic Overview header + per-window tap targets & close buttons;
 * - Visual slot replacement picker when adding a 4th app onto a full 3-app canvas.
 *
 * IMPORTANT: In normal (non-overview, non-picking) mode, root MUST stay non-clickable
 * (setOnClickListener(null) BEFORE setClickable(false)) so touches pass through freely to AppWindows.
 */
@SuppressLint("ViewConstructor")
final class OpenCanvasOverlay extends FrameLayout {
    private static final int MAX_DIVIDERS = 2;

    interface Actions {
        void openWindowMenu(String cardId, View anchor);
        void onEmptySlotTap(int slot);
        void selectOverviewSlot(int slot);
        void closeSlot(String cardId);
        void exitOverview();
        void openLayoutPicker(View anchor);
        void onDividerTap(int dividerIndex, View anchor);
        void onDividerDragStart(int dividerIndex);
        void onDividerDragMove(int dividerIndex, float localCoord);
        void onDividerDragEnd(int dividerIndex, float localCoord, boolean commit);
        void onGrabberDragStart(int slot);
        void onGrabberDragMove(int slot, float rawX, float rawY);
        void onGrabberDragEnd(int slot, float rawX, float rawY, boolean commit);
    }

    private final Actions actions;
    private final int touchSlop;
    private final Paint peekBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint overviewFocusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint overviewIdlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pickScrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pickBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final EmptySlotView[] emptySlots = new EmptySlotView[OpenCanvasSession.MAX_VISIBLE];
    private final GrabberPill[] grabbers = new GrabberPill[OpenCanvasSession.MAX_VISIBLE];
    private final FrameLayout[] overviewTargets = new FrameLayout[OpenCanvasSession.MAX_VISIBLE];
    private final TextView[] overviewLabels = new TextView[OpenCanvasSession.MAX_VISIBLE];
    private final ImageView[] overviewCloseButtons = new ImageView[OpenCanvasSession.MAX_VISIBLE];
    private final FrameLayout[] pickTargets = new FrameLayout[OpenCanvasSession.MAX_VISIBLE];
    private final TextView[] pickBadges = new TextView[OpenCanvasSession.MAX_VISIBLE];
    private final DividerHandle[] dividerHandles = new DividerHandle[MAX_DIVIDERS];
    private final OpenCanvasLayout.StackGrips stackGrips = new OpenCanvasLayout.StackGrips();
    private final TextView actionHint;

    private final LinearLayout overviewHeader;
    private final TextView overviewSubtitle;
    private final Button overviewLayoutButton;

    private final LinearLayout pickHeader;
    private final TextView pickPrompt;

    private final float[] liveLeft = new float[OpenCanvasSession.MAX_VISIBLE];
    private final float[] liveTop = new float[OpenCanvasSession.MAX_VISIBLE];
    private final float[] liveRight = new float[OpenCanvasSession.MAX_VISIBLE];
    private final float[] liveBottom = new float[OpenCanvasSession.MAX_VISIBLE];
    private final OpenCanvasLayout.PeekEdge[] livePeek = new OpenCanvasLayout.PeekEdge[OpenCanvasSession.MAX_VISIBLE];
    private final String[] slotCardIds = new String[OpenCanvasSession.MAX_VISIBLE];
    private final String[] slotNames = new String[OpenCanvasSession.MAX_VISIBLE];
    private int liveCount = 0;

    private OpenCanvasLayout latestLayout;
    private boolean active;
    private boolean overview;
    private boolean picking;
    private boolean settled;
    private int focusedSlot = -1;
    private boolean scrollLinked;

    void setScrollLinked(boolean value) {
        if (scrollLinked == value) return;
        scrollLinked = value;
        for (DividerHandle handle : dividerHandles) {
            handle.describe();
            handle.invalidate();
        }
    }

    private int activeDividerIndex = -1;
    private int activeGrabberSlot = -1;
    private int dropTargetSlot = -1;
    private int rootBackdropMode = 0;
    private String lastHintText;
    private Consumer<String> onPickSlot;
    private Runnable onCancelPick;
    private final OnClickListener pickCancelClick = v -> cancelSlotPick(true);
    private final OnClickListener overviewExitClick;

    OpenCanvasOverlay(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        this.overviewExitClick = v -> actions.exitOverview();
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setWillNotDraw(false);
        float d = getResources().getDisplayMetrics().density;

        peekBorderPaint.setStyle(Paint.Style.STROKE);
        peekBorderPaint.setColor(0x2effffff);
        peekBorderPaint.setStrokeWidth(1f * d);

        overviewFocusPaint.setStyle(Paint.Style.STROKE);
        overviewFocusPaint.setColor(WorkbenchUi.ACCENT);
        overviewFocusPaint.setStrokeWidth(2f * d);
        overviewIdlePaint.setStyle(Paint.Style.STROKE);
        overviewIdlePaint.setColor(0x55ffffff);
        overviewIdlePaint.setStrokeWidth(1.2f * d);

        pickScrimPaint.setStyle(Paint.Style.FILL);
        pickScrimPaint.setColor(0x66080a0e);
        pickBorderPaint.setStyle(Paint.Style.STROKE);
        pickBorderPaint.setColor(0x99f2f4f7);
        pickBorderPaint.setStrokeWidth(1.5f * d);

        dropFillPaint.setStyle(Paint.Style.FILL);
        dropFillPaint.setColor(0x24ffffff);
        dropBorderPaint.setStyle(Paint.Style.STROKE);
        dropBorderPaint.setColor(WorkbenchUi.ACCENT);
        dropBorderPaint.setStrokeWidth(2.4f * d);

        for (int i = 0; i < OpenCanvasSession.MAX_VISIBLE; i++) {
            int slot = i;
            livePeek[i] = OpenCanvasLayout.PeekEdge.NONE;

            EmptySlotView emptyCard = new EmptySlotView(context, slot);
            emptySlots[i] = emptyCard;
            addView(emptyCard, new LayoutParams(1, 1));

            FrameLayout overviewCard = new FrameLayout(context);
            overviewCard.setVisibility(GONE);
            overviewCard.setFocusable(true);
            overviewCard.setBackground(WorkbenchUi.touch(context, 0x00000000, 14));
            overviewCard.setOnClickListener(v -> {
                if (overview && !picking && slot < liveCount && slotCardIds[slot] != null) {
                    actions.selectOverviewSlot(slot);
                }
            });

            TextView label = WorkbenchUi.text(context, "", 12, WorkbenchUi.INK);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setPadding(dp(12), dp(5), dp(12), dp(5));
            label.setBackground(WorkbenchUi.glass(context, 14));
            label.setElevation(dp(4));
            LayoutParams labelLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            labelLp.bottomMargin = dp(10);
            overviewCard.addView(label, labelLp);

            ImageView closeBtn = new ImageView(context);
            closeBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CLOSE, WorkbenchUi.INK));
            closeBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            closeBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
            closeBtn.setBackground(WorkbenchUi.touchBorder(context, 0xb814171c, 0x44ffffff, 14));
            closeBtn.setElevation(dp(6));
            closeBtn.setContentDescription("关闭此窗口");
            closeBtn.setOnClickListener(v -> {
                if (overview && !picking && slot < liveCount && slotCardIds[slot] != null) {
                    actions.closeSlot(slotCardIds[slot]);
                }
            });
            LayoutParams closeLp = new LayoutParams(dp(28), dp(28), Gravity.TOP | Gravity.END);
            closeLp.topMargin = dp(8);
            closeLp.rightMargin = dp(8);
            overviewCard.addView(closeBtn, closeLp);

            overviewTargets[i] = overviewCard;
            overviewLabels[i] = label;
            overviewCloseButtons[i] = closeBtn;
            addView(overviewCard, new LayoutParams(1, 1));

            FrameLayout pickCard = new FrameLayout(context);
            pickCard.setVisibility(GONE);
            pickCard.setFocusable(true);
            pickCard.setBackground(WorkbenchUi.touch(context, 0x00000000, 14));
            TextView badge = WorkbenchUi.text(context, "", 13, WorkbenchUi.ON_ACCENT);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badge.setGravity(Gravity.CENTER);
            badge.setSingleLine(true);
            badge.setEllipsize(TextUtils.TruncateAt.END);
            badge.setPadding(dp(16), dp(9), dp(16), dp(9));
            badge.setBackground(WorkbenchUi.shape(context, WorkbenchUi.ACCENT, 20));
            badge.setElevation(dp(6));
            pickCard.addView(badge, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            pickCard.setOnClickListener(v -> {
                if (!picking || slot >= liveCount || slotCardIds[slot] == null) return;
                String chosen = slotCardIds[slot];
                Consumer<String> callback = onPickSlot;
                cancelSlotPick(false);
                if (callback != null) callback.accept(chosen);
            });
            pickTargets[i] = pickCard;
            pickBadges[i] = badge;
            addView(pickCard, new LayoutParams(1, 1));
        }

        for (int i = 0; i < MAX_DIVIDERS; i++) {
            DividerHandle handle = new DividerHandle(context, i);
            dividerHandles[i] = handle;
            addView(handle, new LayoutParams(dp(36), dp(84)));
        }

        // The horizontal divider's touch padding reaches into the next row.
        // Give the three visible dots priority there, keeping the seam itself draggable.
        for (int i = 0; i < grabbers.length; i++) {
            grabbers[i] = new GrabberPill(context, i);
            addView(grabbers[i], new LayoutParams(dp(64), dp(30)));
        }

        actionHint = WorkbenchUi.text(context, "", 12, WorkbenchUi.ON_ACCENT);
        actionHint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        actionHint.setPadding(dp(14), dp(7), dp(14), dp(7));
        actionHint.setBackground(WorkbenchUi.shape(context, WorkbenchUi.ACCENT, 18));
        actionHint.setElevation(dp(12));
        actionHint.setVisibility(GONE);
        LayoutParams hintLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hintLp.topMargin = dp(20);
        addView(actionHint, hintLp);

        overviewHeader = new LinearLayout(context);
        overviewHeader.setOrientation(LinearLayout.HORIZONTAL);
        overviewHeader.setGravity(Gravity.CENTER_VERTICAL);
        overviewHeader.setPadding(dp(14), dp(6), dp(8), dp(6));
        overviewHeader.setBackground(WorkbenchUi.glass(context, 22));
        overviewHeader.setElevation(dp(12));
        overviewHeader.setVisibility(GONE);

        TextView overviewTitle = WorkbenchUi.text(context, "全景总览", 13, WorkbenchUi.INK);
        overviewTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        overviewHeader.addView(overviewTitle);

        overviewSubtitle = WorkbenchUi.text(context, "", 12, WorkbenchUi.MUTED);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        subLp.setMarginStart(dp(8));
        overviewHeader.addView(overviewSubtitle, subLp);

        overviewLayoutButton = WorkbenchUi.button(context, "排布", false);
        overviewLayoutButton.setTextSize(12);
        overviewLayoutButton.setMinHeight(dp(30));
        overviewLayoutButton.setMinimumHeight(dp(30));
        overviewLayoutButton.setPadding(dp(10), dp(2), dp(10), dp(2));
        overviewLayoutButton.setBackground(WorkbenchUi.touchBorder(context, WorkbenchUi.TILE, WorkbenchUi.LINE, 15));
        overviewLayoutButton.setOnClickListener(v -> actions.openLayoutPicker(overviewLayoutButton));
        LinearLayout.LayoutParams layoutBtnLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(30));
        layoutBtnLp.setMarginStart(dp(12));
        overviewHeader.addView(overviewLayoutButton, layoutBtnLp);

        Button doneBtn = WorkbenchUi.button(context, "完成", true);
        doneBtn.setTextSize(12);
        doneBtn.setMinHeight(dp(30));
        doneBtn.setMinimumHeight(dp(30));
        doneBtn.setPadding(dp(12), dp(2), dp(12), dp(2));
        doneBtn.setOnClickListener(v -> actions.exitOverview());
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(30));
        doneLp.setMarginStart(dp(6));
        overviewHeader.addView(doneBtn, doneLp);

        LayoutParams ohLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ohLp.topMargin = dp(10);
        addView(overviewHeader, ohLp);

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
        pickHeader.addView(pickPrompt);

        Button pickCancel = WorkbenchUi.button(context, "取消", false);
        pickCancel.setTextSize(12);
        pickCancel.setMinHeight(dp(34));
        pickCancel.setMinimumHeight(dp(34));
        pickCancel.setPadding(dp(12), dp(4), dp(12), dp(4));
        pickCancel.setBackground(WorkbenchUi.touchBorder(context, WorkbenchUi.TILE, WorkbenchUi.LINE, 17));
        pickCancel.setOnClickListener(v -> cancelSlotPick(true));
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(34));
        pcLp.setMarginStart(dp(12));
        pickHeader.addView(pickCancel, pcLp);

        LayoutParams phLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        phLp.bottomMargin = dp(24);
        addView(pickHeader, phLp);

        setClickable(false);
        setVisibility(GONE);
    }

    boolean isPickingSlot() { return picking; }

    boolean isDividerDragging() { return activeDividerIndex >= 0; }

    boolean isGrabberDragging() { return activeGrabberSlot >= 0; }

    void setDragFeedback(int dividerIndex, float dividerCoord, String hintText, boolean highlight) {
        if (dividerIndex >= 0 && dividerIndex < MAX_DIVIDERS) {
            DividerHandle h = dividerHandles[dividerIndex];
            h.highlighted = highlight;
            if (h.verticalBar) h.setTranslationX(dividerCoord - h.getWidth() / 2f);
            else h.setTranslationY(dividerCoord - h.getHeight() / 2f);
            h.invalidate();
        }
        updateHint(hintText);
    }

    void setGrabberDropTarget(int targetSlot, String hintText) {
        if (dropTargetSlot != targetSlot) {
            dropTargetSlot = targetSlot;
            invalidate();
        }
        updateHint(hintText);
    }

    private void updateHint(String hintText) {
        boolean show = hintText != null && !hintText.isEmpty();
        if (show) {
            if (!hintText.equals(lastHintText)) {
                lastHintText = hintText;
                actionHint.setText(hintText);
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            if (actionHint.getVisibility() != VISIBLE) actionHint.setVisibility(VISIBLE);
        } else {
            lastHintText = null;
            if (actionHint.getVisibility() != GONE) actionHint.setVisibility(GONE);
        }
    }

    void cancelInteractions() {
        activeDividerIndex = -1;
        activeGrabberSlot = -1;
        dropTargetSlot = -1;
        for (DividerHandle h : dividerHandles) h.cancel();
        for (GrabberPill p : grabbers) p.cancel();
        for (EmptySlotView e : emptySlots) e.cancel();
        updateHint(null);
        invalidate();
    }

    void startSlotPick(String incomingAppName, Consumer<String> onPick, Runnable onCancel) {
        picking = true;
        onPickSlot = onPick;
        onCancelPick = onCancel;
        pickPrompt.setText(incomingAppName == null || incomingAppName.isEmpty()
                ? "轻点要替换的全景窗口" : "轻点要替换的窗口，放入「" + incomingAppName + "」");
        updateRootBackdropClick();
        layoutChildren();
    }

    boolean cancelSlotPick(boolean notify) {
        if (!picking) return false;
        picking = false;
        Runnable cancel = onCancelPick;
        onPickSlot = null;
        onCancelPick = null;
        updateRootBackdropClick();
        layoutChildren();
        if (notify && cancel != null) cancel.run();
        return true;
    }

    void hide() {
        if (!active && getVisibility() == GONE && !picking) return;
        active = false;
        overview = false;
        liveCount = 0;
        latestLayout = null;
        Arrays.fill(slotCardIds, null);
        Arrays.fill(slotNames, null);
        cancelInteractions();
        if (picking) cancelSlotPick(false);
        rootBackdropMode = 0;
        setOnClickListener(null);
        setClickable(false);
        setVisibility(GONE);
    }

    void render(OpenCanvasLayout layout, int count, float[] lefts, float[] tops, float[] rights, float[] bottoms,
                OpenCanvasLayout.PeekEdge[] peeks, String[] cardIds, String[] names,
                int focusedSlot, boolean overview, String layoutSummary, boolean settled) {
        this.active = true;
        this.latestLayout = layout;
        this.liveCount = Math.max(0, Math.min(OpenCanvasSession.MAX_VISIBLE, count));
        int occupiedCount = 0;
        for (int i = 0; i < OpenCanvasSession.MAX_VISIBLE; i++) {
            if (i < this.liveCount) {
                liveLeft[i] = lefts[i];
                liveTop[i] = tops[i];
                liveRight[i] = rights[i];
                liveBottom[i] = bottoms[i];
                livePeek[i] = peeks[i] == null ? OpenCanvasLayout.PeekEdge.NONE : peeks[i];
                slotCardIds[i] = cardIds != null && i < cardIds.length ? cardIds[i] : null;
                slotNames[i] = names != null && i < names.length ? names[i] : null;
                if (slotCardIds[i] != null) occupiedCount++;
            } else {
                livePeek[i] = OpenCanvasLayout.PeekEdge.NONE;
                slotCardIds[i] = null;
                slotNames[i] = null;
            }
        }
        this.focusedSlot = focusedSlot;
        this.overview = overview && occupiedCount > 0;
        this.settled = settled;
        if (picking && occupiedCount == 0) cancelSlotPick(false);
        if (layoutSummary != null && !layoutSummary.contentEquals(overviewSubtitle.getText())) {
            overviewSubtitle.setText(layoutSummary);
        }
        updateRootBackdropClick();
        layoutChildren();
    }

    private void updateRootBackdropClick() {
        int nextMode = picking ? 2 : (active && overview ? 1 : 0);
        if (nextMode == rootBackdropMode) return;
        rootBackdropMode = nextMode;
        if (nextMode == 2) {
            setOnClickListener(pickCancelClick);
            setClickable(true);
        } else if (nextMode == 1) {
            setOnClickListener(overviewExitClick);
            setClickable(true);
        } else {
            // CRITICAL: setOnClickListener(null) sets clickable=true internally on Android!
            // Always clear listener BEFORE setClickable(false) so touches pass through to AppWindows.
            setOnClickListener(null);
            setClickable(false);
        }
    }

    private void layoutChildren() {
        int rootVis = active && (liveCount > 0 || picking) ? VISIBLE : GONE;
        if (getVisibility() != rootVis) setVisibility(rootVis);
        if (rootVis != VISIBLE) return;

        int occupiedCount = 0;
        for (int i = 0; i < liveCount; i++) {
            if (slotCardIds[i] != null) occupiedCount++;
        }

        int ohVis = overview && !picking && occupiedCount > 0 ? VISIBLE : GONE;
        if (overviewHeader.getVisibility() != ohVis) overviewHeader.setVisibility(ohVis);
        int phVis = picking ? VISIBLE : GONE;
        if (pickHeader.getVisibility() != phVis) pickHeader.setVisibility(phVis);

        int sw = getWidth() > 0 ? getWidth() : (latestLayout != null ? latestLayout.sceneWidth() : 0);
        int sh = getHeight() > 0 ? getHeight() : (latestLayout != null ? latestLayout.sceneHeight() : 0);
        int barW = dp(64), topInset = dp(2);
        float minEmptyPx = dp(10);
        boolean busyDragging = isDividerDragging();

        for (int i = 0; i < OpenCanvasSession.MAX_VISIBLE; i++) {
            boolean hasSlot = i < liveCount;
            String cardId = hasSlot ? slotCardIds[i] : null;
            boolean occupied = hasSlot && cardId != null;
            boolean emptySlot = hasSlot && cardId == null;
            boolean isPeek = hasSlot && livePeek[i] != OpenCanvasLayout.PeekEdge.NONE;
            float l = hasSlot ? liveLeft[i] : 0f;
            float t = hasSlot ? liveTop[i] : 0f;
            float r = hasSlot ? liveRight[i] : 0f;
            float b = hasSlot ? liveBottom[i] : 0f;
            float w = Math.max(0f, r - l);
            float h = Math.max(0f, b - t);
            boolean onScreen = w > 1f && h > 1f && r > 1f && l < sw - 1f && b > 1f && t < sh - 1f;
            String name = hasSlot && slotNames[i] != null ? slotNames[i] : "此窗口";

            EmptySlotView emptyView = emptySlots[i];
            float vl = sw > 0 ? Math.max(0f, Math.min(sw, l)) : l;
            float vt = sh > 0 ? Math.max(0f, Math.min(sh, t)) : t;
            float vr = sw > 0 ? Math.max(vl, Math.min(sw, r)) : r;
            float vb = sh > 0 ? Math.max(vt, Math.min(sh, b)) : b;
            float vw = vr - vl;
            float vh = vb - vt;
            boolean showEmpty = emptySlot && !picking && (!overview || settled)
                    && vw >= minEmptyPx && vh >= minEmptyPx;
            int eVis = showEmpty ? VISIBLE : GONE;
            if (emptyView.getVisibility() != eVis) emptyView.setVisibility(eVis);
            if (showEmpty) {
                int cw = Math.max(1, Math.round(vw));
                int ch = Math.max(1, Math.round(vh));
                LayoutParams lp = (LayoutParams) emptyView.getLayoutParams();
                if (lp.width != cw || lp.height != ch) {
                    lp.width = cw;
                    lp.height = ch;
                    emptyView.setLayoutParams(lp);
                }
                if (Math.abs(emptyView.getTranslationX() - vl) > 0.25f) emptyView.setTranslationX(vl);
                if (Math.abs(emptyView.getTranslationY() - vt) > 0.25f) emptyView.setTranslationY(vt);
                int nextMode = overview ? EmptySlotView.MODE_OVERVIEW
                        : (!isPeek ? EmptySlotView.MODE_HERO : EmptySlotView.MODE_PEEK);
                emptyView.configure(nextMode, livePeek[i], occupiedCount == 0);
            }

            GrabberPill pill = grabbers[i];
            boolean isThisGrabberDragging = activeGrabberSlot == i;
            boolean showGrabber = occupied && !overview && !picking && !busyDragging
                    && (isThisGrabberDragging || (!isPeek && onScreen && settled && activeGrabberSlot < 0));
            int gVis = showGrabber ? VISIBLE : GONE;
            if (pill.getVisibility() != gVis) pill.setVisibility(gVis);
            if (showGrabber) {
                float gx = l + (w - barW) / 2f;
                float gy = t + topInset;
                if (Math.abs(pill.getTranslationX() - gx) > 0.25f) pill.setTranslationX(gx);
                if (Math.abs(pill.getTranslationY() - gy) > 0.25f) pill.setTranslationY(gy);
                CharSequence desc = "全景窗口把手：" + name;
                if (!desc.equals(pill.getContentDescription())) {
                    pill.setContentDescription(desc);
                    pill.setTooltipText("轻点打开菜单，按住拖动可交换位置");
                }
                pill.invalidate();
            }

            FrameLayout overviewCard = overviewTargets[i];
            boolean showOverviewCard = occupied && overview && !picking && settled;
            int oVis = showOverviewCard ? VISIBLE : GONE;
            if (overviewCard.getVisibility() != oVis) overviewCard.setVisibility(oVis);
            if (showOverviewCard) {
                LayoutParams lp = (LayoutParams) overviewCard.getLayoutParams();
                int cw = Math.max(1, Math.round(w)), ch = Math.max(1, Math.round(h));
                if (lp.width != cw || lp.height != ch) {
                    lp.width = cw;
                    lp.height = ch;
                    overviewCard.setLayoutParams(lp);
                }
                if (Math.abs(overviewCard.getTranslationX() - l) > 0.25f) overviewCard.setTranslationX(l);
                if (Math.abs(overviewCard.getTranslationY() - t) > 0.25f) overviewCard.setTranslationY(t);
                if (!name.contentEquals(overviewLabels[i].getText())) {
                    overviewLabels[i].setText(name);
                    overviewCard.setContentDescription("进入 " + name);
                }
                overviewCloseButtons[i].setVisibility(occupiedCount >= 1 ? VISIBLE : GONE);
            }

            FrameLayout pickCard = pickTargets[i];
            boolean showPickCard = occupied && picking;
            int pVis = showPickCard ? VISIBLE : GONE;
            if (pickCard.getVisibility() != pVis) pickCard.setVisibility(pVis);
            if (showPickCard) {
                LayoutParams lp = (LayoutParams) pickCard.getLayoutParams();
                int cw = Math.max(1, Math.round(w)), ch = Math.max(1, Math.round(h));
                if (lp.width != cw || lp.height != ch) {
                    lp.width = cw;
                    lp.height = ch;
                    pickCard.setLayoutParams(lp);
                }
                if (Math.abs(pickCard.getTranslationX() - l) > 0.25f) pickCard.setTranslationX(l);
                if (Math.abs(pickCard.getTranslationY() - t) > 0.25f) pickCard.setTranslationY(t);
                String replaceLabel = "替换 " + name;
                if (!replaceLabel.contentEquals(pickBadges[i].getText())) {
                    pickBadges[i].setText(replaceLabel);
                    pickCard.setContentDescription(replaceLabel);
                }
            }
        }

        int divCount = (!overview && !picking && !isGrabberDragging() && latestLayout != null)
                ? Math.min(MAX_DIVIDERS, latestLayout.dividerCount()) : 0;
        boolean followStack = !settled && divCount == 2
                && latestLayout.trackLeftStack(liveLeft, liveTop, liveRight, liveBottom, stackGrips);
        for (int i = 0; i < MAX_DIVIDERS; i++) {
            DividerHandle h = dividerHandles[i];
            boolean isThisDragging = activeDividerIndex == i;
            boolean show = i < divCount && (isThisDragging || followStack || (settled && activeDividerIndex < 0));
            int vis = show ? VISIBLE : GONE;
            if (h.getVisibility() != vis) h.setVisibility(vis);
            if (show) {
                OpenCanvasLayout.DividerSpec spec = latestLayout.divider(i);
                h.verticalBar = spec.verticalBar;
                int dw = spec.verticalBar ? dp(36) : dp(84);
                int dh = spec.verticalBar ? dp(84) : dp(36);
                LayoutParams dlp = (LayoutParams) h.getLayoutParams();
                if (dlp.width != dw || dlp.height != dh) {
                    dlp.width = dw;
                    dlp.height = dh;
                    h.setLayoutParams(dlp);
                }
                if (followStack && !spec.verticalBar) {
                    h.setTranslationX(stackGrips.rowX - dw * .5f);
                    h.setTranslationY(stackGrips.rowY - dh * .5f);
                } else if (followStack && !isThisDragging) {
                    h.setTranslationX(stackGrips.columnX - dw * .5f);
                    h.setTranslationY((sh - dh) * .5f);
                } else if (!isThisDragging) {
                    float cx = (spec.bounds.left + spec.bounds.right) / 2f;
                    float cy = (spec.bounds.top + spec.bounds.bottom) / 2f;
                    h.setTranslationX(cx - dw / 2f);
                    h.setTranslationY(cy - dh / 2f);
                }
                h.invalidate();
            }
        }
        invalidate();
    }

    boolean hitsAction(StageControlHit hit, float x, float y) {
        if (!active || getVisibility() != VISIBLE) return false;
        return picking || overview || isDividerDragging() || isGrabberDragging()
                || hit.any(emptySlots, x, y) || hit.any(grabbers, x, y) || hit.any(dividerHandles, x, y);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (active && w > 0 && h > 0) {
            layoutChildren();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!active || liveCount == 0) return;
        float d = getResources().getDisplayMetrics().density;
        float radius = 16f * d;

        if (picking) {
            canvas.drawRect(0f, 0f, getWidth(), getHeight(), pickScrimPaint);
            float inset = 1.5f * d;
            for (int i = 0; i < liveCount; i++) {
                if (slotCardIds[i] == null) continue;
                canvas.drawRoundRect(liveLeft[i] + inset, liveTop[i] + inset,
                        liveRight[i] - inset, liveBottom[i] - inset, radius, radius, pickBorderPaint);
            }
            return;
        }

        if (overview) {
            float inset = 1.2f * d;
            for (int i = 0; i < liveCount; i++) {
                if (slotCardIds[i] == null) continue;
                Paint stroke = i == focusedSlot ? overviewFocusPaint : overviewIdlePaint;
                canvas.drawRoundRect(liveLeft[i] + inset, liveTop[i] + inset,
                        liveRight[i] - inset, liveBottom[i] - inset, radius, radius, stroke);
            }
            return;
        }

        if (dropTargetSlot >= 0 && dropTargetSlot < liveCount) {
            float inset = 2f * d;
            float l = Math.max(0f, liveLeft[dropTargetSlot]) + inset;
            float t = Math.max(0f, liveTop[dropTargetSlot]) + inset;
            float r = Math.min(getWidth(), liveRight[dropTargetSlot]) - inset;
            float b = Math.min(getHeight(), liveBottom[dropTargetSlot]) - inset;
            if (r > l && b > t) {
                canvas.drawRoundRect(l, t, r, b, radius, radius, dropFillPaint);
                canvas.drawRoundRect(l, t, r, b, radius, radius, dropBorderPaint);
            }
        }

        // Peeking live windows stay crisp & unobstructed — subtle 1dp rim only.
        int sw = getWidth(), sh = getHeight();
        for (int i = 0; i < liveCount; i++) {
            if (slotCardIds[i] == null || livePeek[i] == OpenCanvasLayout.PeekEdge.NONE) continue;
            float vl = Math.max(0f, Math.min(sw, liveLeft[i]));
            float vt = Math.max(0f, Math.min(sh, liveTop[i]));
            float vr = Math.max(vl, Math.min(sw, liveRight[i]));
            float vb = Math.max(vt, Math.min(sh, liveBottom[i]));
            if (vr - vl < 4f * d || vb - vt < 4f * d) continue;
            canvas.drawRoundRect(vl + 0.5f * d, vt + 0.5f * d, vr - 0.5f * d, vb - 0.5f * d,
                    radius, radius, peekBorderPaint);
        }
    }

    /**
     * Lightweight, zero-allocation glass "+" card rendered inside unoccupied panoramic slots.
     * Adapts automatically to Hero (0-app focused main), Peeking edge strip, and Overview tile.
     */
    private final class EmptySlotView extends View {
        static final int MODE_PEEK = 0;
        static final int MODE_HERO = 1;
        static final int MODE_OVERVIEW = 2;

        private final int slot;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint plusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subtitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();
        private final DashPathEffect dashEffect;
        private int mode = MODE_PEEK;
        private OpenCanvasLayout.PeekEdge peekEdge = OpenCanvasLayout.PeekEdge.NONE;
        private boolean allEmpty;
        private boolean pressed;

        EmptySlotView(Context context, int slot) {
            super(context);
            this.slot = slot;
            float d = getResources().getDisplayMetrics().density;
            setFocusable(true);
            setClickable(true);
            setVisibility(GONE);
            setContentDescription("添加应用到此全景格位");

            fillPaint.setStyle(Paint.Style.FILL);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1.2f * d);
            dashEffect = new DashPathEffect(new float[]{6f * d, 4.5f * d}, 0f);
            badgePaint.setStyle(Paint.Style.FILL);
            plusPaint.setStyle(Paint.Style.STROKE);
            plusPaint.setStrokeCap(Paint.Cap.ROUND);
            plusPaint.setColor(WorkbenchUi.INK);

            titlePaint.setColor(WorkbenchUi.INK);
            titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            titlePaint.setTextAlign(Paint.Align.CENTER);

            subtitlePaint.setColor(WorkbenchUi.MUTED);
            subtitlePaint.setTextAlign(Paint.Align.CENTER);
        }

        void configure(int nextMode, OpenCanvasLayout.PeekEdge nextPeek, boolean nextAllEmpty) {
            if (mode == nextMode && peekEdge == nextPeek && allEmpty == nextAllEmpty) return;
            mode = nextMode;
            peekEdge = nextPeek;
            allEmpty = nextAllEmpty;
            String edgeDesc = switch (nextPeek) {
                case LEFT -> "左侧空位，轻点添加应用";
                case RIGHT -> "右侧空位，轻点添加应用";
                case TOP -> "顶部空位，轻点添加应用";
                case BOTTOM -> "底部空位，轻点添加应用";
                case NONE -> "轻点添加应用到全景屏";
            };
            setContentDescription(edgeDesc);
            invalidate();
        }

        void cancel() {
            if (pressed) {
                pressed = false;
                invalidate();
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            actions.onEmptySlotTap(slot);
            return true;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled() || picking || isDividerDragging() || isGrabberDragging()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pressed = true;
                invalidate();
                return true;
            }
            if (!pressed) return false;
            if (action == MotionEvent.ACTION_MOVE) {
                float x = event.getX(), y = event.getY();
                boolean inside = x >= -touchSlop && x <= getWidth() + touchSlop
                        && y >= -touchSlop && y <= getHeight() + touchSlop;
                if (!inside) {
                    pressed = false;
                    invalidate();
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean trigger = pressed && action == MotionEvent.ACTION_UP;
                pressed = false;
                invalidate();
                if (trigger) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    performClick();
                }
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w <= 1f || h <= 1f) return;
            float d = getResources().getDisplayMetrics().density;
            float radius = Math.min(16f * d, Math.min(w, h) * 0.42f);
            float inset = 0.8f * d;
            float bleed = mode == MODE_PEEK ? 20f * d : 0f;
            float dl = peekEdge == OpenCanvasLayout.PeekEdge.LEFT ? -bleed : inset;
            float dt = peekEdge == OpenCanvasLayout.PeekEdge.TOP ? -bleed : inset;
            float dr = peekEdge == OpenCanvasLayout.PeekEdge.RIGHT ? w + bleed : w - inset;
            float db = peekEdge == OpenCanvasLayout.PeekEdge.BOTTOM ? h + bleed : h - inset;

            int bg = pressed ? 0xa6202630
                    : mode == MODE_HERO ? 0x8614171d
                    : mode == MODE_OVERVIEW ? 0x7c14171d
                    : 0x6c14171d;
            fillPaint.setColor(bg);
            canvas.drawRoundRect(dl, dt, dr, db, radius, radius, fillPaint);

            borderPaint.setColor(pressed ? 0x99f2f4f7 : mode == MODE_PEEK ? 0x42ffffff : 0x52ffffff);
            borderPaint.setPathEffect(mode == MODE_PEEK ? null : dashEffect);
            canvas.drawRoundRect(dl, dt, dr, db, radius, radius, borderPaint);

            float cx = w * 0.5f;
            float cy = h * 0.5f;

            if (mode == MODE_HERO) {
                float badgeR = Math.min(28f * d, Math.min(w, h) * 0.14f);
                float badgeCy = cy - 18f * d;
                badgePaint.setColor(pressed ? 0x42ffffff : 0x24ffffff);
                canvas.drawCircle(cx, badgeCy, badgeR, badgePaint);
                drawPlus(canvas, cx, badgeCy, badgeR * 0.42f, 2.2f * d);

                titlePaint.setTextSize(15f * d);
                float titleY = badgeCy + badgeR + 24f * d;
                canvas.drawText("添加应用", cx, titleY, titlePaint);

                if (w >= 210f * d) {
                    subtitlePaint.setTextSize(12f * d);
                    canvas.drawText("全景屏最多 3 个窗口，轻点加号添入", cx, titleY + 20f * d, subtitlePaint);
                }
                return;
            }

            if (mode == MODE_OVERVIEW) {
                boolean showText = h >= 72f * d && w >= 88f * d;
                float badgeR = Math.min(20f * d, Math.min(w, h) * 0.24f);
                float badgeCy = showText ? cy - 10f * d : cy;
                badgePaint.setColor(pressed ? 0x42ffffff : 0x24ffffff);
                canvas.drawCircle(cx, badgeCy, badgeR, badgePaint);
                drawPlus(canvas, cx, badgeCy, badgeR * 0.45f, 2f * d);
                if (showText) {
                    titlePaint.setTextSize(12f * d);
                    canvas.drawText("添加应用", cx, badgeCy + badgeR + 18f * d, titlePaint);
                }
                return;
            }

            // MODE_PEEK: crisp "+" centered cleanly inside the visible edge slice.
            boolean showInlineLabel = w >= 124f * d && h >= 34f * d;
            if (showInlineLabel) {
                titlePaint.setTextSize(12.5f * d);
                String label = "添加应用";
                float textW = titlePaint.measureText(label);
                float plusArm = 5.5f * d;
                float gapPx = 7f * d;
                float totalW = plusArm * 2f + gapPx + textW;
                float plusCx = cx - totalW * 0.5f + plusArm;
                drawPlus(canvas, plusCx, cy, plusArm, 1.9f * d);
                titlePaint.getFontMetrics(fontMetrics);
                float baseline = cy - (fontMetrics.ascent + fontMetrics.descent) * 0.5f;
                titlePaint.setTextAlign(Paint.Align.LEFT);
                canvas.drawText(label, plusCx + plusArm + gapPx, baseline, titlePaint);
                titlePaint.setTextAlign(Paint.Align.CENTER);
            } else {
                float minSide = Math.min(w, h);
                float badgeR = Math.min(15f * d, minSide * 0.36f);
                if (badgeR >= 8f * d) {
                    badgePaint.setColor(pressed ? 0x3cffffff : 0x1effffff);
                    canvas.drawCircle(cx, cy, badgeR, badgePaint);
                }
                float arm = Math.max(4.5f * d, Math.min(8f * d, minSide * 0.20f));
                drawPlus(canvas, cx, cy, arm, 1.9f * d);
            }
        }

        private void drawPlus(Canvas canvas, float cx, float cy, float arm, float strokeWidth) {
            plusPaint.setStrokeWidth(strokeWidth);
            canvas.drawLine(cx - arm, cy, cx + arm, cy, plusPaint);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, plusPaint);
        }
    }

    private final class DividerHandle extends View {
        private final int dividerIndex;
        private final Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float startCoord;
        private boolean movePosted;
        private final Runnable drawLatestMove = this::drawLatestMove;

        private void drawLatestMove() {
            movePosted = false;
            if (dragging) actions.onDividerDragMove(dividerIndex, lastLocalCoord);
        }

        private void discardMove() {
            if (movePosted) removeCallbacks(drawLatestMove);
            movePosted = false;
        }

        boolean verticalBar = true;
        boolean highlighted;
        private boolean pressed;
        private boolean dragging;
        private float downRawX, downRawY, lastLocalCoord;

        DividerHandle(Context context, int dividerIndex) {
            super(context);
            this.dividerIndex = dividerIndex;
            setFocusable(true);
            setVisibility(GONE);
            describe();
            pillBg.setStyle(Paint.Style.FILL);
            pillBar.setStyle(Paint.Style.FILL);
        }

        void describe() {
            setContentDescription(scrollLinked ? "双窗同步已开启，轻点管理双窗或关闭同步"
                    : "拖动调节全景窗口大小或切换虚拟屏，轻点管理双窗");
        }

        void cancel() {
            discardMove();
            pressed = false;
            dragging = false;
            highlighted = false;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            pillBg.setColor(highlighted ? WorkbenchUi.ACCENT : pressed || dragging ? 0x8814171c : 0x3814171c);
            pillBar.setColor(scrollLinked ? StageScrollLink.HIGHLIGHT
                    : highlighted ? WorkbenchUi.ON_ACCENT : pressed || dragging ? 0xffffffff : 0xd8eef2f7);
            if (verticalBar) {
                float bgW = (dragging ? 10f : 7f) * d, bgH = 56f * d;
                canvas.drawRoundRect(cx - bgW / 2f, cy - bgH / 2f, cx + bgW / 2f, cy + bgH / 2f, bgW / 2f, bgW / 2f, pillBg);
                float barW = 3.2f * d, barH = 40f * d;
                canvas.drawRoundRect(cx - barW / 2f, cy - barH / 2f, cx + barW / 2f, cy + barH / 2f, barW / 2f, barW / 2f, pillBar);
            } else {
                float bgW = 56f * d, bgH = (dragging ? 10f : 7f) * d;
                canvas.drawRoundRect(cx - bgW / 2f, cy - bgH / 2f, cx + bgW / 2f, cy + bgH / 2f, bgH / 2f, bgH / 2f, pillBg);
                float barW = 40f * d, barH = 3.2f * d;
                canvas.drawRoundRect(cx - barW / 2f, cy - barH / 2f, cx + barW / 2f, cy + barH / 2f, barH / 2f, barH / 2f, pillBar);
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            actions.onDividerTap(dividerIndex, this);
            return true;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (overview || picking || latestLayout == null || dividerIndex >= latestLayout.dividerCount()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (!settled) return true;
                discardMove();
                pressed = true;
                dragging = false;
                highlighted = false;
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startCoord = verticalBar ? getX() + getWidth() * .5f : getY() + getHeight() * .5f;
                lastLocalCoord = startCoord;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
            if (!pressed) return true;
            if (event.getPointerCount() > 1) action = MotionEvent.ACTION_CANCEL;
            if (action == MotionEvent.ACTION_MOVE) {
                float rx = event.getRawX(), ry = event.getRawY();
                if (!dragging && Math.hypot(rx - downRawX, ry - downRawY) > touchSlop) {
                    dragging = true;
                    activeDividerIndex = dividerIndex;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    actions.onDividerDragStart(dividerIndex);
                }
                if (dragging) {
                    lastLocalCoord = startCoord + (verticalBar ? rx - downRawX : ry - downRawY);
                    if (latestLayout.slotCount() != 2) {
                        actions.onDividerDragMove(dividerIndex, lastLocalCoord);
                    } else if (!movePosted) {
                        movePosted = true;
                        postOnAnimation(drawLatestMove);
                    }
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean wasDrag = dragging;
                float coord = action == MotionEvent.ACTION_UP
                        ? startCoord + (verticalBar ? event.getRawX() - downRawX : event.getRawY() - downRawY)
                        : lastLocalCoord;
                discardMove();
                if (wasDrag && action == MotionEvent.ACTION_UP && latestLayout.slotCount() == 2) {
                    actions.onDividerDragMove(dividerIndex, coord);
                }
                pressed = false;
                dragging = false;
                highlighted = false;
                if (activeDividerIndex == dividerIndex) activeDividerIndex = -1;
                updateHint(null);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (wasDrag) {
                    actions.onDividerDragEnd(dividerIndex, coord, action == MotionEvent.ACTION_UP);
                } else if (action == MotionEvent.ACTION_UP) {
                    performClick();
                }
                invalidate();
                return true;
            }
            return super.onTouchEvent(event);
        }
    }

    private final class GrabberPill extends View {
        private final int slot;
        private final WindowHandleRenderer handleRenderer = new WindowHandleRenderer();
        private boolean pressed;
        private boolean dragging;
        private float downRawX, downRawY;

        GrabberPill(Context context, int slot) {
            super(context);
            this.slot = slot;
            setFocusable(true);
            setVisibility(GONE);
        }

        void cancel() {
            pressed = false;
            dragging = false;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            handleRenderer.draw(canvas, getWidth() / 2f, 8.5f * d, d, slot == focusedSlot, pressed || dragging, false);
        }

        @Override public boolean performClick() {
            super.performClick();
            if (slot < liveCount && slotCardIds[slot] != null) actions.openWindowMenu(slotCardIds[slot], this);
            return true;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (overview || picking || slot >= liveCount || slotCardIds[slot] == null) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pressed = true;
                dragging = false;
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float rx = event.getRawX(), ry = event.getRawY();
                if (!dragging && liveCount >= 2 && Math.hypot(rx - downRawX, ry - downRawY) > touchSlop) {
                    dragging = true;
                    activeGrabberSlot = slot;
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    actions.onGrabberDragStart(slot);
                }
                if (dragging) {
                    actions.onGrabberDragMove(slot, rx, ry);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean wasPressed = pressed;
                boolean wasDrag = dragging;
                float rx = event.getRawX(), ry = event.getRawY();
                pressed = false;
                dragging = false;
                if (activeGrabberSlot == slot) activeGrabberSlot = -1;
                dropTargetSlot = -1;
                updateHint(null);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                invalidate();
                if (wasDrag) {
                    actions.onGrabberDragEnd(slot, rx, ry, action == MotionEvent.ACTION_UP);
                } else if (action == MotionEvent.ACTION_UP && wasPressed) {
                    performClick();
                }
                return true;
            }
            return super.onTouchEvent(event);
        }
    }

    private int dp(float value) {
        return WorkbenchUi.dp(getContext(), value);
    }
}
