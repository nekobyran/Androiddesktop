package cn.paperfly.workbench;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static cn.paperfly.workbench.WorkbenchUi.ACCENT;
import static cn.paperfly.workbench.WorkbenchUi.INK;
import static cn.paperfly.workbench.WorkbenchUi.ON_ACCENT;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.LinearLayout.LayoutParams;
import android.widget.TextView;
import cn.paperfly.workbench.WorkbenchIcon.Kind;
import cn.paperfly.workbench.model.FloatingHubConfig;
import cn.paperfly.workbench.model.FloatingHubConfig.Action;
import cn.paperfly.workbench.model.FloatingHubConfig.IdleStyle;
import cn.paperfly.workbench.model.FloatingHubConfig.Placement;
import cn.paperfly.workbench.model.FloatingHubConfig.SwitchModeBehavior;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One host dialog. Selecting a shortcut edits it locally; only explicit changes reach the stage. */
final class FloatingHubEditor {
    private static final int PANEL = 0xff1a1c21;
    private static final int CARD = 0xff282b31;
    private static final int TILE = 0xff303239;
    private static final int SECONDARY = 0xffc0c5cf;
    private static final String TITLE = "悬浮控制胶囊";
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private final Context c;
    private final boolean compact;
    private final WorkbenchDialog dialog;
    private final Supplier<FloatingHubConfig> current;
    private final Supplier<String> liveLocation;
    private final Consumer<FloatingHubConfig> onChange;
    private final Runnable onBack;
    private final LinearLayout main, preview, placementBox, slots, detail;
    private final TextView count;
    private final Button reset, done;
    private Action selected;
    private boolean choosingCorner;
    private boolean subpage;
    private final Supplier<Boolean> horizontal;
    private final Consumer<Boolean> setHorizontal;

    static WorkbenchDialog create(Activity activity, View anchor,
                                  Supplier<FloatingHubConfig> current, Supplier<String> liveLocation,
                                  Consumer<FloatingHubConfig> onChange, Runnable onBack,
                                  Supplier<Boolean> horizontal, Consumer<Boolean> setHorizontal) {
        return new FloatingHubEditor(activity, anchor, current, liveLocation, onChange, onBack, horizontal, setHorizontal).dialog;
    }

    private FloatingHubEditor(Activity activity, View anchor, Supplier<FloatingHubConfig> current,
                              Supplier<String> liveLocation, Consumer<FloatingHubConfig> onChange,
                              Runnable onBack, Supplier<Boolean> horizontal, Consumer<Boolean> setHorizontal) {
        this.horizontal = horizontal;
        this.setHorizontal = setHorizontal;
        this.current = current;
        this.liveLocation = liveLocation;
        this.onChange = onChange;
        this.onBack = onBack;
        dialog = new WorkbenchDialog(activity, TITLE, null, 410).menuSurface();
        c = dialog.getContext();
        Configuration config = c.getResources().getConfiguration();
        compact = Math.min(config.screenWidthDp, config.screenHeightDp) < 380;
        GradientDrawable panel = WorkbenchUi.shape(c, PANEL, 26);
        panel.setStroke(dp(1), 0x15ffffff);
        dialog.customSurface(panel);
        if (anchor != null) dialog.anchoredTo(anchor);

        main = new LinearLayout(c) {
            @Override protected void onConfigurationChanged(Configuration config) {
                super.onConfigurationChanged(config);
                // The live location uses the stage's post-rotation dimensions.
                addOnLayoutChangeListener(new OnLayoutChangeListener() {
                    @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                         int oldL, int oldT, int oldR, int oldB) {
                        removeOnLayoutChangeListener(this);
                        post(() -> {
                            if (isAttachedToWindow()) {
                                bindPlacement();
                                dialog.scrollToStart();
                            }
                        });
                    }
                });
                requestLayout();
            }
        };
        main.setOrientation(LinearLayout.VERTICAL);
        main.setBaselineAligned(false);
        main.setPadding(dp(3), 0, dp(3), 0);
        LinearLayout center = row();
        center.setGravity(Gravity.CENTER);
        center.setPadding(0, dp(compact ? 2 : 6), 0, dp(compact ? 7 : 15));
        preview = row();
        preview.setBackground(WorkbenchUi.glass(c, 32));
        preview.setPadding(dp(5), dp(5), dp(5), dp(5));
        center.addView(preview, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        main.addView(center);
        placementBox = WorkbenchUi.column(c);
        main.addView(placementBox);
        View divider = new View(c);
        divider.setBackgroundColor(WorkbenchUi.LINE);
        main.addView(divider, new LayoutParams(MATCH_PARENT, dp(1)));
        count = text("", 14, SECONDARY);
        LinearLayout title = heading("快捷按钮", count);
        title.setPadding(0, dp(compact ? 7 : 14), 0, dp(compact ? 0 : 4));
        main.addView(title);
        slots = row();
        main.addView(slots);
        detail = WorkbenchUi.column(c);
        main.addView(detail);
        reset = dialog.action("恢复默认", false, () -> {
            selected = null;
            choosingCorner = false;
            setHorizontal.accept(false);
            apply(FloatingHubConfig.DEFAULT);
            showMain();
        });
        reset.setBackground(WorkbenchUi.touch(c, 0, 24));
        reset.setTextColor(SECONDARY);
        reset.setPadding(dp(4), 0, dp(4), 0);
        reset.setContentDescription("恢复默认");
        reset.setText(withIcon("恢复默认", Kind.RESET, SECONDARY, false));
        done = dialog.action("完成", true, this::finish);
        done.setBackground(WorkbenchUi.touch(c, ACCENT, 24));
        done.setTextSize(16);
        ((LayoutParams) done.getLayoutParams()).weight = 1.45f;
        if (compact) {
            reset.getLayoutParams().height = done.getLayoutParams().height = dp(42);
            done.setPadding(dp(4), 0, dp(4), 0);
        }
        selected = current.get().contains(Action.SWITCH_MODE) ? Action.SWITCH_MODE : null;
        showMain();
    }

