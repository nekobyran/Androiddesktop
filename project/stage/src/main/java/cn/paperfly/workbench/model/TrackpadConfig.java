package cn.paperfly.workbench.model;

/** Immutable companion input preferences. No display or workspace identity is stored here. */
public final class TrackpadConfig {
    public enum SwipeDirection { LEFT, RIGHT, UP, DOWN }
    public enum Preset {
        MAC("Mac 风格"), COMPATIBLE("系统兼容"), CLASSIC("经典");
        public final String label;
        Preset(String label) { this.label = label; }
    }

    public enum Action {
        NEXT("下个应用"), PREVIOUS("上个应用"), FULLSCREEN("工作台全屏"), MENU("主菜单"),
        BACK("返回"), PICK("添加应用"), SHELF("暂存架"), NONE("无操作");
        public final String label;
        Action(String label) { this.label = label; }
    }

    public enum Option { INERTIA, PINCH, SMART_ZOOM, HAPTICS, PURE, TUTORIAL_SEEN, DRAG_PRIORITY }

    public static final TrackpadConfig DEFAULT = new TrackpadConfig(Preset.MAC);
    public final Preset preset;
    public final boolean inertia, pinch, smartZoom, haptics, pure, tutorialSeen, dragPriority;
    private final Action[] actions;

    public TrackpadConfig(Preset preset) {
        this(preset, true, true, true, true, false, false, false, null);
    }

    public TrackpadConfig(Preset preset, boolean inertia, boolean pinch, boolean smartZoom,
                          boolean haptics, boolean pure, boolean tutorialSeen, boolean dragPriority, Action[] actions) {
        this.preset = preset;
        this.inertia = inertia;
        this.pinch = pinch;
        this.smartZoom = smartZoom;
        this.haptics = haptics;
        this.pure = pure;
        this.tutorialSeen = tutorialSeen;
        this.dragPriority = dragPriority;
        this.actions = actions == null
                ? new Action[] { Action.NEXT, Action.PREVIOUS, Action.FULLSCREEN, Action.MENU }
                : actions.clone();
    }

    public Action action(SwipeDirection direction) { return actions[direction.ordinal()]; }

    public TrackpadConfig withPreset(Preset value) {
        return new TrackpadConfig(value, inertia, pinch, smartZoom, haptics, pure, tutorialSeen, dragPriority, actions);
    }

    public TrackpadConfig withAction(SwipeDirection direction, Action value) {
        Action[] updated = actions.clone();
        updated[direction.ordinal()] = value;
        return new TrackpadConfig(preset, inertia, pinch, smartZoom, haptics, pure, tutorialSeen, dragPriority, updated);
    }

    public TrackpadConfig with(Option key, boolean value) {
        return new TrackpadConfig(preset, key == Option.INERTIA ? value : inertia,
                key == Option.PINCH ? value : pinch, key == Option.SMART_ZOOM ? value : smartZoom,
                key == Option.HAPTICS ? value : haptics, key == Option.PURE ? value : pure,
                key == Option.TUTORIAL_SEEN ? value : tutorialSeen,
                key == Option.DRAG_PRIORITY ? value : dragPriority, actions);
    }
}
