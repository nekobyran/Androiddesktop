package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import cn.paperfly.workbench.model.ImeWidthCompatChoice;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.WorkspaceStyle;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Streamlined background & fine-tuning panel with explicit region grouping and return-to-parent flow. */
final class WorkspaceStylePanel {
    static final class ImeCompatUi {
        interface Applier {
            void apply(ImeWidthCompatChoice choice, Runnable applyStyleAfterSave, Runnable onComplete);
        }

        final String imePackage;
        final String imeLabel;
        final ImeWidthCompatChoice currentChoice;
        final ImeCanvasCompat.Resolution autoResolution;
        final Applier applyChoice;

        ImeCompatUi(String imePackage, String imeLabel, ImeWidthCompatChoice currentChoice,
                    ImeCanvasCompat.Resolution autoResolution,
                    BiConsumer<ImeWidthCompatChoice, Runnable> applyChoice) {
            this(imePackage, imeLabel, currentChoice, autoResolution,
                    applyChoice == null ? null : (choice, applyStyleAfterSave, onComplete) -> {
                        applyChoice.accept(choice, applyStyleAfterSave);
                        if (onComplete != null) onComplete.run();
                    });
        }

        ImeCompatUi(String imePackage, String imeLabel, ImeWidthCompatChoice currentChoice,
                    ImeCanvasCompat.Resolution autoResolution,
                    Applier applyChoice) {
            this.imePackage = imePackage == null ? "" : imePackage;
            this.imeLabel = (imeLabel == null || imeLabel.trim().isEmpty()) ? this.imePackage : imeLabel.trim();
            this.currentChoice = currentChoice == null ? ImeWidthCompatChoice.AUTO : currentChoice;
            this.autoResolution = autoResolution == null ? ImeCanvasCompat.Resolution.INACTIVE : autoResolution;
            this.applyChoice = applyChoice;
        }
    }

    private static final int[][] PALETTES = {
            {0xff141d2b, 0xff274049, 0xff162131},
            {0xff202124, 0xff202124, 0xff202124},
            {0xff122b25, 0xff345b45, 0xff152a22},
            {0xff665e55, 0xff665e55, 0xff665e55},
            {0xff201b38, 0xff514466, 0xff211d34}
    };

    static void show(Activity activity, WorkspaceStyle value, Consumer<Dialog> show, Consumer<WorkspaceStyle> apply, Runnable image) {
        show(activity, null, value, WorkspaceMode.STAGE, null, show, (style, mode) -> apply.accept(style), image, null);
    }

    static void show(Activity activity, WorkspaceStyle value, boolean parallel, Consumer<Dialog> show, BiConsumer<WorkspaceStyle, Boolean> apply, Runnable image) {
        show(activity, null, value, WorkspaceMode.fromParallelFlag(parallel), null, show, (style, mode) -> apply.accept(style, mode == WorkspaceMode.PARALLEL), image, null);
    }

    static void show(Activity activity, WorkspaceStyle value, WorkspaceMode mode, Consumer<Dialog> show, BiConsumer<WorkspaceStyle, WorkspaceMode> apply, Runnable image) {
        show(activity, null, value, mode, null, show, apply, image, null);
    }

    static void show(Activity activity, WorkspaceStyle value, WorkspaceMode mode, ImeCompatUi imeCompat,
                     Consumer<Dialog> show, BiConsumer<WorkspaceStyle, WorkspaceMode> apply, Runnable image) {
        show(activity, null, value, mode, imeCompat, show, apply, image, null);
    }

    static void show(Activity activity, View anchor, WorkspaceStyle value, WorkspaceMode mode, ImeCompatUi imeCompat,
                     Consumer<Dialog> show, BiConsumer<WorkspaceStyle, WorkspaceMode> apply, Runnable image,
                     Runnable onBack) {
        show(activity, anchor, value, mode, imeCompat, show, apply, image, onBack, "主菜单");
    }

    static void show(Activity activity, View anchor, WorkspaceStyle value, WorkspaceMode mode, ImeCompatUi imeCompat,
                     Consumer<Dialog> show, BiConsumer<WorkspaceStyle, WorkspaceMode> apply, Runnable image,
                     Runnable onBack, String backLabel) {
        show(activity, anchor, value, mode, imeCompat, show, apply, image, onBack, backLabel, false, null);
    }