    private void apply(FloatingHubConfig next) {
        if (!next.equals(current.get())) onChange.accept(next);
    }

    private void finish() {
        if (subpage) showMain();
        else if (onBack != null) dialog.replaceWith(onBack);
        else dialog.dismiss();
    }

    private void header(String title) {
        LinearLayout bar = row();
        if (subpage || onBack != null) {
            String target = subpage ? TITLE : "全部设置";
            View back = WorkbenchUi.iconButton(c, Kind.BACK, "返回" + target);
            back.setOnClickListener(v -> dialog.onBackPressed());
            bar.addView(back, square(40));
        }
        TextView name = bold(title, 20);
        name.setPadding(dp(5), 0, 0, 0);
        bar.addView(name, weight());
        View close = WorkbenchUi.iconButton(c, Kind.CLOSE, "关闭" + title);
        close.setBackground(WorkbenchUi.touch(c, WorkbenchUi.FIELD, 20));
        close.setOnClickListener(v -> dialog.dismiss());
        bar.addView(close, square(40));
        dialog.setStickyHeader(bar);
    }

    private void showMain() {
        subpage = false;
        header(TITLE);
        reset.setVisibility(View.VISIBLE);
        ((LayoutParams) done.getLayoutParams()).leftMargin = dp(10);
        done.setText(onBack == null ? "完成" : "完成并返回");
        dialog.body.removeAllViews();
        dialog.body.addView(main);
        bindPlacement();
        bindActions();
        dialog.scrollToStart();
    }

    private LinearLayout page(String title, String button) {
        subpage = true;
        choosingCorner = false;
        dialog.inlineBackAction(this::showMain);
        header(title);
        reset.setVisibility(View.GONE);
        ((LayoutParams) done.getLayoutParams()).leftMargin = 0;
        done.setText(button);
        dialog.body.removeAllViews();
        LinearLayout page = WorkbenchUi.column(c);
        page.setPadding(dp(4), dp(14), dp(4), dp(6));
        dialog.body.addView(page);
        dialog.scrollToStart();
        return page;
    }

