package cn.paperfly.workbench;

import cn.paperfly.workbench.model.ParallelLayoutPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Pure-Java action planner for tapping a Multitask (Parallel) divider bar. */
final class ParallelDividerPlan {
    private static final float RESET_EPSILON = ParallelLayoutPreferences.FRACTION_EPSILON;

    static final class SwapPlan {
        final String label;
        final String detail;
        final ParallelLayout.Preset targetPreset;
        final List<String> reorderedCardIds;
        final float[] targetFractions;

        SwapPlan(String label, String detail, ParallelLayout.Preset targetPreset,
                 List<String> reorderedCardIds, float[] targetFractions) {
            this.label = label;
            this.detail = detail;
            this.targetPreset = targetPreset;
            this.reorderedCardIds = Collections.unmodifiableList(new ArrayList<>(reorderedCardIds));
            this.targetFractions = targetFractions.clone();
        }
    }

    static final class LayoutSwitch {
        final String label;
        final String detail;
        final ParallelLayout.Preset targetPreset;

        LayoutSwitch(String label, String detail, ParallelLayout.Preset targetPreset) {
            this.label = label;
            this.detail = detail;
            this.targetPreset = targetPreset;
        }
    }

    final ParallelLayout.Preset preset;
    final ParallelLayout.Axis axis;
    final SwapPlan swap;
    final List<LayoutSwitch> layoutSwitches;
    final boolean showMoreLayouts;
    final boolean canResetFraction;
    final float resetFraction;

    private ParallelDividerPlan(ParallelLayout.Preset preset, ParallelLayout.Axis axis, SwapPlan swap,
                                List<LayoutSwitch> layoutSwitches, boolean showMoreLayouts,
                                boolean canResetFraction, float resetFraction) {
        this.preset = preset;
        this.axis = axis;
        this.swap = swap;
        this.layoutSwitches = Collections.unmodifiableList(layoutSwitches);
        this.showMoreLayouts = showMoreLayouts;
        this.canResetFraction = canResetFraction;
        this.resetFraction = resetFraction;
    }

    static ParallelDividerPlan build(ParallelLayout.Preset preset, ParallelLayout.Axis axis, List<String> cardIds,
                                     List<String> cardNames, float[] currentFractions) {
        if (preset == null || axis == null || cardIds == null || cardIds.size() != preset.tileCount
                || currentFractions == null || currentFractions.length != ParallelLayout.Axis.values().length) {
            return null;
        }
        SwapPlan swap = buildSwap(preset, axis, cardIds, cardNames, currentFractions);
        if (swap == null) return null;
        List<LayoutSwitch> switches = buildLayoutSwitches(preset);
        float defaultVal = ParallelLayout.defaultFraction(preset, axis);
        boolean canReset = canResetAxis(preset, axis, currentFractions);
        return new ParallelDividerPlan(preset, axis, swap, switches,
                preset.tileCount >= 3, canReset, defaultVal);
    }

