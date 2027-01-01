package cn.paperfly.workbench.external;

import cn.paperfly.workbench.model.OutputChoice;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Output preferences belong to one connection. Never carry a platform mode ID to another screen. */
public final class ExternalOutput {
    public enum Preset {
        AUTO("自动", OutputChoice.AUTO), FAST("高帧", OutputChoice.HIGH_REFRESH),
        ECO("省电", OutputChoice.ECO), SYSTEM("系统", OutputChoice.SYSTEM), MANUAL("自选", null);

        public final String label;
        public final OutputChoice choice;
        Preset(String label, OutputChoice choice) { this.label = label; this.choice = choice; }
    }

    private static final Comparator<ExternalDisplayPolicy.DisplayModeInfo> BY_SIZE = Comparator
            .comparingLong((ExternalDisplayPolicy.DisplayModeInfo m) -> (long) m.width * m.height)
            .thenComparingInt(m -> m.width);
    private static final Comparator<ExternalDisplayPolicy.DisplayModeInfo> BY_RATE = Comparator.comparingDouble(m -> m.refreshRate);
    private static final Comparator<ExternalDisplayPolicy.DisplayModeInfo> BY_QUALITY = BY_SIZE.thenComparing(BY_RATE);
    private final double aspect;
    private final ExternalDisplayPolicy.DisplayModeInfo correctedSignal;
    private List<ExternalDisplayPolicy.DisplayModeInfo> modes;
    private ExternalDisplayPolicy.DisplayModeInfo target;
    private Preset preset = Preset.AUTO;

    public ExternalOutput(ExternalDisplayPolicy.DisplayInfo initial) {
        // Hold the panel aspect across mode changes. Switching to e.g. 4:3 must not redefine AUTO.
        aspect = initial.panelRatio > 0f ? Math.max(initial.panelRatio, 1d / initial.panelRatio)
                : aspect(initial.width, initial.height);
        boolean rotated = (initial.width > initial.height) != (initial.signalWidth > initial.signalHeight);
        correctedSignal = initial.hasAnisotropicSignal() ? new ExternalDisplayPolicy.DisplayModeInfo(
                0, rotated ? initial.height : initial.width, rotated ? initial.width : initial.height,
                initial.refreshRate) : null;
        updateModes(initial);
    }

    public Preset preset() { return preset; }
    public ExternalDisplayPolicy.DisplayModeInfo target() { return target; }
    public List<ExternalDisplayPolicy.DisplayModeInfo> modes() { return modes; }
    public boolean targets(ExternalDisplayPolicy.DisplayModeInfo mode) {
        return target != null && sameSignal(target, mode);
    }

    public int modeId() { return target == null ? 0 : target.modeId; }

    public boolean highRefreshAvailable() {
        for (ExternalDisplayPolicy.DisplayModeInfo mode : modes) if (mode.refreshRate > 60.1f) return true;
        return false;
    }

    public boolean matches(ExternalDisplayPolicy.DisplayInfo info) {
        return matches(info, target);
    }

    /**
     * The fastest timing at exactly the current signal size, or null. It never changes the
     * desktop geometry, so it is the only change worth trying before the user has chosen.
     * Only multiples of 60 Hz qualify: 24/30/60 fps content and a 60 Hz phone panel stay
     * evenly paced there, while e.g. 144 Hz would judder them and remains a manual choice.
     */
    public ExternalDisplayPolicy.DisplayModeInfo refreshUpgrade(ExternalDisplayPolicy.DisplayInfo info) {
        if (info == null || info.activeModeId <= 0 || !(info.refreshRate > 0f)) return null;
        ExternalDisplayPolicy.DisplayModeInfo best = null;
        for (ExternalDisplayPolicy.DisplayModeInfo mode : modes) {
            if (mode.width != info.signalWidth || mode.height != info.signalHeight) continue;
            if (mode.refreshRate < info.refreshRate + 1f || !evenCadence(mode.refreshRate)) continue;
            if (best == null || mode.refreshRate > best.refreshRate) best = mode;
        }
        return best;
    }

    static boolean evenCadence(float hz) {
        float ratio = hz / 60f;
        long multiple = Math.round(ratio);
        return multiple >= 2 && Math.abs(ratio - multiple) <= 0.01f;
    }

    /**
     * When the panel's own resolution tops out at 60 Hz, the largest timing that still runs
     * faster; null when the native size already offers high refresh or nothing does. The table
     * reflects the monitor, phone port and cable together, so this explains, never promises.
     */
    public ExternalDisplayPolicy.DisplayModeInfo highRefreshBelowNative() {
        ExternalDisplayPolicy.DisplayModeInfo largest = null;
        for (ExternalDisplayPolicy.DisplayModeInfo mode : modes) {
            if (fitsPanel(mode) && (largest == null || BY_SIZE.compare(mode, largest) > 0)) largest = mode;
        }
        if (largest == null) return null;
        long nativePixels = (long) largest.width * largest.height;
        ExternalDisplayPolicy.DisplayModeInfo fast = null;
        for (ExternalDisplayPolicy.DisplayModeInfo mode : modes) {
            if (mode.width == largest.width && mode.height == largest.height && mode.refreshRate > 60.1f) return null;
            // Only a smaller desktop is a trade-off. A larger other-aspect timing is not.
            if (mode.refreshRate > 60.1f && (long) mode.width * mode.height < nativePixels
                    && (fast == null || BY_QUALITY.compare(mode, fast) > 0)) fast = mode;
        }
        return fast;
    }