    private void bindPlacement() {
        FloatingHubConfig cfg = current.get();
        Placement place = cfg.placement;
        placementBox.removeAllViews();
        dialog.inlineBackAction(choosingCorner ? () -> toggleCorners(false) : this::finish);
        String location = liveLocation.get();
        if (location == null || location.isEmpty()) location = place.label;
        TextView status = text(location, 12.5f, SECONDARY);
        status.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        glyph(status, Kind.LOCATION, 15, SECONDARY, false);
        placementBox.addView(heading("停靠位置", status));
        LinearLayout track = track(0xff2b2e34, 4);
        boolean corner = choosingCorner || place.isCorner();
        track.addView(choice("自动", !choosingCorner && place == Placement.AUTO, 39,
                () -> place(Placement.AUTO)), weight());
        TextView fixed = choice("固定角落", corner, 39, () -> toggleCorners(!choosingCorner));
        fixed.setText(withIcon("固定角落", choosingCorner ? Kind.CHEVRON_UP : Kind.CHEVRON_DOWN,
                fixed.getCurrentTextColor(), true));
        fixed.setContentDescription(choosingCorner ? "收起角落选择" : "固定角落，展开选择");
        track.addView(fixed, weight());
        track.addView(choice("自由贴边", !choosingCorner && place == Placement.FREE_EDGE, 39,
                () -> place(Placement.FREE_EDGE)), weight());
        placementBox.addView(track, below(compact ? 6 : 11));
        if (choosingCorner) {
            for (boolean bottom : new boolean[]{false, true}) {
                LinearLayout line = row();
                line.addView(corner(Placement.corner(false, bottom), place), weight());
                line.addView(corner(Placement.corner(true, bottom), place), weight(8));
                placementBox.addView(line, below(8));
            }
        }
        LinearLayout styles = row();
        styles.setMinimumHeight(dp(compact ? 39 : 44));
        styles.setBackground(WorkbenchUi.touch(c, 0, 10));
        styles.addView(text("贴边样式", 15, INK), weight());
        TextView value = text(styleLabel(cfg.idleStyle) + (horizontal.get() ? " · 横向" : " · 纵向"), 13, SECONDARY);
        glyph(value, Kind.NEXT, 15, SECONDARY, true);
        styles.addView(value);
        styles.setOnClickListener(v -> showStyles());
        placementBox.addView(styles, below(compact ? 0 : 4));
        placementBox.setPadding(0, 0, 0, dp(compact ? 1 : 5));
    }

    private void toggleCorners(boolean open) {
        choosingCorner = open;
        bindPlacement();
        bindActions();
    }

    private void place(Placement place) {
        FloatingHubConfig cfg = current.get();
        apply(place == Placement.FREE_EDGE && cfg.placement.isCorner()
                ? cfg.withPlacementAndPosition(place, cfg.effectiveDockedRight(), cfg.effectiveVerticalFraction())
                : cfg.withPlacement(place));
        toggleCorners(false);
    }

    private View corner(Placement option, Placement currentPlace) {
        LinearLayout cell = row();
        cell.setGravity(Gravity.CENTER);
        cell.setMinimumHeight(dp(44));
        cell.setSelected(currentPlace == option);
        cell.setBackground(WorkbenchUi.touchBorder(c, CARD, cell.isSelected() ? ACCENT : 0, 12));
        FrameLayout screen = new FrameLayout(c);
        screen.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        GradientDrawable outline = WorkbenchUi.shape(c, 0, 4);
        outline.setStroke(dp(1), SECONDARY);
        screen.setBackground(outline);
        screen.setPadding(dp(3), dp(3), dp(3), dp(3));
        View mark = new View(c);
        mark.setBackground(WorkbenchUi.shape(c, INK, 3));
        int gravity = (option.isRight() ? Gravity.END : Gravity.START)
                | (option.isBottom() ? Gravity.BOTTOM : Gravity.TOP);
        screen.addView(mark, new FrameLayout.LayoutParams(dp(7), dp(4), gravity));
        cell.addView(screen, new LayoutParams(dp(23), dp(18)));
        TextView title = text(option.label, 14, INK);
        title.setPadding(dp(10), 0, 0, 0);
        cell.addView(title);
        cell.setOnClickListener(v -> place(option));
        return cell;
    }

