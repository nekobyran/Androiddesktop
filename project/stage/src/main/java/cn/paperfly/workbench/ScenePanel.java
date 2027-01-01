package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.SceneLibrary;
import cn.paperfly.workbench.model.ScenePreset;
import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Detached editor. Choosing, swapping and saving slots cannot modify the running draft. */
final class ScenePanel {
    interface Host {
        void apply(ScenePreset preset);
        void save(ScenePreset preset);
        void remove(String id);
    }

    private final Activity activity;
    private final Consumer<Dialog> show;
    private final Supplier<List<String>> recent;
    private final WorkspaceDefinition current;
    private final SceneLibrary library;
    private final Host host;
    private final android.view.View anchor;
    private final Runnable onBack;
    private final WorkspaceCard[] selected = new WorkspaceCard[3];
    private ScenePreset source;
    private int count, percent;

    ScenePanel(Activity activity, Consumer<Dialog> show, Supplier<List<String>> recent,
               WorkspaceDefinition current, SceneLibrary library, Host host) {
        this(activity, null, show, recent, current, library, host, null);
    }

    ScenePanel(Activity activity, android.view.View anchor, Consumer<Dialog> show, Supplier<List<String>> recent,
               WorkspaceDefinition current, SceneLibrary library, Host host, Runnable onBack) {
        this.activity = activity;
        this.anchor = anchor;
        this.show = show;
        this.recent = recent;
        this.current = current;
        this.library = library;
        this.host = host;
        this.onBack = onBack;
    }

    void display() {
        WorkbenchDialog d = dialog("场景预设", "先选布局，再为每一格选应用。预览不会启动应用。");
        if (anchor != null) d.anchoredTo(anchor);
        if (onBack != null) {
            d.backAction("主菜单", onBack);
            d.action("返回主菜单", false, () -> d.runAfterDismiss(onBack));
        }
        for (ScenePreset.Kind kind : ScenePreset.Kind.values()) {
            ScenePreset preset = ScenePreset.template(kind);
            boolean video = kind == ScenePreset.Kind.VIDEO;
            d.row(video ? WorkbenchIcon.Kind.LIVE : WorkbenchIcon.Kind.LAYOUT_GRID,
                    preset.name, video ? "固定视频，另一格轮换应用" : "日常应用配一个或两个固定游戏位",
                    true, false, () -> start(preset));
            d.body.addView(previews(preset, preset.percent, 2, slot -> d.runAfterDismiss(() -> start(preset))));
        }
        if (!library.saved.isEmpty()) {
            d.divider();
            d.body.addView(label("我的场景", 15));
            for (ScenePreset s : library.saved)
                d.row(WorkbenchIcon.Kind.COLLECTION, s.name, s.cards.isEmpty() ? "仅布局 · 选好应用后使用"
                        : summary(s), true, false, () -> start(s));
        }
        show.accept(d);
    }

    private String summary(ScenePreset preset) {
        List<String> names = new ArrayList<>();
        for (WorkspaceCard card : preset.cards) names.add(cardName(card));
        return String.join(" · ", names);
    }

    private void start(ScenePreset preset) {
        source = preset;
        count = preset.slots;
        percent = preset.percent;
        for (int i = 0; i < selected.length; i++) selected[i] = i < preset.cards.size() ? preset.cards.get(i) : null;
        edit();
    }