    public static boolean matches(ExternalDisplayPolicy.DisplayInfo info, ExternalDisplayPolicy.DisplayModeInfo mode) {
        return info != null && info.activeModeId > 0 && mode != null
                && mode.width == info.signalWidth && mode.height == info.signalHeight
                && Math.abs(mode.refreshRate - info.refreshRate) < 0.01f;
    }

    /** Re-resolve after hotplug renegotiation, even when the active mode has not changed. */
    public void updateModes(ExternalDisplayPolicy.DisplayInfo info) {
        List<ExternalDisplayPolicy.DisplayModeInfo> available = ExternalDisplayPolicy.outputModes(info);
        if (correctedSignal != null) {
            // Keep excluding the original logical copy even after a downshift changed the metrics.
            available = new ArrayList<>(available);
            available.removeIf(mode -> sameSignal(mode, correctedSignal));
        }
        modes = Collections.unmodifiableList(available);
        if (!select(preset, target)) select(Preset.AUTO, null);
    }

    public boolean select(OutputChoice choice) {
        if (choice.kind == OutputChoice.Kind.MANUAL) {
            return select(Preset.MANUAL, new ExternalDisplayPolicy.DisplayModeInfo(
                    0, choice.width, choice.height, choice.refreshRate));
        }
        for (Preset item : Preset.values()) {
            if (choice.equals(item.choice)) return select(item, null);
        }
        return false;
    }

    public boolean select(Preset choice, ExternalDisplayPolicy.DisplayModeInfo manual) {
        if (choice == Preset.FAST && !highRefreshAvailable()) return false;
        ExternalDisplayPolicy.DisplayModeInfo next = null;
        if (choice == Preset.MANUAL) {
            for (ExternalDisplayPolicy.DisplayModeInfo mode : modes) {
                if (sameSignal(mode, manual)) { next = mode; break; }
            }
            if (next == null) return false;
        } else if (choice != Preset.SYSTEM) {
            next = suggestion(choice);
        }
        preset = choice;
        target = next;
        return true;
    }

    /** Preview a policy without changing the active vote. */
    public ExternalDisplayPolicy.DisplayModeInfo suggestion(Preset choice) {
        if (choice == Preset.FAST && !highRefreshAvailable()) return null;
        ExternalDisplayPolicy.DisplayModeInfo best = null;
        for (ExternalDisplayPolicy.DisplayModeInfo mode : modes) {
            if (best == null || better(choice, mode, best)) best = mode;
        }
        return best;
    }

    private boolean better(Preset choice, ExternalDisplayPolicy.DisplayModeInfo candidate, ExternalDisplayPolicy.DisplayModeInfo other) {
        boolean fits = fitsPanel(candidate), otherFits = fitsPanel(other);
        if (choice == Preset.FAST) {
            // Don't sacrifice a usable Full HD desktop for a faster low-resolution timing.
            boolean fullHd = Math.min(candidate.width, candidate.height) >= 1080;
            boolean otherFullHd = Math.min(other.width, other.height) >= 1080;
            if (fullHd != otherFullHd) return fullHd;
            // Prefer 4K119.88 over 1080p120, but keep the two exact timings selectable.
            int diff = Math.round(candidate.refreshRate) - Math.round(other.refreshRate);
            if (diff != 0) return diff > 0;
        }
        if (choice == Preset.ECO) {
            boolean low = candidate.refreshRate <= 60.1f, otherLow = other.refreshRate <= 60.1f;
            if (low != otherLow) return low;
            if (!low && candidate.refreshRate != other.refreshRate) return candidate.refreshRate < other.refreshRate;
        }
        if (fits != otherFits) return fits;
        if (choice == Preset.ECO) {
            int edge = Math.max(candidate.width, candidate.height);
            int otherEdge = Math.max(other.width, other.height);
            if (edge != otherEdge) {
                if (edge > 1920) return otherEdge > 1920 && edge < otherEdge;
                return otherEdge > 1920 || edge > otherEdge;
            }
        }
        return BY_QUALITY.compare(candidate, other) > 0;
    }

    private boolean fitsPanel(ExternalDisplayPolicy.DisplayModeInfo mode) {
        return Math.abs(aspect(mode.width, mode.height) - aspect) <= aspect * 0.045;
    }

    private static double aspect(int width, int height) {
        return Math.max(width, height) / (double) Math.max(1, Math.min(width, height));
    }

    public static boolean sameSignal(ExternalDisplayPolicy.DisplayModeInfo a, ExternalDisplayPolicy.DisplayModeInfo b) {
        return a != null && b != null && a.width == b.width && a.height == b.height
                && Math.abs(a.refreshRate - b.refreshRate) < 0.01f;
    }

    public int canvasLimit(boolean capFourK) {
        if (preset == Preset.ECO) return 1920;
        return capFourK ? ExternalDisplayPolicy.FOUR_K_CANVAS_MAX_EDGE
                : ExternalDisplayPolicy.UNLIMITED_CANVAS_MAX_EDGE;
    }
}