    static void show(Activity activity, View anchor, WorkspaceStyle value, WorkspaceMode mode, ImeCompatUi imeCompat,
                     Consumer<Dialog> show, BiConsumer<WorkspaceStyle, WorkspaceMode> apply, Runnable image,
                     Runnable onBack, String backLabel, boolean lighter, Consumer<Boolean> setLighter) {
        WorkspaceMode resolved = mode == null ? WorkspaceMode.DEFAULT : mode;
        String parentTitle = (backLabel == null || backLabel.isEmpty()) ? "主菜单" : backLabel;
        WorkbenchDialog dialog = new WorkbenchDialog(activity,
                "背景与输入法",
                "工作台背景壁纸与输入法宽度兼容",
                460).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) dialog.backAction(parentTitle, onBack);
        Context c = dialog.getContext();

        // Group 1: Background & wallpaper
        LinearLayout bgGroup = dialog.settingsGroup("工作台背景", "底层壁纸");
        BackgroundChoices backgrounds = new BackgroundChoices(c, value);
        backgrounds.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 12),
                WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 4));
        bgGroup.addView(backgrounds, new LinearLayout.LayoutParams(-1, -2));
        dialog.groupDivider(bgGroup);
        String bgBadge = value.wallpaperBackground ? "桌面壁纸"
                : value.backgroundUri.isEmpty() ? "颜色背景" : "自选图片";
        dialog.settingsRow(bgGroup, WorkbenchIcon.Kind.IMAGE, "选择自选背景图片",
                "从相册选择本地图片",
                bgBadge, !value.backgroundUri.isEmpty() || value.wallpaperBackground, true, false, true, image);

        android.widget.Switch lightWallpaper = setLighter == null ? null : dialog.switchRow(bgGroup,
                WorkbenchIcon.Kind.APPEARANCE, "减轻桌面壁纸遮罩", "保留文字对比度，适用于各模式的系统壁纸", lighter, null);

        // Group 2: IME compatibility
        final WorkbenchUi.Choices imeChoices;
        if (imeCompat != null && !imeCompat.imePackage.isEmpty()) {
            LinearLayout imeGroup = dialog.settingsGroup("输入法宽度兼容", "虚拟键盘");
            LinearLayout imePad = WorkbenchUi.column(c);
            imePad.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 12),
                    WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 12));
            LinearLayout imeHeader = new LinearLayout(c);
            imeHeader.setGravity(Gravity.CENTER_VERTICAL);
            imeHeader.setPadding(WorkbenchUi.dp(c, 2), 0, WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 8));
            TextView imeTitle = WorkbenchUi.text(c, "当前默认输入法", 14, WorkbenchUi.INK);
            imeTitle.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            imeHeader.addView(imeTitle, new LinearLayout.LayoutParams(0, -2, 1));
            TextView imeName = WorkbenchUi.text(c, imeCompat.imeLabel, 12, WorkbenchUi.SCOPE_INK);
            imeName.setMaxLines(1);
            imeName.setEllipsize(TextUtils.TruncateAt.END);
            imeName.setPadding(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 3));
            imeName.setBackground(WorkbenchUi.shape(c, WorkbenchUi.SCOPE_BG, 99));
            imeHeader.addView(imeName, new LinearLayout.LayoutParams(-2, -2));
            imePad.addView(imeHeader);
            TextView imeHint = WorkbenchUi.text(c, ImeCanvasCompat.hintFor(imeCompat.currentChoice, imeCompat.autoResolution),
                    12, WorkbenchUi.MUTED_READABLE);
            imeHint.setPadding(WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 2), 0);
            imeHint.setMaxLines(3);
            imeHint.setLineSpacing(0f, 1.22f);
            imeChoices = new WorkbenchUi.Choices(c, new String[]{"默认", "宽度对齐", "始终 1:1"},
                    imeChoiceIndex(imeCompat.currentChoice),
                    index -> {
                        ImeWidthCompatChoice selected = imeChoiceAt(index);
                        String hint = ImeCanvasCompat.hintFor(selected, imeCompat.autoResolution);
                        if ((selected == ImeWidthCompatChoice.ALIGN_WIDTH)
                                != (imeCompat.currentChoice == ImeWidthCompatChoice.ALIGN_WIDTH)) {
                            hint = "切换宽度可能使应用重新加载，请先保存内容。\n" + hint;
                        }
                        imeHint.setText(hint);
                    });
            imeChoices.setContentDescription("当前输入法宽度兼容");
            imePad.addView(imeChoices);
            imePad.addView(imeHint);
            imeGroup.addView(imePad, new LinearLayout.LayoutParams(-1, -2));
        } else {
            imeChoices = null;
        }

        dialog.action(onBack != null ? "返回" + parentTitle : "取消", false, () -> {
            if (onBack != null) dialog.runAfterDismiss(onBack);
            else dialog.dismiss();
        });
        dialog.action(onBack != null ? "应用并返回" : "应用", true, () -> {
            if (lightWallpaper != null && lightWallpaper.isChecked() != lighter)
                setLighter.accept(lightWallpaper.isChecked());
            int selected = backgrounds.selected;
            int[] colors = selected < 2
                    ? new int[]{value.backgroundStart, value.backgroundMiddle, value.backgroundEnd}
                    : PALETTES[selected - 2];
            ImeWidthCompatChoice nextImeChoice = imeChoices == null ? null : imeChoiceAt(imeChoices.selected());
            boolean imeChoiceChanged = imeCompat != null && nextImeChoice != null && nextImeChoice != imeCompat.currentChoice;
            Runnable finish = () -> {
                if (onBack != null) onBack.run();
            };
            if (selected == 0) {
                dialog.runAfterDismiss(() -> {
                    if (imeChoiceChanged && imeCompat.applyChoice != null) {
                        imeCompat.applyChoice.apply(nextImeChoice, null, finish);
                    } else {
                        apply.accept(value, resolved);
                        finish.run();
                    }
                });
                return;
            }
            WorkspaceStyle changed = value.withBackground(
                    colors[0], colors[1], colors[2],
                    "",
                    selected == 1);
            dialog.runAfterDismiss(() -> {
                if (imeChoiceChanged && imeCompat.applyChoice != null) {
                    imeCompat.applyChoice.apply(nextImeChoice, () -> apply.accept(changed, resolved), finish);
                } else {
                    apply.accept(changed, resolved);
                    finish.run();
                }
            });
        });
        show.accept(dialog);
    }

    private static int imeChoiceIndex(ImeWidthCompatChoice choice) {
        if (choice == ImeWidthCompatChoice.ALIGN_WIDTH) return 1;
        if (choice == ImeWidthCompatChoice.NATIVE_1_1) return 2;
        return 0;
    }

    private static ImeWidthCompatChoice imeChoiceAt(int index) {
        if (index == 1) return ImeWidthCompatChoice.ALIGN_WIDTH;
        if (index == 2) return ImeWidthCompatChoice.NATIVE_1_1;
        return ImeWidthCompatChoice.AUTO;
    }

    private static final class BackgroundChoices extends LinearLayout {
        int selected;
        final View[] options = new View[7];

        BackgroundChoices(Context c, WorkspaceStyle style) {
            super(c);
            setOrientation(VERTICAL);
            String[] names = {"保留当前", "桌面壁纸", "深海", "石墨", "森林", "暖灰", "紫夜"};
            for (int start = 0; start < 7; start += 3) {
                LinearLayout row = new LinearLayout(c);
                LayoutParams rl = new LayoutParams(-1, -2);
                rl.bottomMargin = WorkbenchUi.dp(c, 8);
                addView(row, rl);
                for (int col = 0; col < 3; col++) {
                    int index = start + col;
                    LayoutParams lp = new LayoutParams(0, WorkbenchUi.dp(c, 60), 1);
                    if (col > 0) lp.leftMargin = WorkbenchUi.dp(c, 8);
                    if (index >= 7) {
                        row.addView(new View(c), lp);
                        continue;
                    }
                    LinearLayout tile = WorkbenchUi.column(c);
                    tile.setGravity(Gravity.CENTER);
                    tile.setContentDescription(names[index] + "背景");
                    tile.setFocusable(true);
                    int[] colors = index == 0
                            ? new int[]{style.backgroundStart, style.backgroundMiddle, style.backgroundEnd}
                            : index == 1 ? new int[]{0xff5bbba8, 0xff567cba, 0xff9c71b6} : PALETTES[index - 2];
                    View swatch = new View(c);
                    GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
                    gradient.setCornerRadius(WorkbenchUi.dp(c, 5));
                    swatch.setBackground(gradient);
                    tile.addView(swatch, new LayoutParams(WorkbenchUi.dp(c, 38), WorkbenchUi.dp(c, 18)));
                    TextView label = WorkbenchUi.text(c, names[index], 12, WorkbenchUi.INK);
                    label.setGravity(Gravity.CENTER);
                    label.setPadding(0, WorkbenchUi.dp(c, 6), 0, 0);
                    tile.addView(label);
                    row.addView(tile, lp);
                    options[index] = tile;
                    tile.setOnClickListener(v -> select(index));
                }
            }
            select(0);
        }

        void select(int value) {
            selected = value;
            for (int i = 0; i < options.length; i++) {
                GradientDrawable bg = WorkbenchUi.shape(getContext(), i == selected ? 0x26ffffff : WorkbenchUi.TILE, 14);
                bg.setStroke(WorkbenchUi.dp(getContext(), i == selected ? 1.5f : .75f),
                        i == selected ? WorkbenchUi.ACCENT : WorkbenchUi.LINE);
                options[i].setBackground(bg);
                options[i].setSelected(i == selected);
            }
        }
    }
}
