package cn.paperfly.workbench;

import cn.paperfly.workbench.external.ExternalOutput;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayInfo;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayModeInfo;
import cn.paperfly.workbench.model.OutputChoice;

/** A single, bounded output request. Only Android's reported signal can acknowledge it. */
final class ExternalOutputTrial {
    static final long APPLY_MS = 6000L;
    static final long CONFIRM_MS = 15000L;
    enum State { APPLYING, CONFIRMING, KEEP, RESTORE }

    final DisplayInfo before;
    final OutputChoice choice;
    final DisplayModeInfo target;
    final ExternalOutput request;
    private final boolean confirmed;
    private State state = State.APPLYING;
    private long deadline;

    ExternalOutputTrial(DisplayInfo baseline, DisplayInfo before, OutputChoice choice, boolean confirmed, long now) {
        this.before = before;
        this.choice = choice;
        this.confirmed = confirmed;
        deadline = now + APPLY_MS;
        request = new ExternalOutput(baseline);
        if (baseline != before) request.updateModes(before);
        target = request.select(choice) ? request.target() : null;
    }

    boolean available() {
        return choice.kind == OutputChoice.Kind.SYSTEM || target != null;
    }

    /** Update the picker table without changing the signal being confirmed. */
    boolean refreshModes(DisplayInfo info) {
        if (info == null || info.displayId != before.displayId) return false;
        ExternalOutput.Preset preset = request.preset();
        request.updateModes(info);
        return preset == request.preset() && (target == null
                ? choice.kind == OutputChoice.Kind.SYSTEM
                : request.modeId() == target.modeId && request.targets(target));
    }

    boolean applying() { return state == State.APPLYING; }

    boolean canRetry(DisplayInfo current, long now) {
        return applying() && target != null && current != null && current.displayId == before.displayId
                && now < deadline && !matches(current, target)
                && current.activeModeId > 0 && current.activeModeId == before.activeModeId
                && current.signalWidth == before.signalWidth && current.signalHeight == before.signalHeight
                && Math.abs(current.refreshRate - before.refreshRate) < .01f;
    }

    long remaining(long now) { return Math.max(0L, deadline - now); }

    State observe(DisplayInfo actual, long now, boolean keep) {
        if (state == State.KEEP || state == State.RESTORE) return state;
        if (!available() || actual == null || actual.displayId != before.displayId || now >= deadline) {
            return state = State.RESTORE;
        }
        if (target != null && !matches(actual, target)) {
            if (state == State.CONFIRMING) state = State.RESTORE;
            return state;
        }
        if (state == State.APPLYING) {
            if (confirmed || (target != null && matches(before, target))) return state = State.KEEP;
            deadline = now + CONFIRM_MS;
            return state = State.CONFIRMING;
        }
        if (keep) state = State.KEEP;
        return state;
    }

    /** Resolve against the current mode table. Never send an ID belonging to another display. */
    DisplayModeInfo restoreMode(DisplayInfo actual) {
        if (actual == null || actual.displayId != before.displayId) return null;
        for (DisplayModeInfo mode : actual.supportedModes) {
            if (mode != null && mode.modeId > 0 && mode.modeId == before.activeModeId && matches(before, mode)) {
                return mode;
            }
        }
        for (DisplayModeInfo mode : actual.supportedModes) {
            if (mode != null && mode.modeId > 0 && matches(before, mode)) return mode;
        }
        return null;
    }

    private static boolean matches(DisplayInfo info, DisplayModeInfo mode) {
        return ExternalOutput.matches(info, mode);
    }
}
