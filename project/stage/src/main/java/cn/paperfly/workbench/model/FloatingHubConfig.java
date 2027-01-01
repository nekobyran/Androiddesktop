package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Pure-Java persisted configuration for the unified edge floating hub capsule.
 * Always keeps {@link Action#MENU} so users can never lock themselves out of workspace settings.
 */
public final class FloatingHubConfig {
    public static final int MIN_ACTIONS = 1;
    public static final int MAX_ACTIONS = 4;
    public static final int MIN_QUICK_SWITCH_MODES = 2;
    public static final float MIN_VERTICAL_FRACTION = 0.12f;
    public static final float MAX_VERTICAL_FRACTION = 0.78f;
    public static final float DEFAULT_VERTICAL_FRACTION = 0.26f;
    public static final float TOP_CORNER_VERTICAL_FRACTION = MIN_VERTICAL_FRACTION;
    public static final float BOTTOM_CORNER_VERTICAL_FRACTION = MAX_VERTICAL_FRACTION;

    public enum Action {
        MENU("主菜单", "必留 · 打开工作台控制中心"),
        SWITCH_MODE("切换模式", "一键切换常用模式或弹出选择菜单"),
        OPEN_ON_PHYSICAL("回到物理屏", "当前应用切回物理主屏"),
        ENLARGE("放大主窗", "临时收起应用栏与 Dock，留在虚拟屏内"),
        DOCK("展开 Dock", "浮出底部应用栏"),
        ADD_APP("添加应用", "打开应用选择器"),
        FULLSCREEN("工作台全屏", "切换沉浸全屏"),
        RAIL_ACTIVE("侧栏活跃", "切换侧栏应用实时运行或省电暂停"),
        BACK_APP("发送返回", "向当前应用发送一次返回"),
        TRANSFER_SHELF("跨窗暂存架", "打开跨窗传输中转站"),
        HOME("回到主页面", "回到工作台管理主页");

        public final String label;
        public final String detail;

        Action(String label, String detail) {
            this.label = label;
            this.detail = detail;
        }
    }

    public enum IdleStyle {
        /** Collapse to a 4.5dp slim silver bar along the screen edge when idle. */
        EDGE_BAR("收成贴边细条", "平时仅留极细微条，轻点或向内轻滑展开"),
        /** Keep the expanded capsule visible at reduced alpha when idle. */
        TRANSLUCENT_CAPSULE("保持半透明胶囊", "常驻屏幕边缘，一步直达快捷按钮");

        public final String label;
        public final String detail;

        IdleStyle(String label, String detail) {
            this.label = label;
            this.detail = detail;
        }
    }

    public enum SwitchModeBehavior {
        /** One-tap cycles through {@link #quickSwitchModes}. */
        QUICK_SWITCH("一键切换", "点一下按下方顺序直接切换常用模式"),
        /** Tap opens the full mode picker menu. */
        PICKER_MENU("弹出可选菜单", "点一下弹出模式选择菜单，自由选择任意模式");

        public final String label;
        public final String detail;

        SwitchModeBehavior(String label, String detail) {
            this.label = label;
            this.detail = detail;
        }
    }

    public enum Placement {
        /** Default: dock in the open space at the top of the Stage left/right rail; fall back to edge hub otherwise. */
        AUTO("自动空档", "有侧栏时停在顶部空档，无空档时贴边悬浮"),
        /** Anchor to screen top-left; embeds into the left rail top space when available. */
        TOP_LEFT("左上角", "停靠左上角，左侧栏时嵌入顶部空档"),
        /** Anchor to screen bottom-left; embeds into the left rail bottom space when available. */
        BOTTOM_LEFT("左下角", "停靠左下角，左侧栏时嵌入底部空档"),
        /** Anchor to screen top-right; embeds into the right rail top space when available. */
        TOP_RIGHT("右上角", "停靠右上角，右侧栏时嵌入顶部空档"),
        /** Anchor to screen bottom-right; embeds into the right rail bottom space when available. */
        BOTTOM_RIGHT("右下角", "停靠右下角，右侧栏时嵌入底部空档"),
        /** Always use the edge-docked floating hub at any user-dragged height across all modes. */
        FREE_EDGE("自由贴边", "全模式释放侧栏空档，左右边缘任意高度拖动");

        public final String label;
        public final String detail;

        Placement(String label, String detail) {
            this.label = label;
            this.detail = detail;
        }

        public boolean isCorner() {
            return this == TOP_LEFT || this == BOTTOM_LEFT || this == TOP_RIGHT || this == BOTTOM_RIGHT;
        }

        public boolean isRight() {
            return this == TOP_RIGHT || this == BOTTOM_RIGHT;
        }

        public boolean isBottom() {
            return this == BOTTOM_LEFT || this == BOTTOM_RIGHT;
        }

        public static Placement corner(boolean right, boolean bottom) {
            if (right) return bottom ? BOTTOM_RIGHT : TOP_RIGHT;
            return bottom ? BOTTOM_LEFT : TOP_LEFT;
        }
    }

    public static final List<Action> DEFAULT_ACTIONS = Collections.unmodifiableList(
            Arrays.asList(Action.MENU, Action.SWITCH_MODE, Action.ADD_APP));

    public static final List<WorkspaceMode> DEFAULT_QUICK_SWITCH_MODES = Collections.unmodifiableList(
            Arrays.asList(WorkspaceMode.STAGE, WorkspaceMode.PARALLEL));

    public static final SwitchModeBehavior DEFAULT_SWITCH_MODE_BEHAVIOR = SwitchModeBehavior.QUICK_SWITCH;

    public static final Placement DEFAULT_PLACEMENT = Placement.AUTO;

    public static final FloatingHubConfig DEFAULT = new FloatingHubConfig(
            DEFAULT_ACTIONS, IdleStyle.EDGE_BAR, false, DEFAULT_VERTICAL_FRACTION,
            DEFAULT_QUICK_SWITCH_MODES, DEFAULT_SWITCH_MODE_BEHAVIOR, DEFAULT_PLACEMENT);

    public final List<Action> actions;
    public final IdleStyle idleStyle;
    public final boolean dockedRight;
    public final float verticalFraction;
    public final List<WorkspaceMode> quickSwitchModes;
    public final SwitchModeBehavior switchModeBehavior;
    public final Placement placement;

    public FloatingHubConfig(List<Action> actions, IdleStyle idleStyle,
                             boolean dockedRight, float verticalFraction) {
        this(actions, idleStyle, dockedRight, verticalFraction,
                DEFAULT_QUICK_SWITCH_MODES, DEFAULT_SWITCH_MODE_BEHAVIOR, DEFAULT_PLACEMENT);
    }

    public FloatingHubConfig(List<Action> actions, IdleStyle idleStyle,
                             boolean dockedRight, float verticalFraction,
                             List<WorkspaceMode> quickSwitchModes) {
        this(actions, idleStyle, dockedRight, verticalFraction,
                quickSwitchModes, DEFAULT_SWITCH_MODE_BEHAVIOR, DEFAULT_PLACEMENT);
    }

    public FloatingHubConfig(List<Action> actions, IdleStyle idleStyle,
                             boolean dockedRight, float verticalFraction,
                             List<WorkspaceMode> quickSwitchModes,
                             SwitchModeBehavior switchModeBehavior) {
        this(actions, idleStyle, dockedRight, verticalFraction,
                quickSwitchModes, switchModeBehavior, DEFAULT_PLACEMENT);
    }

    public FloatingHubConfig(List<Action> actions, IdleStyle idleStyle,
                             boolean dockedRight, float verticalFraction,
                             List<WorkspaceMode> quickSwitchModes,
                             SwitchModeBehavior switchModeBehavior,
                             Placement placement) {
        Objects.requireNonNull(actions, "Floating hub actions required");
        Objects.requireNonNull(idleStyle, "Floating hub idle style required");
        Objects.requireNonNull(quickSwitchModes, "Floating hub quick switch modes required");
        Objects.requireNonNull(switchModeBehavior, "Floating hub switch mode behavior required");
        Objects.requireNonNull(placement, "Floating hub placement required");
        if (!Float.isFinite(verticalFraction) || verticalFraction < 0f || verticalFraction > 1f) {
            throw new IllegalArgumentException("Invalid floating hub verticalFraction");
        }
        LinkedHashSet<Action> unique = new LinkedHashSet<>();
        for (Action action : actions) {
            if (action == null) throw new IllegalArgumentException("Null floating hub action");
            if (!unique.add(action)) throw new IllegalArgumentException("Duplicate floating hub action");
        }
        if (unique.size() < MIN_ACTIONS || unique.size() > MAX_ACTIONS) {
            throw new IllegalArgumentException("Floating hub actions count out of bounds: " + unique.size());
        }
        if (!unique.contains(Action.MENU)) {
            throw new IllegalArgumentException("Floating hub must retain MENU action");
        }
        LinkedHashSet<WorkspaceMode> uniqueModes = new LinkedHashSet<>();
        for (WorkspaceMode mode : quickSwitchModes) {
            if (mode == null) throw new IllegalArgumentException("Null quick switch mode");
            if (!uniqueModes.add(mode)) throw new IllegalArgumentException("Duplicate quick switch mode");
        }
        if (uniqueModes.size() < MIN_QUICK_SWITCH_MODES) {
            throw new IllegalArgumentException("Quick switch modes count out of bounds: " + uniqueModes.size());
        }
        this.actions = Collections.unmodifiableList(new ArrayList<>(unique));
        this.idleStyle = idleStyle;
        this.dockedRight = dockedRight;
        this.verticalFraction = clampVerticalFraction(verticalFraction);
        this.quickSwitchModes = Collections.unmodifiableList(new ArrayList<>(uniqueModes));
        this.switchModeBehavior = switchModeBehavior;
        this.placement = placement;
    }

    public static float clampVerticalFraction(float fraction) {
        if (!Float.isFinite(fraction)) return DEFAULT_VERTICAL_FRACTION;
        return Math.max(MIN_VERTICAL_FRACTION, Math.min(MAX_VERTICAL_FRACTION, fraction));
    }

    public boolean contains(Action action) {
        return action != null && actions.contains(action);
    }

    /** Return actions with MENU pinned first (top in vertical capsules) while preserving relative order of others. */
    public List<Action> verticalOrderedActions() {
        if (!actions.isEmpty() && actions.get(0) == Action.MENU) return actions;
        List<Action> ordered = new ArrayList<>(actions.size());
        if (actions.contains(Action.MENU)) ordered.add(Action.MENU);
        for (Action action : actions) {
            if (action != Action.MENU) ordered.add(action);
        }
        return Collections.unmodifiableList(ordered);
    }

    public boolean hasQuickSwitchMode(WorkspaceMode mode) {
        return mode != null && quickSwitchModes.contains(mode);
    }

    public int quickSwitchIndex(WorkspaceMode mode) {
        return mode == null ? -1 : quickSwitchModes.indexOf(mode);
    }

    /**
     * Resolve the next mode for one-tap quick switching:
     * - When {@code current} is in {@link #quickSwitchModes}, advance to the next item (wrapping A <-> B).
     * - Otherwise jump to the first configured mode.
     */
    public WorkspaceMode nextQuickSwitchMode(WorkspaceMode current) {
        int index = quickSwitchIndex(current);
        if (index >= 0) {
            return quickSwitchModes.get((index + 1) % quickSwitchModes.size());
        }
        return quickSwitchModes.get(0);
    }

    public boolean effectiveDockedRight() {
        return placement.isCorner() ? placement.isRight() : dockedRight;
    }

    public float effectiveVerticalFraction() {
        if (!placement.isCorner()) return verticalFraction;
        return placement.isBottom() ? BOTTOM_CORNER_VERTICAL_FRACTION : TOP_CORNER_VERTICAL_FRACTION;
    }

    /** Toggle a mode in the quick-switch cycle while keeping at least {@link #MIN_QUICK_SWITCH_MODES} modes. */
    public FloatingHubConfig toggleQuickSwitchMode(WorkspaceMode mode) {
        if (mode == null) return this;
        List<WorkspaceMode> next = new ArrayList<>(quickSwitchModes);
        if (next.contains(mode)) {
            if (next.size() <= MIN_QUICK_SWITCH_MODES) return this;
            next.remove(mode);
        } else {
            next.add(mode);
        }
        return new FloatingHubConfig(actions, idleStyle, dockedRight, verticalFraction, next, switchModeBehavior, placement);
    }

    public FloatingHubConfig withQuickSwitchModes(List<WorkspaceMode> next) {
        return new FloatingHubConfig(actions, idleStyle, dockedRight, verticalFraction, next, switchModeBehavior, placement);
    }

    public FloatingHubConfig withSwitchModeBehavior(SwitchModeBehavior next) {
        Objects.requireNonNull(next, "Floating hub switch mode behavior required");
        return switchModeBehavior == next ? this
                : new FloatingHubConfig(actions, idleStyle, dockedRight, verticalFraction, quickSwitchModes, next, placement);
    }

    public FloatingHubConfig withPlacement(Placement next) {
        Objects.requireNonNull(next, "Floating hub placement required");
        return placement == next ? this
                : new FloatingHubConfig(actions, idleStyle, dockedRight, verticalFraction, quickSwitchModes, switchModeBehavior, next);
    }

    public FloatingHubConfig withPlacementAndPosition(Placement nextPlacement,
                                                      boolean nextDockedRight,
                                                      float nextVerticalFraction) {
        Objects.requireNonNull(nextPlacement, "Floating hub placement required");
        float clamped = clampVerticalFraction(nextVerticalFraction);
        if (placement == nextPlacement
                && dockedRight == nextDockedRight
                && Math.abs(verticalFraction - clamped) < 0.0005f) {
            return this;
        }
        return new FloatingHubConfig(actions, idleStyle, nextDockedRight, clamped,
                quickSwitchModes, switchModeBehavior, nextPlacement);
    }

    /** Toggle an optional action in place, keeping MENU at the leading position. */
    public FloatingHubConfig toggleAction(Action action) {
        if (action == null || action == Action.MENU) return this;
        List<Action> next = new ArrayList<>(verticalOrderedActions());
        if (next.contains(action)) {
            next.remove(action);
        } else {
            if (next.size() >= MAX_ACTIONS) return this;
            next.add(action);
        }
        return new FloatingHubConfig(next, idleStyle, dockedRight, verticalFraction, quickSwitchModes, switchModeBehavior, placement);
    }

    /** Change a single visible slot without dropping or reordering its neighbors. */
    public FloatingHubConfig replaceAction(Action previous, Action replacement) {
        if (previous == null || previous == Action.MENU || replacement == null
                || !contains(previous) || contains(replacement)) return this;
        // Legacy horizontal bars can have MENU in any slot. Pinning it is a presentation rule.
        List<Action> next = new ArrayList<>(actions);
        next.set(next.indexOf(previous), replacement);
        return withActions(next);
    }

    public FloatingHubConfig withActions(List<Action> next) {
        return new FloatingHubConfig(next, idleStyle, dockedRight, verticalFraction, quickSwitchModes, switchModeBehavior, placement);
    }

    public FloatingHubConfig withIdleStyle(IdleStyle next) {
        Objects.requireNonNull(next, "Floating hub idle style required");
        return idleStyle == next ? this
                : new FloatingHubConfig(actions, next, dockedRight, verticalFraction, quickSwitchModes, switchModeBehavior, placement);
    }

    public FloatingHubConfig withPosition(boolean nextDockedRight, float nextVerticalFraction) {
        float clamped = clampVerticalFraction(nextVerticalFraction);
        if (dockedRight == nextDockedRight && Math.abs(verticalFraction - clamped) < 0.0005f) return this;
        return new FloatingHubConfig(actions, idleStyle, nextDockedRight, clamped, quickSwitchModes, switchModeBehavior, placement);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof FloatingHubConfig)) return false;
        FloatingHubConfig that = (FloatingHubConfig) other;
        return dockedRight == that.dockedRight
                && Float.compare(that.verticalFraction, verticalFraction) == 0
                && idleStyle == that.idleStyle
                && switchModeBehavior == that.switchModeBehavior
                && placement == that.placement
                && actions.equals(that.actions)
                && quickSwitchModes.equals(that.quickSwitchModes);
    }

    @Override
    public int hashCode() {
        int result = actions.hashCode();
        result = 31 * result + idleStyle.hashCode();
        result = 31 * result + (dockedRight ? 1 : 0);
        result = 31 * result + Float.floatToIntBits(verticalFraction);
        result = 31 * result + quickSwitchModes.hashCode();
        result = 31 * result + switchModeBehavior.hashCode();
        result = 31 * result + placement.hashCode();
        return result;
    }
}
