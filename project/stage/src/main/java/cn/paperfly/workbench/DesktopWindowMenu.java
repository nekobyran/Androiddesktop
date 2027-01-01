package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import cn.paperfly.workbench.DesktopSession.Window;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;

import static cn.paperfly.workbench.WorkbenchUi.dp;

/** Compact actions for the window whose title handle was tapped. */
final class DesktopWindowMenu {
    enum Preset {
        PHONE(9, 16), PORTRAIT(3, 4), SQUARE(1, 1), LANDSCAPE(4, 3), WIDE(16, 9);

        final String label;
        final float ratio;

        Preset(int width, int height) {
            label = width + ":" + height;
            ratio = (float) width / height;
        }

        boolean matches(Window window) {
            return Math.abs(window.width - window.height * ratio) <= 1.5f;
        }
    }

    static final class DpiControl {
        final int currentDpi;
        final int customDpi;
        final ExternalDisplayPolicy.AppScalePreset preset;
        final Consumer<ExternalDisplayPolicy.AppScalePreset> applyPreset;
        final IntConsumer applyCustomDpi;

        DpiControl(int currentDpi, int customDpi, ExternalDisplayPolicy.AppScalePreset preset,
                   Consumer<ExternalDisplayPolicy.AppScalePreset> applyPreset, IntConsumer applyCustomDpi) {
            this.currentDpi = ExternalDisplayPolicy.clampAppDpi(currentDpi);
            this.customDpi = customDpi >= ExternalDisplayPolicy.APP_DPI_MIN
                    && customDpi <= ExternalDisplayPolicy.APP_DPI_MAX ? customDpi : 0;
            this.preset = preset == null ? ExternalDisplayPolicy.AppScalePreset.AUTO : preset;
            this.applyPreset = applyPreset;
            this.applyCustomDpi = applyCustomDpi;
        }
    }

    private DesktopWindowMenu() {}

    static String dpiBadgeText(int currentDpi, int customDpi, ExternalDisplayPolicy.AppScalePreset preset,
                               int draftDpi, boolean customExpanded) {
        if (customExpanded) return draftDpi + " DPI";
        if (customDpi > 0) return customDpi + " DPI";
        if (preset == ExternalDisplayPolicy.AppScalePreset.DESKTOP) return "较小 · " + currentDpi;
        if (preset == ExternalDisplayPolicy.AppScalePreset.LARGE) return "较大 · " + currentDpi;
        if (preset != null && preset != ExternalDisplayPolicy.AppScalePreset.AUTO) {
            return preset.label + " · " + currentDpi;
        }
        return "默认 · " + currentDpi;
    }

    static int dpiMaxProgress() {
        return (ExternalDisplayPolicy.APP_DPI_MAX - ExternalDisplayPolicy.APP_DPI_MIN)
                / ExternalDisplayPolicy.APP_DPI_STEP;
    }

    static int dpiProgress(int dpi) {
        return (ExternalDisplayPolicy.snapAppDpi(dpi) - ExternalDisplayPolicy.APP_DPI_MIN)
                / ExternalDisplayPolicy.APP_DPI_STEP;
    }

    static int dpiFromProgress(int progress) {
        return ExternalDisplayPolicy.clampAppDpi(
                ExternalDisplayPolicy.APP_DPI_MIN + progress * ExternalDisplayPolicy.APP_DPI_STEP);
    }

    static WorkbenchDialog create(Activity activity, View anchor, String name, DesktopSession session,
                                  Window window, BooleanSupplier valid, boolean hasSavedRatio, Runnable rememberRatio,
                                  Consumer<Boolean> changed) {
        return create(activity, anchor, name, session, window, valid, hasSavedRatio, rememberRatio, changed, null);
    }

