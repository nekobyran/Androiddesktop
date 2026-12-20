use super::*;

fn target_column(columns: &[NiriColumn], focused: &NiriWindow) -> Option<usize> {
    columns
        .iter()
        .position(|column| column.id == focused.column_id)
}

fn adjacent_column(columns: &[NiriColumn], focused: &NiriWindow, delta: i32) -> Option<usize> {
    let current = target_column(columns, focused)?;
    let next = current.checked_add_signed(delta as isize)?;
    (next < columns.len()).then_some(next)
}

fn nearest_row(column: &NiriColumn, windows: &[NiriWindow], row: i32) -> usize {
    column
        .rows
        .iter()
        .copied()
        .min_by_key(|index| {
            let candidate = &windows[*index];
            (
                candidate.row_index.abs_diff(row),
                candidate.row_index,
                candidate.id,
            )
        })
        .expect("visible niri column has rows")
}

fn normalize_column_weights(state: &mut NiriState, column_id: i32) {
    let indexes: Vec<usize> = state
        .windows
        .iter()
        .enumerate()
        .filter(|(_, window)| !window.floating && window.column_id == column_id)
        .map(|(index, _)| index)
        .collect();
    if indexes.is_empty() {
        return;
    }
    let total: i64 = indexes
        .iter()
        .map(|index| i64::from(state.windows[*index].height_weight))
        .sum();
    let scale = indexes.len() as i64 * i64::from(DEFAULT_HEIGHT_WEIGHT);
    for index in indexes {
        state.windows[index].height_weight =
            ((i64::from(state.windows[index].height_weight) * scale + total / 2) / total).max(1)
                as i32;
    }
}

fn set_height_share(
    state: &mut NiriState,
    focused_index: usize,
    visible: &HashSet<i32>,
    preset: i32,
) {
    let column_id = state.windows[focused_index].column_id;
    normalize_column_weights(state, column_id);
    let focused = &state.windows[focused_index];
    let siblings: Vec<usize> = state
        .windows
        .iter()
        .enumerate()
        .filter(|(index, window)| {
            *index != focused_index
                && !window.floating
                && window.column_id == focused.column_id
                && visible.contains(&window.id)
        })
        .map(|(index, _)| index)
        .collect();
    if siblings.is_empty() {
        state.windows[focused_index].full_height = false;
        return;
    }
    let (p, q) = match preset {
        NIRI_HEIGHT_THIRD => (1_i64, 3_i64),
        NIRI_HEIGHT_HALF => (1, 2),
        NIRI_HEIGHT_TWO_THIRDS => (2, 3),
        _ => return,
    };
    let total: i64 = siblings
        .iter()
        .map(|index| i64::from(state.windows[*index].height_weight))
        .sum();
    let visible_total = total + i64::from(state.windows[focused_index].height_weight);
    let target = (visible_total * p / q).clamp(1, visible_total - siblings.len() as i64);
    let remaining = visible_total - target;
    let mut cumulative = 0_i64;
    let mut allocated = 0_i64;
    let count = siblings.len();
    for (position, index) in siblings.into_iter().enumerate() {
        cumulative += i64::from(state.windows[index].height_weight);
        let end = if position + 1 == count {
            remaining
        } else {
            (remaining * cumulative / total)
                .clamp(allocated + 1, remaining - (count - position - 1) as i64)
        };
        state.windows[index].height_weight = (end - allocated) as i32;
        state.windows[index].full_height = false;
        allocated = end;
    }
    state.windows[focused_index].height_weight = target as i32;
    state.windows[focused_index].full_height = false;
}

fn greatest_common_divisor(mut a: i64, mut b: i64) -> i64 {
    a = a.abs();
    b = b.abs();
    while b != 0 {
        let remainder = a % b;
        a = b;
        b = remainder;
    }
    a.max(1)
}

fn reduced_fraction(numerator: i64, denominator: i64) -> (i32, i32) {
    if numerator <= 0 || denominator <= 0 {
        return MIN_WIDTH_FRACTION;
    }
    let divisor = greatest_common_divisor(numerator, denominator);
    let mut numerator = numerator / divisor;
    let mut denominator = denominator / divisor;
    if numerator > i64::from(i32::MAX) || denominator > i64::from(i32::MAX) {
        let scale = if denominator == 0 {
            0
        } else {
            ((numerator as f64 / denominator as f64) * 1_000_000.0).round() as i64
        };
        let scale = scale.clamp(1, 1_000_000);
        let divisor = greatest_common_divisor(scale, 1_000_000);
        numerator = scale / divisor;
        denominator = 1_000_000 / divisor;
    }
    (numerator as i32, denominator as i32)
}

fn adjust_width_fraction(numerator: i32, denominator: i32, percent: i32) -> (i32, i32) {
    let base_numerator = i64::from(numerator);
    let base_denominator = i64::from(denominator).max(1);
    let adjusted_numerator = 100_i64 * base_numerator + i64::from(percent) * base_denominator;
    let adjusted_denominator = 100_i64 * base_denominator;
    if adjusted_numerator <= 0 {
        return MIN_WIDTH_FRACTION;
    }
    if adjusted_numerator >= adjusted_denominator {
        return (1, 1);
    }
    reduced_fraction(adjusted_numerator, adjusted_denominator)
}

fn column_width_pixels(viewport_width: i32, gap: i32, numerator: i32, denominator: i32) -> i32 {
    let usable_width = (viewport_width - gap * 2).max(1);
    let denominator = i64::from(denominator).max(1);
    (((i64::from(viewport_width - gap) * i64::from(numerator)) / denominator) - i64::from(gap))
        .clamp(1, i64::from(usable_width)) as i32
}