    private void bindActions() {
        List<Action> actions = current.get().verticalOrderedActions();
        if (!actions.contains(selected)) selected = null;
        count.setText(String.format(java.util.Locale.ROOT, "%d / %d", actions.size(), FloatingHubConfig.MAX_ACTIONS));
        preview.removeAllViews();
        slots.removeAllViews();
        for (int i = 0; i < FloatingHubConfig.MAX_ACTIONS; i++) {
            Action action = i < actions.size() ? actions.get(i) : null;
            if (action != null) {
                if (i != 0) {
                    View line = new View(c);
                    line.setBackgroundColor(WorkbenchUi.RIM);
                    LayoutParams lp = new LayoutParams(dp(1), dp(18));
                    lp.leftMargin = lp.rightMargin = dp(4);
                    preview.addView(line, lp);
                }
                boolean highlight = !choosingCorner && (selected == action || selected == null && i == 0);
                ImageView icon = WorkbenchUi.icon(c, WorkbenchFloatingHub.iconFor(action), INK);
                icon.setPadding(dp(9), dp(9), dp(9), dp(9));
                icon.setBackground(WorkbenchUi.touch(c, highlight ? 0x20ffffff : 0, 22));
                icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
                icon.setContentDescription("设置" + action.label);
                icon.setOnClickListener(v -> select(action));
                preview.addView(icon, square(compact ? 37 : 41));
            }
            slots.addView(i <= actions.size() ? slot(action) : new View(c), weight());
        }
        showDetail();
    }

    private View slot(Action action) {
        boolean active = action != null && action == selected && !choosingCorner;
        boolean add = action == null;
        String label = add ? "添加" : action.label;
        FrameLayout cell = new FrameLayout(c);
        LinearLayout button = WorkbenchUi.column(c);
        button.setPadding(0, dp(10), 0, 0);
        button.setGravity(Gravity.CENTER);
        button.setSelected(active);
        button.setContentDescription(add ? "添加快捷按钮" : label + (active ? "，收起设置" : "，展开设置"));
        ImageView icon = WorkbenchUi.icon(c, add ? Kind.PLUS : WorkbenchFloatingHub.iconFor(action),
                add ? SECONDARY : active ? ON_ACCENT : INK);
        icon.setPadding(dp(11), dp(11), dp(11), dp(11));
        GradientDrawable tile = WorkbenchUi.shape(c, add ? 0 : active ? ACCENT : TILE, 15);
        if (add) tile.setStroke(dp(1), 0xff858b96, dp(3), dp(3));
        icon.setBackground(tile);
        button.addView(icon, square(compact ? 42 : 46));
        TextView name = text(label, compact ? 12 : 12.5f, add ? SECONDARY : INK);
        name.setGravity(Gravity.CENTER);
        if (active) name.setTypeface(MEDIUM);
        button.addView(name, below(compact ? 4 : 6));
        button.setOnClickListener(v -> {
            if (add) chooseAction(null);
            else select(action);
        });
        cell.addView(button, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        if (!add) {
            boolean locked = action == Action.MENU;
            FrameLayout badge = new FrameLayout(c);
            GradientDrawable dot = WorkbenchUi.shape(c, locked ? 0xff41444d : 0xff555964, 12);
            dot.setStroke(dp(2), PANEL);
            FrameLayout ball = new FrameLayout(c);
            ball.setBackground(dot);
            View symbol = locked ? WorkbenchUi.icon(c, Kind.LOCK, INK) : new View(c);
            if (!locked) symbol.setBackground(WorkbenchUi.shape(c, INK, 1));
            ball.addView(symbol, new FrameLayout.LayoutParams(dp(locked ? 12 : 9),
                    dp(locked ? 12 : 2), Gravity.CENTER));
            badge.addView(ball, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            if (!locked) {
                badge.setContentDescription("移除" + label);
                badge.setOnClickListener(v -> {
                    FloatingHubConfig cfg = current.get();
                    if (cfg.contains(action)) apply(cfg.toggleAction(action));
                    if (choosingCorner) toggleCorners(false);
                    else bindActions();
                });
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(32), dp(32),
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = -dp(3);
            badge.setTranslationX(dp(18));
            cell.addView(badge, lp);
        }
        return cell;
    }

    private void select(Action action) {
        if (selected == action && !choosingCorner) {
            // On short screens the selected preview can be visible while its controls are below the fold.
            Rect visible = new Rect();
            if (!detail.getLocalVisibleRect(visible) || visible.bottom < dp(60)) {
                scrollToDetail();
                return;
            }
            selected = null;
        } else {
            selected = action;
        }
        if (choosingCorner) toggleCorners(false);
        else bindActions();
        if (selected != null) revealDetail();
    }

    private void showDetail() {
        detail.removeAllViews();
        detail.setVisibility(selected == null || choosingCorner ? View.GONE : View.VISIBLE);
        if (detail.getVisibility() == View.GONE) return;
        LinearLayout pointer = row();
        int index = current.get().verticalOrderedActions().indexOf(selected);
        for (int i = 0; i < FloatingHubConfig.MAX_ACTIONS; i++) {
            FrameLayout space = new FrameLayout(c);
            if (i == index) {
                View tip = new View(c);
                tip.setBackground(WorkbenchUi.shape(c, CARD, 3));
                tip.setRotation(45);
                space.addView(tip, new FrameLayout.LayoutParams(dp(14), dp(14),
                        Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM));
                tip.setTranslationY(dp(7));
            }
            pointer.addView(space, new LayoutParams(0, dp(compact ? 10 : 14), 1));
        }
        detail.addView(pointer);
        LinearLayout card = WorkbenchUi.column(c);
        int inset = dp(compact ? 10 : 13);
        card.setPadding(inset, dp(compact ? 7 : 10), inset, dp(compact ? 4 : 9));
        card.setBackground(WorkbenchUi.shape(c, CARD, 17));
        detail.addView(card);
        if (selected == Action.SWITCH_MODE) {
            modeSettings(card);
        } else {
            boolean fixed = selected == Action.MENU;
            card.addView(heading(selected.label, fixed ? text("固定", 13, SECONDARY)
                    : link("更换按钮", () -> chooseAction(selected))));
            TextView description = text(fixed ? "打开工作台主菜单。此按钮固定在第一位。" : selected.detail,
                    13, SECONDARY);
            description.setPadding(0, dp(4), 0, dp(5));
            card.addView(description);
        }
    }

    private void revealDetail() {
        detail.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                                                 int oldL, int oldT, int oldR, int oldB) {
                view.removeOnLayoutChangeListener(this);
                scrollToDetail();
            }
        });
    }

