package cn.paperfly.workbench.model;

import java.util.Objects;

/**
 * Per-application window shape and content scale preferences, shared across workspaces
 * without altering saved workspace card lists or split weights.
 */
public final class AppDisplayProfile {
    public enum Mode {
        AUTO,
        FILL,
        PORTRAIT,
        LANDSCAPE,
        MODERATE
    }

    public enum Scale {
        COMPACT(0.88f),
        STANDARD(1.0f),
        LARGE(1.14f);

        public final float densityFactor;

        Scale(float densityFactor) {
            this.densityFactor = densityFactor;
        }
    }

    public static final AppDisplayProfile DEFAULT = new AppDisplayProfile(Mode.AUTO, Scale.STANDARD);

    public final Mode mode;
    public final Scale scale;

    public AppDisplayProfile(Mode mode, Scale scale) {
        this.mode = Objects.requireNonNull(mode, "Invalid display mode");
        this.scale = Objects.requireNonNull(scale, "Invalid display scale");
    }

    public boolean isDefault() {
        return mode == Mode.AUTO && scale == Scale.STANDARD;
    }

    public AppDisplayProfile withMode(Mode next) {
        return next == mode ? this : new AppDisplayProfile(next, scale);
    }

    public AppDisplayProfile withScale(Scale next) {
        return next == scale ? this : new AppDisplayProfile(mode, next);
    }

    public static AppDisplayProfile fromPortraitChoice(WorkspaceLibrary.PortraitChoice choice) {
        if (choice == null) return DEFAULT;
        return choice == WorkspaceLibrary.PortraitChoice.FOLLOW
                ? new AppDisplayProfile(Mode.FILL, Scale.STANDARD)
                : new AppDisplayProfile(Mode.PORTRAIT, Scale.STANDARD);
    }

    public WorkspaceLibrary.PortraitChoice toPortraitChoice() {
        if (mode == Mode.FILL) return WorkspaceLibrary.PortraitChoice.FOLLOW;
        if (mode == Mode.PORTRAIT || mode == Mode.MODERATE) return WorkspaceLibrary.PortraitChoice.PORTRAIT;
        return null;
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof AppDisplayProfile that)) return false;
        return mode == that.mode && scale == that.scale;
    }

    @Override public int hashCode() {
        return Objects.hash(mode, scale);
    }
}
