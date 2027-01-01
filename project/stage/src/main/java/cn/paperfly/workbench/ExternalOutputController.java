package cn.paperfly.workbench;

import android.app.Activity;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import java.util.concurrent.Executor;
import cn.paperfly.workbench.external.ExternalCanvasPlan;
import cn.paperfly.workbench.external.ExternalOutput;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.TextView;
import cn.paperfly.workbench.external.ExternalDisplayMonitor;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayInfo;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayModeInfo;
import cn.paperfly.workbench.external.ExternalDisplayPreferences;
import cn.paperfly.workbench.external.ExternalStagePresentation;
import cn.paperfly.workbench.model.OutputChoice;

/** Owns the window's mode vote for the lifetime of one Presentation, independent of relayout. */
final class ExternalOutputController {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Activity activity;
    private final StageExternalPresenter.Host host;
    private final ExternalDisplayPreferences prefs;
    private final ExternalStagePresentation presentation;
    private final ExternalDisplayMonitor monitor;
    private final Runnable check = this::checkDisplay;
    private final DisplayInfo baseline;
    private DisplayInfo actual;
    private final Runnable onLimitChanged;
    private ExternalOutput selected;
    private ExternalOutputTrial trial;
    private WorkbenchDialog confirm, picker, calibration;
    private final Executor worker;
    private boolean calibrating;
    private TextView status;
    private boolean userSelection;
    private final ExternalOutputOptions options = new ExternalOutputOptions();
    private TextView keepButton;
    private boolean checkedWindow, checkedRetry, previousOverride;
    private final ExternalModeRequests overrides;
    private boolean closed;
    // A one-time offer made at connection. Any outcome is remembered for this monitor.
    private boolean autoTrial;

    ExternalOutputController(Activity activity, StageExternalPresenter.Host host,
            ExternalDisplayPreferences prefs, ExternalStagePresentation presentation,
            ExternalDisplayMonitor monitor, DisplayInfo info, Executor worker, Runnable onLimitChanged) {
        this.worker = worker;
        overrides = new ExternalModeRequests(worker, main::post);
        this.activity = activity;
        this.host = host;
        this.prefs = prefs;
        this.presentation = presentation;
        this.monitor = monitor;
        baseline = actual = info;
        options.observe(info);
        this.onLimitChanged = onLimitChanged;
        selected = new ExternalOutput(info);
        selected.select(OutputChoice.SYSTEM);
    }

    int canvasLimit() {
        return selected.canvasLimit(prefs.capFourKCanvas());
    }

    void start() {
        OutputChoice saved = prefs.outputChoice(baseline);
        if (ExternalOutputOptions.hasSavedMode(saved)) {
            select(saved, false, true);
        } else if (saved == null) {
            offerRefreshUpgrade();
        }
    }

    /**
     * Android usually connects at the monitor's preferred 60 Hz timing even when the same
     * resolution also runs at 120 Hz. Try that once per monitor. The phone only asks after
     * the monitor actually reports the new signal, and reverts unless the user keeps it.
     */
    private void offerRefreshUpgrade() {
        DisplayModeInfo upgrade = selected.refreshUpgrade(actual);
        if (upgrade == null || !host.isForeground() || host.modalOpen()) return;
        autoTrial = true;
        select(OutputChoice.manual(upgrade.width, upgrade.height, upgrade.refreshRate), false, false);
        if (trial == null) autoTrial = false;
    }

    void showPicker(boolean local, int serviceEdge, int stageEdge, Runnable back) {
        if (closed || !host.isForeground() || host.modalOpen()) return;
        if (trial != null || overrides.pending() || calibrating || calibration != null) {
            host.notice("正在等待显示器切换，请稍候");
            return;
        }
        monitor.refresh();
        if (closed || overrides.pending()) return;
        ExternalOutputOptions.SystemAction system = ExternalOutputOptions.systemAction(
                selected.preset(), prefs.outputChoice(baseline), overrides.held());
        picker = ExternalOutputPanel.create(activity, actual, selected, options.choices(actual, selected),
                system, stageEdge, prefs.capFourKCanvas(),
                this::inspectCanvas, choice -> select(choice, true, false), this::setQuality, back);
        updateSharpLimit(serviceEdge);
        host.showDialog(picker, local);
    }