    static WorkbenchDialog create(Activity activity, View anchor, String name, DesktopSession session,
                                  Window window, BooleanSupplier valid, boolean hasSavedRatio, Runnable rememberRatio,
                                  Consumer<Boolean> changed, DpiControl dpiControl) {
        WorkbenchDialog menu = new WorkbenchDialog(activity, name + " 窗口菜单", null, 306)
                .menuSurface().anchoredBelowCentered(anchor);
        Context c = menu.getContext();
        LinearLayout strip = new LinearLayout(c);
        strip.setBackground(WorkbenchUi.segmentedTrack(c, 13));
        strip.setBaselineAligned(false);
        int pad = dp(c, 4);
        strip.setPadding(pad, pad, pad, pad);
        Consumer<Boolean> resized = sizeChanged -> {
            rememberRatio.run();
            changed.accept(sizeChanged);
        };
        for (Preset preset : Preset.values()) {
            View cell = ratioCell(c, preset, preset.matches(window));
            cell.setOnClickListener(v -> apply(menu, valid, window,
                    () -> session.setAspect(window, preset.ratio), resized));
            strip.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        menu.body.addView(strip, new LinearLayout.LayoutParams(-1, -2));
        WorkbenchUi.space(menu.body, 6);

        LinearLayout actions = new LinearLayout(c);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setBaselineAligned(false);
        Action lock = new Action(c);
        bindLock(lock, window.locked());
        lock.setOnClickListener(v -> {
            if (!valid.getAsBoolean()) {
                menu.dismiss();
                return;
            }
            session.toggleLock(window);
            rememberRatio.run();
            bindLock(lock, window.locked());
        });
        actions.addView(lock, new LinearLayout.LayoutParams(0, -2, 1));
        View divider = new View(c);
        divider.setBackgroundColor(WorkbenchUi.LINE);
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(Math.max(1, dp(c, .75f)), dp(c, 18));
        line.setMargins(pad, 0, pad, 0);
        actions.addView(divider, line);
        Action pin = new Action(c);
        boolean pinned = session.pinned(window);
        bindAction(pin, pinned ? "取消置顶" : "始终置顶", WorkbenchIcon.Kind.PIN, pinned,
                WorkbenchUi.SUCCESS, WorkbenchUi.STATUS_ON_BG);
        pin.setOnClickListener(v -> apply(menu, valid, window, () -> session.togglePin(window), changed));
        actions.addView(pin, new LinearLayout.LayoutParams(0, -2, 1));
        if (window.canRestoreSize()) {
            View undo = WorkbenchUi.iconButton(c, WorkbenchIcon.Kind.RESET, "还原上次尺寸");
            undo.setOnClickListener(v -> apply(menu, valid, window, () -> session.restoreSize(window), resized));
            actions.addView(undo, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));
        }
        menu.body.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        if (dpiControl != null) addDpiSection(menu, c, valid, dpiControl);
        if (window.hasPreference() || hasSavedRatio) {
            menu.row(WorkbenchIcon.Kind.RESET, "恢复默认比例和形态", "清除此应用记住的比例、大小和形态", false, false, () -> {
                if (!valid.getAsBoolean()) return;
                session.resetRatio(window);
                resized.accept(true);
            });
        }
        return menu;
    }

