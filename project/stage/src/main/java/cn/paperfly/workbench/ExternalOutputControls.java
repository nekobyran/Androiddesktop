package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayInfo;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayModeInfo;
import cn.paperfly.workbench.external.ExternalOutput;
import cn.paperfly.workbench.external.ExternalOutput.Preset;
import java.util.List;

/** Actual output first. A timing is one tap target, never two independently combinable pickers. */
@android.annotation.SuppressLint("ViewConstructor")
final class ExternalOutputControls extends LinearLayout {
    interface Actions {
        void onSelectOutput(Preset preset, DisplayModeInfo mode);
        void onToggleCapFourK(boolean enabled);
    }

    private final Actions actions;
    private final LinearLayout limits;
    private final TextView sharp;
    private final int stageEdge;

    ExternalOutputControls(Context c, Actions actions, DisplayInfo info, ExternalOutput output,
                           ExternalOutputOptions.Choices choices, ExternalOutputOptions.SystemAction system,
                           int stageEdge, boolean balanced) {
        super(c);
        this.actions = actions;
        this.stageEdge = stageEdge;
        setOrientation(VERTICAL);
        setPadding(dp(4), 0, dp(4), 0);
        LinearLayout current = row(this, 0);
        current.setBackground(WorkbenchUi.shape(c, WorkbenchUi.STATUS_ON_BG, 14));
        label(current, ExternalOutputOptions.signalLabel(info), 17, WorkbenchUi.INK, true);
        label(current, "当前输出", 12, WorkbenchUi.SUCCESS, false);
        DisplayModeInfo ceiling = output.highRefreshBelowNative();
        if (ceiling != null) {
            text(this, "高刷新率仅在 " + ceiling.width + " × " + ceiling.height + " 及以下提供（"
                    + ExternalDisplayPolicy.rateLabel(ceiling.refreshRate) + "）。"
                    + "可能受显示器、手机接口或线材带宽限制。若显示器标称原生分辨率支持高刷，"
                    + "可换用直连的 USB-C 转 DP 或 HDMI 2.1 线，避开带 USB 3.0 接口的扩展坞。");
        }
        if (system == ExternalOutputOptions.SystemAction.FOLLOW_ON_RECONNECT) {
            text(this, "下次连接时仍会尝试已保存的档位。");
            action(this, "以后跟随系统", () -> actions.onSelectOutput(Preset.SYSTEM, null));
        }
        timings(this, "本次连接已验证", choices.verified, false);
        timings(this, "可试切的档位", choices.common, false);
        if (!choices.more.isEmpty()) {
            LinearLayout other = expandable(c.getString(R.string.external_output_choices, choices.more.size()));
            timings(other, null, choices.more, false);
        }
        if (!choices.failed.isEmpty()) {
            LinearLayout rejected = expandable("本次未生效 · 可重试");
            timings(rejected, null, choices.failed, true);
        } else if (!choices.hasAlternatives()) {
            text(this, "可在外接显示器设置中调整桌面缩放。");
        }
        boolean eco = output.preset() == Preset.ECO;
        heading(this, "应用清晰度");
        limits = row(this, 6);
        limits.setPadding(dp(3), dp(3), dp(3), dp(3));
        limits.setBackground(WorkbenchUi.segmentedTrack(c, 12));
        button(limits, "均衡 · 2560", v -> actions.onToggleCapFourK(true));
        sharp = button(limits, "清晰", v -> actions.onToggleCapFourK(false));
        boolean adjustable = stageEdge > ExternalDisplayPolicy.FOUR_K_CANVAS_MAX_EDGE && !eco;
        limits.setVisibility(adjustable ? VISIBLE : GONE);
        text(this, eco ? "省电模式下应用长边最多 1920 像素。退出省电可恢复。"
                : adjustable ? "只调应用画面，数字为单窗长边像素上限。清晰档更耗电。"
                : "按窗口大小绘制，当前桌面无需提高像素上限。");
        setQuality(balanced);
        if (system == ExternalOutputOptions.SystemAction.RESTORE) {
            action(this, eco ? "退出省电，跟随系统" : "恢复系统输出", () -> actions.onSelectOutput(Preset.SYSTEM, null));
        }
        if (!choices.common.isEmpty() || !choices.verified.isEmpty() || (!eco && stageEdge > 1920)) {
            LinearLayout policies = WorkbenchUi.column(c);
            DisplayModeInfo auto = output.suggestion(Preset.AUTO);
            DisplayModeInfo fast = output.suggestion(Preset.FAST);
            policy(policies, choices, info, Preset.AUTO, auto, false);
            if (!ExternalOutput.sameSignal(auto, fast)) policy(policies, choices, info, Preset.FAST, fast, false);
            int presets = policies.getChildCount();
            if (!eco) policy(policies, choices, info, Preset.ECO, output.suggestion(Preset.ECO), stageEdge > 1920);
            if (policies.getChildCount() > 0) {
                boolean hasEco = policies.getChildCount() > presets;
                LinearLayout more = expandable(hasEco ? (presets == 0 ? "省电" : "自动选择与省电") : "自动选择");
                more.addView(policies);
                if (hasEco) text(more, "省电只在本次连接生效，应用长边最多 1920 像素。");
            }
        }
    }

