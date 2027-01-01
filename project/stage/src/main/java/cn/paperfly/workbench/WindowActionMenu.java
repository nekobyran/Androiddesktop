package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import cn.paperfly.workbench.model.AppDisplayProfile;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.List;

/**
 * Unified anchored single-window action menu shared across Stage split, Parallel, Hyper Ribbon,
 * Open Canvas, and Spatial Canvas modes.
 */
final class WindowActionMenu {
    private static final int MENU_WIDTH_DP = 300;
    private static final int CARD_RADIUS_DP = 15;
    private static final int DANGER_STROKE = 0x38ff8a80;

    interface Callbacks {
        default void toggleDirectedSwitch() {}
        default void detachPane() {}
        default void toggleEnlarge() {}
        default boolean requiresNativeCanvas() { return false; }
        default AppDisplayProfile.Mode displayMode() { return AppDisplayProfile.Mode.AUTO; }
        default void setDisplayMode(AppDisplayProfile.Mode mode) {}
        default void adjustSlice() {}
        default void toggleSlice() {}
        default void togglePin() {}
        default void openOnPhysical() {}
        default void setHyperWidth(float fraction) {}
        default void moveHyper(int delta) {}
        default void addAppRight() {}
        default void openCanvasOverview() {}
        default void swapWithNeighbor() {}
        default void replaceTile() {}
        default void switchLayout() {}
        default void toggleSync(PairSync action) {}
        default void returnToStage() {}
        void closeWindow();
    }

    static final class HyperOptions {
        final float currentWidthFrac;
        final boolean landscape;
        final int count;
        final boolean compactPortrait;
        final boolean vertical;
        final boolean canMoveLeft;
        final boolean canMoveRight;

        HyperOptions(float currentWidthFrac, boolean landscape, int count, boolean compactPortrait,
                     boolean canMoveLeft, boolean canMoveRight) {
            this(currentWidthFrac, landscape, count, compactPortrait, false, canMoveLeft, canMoveRight);
        }

        HyperOptions(float currentWidthFrac, boolean landscape, int count, boolean compactPortrait,
                     boolean vertical, boolean canMoveLeft, boolean canMoveRight) {
            this.currentWidthFrac = currentWidthFrac;
            this.landscape = landscape;
            this.count = count;
            this.compactPortrait = compactPortrait;
            this.vertical = vertical;
            this.canMoveLeft = canMoveLeft;
            this.canMoveRight = canMoveRight;
        }
    }

    private WindowActionMenu() {}

