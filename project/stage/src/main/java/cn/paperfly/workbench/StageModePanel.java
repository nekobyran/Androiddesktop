package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Unified mode picker panel with inline startup default-mode configuration. */
final class StageModePanel {
    private StageModePanel() {}

    static WorkbenchIcon.Kind iconFor(WorkspaceMode mode) {
        if (mode == null) return WorkbenchIcon.Kind.SIDEBAR;
        switch (mode) {
            case PARALLEL: return WorkbenchIcon.Kind.MULTITASK;
            case WORKBENCH_WINDOWS: return WorkbenchIcon.Kind.FREEFORM_WINDOWS;
            case OPEN_CANVAS: return WorkbenchIcon.Kind.OPEN_CANVAS;
            case ONE_STEP: return WorkbenchIcon.Kind.ONE_STEP;
            case SPATIAL_CANVAS: return WorkbenchIcon.Kind.SPATIAL_CANVAS;
            case PC_DESKTOP: return WorkbenchIcon.Kind.PC_DESKTOP;
            case STAGE:
            default: return WorkbenchIcon.Kind.SIDEBAR;
        }
    }

    static WorkbenchDialog create(Activity activity, View anchor, WorkspaceMode currentMode,
                                  Consumer<WorkspaceMode> onSelect) {
        return create(activity, anchor, currentMode, null, onSelect, null, null);
    }