    private void edit() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        WorkbenchDialog d = dialog(source.name, "固定只影响换窗。游戏失焦或切到后台后可能暂停，多窗运行会增加耗电。");
        LinearLayout preview = previews(source, percent, count, i -> d.runAfterDismiss(() -> choose(i)));
        d.body.addView(preview);
        for (int i = 0; i < count; i++) {
            int index = i;
            d.row(source.fixed(i) ? WorkbenchIcon.Kind.PIN : WorkbenchIcon.Kind.SWITCH_MODE,
                    role(source, i) + (source.fixed(i) ? " · 固定" : " · 轮换"),
                    selected[i] == null ? "选择应用或整张卡片" : cardName(selected[i]),
                    true, false, () -> choose(index));
        }
        TextView ratio = label(ratio(), 14);
        d.body.addView(ratio);
        SeekBar slider = new SeekBar(activity);
        slider.setMax(44);
        slider.setProgress(percent - 28);
        slider.setContentDescription("第一格占比");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                percent = 28 + value;
                ratio.setText(ratio());
                for (int i = 0; i < preview.getChildCount(); i++) {
                    LinearLayout example = (LinearLayout) preview.getChildAt(i);
                    ((LinearLayout.LayoutParams)example.getChildAt(0).getLayoutParams()).weight = percent;
                    ((LinearLayout.LayoutParams)example.getChildAt(1).getLayoutParams()).weight = 100 - percent;
                }
                preview.requestLayout();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        d.body.addView(slider, new LinearLayout.LayoutParams(-1, dp(40)));
        for (int i = 1; i < count; i++) {
            int other = i;
            d.row(WorkbenchIcon.Kind.SWAP_SIDE, count == 2 ? "交换应用" : "交换第 " + i + "、" + (i+1) + " 格应用",
                    null, false, false, () -> {
                        WorkspaceCard prior = selected[other-1];
                        selected[other-1] = selected[other];
                        selected[other] = prior;
                        edit();
                    });
        }
        if (source.kind == ScenePreset.Kind.GAME)
            d.row(count == 2 ? WorkbenchIcon.Kind.PLUS : WorkbenchIcon.Kind.REMOVE,
                    count == 2 ? "添加第二个游戏位" : "去掉第二个游戏位", null, false, false,
                    () -> { count = count == 2 ? 3 : 2; edit(); });
        if (library.saved.contains(source))
            d.row(WorkbenchIcon.Kind.TRASH, "删除此场景", null, false, true, () -> {
                WorkbenchDialog confirm = dialog("删除「" + source.name + "」？", "当前窗口和应用组合都会保留。");
                confirm.action("取消", false, () -> confirm.runAfterDismiss(this::edit));
                confirm.action("删除", true, () -> confirm.runAfterDismiss(() -> host.remove(source.id)));
                show.accept(confirm);
            });
        d.action("另存为我的场景", false, () -> d.runAfterDismiss(this::save));
        d.action("立即使用", true, () -> {
            ScenePreset ready = collect(true);
            if (ready != null) d.runAfterDismiss(() -> host.apply(ready));
        });
        show.accept(d);
    }

    private ScenePreset collect(boolean bound) {
        List<WorkspaceCard> cards = new ArrayList<>();
        if (bound) for (int i = 0; i < count; i++) {
            if (selected[i] == null) { toast("请先选择第 " + (i + 1) + " 格应用"); return null; }
            cards.add(selected[i]);
        }
        try { return new ScenePreset(source.id, source.name, source.kind, count, percent, cards); }
        catch (IllegalArgumentException error) { toast("各格不能重复使用同一个窗口"); return null; }
    }

    private void save() {
        WorkbenchDialog d = dialog("另存为我的场景", "仅存布局时，下次使用可重新选择应用。");
        EditText name = WorkbenchUi.input(d.getContext(), "场景名称");
        name.setText(source.name);
        name.setSelectAllOnFocus(true);
        d.body.addView(name);
        d.action("仅存布局", false, () -> saveNamed(d, name, false));
        d.action("连同应用保存", true, () -> saveNamed(d, name, true));
        d.row(WorkbenchIcon.Kind.BACK, "返回编辑", null, false, false, this::edit);
        show.accept(d);
    }

    private void saveNamed(WorkbenchDialog d, EditText name, boolean apps) {
        String text = name.getText().toString().trim();
        if (text.isEmpty()) { name.setError("请输入场景名称"); return; }
        ScenePreset ready = collect(apps);
        if (ready != null) d.runAfterDismiss(() -> host.save(ready.saveAs(text, apps)));
    }

    private void choose(int slot) {
        WorkbenchDialog d = dialog(role(source, slot), "选用已有卡片会保留其中的分屏与比例。");
        d.row(WorkbenchIcon.Kind.APPS, "从应用列表选择", null, true, false, () -> pick(slot));
        for (WorkspaceCard card : current.cards)
            d.row(WorkbenchIcon.Kind.COLLECTION, cardName(card), null, false, false, () -> assign(slot, card));
        d.action("返回编辑", false, () -> d.runAfterDismiss(this::edit));
        show.accept(d);
    }

    private void assign(int slot, WorkspaceCard card) {
        for (int i = 0; i < count; i++)
            if (i != slot && selected[i] != null && selected[i].id.equals(card.id)) selected[i] = selected[slot];
        selected[slot] = card;
        edit();
    }

    private void pick(int slot) {
        AppPanel panel = new AppPanel(activity, new AppPanel.Host() {
            public List<AppPanel.Item> selected() { return Collections.emptyList(); }
            public boolean supportsClones() { return true; }
            public void add(String component) { add(component, 0); }
            public void add(String component, int user) {
                AppTarget next = new AppTarget(component, user);
                for (WorkspaceCard c : current.cards) for (AppTarget app : c.apps)
                    if (app.userId == user && app.packageName.equals(next.packageName) && !app.additionalInstance()) {
                        assign(slot, c);
                        return;
                    }
                assign(slot, WorkspaceCard.single(UUID.randomUUID().toString(), next));
            }
            public void remove(int id) {}
            public void move(int id, int delta) {}
            public void select(int id) {}
        }).forWorkbench(recent);
        show.accept(panel);
    }

    private String cardName(WorkspaceCard card) {
        PackageManager packages = activity.getPackageManager();
        List<String> names = new ArrayList<>();
        for (AppTarget app : card.apps) {
            ActivityInfo info = AppLaunchEntries.find(packages, ComponentName.unflattenFromString(app.component));
            names.add((info == null ? app.packageName + " · 暂不可用" : AppLaunchEntries.label(packages, info))
                    + (app.userId == 0 ? "" : " · 分身"));
        }
        return String.join(" + ", names);
    }

    private String role(ScenePreset preset, int slot) {
        if (preset.kind == ScenePreset.Kind.VIDEO) return slot == 0 ? "视频" : "日常";
        return slot == 0 ? "日常" : slot == 1 ? "游戏" : "游戏 2";
    }

    private LinearLayout previews(ScenePreset preset, int value, int slots, Consumer<Integer> click) {
        LinearLayout strip = new LinearLayout(activity);
        strip.setGravity(Gravity.CENTER);
        for (boolean portrait : new boolean[]{false,true}) {
            LinearLayout frame = new LinearLayout(activity);
            frame.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            frame.setBackground(WorkbenchUi.shape(activity, 0x33ffffff, 12));
            frame.setPadding(dp(3), dp(3), dp(3), dp(3));
            frame.addView(tile(preset, 0, click), fraction(portrait, value));
            if (slots == 2) frame.addView(tile(preset, 1, click), fraction(portrait, 100-value));
            else {
                LinearLayout secondary = new LinearLayout(activity);
                secondary.setOrientation(portrait ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
                for (int i = 1; i < 3; i++) secondary.addView(tile(preset, i, click), fraction(!portrait, 1));
                frame.addView(secondary, fraction(portrait, 100-value));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(portrait ? 106 : 88), portrait ? 1 : 1.75f);
            lp.setMargins(dp(5),dp(4),dp(5),dp(4));
            strip.addView(frame, lp);
        }
        return strip;
    }

    private LinearLayout.LayoutParams fraction(boolean portrait, float value) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(portrait ? -1 : 0, portrait ? 0 : -1, value);
        lp.setMargins(dp(1), dp(1), dp(1), dp(1));
        return lp;
    }

    private TextView tile(ScenePreset preset, int slot, Consumer<Integer> click) {
        TextView view = WorkbenchUi.text(activity, role(preset, slot), 12, WorkbenchUi.INK);
        view.setGravity(Gravity.CENTER);
        view.setMaxLines(1);
        view.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        view.setBackground(WorkbenchUi.touch(activity, preset.fixed(slot) ? 0xff22665f : 0xff364965, 8));
        view.setOnClickListener(v -> click.accept(slot));
        return view;
    }

    private TextView label(String text, int size) {
        TextView v = WorkbenchUi.text(activity, text, size, WorkbenchUi.INK);
        v.setPadding(dp(12), dp(10), dp(12), dp(6));
        return v;
    }
    private String ratio() { return role(source, 0) + " " + percent + "%　·　另一侧 " + (100-percent) + "%"; }
    private WorkbenchDialog dialog(String title, String subtitle) {
        return new WorkbenchDialog(activity, title, subtitle, 440).panelSurface();
    }
    private int dp(float value) { return WorkbenchUi.dp(activity, value); }
    private void toast(String message) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show(); }
}