    void updateSharpLimit(int edge) {
        if (picker == null) return;
        ExternalOutputControls controls = picker.findPanelViewWithTag(ExternalOutputControls.class);
        if (controls != null) controls.setSharpLimit(edge);
    }

    private void setQuality(boolean balanced) {
        if (closed || trial != null || prefs.capFourKCanvas() == balanced || picker == null || !picker.isShowing()) return;
        prefs.setCapFourKCanvas(balanced);
        ExternalOutputControls controls = picker.findPanelViewWithTag(ExternalOutputControls.class);
        if (controls != null) controls.setQuality(balanced);
        onLimitChanged.run();
    }

    private void inspectCanvas() {
        if (closed || calibrating || trial != null || !host.isForeground()) return;
        IExternalCanvas helper = BridgeState.canvas();
        if (helper == null) {
            host.notice("校准需使用无线或 USB 调试激活。可先尝试切换外屏分辨率。");
            return;
        }
        DisplayInfo before = actual;
        IBinder session = host.stageSession();
        calibrating = true;
        worker.execute(() -> {
            int[] preview = null;
            try {
                preview = helper.inspect(before.displayId, before.activeModeId, session);
            } catch (RemoteException | RuntimeException unavailable) {
                // Old or disconnected helpers cannot offer a safe correction.
            }
            ExternalCanvasPlan plan = ExternalCanvasPlan.read(before.displayId, before.activeModeId, preview);
            main.post(() -> {
                calibrating = false;
                if (closed || !host.isForeground() || host.modalOpen() || !before.equals(actual)) return;
                if (plan == null) {
                    host.notice("未找到可安全校准的有线外屏画布，请尝试其他分辨率");
                    return;
                }
                showCalibration(helper, plan);
            });
        });
    }

