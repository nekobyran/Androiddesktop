package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import cn.paperfly.workbench.model.TransferPayload;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Anchored light menu (Preference B) displayed on drop so the user explicitly chooses the
 * target action (e.g. WeChat "发送给朋友" / "分享到朋友圈", Weibo "发微博", or direct paste).
 * Also renders a compact target-window picker when invoked via ShareRelayActivity.
 */
final class TransferActionMenu {
    static final int INK = 0xff181c23;
    static final int MUTED = 0xff575f6c;
    static final int PAPER = 0xfff3f5f8;
    static final int TILE = 0xffffffff;
    static final int MINT = 0xff08775f;

    private final StageScene scene;
    private final FrameLayout backdrop;
    private LinearLayout panel;
    private Runnable dismissCallback;
    private boolean twoFingerDrag;
    private final TransferMenuDrag handles = new TransferMenuDrag();

    void setTwoFingerDrag(boolean enabled) { twoFingerDrag = enabled; }

    private boolean usePair() {
        return twoFingerDrag && scene.getDisplay() != null
                && scene.getDisplay().getDisplayId() == android.view.Display.DEFAULT_DISPLAY;
    }

    boolean canDrag(MotionEvent event, int first) { return isShowing() && handles.matches(event, first); }
    void startDrag(float x, float y) { handles.start(x, y); }

    TransferActionMenu(StageScene scene) {
        this.scene = scene;
        this.backdrop = new FrameLayout(scene.getContext());
        this.backdrop.setBackgroundColor(0x370b1220);
        this.backdrop.setClipChildren(false);
        this.backdrop.setClipToPadding(false);
        this.backdrop.setTranslationZ(dp(120));
        this.backdrop.setOnClickListener(v -> dismiss(true));
    }

    boolean isShowing() {
        return panel != null;
    }

    boolean showingShelf() {
        return panel instanceof TransferShelfPanel;
    }

    void dismiss(boolean notify) {
        Runnable cb = notify ? dismissCallback : null;
        dismissCallback = null;
        handles.clear();
        if (panel != null) {
            panel.animate().cancel();
            backdrop.removeAllViews();
            panel = null;
        }
        if (backdrop.getParent() == scene) {
            scene.removeView(backdrop);
        }
        backdrop.setPadding(0, 0, 0, 0);
        if (cb != null) cb.run();
    }

    void showShelf(TransferShelf shelf, TransferShelfPanel.Actions actions) {
        dismiss(false);
        dismissCallback = actions::dismiss;
        TransferShelfPanel content = new TransferShelfPanel(scene.getContext(), shelf, actions, usePair() ? handles : null);
        int width = Math.min(dp(376), Math.max(1, scene.getWidth() - dp(24)));
        panel = content;
        backdrop.addView(content, new FrameLayout.LayoutParams(width, -2, Gravity.CENTER));
        backdrop.setPadding(0, dp(16), 0, dp(16));
        scene.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
    }

    interface SelectionActions {
        void onStartDrag(boolean imageSelected, String selectedText, float sceneX, float sceneY);
        void onPickTarget(boolean imageSelected, String selectedText, TransferPolicy.DropTarget target);
        void onCopyText(String selectedText);
        void onStash(boolean imageSelected, String selectedText);
        void onSystemShare(boolean imageSelected, String selectedText);
        void onDismiss();
    }

