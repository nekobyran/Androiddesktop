package cn.paperfly.workbench;

import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayInfo;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayModeInfo;
import cn.paperfly.workbench.external.ExternalOutput;
import cn.paperfly.workbench.model.OutputChoice;
import java.util.ArrayList;
import java.util.List;

/** Evidence lasts for one connection. Never test a list of timings behind the user's back. */
final class ExternalOutputOptions {
    private final List<DisplayModeInfo> working = new ArrayList<>();
    private final List<DisplayModeInfo> declined = new ArrayList<>();

    enum SystemAction { NONE, FOLLOW_ON_RECONNECT, RESTORE }

    static boolean hasSavedMode(OutputChoice saved) {
        return saved != null && saved.kind != OutputChoice.Kind.SYSTEM;
    }

    static SystemAction systemAction(ExternalOutput.Preset active, OutputChoice saved, boolean held) {
        if (active != ExternalOutput.Preset.SYSTEM || held) return SystemAction.RESTORE;
        return hasSavedMode(saved) ? SystemAction.FOLLOW_ON_RECONNECT : SystemAction.NONE;
    }

    static String signalLabel(DisplayInfo info) {
        return info.activeModeId > 0 ? info.signalLabel() : "等待系统回报";
    }

    void observe(DisplayInfo info) {
        if (info.activeModeId <= 0 || info.signalWidth <= 0 || info.signalHeight <= 0
                || !(info.refreshRate > 0)) return;
        DisplayModeInfo actual = new DisplayModeInfo(info.activeModeId, info.signalWidth, info.signalHeight, info.refreshRate);
        if (!contains(working, actual)) working.add(actual);
        declined.removeIf(mode -> ExternalOutput.sameSignal(mode, actual));
    }

    void rejected(DisplayModeInfo target) {
        if (target == null || contains(declined, target)) return;
        working.removeIf(mode -> ExternalOutput.sameSignal(mode, target));
        declined.add(target);
    }

    void renegotiated() {
        working.clear();
        declined.clear();
    }

    private static boolean contains(List<DisplayModeInfo> list, DisplayModeInfo target) {
        for (DisplayModeInfo mode : list) if (ExternalOutput.sameSignal(mode, target)) return true;
        return false;
    }

    static final class Choices {
        final List<DisplayModeInfo> verified = new ArrayList<>();
        final List<DisplayModeInfo> common = new ArrayList<>();
        final List<DisplayModeInfo> more = new ArrayList<>();
        final List<DisplayModeInfo> failed = new ArrayList<>();

        boolean hasAlternatives() {
            return !verified.isEmpty() || !common.isEmpty() || !more.isEmpty() || !failed.isEmpty();
        }
    }

    Choices choices(DisplayInfo info, ExternalOutput output) {
        Choices result = new Choices();
        for (DisplayModeInfo mode : output.modes()) {
            if (ExternalOutput.matches(info, mode)) continue;
            if (contains(declined, mode)) result.failed.add(mode);
            else if (contains(working, mode)) result.verified.add(mode);
            else if (common(mode) && result.common.size() < 4 && !hasSize(result.common, mode)) {
                result.common.add(mode);
            } else result.more.add(mode);
        }
        if (result.common.isEmpty() && !result.more.isEmpty()) result.common.add(result.more.remove(0));
        return result;
    }

    // Keep several resolutions in view even when one size advertises many refresh rates.
    private static boolean hasSize(List<DisplayModeInfo> modes, DisplayModeInfo target) {
        for (DisplayModeInfo mode : modes) {
            if (mode.width == target.width && mode.height == target.height) return true;
        }
        return false;
    }

    private static boolean common(DisplayModeInfo mode) {
        int edge = Math.max(mode.width, mode.height);
        int shortEdge = Math.min(mode.width, mode.height);
        return (shortEdge >= 1080 && edge >= 1920 && mode.refreshRate >= 49f)
                || (edge == 1280 && shortEdge == 720 && mode.refreshRate >= 59f);
    }
}