    private void showCalibration(IExternalCanvas helper, ExternalCanvasPlan plan) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity,
                plan.reset ? "恢复外屏默认画布？" : "校准这台外屏的黑边？",
                plan.beforeWidth + "×" + plan.beforeHeight + "  →  " + plan.label(), 410).panelSurface();
        calibration = dialog;
        TextView message = WorkbenchUi.text(dialog.getContext(), (plan.reset
                ? "将清除这台外屏的画布调整，黑边可能重新出现。"
                : "仅在外屏确有黑边时使用。更大的画布可能增加耗电，可回到这里恢复。")
                + "系统会保留调整，影响这台外屏上的所有应用。手机屏幕和信号刷新率不变。",
                14, WorkbenchUi.INK);
        message.setLineSpacing(0f, 1.25f);
        dialog.body.addView(message);
        dialog.action("取消", false, dialog::dismiss);
        dialog.action(plan.reset ? "恢复默认" : "应用并保留", true, () -> {
            if (calibration != dialog || closed || calibrating || !host.isForeground()) return;
            dialog.dismiss();
            if (actual.displayId != plan.displayId || actual.activeModeId != plan.modeId) {
                host.notice("外屏信号已改变，请重新选择");
                return;
            }
            calibrating = true;
            host.cancelStageTouches();
            IBinder session = host.stageSession();
            worker.execute(() -> {
                boolean applied;
                try {
                    applied = helper.confirm(plan.displayId, plan.modeId, plan.reset, session);
                } catch (RemoteException | RuntimeException unavailable) {
                    applied = false;
                }
                boolean ok = applied;
                main.post(() -> {
                    calibrating = false;
                    if (closed) return;
                    monitor.refresh();
                    if (!closed && host.isForeground()) host.notice(ok ? "外屏画布已设为 " + plan.label()
                            : "系统未确认校准，请检查有线连接或尝试其他输出档位");
                });
            });
        });
        dialog.setOnDismissListener(ignored -> { if (calibration == dialog) calibration = null; });
        dialog.preferHostSurface();
        dialog.show();
    }

    private void select(OutputChoice choice, boolean user, boolean confirmed) {
        if (closed || trial != null || overrides.pending() || !host.isForeground()) return;
        if (user && choice == OutputChoice.SYSTEM && selected.preset() == ExternalOutput.Preset.SYSTEM
                && !overrides.held()) {
            // A failed restore may leave only a saved choice. The live signal needs no trial.
            boolean saved = prefs.setOutputChoice(baseline, OutputChoice.SYSTEM);
            host.notice(saved ? "以后连接此显示器将跟随系统" : "无法保存设置，本次连接跟随系统");
            return;
        }
        userSelection = user;
        checkedWindow = checkedRetry = false;
        previousOverride = overrides.held();
        trial = new ExternalOutputTrial(baseline, actual, choice, confirmed, SystemClock.uptimeMillis());
        if (!trial.available()) {
            trial = null;
            if (user || confirmed) host.notice("当前接口未提供该档位，已保留实际输出");
            return;
        }
        host.cancelStageTouches();
        if (!apply(trial.target)) {
            options.rejected(trial.target);
            restore("系统未接受显示模式，已请求恢复原输出");
            return;
        }
        if (!trial.request.matches(actual)) {
            if (user) showConfirmation();
            // Replace an existing temporary preference directly. Releasing it first can
            // bounce through a third timing and prevent an otherwise valid second switch.
            if (previousOverride) temporaryMode(trial.target);
        }
        // Let a released vote settle before the first verification.
        if (choice.kind == OutputChoice.Kind.SYSTEM && selected.preset() != ExternalOutput.Preset.SYSTEM) {
            main.postDelayed(check, 800L);
        } else {
            evaluate(false);
        }
    }

    private boolean apply(DisplayModeInfo target) {
        try {
            presentation.updateDisplayMode(target == null ? 0 : target.modeId,
                    0f); // A mode ID already specifies both dimensions and refresh rate.
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    void onDisplayChanged(DisplayInfo info) {
        if (closed || actual.displayId != info.displayId) return;
        boolean tableChanged = !actual.supportedModes.equals(info.supportedModes);
        boolean newSignal = actual.activeModeId != info.activeModeId
                || actual.signalWidth != info.signalWidth || actual.signalHeight != info.signalHeight
                || Math.abs(actual.refreshRate - info.refreshRate) >= .01f || tableChanged;
        boolean changed = newSignal || actual.width != info.width || actual.height != info.height;
        actual = info;
        if (tableChanged) options.renegotiated();
        if (changed && calibration != null) calibration.dismiss();
        if (trial != null) {
            if (tableChanged && !trial.refreshModes(info)) {
                restore("可用档位已改变，已请求恢复原输出", false);
            } else evaluate(false);
            return;
        }
        if (newSignal) options.observe(actual);
        if (changed && picker != null && picker.isShowing()) {
            picker.dismiss();
            host.notice("显示器输出已改变，请重新选择");
        }
        if (tableChanged) {
            // A renegotiation can reassign the same ID to a different timing.
            DisplayModeInfo previous = selected.target();
            int oldLimit = canvasLimit();
            selected.updateModes(info);
            if (previous != null && !selected.targets(previous)) {
                selected.select(OutputChoice.SYSTEM);
                apply(null);
                if (oldLimit != canvasLimit()) onLimitChanged.run();
                temporaryMode(null);
                if (host.isForeground()) host.notice("原档位已不可用，已改为跟随系统");
            } else if (previous != null && previous.modeId != selected.modeId()) {
                apply(selected.target());
            }
        }
    }

    private void checkDisplay() {
        if (closed || trial == null) return;
        if (trial.applying()) {
            // A driver may omit the callback. Re-read on the two bounded checks and at timeout.
            boolean first = !checkedWindow;
            if (first) checkedWindow = true;
            else checkedRetry = true;
            ExternalOutputTrial pending = trial;
            monitor.refresh();
            if (trial != pending) return;
            if (first && !overrides.held() && !overrides.pending() && host.isForeground()
                    && pending.canRetry(actual, SystemClock.uptimeMillis())) {
                temporaryMode(pending.target);
            }
        }
        evaluate(false);
    }

    // The display worker serializes application, rollback and teardown, including rapid reconnects.
    // A late reply cannot promote a mode. Only the display monitor can acknowledge a switch.
    private void temporaryMode(DisplayModeInfo target) {
        if (target == null && !overrides.held() && !overrides.pending()) return;
        IWorkbenchService service = BridgeState.service();
        IBinder session = host.stageSession();
        int id = actual.displayId;
        overrides.submit(target != null, () -> {
            try {
                return service != null && service.temporaryExternalMode(id, target == null ? 0 : target.modeId,
                        target == null ? 0 : target.width, target == null ? 0 : target.height,
                        target == null ? 0f : target.refreshRate, session);
            } catch (RemoteException | RuntimeException | LinkageError unsupported) {
                return false;
            }
        }, accepted -> {
            if (closed) return;
            if (!accepted) {
                if (overrides.held() && trial != null) {
                    restore("系统未接受更改，已请求恢复原输出");
                    return;
                }
                if (trial == null && host.isForeground()) host.notice("无法恢复原输出，请重新连接外屏");
            }
            ExternalOutputTrial current = trial;
            monitor.refresh();
            if (trial == current) evaluate(false);
        });
    }

    private void evaluate(boolean keep) {
        if (trial == null || closed) return;
        main.removeCallbacks(check);
        long now = SystemClock.uptimeMillis();
        boolean waiting = trial.applying();
        // In particular, SYSTEM has no target timing: a pending release is not success.
        if (waiting && overrides.pending() && trial.remaining(now) > 0) {
            main.postDelayed(check, trial.remaining(now));
            return;
        }
        switch (trial.observe(actual, now, keep)) {
            case APPLYING:
                long remaining = trial.remaining(now);
                long elapsed = ExternalOutputTrial.APPLY_MS - remaining;
                long nextCheck = !checkedWindow ? 1200L : !checkedRetry ? 3000L : ExternalOutputTrial.APPLY_MS;
                main.postDelayed(check, Math.max(0L, nextCheck - elapsed));
                break;
            case CONFIRMING:
                if (confirm == null) {
                    if (!host.isForeground() || host.modalOpen()) {
                        // Another dialog hid the confirmation. The user has not answered.
                        restore("已请求恢复原输出", false);
                        return;
                    }
                    showConfirmation();
                }
                options.observe(actual);
                keepButton.setEnabled(true);
                keepButton.setAlpha(1f);
                long left = trial.remaining(now);
                status.setText(activity.getString(autoTrial ? R.string.stage_confirm_refresh_upgrade
                        : R.string.stage_confirm_output, ExternalOutputOptions.signalLabel(actual),
                        (left + 999) / 1000));
                main.postDelayed(check, Math.min(1000L, left));
                break;
            case KEEP:
                int oldLimit = canvasLimit();
                selected = trial.request;
                options.observe(actual);
                boolean report = userSelection || confirm != null;
                boolean saved = !report || trial.choice == OutputChoice.ECO
                        || prefs.setOutputChoice(baseline, trial.choice);
                finishTrial();
                if (oldLimit != canvasLimit()) onLimitChanged.run();
                if (!saved) host.notice("无法写入显示偏好，本次调整仅当前会话生效");
                else if (report) host.notice("当前输出 " + ExternalOutputOptions.signalLabel(actual));
                break;
            case RESTORE:
                if (waiting && trial.target != null) {
                    options.rejected(trial.target);
                    restore("未切换到 " + trial.target.label() + "，当前输出 " + ExternalOutputOptions.signalLabel(actual));
                } else restore("未保留更改，已请求恢复原输出");
                break;
        }
    }

    private void showConfirmation() {
        WorkbenchDialog dialog = new WorkbenchDialog(activity,
                autoTrial ? "开启外屏高刷新率" : "切换外屏输出", null, 390).panelSurface();
        confirm = dialog;
        status = WorkbenchUi.text(dialog.getContext(), "", 14, WorkbenchUi.INK);
        status.setLineSpacing(0f, 1.25f);
        status.setText(trial.target == null ? "正在恢复系统输出…" :
                activity.getString(R.string.stage_applying_output, trial.target.label(), ExternalOutputOptions.signalLabel(trial.before)));
        dialog.body.addView(status);
        dialog.action("恢复原输出", false, () -> {
            if (confirm == dialog) restore("已请求恢复原输出");
        });
        keepButton = dialog.action("保留", true, () -> {
            if (confirm != dialog) return;
            monitor.refresh();
            if (confirm == dialog) evaluate(true);
        });
        keepButton.setEnabled(false);
        keepButton.setAlpha(0.45f);
        // StageActivity defers loading live app surfaces while its stage menu is open.
        // This decision belongs only to the phone, so do not block the new external frame.
        dialog.preferHostSurface();
        dialog.setOnDismissListener(ignored -> {
            if (confirm == dialog) restore("已请求恢复原输出");
        });
        dialog.show();
    }

    boolean handleBack() {
        if (calibration != null) {
            calibration.dismiss();
            return true;
        }
        if (confirm == null) return false;
        confirm.dismiss();
        return true;
    }

    private void restore(String message) {
        restore(message, true);
    }

    /** @param answered declined, confirmation timed out or the system refused the timing. */
    private void restore(String message, boolean answered) {
        if (trial == null || closed) return;
        if (autoTrial && answered) {
            // Never offer it again on reconnect. Leaving the app, a covering dialog or a
            // renegotiated table is not an answer: offer again on the next connection.
            boolean applied = trial.target != null && ExternalOutput.matches(actual, trial.target);
            if (host.isForeground()) prefs.setOutputChoice(baseline, OutputChoice.SYSTEM);
            message = applied ? "已请求恢复原输出，可在「分辨率与刷新率」中再次选择"
                    : "系统未切换外屏刷新率，当前输出 " + ExternalOutputOptions.signalLabel(actual);
        }
        DisplayModeInfo previous = trial.restoreMode(actual);
        boolean tableChanged = !trial.before.supportedModes.equals(actual.supportedModes);
        finishTrial();
        int oldLimit = canvasLimit();
        if (tableChanged) {
            DisplayModeInfo oldTarget = selected.target();
            selected.updateModes(actual);
            // Never label the restored signal as a newly recommended, untried timing.
            if (oldTarget != null && !selected.targets(oldTarget)
                    && !selected.select(ExternalOutput.Preset.MANUAL, previous)) {
                selected.select(OutputChoice.SYSTEM);
            }
        }
        temporaryMode(previousOverride ? previous : null);
        // Releasing a declined request must not pin the current timing over a system choice.
        if (!apply(selected.preset() == ExternalOutput.Preset.SYSTEM ? null : previous)) apply(null);
        if (oldLimit != canvasLimit()) onLimitChanged.run();
        if (host.isForeground()) host.notice(message);
    }

    private void finishTrial() {
        main.removeCallbacks(check);
        trial = null;
        autoTrial = false;
        WorkbenchDialog old = confirm;
        confirm = null;
        status = null;
        keepButton = null;
        if (old != null && old.isShowing()) old.dismiss();
    }

    void close() {
        closed = true;
        temporaryMode(null);
        finishTrial();
        if (calibration != null) calibration.dismiss();
        if (picker != null && picker.isShowing()) picker.dismiss();
        picker = null;
    }
}