    private void scrollToDetail() {
        Rect bounds = new Rect();
        detail.getDrawingRect(bounds);
        detail.requestRectangleOnScreen(bounds, true);
    }

    private void modeSettings(LinearLayout card) {
        boolean quick = current.get().switchModeBehavior == SwitchModeBehavior.QUICK_SWITCH;
        LinearLayout top = row();
        LinearLayout track = track(PANEL, 3);
        track.addView(choice("一键切换", quick, 34,
                () -> behavior(SwitchModeBehavior.QUICK_SWITCH)), weight());
        track.addView(choice("弹出菜单", !quick, 34,
                () -> behavior(SwitchModeBehavior.PICKER_MENU)), weight());
        top.addView(track, weight());
        TextView change = link("更换按钮", () -> chooseAction(Action.SWITCH_MODE));
        change.setPadding(dp(compact ? 5 : 9), 0, 0, 0);
        top.addView(change);
        card.addView(top);
        if (!quick) {
            card.addView(text("点按后从菜单中选择工作台模式。", 13, SECONDARY), below(10));
            return;
        }
        TextView hint = text("依次点选至少 2 项", 12, SECONDARY);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout title = row();
        title.addView(bold("切换顺序", 14), weight());
        title.addView(hint);
        card.addView(title, below(compact ? 6 : 11));

        // Keep the targets fixed as the sequence changes, including when TalkBack has focus.
        List<Runnable> updates = new ArrayList<>();
        List<WorkspaceModeSpec> modes = WorkspaceModeSpec.availableSpecs();
        for (int i = 0; i < modes.size(); i += 2) {
            LinearLayout pair = row();
            for (int j = i; j < i + 2; j++) {
                if (j == modes.size()) {
                    pair.addView(new View(c), weight());
                    break;
                }
                WorkspaceModeSpec mode = modes.get(j);
                LinearLayout item = row();
                item.setMinimumHeight(dp(compact ? 34 : 39));
                item.setBackground(WorkbenchUi.touch(c, 0, 9));
                TextView number = text("", 12, ON_ACCENT);
                number.setGravity(Gravity.CENTER);
                number.setTypeface(MEDIUM);
                item.addView(number, square(19));
                TextView name = text(mode.label, 13.5f, INK);
                name.setPadding(dp(8), 0, 0, 0);
                item.addView(name, weight());
                updates.add(() -> {
                    int index = current.get().quickSwitchIndex(mode.mode);
                    boolean checked = index >= 0;
                    String rank = checked ? String.valueOf(index + 1) : "";
                    number.setText(rank);
                    GradientDrawable circle = WorkbenchUi.shape(c, checked ? ACCENT : 0, 10);
                    if (!checked) circle.setStroke(dp(1), 0xff858b96);
                    number.setBackground(circle);
                    name.setTextColor(checked ? INK : SECONDARY);
                    name.setTypeface(checked ? MEDIUM : Typeface.DEFAULT);
                    item.setSelected(checked);
                    item.setContentDescription(mode.label + (checked ? "，第 " + rank + " 项" : "，未加入一键切换"));
                });
                item.setOnClickListener(v -> {
                    FloatingHubConfig cfg = current.get();
                    FloatingHubConfig next = cfg.toggleQuickSwitchMode(mode.mode);
                    if (cfg == next) {
                        hint.setText("请先添加其他模式");
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        return;
                    }
                    apply(next);
                    hint.setText("依次点选至少 2 项");
                    updates.forEach(Runnable::run);
                });
                pair.addView(item, weight());
            }
            card.addView(pair);
        }
        updates.forEach(Runnable::run);
    }