    private static void addDpiSection(WorkbenchDialog menu, Context c, BooleanSupplier valid, DpiControl control) {
        View sectionDivider = new View(c);
        sectionDivider.setBackgroundColor(WorkbenchUi.LINE);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(c, .75f)));
        divLp.setMargins(dp(c, 4), dp(c, 6), dp(c, 4), dp(c, 8));
        menu.body.addView(sectionDivider, divLp);

        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(c, 4), 0, dp(c, 4), 0);
        TextView title = WorkbenchUi.text(c, "独立 DPI", 13, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        TextView badge = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        badge.setPadding(dp(c, 9), dp(c, 3), dp(c, 9), dp(c, 3));
        header.addView(badge, new LinearLayout.LayoutParams(-2, -2));
        menu.body.addView(header, new LinearLayout.LayoutParams(-1, -2));
        WorkbenchUi.space(menu.body, 6);

        String[] tierLabels = {"默认", "较小", "较大", "自定义"};
        String[] tierDescs = {"默认 DPI", "较小 DPI", "较大 DPI", "自定义 DPI"};
        TextView[] tierCells = new TextView[tierLabels.length];
        LinearLayout tierStrip = new LinearLayout(c);
        tierStrip.setBackground(WorkbenchUi.segmentedTrack(c, 12));
        tierStrip.setBaselineAligned(false);
        int pad = dp(c, 3);
        tierStrip.setPadding(pad, pad, pad, pad);

        int initialDpi = control.customDpi > 0
                ? control.customDpi : ExternalDisplayPolicy.snapAppDpi(control.currentDpi);
        int[] draftDpi = {initialDpi};
        boolean[] customExpanded = {control.customDpi > 0};

        for (int i = 0; i < tierLabels.length; i++) {
            TextView cell = dpiPresetCell(c, tierLabels[i], tierDescs[i]);
            tierCells[i] = cell;
            tierStrip.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        menu.body.addView(tierStrip, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout tuner = new LinearLayout(c);
        tuner.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tunerLp = new LinearLayout.LayoutParams(-1, -2);
        tunerLp.topMargin = dp(c, 8);
        TextView minus = dpiStepButton(c, "−", "降低 10 DPI");
        tuner.addView(minus, new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)));

        SeekBar slider = new SeekBar(c);
        slider.setMax(dpiMaxProgress());
        slider.setProgress(dpiProgress(initialDpi));
        slider.setProgressTintList(ColorStateList.valueOf(WorkbenchUi.ACCENT));
        slider.setThumbTintList(ColorStateList.valueOf(0xffffffff));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(0x30ffffff));
        slider.setContentDescription("调整独立 DPI");
        LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(0, dp(c, 36), 1);
        sliderLp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        tuner.addView(slider, sliderLp);

        TextView plus = dpiStepButton(c, "+", "提高 10 DPI");
        tuner.addView(plus, new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)));

        TextView applyBtn = WorkbenchUi.text(c, "应用", 12, WorkbenchUi.ON_ACCENT);
        applyBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        applyBtn.setGravity(Gravity.CENTER);
        applyBtn.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        applyBtn.setMinHeight(dp(c, 34));
        applyBtn.setFocusable(true);
        applyBtn.setContentDescription("应用自定义 DPI");
        LinearLayout.LayoutParams applyLp = new LinearLayout.LayoutParams(-2, dp(c, 34));
        applyLp.leftMargin = dp(c, 6);
        tuner.addView(applyBtn, applyLp);
        menu.body.addView(tuner, tunerLp);

        int[] lastOverride = {-1};
        int[] lastSelected = {Integer.MIN_VALUE};
        int[] lastCanApply = {-1};
        Runnable syncUi = () -> {
            boolean showCustom = customExpanded[0];
            int targetVis = showCustom ? View.VISIBLE : View.GONE;
            if (tuner.getVisibility() != targetVis) tuner.setVisibility(targetVis);

            boolean activeOverride = showCustom || control.customDpi > 0
                    || control.preset != ExternalDisplayPolicy.AppScalePreset.AUTO;
            badge.setText(dpiBadgeText(control.currentDpi, control.customDpi, control.preset,
                    draftDpi[0], showCustom));
            int overrideKey = activeOverride ? 1 : 0;
            if (lastOverride[0] != overrideKey) {
                lastOverride[0] = overrideKey;
                badge.setTextColor(activeOverride ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED_READABLE);
                badge.setBackground(WorkbenchUi.shape(c, activeOverride ? WorkbenchUi.ACCENT : WorkbenchUi.TILE, 99));
            }

            int selectedIndex;
            if (showCustom || control.customDpi > 0) {
                selectedIndex = 3;
            } else if (control.preset == ExternalDisplayPolicy.AppScalePreset.AUTO) {
                selectedIndex = 0;
            } else if (control.preset == ExternalDisplayPolicy.AppScalePreset.DESKTOP) {
                selectedIndex = 1;
            } else if (control.preset == ExternalDisplayPolicy.AppScalePreset.LARGE) {
                selectedIndex = 2;
            } else {
                selectedIndex = -1;
            }
            if (lastSelected[0] != selectedIndex) {
                lastSelected[0] = selectedIndex;
                for (int i = 0; i < tierCells.length; i++) {
                    boolean selected = i == selectedIndex;
                    tierCells[i].setSelected(selected);
                    tierCells[i].setTextColor(selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK);
                    tierCells[i].setBackground(WorkbenchUi.touch(c, selected ? WorkbenchUi.ACCENT : 0, 9));
                }
            }

            boolean canApply = showCustom && (control.customDpi <= 0 || draftDpi[0] != control.customDpi);
            int canApplyKey = canApply ? 1 : 0;
            if (lastCanApply[0] != canApplyKey) {
                lastCanApply[0] = canApplyKey;
                applyBtn.setEnabled(canApply);
                applyBtn.setAlpha(canApply ? 1f : .48f);
                applyBtn.setTextColor(canApply ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED_READABLE);
                applyBtn.setBackground(WorkbenchUi.touch(c, canApply ? WorkbenchUi.ACCENT : WorkbenchUi.TILE, 10));
            }
        };

        Consumer<ExternalDisplayPolicy.AppScalePreset> pickPreset = preset -> {
            if (control.customDpi == 0 && control.preset == preset) {
                menu.dismiss();
                return;
            }
            menu.runAfterDismiss(() -> {
                if (!valid.getAsBoolean()) return;
                control.applyPreset.accept(preset);
            });
        };
        tierCells[0].setOnClickListener(v -> pickPreset.accept(ExternalDisplayPolicy.AppScalePreset.AUTO));
        tierCells[1].setOnClickListener(v -> pickPreset.accept(ExternalDisplayPolicy.AppScalePreset.DESKTOP));
        tierCells[2].setOnClickListener(v -> pickPreset.accept(ExternalDisplayPolicy.AppScalePreset.LARGE));
        tierCells[3].setOnClickListener(v -> {
            if (!customExpanded[0]) {
                customExpanded[0] = true;
                syncUi.run();
            }
        });

        IntConsumer setDraft = nextDpi -> {
            draftDpi[0] = ExternalDisplayPolicy.clampAppDpi(nextDpi);
            int targetProgress = dpiProgress(draftDpi[0]);
            if (slider.getProgress() != targetProgress) slider.setProgress(targetProgress);
            syncUi.run();
        };

        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                draftDpi[0] = dpiFromProgress(progress);
                syncUi.run();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        minus.setOnClickListener(v -> setDraft.accept(ExternalDisplayPolicy.stepAppDpi(draftDpi[0], -1)));
        plus.setOnClickListener(v -> setDraft.accept(ExternalDisplayPolicy.stepAppDpi(draftDpi[0], 1)));
        applyBtn.setOnClickListener(v -> {
            if (control.customDpi > 0 && draftDpi[0] == control.customDpi) return;
            applyDpi(menu, valid, control.applyCustomDpi, draftDpi[0]);
        });
        syncUi.run();
    }

    private static void applyDpi(WorkbenchDialog menu, BooleanSupplier valid, IntConsumer apply, int targetDpi) {
        menu.runAfterDismiss(() -> {
            if (!valid.getAsBoolean()) return;
            apply.accept(targetDpi);
        });
    }

    private static TextView dpiPresetCell(Context c, String label, String description) {
        TextView cell = WorkbenchUi.text(c, label, 12, WorkbenchUi.INK);
        cell.setGravity(Gravity.CENTER);
        cell.setSingleLine(true);
        cell.setMinHeight(dp(c, 34));
        cell.setPadding(dp(c, 2), dp(c, 7), dp(c, 2), dp(c, 7));
        cell.setFocusable(true);
        cell.setContentDescription(description);
        return cell;
    }

    private static TextView dpiStepButton(Context c, String symbol, String description) {
        TextView button = WorkbenchUi.text(c, symbol, 16, WorkbenchUi.INK);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setContentDescription(description);
        button.setBackground(WorkbenchUi.touch(c, WorkbenchUi.TILE, 10));
        return button;
    }

    private static void apply(WorkbenchDialog menu, BooleanSupplier valid, Window window,
                              Runnable action, Consumer<Boolean> changed) {
        menu.runAfterDismiss(() -> {
            if (!valid.getAsBoolean()) return;
            float width = window.width, height = window.height;
            action.run();
            changed.accept(window.width != width || window.height != height);
        });
    }

    private static View ratioCell(Context c, Preset preset, boolean selected) {
        int ink = selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK;
        LinearLayout cell = WorkbenchUi.column(c);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(0, dp(c, 8), 0, dp(c, 7));
        cell.setFocusable(true);
        cell.setSelected(selected);
        cell.setContentDescription("窗口比例 " + preset.label);
        cell.setBackground(WorkbenchUi.touch(c, selected ? WorkbenchUi.ACCENT : 0, 9));

        FrameLayout icon = new FrameLayout(c);
        View outline = new View(c);
        GradientDrawable shape = WorkbenchUi.shape(c, selected ? 0x12000000 : 0x12ffffff, 3);
        shape.setStroke(Math.max(1, dp(c, 1.35f)), ink);
        outline.setBackground(shape);
        int side = dp(c, 19);
        icon.addView(outline, new FrameLayout.LayoutParams(
                Math.round(side * Math.min(1, preset.ratio)),
                Math.round(side / Math.max(1, preset.ratio)), Gravity.CENTER));
        cell.addView(icon, new LinearLayout.LayoutParams(side, side));
        WorkbenchUi.space(cell, 6);
        TextView label = WorkbenchUi.text(c, preset.label, 12, ink);
        label.setGravity(Gravity.CENTER);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        cell.addView(label);
        return cell;
    }

    private static final class Action extends FrameLayout {
        final TextView label;

        Action(Context c) {
            super(c);
            setMinimumHeight(dp(c, 44));
            setFocusable(true);
            label = WorkbenchUi.text(c, "", 13, WorkbenchUi.INK);
            label.setGravity(Gravity.CENTER);
            label.setCompoundDrawablePadding(dp(c, 6));
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(label, new LayoutParams(-2, -2, Gravity.CENTER));
        }
    }

    private static void bindLock(Action button, boolean locked) {
        bindAction(button, locked ? "已锁定" : "锁定比例",
                locked ? WorkbenchIcon.Kind.LOCK : WorkbenchIcon.Kind.UNLOCK, locked,
                WorkbenchUi.ON_ACCENT, WorkbenchUi.ACCENT);
        button.setContentDescription(locked ? "解除比例锁定" : "锁定比例");
    }

    private static void bindAction(Action button, String text, WorkbenchIcon.Kind kind,
                                   boolean active, int activeInk, int activeFill) {
        Context c = button.getContext();
        int ink = active ? activeInk : WorkbenchUi.INK;
        button.setContentDescription(text);
        button.label.setText(text);
        button.label.setTextColor(ink);
        button.setSelected(active);
        button.setBackground(WorkbenchUi.touch(c, active ? activeFill : 0, 11));
        WorkbenchIcon icon = new WorkbenchIcon(kind, ink);
        icon.setBounds(0, 0, dp(c, 18), dp(c, 18));
        button.label.setCompoundDrawablesRelative(icon, null, null, null);
    }
}