fn next_width_preset(current_px: i32, backward: bool, viewport_width: i32, gap: i32) -> (i32, i32) {
    let presets = [(1, 3), (1, 2), (2, 3)];
    let resolved: Vec<i32> = presets
        .iter()
        .map(|&(numerator, denominator)| {
            column_width_pixels(viewport_width, gap, numerator, denominator)
        })
        .collect();
    if backward {
        resolved
            .iter()
            .rposition(|&pixels| i64::from(pixels) + 1 < i64::from(current_px))
            .map(|index| presets[index])
            .unwrap_or(presets[presets.len() - 1])
    } else {
        resolved
            .iter()
            .position(|&pixels| i64::from(current_px) + 1 < i64::from(pixels))
            .map(|index| presets[index])
            .unwrap_or(presets[0])
    }
}

fn usable_column_height(viewport_height: i32, gap: i32, row_count: i32) -> i32 {
    (viewport_height - gap * 2 - gap * (row_count - 1).max(0)).max(1)
}

fn focused_height_pixels(state: &NiriState, column: &NiriColumn, focused_id: i32) -> Option<i32> {
    let usable_height =
        usable_column_height(state.viewport_height, state.gap, column.rows.len() as i32);
    let total_weight: i64 = column
        .rows
        .iter()
        .map(|&index| i64::from(state.windows[index].height_weight))
        .sum();
    if total_weight <= 0 {
        return None;
    }
    let mut cumulative_before = 0_i64;
    for &index in &column.rows {
        let weight = i64::from(state.windows[index].height_weight);
        if state.windows[index].id == focused_id {
            let cumulative_after = cumulative_before + weight;
            let top = i64::from(usable_height) * cumulative_before / total_weight;
            let bottom = i64::from(usable_height) * cumulative_after / total_weight;
            return Some((bottom - top) as i32);
        }
        cumulative_before += weight;
    }
    None
}

fn next_height_preset(current_px: i32, usable_height: i32) -> i32 {
    let presets = [
        (NIRI_HEIGHT_THIRD, 1_i64, 3_i64),
        (NIRI_HEIGHT_HALF, 1, 2),
        (NIRI_HEIGHT_TWO_THIRDS, 2, 3),
    ];
    for (preset, numerator, denominator) in presets {
        let target_px = i64::from(usable_height) * numerator / denominator;
        if i64::from(current_px) + 1 < target_px {
            return preset;
        }
    }
    presets[0].0
}

fn set_column_width_fraction(
    state: &mut NiriState,
    column_id: i32,
    numerator: i32,
    denominator: i32,
    maximized: bool,
) {
    for window in state
        .windows
        .iter_mut()
        .filter(|window| !window.floating && window.column_id == column_id)
    {
        window.width_numerator = numerator;
        window.width_denominator = denominator;
        window.maximized = maximized;
        window.maximized_to_edges = false;
    }
}

fn next_column_id(state: &NiriState) -> i32 {
    state
        .windows
        .iter()
        .filter(|window| !window.floating)
        .map(|window| window.column_id)
        .max()
        .unwrap_or(-1)
        .saturating_add(1)
}

fn make_room_for_column(state: &mut NiriState, sequence: i32) {
    for window in state.windows.iter_mut().filter(|window| !window.floating) {
        if window.column_sequence >= sequence {
            window.column_sequence += 1;
        }
    }
}

fn reset_remaining_weight_if_alone(state: &mut NiriState, column_id: i32, visible: &HashSet<i32>) {
    let remaining: Vec<usize> = state
        .windows
        .iter()
        .enumerate()
        .filter(|(_, window)| !window.floating && window.column_id == column_id)
        .map(|(index, _)| index)
        .collect();
    if remaining.len() == 1 {
        let index = remaining[0];
        if visible.contains(&state.windows[index].id) {
            state.windows[index].height_weight = DEFAULT_HEIGHT_WEIGHT;
        }
    }
}

fn append_to_column(
    state: &mut NiriState,
    moved_index: usize,
    target_id: i32,
    target_sequence: i32,
    width: (i32, i32),
) {
    let next_row = state
        .windows
        .iter()
        .filter(|window| !window.floating && window.column_id == target_id)
        .map(|window| window.row_index + 1)
        .max()
        .unwrap_or(0);
    // A non-tabbed niri column loses maximized/full-height state when another
    // tile is inserted into it.
    for window in state
        .windows
        .iter_mut()
        .filter(|window| !window.floating && window.column_id == target_id)
    {
        window.full_height = false;
        window.maximized = false;
    }
    let moved = &mut state.windows[moved_index];
    moved.column_id = target_id;
    moved.column_sequence = target_sequence;
    moved.row_index = next_row;
    moved.width_numerator = width.0;
    moved.width_denominator = width.1;
    moved.height_weight = DEFAULT_HEIGHT_WEIGHT;
    moved.full_height = false;
    moved.maximized = false;
}

#[allow(clippy::too_many_arguments)]
fn extract_focused_to_new_column(
    state: &mut NiriState,
    focused_index: usize,
    source_id: i32,
    source_sequence: i32,
    width: (i32, i32),
    maximized: bool,
    to_right: bool,
    visible: &HashSet<i32>,
) -> i32 {
    let new_id = next_column_id(state);
    let new_sequence = if to_right {
        source_sequence.saturating_add(1)
    } else {
        source_sequence
    };
    make_room_for_column(state, new_sequence);
    let focused_id = state.windows[focused_index].id;
    {
        let moved = &mut state.windows[focused_index];
        moved.column_id = new_id;
        moved.column_sequence = new_sequence;
        moved.row_index = 0;
        moved.width_numerator = width.0;
        moved.width_denominator = width.1;
        moved.height_weight = DEFAULT_HEIGHT_WEIGHT;
        moved.full_height = false;
        moved.maximized = maximized;
    }
    reset_remaining_weight_if_alone(state, source_id, visible);
    state.focused_window_id = focused_id;
    new_id
}