    private void behavior(SwitchModeBehavior next) {
        if (current.get().switchModeBehavior == next) return;
        apply(current.get().withSwitchModeBehavior(next));
        showDetail();
        if (next == SwitchModeBehavior.QUICK_SWITCH) revealDetail();
    }

    private void chooseAction(Action old) {
        LinearLayout page = page(old == null ? "添加快捷按钮" : "更换按钮", "取消");
        page.addView(text(old == null ? "选择要添加的按钮" : "将「" + old.label + "」换为", 13, SECONDARY));
        LinearLayout list = WorkbenchUi.column(c);
        list.setBackground(WorkbenchUi.shape(c, CARD, 16));
        page.addView(list, below(10));
        for (Action action : Action.values()) {
            if (current.get().contains(action)) continue;
            if (list.getChildCount() > 0) dialog.groupDivider(list);
            LinearLayout item = row();
            item.setMinimumHeight(dp(48));
            item.setPadding(dp(13), 0, dp(13), 0);
            item.setBackground(WorkbenchUi.touch(c, 0, 12));
            item.addView(WorkbenchUi.icon(c, WorkbenchFloatingHub.iconFor(action), INK), square(21));
            item.addView(text(action.label, 15, INK), weight(12));
            item.addView(WorkbenchUi.icon(c, Kind.NEXT, SECONDARY), square(17));
            item.setOnClickListener(v -> {
                FloatingHubConfig cfg = current.get();
                if (!cfg.contains(action)) {
                    apply(old == null ? cfg.toggleAction(action) : cfg.replaceAction(old, action));
                }
                selected = action;
                showMain();
                revealDetail();
            });
            list.addView(item);
        }
    }

    private String styleLabel(IdleStyle style) {
        return style == IdleStyle.EDGE_BAR ? "收为细条" : "半透明胶囊";
    }