    static WorkbenchDialog create(Activity activity, View anchor, WorkspaceMode currentMode,
                                  WorkspaceMode defaultMode,
                                  Consumer<WorkspaceMode> onSelect,
                                  Consumer<WorkspaceMode> onDefaultModeChanged,
                                  Runnable onBack) {
        WorkspaceMode active = WorkspaceModeSpec.resolveAvailable(currentMode);
        WorkspaceModeSpec activeSpec = WorkspaceModeSpec.of(active);
        WorkspaceMode[] chosenDefault = { WorkspaceModeSpec.resolveAvailableOrNull(defaultMode) };
        WorkspaceMode[] lastPinned = { chosenDefault[0] != null ? chosenDefault[0] : active };

        WorkbenchDialog dialog = new WorkbenchDialog(activity, "切换工作台模式",
                "切换时保留所有运行中的应用，不重启窗口", 396);
        if (onBack != null) {
            dialog.panelSurface().backAction("主菜单", onBack);
        } else {
            dialog.menuSurface();
        }
        if (anchor != null) dialog.anchoredTo(anchor);
        Context c = dialog.getContext();

        // Top startup-default policy bar
        LinearLayout policyBar = new LinearLayout(c);
        policyBar.setOrientation(LinearLayout.HORIZONTAL);
        policyBar.setGravity(Gravity.CENTER_VERTICAL);
        policyBar.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 10));
        policyBar.setBackground(WorkbenchUi.touchBorder(c, 0x10ffffff, WorkbenchUi.LINE, 14));

        LinearLayout policyLeft = WorkbenchUi.column(c);
        TextView policyKicker = WorkbenchUi.text(c, "进入工作台启动方式", 11, WorkbenchUi.MUTED);
        policyLeft.addView(policyKicker);

        TextView policyValue = WorkbenchUi.text(c, "", 13, WorkbenchUi.INK);
        policyValue.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        policyValue.setMaxLines(1);
        policyValue.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-1, -2);
        valLp.topMargin = WorkbenchUi.dp(c, 2);
        policyLeft.addView(policyValue, valLp);

        TextView backDefaultBtn = WorkbenchUi.text(c, "回到默认", 12, WorkbenchUi.SCOPE_INK);
        backDefaultBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        backDefaultBtn.setGravity(Gravity.CENTER);
        backDefaultBtn.setMinimumHeight(WorkbenchUi.dp(c, 36));
        backDefaultBtn.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 6));
        backDefaultBtn.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.SCOPE_BG, 0x4d7bc9f0, 99));
        backDefaultBtn.setFocusable(true);
        backDefaultBtn.setContentDescription("立即切换回默认工作台模式");
        LinearLayout.LayoutParams backDefLp = new LinearLayout.LayoutParams(-2, -2);
        backDefLp.topMargin = WorkbenchUi.dp(c, 6);
        policyLeft.addView(backDefaultBtn, backDefLp);

        LinearLayout.LayoutParams policyLeftLp = new LinearLayout.LayoutParams(0, -2, 1f);
        policyLeftLp.rightMargin = WorkbenchUi.dp(c, 8);
        policyBar.addView(policyLeft, policyLeftLp);

        LinearLayout segPill = new LinearLayout(c);
        segPill.setOrientation(LinearLayout.HORIZONTAL);
        segPill.setGravity(Gravity.CENTER_VERTICAL);
        segPill.setPadding(WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 2));
        segPill.setBackground(WorkbenchUi.touchBorder(c, 0x12ffffff, 0x1affffff, 99));

        TextView fixedBtn = buildSegment(c, "固定默认");
        TextView lastBtn = buildSegment(c, "记忆上次");
        segPill.addView(fixedBtn);
        segPill.addView(lastBtn);
        policyBar.addView(segPill, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout.LayoutParams policyBarLp = new LinearLayout.LayoutParams(-1, -2);
        policyBarLp.bottomMargin = WorkbenchUi.dp(c, 10);
        dialog.body.addView(policyBar, policyBarLp);

        List<WorkspaceModeSpec> specs = WorkspaceModeSpec.availableSpecs();
        List<CardBinding> bindings = new ArrayList<>(specs.size());

        TextView footerHint = WorkbenchUi.text(c, "", 11, WorkbenchUi.MUTED);
        footerHint.setPadding(WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 2));

        Runnable refresh = () -> {
            WorkspaceMode def = chosenDefault[0];
            boolean fixed = def != null;
            styleSegment(c, fixedBtn, fixed);
            styleSegment(c, lastBtn, !fixed);
            if (fixed) {
                WorkspaceModeSpec defSpec = WorkspaceModeSpec.of(def);
                policyValue.setText("默认进入：" + defSpec.label);
                backDefaultBtn.setVisibility(def != active ? View.VISIBLE : View.GONE);
                footerHint.setText("下次重新进入工作台将自动使用「" + defSpec.label + "」");
            } else {
                policyValue.setText("记忆上次（当前：" + activeSpec.shortLabel + "）");
                backDefaultBtn.setVisibility(View.GONE);
                footerHint.setText("下次进入将沿用上次退出时的模式，点 ☆ 可固定默认");
            }
            for (CardBinding binding : bindings) {
                binding.bindDefault(c, def == binding.spec.mode);
            }
        };

        Consumer<WorkspaceMode> updateDefault = next -> {
            WorkspaceMode resolved = WorkspaceModeSpec.resolveAvailableOrNull(next);
            if (resolved != null) lastPinned[0] = resolved;
            if (chosenDefault[0] != resolved) {
                chosenDefault[0] = resolved;
                refresh.run();
            }
            if (onDefaultModeChanged != null) onDefaultModeChanged.accept(resolved);
        };

        fixedBtn.setOnClickListener(v -> updateDefault.accept(lastPinned[0] != null ? lastPinned[0] : active));
        lastBtn.setOnClickListener(v -> updateDefault.accept(null));
        backDefaultBtn.setOnClickListener(v -> {
            WorkspaceMode target = chosenDefault[0];
            if (target != null && target != active && onSelect != null) {
                dialog.runAfterDismiss(() -> onSelect.accept(target));
            }
        });

        for (int i = 0; i < specs.size(); i++) {
            WorkspaceModeSpec spec = specs.get(i);
            boolean selected = spec.mode == active;
            CardBinding binding = buildModeCard(c, spec, selected, () -> updateDefault.accept(spec.mode));
            bindings.add(binding);
            binding.row.setOnClickListener(v -> {
                if (selected) {
                    if (onBack != null) dialog.runAfterDismiss(onBack);
                    else dialog.dismiss();
                } else if (onSelect != null) {
                    dialog.runAfterDismiss(() -> onSelect.accept(spec.mode));
                }
            });
            binding.row.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                updateDefault.accept(spec.mode);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) lp.topMargin = WorkbenchUi.dp(c, 8);
            dialog.body.addView(binding.row, lp);
        }

        dialog.body.addView(footerHint, new LinearLayout.LayoutParams(-1, -2));
        refresh.run();
        return dialog;
    }

    private static TextView buildSegment(Context c, String label) {
        TextView btn = WorkbenchUi.text(c, label, 11, WorkbenchUi.MUTED);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 7), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 7));
        btn.setMinimumHeight(WorkbenchUi.dp(c, 36));
        btn.setFocusable(true);
        btn.setMaxLines(1);
        return btn;
    }

    private static void styleSegment(Context c, TextView btn, boolean active) {
        btn.setSelected(active);
        btn.setTextColor(active ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED);
        btn.setTypeface(Typeface.create(active ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        btn.setBackground(active ? WorkbenchUi.shape(c, WorkbenchUi.ACCENT, 99) : WorkbenchUi.touch(c, 0, 99));
    }

    private static CardBinding buildModeCard(Context c, WorkspaceModeSpec spec, boolean selected, Runnable onPinDefault) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(WorkbenchUi.dp(c, 64));
        row.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 10));
        row.setBackground(WorkbenchUi.touchBorder(c,
                selected ? 0x28ffffff : WorkbenchUi.TILE,
                selected ? 0x66ffffff : WorkbenchUi.LINE, 16));
        row.setFocusable(true);
        row.setSelected(selected);

        FrameLayout iconBox = new FrameLayout(c);
        iconBox.setBackground(WorkbenchUi.shape(c,
                selected ? WorkbenchUi.ACCENT : 0x1affffff, 12));
        ImageView icon = WorkbenchUi.icon(c, iconFor(spec.mode),
                selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.ACCENT);
        iconBox.addView(icon, new FrameLayout.LayoutParams(
                WorkbenchUi.dp(c, 20), WorkbenchUi.dp(c, 20), Gravity.CENTER));
        row.addView(iconBox, new LinearLayout.LayoutParams(
                WorkbenchUi.dp(c, 40), WorkbenchUi.dp(c, 40)));

        LinearLayout texts = WorkbenchUi.column(c);
        LinearLayout titleRow = new LinearLayout(c);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = WorkbenchUi.text(c, spec.label, 14, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        titleRow.addView(title);

        TextView badge = WorkbenchUi.text(c, spec.capacityBadge, 11,
                selected ? WorkbenchUi.ACCENT : WorkbenchUi.MUTED);
        badge.setPadding(WorkbenchUi.dp(c, 7), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 7), WorkbenchUi.dp(c, 2));
        badge.setBackground(WorkbenchUi.shape(c, selected ? 0x28ffffff : 0x14ffffff, 99));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-2, -2);
        badgeLp.leftMargin = WorkbenchUi.dp(c, 8);
        titleRow.addView(badge, badgeLp);
        texts.addView(titleRow);

        TextView desc = WorkbenchUi.text(c, spec.description, 12, WorkbenchUi.MUTED);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
        descLp.topMargin = WorkbenchUi.dp(c, 3);
        texts.addView(desc, descLp);

        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, -2, 1f);
        textLp.leftMargin = WorkbenchUi.dp(c, 12);
        textLp.rightMargin = WorkbenchUi.dp(c, 6);
        row.addView(texts, textLp);

        // 48dp hit target wrapper isolates star taps from card-switch taps while keeping the visual pill compact.
        FrameLayout starHit = new FrameLayout(c);
        starHit.setMinimumWidth(WorkbenchUi.dp(c, 48));
        starHit.setMinimumHeight(WorkbenchUi.dp(c, 48));
        starHit.setPadding(WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 6));
        starHit.setFocusable(true);
        starHit.setClickable(true);
        starHit.setOnClickListener(v -> onPinDefault.run());

        LinearLayout starBtn = new LinearLayout(c);
        starBtn.setOrientation(LinearLayout.HORIZONTAL);
        starBtn.setGravity(Gravity.CENTER);
        starBtn.setMinimumWidth(WorkbenchUi.dp(c, 34));
        starBtn.setMinimumHeight(WorkbenchUi.dp(c, 34));
        starBtn.setDuplicateParentStateEnabled(true);

        ImageView starIcon = WorkbenchUi.icon(c, WorkbenchIcon.Kind.STAR, WorkbenchUi.MUTED);
        starBtn.addView(starIcon, new LinearLayout.LayoutParams(
                WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 14)));

        TextView starLabel = WorkbenchUi.text(c, "默认", 11, WorkbenchUi.SUCCESS);
        starLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        starLabel.setMaxLines(1);
        LinearLayout.LayoutParams starLabelLp = new LinearLayout.LayoutParams(-2, -2);
        starLabelLp.leftMargin = WorkbenchUi.dp(c, 3);
        starBtn.addView(starLabel, starLabelLp);

        starHit.addView(starBtn, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        row.addView(starHit, new LinearLayout.LayoutParams(-2, -2));

        if (selected) {
            ImageView check = WorkbenchUi.icon(c, WorkbenchIcon.Kind.CHECK, WorkbenchUi.ACCENT);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                    WorkbenchUi.dp(c, 18), WorkbenchUi.dp(c, 18));
            checkLp.leftMargin = WorkbenchUi.dp(c, 4);
            row.addView(check, checkLp);
        }
        return new CardBinding(spec, selected, row, starHit, starBtn, starIcon, starLabel);
    }

    private static final class CardBinding {
        final WorkspaceModeSpec spec;
        final boolean selected;
        final LinearLayout row;
        final FrameLayout starHit;
        final LinearLayout starBtn;
        final ImageView starIcon;
        final TextView starLabel;

        CardBinding(WorkspaceModeSpec spec, boolean selected, LinearLayout row,
                    FrameLayout starHit, LinearLayout starBtn, ImageView starIcon, TextView starLabel) {
            this.spec = spec;
            this.selected = selected;
            this.row = row;
            this.starHit = starHit;
            this.starBtn = starBtn;
            this.starIcon = starIcon;
            this.starLabel = starLabel;
        }

        void bindDefault(Context c, boolean isDefault) {
            starHit.setSelected(isDefault);
            starBtn.setSelected(isDefault);
            if (isDefault) {
                starBtn.setPadding(WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 6));
                starBtn.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.STATUS_ON_BG, 0x665ce0a0, 99));
                starIcon.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.STAR_FILLED, WorkbenchUi.SUCCESS));
                starLabel.setVisibility(View.VISIBLE);
                starHit.setContentDescription(spec.label + "，当前默认启动模式");
            } else {
                starBtn.setPadding(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 6));
                starBtn.setBackground(WorkbenchUi.touchBorder(c, 0x0effffff, 0x24ffffff, 99));
                starIcon.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.STAR, WorkbenchUi.MUTED));
                starLabel.setVisibility(View.GONE);
                starHit.setContentDescription("将" + spec.label + "设为默认启动模式");
            }
            row.setContentDescription(spec.label + "，"
                    + (selected ? "当前模式，" : "")
                    + (isDefault ? "默认启动模式，" : "")
                    + spec.description);
        }
    }
}