    static WorkbenchDialog create(Activity activity, View anchor, String appName, Drawable appIcon,
                                  WindowActionSpec spec, HyperOptions hyper, Callbacks callbacks) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, appName, null, MENU_WIDTH_DP).menuSurface();
        if (anchor != null) dialog.anchoredBelowCentered(anchor);
        Context c = dialog.getContext();

        // 1. Clean identity header: app icon + title + optional non-redundant status badge
        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(c, 4), dp(c, 1), dp(c, 4), dp(c, 10));

        ImageView iconView = new ImageView(c);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        StageDock.bindIcon(iconView, appIcon);
        iconView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(iconView, new LinearLayout.LayoutParams(dp(c, 26), dp(c, 26)));

        TextView title = WorkbenchUi.text(c, appName, 14.5f, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        titleLp.leftMargin = dp(c, 9);
        titleLp.rightMargin = dp(c, 6);
        header.addView(title, titleLp);

        if (spec.statusBadge != null) {
            TextView badge = WorkbenchUi.text(c, spec.statusBadge, 10.5f,
                    spec.statusHighlighted ? WorkbenchUi.SUCCESS : WorkbenchUi.MUTED_READABLE);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badge.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
            badge.setBackground(WorkbenchUi.shape(c,
                    spec.statusHighlighted ? WorkbenchUi.STATUS_ON_BG : WorkbenchUi.STATUS_OFF_BG, 99));
            header.addView(badge);
        }
        dialog.body.addView(header);

        // Keep the ratios above the quick actions, even in a short landscape viewport.
        if (spec.showWindowAdaptation(callbacks.requiresNativeCanvas())) {
            addAspectChoices(dialog, callbacks);
        }

        // 2. Hero quick action strip (2-4 equal-width Monochrome Silver glass tiles)
        if (!spec.quickItems.isEmpty()) {
            LinearLayout strip = new LinearLayout(c);
            strip.setBaselineAligned(false);
            for (int i = 0; i < spec.quickItems.size(); i++) {
                WindowActionSpec.QuickItem item = spec.quickItems.get(i);
                LinearLayout tile = WorkbenchUi.column(c);
                tile.setGravity(Gravity.CENTER);
                tile.setPadding(dp(c, 4), dp(c, 10), dp(c, 4), dp(c, 9));
                tile.setFocusable(true);
                tile.setSelected(item.active);
                tile.setContentDescription(item.command == WindowActionSpec.QuickCommand.ADD_APP
                        ? (hyper != null && hyper.vertical ? "下方添加应用" : "右侧添加应用")
                        : item.command == WindowActionSpec.QuickCommand.REPLACE_APP ? "替换当前应用" : item.label);
                tile.setBackground(WorkbenchUi.touchBorder(c,
                        item.active ? WorkbenchUi.ACCENT : WorkbenchUi.TILE,
                        item.active ? 0x66ffffff : WorkbenchUi.LINE, 13));
                int fg = item.active ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK;
                tile.addView(WorkbenchUi.icon(c, iconForQuick(item.command), fg),
                        new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18)));
                TextView lbl = WorkbenchUi.text(c, item.label, 11.5f, fg);
                lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                lbl.setGravity(Gravity.CENTER);
                lbl.setMaxLines(2);
                lbl.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(-1, -2);
                lblLp.topMargin = dp(c, 5);
                tile.addView(lbl, lblLp);
                tile.setOnClickListener(v -> dialog.runAfterDismiss(() -> runQuick(item.command, callbacks)));
                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (i > 0) cellLp.leftMargin = dp(c, 6);
                strip.addView(tile, cellLp);
            }
            LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(-1, -2);
            stripLp.bottomMargin = dp(c, 8);
            dialog.body.addView(strip, stripLp);
        }

        // 3. Hyper Ribbon unified layout card: size segmented track + inline reorder controls
        if (spec.showHyperWidthTiers && hyper != null) {
            addHyperLayoutCard(dialog, hyper, callbacks);
        }

        // 4. Compact grouped action card
        LinearLayout actionCard = createGroupCard(c);
        for (WindowActionSpec.QuickItem item : spec.quickItems) {
            if (item.command == WindowActionSpec.QuickCommand.RESTORE_SLICE) {
                addCompactRow(dialog, actionCard, WorkbenchIcon.Kind.CROP_CAPTURE,
                        "调整裁切范围", null, true, callbacks::adjustSlice);
            }
        }
        if (spec.mode == WorkspaceMode.STAGE) {
            addCompactRow(dialog, actionCard, WorkbenchIcon.Kind.SIDEBAR, "移出分屏", "保留在应用栏", false, callbacks::detachPane);
        }
        if (spec.showOpenCanvasOverview) {
            addCompactRow(dialog, actionCard, WorkbenchIcon.Kind.OPEN_CANVAS, "全景总览", "四指捏合", false, callbacks::openCanvasOverview);
        }
        if (spec.showSwapWithNeighbor) {
            addCompactRow(dialog, actionCard, WorkbenchIcon.Kind.SWITCH_MODE, "与邻窗交换位置", null, false, callbacks::swapWithNeighbor);
        }
        if (spec.showReplaceTile) {
            addCompactRow(dialog, actionCard, WorkbenchIcon.Kind.APPS, "替换当前应用", null, false, callbacks::replaceTile);
        }
        if (spec.showSwitchLayout) {
            addCompactRow(dialog, actionCard, WorkbenchIcon.Kind.LAYOUT_GRID,
                    spec.showOpenCanvasOverview ? "全景排布" : "切换多窗布局",
                    spec.showOpenCanvasOverview ? "三窗同屏" : null, true, callbacks::switchLayout);
        }
        if (spec.showSyncScroll) {
            addCompactSwitchRow(dialog, actionCard, WorkbenchIcon.Kind.SPLIT, "同步滑动",
                    spec.sync.scroll, () -> callbacks.toggleSync(PairSync.SCROLL));
            addCompactSwitchRow(dialog, actionCard, WorkbenchIcon.Kind.TAP, "同步点击",
                    spec.sync.tap, () -> callbacks.toggleSync(PairSync.TAP));
        }
        if (spec.showReturnToStage) {
            addCompactRow(dialog, actionCard, WorkbenchIcon.Kind.SIDEBAR, "切回台前调度", null, false, callbacks::returnToStage);
        }
        if (actionCard.getChildCount() > 0) {
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
            cardLp.bottomMargin = dp(c, 8);
            dialog.body.addView(actionCard, cardLp);
        }

        // 5. Distinct compact danger pill for closing the window
        dialog.body.addView(createClosePill(dialog, callbacks::closeWindow), new LinearLayout.LayoutParams(-1, -2));
        return dialog;
    }

    /** The Dock uses declaration order and full titles. The spatial menu groups fixed ratios together. */
    enum AspectOption {
        AUTO(AppDisplayProfile.Mode.AUTO, "自动", R.string.window_mode_auto),
        PORTRAIT(AppDisplayProfile.Mode.PORTRAIT, "9:16", R.string.window_mode_portrait),
        MODERATE(AppDisplayProfile.Mode.MODERATE, "3:4", R.string.window_mode_moderate),
        LANDSCAPE(AppDisplayProfile.Mode.LANDSCAPE, "16:9", R.string.window_mode_landscape),
        FILL(AppDisplayProfile.Mode.FILL, "铺满", R.string.window_mode_fill);

        final AppDisplayProfile.Mode mode;
        final String label;
        final int titleRes;

        AspectOption(AppDisplayProfile.Mode mode, String label, int titleRes) {
            this.mode = mode;
            this.label = label;
            this.titleRes = titleRes;
        }

        boolean fixedRatio() {
            return this != AUTO && this != FILL;
        }

        boolean selected(AppDisplayProfile.Mode current) {
            return current == mode;
        }
    }

    private static void addAspectChoices(WorkbenchDialog dialog, Callbacks callbacks) {
        Context c = dialog.getContext();
        LinearLayout modes = new LinearLayout(c);
        LinearLayout ratios = new LinearLayout(c);
        modes.setBaselineAligned(false);
        ratios.setBaselineAligned(false);
        TextView heading = WorkbenchUi.text(c, c.getString(R.string.window_adapt_title), 12, WorkbenchUi.MUTED_READABLE);
        heading.setGravity(Gravity.CENTER);
        heading.setAccessibilityHeading(true);
        modes.setGravity(Gravity.CENTER_VERTICAL);
        modes.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));

        // Three columns keep every target wide enough even on the minimum 240dp panel.
        AppDisplayProfile.Mode current = callbacks.displayMode();
        for (AspectOption option : AspectOption.values()) {
            LinearLayout row = option.fixedRatio() ? ratios : modes;
            boolean selected = option.selected(current);
            TextView cell = WorkbenchUi.text(c, option.label, 13, selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK);
            cell.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            cell.setGravity(Gravity.CENTER);
            cell.setMinimumHeight(dp(c, 48));
            cell.setFocusable(true);
            cell.setSelected(selected);
            cell.setContentDescription(c.getString(option.titleRes));
            cell.setBackground(WorkbenchUi.touchBorder(c, selected ? WorkbenchUi.ACCENT : WorkbenchUi.TILE,
                    selected ? 0x66ffffff : WorkbenchUi.LINE, 11));
            cell.setOnClickListener(v -> dialog.runAfterDismiss(() -> callbacks.setDisplayMode(option.mode)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (row.getChildCount() > 0) lp.leftMargin = dp(c, 6);
            row.addView(cell, lp);
        }
        dialog.body.addView(modes, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(c, 5), 0, dp(c, 8));
        dialog.body.addView(ratios, lp);
    }

    private static void addHyperLayoutCard(WorkbenchDialog dialog, HyperOptions hyper, Callbacks callbacks) {
        Context c = dialog.getContext();
        LinearLayout card = createGroupCard(c);
        card.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 10));

        // Header line: "窗口宽度"/"窗口高度" on the left + inline move pills on the right
        LinearLayout headerRow = new LinearLayout(c);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setMinimumHeight(dp(c, 36));
        TextView heading = WorkbenchUi.text(c, hyper.vertical ? "窗口高度" : "窗口宽度", 11.5f, WorkbenchUi.MUTED_READABLE);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(dp(c, 2), 0, 0, 0);
        headerRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));

        if (hyper.canMoveLeft || hyper.canMoveRight) {
            LinearLayout moveGroup = new LinearLayout(c);
            moveGroup.setGravity(Gravity.CENTER_VERTICAL);
            moveGroup.addView(inlineMovePill(dialog, WorkbenchIcon.Kind.BACK, hyper.vertical ? "上移" : "左移", true,
                    hyper.canMoveLeft, () -> callbacks.moveHyper(-1)));
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(-2, -2);
            rightLp.leftMargin = dp(c, 4);
            moveGroup.addView(inlineMovePill(dialog, WorkbenchIcon.Kind.NEXT, hyper.vertical ? "下移" : "右移", false,
                    hyper.canMoveRight, () -> callbacks.moveHyper(1)), rightLp);
            headerRow.addView(moveGroup, new LinearLayout.LayoutParams(-2, -2));
        }
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(-1, -2);
        headLp.bottomMargin = dp(c, 4);
        card.addView(headerRow, headLp);

        // Segmented track with visual proportion indicator bars
        LinearLayout track = new LinearLayout(c);
        track.setBaselineAligned(false);
        track.setBackground(WorkbenchUi.segmentedTrack(c, 11));
        int pad = dp(c, 3);
        track.setPadding(pad, pad, pad, pad);

        HyperRibbonSession.WidthTier snapped = HyperRibbonSession.snapTier(
                hyper.currentWidthFrac, hyper.landscape, hyper.count, hyper.compactPortrait, hyper.vertical);
        List<HyperRibbonSession.WidthTier> tiers = HyperRibbonSession.widthTiers(
                hyper.landscape, hyper.count, hyper.compactPortrait, hyper.vertical);
        for (int i = 0; i < tiers.size(); i++) {
            HyperRibbonSession.WidthTier tier = tiers.get(i);
            boolean active = tier == snapped;
            LinearLayout cell = WorkbenchUi.column(c);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(dp(c, 2), dp(c, 7), dp(c, 2), dp(c, 6));
            cell.setBackground(active
                    ? WorkbenchUi.touch(c, WorkbenchUi.ACCENT, 8.5f)
                    : WorkbenchUi.touch(c, 0, 8.5f));
            cell.setFocusable(true);
            cell.setSelected(active);
            cell.setContentDescription(tier.label + " " + tier.percentText);

            // Mini visual proportion bar
            cell.addView(widthIndicatorBar(c, tier.fraction, active),
                    new LinearLayout.LayoutParams(dp(c, 24), dp(c, 3)));

            TextView t = WorkbenchUi.text(c, tier.label, 11.5f, active ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            t.setGravity(Gravity.CENTER);
            t.setMaxLines(1);
            t.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-2, -2);
            tLp.topMargin = dp(c, 5);
            cell.addView(t, tLp);

            TextView pct = WorkbenchUi.text(c, tier.percentText, 10, active ? 0xb3121418 : WorkbenchUi.MUTED);
            pct.setGravity(Gravity.CENTER);
            pct.setMaxLines(1);
            pct.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-2, -2);
            pLp.topMargin = dp(c, 1);
            cell.addView(pct, pLp);

            cell.setOnClickListener(v -> dialog.runAfterDismiss(() -> callbacks.setHyperWidth(tier.fraction)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = dp(c, 2);
            track.addView(cell, lp);
        }
        card.addView(track, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
        cardLp.bottomMargin = dp(c, 8);
        dialog.body.addView(card, cardLp);
    }

    private static FrameLayout widthIndicatorBar(Context c, float fraction, boolean active) {
        FrameLayout bar = new FrameLayout(c);
        bar.setBackground(WorkbenchUi.shape(c, active ? 0x26121418 : 0x22ffffff, 99));
        bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        float ratio = Math.max(0.28f, Math.min(1f, fraction));
        int fillWidth = Math.max(dp(c, 6), Math.round(dp(c, 24) * ratio));
        View fill = new View(c);
        fill.setBackground(WorkbenchUi.shape(c, active ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED_READABLE, 99));
        bar.addView(fill, new FrameLayout.LayoutParams(fillWidth, -1, Gravity.CENTER_HORIZONTAL));
        return bar;
    }

    private static FrameLayout inlineMovePill(WorkbenchDialog dialog, WorkbenchIcon.Kind icon,
                                              String label, boolean iconFirst, boolean enabled,
                                              Runnable action) {
        Context c = dialog.getContext();
        // Expand hit target vertically to 44dp while keeping the inner pill visually compact.
        FrameLayout hitBox = new FrameLayout(c);
        hitBox.setMinimumHeight(dp(c, 44));
        hitBox.setPadding(0, dp(c, 6), 0, dp(c, 6));
        hitBox.setEnabled(enabled);
        hitBox.setFocusable(enabled);
        hitBox.setContentDescription(label + "一位");

        LinearLayout pill = new LinearLayout(c);
        pill.setGravity(Gravity.CENTER);
        pill.setMinimumHeight(dp(c, 28));
        pill.setPadding(dp(c, 9), dp(c, 4), dp(c, 9), dp(c, 4));
        pill.setBackground(enabled
                ? WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.LINE, 8)
                : WorkbenchUi.shape(c, 0x0cffffff, 8));
        pill.setAlpha(enabled ? 1f : 0.34f);
        pill.setDuplicateParentStateEnabled(true);

        ImageView iconView = WorkbenchUi.icon(c, icon, WorkbenchUi.INK);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(c, 12), dp(c, 12));
        TextView textView = WorkbenchUi.text(c, label, 11, WorkbenchUi.INK);
        textView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textView.setMaxLines(1);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(-2, -2);
        if (iconFirst) {
            textLp.leftMargin = dp(c, 3);
            pill.addView(iconView, iconLp);
            pill.addView(textView, textLp);
        } else {
            iconLp.leftMargin = dp(c, 3);
            pill.addView(textView, textLp);
            pill.addView(iconView, iconLp);
        }
        hitBox.addView(pill, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        if (enabled) {
            hitBox.setOnClickListener(v -> dialog.runAfterDismiss(action));
        }
        return hitBox;
    }

    private static LinearLayout createGroupCard(Context c) {
        LinearLayout card = WorkbenchUi.column(c);
        GradientDrawable bg = WorkbenchUi.shape(c, WorkbenchUi.GROUP_CARD, CARD_RADIUS_DP);
        bg.setStroke(Math.max(1, dp(c, 0.75f)), WorkbenchUi.LINE);
        card.setBackground(bg);
        card.setClipToOutline(true);
        return card;
    }

    private static void addCardDividerIfNeeded(Context c, LinearLayout card) {
        if (card.getChildCount() == 0) return;
        View line = new View(c);
        line.setBackgroundColor(WorkbenchUi.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(c, 0.65f)));
        lp.setMargins(dp(c, 40), 0, dp(c, 12), 0);
        card.addView(line, lp);
    }

    private static void addCompactRow(WorkbenchDialog dialog, LinearLayout card,
                                      WorkbenchIcon.Kind icon, String label, String trailingHint,
                                      boolean arrow, Runnable action) {
        Context c = dialog.getContext();
        addCardDividerIfNeeded(c, card);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, 44));
        row.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        row.setBackground(WorkbenchUi.touch(c, 0, 10));
        row.setFocusable(true);
        row.addView(WorkbenchUi.icon(c, icon, WorkbenchUi.ACCENT),
                new LinearLayout.LayoutParams(dp(c, 17), dp(c, 17)));

        TextView title = WorkbenchUi.text(c, label, 13.5f, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        titleLp.leftMargin = dp(c, 11);
        row.addView(title, titleLp);

        if (trailingHint != null && !trailingHint.isEmpty()) {
            TextView hint = WorkbenchUi.text(c, trailingHint, 10.5f, WorkbenchUi.MUTED);
            hint.setPadding(dp(c, 7), dp(c, 2), dp(c, 7), dp(c, 2));
            hint.setBackground(WorkbenchUi.shape(c, 0x14ffffff, 99));
            LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-2, -2);
            hintLp.leftMargin = dp(c, 8);
            row.addView(hint, hintLp);
        }
        if (arrow) {
            LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(dp(c, 15), dp(c, 15));
            arrowLp.leftMargin = dp(c, 6);
            row.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.NEXT, WorkbenchUi.MUTED), arrowLp);
        }
        row.setOnClickListener(v -> dialog.runAfterDismiss(action));
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void addCompactSwitchRow(WorkbenchDialog dialog, LinearLayout card,
                                            WorkbenchIcon.Kind icon, String label,
                                            boolean checked, Runnable action) {
        Context c = dialog.getContext();
        addCardDividerIfNeeded(c, card);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, 44));
        row.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8));
        row.setBackground(WorkbenchUi.touch(c, 0, 10));
        row.setFocusable(true);
        row.addView(WorkbenchUi.icon(c, icon, WorkbenchUi.ACCENT),
                new LinearLayout.LayoutParams(dp(c, 17), dp(c, 17)));

        TextView title = WorkbenchUi.text(c, label, 13.5f, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        titleLp.leftMargin = dp(c, 11);
        row.addView(title, titleLp);

        Switch toggle = new Switch(c);
        toggle.setShowText(false);
        toggle.setContentDescription(label);
        toggle.setChecked(checked);
        WorkbenchUi.styleSwitch(toggle);
        LinearLayout.LayoutParams switchLp = new LinearLayout.LayoutParams(-2, -2);
        switchLp.leftMargin = dp(c, 10);
        row.addView(toggle, switchLp);

        row.setOnClickListener(v -> {
            if (toggle.isEnabled()) toggle.performClick();
        });
        toggle.setOnCheckedChangeListener((buttonView, isChecked) -> dialog.runAfterDismiss(action));
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private static LinearLayout createClosePill(WorkbenchDialog dialog, Runnable onClose) {
        Context c = dialog.getContext();
        LinearLayout pill = new LinearLayout(c);
        pill.setGravity(Gravity.CENTER);
        pill.setMinimumHeight(dp(c, 42));
        pill.setPadding(dp(c, 12), dp(c, 9), dp(c, 12), dp(c, 9));
        pill.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.DANGER_SURFACE, DANGER_STROKE, 13));
        pill.setFocusable(true);
        pill.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.CLOSE, WorkbenchUi.DANGER),
                new LinearLayout.LayoutParams(dp(c, 16), dp(c, 16)));
        TextView label = WorkbenchUi.text(c, "关闭此窗口", 13.5f, WorkbenchUi.DANGER);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(c, 7);
        pill.addView(label, lp);
        pill.setOnClickListener(v -> dialog.runAfterDismiss(onClose));
        return pill;
    }

    private static WorkbenchIcon.Kind iconForQuick(WindowActionSpec.QuickCommand cmd) {
        switch (cmd) {
            case DIRECTED_SWITCH: return WorkbenchIcon.Kind.SWITCH_MODE;
            case ENLARGE: return WorkbenchIcon.Kind.FULLSCREEN;
            case RESTORE_LAYOUT: return WorkbenchIcon.Kind.COLLAPSE;
            case SLICE: return WorkbenchIcon.Kind.CROP_CAPTURE;
            case RESTORE_SLICE: return WorkbenchIcon.Kind.COLLAPSE;
            case REPLACE_APP: return WorkbenchIcon.Kind.APPS;
            case ADD_APP: return WorkbenchIcon.Kind.PLUS;
            case PIN: return WorkbenchIcon.Kind.PIN;
            case OPEN_ON_PHYSICAL:
            default: return WorkbenchIcon.Kind.PHYSICAL_SCREEN;
        }
    }

    private static void runQuick(WindowActionSpec.QuickCommand cmd, Callbacks callbacks) {
        switch (cmd) {
            case DIRECTED_SWITCH:
                callbacks.toggleDirectedSwitch();
                break;
            case ENLARGE:
            case RESTORE_LAYOUT:
                callbacks.toggleEnlarge();
                break;
            case SLICE:
            case RESTORE_SLICE:
                callbacks.toggleSlice();
                break;
            case REPLACE_APP:
                callbacks.replaceTile();
                break;
            case ADD_APP:
                callbacks.addAppRight();
                break;
            case PIN:
                callbacks.togglePin();
                break;
            case OPEN_ON_PHYSICAL:
                callbacks.openOnPhysical();
                break;
        }
    }

    private static int dp(Context c, float value) {
        return WorkbenchUi.dp(c, value);
    }
}