    /**
     * Shows the Workbench Selection Box after a stationary deep long-press:
     * users can pick whole text / URL / address / sentence or grabbed image,
     * drag the preview card straight onto any live window, or tap a target app directly.
     */
    @SuppressLint("ClickableViewAccessibility")
    void showSelectionBox(float anchorX, float anchorY,
                          String sourceLabel, Drawable sourceIcon,
                          ContentGrabPolicy.GrabResult grab,
                          TransferImagePreview<Bitmap> imagePreview,
                          List<TransferPolicy.DropTarget> targets,
                          Function<TransferPolicy.DropTarget, Drawable> iconProvider,
                          BiConsumer<String, Consumer<Drawable>> asyncIconLoader,
                          SelectionActions actions) {
        dismiss(false);
        if (grab == null || !grab.hasContent() || actions == null) return;
        this.dismissCallback = actions::onDismiss;
        Context ctx = scene.getContext();
        LinearLayout card = createCard(ctx);

        // State inside this selection box instance.
        final boolean[] imageMode = {grab.primaryKind == ContentGrabPolicy.PrimaryKind.IMAGE && grab.hasImage()};
        final String[] currentText = {grab.primaryText};

        // 1. Header
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(11), dp(8), dp(9));
        if (sourceIcon != null) {
            ImageView icon = new ImageView(ctx);
            icon.setImageDrawable(sourceIcon);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(24), dp(24));
            ip.rightMargin = dp(9);
            header.addView(icon, ip);
        }
        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("选取内容");
        title.setTextColor(INK);
        title.setTextSize(18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(title);
        TextView sub = new TextView(ctx);
        sub.setText(TextUtils.isEmpty(sourceLabel) ? "拖到窗口或暂存架" : "来自" + sourceLabel);
        sub.setTextColor(MUTED);
        sub.setTextSize(12f);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(sub);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        ImageView closeBtn = WorkbenchUi.iconButton(ctx, WorkbenchIcon.Kind.CLOSE, "关闭选择框");
        closeBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CLOSE, INK));
        closeBtn.setBackground(WorkbenchUi.touch(ctx, 0x0f151920, 22));
        closeBtn.setOnClickListener(v -> dismiss(true));
        header.addView(closeBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        card.addView(divider(ctx), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));

        // 2. Smart Segment & Image Chips (shown when multiple choices exist)
        boolean compact = scene.getHeight() < dp(455);
        LinearLayout body = WorkbenchUi.column(ctx);
        List<Runnable> chipRestylers = new ArrayList<>();
        boolean showChips = grab.segments.size() > 1 || (grab.hasText() && grab.hasImage());

        // Preview container + controls referenced by chip clicks
        LinearLayout previewCard = new LinearLayout(ctx);
        previewCard.setOrientation(LinearLayout.VERTICAL);
        previewCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable previewBg = new GradientDrawable();
        previewBg.setColor(TILE);
        previewBg.setCornerRadius(dp(14));
        previewCard.setBackground(previewBg);

        LinearLayout previewMeta = new LinearLayout(ctx);
        previewMeta.setOrientation(LinearLayout.HORIZONTAL);
        previewMeta.setGravity(Gravity.CENTER_VERTICAL);
        TextView kindTag = new TextView(ctx);
        kindTag.setTextColor(MINT);
        kindTag.setTextSize(12f);
        kindTag.setTypeface(Typeface.DEFAULT_BOLD);
        previewMeta.addView(kindTag, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView dragCue = new TextView(ctx);
        dragCue.setText(usePair() ? "双指拖出" : "按住拖出");
        dragCue.setTextColor(MUTED);
        dragCue.setTextSize(12f);
        previewMeta.addView(dragCue);
        previewCard.addView(previewMeta, new LinearLayout.LayoutParams(-1, -2));

        TextView previewText = new TextView(ctx);
        previewText.setTextColor(INK);
        previewText.setTextSize(16f);
        previewText.setLineSpacing(0f, 1.25f);
        previewText.setMaxLines(compact ? 2 : 4);
        previewText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ptp = new LinearLayout.LayoutParams(-1, -2);
        ptp.topMargin = dp(6);
        previewCard.addView(previewText, ptp);

        ImageView previewImage = new ImageView(ctx);
        previewImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        previewImage.setAdjustViewBounds(true);
        LinearLayout.LayoutParams pip = new LinearLayout.LayoutParams(-1, dp(compact ? 78 : 148));
        pip.topMargin = dp(8);
        previewCard.addView(previewImage, pip);

        // Footer Copy button (hidden in pure image mode)
        TextView copyBtn = buildFooterChip(ctx, "复制", false);

        LinearLayout targetSection = new LinearLayout(ctx);
        LinearLayout footer = new LinearLayout(ctx);
        Runnable syncPreview = () -> {
            boolean unavailable = imageMode[0] && imagePreview.failed();
            previewCard.setEnabled(!unavailable);
            previewCard.setGravity(unavailable ? Gravity.CENTER_VERTICAL : Gravity.TOP);
            previewCard.setMinimumHeight(unavailable && showChips ? dp(compact ? 112 : 242) : 0);
            previewMeta.setVisibility(unavailable ? View.GONE : View.VISIBLE);
            previewText.setGravity(unavailable ? Gravity.CENTER : Gravity.START);
            if (unavailable) {
                WorkbenchIcon icon = new WorkbenchIcon(WorkbenchIcon.Kind.IMAGE, MUTED);
                icon.setBounds(0, 0, dp(36), dp(36));
                previewText.setCompoundDrawables(null, icon, null, null);
                previewText.setCompoundDrawablePadding(dp(12));
            } else {
                previewText.setCompoundDrawables(null, null, null, null);
            }
            targetSection.setVisibility(unavailable ? View.GONE : View.VISIBLE);
            footer.setVisibility(unavailable ? View.GONE : View.VISIBLE);
            Bitmap thumb = imagePreview.thumbnail();
            previewImage.setImageBitmap(thumb);
            if (imageMode[0]) {
                kindTag.setText("图片");
                previewText.setVisibility(thumb == null ? View.VISIBLE : View.GONE);
                previewText.setText(unavailable ? "图片未保存\n请关闭后重新长按原图"
                        : imagePreview.pending() ? "正在准备图片…" : "图片已准备好");
                previewImage.setVisibility(thumb != null ? View.VISIBLE : View.GONE);
                copyBtn.setVisibility(View.GONE);
            } else {
                String txt = currentText[0] == null ? "" : currentText[0];
                String url = ContentGrabPolicy.extractFirstUrl(txt);
                String addr = ContentGrabPolicy.detectAddress(txt);
                kindTag.setText(url != null ? "文字 · 含链接" : addr != null ? "文字 · 含地点" : "已选文字 · " + txt.length() + " 字");
                previewText.setVisibility(View.VISIBLE);
                previewText.setText(txt);
                previewImage.setVisibility(View.GONE);
                copyBtn.setVisibility(View.VISIBLE);
            }
            for (Runnable r : chipRestylers) r.run();
        };

        if (showChips) {
            HorizontalScrollView chipScroll = new HorizontalScrollView(ctx);
            chipScroll.setHorizontalScrollBarEnabled(false);
            chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout chipRow = new LinearLayout(ctx);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            chipRow.setPadding(dp(4), dp(4), dp(4), dp(4));
            chipRow.setBackground(WorkbenchUi.shape(ctx, 0x100f1620, 20));

            for (ContentGrabPolicy.TextSegment seg : grab.segments) {
                TextView chip = new TextView(ctx);
                chip.setText(seg.label);
                chip.setTextSize(12f);
                chip.setPadding(dp(11), dp(6), dp(11), dp(6));
                chip.setSingleLine(true);
                Runnable restyle = () -> {
                    boolean active = !imageMode[0] && seg.value.equals(currentText[0]);
                    styleChip(chip, active);
                };
                chip.setOnClickListener(v -> {
                    imageMode[0] = false;
                    currentText[0] = seg.value;
                    syncPreview.run();
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
                if (chipRow.getChildCount() > 0) clp.leftMargin = dp(6);
                chipRow.addView(chip, clp);
                chipRestylers.add(restyle);
            }
            if (grab.hasImage()) {
                TextView imgChip = new TextView(ctx);
                imgChip.setText("图片");
                imgChip.setTextSize(12f);
                imgChip.setPadding(dp(11), dp(6), dp(11), dp(6));
                imgChip.setSingleLine(true);
                Runnable restyle = () -> styleChip(imgChip, imageMode[0]);
                imgChip.setOnClickListener(v -> {
                    imageMode[0] = true;
                    syncPreview.run();
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
                if (chipRow.getChildCount() > 0) clp.leftMargin = dp(6);
                chipRow.addView(imgChip, clp);
                chipRestylers.add(restyle);
            }
            chipScroll.addView(chipRow, new FrameLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams chips = new LinearLayout.LayoutParams(-1, -2);
            chips.setMargins(dp(12), dp(8), dp(12), 0);
            body.addView(chipScroll, chips);
        }

        // Draggable content card: motion past touchSlop starts a cross-window drag.
        final int slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        final float[] dragDown = new float[2];
        final boolean[] dragLifted = {false};
        final int[] sceneLoc = new int[2];
        View.OnTouchListener singleDrag = (v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                dragDown[0] = ev.getRawX();
                dragDown[1] = ev.getRawY();
                dragLifted[0] = false;
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE && !dragLifted[0]) {
                float dx = ev.getRawX() - dragDown[0];
                float dy = ev.getRawY() - dragDown[1];
                if (dx * dx + dy * dy >= slop * slop) {
                    dragLifted[0] = true;
                    scene.getLocationOnScreen(sceneLoc);
                    float sx = ev.getRawX() - sceneLoc[0];
                    float sy = ev.getRawY() - sceneLoc[1];
                    actions.onStartDrag(imageMode[0], currentText[0], sx, sy);
                    return true;
                }
            }
            return true;
        };
        if (usePair()) {
            handles.bind(previewCard, (x, y) -> actions.onStartDrag(imageMode[0], currentText[0], x, y), singleDrag);
        } else previewCard.setOnTouchListener(singleDrag);

        LinearLayout previewWrap = new LinearLayout(ctx);
        previewWrap.setOrientation(LinearLayout.VERTICAL);
        previewWrap.setPadding(dp(12), dp(8), dp(12), dp(8));
        previewWrap.addView(previewCard, new LinearLayout.LayoutParams(-1, -2));
        body.addView(previewWrap, new LinearLayout.LayoutParams(-1, -2));

        // Quick target strip stays in the scrollable body on short landscape screens.
        targetSection.setOrientation(LinearLayout.VERTICAL);
        targetSection.setPadding(dp(12), dp(8), dp(12), dp(8));
        TextView targetHeading = new TextView(ctx);
        targetHeading.setText(targets != null && !targets.isEmpty() ? "发送到" : "暂未打开其他目标窗口");
        targetHeading.setTextColor(MUTED);
        targetHeading.setTextSize(12f);
        if (!compact) targetSection.addView(targetHeading);

        if (targets != null && !targets.isEmpty()) {
            HorizontalScrollView appScroll = new HorizontalScrollView(ctx);
            appScroll.setHorizontalScrollBarEnabled(false);
            appScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout appRow = new LinearLayout(ctx);
            appRow.setOrientation(LinearLayout.HORIZONTAL);
            appRow.setPadding(0, dp(8), 0, dp(2));
            for (TransferPolicy.DropTarget t : targets) {
                LinearLayout tile = new LinearLayout(ctx);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER_HORIZONTAL);
                tile.setPadding(dp(8), dp(6), dp(8), dp(6));
                GradientDrawable tileBg = new GradientDrawable();
                tileBg.setColor(TILE);
                tileBg.setCornerRadius(dp(12));
                tile.setBackground(tileBg);

                Drawable icon = iconProvider == null ? null : iconProvider.apply(t);
                ImageView iv = new ImageView(ctx);
                if (icon != null) {
                    iv.setImageDrawable(icon);
                } else {
                    GradientDrawable placeholder = new GradientDrawable();
                    placeholder.setColor(0x14233443);
                    placeholder.setShape(GradientDrawable.OVAL);
                    iv.setBackground(placeholder);
                    if (asyncIconLoader != null && t.packageName != null && !t.packageName.isEmpty()) {
                        asyncIconLoader.accept(t.packageName, loaded -> {
                            if (loaded != null && iv.isAttachedToWindow()) {
                                iv.setBackground(null);
                                iv.setImageDrawable(loaded);
                            }
                        });
                    }
                }
                tile.addView(iv, new LinearLayout.LayoutParams(dp(34), dp(34)));

                TextView name = new TextView(ctx);
                name.setText(t.label);
                name.setTextColor(INK);
                name.setTextSize(12f);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                name.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(dp(58), -2);
                nlp.topMargin = dp(4);
                tile.addView(name, nlp);

                tile.setOnClickListener(v -> actions.onPickTarget(imageMode[0], currentText[0], t));
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
                if (appRow.getChildCount() > 0) tlp.leftMargin = dp(6);
                appRow.addView(tile, tlp);
            }
            appScroll.addView(appRow, new FrameLayout.LayoutParams(-2, -2));
            targetSection.addView(appScroll, new LinearLayout.LayoutParams(-1, -2));
        } else {
            TextView emptyHint = new TextView(ctx);
            emptyHint.setText("在工作台打开第二个应用即可直接拖放；现在可先点下方「暂存」或「系统分享」");
            emptyHint.setTextColor(MUTED);
            emptyHint.setTextSize(12f);
            LinearLayout.LayoutParams ehp = new LinearLayout.LayoutParams(-1, -2);
            ehp.topMargin = dp(4);
            targetSection.addView(emptyHint, ehp);
        }
        body.addView(targetSection, new LinearLayout.LayoutParams(-1, -2));
        ScrollView selectionScroll = new ScrollView(ctx);
        selectionScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        selectionScroll.addView(body);
        card.addView(selectionScroll, new LinearLayout.LayoutParams(-1, -2, 1));

        // 4. Bottom Action Row: Copy / Stash / System Share
        card.addView(divider(ctx), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setPadding(dp(10), dp(8), dp(10), dp(10));

        copyBtn.setOnClickListener(v -> {
            dismiss(false);
            actions.onCopyText(currentText[0]);
        });
        TextView stashBtn = buildFooterChip(ctx, "暂存", true);
        stashBtn.setOnClickListener(v -> {
            dismiss(false);
            actions.onStash(imageMode[0], currentText[0]);
        });
        TextView shareBtn = buildFooterChip(ctx, "分享", false);
        shareBtn.setOnClickListener(v -> {
            dismiss(false);
            actions.onSystemShare(imageMode[0], currentText[0]);
        });

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        b1.rightMargin = dp(6);
        footer.addView(copyBtn, b1);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        b2.rightMargin = dp(6);
        footer.addView(stashBtn, b2);
        footer.addView(shareBtn, new LinearLayout.LayoutParams(0, dp(44), 1.15f));
        card.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        // Reserve room for the asynchronous photo without enlarging text-only menus.
        if (grab.hasImage()) {
            if (showChips || !imagePreview.failed()) card.setMinimumHeight(dp(400));
            imagePreview.observe(() -> {
                if (panel == card) syncPreview.run();
            });
        }
        syncPreview.run();
        presentCard(card, anchorX, anchorY, true, dp(378));
    }

    private void styleChip(TextView chip, boolean active) {
        chip.setSelected(active);
        chip.setBackground(WorkbenchUi.touch(chip.getContext(), active ? TILE : 0, 16));
        chip.setTextColor(active ? INK : MUTED);
        chip.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        chip.setMinimumHeight(dp(34));
        chip.setGravity(Gravity.CENTER);
    }

    private TextView buildFooterChip(Context ctx, String label, boolean accent) {
        TextView button = WorkbenchUi.text(ctx, label, 14, accent ? TILE : INK);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setBackground(WorkbenchUi.touch(ctx, accent ? INK : TILE, 16));
        return button;
    }

    /** Shows the Preference B drop action menu anchored near (anchorX, anchorY). */
    void showActionMenu(float anchorX, float anchorY,
                        TransferPolicy.DropTarget target, Drawable targetIcon,
                        TransferPayload payload, Bitmap preview,
                        List<TransferPolicy.ActionOption> options,
                        Map<String, Drawable> optionIcons,
                        Consumer<TransferPolicy.ActionOption> onChoose,
                        Runnable onDismiss) {
        dismiss(false);
        if (options == null || options.isEmpty()) {
            if (onDismiss != null) onDismiss.run();
            return;
        }
        this.dismissCallback = onDismiss;
        Context ctx = scene.getContext();
        LinearLayout card = createCard(ctx);

        // Header: target app icon + title + payload summary
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (targetIcon != null) {
            ImageView icon = new ImageView(ctx);
            icon.setImageDrawable(targetIcon);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(26), dp(26));
            ip.rightMargin = dp(10);
            header.addView(icon, ip);
        }
        LinearLayout titleBox = new LinearLayout(ctx);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(ctx);
        title.setText(ctx.getString(R.string.transfer_send_to, target.label));
        title.setTextColor(INK);
        title.setTextSize(14f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(title);

        if (payload != null && !payload.summary.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText(payload.summary);
            sub.setTextColor(MUTED);
            sub.setTextSize(12f);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            titleBox.addView(sub);
        }
        header.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1f));
        if (preview != null && !preview.isRecycled()) {
            ImageView thumb = new ImageView(ctx);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setImageBitmap(preview);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(30), dp(30));
            tp.leftMargin = dp(8);
            header.addView(thumb, tp);
        }
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        card.addView(divider(ctx), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(6), dp(6), dp(6), dp(6));
        for (TransferPolicy.ActionOption option : options) {
            Drawable optIcon = option.activityClass != null && optionIcons != null
                    ? optionIcons.get(option.activityClass) : null;
            View row = actionRow(ctx, option, optIcon, () -> {
                dismiss(false);
                onChoose.accept(option);
            });
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        scroll.addView(list, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2, 1);
        card.addView(scroll, sp);

        card.addView(divider(ctx), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
        TextView cancel = new TextView(ctx);
        cancel.setText("取消");
        cancel.setTextColor(MUTED);
        cancel.setTextSize(13f);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(12), dp(10), dp(12), dp(10));
        cancel.setOnClickListener(v -> dismiss(true));
        card.addView(cancel, new LinearLayout.LayoutParams(-1, -2));

        presentCard(card, anchorX, anchorY, false);
    }

    /** Shows a centered target-window picker when content arrives from ShareRelayActivity. */
    void showTargetPicker(List<TransferPolicy.DropTarget> targets,
                          Function<TransferPolicy.DropTarget, Drawable> iconProvider,
                          TransferPayload payload, Bitmap preview,
                          Consumer<TransferPolicy.DropTarget> onPickTarget,
                          Runnable onStash, Runnable onDismiss) {
        dismiss(false);
        if (onStash == null && (targets == null || targets.isEmpty())) {
            if (onDismiss != null) onDismiss.run();
            return;
        }
        this.dismissCallback = onDismiss;
        Context ctx = scene.getContext();
        LinearLayout card = createCard(ctx);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(12), dp(14), dp(10));
        if (preview != null && !preview.isRecycled()) {
            ImageView thumb = new ImageView(ctx);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setImageBitmap(preview);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(34), dp(34));
            tp.rightMargin = dp(10);
            header.addView(thumb, tp);
        }
        LinearLayout titleBox = new LinearLayout(ctx);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("选择目标窗口");
        title.setTextColor(INK);
        title.setTextSize(15f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(title);
        if (payload != null && !payload.summary.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText(payload.summary);
            sub.setTextColor(MUTED);
            sub.setTextSize(12f);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            titleBox.addView(sub);
        }
        header.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1f));
        if (onStash != null) {
            TextView stash = WorkbenchUi.text(ctx, "暂存", 14, WorkbenchUi.ON_ACCENT);
            stash.setGravity(Gravity.CENTER);
            stash.setContentDescription("放入跨窗暂存架");
            stash.setBackground(WorkbenchUi.touch(ctx, WorkbenchUi.ACCENT, 12));
            stash.setOnClickListener(v -> { dismiss(false); onStash.run(); });
            header.addView(stash, new LinearLayout.LayoutParams(dp(60), dp(40)));
        }
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        card.addView(divider(ctx), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(6), dp(6), dp(6), dp(6));
        for (TransferPolicy.DropTarget target : targets) {
            Drawable icon = iconProvider == null ? null : iconProvider.apply(target);
            String stateHint = target.kind == TransferPolicy.DropTarget.Kind.LIVE_WINDOW ? "运行中"
                    : target.kind == TransferPolicy.DropTarget.Kind.PAUSED_RAIL ? "侧栏已暂停 · 点击自动恢复"
                    : target.kind == TransferPolicy.DropTarget.Kind.LAZY_RAIL ? "侧栏未启动 · 点击自动打开"
                    : "Dock 快捷入口";
            View row = targetRow(ctx, target.label, stateHint, icon, () -> {
                dismiss(false);
                onPickTarget.accept(target);
            });
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        scroll.addView(list, new FrameLayout.LayoutParams(-1, -2));
        card.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));

        card.addView(divider(ctx), new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
        TextView cancel = new TextView(ctx);
        cancel.setText("取消");
        cancel.setTextColor(MUTED);
        cancel.setTextSize(13f);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(12), dp(10), dp(12), dp(10));
        cancel.setOnClickListener(v -> dismiss(true));
        card.addView(cancel, new LinearLayout.LayoutParams(-1, -2));

        presentCard(card, scene.getWidth() * 0.5f, scene.getHeight() * 0.5f, true);
    }

    private LinearLayout createCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(PAPER);
        bg.setCornerRadius(dp(26));
        bg.setStroke(Math.max(1, dp(1)), 0x44FFFFFF);
        card.setBackground(bg);
        card.setElevation(dp(15));
        card.setPadding(dp(4), dp(3), dp(4), dp(4));
        card.setClipToOutline(true);
        card.setClickable(true);
        return card;
    }

    private View actionRow(Context ctx, TransferPolicy.ActionOption option, Drawable icon, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        row.setMinimumHeight(dp(46));

        GradientDrawable rowBg = new GradientDrawable();
        rowBg.setColor(TILE);
        rowBg.setCornerRadius(Float.MAX_VALUE);
        row.setBackground(rowBg);

        if (icon != null) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(icon);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(24), dp(24));
            ip.rightMargin = dp(10);
            row.addView(iv, ip);
        } else {
            ImageView glyph = WorkbenchUi.icon(ctx,
                    option.kind == TransferPolicy.ActionOption.Kind.PASTE_TEXT
                            ? WorkbenchIcon.Kind.PASTE : WorkbenchIcon.Kind.SHARE, MINT);
            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(dp(24), dp(24));
            gp.rightMargin = dp(10);
            row.addView(glyph, gp);
        }

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(ctx);
        label.setText(option.label);
        label.setTextColor(INK);
        label.setTextSize(14f);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(label);

        if (!option.subtitle.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText(option.subtitle);
            sub.setTextColor(MUTED);
            sub.setTextSize(12f);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(sub);
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
        row.setOnClickListener(v -> onClick.run());

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(2), 0, dp(2));
        wrap.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return wrap;
    }

    private View targetRow(Context ctx, String labelText, String hintText, Drawable icon, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(9), dp(10), dp(9));
        row.setMinimumHeight(dp(48));

        GradientDrawable rowBg = new GradientDrawable();
        rowBg.setColor(TILE);
        rowBg.setCornerRadius(Float.MAX_VALUE);
        row.setBackground(rowBg);

        if (icon != null) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(icon);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(28), dp(28));
            ip.rightMargin = dp(10);
            row.addView(iv, ip);
        }
        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(ctx);
        label.setText(labelText);
        label.setTextColor(INK);
        label.setTextSize(14f);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(label);

        TextView hint = new TextView(ctx);
        hint.setText(hintText);
        hint.setTextColor(MUTED);
        hint.setTextSize(12f);
        hint.setSingleLine(true);
        hint.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(hint);

        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
        row.setOnClickListener(v -> onClick.run());

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(2), 0, dp(2));
        wrap.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return wrap;
    }

    private View divider(Context ctx) {
        View line = new View(ctx);
        line.setBackgroundColor(0x1417212b);
        return line;
    }

    @SuppressLint("RtlHardcoded")
    private void presentCard(LinearLayout card, float anchorX, float anchorY, boolean centered) {
        presentCard(card, anchorX, anchorY, centered, dp(296));
    }

    @SuppressLint("RtlHardcoded")
    private void presentCard(LinearLayout card, float anchorX, float anchorY, boolean centered, int preferredWidthPx) {
        int sceneW = Math.max(1, scene.getWidth());
        int sceneH = Math.max(1, scene.getHeight());
        int cardW = Math.min(preferredWidthPx, Math.max(1, sceneW - dp(24)));
        int maxH = Math.max(1, Math.min(sceneH - dp(24), dp(590)));

        card.measure(
                View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        int measuredH = Math.min(maxH, card.getMeasuredHeight());

        int left;
        int top;
        if (centered) {
            left = (sceneW - cardW) / 2;
            top = (sceneH - measuredH) / 2;
        } else {
            int margin = dp(12);
            left = Math.round(anchorX - cardW * 0.5f);
            top = Math.round(anchorY - measuredH - dp(18));
            if (top < margin) top = Math.round(anchorY + dp(18));
            left = Math.max(margin, Math.min(sceneW - cardW - margin, left));
            top = Math.max(margin, Math.min(sceneH - measuredH - margin, top));
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(cardW, measuredH);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.leftMargin = left;
        lp.topMargin = top;

        this.panel = card;
        backdrop.removeAllViews();
        backdrop.addView(card, lp);
        if (backdrop.getParent() != scene) {
            scene.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        }
        backdrop.bringToFront();

        card.setAlpha(0f);
        card.setPivotX(Math.max(0, Math.min(cardW, anchorX - left)));
        card.setPivotY(Math.max(0, Math.min(measuredH, anchorY - top)));
        card.setScaleX(.87f);
        card.setScaleY(.87f);
        card.animate()
                .alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(205L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private int dp(int v) {
        return Math.round(v * scene.getResources().getDisplayMetrics().density);
    }
}
