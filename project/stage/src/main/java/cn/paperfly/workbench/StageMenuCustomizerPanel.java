package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.StageMenuCustomization.Candidate;
import cn.paperfly.workbench.StageMenuCustomization.Category;
import cn.paperfly.workbench.StageMenuCustomization.SlotTarget;
import cn.paperfly.workbench.model.MenuSlotAction;
import cn.paperfly.workbench.model.MenuSlots;
import java.util.List;
import java.util.function.Consumer;

/** Mobile-friendly single-slot picker (long-press) and Level-2 customizer panel for Stage menu shortcuts. */
final class StageMenuCustomizerPanel {
    private StageMenuCustomizerPanel() {}

    static WorkbenchIcon.Kind iconForAction(MenuSlotAction action) {
        if (action == null) return WorkbenchIcon.Kind.APPS;
        switch (action) {
            case OPEN_ON_PHYSICAL: return WorkbenchIcon.Kind.PHYSICAL_SCREEN;
            case RAIL_ACTIVITY: return WorkbenchIcon.Kind.LIVE;
            case WORKSPACE_FULLSCREEN: return WorkbenchIcon.Kind.FULLSCREEN;
            case PIN_PARALLEL_MENUS: return WorkbenchIcon.Kind.MORE;
            case DOCK_VISIBLE: return WorkbenchIcon.Kind.DOCK_APPS;
            case POWER_OVERLAY: return WorkbenchIcon.Kind.LIVE;
            case KEEP_SCREEN_ON: return WorkbenchIcon.Kind.SCREEN_ON;
            case SPLIT_OR_LAYOUT: return WorkbenchIcon.Kind.SPLIT;
            case NEW_WINDOW: return WorkbenchIcon.Kind.PLUS;
            case APP_COMBINATIONS: return WorkbenchIcon.Kind.COLLECTION;
            case APPEARANCE: return WorkbenchIcon.Kind.APPEARANCE;
            case DOCK_SETTINGS: return WorkbenchIcon.Kind.DOCK;
            case SHORTCUTS: return WorkbenchIcon.Kind.KEYBOARD;
            case BACK_APP: return WorkbenchIcon.Kind.BACK;
            case WORKSPACE_MODE: return WorkbenchIcon.Kind.MULTITASK;
            case EMPTY:
            default: return WorkbenchIcon.Kind.CLOSE;
        }
    }

    /** Single-column replacement picker opened directly when long-pressing a hero card or the side-rail secondary button. */
    static WorkbenchDialog slotPicker(Activity activity, View anchor, SlotTarget target,
                                      MenuSlots currentSlots, int sdkInt,
                                      Consumer<MenuSlotAction> onSelect) {
        return slotPicker(activity, anchor, target, currentSlots, sdkInt, onSelect, null);
    }

