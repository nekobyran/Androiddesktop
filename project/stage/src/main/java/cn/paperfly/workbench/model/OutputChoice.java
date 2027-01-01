package cn.paperfly.workbench.model;

import java.util.Objects;

/** A confirmed monitor policy or signal timing, independent of transient Android mode IDs. */
public final class OutputChoice {
    public enum Kind { AUTO, HIGH_REFRESH, SYSTEM, MANUAL, ECO }

    public static final OutputChoice AUTO = new OutputChoice(Kind.AUTO, 0, 0, 0f);
    public static final OutputChoice HIGH_REFRESH = new OutputChoice(Kind.HIGH_REFRESH, 0, 0, 0f);
    // A temporary override. Never replace the monitor's confirmed default with an energy-saving session.
    public static final OutputChoice ECO = new OutputChoice(Kind.ECO, 0, 0, 0f);
    public static final OutputChoice SYSTEM = new OutputChoice(Kind.SYSTEM, 0, 0, 0f);

    public final Kind kind;
    public final int width, height;
    public final float refreshRate;

    private OutputChoice(Kind kind, int width, int height, float refreshRate) {
        this.kind = kind;
        this.width = width;
        this.height = height;
        this.refreshRate = refreshRate;
    }

    public static OutputChoice manual(int width, int height, float refreshRate) {
        if (width <= 0 || height <= 0 || !Float.isFinite(refreshRate) || refreshRate <= 0f) {
            throw new IllegalArgumentException("Invalid display timing");
        }
        return new OutputChoice(Kind.MANUAL, width, height, refreshRate);
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof OutputChoice)) return false;
        OutputChoice that = (OutputChoice) other;
        return kind == that.kind && width == that.width && height == that.height
                && Float.compare(refreshRate, that.refreshRate) == 0;
    }

    @Override public int hashCode() {
        return Objects.hash(kind, width, height, refreshRate);
    }
}