    private void showStyles() {
        LinearLayout page = page("贴边样式", "完成");
        LinearLayout options = row();
        for (IdleStyle style : IdleStyle.values()) {
            LinearLayout tile = WorkbenchUi.column(c);
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(9), dp(9), dp(9), dp(13));
            tile.setSelected(style == current.get().idleStyle);
            tile.setBackground(WorkbenchUi.touchBorder(c, CARD, tile.isSelected() ? ACCENT : 0, 16));
            FrameLayout sample = new FrameLayout(c);
            sample.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            sample.setBackground(WorkbenchUi.shape(c, 0xff444850, 12));
            sample.setPadding(dp(4), dp(4), dp(4), dp(4));
            int edge = Gravity.CENTER_VERTICAL | (current.get().effectiveDockedRight() ? Gravity.END : Gravity.START);
            if (style == IdleStyle.EDGE_BAR) {
                View strip = new View(c);
                strip.setBackground(WorkbenchUi.shape(c, ACCENT, 3));
                sample.addView(strip, new FrameLayout.LayoutParams(dp(4), dp(55), edge));
            } else {
                LinearLayout pill = horizontal.get() ? row() : WorkbenchUi.column(c);
                pill.setPadding(dp(8), dp(7), dp(8), dp(7));
                pill.setBackground(WorkbenchUi.shape(c, 0x99161a22, 20));
                for (Action action : current.get().verticalOrderedActions()) {
                    pill.addView(WorkbenchUi.icon(c, WorkbenchFloatingHub.iconFor(action), ACCENT),
                            new LayoutParams(dp(horizontal.get() ? 24 : 19), dp(29)));
                }
                sample.addView(pill, new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, edge));
            }
            tile.addView(sample, new LayoutParams(MATCH_PARENT, dp(160)));
            WorkbenchUi.space(tile, 12);
            TextView caption = text(styleLabel(style), 14, INK);
            caption.setGravity(Gravity.CENTER);
            tile.addView(caption);
            tile.setOnClickListener(v -> {
                if (!tile.isSelected()) {
                    apply(current.get().withIdleStyle(style));
                    showStyles();
                }
            });
            options.addView(tile, weight(options.getChildCount() == 0 ? 0 : 10));
        }
        page.addView(options);
        page.addView(text(current.get().idleStyle.detail, 13, SECONDARY), below(12));
        page.addView(bold("悬浮胶囊展开方向", 15), below(18));
        WorkbenchUi.Choices direction = new WorkbenchUi.Choices(c, new String[]{"纵向", "横向"},
                horizontal.get() ? 1 : 0, index -> {
                    setHorizontal.accept(index == 1);
                    showStyles();
                });
        page.addView(direction, below(8));
        page.addView(text("空间不足时暂用纵向。台前调度的横向工具条不受影响。", 13, SECONDARY), below(8));
    }

    private LinearLayout heading(String title, View value) {
        LinearLayout line = row();
        line.setMinimumHeight(dp(24));
        line.addView(bold(title, 16), weight());
        line.addView(value);
        return line;
    }

    private LinearLayout track(int color, int padding) {
        LinearLayout group = row();
        group.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        group.setBackground(WorkbenchUi.shape(c, color, 14));
        return group;
    }

    private TextView choice(String label, boolean selected, int height, Runnable action) {
        TextView view = text(label, compact ? 13 : 14, selected ? ON_ACCENT : SECONDARY);
        if (selected) view.setTypeface(MEDIUM);
        view.setGravity(Gravity.CENTER);
        view.setSelected(selected);
        view.setMinimumHeight(dp(height));
        view.setBackground(WorkbenchUi.touch(c, selected ? ACCENT : 0, 10));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private TextView link(String label, Runnable action) {
        TextView value = text(label, compact ? 12 : 13, SECONDARY);
        glyph(value, Kind.NEXT, 15, SECONDARY, true);
        value.setMinimumHeight(dp(40));
        value.setBackground(WorkbenchUi.touch(c, 0, 12));
        value.setOnClickListener(v -> action.run());
        return value;
    }

    private CharSequence withIcon(String label, Kind kind, int color, boolean after) {
        WorkbenchIcon icon = new WorkbenchIcon(kind, color);
        int size = dp(after ? 13 : 18);
        icon.setBounds(0, 0, size, size);
        SpannableString text = new SpannableString(after ? label + "  \uFFFC" : "\uFFFC  " + label);
        int start = after ? text.length() - 1 : 0;
        text.setSpan(new ImageSpan(icon, ImageSpan.ALIGN_CENTER), start, start + 1, 0);
        return text;
    }

    private void glyph(TextView view, Kind kind, int size, int color, boolean after) {
        WorkbenchIcon icon = new WorkbenchIcon(kind, color);
        icon.setBounds(0, 0, dp(size), dp(size));
        view.setCompoundDrawablePadding(dp(4));
        view.setCompoundDrawablesRelative(after ? null : icon, null, after ? icon : null, null);
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(c);
        line.setBaselineAligned(false);
        line.setGravity(Gravity.CENTER_VERTICAL);
        return line;
    }

    private TextView bold(String label, int sp) {
        TextView view = text(label, sp, INK);
        view.setTypeface(MEDIUM);
        return view;
    }

    private TextView text(String label, float sp, int color) {
        return WorkbenchUi.text(c, label, sp, color);
    }

    private LayoutParams below(int margin) {
        LayoutParams lp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        lp.topMargin = dp(margin);
        return lp;
    }

    private LayoutParams weight() { return weight(0); }

    private LayoutParams weight(int left) {
        LayoutParams lp = new LayoutParams(0, WRAP_CONTENT, 1);
        lp.leftMargin = dp(left);
        return lp;
    }

    private LayoutParams square(int size) { return new LayoutParams(dp(size), dp(size)); }

    private int dp(float value) { return WorkbenchUi.dp(c, value); }
}
