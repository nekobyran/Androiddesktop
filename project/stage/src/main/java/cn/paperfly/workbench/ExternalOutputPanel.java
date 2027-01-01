package cn.paperfly.workbench;

import android.app.Activity;
import android.widget.LinearLayout;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayInfo;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayModeInfo;
import cn.paperfly.workbench.external.ExternalOutput;
import cn.paperfly.workbench.model.OutputChoice;
import java.util.function.Consumer;

/** All timing changes leave the picker before starting the phone confirmation dialog. */
final class ExternalOutputPanel {
    private ExternalOutputPanel() {}

    static WorkbenchDialog create(Activity activity, DisplayInfo info, ExternalOutput output,
                                  ExternalOutputOptions.Choices choices, ExternalOutputOptions.SystemAction system,
                                  int stageEdge, boolean capFourK,
                                  Runnable calibrate, Consumer<OutputChoice> onSelect,
                                  Consumer<Boolean> onQuality, Runnable back) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "分辨率与刷新率",
                choices.hasAlternatives() ? "点选一档试用，15 秒内未保留将自动恢复。"
                        : "当前连接没有其他可切换的档位。", 460).panelSurface();
        dialog.backAction("外接显示器", back);
        ExternalOutputControls controls = new ExternalOutputControls(dialog.getContext(),
                new ExternalOutputControls.Actions() {
                    @Override public void onSelectOutput(ExternalOutput.Preset preset, DisplayModeInfo mode) {
                        OutputChoice choice = mode == null ? preset.choice
                                : OutputChoice.manual(mode.width, mode.height, mode.refreshRate);
                        dialog.runAfterDismiss(() -> onSelect.accept(choice));
                    }

                    @Override public void onToggleCapFourK(boolean enabled) {
                        onQuality.accept(enabled);
                    }
                }, info, output, choices, system, stageEdge, capFourK);
        controls.setTag(ExternalOutputControls.class);
        dialog.body.addView(controls);
        LinearLayout group = dialog.settingsGroup("画面校准", null);
        dialog.settingsRow(group, WorkbenchIcon.Kind.DISPLAY, "外屏黑边校准",
                "画布 " + info.width + "×" + info.height + " · 检查或恢复有线外屏的画布",
                null, false, true, false, true, calibrate);
        return dialog;
    }
}
