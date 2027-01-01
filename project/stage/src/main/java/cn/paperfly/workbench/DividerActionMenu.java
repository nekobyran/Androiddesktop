package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Streamlined Monochrome Silver anchored divider menu shared across Stage split,
 * Parallel (2/3/4 tiles), Hyper Ribbon, and Open Canvas.
 * - Top: symmetrical pair header with a labeled swap button.
 * - Middle: 2-column core cards (Sync Scroll with cyan highlight + Reset 50/50 or Split Layout).
 * - Bottom: compact 2-pill close bar on modes with top 3-dot handles, or symmetric 2-column
 *   pane action cards (Enlarge / Close) on One Step.
 */
final class DividerActionMenu {
    static final class Pane {
        final String name;
        final Drawable icon;
        final Runnable enlarge;
        final Runnable close;

        Pane(String name, Drawable icon, Runnable enlarge, Runnable close) {
            this.name = name;
            this.icon = icon;
            this.enlarge = enlarge;
            this.close = close;
        }
    }

    interface Callbacks {
        void swap();
        void toggleSync(PairSync action);
        void secondaryAction();
        default void restoreLayout() {}
    }

    private DividerActionMenu() {}

    static WorkbenchDialog create(Activity activity, View anchor, Pane first, Pane second,
                                  DividerActionSpec spec, Callbacks callbacks) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "双窗操作", null, 304).menuSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        Context c = dialog.getContext();

        // 1. Symmetrical Pair Swap Header: [App A] (⇄) [App B]
        LinearLayout pairHeader = new LinearLayout(c);
        pairHeader.setGravity(Gravity.CENTER_VERTICAL);
        pairHeader.setBackground(WorkbenchUi.groupCard(c, 14));
        pairHeader.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));

        pairHeader.addView(paneChip(c, first, false), new LinearLayout.LayoutParams(0, -2, 1f));

        FrameLayout swapBtn = new FrameLayout(c);
        swapBtn.setBackground(WorkbenchUi.touch(c, spec.canSwap ? WorkbenchUi.ACCENT : WorkbenchUi.TILE, 18));
        swapBtn.setEnabled(spec.canSwap);
        swapBtn.setAlpha(spec.canSwap ? 1f : 0.4f);
        swapBtn.setFocusable(spec.canSwap);
        swapBtn.setContentDescription(spec.swapLabel()+"，"+first.name+"与"+second.name);
        swapBtn.setTooltipText(spec.swapLabel());
        TextView label = WorkbenchUi.text(c, spec.swapLabel(), 13,
                spec.canSwap ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        label.setGravity(Gravity.CENTER);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        swapBtn.addView(label, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        if (spec.canSwap) {
            swapBtn.setOnClickListener(v -> dialog.runAfterDismiss(callbacks::swap));
        }
        LinearLayout.LayoutParams swapLp = new LinearLayout.LayoutParams(-2, dp(c, 40));
        swapLp.leftMargin = dp(c, 6);
        swapLp.rightMargin = dp(c, 6);
        pairHeader.addView(swapBtn, swapLp);

        pairHeader.addView(paneChip(c, second, true), new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(-1, -2);
        headLp.bottomMargin = dp(c, 10);
        dialog.body.addView(pairHeader, headLp);

        // Keep both opt-ins together. The layout action gets a full row on narrow screens.
        if (spec.canSyncScroll) {
            LinearLayout row = new LinearLayout(c);
            row.setBaselineAligned(false);
            row.addView(coreCard(c, WorkbenchIcon.Kind.SPLIT, "同步滑动",
                    spec.sync.scroll ? "已开启" : "同向同滚", spec.sync.scroll,
                    () -> dialog.runAfterDismiss(() -> callbacks.toggleSync(PairSync.SCROLL))),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            LinearLayout.LayoutParams tapLp = new LinearLayout.LayoutParams(0, -2, 1f);
            tapLp.leftMargin = dp(c, 8);
            row.addView(coreCard(c, WorkbenchIcon.Kind.TAP, "同步点击",
                    spec.sync.tap ? "已开启" : "点击对应位置", spec.sync.tap,
                    () -> dialog.runAfterDismiss(() -> callbacks.toggleSync(PairSync.TAP))), tapLp);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(c, 8);
            dialog.body.addView(row, lp);
        }
        if (spec.hasSecondaryCard) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(c, 10);
            dialog.body.addView(coreCard(c,
                    spec.compactRelationshipOnly ? WorkbenchIcon.Kind.SPLIT : WorkbenchIcon.Kind.LAYOUT_GRID,
                    spec.secondaryCardTitle, spec.secondaryCardSubtitle, false,
                    () -> dialog.runAfterDismiss(callbacks::secondaryAction)), lp);
        }

        // If currently in Stage split temporary enlarge, show prominent restore bar first.
        if (spec.enlarged && !spec.compactRelationshipOnly) {
            dialog.row(WorkbenchIcon.Kind.COLLAPSE, "回到原布局", "恢复分屏比例和焦点",
                    false, false, callbacks::restoreLayout);
        }

        // 3. Bottom section: compact close pair (when windows have top dots) OR symmetric dual pane cards (One Step)
        if (spec.hasPaneMenus()) {
            View hairline = new View(c);
            hairline.setBackgroundColor(WorkbenchUi.LINE);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(c, 1)));
            lineLp.bottomMargin = dp(c, 9);
            dialog.body.addView(hairline, lineLp);

            LinearLayout closeRow = new LinearLayout(c);
            closeRow.setBaselineAligned(false);
            closeRow.addView(closePill(dialog, first), new LinearLayout.LayoutParams(0, dp(c, 38), 1f));
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, dp(c, 38), 1f);
            rightLp.leftMargin = dp(c, 8);
            closeRow.addView(closePill(dialog, second), rightLp);
            dialog.body.addView(closeRow);
        } else {
            LinearLayout paneRow = new LinearLayout(c);
            paneRow.setBaselineAligned(false);
            paneRow.addView(paneCard(dialog, first, spec.firstPositionLabel(), spec.enlarged),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -2, 1f);
            rightLp.leftMargin = dp(c, 8);
            paneRow.addView(paneCard(dialog, second, spec.secondPositionLabel(), spec.enlarged), rightLp);
            dialog.body.addView(paneRow);
        }
        if (!spec.compactRelationshipOnly) {
            String hint = DividerActionSpec.supportsDoubleTapSwap(spec.mode)
                    ? "双击分隔条" + spec.swapLabel() + " · 拖动调比例" : "拖动调比例";
            if (spec.showReturnToRailHint) hint += "\n长按 Dock 图标可移出分屏组";
            TextView tip = WorkbenchUi.text(c, hint, 12, WorkbenchUi.MUTED);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(0, dp(c, 8), 0, 0);
            dialog.body.addView(tip, new LinearLayout.LayoutParams(-1, -2));
        }
        return dialog;
    }

    private static LinearLayout paneChip(Context c, Pane pane, boolean alignEnd) {
        LinearLayout box = new LinearLayout(c);
        box.setGravity(Gravity.CENTER_VERTICAL | (alignEnd ? Gravity.END : Gravity.START));
        ImageView icon = new ImageView(c);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        StageDock.bindIcon(icon, pane.icon);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        TextView name = WorkbenchUi.text(c, pane.name, 13, WorkbenchUi.INK);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setGravity(alignEnd ? Gravity.END : Gravity.START);

        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (alignEnd) {
            nameLp.rightMargin = dp(c, 7);
            box.addView(name, nameLp);
            box.addView(icon, new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24)));
        } else {
            nameLp.leftMargin = dp(c, 7);
            box.addView(icon, new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24)));
            box.addView(name, nameLp);
        }
        return box;
    }

    private static LinearLayout coreCard(Context c, WorkbenchIcon.Kind icon, String title,
                                         String subtitle, boolean cyanActive, Runnable onClick) {
        LinearLayout card = new LinearLayout(c);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(c, 11), dp(c, 10), dp(c, 11), dp(c, 10));
        card.setFocusable(true);
        card.setBackground(WorkbenchUi.touchBorder(c,
                cyanActive ? 0x2662ebcd : WorkbenchUi.TILE,
                cyanActive ? 0x8862ebcd : WorkbenchUi.LINE, 13));
        int fg = cyanActive ? StageScrollLink.HIGHLIGHT : WorkbenchUi.INK;
        card.addView(WorkbenchUi.icon(c, icon, cyanActive ? StageScrollLink.HIGHLIGHT : WorkbenchUi.ACCENT),
                new LinearLayout.LayoutParams(dp(c, 17), dp(c, 17)));
        LinearLayout words = WorkbenchUi.column(c);
        TextView t = WorkbenchUi.text(c, title, 12, fg);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setMaxLines(1);
        words.addView(t);
        TextView s = WorkbenchUi.text(c, subtitle, 10, cyanActive ? 0xd062ebcd : WorkbenchUi.MUTED);
        s.setMaxLines(1);
        s.setPadding(0, dp(c, 2), 0, 0);
        words.addView(s);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(0, -2, 1f);
        wLp.leftMargin = dp(c, 8);
        card.addView(words, wLp);
        card.setContentDescription(title + "，" + subtitle);
        card.setOnClickListener(v -> onClick.run());
        return card;
    }

    private static LinearLayout closePill(WorkbenchDialog dialog, Pane pane) {
        Context c = dialog.getContext();
        LinearLayout pill = new LinearLayout(c);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(c, 8), 0, dp(c, 8), 0);
        pill.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.DANGER_SURFACE, 0x38ff8a80, 11));
        pill.setFocusable(true);
        pill.setContentDescription("关闭 " + pane.name);
        pill.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.CLOSE, WorkbenchUi.DANGER),
                new LinearLayout.LayoutParams(dp(c, 13), dp(c, 13)));
        TextView label = WorkbenchUi.text(c, "关闭 " + pane.name, 12, WorkbenchUi.DANGER);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(c, 5);
        pill.addView(label, lp);
        pill.setOnClickListener(v -> dialog.runAfterDismiss(pane.close));
        return pill;
    }

    private static LinearLayout paneCard(WorkbenchDialog dialog, Pane pane, String posLabel, boolean enlarged) {
        Context c = dialog.getContext();
        LinearLayout card = WorkbenchUi.column(c);
        card.setBackground(WorkbenchUi.groupCard(c, 13));
        card.setPadding(dp(c, 9), dp(c, 8), dp(c, 9), dp(c, 8));

        TextView head = WorkbenchUi.text(c, posLabel + " · " + pane.name, 11, WorkbenchUi.MUTED);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.setMaxLines(1);
        head.setEllipsize(TextUtils.TruncateAt.END);
        head.setPadding(dp(c, 2), 0, dp(c, 2), dp(c, 7));
        card.addView(head);

        LinearLayout btnRow = new LinearLayout(c);
        btnRow.setBaselineAligned(false);
        if (!enlarged && pane.enlarge != null) {
            btnRow.addView(miniIconButton(dialog, WorkbenchIcon.Kind.FULLSCREEN, "临时放大 " + pane.name,
                    false, pane.enlarge), new LinearLayout.LayoutParams(0, dp(c, 34), 1f));
        }
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(c, 34), 1f);
        if (btnRow.getChildCount() > 0) cLp.leftMargin = dp(c, 5);
        btnRow.addView(miniIconButton(dialog, WorkbenchIcon.Kind.CLOSE, "关闭 " + pane.name,
                true, pane.close), cLp);

        card.addView(btnRow, new LinearLayout.LayoutParams(-1, -2));
        return card;
    }

    private static FrameLayout miniIconButton(WorkbenchDialog dialog, WorkbenchIcon.Kind kind,
                                              String desc, boolean danger, Runnable action) {
        Context c = dialog.getContext();
        FrameLayout btn = new FrameLayout(c);
        btn.setBackground(WorkbenchUi.touch(c, danger ? WorkbenchUi.DANGER_SURFACE : WorkbenchUi.TILE, 9));
        btn.setFocusable(true);
        btn.setContentDescription(desc);
        btn.setTooltipText(desc);
        btn.addView(WorkbenchUi.icon(c, kind, danger ? WorkbenchUi.DANGER : WorkbenchUi.INK),
                new FrameLayout.LayoutParams(dp(c, 16), dp(c, 16), Gravity.CENTER));
        btn.setOnClickListener(v -> dialog.runAfterDismiss(action));
        return btn;
    }

    private static int dp(Context c, float value) {
        return WorkbenchUi.dp(c, value);
    }
}