    private static boolean canResetAxis(ParallelLayout.Preset preset, ParallelLayout.Axis axis, float[] cur) {
        if (preset.usesTriColumns() && axis.isColumn()) {
            return Math.abs(cur[ParallelLayout.Axis.COLUMNS.ordinal()]
                    - ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.COLUMNS)) > RESET_EPSILON
                    || Math.abs(cur[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()]
                    - ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.SECOND_COLUMNS)) > RESET_EPSILON;
        }
        if (preset.usesTriRows() && !axis.isColumn()) {
            ParallelLayout.Axis firstRow = preset == ParallelLayout.Preset.FOUR_LEFT_MAIN
                    ? ParallelLayout.Axis.TRAILING_ROWS : ParallelLayout.Axis.ROWS;
            return Math.abs(cur[firstRow.ordinal()] - ParallelLayout.defaultFraction(preset, firstRow)) > RESET_EPSILON
                    || Math.abs(cur[ParallelLayout.Axis.SECOND_ROWS.ordinal()]
                    - ParallelLayout.defaultFraction(preset, ParallelLayout.Axis.SECOND_ROWS)) > RESET_EPSILON;
        }
        return Math.abs(cur[axis.ordinal()] - ParallelLayout.defaultFraction(preset, axis)) > RESET_EPSILON;
    }

    private static SwapPlan buildSwap(ParallelLayout.Preset preset, ParallelLayout.Axis axis, List<String> cardIds,
                                      List<String> cardNames, float[] cur) {
        switch (preset) {
            case PAIR_LEFT_RIGHT:
                if (axis == ParallelLayout.Axis.COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 0, 1);
                return null;
            case PAIR_TOP_BOTTOM:
                if (axis == ParallelLayout.Axis.ROWS) return pairSwap(preset, cardIds, cardNames, cur, 0, 1);
                return null;
            case THREE_LEFT_MAIN:
                if (axis == ParallelLayout.Axis.TRAILING_ROWS) return pairSwap(preset, cardIds, cardNames, cur, 1, 2);
                if (axis == ParallelLayout.Axis.COLUMNS) {
                    float[] next = defaults(ParallelLayout.Preset.THREE_RIGHT_MAIN);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    next[ParallelLayout.Axis.ROWS.ordinal()] = ParallelLayout.clampFraction(cur[ParallelLayout.Axis.TRAILING_ROWS.ordinal()]);
                    return new SwapPlan("左右对调", "左窗 ⇄ 右侧双窗", ParallelLayout.Preset.THREE_RIGHT_MAIN,
                            reorder(cardIds, 1, 2, 0), next);
                }
                return null;
            case THREE_RIGHT_MAIN:
                if (axis == ParallelLayout.Axis.ROWS) return pairSwap(preset, cardIds, cardNames, cur, 0, 1);
                if (axis == ParallelLayout.Axis.COLUMNS) {
                    float[] next = defaults(ParallelLayout.Preset.THREE_LEFT_MAIN);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    next[ParallelLayout.Axis.TRAILING_ROWS.ordinal()] = ParallelLayout.clampFraction(cur[ParallelLayout.Axis.ROWS.ordinal()]);
                    return new SwapPlan("左右对调", "左侧双窗 ⇄ 右窗", ParallelLayout.Preset.THREE_LEFT_MAIN,
                            reorder(cardIds, 2, 0, 1), next);
                }
                return null;
            case THREE_TOP_MAIN:
                if (axis == ParallelLayout.Axis.COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 1, 2);
                if (axis == ParallelLayout.Axis.ROWS) {
                    float[] next = defaults(ParallelLayout.Preset.THREE_BOTTOM_MAIN);
                    next[ParallelLayout.Axis.ROWS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.ROWS.ordinal()]);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampFraction(cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    return new SwapPlan("上下对调", "上窗 ⇄ 下侧双窗", ParallelLayout.Preset.THREE_BOTTOM_MAIN,
                            reorder(cardIds, 1, 2, 0), next);
                }
                return null;
            case THREE_BOTTOM_MAIN:
                if (axis == ParallelLayout.Axis.COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 0, 1);
                if (axis == ParallelLayout.Axis.ROWS) {
                    float[] next = defaults(ParallelLayout.Preset.THREE_TOP_MAIN);
                    next[ParallelLayout.Axis.ROWS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.ROWS.ordinal()]);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampFraction(cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    return new SwapPlan("上下对调", "上侧双窗 ⇄ 下窗", ParallelLayout.Preset.THREE_TOP_MAIN,
                            reorder(cardIds, 2, 0, 1), next);
                }
                return null;
            case THREE_COLUMNS:
                if (axis == ParallelLayout.Axis.COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 0, 1);
                if (axis == ParallelLayout.Axis.SECOND_COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 1, 2);
                return null;
            case FOUR_GRID:
                if (axis == ParallelLayout.Axis.ROWS) return pairSwap(preset, cardIds, cardNames, cur, 0, 2);
                if (axis == ParallelLayout.Axis.TRAILING_ROWS) return pairSwap(preset, cardIds, cardNames, cur, 1, 3);
                if (axis == ParallelLayout.Axis.COLUMNS) {
                    float[] next = defaults(ParallelLayout.Preset.FOUR_GRID);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    next[ParallelLayout.Axis.ROWS.ordinal()] = ParallelLayout.clampFraction(cur[ParallelLayout.Axis.TRAILING_ROWS.ordinal()]);
                    next[ParallelLayout.Axis.TRAILING_ROWS.ordinal()] = ParallelLayout.clampFraction(cur[ParallelLayout.Axis.ROWS.ordinal()]);
                    return new SwapPlan("左右对调", "左列两窗 ⇄ 右列两窗", ParallelLayout.Preset.FOUR_GRID,
                            reorder(cardIds, 1, 0, 3, 2), next);
                }
                return null;
            case FOUR_TOP_THREE:
                if (axis == ParallelLayout.Axis.COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 0, 1);
                if (axis == ParallelLayout.Axis.SECOND_COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 1, 2);
                if (axis == ParallelLayout.Axis.ROWS) {
                    float[] next = defaults(ParallelLayout.Preset.FOUR_BOTTOM_THREE);
                    next[ParallelLayout.Axis.ROWS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.ROWS.ordinal()]);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampTriFirst(cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    next[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] = ParallelLayout.clampTriSecond(
                            cur[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()], next[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    return new SwapPlan("上下对调", "上侧三窗 ⇄ 下窗", ParallelLayout.Preset.FOUR_BOTTOM_THREE,
                            reorder(cardIds, 3, 0, 1, 2), next);
                }
                return null;
            case FOUR_BOTTOM_THREE:
                if (axis == ParallelLayout.Axis.COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 1, 2);
                if (axis == ParallelLayout.Axis.SECOND_COLUMNS) return pairSwap(preset, cardIds, cardNames, cur, 2, 3);
                if (axis == ParallelLayout.Axis.ROWS) {
                    float[] next = defaults(ParallelLayout.Preset.FOUR_TOP_THREE);
                    next[ParallelLayout.Axis.ROWS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.ROWS.ordinal()]);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampTriFirst(cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    next[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()] = ParallelLayout.clampTriSecond(
                            cur[ParallelLayout.Axis.SECOND_COLUMNS.ordinal()], next[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    return new SwapPlan("上下对调", "上窗 ⇄ 下侧三窗", ParallelLayout.Preset.FOUR_TOP_THREE,
                            reorder(cardIds, 1, 2, 3, 0), next);
                }
                return null;
            case FOUR_LEFT_MAIN:
                if (axis == ParallelLayout.Axis.TRAILING_ROWS) return pairSwap(preset, cardIds, cardNames, cur, 1, 2);
                if (axis == ParallelLayout.Axis.SECOND_ROWS) return pairSwap(preset, cardIds, cardNames, cur, 2, 3);
                if (axis == ParallelLayout.Axis.COLUMNS) {
                    float[] next = defaults(ParallelLayout.Preset.FOUR_RIGHT_MAIN);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    next[ParallelLayout.Axis.ROWS.ordinal()] = ParallelLayout.clampTriFirst(cur[ParallelLayout.Axis.TRAILING_ROWS.ordinal()]);
                    next[ParallelLayout.Axis.SECOND_ROWS.ordinal()] = ParallelLayout.clampTriSecond(
                            cur[ParallelLayout.Axis.SECOND_ROWS.ordinal()], next[ParallelLayout.Axis.ROWS.ordinal()]);
                    return new SwapPlan("左右对调", "左窗 ⇄ 右侧三窗", ParallelLayout.Preset.FOUR_RIGHT_MAIN,
                            reorder(cardIds, 1, 2, 3, 0), next);
                }
                return null;
            case FOUR_RIGHT_MAIN:
                if (axis == ParallelLayout.Axis.ROWS) return pairSwap(preset, cardIds, cardNames, cur, 0, 1);
                if (axis == ParallelLayout.Axis.SECOND_ROWS) return pairSwap(preset, cardIds, cardNames, cur, 1, 2);
                if (axis == ParallelLayout.Axis.COLUMNS) {
                    float[] next = defaults(ParallelLayout.Preset.FOUR_LEFT_MAIN);
                    next[ParallelLayout.Axis.COLUMNS.ordinal()] = ParallelLayout.clampFraction(1f - cur[ParallelLayout.Axis.COLUMNS.ordinal()]);
                    next[ParallelLayout.Axis.TRAILING_ROWS.ordinal()] = ParallelLayout.clampTriFirst(cur[ParallelLayout.Axis.ROWS.ordinal()]);
                    next[ParallelLayout.Axis.SECOND_ROWS.ordinal()] = ParallelLayout.clampTriSecond(
                            cur[ParallelLayout.Axis.SECOND_ROWS.ordinal()], next[ParallelLayout.Axis.TRAILING_ROWS.ordinal()]);
                    return new SwapPlan("左右对调", "左侧三窗 ⇄ 右窗", ParallelLayout.Preset.FOUR_LEFT_MAIN,
                            reorder(cardIds, 3, 0, 1, 2), next);
                }
                return null;
            default:
                return null;
        }
    }

    private static SwapPlan pairSwap(ParallelLayout.Preset preset, List<String> cardIds, List<String> cardNames,
                                     float[] cur, int firstIndex, int secondIndex) {
        List<String> swapped = new ArrayList<>(cardIds);
        Collections.swap(swapped, firstIndex, secondIndex);
        String firstName = nameAt(cardNames, firstIndex);
        String secondName = nameAt(cardNames, secondIndex);
        String detail = firstName != null && secondName != null ? firstName + " ⇄ " + secondName : null;
        return new SwapPlan("对调应用", detail, preset, swapped, cur);
    }

    private static String nameAt(List<String> names, int index) {
        if (names == null || index < 0 || index >= names.size()) return null;
        String value = names.get(index);
        return value == null || value.isEmpty() ? null : value;
    }

    private static List<String> reorder(List<String> cardIds, int... indices) {
        List<String> out = new ArrayList<>(indices.length);
        for (int index : indices) out.add(cardIds.get(index));
        return out;
    }

    private static float[] defaults(ParallelLayout.Preset preset) {
        float[] out = new float[ParallelLayout.Axis.values().length];
        for (ParallelLayout.Axis axis : ParallelLayout.Axis.values()) {
            out[axis.ordinal()] = ParallelLayout.defaultFraction(preset, axis);
        }
        return out;
    }

    private static List<LayoutSwitch> buildLayoutSwitches(ParallelLayout.Preset preset) {
        List<LayoutSwitch> list = new ArrayList<>(2);
        switch (preset) {
            case PAIR_LEFT_RIGHT:
                list.add(new LayoutSwitch("上下布局", "切换为上下双分", ParallelLayout.Preset.PAIR_TOP_BOTTOM));
                break;
            case PAIR_TOP_BOTTOM:
                list.add(new LayoutSwitch("左右布局", "切换为左右双分", ParallelLayout.Preset.PAIR_LEFT_RIGHT));
                break;
            case THREE_LEFT_MAIN:
            case THREE_COLUMNS:
                list.add(new LayoutSwitch("上下布局", "切换为上一下二", ParallelLayout.Preset.THREE_TOP_MAIN));
                break;
            case THREE_RIGHT_MAIN:
                list.add(new LayoutSwitch("上下布局", "切换为上二下一", ParallelLayout.Preset.THREE_BOTTOM_MAIN));
                break;
            case THREE_TOP_MAIN:
                list.add(new LayoutSwitch("左右布局", "切换为左一右二", ParallelLayout.Preset.THREE_LEFT_MAIN));
                break;
            case THREE_BOTTOM_MAIN:
                list.add(new LayoutSwitch("左右布局", "切换为左二右一", ParallelLayout.Preset.THREE_RIGHT_MAIN));
                break;
            case FOUR_GRID:
                list.add(new LayoutSwitch("上下布局", "切换为上三下一", ParallelLayout.Preset.FOUR_TOP_THREE));
                list.add(new LayoutSwitch("左右布局", "切换为左一右三", ParallelLayout.Preset.FOUR_LEFT_MAIN));
                break;
            case FOUR_TOP_THREE:
                list.add(new LayoutSwitch("左右布局", "切换为左一右三", ParallelLayout.Preset.FOUR_LEFT_MAIN));
                list.add(new LayoutSwitch("四宫格布局", "切换为均匀四宫格", ParallelLayout.Preset.FOUR_GRID));
                break;
            case FOUR_BOTTOM_THREE:
                list.add(new LayoutSwitch("左右布局", "切换为左三右一", ParallelLayout.Preset.FOUR_RIGHT_MAIN));
                list.add(new LayoutSwitch("四宫格布局", "切换为均匀四宫格", ParallelLayout.Preset.FOUR_GRID));
                break;
            case FOUR_LEFT_MAIN:
                list.add(new LayoutSwitch("上下布局", "切换为上三下一", ParallelLayout.Preset.FOUR_TOP_THREE));
                list.add(new LayoutSwitch("四宫格布局", "切换为均匀四宫格", ParallelLayout.Preset.FOUR_GRID));
                break;
            case FOUR_RIGHT_MAIN:
                list.add(new LayoutSwitch("上下布局", "切换为上一下三", ParallelLayout.Preset.FOUR_BOTTOM_THREE));
                list.add(new LayoutSwitch("四宫格布局", "切换为均匀四宫格", ParallelLayout.Preset.FOUR_GRID));
                break;
        }
        return list;
    }
}
