package cn.paperfly.workbench.model;

/** Stored names are stable. A global gesture is also available on the desktop. */
public enum DesktopGestures {
    OFF(false, Scope.OFF, Scope.OFF),
    THREE(true, Scope.OFF, Scope.OFF),
    CORNER(false, Scope.DESKTOP, Scope.OFF),
    PINCH(false, Scope.OFF, Scope.DESKTOP),
    THREE_CORNER(true, Scope.DESKTOP, Scope.OFF),
    THREE_PINCH(true, Scope.OFF, Scope.DESKTOP),
    CORNER_PINCH(false, Scope.DESKTOP, Scope.DESKTOP),
    ALL(true, Scope.DESKTOP, Scope.DESKTOP),
    GLOBAL_CORNER(false, Scope.GLOBAL, Scope.OFF),
    THREE_GLOBAL_CORNER(true, Scope.GLOBAL, Scope.OFF),
    GLOBAL_CORNER_PINCH(false, Scope.GLOBAL, Scope.DESKTOP),
    ALL_GLOBAL_CORNER(true, Scope.GLOBAL, Scope.DESKTOP),
    GLOBAL_PINCH(false, Scope.OFF, Scope.GLOBAL),
    THREE_GLOBAL_PINCH(true, Scope.OFF, Scope.GLOBAL),
    CORNER_GLOBAL_PINCH(false, Scope.DESKTOP, Scope.GLOBAL),
    ALL_GLOBAL_PINCH(true, Scope.DESKTOP, Scope.GLOBAL),
    GLOBAL_CORNER_GLOBAL_PINCH(false, Scope.GLOBAL, Scope.GLOBAL),
    THREE_GLOBAL_CORNER_GLOBAL_PINCH(true, Scope.GLOBAL, Scope.GLOBAL);

    public enum Scope {
        OFF, DESKTOP, GLOBAL;

        public static Scope from(boolean enabled, boolean global) {
            if (global && !enabled) throw new IllegalArgumentException("Global scope requires an enabled gesture");
            return global ? GLOBAL : enabled ? DESKTOP : OFF;
        }
    }

    private static final DesktopGestures[] MODES = values();
    public final boolean three, corner, pinch;
    public final Scope cornerScope, pinchScope;

    DesktopGestures(boolean three, Scope corner, Scope pinch) {
        this.three = three;
        this.cornerScope = corner;
        this.pinchScope = pinch;
        this.corner = corner != Scope.OFF;
        this.pinch = pinch != Scope.OFF;
    }

    public boolean hasGlobal() {
        return cornerScope == Scope.GLOBAL || pinchScope == Scope.GLOBAL;
    }

    /** Strip desktop-only preferences before handing a mode to the in-app recognizer. */
    public DesktopGestures inApps() {
        return of(false, cornerScope == Scope.GLOBAL, pinchScope == Scope.GLOBAL);
    }

    /** Older helpers understand global corner first, then desktop gestures only. */
    public DesktopGestures narrowerScope() {
        if (pinchScope == Scope.GLOBAL) return of(three, cornerScope, Scope.DESKTOP);
        return of(three, corner, pinch);
    }

    public static DesktopGestures of(boolean three, boolean corner, boolean pinch) {
        return of(three, Scope.from(corner, false), Scope.from(pinch, false));
    }

    public static DesktopGestures of(boolean three, Scope corner, Scope pinch) {
        for (DesktopGestures mode : MODES) {
            if (mode.three == three && mode.cornerScope == corner && mode.pinchScope == pinch) return mode;
        }
        throw new IllegalArgumentException("Invalid gesture scope");
    }
}
