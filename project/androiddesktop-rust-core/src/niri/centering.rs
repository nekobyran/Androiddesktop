use std::collections::HashSet;

use super::{NiriColumn, NiriState};

const NEVER: i32 = 0;
const ALWAYS: i32 = 1;
const ON_OVERFLOW: i32 = 2;

pub fn apply(
    previous: &[i32],
    next: Vec<i32>,
    visible_ids: &[i32],
    mode: i32,
    single: bool,
) -> Result<Vec<i32>, String> {
    if !matches!(mode, NEVER | ALWAYS | ON_OVERFLOW) {
        return Err(format!("unsupported niri centering mode: {mode}"));
    }
    if mode == NEVER && !single {
        return Ok(next);
    }

    let state = NiriState::decode(&next)?;
    let visible: HashSet<i32> = visible_ids.iter().copied().collect();
    let columns = state.columns(&visible);
    let Some(target) = active_column(&state, &columns, &visible) else {
        return Ok(next);
    };

    if mode == ALWAYS || (single && columns.len() == 1) {
        return Ok(centered(next, &state, &columns, target));
    }
    if mode == NEVER {
        return Ok(next);
    }

    let previous = NiriState::decode(previous)?;
    let Some(previous_id) = previous_active_id(&previous, &visible) else {
        return Ok(next);
    };
    let Some(origin) = columns.iter().position(|column| {
        column
            .rows
            .iter()
            .any(|&index| state.windows[index].id == previous_id)
    }) else {
        return Ok(next);
    };
    if origin == target {
        return Ok(next);
    }

    let source = if origin > target {
        (target + 1).min(columns.len() - 1)
    } else {
        target - 1
    };
    if exceeds_viewport(&state, &columns, target, source) {
        return Ok(centered(next, &state, &columns, target));
    }
    Ok(next)
}

fn previous_active_id(state: &NiriState, visible: &HashSet<i32>) -> Option<i32> {
    let window = state
        .windows
        .iter()
        .find(|window| window.id == state.focused_window_id)?;
    (!window.floating && visible.contains(&window.id)).then_some(window.id)
}

fn active_column(
    state: &NiriState,
    columns: &[NiriColumn],
    visible: &HashSet<i32>,
) -> Option<usize> {
    let index = state
        .windows
        .iter()
        .position(|window| window.id == state.focused_window_id)?;
    let window = &state.windows[index];
    if window.floating || !visible.contains(&window.id) {
        return None;
    }
    columns
        .iter()
        .position(|column| column.rows.contains(&index))
}

fn exceeds_viewport(
    state: &NiriState,
    columns: &[NiriColumn],
    target: usize,
    source: usize,
) -> bool {
    let target_rect = state.windows[columns[target].rows[0]].bounds;
    let source_rect = state.windows[columns[source].rows[0]].bounds;
    let span = if source_rect.left < target_rect.left {
        i64::from(target_rect.left) - i64::from(source_rect.left)
            + i64::from(target_rect.width())
    } else {
        i64::from(source_rect.left) - i64::from(target_rect.left)
            + i64::from(source_rect.width())
    };
    span + i64::from(state.gap) * 2 > i64::from(state.viewport_width)
}