    static WorkbenchDialog slotPicker(Activity activity, View anchor, SlotTarget target,
                                      MenuSlots currentSlots, int sdkInt,
                                      Consumer<MenuSlotAction> onSelect, Runnable onBack) {
        MenuSlots resolved = currentSlots == null ? MenuSlots.DEFAULT : currentSlots;
        MenuSlotAction current = StageMenuCustomization.currentFor(resolved, target);
        String currentLabel = StageMenuCustomization.labelFor(current, target.isParallel(), false);
        String subtitle = target == SlotTarget.PHONE_SIDE
                ? "当前：" + currentLabel + " · 显示在手机竖屏左右侧栏菜单键下方"
                : "当前：" + currentLabel + " · 换下后自动保留在全部设置";
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "更换「" + target.label + "」", subtitle, 420).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) {
            dialog.backAction("主菜单", onBack);
            dialog.action("返回主菜单", false, () -> dialog.runAfterDismiss(onBack));
        }
        populateCandidates(dialog.getContext(), dialog.body,
                StageMenuCustomization.candidatesFor(target, resolved, sdkInt),
                action -> dialog.runAfterDismiss(() -> onSelect.accept(action)));
        return dialog;
    }

    /** Level-2 customizer panel managing Stage hero cards, Parallel hero cards, and the phone side-rail button in one dialog. */
    static WorkbenchDialog editor(Activity activity, View anchor, boolean initialParallelMode,
                                  MenuSlots initialSlots, int sdkInt,
                                  Consumer<MenuSlots> onChange, Runnable onDone) {
        return editor(activity, anchor, initialParallelMode, initialSlots, sdkInt, onChange, onDone, null);
    }

    static WorkbenchDialog editor(Activity activity, View anchor, boolean initialParallelMode,
                                  MenuSlots initialSlots, int sdkInt,
                                  Consumer<MenuSlots> onChange, Runnable onDone, String backLabel) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "主菜单顶部大卡",
                "也可在主菜单长按顶部大卡直接更换", 440).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onDone != null && backLabel != null && !backLabel.isEmpty()) {
            dialog.backAction(backLabel, onDone);
        }
        Context c = dialog.getContext();

        final MenuSlots[] state = {initialSlots == null ? MenuSlots.DEFAULT : initialSlots};
        final int[] tabIndex = {initialParallelMode ? 1 : 0};
        final int[] heroSlot = {0};

        LinearLayout slotPreviewBox = WorkbenchUi.column(c);
        LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(-1, -2);
        previewLp.topMargin = WorkbenchUi.dp(c, 10);

        LinearLayout listBox = WorkbenchUi.column(c);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, -2);
        listLp.topMargin = WorkbenchUi.dp(c, 4);

        final Runnable[] renderHolder = new Runnable[1];
        renderHolder[0] = () -> {
            SlotTarget activeTarget = targetFor(tabIndex[0], heroSlot[0]);
            renderSlotPreview(c, slotPreviewBox, tabIndex[0], heroSlot[0], state[0], idx -> {
                heroSlot[0] = idx;
                renderHolder[0].run();
            });
            listBox.removeAllViews();
            populateCandidates(c, listBox,
                    StageMenuCustomization.candidatesFor(activeTarget, state[0], sdkInt),
                    action -> {
                        MenuSlots updated = StageMenuCustomization.apply(state[0], activeTarget, action);
                        if (!updated.equals(state[0])) {
                            state[0] = updated;
                            onChange.accept(updated);
                        }
                        renderHolder[0].run();
                    });
        };

        WorkbenchUi.Choices tabs = new WorkbenchUi.Choices(c,
                new String[]{"台前大卡", "多任务大卡", "侧栏快捷键"}, tabIndex[0], idx -> {
                    tabIndex[0] = idx;
                    heroSlot[0] = 0;
                    renderHolder[0].run();
                });
        tabs.setContentDescription("选择要自定义的快捷区域");
        dialog.body.addView(tabs);
        dialog.body.addView(slotPreviewBox, previewLp);
        dialog.body.addView(listBox, listLp);

        dialog.action("恢复本页默认", false, () -> {
            MenuSlots updated;
            if (tabIndex[0] == 0) updated = state[0].resetStageHeroes();
            else if (tabIndex[0] == 1) updated = state[0].resetParallelHeroes();
            else updated = state[0].resetPhoneSideAction();
            if (!updated.equals(state[0])) {
                state[0] = updated;
                onChange.accept(updated);
            }
            renderHolder[0].run();
        });
        dialog.action("完成", true, () -> {
            if (onDone != null) dialog.runAfterDismiss(onDone);
            else dialog.dismiss();
        });

        renderHolder[0].run();
        return dialog;
    }

    private static SlotTarget targetFor(int tab, int heroSlot) {
        if (tab == 0) return heroSlot == 0 ? SlotTarget.STAGE_HERO_LEFT : SlotTarget.STAGE_HERO_RIGHT;
        if (tab == 1) return heroSlot == 0 ? SlotTarget.PARALLEL_HERO_LEFT : SlotTarget.PARALLEL_HERO_RIGHT;
        return SlotTarget.PHONE_SIDE;
    }

    private static void renderSlotPreview(Context c, LinearLayout container, int tab, int selectedHeroSlot,
                                          MenuSlots slots, java.util.function.IntConsumer onSelectHero) {
        container.removeAllViews();
        if (tab == 2) {
            MenuSlotAction current = slots.phoneSideAction;
            container.addView(slotCard(c, "手机竖屏侧栏快捷键",
                    StageMenuCustomization.labelFor(current, false, false),
                    iconForAction(current), true, null));
            return;
        }
        boolean parallel = tab == 1;
        LinearLayout row = new LinearLayout(c);
        row.setBaselineAligned(false);
        for (int i = 0; i < 2; i++) {
            final int slotIndex = i;
            MenuSlotAction current = parallel ? slots.parallelHero(i) : slots.stageHero(i);
            String title = i == 0 ? "顶部左卡" : "顶部右卡";
            LinearLayout card = slotCard(c, title,
                    StageMenuCustomization.labelFor(current, parallel, false),
                    iconForAction(current), selectedHeroSlot == i, () -> onSelectHero.accept(slotIndex));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) lp.leftMargin = WorkbenchUi.dp(c, 8);
            row.addView(card, lp);
        }
        container.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private static LinearLayout slotCard(Context c, String kicker, String value, WorkbenchIcon.Kind icon,
                                         boolean selected, Runnable onClick) {
        LinearLayout card = WorkbenchUi.column(c);
        card.setPadding(WorkbenchUi.dp(c, 11), WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 11), WorkbenchUi.dp(c, 9));
        int fill = selected ? WorkbenchUi.ACCENT : WorkbenchUi.TILE;
        int stroke = selected ? 0x66ffffff : WorkbenchUi.LINE;
        int kickerColor = selected ? 0xb0121418 : WorkbenchUi.MUTED;
        int fg = selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK;
        card.setBackground(WorkbenchUi.touchBorder(c, fill, stroke, 13));
        card.setFocusable(true);
        card.setSelected(selected);
        card.setContentDescription(kicker + "，当前：" + value + (selected ? "，正在编辑" : "，点按切换编辑此槽位"));

        TextView head = WorkbenchUi.text(c, selected ? kicker + " · 正在编辑" : kicker, 12, kickerColor);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.setMaxLines(1);
        head.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(head);

        LinearLayout valRow = new LinearLayout(c);
        valRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams valRowLp = new LinearLayout.LayoutParams(-1, -2);
        valRowLp.topMargin = WorkbenchUi.dp(c, 5);
        ImageView ico = WorkbenchUi.icon(c, icon, fg);
        valRow.addView(ico, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 16), WorkbenchUi.dp(c, 16)));
        TextView label = WorkbenchUi.text(c, value, 13, fg);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, -2, 1);
        labelLp.leftMargin = WorkbenchUi.dp(c, 6);
        valRow.addView(label, labelLp);
        card.addView(valRow, valRowLp);

        if (onClick != null) card.setOnClickListener(v -> onClick.run());
        return card;
    }

    private static void populateCandidates(Context c, LinearLayout targetBox, List<Candidate> candidates,
                                           Consumer<MenuSlotAction> onPick) {
        Category lastCategory = null;
        for (Candidate candidate : candidates) {
            if (candidate.category != lastCategory) {
                lastCategory = candidate.category;
                TextView sec = WorkbenchUi.text(c, candidate.category.label, 12, WorkbenchUi.MUTED_READABLE);
                sec.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                sec.setPadding(WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 10), 0, WorkbenchUi.dp(c, 4));
                targetBox.addView(sec);
            }
            String title = candidate.label;
            String detail = candidate.description;
            if (candidate.selected) {
                detail = "当前已选 · " + detail;
            } else if (candidate.swapWithSibling) {
                detail = "已在" + candidate.siblingLabel + "（点此互换）· " + detail;
            }
            WorkbenchIcon.Kind icon = candidate.selected ? WorkbenchIcon.Kind.CHECK : iconForAction(candidate.action);
            LinearLayout row = WorkbenchUi.row(c, icon, title, detail, false, false);
            if (candidate.selected) {
                row.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.RIM, 14));
            }
            row.setOnClickListener(v -> onPick.accept(candidate.action));
            targetBox.addView(row);
        }
    }
}
