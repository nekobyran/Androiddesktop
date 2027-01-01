package cn.paperfly.workbench.model;

/**
 * Persisted configuration for deep long-press universal content grab-and-drag.
 * Pure Java value object independent of Android UI.
 */
public final class DeepPressDragConfig {
    public static final int MIN_HOLD_MS = 550;
    public static final int MAX_HOLD_MS = 2000;
    public static final int HOLD_FAST_MS = 700;
    public static final int HOLD_STANDARD_MS = 900;
    public static final int HOLD_STEADY_MS = 1200;

    public static final DeepPressDragConfig DEFAULT = new DeepPressDragConfig(true, HOLD_STANDARD_MS);

    public final boolean enabled;
    public final int holdDurationMs;
    public final boolean twoFingerDrag;

    public DeepPressDragConfig(boolean enabled, int holdDurationMs) {
        this(enabled, holdDurationMs, false);
    }

    public DeepPressDragConfig(boolean enabled, int holdDurationMs, boolean twoFingerDrag) {
        if (holdDurationMs < MIN_HOLD_MS || holdDurationMs > MAX_HOLD_MS) {
            throw new IllegalArgumentException("Invalid deep-press hold duration: " + holdDurationMs);
        }
        this.enabled = enabled;
        this.holdDurationMs = holdDurationMs;
        this.twoFingerDrag = twoFingerDrag;
    }

    public DeepPressDragConfig withEnabled(boolean value) {
        return enabled == value ? this : new DeepPressDragConfig(value, holdDurationMs, twoFingerDrag);
    }

    public DeepPressDragConfig withHoldDurationMs(int value) {
        return holdDurationMs == value ? this : new DeepPressDragConfig(enabled, value, twoFingerDrag);
    }

    public DeepPressDragConfig withTwoFingerDrag(boolean value) {
        return twoFingerDrag == value ? this : new DeepPressDragConfig(enabled, holdDurationMs, value);
    }

    public String durationLabel() {
        if (holdDurationMs <= HOLD_FAST_MS) return "灵敏 (" + holdDurationMs + "ms)";
        if (holdDurationMs >= HOLD_STEADY_MS) return "沉稳 (" + holdDurationMs + "ms)";
        return "标准 (" + holdDurationMs + "ms)";
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof DeepPressDragConfig)) return false;
        DeepPressDragConfig that = (DeepPressDragConfig) other;
        return enabled == that.enabled && holdDurationMs == that.holdDurationMs
                && twoFingerDrag == that.twoFingerDrag;
    }

    @Override
    public int hashCode() {
        return 31 * (31 * (enabled ? 1 : 0) + holdDurationMs) + (twoFingerDrag ? 1 : 0);
    }
}