fn centered(
    mut next: Vec<i32>,
    state: &NiriState,
    columns: &[NiriColumn],
    target: usize,
) -> Vec<i32> {
    let rect = state.windows[columns[target].rows[0]].bounds;
    next[2] = rect.left - (state.viewport_width - rect.width()) / 2;
    next
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::niri::{
        NIRI_SCHEMA_VERSION, NIRI_STATE_HEADER_WIDTH, NIRI_WINDOW_FLAG_FLOATING,
        NIRI_WINDOW_RECORD_WIDTH,
    };

    const WIDTH: i32 = 900;
    const HEIGHT: i32 = 600;
    const GAP: i32 = 12;

    fn window(
        id: i32,
        column: i32,
        sequence: i32,
        row: i32,
        numerator: i32,
        denominator: i32,
        left: i32,
        right: i32,
        flags: i32,
    ) -> Vec<i32> {
        vec![
            id,
            column,
            sequence,
            row,
            numerator,
            denominator,
            1_000_000,
            left,
            GAP,
            right,
            HEIGHT - GAP,
            flags,
        ]
    }

    fn packed(focused: i32, scroll: i32, windows: &[Vec<i32>]) -> Vec<i32> {
        let mut state =
            Vec::with_capacity(NIRI_STATE_HEADER_WIDTH + windows.len() * NIRI_WINDOW_RECORD_WIDTH);
        state.extend_from_slice(&[
            NIRI_SCHEMA_VERSION,
            focused,
            scroll,
            WIDTH,
            HEIGHT,
            GAP,
            windows.len() as i32,
            0,
        ]);
        for window in windows {
            state.extend_from_slice(window);
        }
        state
    }

    #[test]
    fn never_and_no_active_tiled_column_keep_next_unchanged() {
        let single = [window(1, 1, 0, 0, 1, 2, 12, 444, 0)];
        let previous = packed(1, 0, &single);
        let next = packed(1, 17, &single);
        assert_eq!(
            apply(&previous, next.clone(), &[1], NEVER, false).unwrap(),
            next
        );

        let floating = [
            window(1, 1, 0, 0, 1, 2, 12, 444, 0),
            window(2, 2, 1, 0, 1, 2, 456, 888, NIRI_WINDOW_FLAG_FLOATING),
        ];
        let previous = packed(1, 0, &floating);
        let next = packed(2, 23, &floating);
        assert_eq!(
            apply(&previous, next.clone(), &[1, 2], ALWAYS, false).unwrap(),
            next
        );
        assert_eq!(
            apply(&previous, next.clone(), &[1], ALWAYS, false).unwrap(),
            next
        );
    }

    #[test]
    fn always_centers_tiled_column_without_clamping_negative_scroll() {
        let windows = [window(1, 1, 0, 0, 1, 2, 12, 444, 0)];
        let previous = packed(1, 0, &windows);
        let next = packed(1, 0, &windows);
        let mut expected = next.clone();
        expected[2] = -222;
        assert_eq!(
            apply(&previous, next, &[1], ALWAYS, false).unwrap(),
            expected
        );
    }

    #[test]
    fn single_column_preference_overrides_never() {
        let windows = [window(1, 1, 0, 0, 1, 2, 12, 444, 0)];
        let previous = packed(1, 0, &windows);
        let next = packed(1, 0, &windows);
        let mut expected = next.clone();
        expected[2] = -222;
        assert_eq!(
            apply(&previous, next, &[1], NEVER, true).unwrap(),
            expected
        );
    }

    #[test]
    fn on_overflow_centers_only_cross_column_when_neighbor_overflows() {
        let wide = [
            window(1, 1, 0, 0, 2, 3, 12, 592, 0),
            window(2, 2, 1, 0, 2, 3, 604, 1184, 0),
        ];
        let previous = packed(1, 0, &wide);
        let next = packed(2, 284, &wide);
        let mut expected = next.clone();
        expected[2] = 444;
        assert_eq!(
            apply(&previous, next, &[1, 2], ON_OVERFLOW, false).unwrap(),
            expected
        );

        let fit = [
            window(1, 1, 0, 0, 1, 2, 12, 444, 0),
            window(2, 2, 1, 0, 1, 2, 456, 888, 0),
        ];
        let previous = packed(1, 0, &fit);
        let next = packed(2, 0, &fit);
        assert_eq!(
            apply(&previous, next.clone(), &[1, 2], ON_OVERFLOW, false).unwrap(),
            next
        );

        let same_column = [
            window(1, 1, 0, 0, 2, 3, 12, 592, 0),
            window(2, 2, 1, 0, 2, 3, 604, 1184, 0),
            window(3, 2, 1, 1, 2, 3, 604, 1184, 0),
        ];
        let previous = packed(3, 0, &same_column);
        let next = packed(2, 284, &same_column);
        assert_eq!(
            apply(
                &previous,
                next.clone(),
                &[1, 2, 3],
                ON_OVERFLOW,
                false
            )
            .unwrap(),
            next
        );
    }
}
