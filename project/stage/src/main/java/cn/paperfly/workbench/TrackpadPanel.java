package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.model.TrackpadConfig;
import cn.paperfly.workbench.model.TrackpadConfig.Action;
import cn.paperfly.workbench.model.TrackpadConfig.Option;
import cn.paperfly.workbench.model.TrackpadConfig.Preset;
import cn.paperfly.workbench.model.TrackpadConfig.SwipeDirection;
import java.util.function.Consumer;

/** Companion-only settings. Selections update in place so the phone can be used horizontally. */
final class TrackpadPanel {
    private final WorkbenchDialog dialog;
    private final Context context;
    private final Consumer<TrackpadConfig> apply;
    private final TextView description;
    private final LinearLayout priorityRow;
    private final TextView[] presets = new TextView[Preset.values().length];
    private final TextView[] directions = new TextView[SwipeDirection.values().length];
    private final TextView[] actions = new TextView[Action.values().length];
    private SwipeDirection selected = SwipeDirection.LEFT;
    private TrackpadConfig config;

    TrackpadPanel(Activity activity, TrackpadConfig initial, boolean conflict, boolean canPause,
                  Consumer<TrackpadConfig> apply, Runnable tutorial, Runnable back) {
        config = initial;
        this.apply = apply;
        dialog = new WorkbenchDialog(activity, "触控板手势", null, 460).panelSurface();
        dialog.backAction("外接显示器", back);
        context = dialog.getContext();
        LinearLayout mode = dialog.settingsGroup("手势方案", "外接大屏");
        LinearLayout presetRow = row(mode);
        for (Preset preset : Preset.values()) {
            presets[preset.ordinal()] = option(presetRow, preset.label, () -> update(config.withPreset(preset)));
        }
        description = note(mode, WorkbenchUi.MUTED_READABLE);
        description.setMinLines(2);
        priorityRow = WorkbenchUi.column(context);
        mode.addView(priorityRow);
        if (canPause || config.dragPriority) {
            toggle(priorityRow, "三指拖移优先", "使用外屏触控板时暂停手机的全部三指快捷手势，离开后恢复",
                    Option.DRAG_PRIORITY, config.dragPriority, true);
        }
        if (!canPause) {
            TextView warning = note(priorityRow, conflict ? 0xffffce91 : WorkbenchUi.MUTED_READABLE);
            warning.setText((conflict ? "检测到系统三指快捷手势，当前无法自动暂停。" : "若三指操作被系统拦截，")
                    + "可用单指双击，第二下按住拖移。");
        }
        toggle(mode, "纯触控板", "收起控制台，留出更大的操作区域", Option.PURE, config.pure, false);

        LinearLayout shortcuts = dialog.settingsGroup("轻扫快捷操作", "先选方向，再选动作");
        LinearLayout directionRow = row(shortcuts);
        for (SwipeDirection direction : SwipeDirection.values()) {
            directions[direction.ordinal()] = option(directionRow, "", () -> {
                selected = direction;
                refresh();
            });
        }
        LinearLayout actionRow = null;
        for (Action action : Action.values()) {
            if (action.ordinal() % 3 == 0) actionRow = row(shortcuts);
            actions[action.ordinal()] = option(actionRow, action.label, () -> update(config.withAction(selected, action)));
        }

        LinearLayout feel = dialog.settingsGroup("滚动与反馈", "即时生效");
        toggle(feel, "惯性滚动", "双指滑动后减速，轻触停下", Option.INERTIA, config.inertia, true);
        toggle(feel, "双指捏合", "在支持缩放的应用中，围绕光标缩放", Option.PINCH, config.pinch, true);
        toggle(feel, "双指双击缩放", "放大或缩小一档。关闭后双指轻点右键更快",
                Option.SMART_ZOOM, config.smartZoom, true);
        toggle(feel, "拖移振动", "抓取与放下时轻振，跟随系统触感设置", Option.HAPTICS, config.haptics, false);
        if (tutorial != null) dialog.action("重看手势", false, () -> dialog.runAfterDismiss(tutorial));
        dialog.action("完成", true, dialog::dismiss);
        refresh();
    }

    WorkbenchDialog dialog() { return dialog; }

    private void update(TrackpadConfig next) {
        config = next;
        apply.accept(next);
        refresh();
    }

    private void refresh() {
        for (Preset p : Preset.values()) highlight(presets[p.ordinal()], p == config.preset);
        priorityRow.setVisibility(config.preset == Preset.MAC ? android.view.View.VISIBLE : android.view.View.GONE);
        String fingers = config.preset == Preset.CLASSIC ? "三指" : "四指";
        String drag = config.preset == Preset.MAC
                ? "对准标题栏、侧栏卡片或文字三指拖移，350 毫秒内可续拖。" : "单指双击，第二下按住并拖移。";
        description.setText(drag + "\n" + fingers + "轻扫执行下方快捷操作。");

        String[] labels = {"向左", "向右", "向上", "向下"};
        for (SwipeDirection direction : SwipeDirection.values()) {
            TextView button = directions[direction.ordinal()];
            button.setText(labels[direction.ordinal()]);
            button.setContentDescription(fingers + button.getText() + "，" + config.action(direction).label);
            highlight(button, direction == selected);
        }
        for (Action a : Action.values()) highlight(actions[a.ordinal()], a == config.action(selected));
    }

    private void toggle(LinearLayout group, String label, String text, Option option, boolean enabled, boolean divider) {
        dialog.switchRowLive(group, null, label, text, enabled, divider, value -> update(config.with(option, value)));
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(context);
        row.setPadding(dp(8), dp(6), dp(8), dp(4));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private TextView note(LinearLayout group, int color) {
        TextView view = WorkbenchUi.text(context, "", 13, color);
        view.setPadding(dp(12), dp(5), dp(12), dp(7));
        view.setLineSpacing(0, 1.15f);
        group.addView(view);
        return view;
    }

    private TextView option(LinearLayout row, String label, Runnable action) {
        TextView button = WorkbenchUi.text(context, label, 13, WorkbenchUi.INK);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setMinHeight(dp(42));
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        row.addView(button, lp);
        return button;
    }

    private void highlight(TextView button, boolean selected) {
        button.setSelected(selected);
        button.setTextColor(selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK);
        button.setBackground(WorkbenchUi.touch(context, selected ? WorkbenchUi.ACCENT : WorkbenchUi.TILE, 10));
    }

    private int dp(int value) { return WorkbenchUi.dp(context, value); }
}