fn expand_column_to_available_width(
    state: &mut NiriState,
    visible_ids: &[i32],
    visible: &HashSet<i32>,
) -> Result<(), String> {
    state.layout_visible(visible_ids)?;
    let Some(focused_index) = state.window_index(0) else {
        return Ok(());
    };
    let focused = state.windows[focused_index].clone();
    if focused.floating {
        return Ok(());
    }
    let columns = state.columns(visible);
    let Some(active_index) = target_column(&columns, &focused) else {
        return Ok(());
    };
    let active_id = columns[active_index].id;
    if columns[active_index].maximized || focused.maximized_to_edges {
        return Ok(());
    }
    let scroll_x = i64::from(state.scroll_x);
    let viewport_width = i64::from(state.viewport_width);
    let gap = i64::from(state.gap);
    let view_left = scroll_x + gap;
    let view_right = scroll_x + viewport_width - gap;
    let mut width_taken = 0_i64;
    let mut leftmost_x: Option<i32> = None;
    let mut active_width: Option<i32> = None;
    let mut counted_non_active = false;
    for column in &columns {
        let rect = state.windows[column.rows[0]].bounds;
        let left = i64::from(rect.left);
        let right = i64::from(rect.right);
        if left < view_left {
            // Column goes off-screen to the left.
            continue;
        }
        leftmost_x.get_or_insert(rect.left);
        if right > view_right {
            // Column goes off-screen to the right.
            break;
        }
        if column.id == active_id {
            active_width = Some(rect.width());
        } else {
            counted_non_active = true;
        }
        width_taken += right - left + gap;
    }
    let Some(active_width) = active_width else {
        return Ok(());
    };
    let available_width = viewport_width - gap - width_taken;
    if available_width <= 0 {
        return Ok(());
    }
    if counted_non_active {
        let target_width = i64::from(active_width) + available_width;
        let numerator = target_width + gap;
        let denominator = (viewport_width - gap).max(numerator);
        set_column_width_fraction(
            state,
            active_id,
            numerator as i32,
            denominator as i32,
            false,
        );
        if let Some(leftmost_x) = leftmost_x {
            state.scroll_x = leftmost_x.saturating_sub(state.gap);
        }
    } else {
        for window in state
            .windows
            .iter_mut()
            .filter(|window| !window.floating && window.column_id == active_id)
        {
            window.maximized = true;
        }
    }
    state.focused_window_id = focused.id;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
pub fn niri_transition(
    packed: &[i32],
    visible_ids: &[i32],
    action: i32,
    target_id: i32,
    arg0: i32,
    arg1: i32,
    arg2: i32,
    arg3: i32,
    viewport_width: i32,
    viewport_height: i32,
    gap: i32,
) -> Result<Vec<i32>, String> {
    let mut state = NiriState::decode(packed)?;
    state.viewport_width = viewport_width;
    state.viewport_height = viewport_height;
    state.gap = gap.max(0);
    let visible: HashSet<i32> = visible_ids.iter().copied().collect();
    state.resolve_focus(&visible);

    match action {
        NIRI_ACTION_ADD => {
            if target_id <= 0 {
                return Err("niri add requires a positive window id".into());
            }
            if state.windows.iter().any(|window| window.id == target_id) {
                return Err(format!("niri window id already exists: {target_id}"));
            }
            let height_preset = if arg3 > 0 { arg3 } else { NIRI_HEIGHT_HALF };
            let requested_width = if valid_width_fraction(arg1, arg2) {
                (arg1, arg2)
            } else {
                (DEFAULT_WIDTH_NUMERATOR, DEFAULT_WIDTH_DENOMINATOR)
            };
            let mut column_id = arg0;
            let column_sequence;
            let mut row_index = 0;
            let mut width = requested_width;
            let maximized = false;
            let mut appended_to_existing = false;
            if column_id >= 0 && height_preset != NIRI_HEIGHT_FULL {
                let existing = state
                    .columns(&visible)
                    .into_iter()
                    .find(|column| column.id == column_id);
                if let Some(column) = existing {
                    column_sequence = column.sequence;
                    row_index = state
                        .windows
                        .iter()
                        .filter(|window| !window.floating && window.column_id == column_id)
                        .map(|window| window.row_index + 1)
                        .max()
                        .unwrap_or(0);
                    width = (column.width_numerator, column.width_denominator);
                    appended_to_existing = true;
                } else {
                    return Err(format!("niri add column does not exist: {column_id}"));
                }
            } else {
                column_id = state
                    .windows
                    .iter()
                    .map(|window| window.column_id)
                    .max()
                    .unwrap_or(-1)
                    .saturating_add(1);
                let focused_sequence = state
                    .windows
                    .iter()
                    .find(|window| window.id == state.focused_window_id && !window.floating)
                    .map(|window| window.column_sequence);
                column_sequence = focused_sequence
                    .map(|sequence| sequence + 1)
                    .unwrap_or_else(|| {
                        state
                            .windows
                            .iter()
                            .filter(|window| !window.floating)
                            .map(|window| window.column_sequence + 1)
                            .max()
                            .unwrap_or(0)
                    });
                for window in state.windows.iter_mut().filter(|window| !window.floating) {
                    if window.column_sequence >= column_sequence {
                        window.column_sequence += 1;
                    }
                }
            }
            state.windows.push(NiriWindow {
                id: target_id,
                column_id,
                column_sequence,
                row_index,
                width_numerator: width.0,
                width_denominator: width.1,
                height_weight: DEFAULT_HEIGHT_WEIGHT,
                bounds: NiriRect {
                    left: 0,
                    top: 0,
                    right: 0,
                    bottom: 0,
                },
                floating: false,
                full_height: height_preset == NIRI_HEIGHT_FULL,
                maximized,
                maximized_to_edges: false,
            });
            if appended_to_existing {
                for window in state
                    .windows
                    .iter_mut()
                    .filter(|window| !window.floating && window.column_id == column_id)
                {
                    window.maximized = false;
                }
            }
            state.focused_window_id = target_id;
            if matches!(
                height_preset,
                NIRI_HEIGHT_THIRD | NIRI_HEIGHT_HALF | NIRI_HEIGHT_TWO_THIRDS
            ) {
                let index = state.windows.len() - 1;
                set_height_share(&mut state, index, &visible, height_preset);
            }
        }
        NIRI_ACTION_REMOVE => {
            let target = state.window_index(target_id);
            if let Some(index) = target {
                let removed_id = state.windows[index].id;
                state.windows.remove(index);
                if state.focused_window_id == removed_id {
                    state.focused_window_id = -1;
                }
            }
        }
        NIRI_ACTION_UPDATE_BOUNDS => {
            if let Some(index) = state.window_index(target_id) {
                if state.windows[index].floating {
                    state.windows[index].bounds = NiriRect {
                        left: arg0,
                        top: arg1,
                        right: arg2.max(arg0),
                        bottom: arg3.max(arg1),
                    };
                } else if visible.contains(&target_id) {
                    let current = state.windows[index].bounds;
                    let column_id = state.windows[index].column_id;
                    let columns = state.columns(&visible);
                    let column = columns
                        .iter()
                        .find(|column| column.id == column_id)
                        .unwrap();
                    let row = column.rows.iter().position(|&row| row == index).unwrap();
                    let usable_width = (state.viewport_width - state.gap * 2).max(1);
                    let requested_width = (arg2 - arg0).clamp(1, usable_width);
                    if requested_width != current.width() {
                        for window in state
                            .windows
                            .iter_mut()
                            .filter(|window| !window.floating && window.column_id == column_id)
                        {
                            window.width_numerator = requested_width + state.gap;
                            window.width_denominator =
                                (state.viewport_width - state.gap).max(window.width_numerator);
                            window.maximized = false;
                        }
                    }
                    let top_delta = i64::from(arg1) - i64::from(current.top);
                    let bottom_delta = i64::from(arg3) - i64::from(current.bottom);
                    let boundary = if top_delta != 0
                        && row > 0
                        && (bottom_delta == 0 || top_delta.abs() >= bottom_delta.abs())
                    {
                        Some((row - 1, arg1 - state.gap * (row as i32 + 1)))
                    } else if bottom_delta != 0 && row + 1 < column.rows.len() {
                        Some((row, arg3 - state.gap * (row as i32 + 1)))
                    } else {
                        None
                    };
                    if let Some((upper_row, requested_boundary)) = boundary {
                        let upper = column.rows[upper_row];
                        let lower = column.rows[upper_row + 1];
                        let total: i64 = column
                            .rows
                            .iter()
                            .map(|&row| i64::from(state.windows[row].height_weight))
                            .sum();
                        let before: i64 = column.rows[..upper_row]
                            .iter()
                            .map(|&row| i64::from(state.windows[row].height_weight))
                            .sum();
                        let pair = i64::from(state.windows[upper].height_weight)
                            + i64::from(state.windows[lower].height_weight);
                        let usable_height = (state.viewport_height
                            - state.gap * 2
                            - state.gap * (column.rows.len() as i32 - 1))
                            .max(1);
                        let pixels = i64::from(requested_boundary.clamp(0, usable_height));
                        let cumulative = (pixels * total + i64::from(usable_height) - 1)
                            / i64::from(usable_height);
                        let upper_weight = (cumulative - before).clamp(
                            1.max(pair - i64::from(i32::MAX)),
                            (pair - 1).min(i64::from(i32::MAX)),
                        );
                        state.windows[upper].height_weight = upper_weight as i32;
                        state.windows[lower].height_weight = (pair - upper_weight) as i32;
                        state.windows[upper].full_height = false;
                        state.windows[lower].full_height = false;
                    }
                }
                state.focused_window_id = state.windows[index].id;
            }
        }
        NIRI_ACTION_FOCUS_NEXT | NIRI_ACTION_FOCUS_PREVIOUS => {
            let mut ordered: Vec<i32> = state
                .windows
                .iter()
                .filter(|window| !window.floating && visible.contains(&window.id))
                .map(|window| window.id)
                .collect();
            ordered.sort_by_key(|id| {
                let window = state
                    .windows
                    .iter()
                    .find(|window| window.id == *id)
                    .unwrap();
                (window.column_sequence, window.row_index, window.id)
            });
            if let Some(position) = ordered.iter().position(|id| *id == state.focused_window_id) {
                let next = if action == NIRI_ACTION_FOCUS_NEXT {
                    (position + 1).min(ordered.len() - 1)
                } else {
                    position.saturating_sub(1)
                };
                state.focused_window_id = ordered[next];
            }
        }
        NIRI_ACTION_FOCUS_WINDOW => {
            if let Some(index) = state.window_index(target_id) {
                if visible.contains(&state.windows[index].id) {
                    state.focused_window_id = state.windows[index].id;
                }
            }
        }
        NIRI_ACTION_FOCUS_LEFT
        | NIRI_ACTION_FOCUS_RIGHT
        | NIRI_ACTION_FOCUS_UP
        | NIRI_ACTION_FOCUS_DOWN => {
            let Some(focused_index) = state.window_index(0) else {
                return Ok(state.encode());
            };
            let focused = state.windows[focused_index].clone();
            if focused.floating {
                let center = |rect: NiriRect| {
                    (
                        i64::from(rect.left) + i64::from(rect.right),
                        i64::from(rect.top) + i64::from(rect.bottom),
                    )
                };
                let (x, y) = center(focused.bounds);
                let target = state
                    .windows
                    .iter()
                    .filter(|window| {
                        window.floating && window.id != focused.id && visible.contains(&window.id)
                    })
                    .filter_map(|window| {
                        let (cx, cy) = center(window.bounds);
                        let (primary, secondary) = match action {
                            NIRI_ACTION_FOCUS_LEFT => (x - cx, (y - cy).abs()),
                            NIRI_ACTION_FOCUS_RIGHT => (cx - x, (y - cy).abs()),
                            NIRI_ACTION_FOCUS_UP => (y - cy, (x - cx).abs()),
                            _ => (cy - y, (x - cx).abs()),
                        };
                        (primary > 0).then_some((primary, secondary, window.id))
                    })
                    .min();
                if let Some((_, _, id)) = target {
                    state.focused_window_id = id;
                }
                state.layout_visible(visible_ids)?;
                return Ok(state.encode());
            }
            let columns = state.columns(&visible);
            let target = if matches!(action, NIRI_ACTION_FOCUS_LEFT | NIRI_ACTION_FOCUS_RIGHT) {
                let delta = if action == NIRI_ACTION_FOCUS_LEFT {
                    -1
                } else {
                    1
                };
                adjacent_column(&columns, &focused, delta)
                    .map(|index| nearest_row(&columns[index], &state.windows, focused.row_index))
            } else {
                let Some(column_index) = target_column(&columns, &focused) else {
                    return Ok(state.encode());
                };
                let column = &columns[column_index];
                let position = column
                    .rows
                    .iter()
                    .position(|index| state.windows[*index].id == focused.id);
                position.and_then(|position| {
                    let target = if action == NIRI_ACTION_FOCUS_UP {
                        position.checked_sub(1)
                    } else {
                        (position + 1 < column.rows.len()).then_some(position + 1)
                    };
                    target.map(|target| column.rows[target])
                })
            };
            if let Some(index) = target {
                state.focused_window_id = state.windows[index].id;
            }
        }
        NIRI_ACTION_MOVE_UP | NIRI_ACTION_MOVE_DOWN => {
            let Some(focused_index) = state.window_index(0) else {
                return Ok(state.encode());
            };
            let focused = state.windows[focused_index].clone();
            if focused.floating {
                return Ok(state.encode());
            }
            let columns = state.columns(&visible);
            let Some(column) = target_column(&columns, &focused).map(|index| &columns[index])
            else {
                return Ok(state.encode());
            };
            let Some(position) = column
                .rows
                .iter()
                .position(|index| state.windows[*index].id == focused.id)
            else {
                return Ok(state.encode());
            };
            let neighbor = if action == NIRI_ACTION_MOVE_UP {
                position.checked_sub(1).map(|index| column.rows[index])
            } else {
                (position + 1 < column.rows.len()).then(|| column.rows[position + 1])
            };
            if let Some(neighbor) = neighbor {
                let neighbor_row = state.windows[neighbor].row_index;
                state.windows[focused_index].row_index = neighbor_row;
                state.windows[neighbor].row_index = focused.row_index;
                state.focused_window_id = focused.id;
            }
        }
        // Niri keeps directional moves separate from consume/expel and resizing:
        // https://github.com/niri-wm/niri/blob/main/src/layout/scrolling.rs
        // https://github.com/niri-wm/niri/blob/main/src/layout/floating.rs
        NIRI_ACTION_MOVE_LEFT | NIRI_ACTION_MOVE_RIGHT => {
            let Some(focused_index) = state.window_index(0) else {
                return Ok(state.encode());
            };
            let focused = state.windows[focused_index].clone();
            let delta = if action == NIRI_ACTION_MOVE_LEFT {
                -1
            } else {
                1
            };
            if focused.floating {
                let max_left = (state.viewport_width - focused.bounds.width()).max(0);
                let left = (focused.bounds.left + delta * arg0).clamp(0, max_left);
                let offset = left - focused.bounds.left;
                state.windows[focused_index].bounds.left += offset;
                state.windows[focused_index].bounds.right += offset;
            } else {
                let columns = state.columns(&visible);
                if let Some(neighbor) = adjacent_column(&columns, &focused, delta) {
                    let target = &columns[neighbor];
                    for window in state.windows.iter_mut().filter(|window| !window.floating) {
                        if window.column_id == focused.column_id {
                            window.column_sequence = target.sequence;
                        } else if window.column_id == target.id {
                            window.column_sequence = focused.column_sequence;
                        }
                    }
                }
            }
        }
        NIRI_ACTION_CONSUME_LEFT | NIRI_ACTION_CONSUME_RIGHT => {
            let Some(focused_index) = state.window_index(0) else {
                return Ok(state.encode());
            };
            let focused = state.windows[focused_index].clone();
            if focused.floating {
                return Ok(state.encode());
            }
            let columns = state.columns(&visible);
            let delta = if action == NIRI_ACTION_CONSUME_LEFT {
                -1
            } else {
                1
            };
            // niri 87b8944 and 0.1.3 both append a singleton to the nearby
            // column, but expel one focused tile from a multi-row column.
            if let Some(source_index) = target_column(&columns, &focused) {
                let source = &columns[source_index];
                if source.rows.len() == 1 {
                    if let Some(target_index) = adjacent_column(&columns, &focused, delta) {
                        let target = &columns[target_index];
                        append_to_column(
                            &mut state,
                            focused_index,
                            target.id,
                            target.sequence,
                            (target.width_numerator, target.width_denominator),
                        );
                    }
                } else {
                    extract_focused_to_new_column(
                        &mut state,
                        focused_index,
                        source.id,
                        source.sequence,
                        (source.width_numerator, source.width_denominator),
                        source.maximized,
                        delta > 0,
                        &visible,
                    );
                }
            }
        }
        NIRI_ACTION_SET_COLUMN_WIDTH => {
            if !valid_width_fraction(arg0, arg1) || arg0 <= 0 {
                return Err("niri column width fraction is invalid".into());
            }
            if let Some(focused_index) = state.window_index(target_id) {
                let column_id = state.windows[focused_index].column_id;
                for window in state
                    .windows
                    .iter_mut()
                    .filter(|window| !window.floating && window.column_id == column_id)
                {
                    window.width_numerator = arg0;
                    window.width_denominator = arg1;
                    window.maximized = false;
                }
                state.focused_window_id = state.windows[focused_index].id;
            }
        }
        NIRI_ACTION_SET_HEIGHT => {
            if !matches!(
                arg0,
                NIRI_HEIGHT_THIRD | NIRI_HEIGHT_HALF | NIRI_HEIGHT_TWO_THIRDS | NIRI_HEIGHT_FULL
            ) {
                return Err("niri height preset is invalid".into());
            }
            if let Some(focused_index) = state.window_index(target_id) {
                let focused = state.windows[focused_index].clone();
                if focused.floating {
                    return Err("niri height presets apply to tiled windows".into());
                }
                if arg0 == NIRI_HEIGHT_FULL {
                    let siblings = state
                        .windows
                        .iter()
                        .filter(|window| {
                            !window.floating
                                && window.column_id == focused.column_id
                                && window.id != focused.id
                        })
                        .count();
                    state.windows[focused_index].height_weight = DEFAULT_HEIGHT_WEIGHT;
                    state.windows[focused_index].full_height = true;
                    if siblings > 0 {
                        extract_focused_to_new_column(
                            &mut state,
                            focused_index,
                            focused.column_id,
                            focused.column_sequence,
                            (focused.width_numerator, focused.width_denominator),
                            focused.maximized,
                            true,
                            &visible,
                        );
                        state.windows[focused_index].full_height = true;
                    }
                } else {
                    set_height_share(&mut state, focused_index, &visible, arg0);
                    state.focused_window_id = state.windows[focused_index].id;
                }
            }
        }
        NIRI_ACTION_TOGGLE_FLOATING => {
            if let Some(index) = state.window_index(target_id) {
                state.windows[index].maximized_to_edges = false;
                if state.windows[index].floating {
                    let column_id = state
                        .windows
                        .iter()
                        .map(|window| window.column_id)
                        .max()
                        .unwrap_or(-1)
                        .saturating_add(1);
                    let sequenced = state
                        .windows
                        .iter()
                        .filter(|window| !window.floating)
                        .map(|window| window.column_sequence + 1)
                        .max()
                        .unwrap_or(0);
                    let window = &mut state.windows[index];
                    window.floating = false;
                    window.column_id = column_id;
                    window.column_sequence = sequenced;
                    window.row_index = 0;
                    window.width_numerator = DEFAULT_WIDTH_NUMERATOR;
                    window.width_denominator = DEFAULT_WIDTH_DENOMINATOR;
                    window.height_weight = DEFAULT_HEIGHT_WEIGHT;
                    window.full_height = false;
                    window.maximized = false;
                } else {
                    let window = &mut state.windows[index];
                    window.bounds.left -= state.scroll_x;
                    window.bounds.right -= state.scroll_x;
                    window.floating = true;
                    window.full_height = false;
                    window.maximized = false;
                    window.column_id = -1;
                    window.column_sequence = -1;
                    window.row_index = -1;
                }
                state.focused_window_id = state.windows[index].id;
            }
        }
        NIRI_ACTION_SWITCH_LAYOUT_FOCUS => {
            let focused_floating = state
                .windows
                .iter()
                .find(|window| window.id == state.focused_window_id)
                .is_some_and(|window| window.floating);
            if let Some(window) = state
                .windows
                .iter()
                .find(|window| visible.contains(&window.id) && window.floating != focused_floating)
            {
                state.focused_window_id = window.id;
            }
        }
        NIRI_ACTION_SET_ALL_FLOATING => {
            let floating = arg0 != 0;
            for index in 0..state.windows.len() {
                if state.windows[index].floating == floating {
                    continue;
                }
                if floating {
                    state.windows[index].bounds.left -= state.scroll_x;
                    state.windows[index].bounds.right -= state.scroll_x;
                    state.windows[index].floating = true;
                    state.windows[index].full_height = false;
                    state.windows[index].maximized = false;
                    state.windows[index].column_id = -1;
                    state.windows[index].column_sequence = -1;
                    state.windows[index].row_index = -1;
                } else {
                    let column_id = state
                        .windows
                        .iter()
                        .map(|window| window.column_id)
                        .max()
                        .unwrap_or(-1)
                        .saturating_add(1);
                    let sequence = state
                        .windows
                        .iter()
                        .filter(|window| !window.floating)
                        .map(|window| window.column_sequence + 1)
                        .max()
                        .unwrap_or(0);
                    state.windows[index].floating = false;
                    state.windows[index].column_id = column_id;
                    state.windows[index].column_sequence = sequence;
                    state.windows[index].row_index = 0;
                    state.windows[index].width_numerator = DEFAULT_WIDTH_NUMERATOR;
                    state.windows[index].width_denominator = DEFAULT_WIDTH_DENOMINATOR;
                    state.windows[index].height_weight = DEFAULT_HEIGHT_WEIGHT;
                    state.windows[index].full_height = false;
                    state.windows[index].maximized = false;
                }
            }
        }
        NIRI_ACTION_CENTER_COLUMN => {
            if let Some(focused_index) = state.window_index(0) {
                if !state.windows[focused_index].floating {
                    state.layout_visible(visible_ids)?;
                    if let Some(focused_index) = state.window_index(0) {
                        let focused = state.windows[focused_index].clone();
                        if !focused.floating {
                            let columns = state.columns(&visible);
                            if let Some(column) =
                                columns.iter().find(|column| column.id == focused.column_id)
                            {
                                let rect = state.windows[column.rows[0]].bounds;
                                state.scroll_x =
                                    rect.left - (state.viewport_width - rect.width()) / 2;
                                state.focused_window_id = focused.id;
                            }
                        }
                    }
                }
            }
        }
        NIRI_ACTION_CENTER_VISIBLE_COLUMNS => {
            if let Some(focused_index) = state.window_index(0) {
                if !state.windows[focused_index].floating {
                    state.layout_visible(visible_ids)?;
                    if let Some(focused_index) = state.window_index(0) {
                        let focused = state.windows[focused_index].clone();
                        if !focused.floating {
                            let columns = state.columns(&visible);
                            let view_left = state.scroll_x;
                            let view_right = view_left.saturating_add(state.viewport_width);
                            let mut first_left: Option<i32> = None;
                            let mut last_right = 0_i32;
                            let mut focused_visible = false;
                            for column in &columns {
                                let rect = state.windows[column.rows[0]].bounds;
                                if rect.left < view_left {
                                    continue;
                                }
                                if first_left.is_none() {
                                    first_left = Some(rect.left);
                                }
                                if rect.right > view_right {
                                    break;
                                }
                                last_right = rect.right;
                                if column.id == focused.column_id {
                                    focused_visible = true;
                                }
                            }
                            if focused_visible {
                                if let Some(left) = first_left {
                                    state.scroll_x = (left + last_right - state.viewport_width) / 2;
                                }
                            }
                            state.focused_window_id = focused.id;
                        }
                    }
                }
            }
        }
        NIRI_ACTION_FOCUS_EDGE => {
            let last = arg0 != 0;
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    let target = if last {
                        columns.last()
                    } else {
                        columns.first()
                    };
                    if let Some(column) = target {
                        let row = nearest_row(column, &state.windows, focused.row_index);
                        state.focused_window_id = state.windows[row].id;
                    }
                }
            }
        }
        NIRI_ACTION_MOVE_TO_EDGE => {
            let to_last = arg0 != 0;
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(position) = target_column(&columns, &focused) {
                        let destination = if to_last { columns.len() - 1 } else { 0 };
                        if destination != position && !columns.is_empty() {
                            let slots: Vec<i32> =
                                columns.iter().map(|column| column.sequence).collect();
                            let mut column_ids: Vec<i32> =
                                columns.iter().map(|column| column.id).collect();
                            let moved_column = column_ids.remove(position);
                            column_ids.insert(destination, moved_column);
                            for (slot_index, column_id) in column_ids.iter().enumerate() {
                                let sequence = slots[slot_index];
                                for window in state.windows.iter_mut().filter(|window| {
                                    !window.floating && window.column_id == *column_id
                                }) {
                                    window.column_sequence = sequence;
                                }
                            }
                            state.focused_window_id = focused.id;
                        }
                    }
                }
            }
        }
        NIRI_ACTION_CYCLE_WIDTH => {
            let backward = arg0 != 0;
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(column) =
                        columns.iter().find(|column| column.id == focused.column_id)
                    {
                        let (numerator, denominator) = if column.maximized {
                            (1, 1)
                        } else {
                            (column.width_numerator, column.width_denominator)
                        };
                        let current_px = column_width_pixels(
                            state.viewport_width,
                            state.gap,
                            numerator,
                            denominator,
                        );
                        let (next_numerator, next_denominator) = next_width_preset(
                            current_px,
                            backward,
                            state.viewport_width,
                            state.gap,
                        );
                        set_column_width_fraction(
                            &mut state,
                            focused.column_id,
                            next_numerator,
                            next_denominator,
                            false,
                        );
                        state.focused_window_id = focused.id;
                    }
                }
            }
        }
        NIRI_ACTION_CYCLE_HEIGHT => {
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(column) =
                        columns.iter().find(|column| column.id == focused.column_id)
                    {
                        if column.rows.len() > 1 {
                            if let Some(current_px) =
                                focused_height_pixels(&state, column, focused.id)
                            {
                                let usable_height = usable_column_height(
                                    state.viewport_height,
                                    state.gap,
                                    column.rows.len() as i32,
                                );
                                let preset = next_height_preset(current_px, usable_height);
                                set_height_share(&mut state, focused_index, &visible, preset);
                                state.focused_window_id = focused.id;
                            }
                        } else {
                            set_height_share(&mut state, focused_index, &visible, NIRI_HEIGHT_HALF);
                        }
                    }
                }
            }
        }
        NIRI_ACTION_MAXIMIZE_EDGES => {
            if let Some(index) = state.window_index(target_id) {
                let focused = state.windows[index].clone();
                if !focused.floating && visible.contains(&focused.id) {
                    if !focused.maximized_to_edges && arg0 == 0 && state.windows.iter().any(|other| {
                        !other.floating && other.id != focused.id && other.column_id == focused.column_id
                    }) {
                        extract_focused_to_new_column(
                            &mut state, index, focused.column_id, focused.column_sequence,
                            width_fraction(&focused), focused.maximized, true, &visible,
                        );
                    }
                    state.windows[index].maximized_to_edges = !focused.maximized_to_edges;
                }
            }
        }
        NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN => {
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(column) =
                        columns.iter().find(|column| column.id == focused.column_id)
                    {
                        if column.maximized {
                            set_column_width_fraction(
                                &mut state,
                                focused.column_id,
                                column.width_numerator,
                                column.width_denominator,
                                false,
                            );
                        } else {
                            let column_rows = state
                                .windows
                                .iter()
                                .filter(|window| {
                                    !window.floating && window.column_id == focused.column_id
                                })
                                .count();
                            // The legacy action (arg0 = 0) extracted the focused row.
                            // Explicit column maximization keeps the stack intact.
                            if column_rows > 1 && arg0 == 0 {
                                extract_focused_to_new_column(
                                    &mut state,
                                    focused_index,
                                    column.id,
                                    column.sequence,
                                    (column.width_numerator, column.width_denominator),
                                    false,
                                    true,
                                    &visible,
                                );
                                state.windows[focused_index].maximized = true;
                            } else {
                                set_column_width_fraction(
                                    &mut state,
                                    focused.column_id,
                                    column.width_numerator,
                                    column.width_denominator,
                                    true,
                                );
                            }
                        }
                        state.focused_window_id = focused.id;
                    }
                }
            }
        }
        NIRI_ACTION_ADJUST_WIDTH => {
            let percent = arg0;
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(column) =
                        columns.iter().find(|column| column.id == focused.column_id)
                    {
                        let (base_numerator, base_denominator) = if column.maximized {
                            (1, 1)
                        } else {
                            (column.width_numerator, column.width_denominator)
                        };
                        let (numerator, denominator) =
                            adjust_width_fraction(base_numerator, base_denominator, percent);
                        set_column_width_fraction(
                            &mut state,
                            focused.column_id,
                            numerator,
                            denominator,
                            false,
                        );
                        state.focused_window_id = focused.id;
                    }
                }
            }
        }
        NIRI_ACTION_ADJUST_HEIGHT => {
            let percent = arg0;
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(column) =
                        columns.iter().find(|column| column.id == focused.column_id)
                    {
                        if column.rows.len() > 1 {
                            normalize_column_weights(&mut state, focused.column_id);
                            let visible_total: i64 = column
                                .rows
                                .iter()
                                .map(|&index| i64::from(state.windows[index].height_weight))
                                .sum();
                            let usable_height = i64::from(usable_column_height(
                                state.viewport_height,
                                state.gap,
                                column.rows.len() as i32,
                            ));
                            let full_height = i64::from((state.viewport_height - state.gap).max(1));
                            let delta_px = full_height as f64 * f64::from(percent) / 100.0;
                            let delta_weight = (delta_px * visible_total as f64
                                / usable_height as f64)
                                .round() as i64;
                            let sibling_count = column.rows.len() as i64 - 1;
                            let max_focused = (visible_total - sibling_count).max(1);
                            let current_weight =
                                i64::from(state.windows[focused_index].height_weight);
                            let new_focused = (current_weight + delta_weight).clamp(1, max_focused);
                            let siblings: Vec<usize> = column
                                .rows
                                .iter()
                                .copied()
                                .filter(|&index| state.windows[index].id != focused.id)
                                .collect();
                            let sibling_total: i64 = siblings
                                .iter()
                                .map(|&index| i64::from(state.windows[index].height_weight))
                                .sum::<i64>()
                                .max(1);
                            let remaining = visible_total - new_focused;
                            let mut cumulative = 0_i64;
                            let mut allocated = 0_i64;
                            let count = siblings.len();
                            for (position, &index) in siblings.iter().enumerate() {
                                cumulative += i64::from(state.windows[index].height_weight);
                                let end = if position + 1 == count {
                                    remaining
                                } else {
                                    (remaining * cumulative / sibling_total).clamp(
                                        allocated + 1,
                                        remaining - (count - position - 1) as i64,
                                    )
                                };
                                state.windows[index].height_weight = (end - allocated) as i32;
                                state.windows[index].full_height = false;
                                allocated = end;
                            }
                            state.windows[focused_index].height_weight = new_focused as i32;
                            state.windows[focused_index].full_height = false;
                            state.focused_window_id = focused.id;
                        }
                    }
                }
            }
        }
        NIRI_ACTION_RESET_HEIGHT => {
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(column) =
                        columns.iter().find(|column| column.id == focused.column_id)
                    {
                        for &index in &column.rows {
                            state.windows[index].height_weight = DEFAULT_HEIGHT_WEIGHT;
                            state.windows[index].full_height = false;
                        }
                        state.focused_window_id = focused.id;
                    }
                }
            }
        }
        NIRI_ACTION_EXPEL_WINDOW => {
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(position) = target_column(&columns, &focused) {
                        let source = &columns[position];
                        if source.rows.len() > 1 {
                            // 87b8944 expels the bottom row; 0.1.3 expelled the active row.
                            let source_id = source.id;
                            let source_sequence = source.sequence;
                            let bottom_index = *source.rows.last().unwrap();
                            let bottom_id = state.windows[bottom_index].id;
                            let new_column_id = next_column_id(&state);
                            let new_sequence = source_sequence.saturating_add(1);
                            make_room_for_column(&mut state, new_sequence);
                            {
                                let moved = &mut state.windows[bottom_index];
                                moved.column_id = new_column_id;
                                moved.column_sequence = new_sequence;
                                moved.row_index = 0;
                                moved.width_numerator = source.width_numerator;
                                moved.width_denominator = source.width_denominator;
                                moved.maximized = source.maximized;
                                moved.height_weight = DEFAULT_HEIGHT_WEIGHT;
                                moved.full_height = false;
                            }
                            reset_remaining_weight_if_alone(&mut state, source_id, &visible);
                            if focused.id == bottom_id {
                                let remaining_bottom = source.rows[source.rows.len() - 2];
                                state.focused_window_id = state.windows[remaining_bottom].id;
                            } else {
                                state.focused_window_id = focused.id;
                            }
                        }
                    }
                }
            }
        }
        NIRI_ACTION_CONSUME_WINDOW => {
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let columns = state.columns(&visible);
                    if let Some(position) = target_column(&columns, &focused) {
                        if position + 1 < columns.len() {
                            let target = &columns[position];
                            let source = &columns[position + 1];
                            let source_id = source.id;
                            let moved_index = source.rows[0];
                            append_to_column(
                                &mut state,
                                moved_index,
                                target.id,
                                target.sequence,
                                (target.width_numerator, target.width_denominator),
                            );
                            reset_remaining_weight_if_alone(&mut state, source_id, &visible);
                            state.focused_window_id = focused.id;
                        }
                    }
                }
            }
        }
        NIRI_ACTION_PACK_GRID => {
            // Opening several apps on a narrow desktop should keep them on screen.
            // Only the untouched automatic workspace is packed; manual column/row
            // edits never reach this action. Hidden tiled windows keep their state.
            let mut tiled: Vec<usize> = state
                .windows
                .iter()
                .enumerate()
                .filter(|(_, window)| !window.floating)
                .map(|(index, _)| index)
                .collect();
            let all_visible = tiled.iter().all(|&index| visible.contains(&state.windows[index].id));
            if all_visible && (2..=9).contains(&tiled.len()) {
                // Window ids increase in opening order, so adding a fourth tile cannot
                // reorder the three already placed above/left of it.
                tiled.sort_by_key(|&index| state.windows[index].id);
                let columns = if tiled.len() <= 4 { 2 } else { 3 };
                let (width_numerator, width_denominator) = if columns == 2 { (1, 2) } else { (1, 3) };
                for (position, index) in tiled.into_iter().enumerate() {
                    let column = (position % columns) as i32;
                    let window = &mut state.windows[index];
                    window.column_id = column;
                    window.column_sequence = column;
                    window.row_index = (position / columns) as i32;
                    window.width_numerator = width_numerator;
                    window.width_denominator = width_denominator;
                    window.height_weight = DEFAULT_HEIGHT_WEIGHT;
                    window.full_height = false;
                    window.maximized = false;
                }
            }
        }
        NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH => {
            expand_column_to_available_width(&mut state, visible_ids, &visible)?;
        }
        _ => return Err(format!("unknown niri action id: {action}")),
    }

    for window in &mut state.windows {
        if window.floating {
            window.maximized_to_edges = false;
        }
    }
    state.normalize_structure(&visible);
    state.layout_visible(visible_ids)?;
    Ok(state.encode())
}