    private void policy(LinearLayout parent, ExternalOutputOptions.Choices choices, DisplayInfo info,
                        Preset preset, DisplayModeInfo target, boolean changesQuality) {
        if (target == null || choices.failed.contains(target)
                || (ExternalOutput.matches(info, target) && !changesQuality)) return;
        action(parent, preset.label + "  ·  " + target.label(), () -> actions.onSelectOutput(preset, null));
    }

    private void timings(LinearLayout parent, String title, List<DisplayModeInfo> modes, boolean retry) {
        if (modes.isEmpty()) return;
        if (title != null) heading(parent, title);
        for (DisplayModeInfo mode : modes) {
            LinearLayout row = row(parent, 6);
            row.setFocusable(true);
            row.setBackground(WorkbenchUi.touch(getContext(), WorkbenchUi.TILE, 12));
            label(row, mode.width + " × " + mode.height, 15, WorkbenchUi.INK, true);
            label(row, ExternalDisplayPolicy.rateLabel(mode.refreshRate), 13, WorkbenchUi.MUTED_READABLE, false);
            TextView end = label(row, retry ? "重试" : "切换", 12, WorkbenchUi.SCOPE_INK, false);
            end.setPadding(dp(14), 0, 0, 0);
            row.setContentDescription((retry ? "重新试切 " : "切换到 ") + mode.label());
            row.setOnClickListener(v -> actions.onSelectOutput(Preset.MANUAL, mode));
        }
    }

    private LinearLayout expandable(String title) {
        LinearLayout body = WorkbenchUi.column(getContext());
        body.setVisibility(GONE);
        String expanded = title + "  ︿";
        String collapsed = title + "  ﹀";
        TextView toggle = button(this, collapsed, v -> {
            boolean visible = body.getVisibility() != VISIBLE;
            body.setVisibility(visible ? VISIBLE : GONE);
            ((TextView) v).setText(visible ? expanded : collapsed);
        });
        toggle.setBackground(WorkbenchUi.touch(getContext(), WorkbenchUi.FIELD, 11));
        addView(body, new LayoutParams(-1, -2));
        return body;
    }

    private void action(LinearLayout parent, String title, Runnable select) {
        TextView option = button(parent, title, v -> select.run());
        option.setBackground(WorkbenchUi.touch(getContext(), WorkbenchUi.FIELD, 11));
    }

    void setSharpLimit(int edge) {
        sharp.setText(getContext().getString(R.string.external_output_sharp, Math.min(stageEdge, edge)));
    }

    void setQuality(boolean balanced) {
        for (int i = 0; i < 2; i++) {
            TextView view = (TextView) limits.getChildAt(i);
            boolean selected = (i == 0) == balanced;
            view.setSelected(selected);
            view.setTextColor(selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED_READABLE);
            view.setBackground(selected ? WorkbenchUi.shape(getContext(), WorkbenchUi.ACCENT, 9)
                    : WorkbenchUi.touch(getContext(), 0, 9));
        }
    }

    private int dp(float value) { return WorkbenchUi.dp(getContext(), value); }

    private LayoutParams params(int top) {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        return lp;
    }

    private LinearLayout row(LinearLayout parent, int top) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.setPadding(dp(13), dp(9), dp(13), dp(9));
        parent.addView(row, params(top));
        return row;
    }

    private TextView label(LinearLayout row, String title, int size, int color, boolean fill) {
        TextView view = WorkbenchUi.text(getContext(), title, size, color);
        if (fill) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(view, fill ? new LayoutParams(0, -2, 1) : new LayoutParams(-2, -2));
        return view;
    }

    private void heading(LinearLayout parent, String title) {
        TextView view = WorkbenchUi.text(getContext(), title, 13, WorkbenchUi.INK);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        parent.addView(view, params(15));
    }

    private void text(LinearLayout parent, String title) {
        TextView view = WorkbenchUi.text(getContext(), title, 12, WorkbenchUi.MUTED_READABLE);
        view.setLineSpacing(0f, 1.17f);
        parent.addView(view, params(7));
    }

    private TextView button(LinearLayout parent, String title, OnClickListener listener) {
        TextView view = WorkbenchUi.text(getContext(), title, 13, WorkbenchUi.INK);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(42));
        view.setPadding(dp(5), dp(7), dp(5), dp(7));
        view.setFocusable(true);
        view.setOnClickListener(listener);
        parent.addView(view, parent == limits ? new LayoutParams(0, -2, 1) : params(8));
        return view;
    }
}
