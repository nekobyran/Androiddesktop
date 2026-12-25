use std::collections::{BTreeMap, BTreeSet, HashSet};

pub mod centering;

pub const NIRI_SCHEMA_VERSION: i32 = 1;
pub const NIRI_STATE_HEADER_WIDTH: usize = 8;
pub const NIRI_WINDOW_RECORD_WIDTH: usize = 12;
pub const NIRI_WINDOW_FLAG_FLOATING: i32 = 1;
pub const NIRI_WINDOW_FLAG_FULL_HEIGHT: i32 = 2;
pub const NIRI_WINDOW_FLAG_MAXIMIZED: i32 = 4;
pub const NIRI_WINDOW_FLAG_EDGES: i32 = 8;

pub const NIRI_ACTION_ADD: i32 = 0;
pub const NIRI_ACTION_REMOVE: i32 = 1;
pub const NIRI_ACTION_UPDATE_BOUNDS: i32 = 2;
pub const NIRI_ACTION_FOCUS_NEXT: i32 = 3;
pub const NIRI_ACTION_FOCUS_PREVIOUS: i32 = 4;
pub const NIRI_ACTION_FOCUS_WINDOW: i32 = 5;
pub const NIRI_ACTION_FOCUS_LEFT: i32 = 6;
pub const NIRI_ACTION_FOCUS_RIGHT: i32 = 7;
pub const NIRI_ACTION_FOCUS_UP: i32 = 8;
pub const NIRI_ACTION_FOCUS_DOWN: i32 = 9;
pub const NIRI_ACTION_MOVE_LEFT: i32 = 10;
pub const NIRI_ACTION_MOVE_RIGHT: i32 = 11;
pub const NIRI_ACTION_MOVE_UP: i32 = 12;
pub const NIRI_ACTION_MOVE_DOWN: i32 = 13;
pub const NIRI_ACTION_CONSUME_LEFT: i32 = 14;
pub const NIRI_ACTION_CONSUME_RIGHT: i32 = 15;
pub const NIRI_ACTION_SET_COLUMN_WIDTH: i32 = 16;
pub const NIRI_ACTION_SET_HEIGHT: i32 = 17;
pub const NIRI_ACTION_TOGGLE_FLOATING: i32 = 18;
pub const NIRI_ACTION_SWITCH_LAYOUT_FOCUS: i32 = 19;
pub const NIRI_ACTION_SET_ALL_FLOATING: i32 = 20;
pub const NIRI_ACTION_CENTER_COLUMN: i32 = 21;
pub const NIRI_ACTION_CENTER_VISIBLE_COLUMNS: i32 = 22;
pub const NIRI_ACTION_FOCUS_EDGE: i32 = 23;
pub const NIRI_ACTION_MOVE_TO_EDGE: i32 = 24;
pub const NIRI_ACTION_CYCLE_WIDTH: i32 = 25;
pub const NIRI_ACTION_CYCLE_HEIGHT: i32 = 26;
pub const NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN: i32 = 27;
pub const NIRI_ACTION_ADJUST_WIDTH: i32 = 28;
pub const NIRI_ACTION_ADJUST_HEIGHT: i32 = 29;
pub const NIRI_ACTION_RESET_HEIGHT: i32 = 30;
pub const NIRI_ACTION_EXPEL_WINDOW: i32 = 31;
pub const NIRI_ACTION_CONSUME_WINDOW: i32 = 32;
pub const NIRI_ACTION_PACK_GRID: i32 = 33;
pub const NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH: i32 = 34;
pub const NIRI_ACTION_MAXIMIZE_EDGES: i32 = 35;
pub const NIRI_ACTION_FOCUS_COLUMN_INDEX: i32 = 36;
pub const NIRI_ACTION_FOCUS_ROW_INDEX: i32 = 37;
pub const NIRI_ACTION_MOVE_COLUMN_INDEX: i32 = 38;
pub const NIRI_ACTION_TRANSFER_WORKSPACE: i32 = 39;
pub const NIRI_ACTION_SWAP_WINDOW_LEFT: i32 = 40;
pub const NIRI_ACTION_SWAP_WINDOW_RIGHT: i32 = 41;
pub const NIRI_ACTION_PLACE_WINDOW: i32 = 42;

pub const NIRI_HEIGHT_THIRD: i32 = 1;
pub const NIRI_HEIGHT_HALF: i32 = 2;
pub const NIRI_HEIGHT_TWO_THIRDS: i32 = 4;
pub const NIRI_HEIGHT_FULL: i32 = 6;

const DEFAULT_WIDTH_NUMERATOR: i32 = 1;
const DEFAULT_WIDTH_DENOMINATOR: i32 = 2;
const DEFAULT_HEIGHT_WEIGHT: i32 = 1_000_000;
const MIN_WIDTH_FRACTION: (i32, i32) = (1, 1_000_000);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NiriRect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

impl NiriRect {
    pub fn width(self) -> i32 {
        self.right - self.left
    }

    pub fn height(self) -> i32 {
        self.bottom - self.top
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NiriWindowSnapshot {
    pub id: i32,
    pub column_id: i32,
    pub column_sequence: i32,
    pub row_index: i32,
    pub width_numerator: i32,
    pub width_denominator: i32,
    pub height_weight: i32,
    pub bounds: NiriRect,
    pub floating: bool,
    pub full_height: bool,
    pub maximized: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NiriSnapshot {
    pub focused_window_id: i32,
    pub scroll_x: i32,
    pub viewport_width: i32,
    pub viewport_height: i32,
    pub gap: i32,
    pub visible_tiled_count: i32,
    pub windows: Vec<NiriWindowSnapshot>,
}

#[derive(Debug, Clone)]
struct NiriWindow {
    id: i32,
    column_id: i32,
    column_sequence: i32,
    row_index: i32,
    width_numerator: i32,
    width_denominator: i32,
    height_weight: i32,
    bounds: NiriRect,
    floating: bool,
    full_height: bool,
    maximized: bool,
    maximized_to_edges: bool,
}

#[derive(Debug, Clone)]
struct NiriState {
    windows: Vec<NiriWindow>,
    focused_window_id: i32,
    scroll_x: i32,
    viewport_width: i32,
    viewport_height: i32,
    gap: i32,
    visible_tiled_count: i32,
}

struct NiriColumn {
    id: i32,
    sequence: i32,
    width_numerator: i32,
    width_denominator: i32,
    maximized: bool,
    rows: Vec<usize>,
}

fn valid_dimension(value: i32) -> bool {
    value > 0
}

fn valid_width_fraction(numerator: i32, denominator: i32) -> bool {
    numerator == 0 && denominator == 0
        || numerator > 0 && denominator > 0 && numerator <= denominator
}

fn width_fraction(window: &NiriWindow) -> (i32, i32) {
    if valid_width_fraction(window.width_numerator, window.width_denominator)
        && window.width_numerator > 0
    {
        (window.width_numerator, window.width_denominator)
    } else {
        (DEFAULT_WIDTH_NUMERATOR, DEFAULT_WIDTH_DENOMINATOR)
    }
}

fn flags(window: &NiriWindow) -> i32 {
    (if window.floating {
        NIRI_WINDOW_FLAG_FLOATING
    } else {
        0
    }) | (if window.full_height {
        NIRI_WINDOW_FLAG_FULL_HEIGHT
    } else {
        0
    }) | (if window.maximized {
        NIRI_WINDOW_FLAG_MAXIMIZED
    } else {
        0
    }) | (if window.maximized_to_edges {
        NIRI_WINDOW_FLAG_EDGES
    } else {
        0
    })
}

impl NiriState {
    fn decode(packed: &[i32]) -> Result<Self, String> {
        if packed.len() < NIRI_STATE_HEADER_WIDTH {
            return Err("niri state header is missing".into());
        }
        if packed[0] != NIRI_SCHEMA_VERSION {
            return Err(format!("unsupported niri schema version: {}", packed[0]));
        }
        let records = &packed[NIRI_STATE_HEADER_WIDTH..];
        if !records.len().is_multiple_of(NIRI_WINDOW_RECORD_WIDTH) {
            return Err("niri state window payload is malformed".into());
        }
        let viewport_width = packed[3];
        let viewport_height = packed[4];
        let gap = packed[5];
        if !valid_dimension(viewport_width) || !valid_dimension(viewport_height) || gap < 0 {
            return Err("niri viewport or gap is invalid".into());
        }
        let mut windows = Vec::with_capacity(records.len() / NIRI_WINDOW_RECORD_WIDTH);
        for record in records.chunks_exact(NIRI_WINDOW_RECORD_WIDTH) {
            let window = NiriWindow {
                id: record[0],
                column_id: record[1],
                column_sequence: record[2],
                row_index: record[3],
                width_numerator: record[4],
                width_denominator: record[5],
                height_weight: record[6],
                bounds: NiriRect {
                    left: record[7],
                    top: record[8],
                    right: record[9],
                    bottom: record[10],
                },
                floating: record[11] & NIRI_WINDOW_FLAG_FLOATING != 0,
                full_height: record[11] & NIRI_WINDOW_FLAG_FULL_HEIGHT != 0,
                maximized: record[11] & NIRI_WINDOW_FLAG_MAXIMIZED != 0,
                maximized_to_edges: record[11] & NIRI_WINDOW_FLAG_EDGES != 0,
            };
            if window.id <= 0 {
                return Err(format!("niri window id must be positive: {}", window.id));
            }
            if windows
                .iter()
                .any(|existing: &NiriWindow| existing.id == window.id)
            {
                return Err(format!("duplicate niri window id: {}", window.id));
            }
            if window.height_weight <= 0 {
                return Err("niri row height weight must be positive".into());
            }
            if !valid_width_fraction(window.width_numerator, window.width_denominator) {
                return Err("niri column width fraction is invalid".into());
            }
            windows.push(window);
        }
        let focused_window_id = packed[1];
        if focused_window_id != -1 && !windows.iter().any(|window| window.id == focused_window_id) {
            return Err(format!(
                "niri focused window is missing: {focused_window_id}"
            ));
        }
        Ok(Self {
            windows,
            focused_window_id,
            scroll_x: packed[2],
            viewport_width,
            viewport_height,
            gap,
            visible_tiled_count: packed[6].max(0),
        })
    }

    fn encode(&self) -> Vec<i32> {
        let mut packed = Vec::with_capacity(
            NIRI_STATE_HEADER_WIDTH + self.windows.len() * NIRI_WINDOW_RECORD_WIDTH,
        );
        packed.extend_from_slice(&[
            NIRI_SCHEMA_VERSION,
            self.focused_window_id,
            self.scroll_x,
            self.viewport_width,
            self.viewport_height,
            self.gap,
            self.visible_tiled_count,
            0,
        ]);
        for window in &self.windows {
            packed.extend_from_slice(&[
                window.id,
                window.column_id,
                window.column_sequence,
                window.row_index,
                window.width_numerator,
                window.width_denominator,
                window.height_weight,
                window.bounds.left,
                window.bounds.top,
                window.bounds.right,
                window.bounds.bottom,
                flags(window),
            ]);
        }
        packed
    }

    fn snapshot(&self) -> NiriSnapshot {
        NiriSnapshot {
            focused_window_id: self.focused_window_id,
            scroll_x: self.scroll_x,
            viewport_width: self.viewport_width,
            viewport_height: self.viewport_height,
            gap: self.gap,
            visible_tiled_count: self.visible_tiled_count,
            windows: self
                .windows
                .iter()
                .map(|window| NiriWindowSnapshot {
                    id: window.id,
                    column_id: window.column_id,
                    column_sequence: window.column_sequence,
                    row_index: window.row_index,
                    width_numerator: window.width_numerator,
                    width_denominator: window.width_denominator,
                    height_weight: window.height_weight,
                    bounds: window.bounds,
                    floating: window.floating,
                    full_height: window.full_height,
                    maximized: window.maximized,
                })
                .collect(),
        }
    }

    fn window_index(&self, id: i32) -> Option<usize> {
        let id = if id == 0 { self.focused_window_id } else { id };
        self.windows.iter().position(|window| window.id == id)
    }

    fn columns(&self, visible: &HashSet<i32>) -> Vec<NiriColumn> {
        let mut groups: BTreeMap<(i32, i32), Vec<usize>> = BTreeMap::new();
        for (index, window) in self.windows.iter().enumerate() {
            if !window.floating && visible.contains(&window.id) {
                groups
                    .entry((window.column_sequence, window.column_id))
                    .or_default()
                    .push(index);
            }
        }
        groups
            .into_iter()
            .map(|((sequence, id), mut rows)| {
                rows.sort_by_key(|index| {
                    let row = &self.windows[*index];
                    (row.row_index, row.id)
                });
                let first = &self.windows[rows[0]];
                let (width_numerator, width_denominator) = width_fraction(first);
                NiriColumn {
                    id,
                    sequence,
                    width_numerator,
                    width_denominator,
                    maximized: first.maximized,
                    rows,
                }
            })
            .collect()
    }

    fn resolve_focus(&mut self, visible: &HashSet<i32>) {
        if self.focused_window_id != -1 && visible.contains(&self.focused_window_id) {
            return;
        }
        let previous = self
            .windows
            .iter()
            .find(|window| window.id == self.focused_window_id)
            .cloned();
        let tiled: Vec<&NiriWindow> = self
            .windows
            .iter()
            .filter(|window| !window.floating && visible.contains(&window.id))
            .collect();
        let selected = previous
            .as_ref()
            .filter(|window| !window.floating)
            .and_then(|previous| {
                tiled
                    .iter()
                    .filter(|window| window.column_id == previous.column_id)
                    .min_by_key(|window| {
                        (
                            window.row_index.abs_diff(previous.row_index),
                            window.row_index,
                            window.id,
                        )
                    })
                    .copied()
                    .or_else(|| {
                        tiled
                            .iter()
                            .min_by_key(|window| {
                                (
                                    window.column_sequence.abs_diff(previous.column_sequence),
                                    window.row_index.abs_diff(previous.row_index),
                                    window.column_sequence,
                                    window.row_index,
                                    window.id,
                                )
                            })
                            .copied()
                    })
            })
            .or_else(|| {
                tiled
                    .iter()
                    .min_by_key(|window| (window.column_sequence, window.row_index, window.id))
                    .copied()
            })
            .or_else(|| {
                self.windows
                    .iter()
                    .find(|window| window.floating && visible.contains(&window.id))
            });
        self.focused_window_id = selected.map_or(-1, |window| window.id);
    }

    fn normalize_structure(&mut self, visible: &HashSet<i32>) {
        // Column sequence numbers and row indexes may stay sparse while tiled windows
        // are hidden. Only fully visible columns can compact their own rows without
        // rewriting a column that still owns hidden rows.
        if self
            .windows
            .iter()
            .any(|window| !window.floating && !visible.contains(&window.id))
        {
            let mut rows: BTreeMap<i32, Vec<(i32, i32)>> = BTreeMap::new();
            for window in self.windows.iter().filter(|window| !window.floating) {
                rows.entry(window.column_id)
                    .or_default()
                    .push((window.row_index, window.id));
            }
            for mut column_rows in rows
                .into_values()
                .filter(|rows| rows.iter().all(|(_, id)| visible.contains(id)))
            {
                column_rows.sort_unstable();
                for (row, (_, id)) in column_rows.into_iter().enumerate() {
                    if let Some(window) = self.windows.iter_mut().find(|window| window.id == id) {
                        window.row_index = row as i32;
                    }
                }
            }
            for window in self.windows.iter_mut().filter(|window| window.floating) {
                window.column_id = -1;
                window.column_sequence = -1;
                window.row_index = -1;
            }
            return;
        }
        let mut column_ids = BTreeSet::new();
        for window in &self.windows {
            if !window.floating {
                column_ids.insert((window.column_sequence, window.column_id));
            }
        }
        let ordered: Vec<i32> = column_ids
            .into_iter()
            .map(|(_, column_id)| column_id)
            .collect();
        let sequences: BTreeMap<i32, i32> = ordered
            .iter()
            .enumerate()
            .map(|(sequence, column_id)| (*column_id, sequence as i32))
            .collect();
        let mut rows: BTreeMap<i32, Vec<(i32, i32)>> = BTreeMap::new();
        for window in self.windows.iter().filter(|window| !window.floating) {
            rows.entry(window.column_id)
                .or_default()
                .push((window.row_index, window.id));
        }
        let mut row_indexes: BTreeMap<i32, i32> = BTreeMap::new();
        for (_, mut windows) in rows {
            windows.sort_unstable();
            for (row, (_, id)) in windows.into_iter().enumerate() {
                row_indexes.insert(id, row as i32);
            }
        }
        for window in &mut self.windows {
            if window.floating {
                window.column_id = -1;
                window.column_sequence = -1;
                window.row_index = -1;
            } else {
                window.column_sequence = sequences[&window.column_id];
                window.row_index = row_indexes[&window.id];
            }
        }
    }

    fn layout_visible(&mut self, visible_ids: &[i32]) -> Result<(), String> {
        if !valid_dimension(self.viewport_width)
            || !valid_dimension(self.viewport_height)
            || self.gap < 0
        {
            return Err("niri viewport or gap is invalid".into());
        }
        let visible: HashSet<i32> = visible_ids.iter().copied().collect();
        self.resolve_focus(&visible);
        let columns = self.columns(&visible);
        let has_columns = !columns.is_empty();
        self.visible_tiled_count = columns.iter().map(|column| column.rows.len() as i32).sum();
        let usable_width = (self.viewport_width - self.gap * 2).max(1);
        let mut world_x = self.gap;
        for column in columns {
            if column.rows.len() == 1 && self.windows[column.rows[0]].maximized_to_edges {
                let left = world_x - self.gap;
                self.windows[column.rows[0]].bounds = NiriRect {
                    left,
                    top: 0,
                    right: left + self.viewport_width,
                    bottom: self.viewport_height,
                };
                world_x = left + self.viewport_width;
                continue;
            }
            // A newly stacked row or leaving tab mode restores ordinary tiling.
            for &row in &column.rows {
                self.windows[row].maximized_to_edges = false;
            }
            let (width_numerator, width_denominator) = if column.maximized {
                (1, 1)
            } else {
                (column.width_numerator, column.width_denominator)
            };
            let width = ((i64::from(self.viewport_width - self.gap) * i64::from(width_numerator))
                / i64::from(width_denominator)
                - i64::from(self.gap))
            .clamp(1, i64::from(usable_width)) as i32;
            let row_count = column.rows.len() as i32;
            let usable_height =
                (self.viewport_height - self.gap * 2 - self.gap * (row_count - 1)).max(1);
            let total_weight: i64 = column
                .rows
                .iter()
                .map(|index| i64::from(self.windows[*index].height_weight))
                .sum();
            let mut cumulative_weight = 0_i64;
            for (row, index) in column.rows.iter().copied().enumerate() {
                let weight = i64::from(self.windows[index].height_weight);
                let top = self.gap
                    + (i64::from(usable_height) * cumulative_weight / total_weight) as i32
                    + self.gap * row as i32;
                cumulative_weight += weight;
                let bottom = self.gap
                    + (i64::from(usable_height) * cumulative_weight / total_weight) as i32
                    + self.gap * row as i32;
                self.windows[index].bounds = NiriRect {
                    left: world_x,
                    top,
                    right: world_x + width,
                    bottom,
                };
            }
            world_x = world_x.saturating_add(width).saturating_add(self.gap);
        }

        let max_scroll = (world_x - self.viewport_width).max(0);
        let focused_tiled = self
            .windows
            .iter()
            .find(|window| window.id == self.focused_window_id && !window.floating)
            .map(|window| window.bounds)
            .filter(|_| has_columns);
        if let Some(rect) = focused_tiled {
            let fully_visible = rect.left >= self.scroll_x
                && rect.right <= self.scroll_x.saturating_add(self.viewport_width);
            if !fully_visible {
                let desired = if rect.left < self.scroll_x {
                    rect.left
                } else {
                    rect.right.saturating_sub(self.viewport_width)
                };
                self.scroll_x = desired.clamp(0, max_scroll);
            }
        } else {
            self.scroll_x = self.scroll_x.clamp(0, max_scroll);
        }
        Ok(())
    }
}

pub fn niri_empty_state(viewport_width: i32, viewport_height: i32, gap: i32) -> Vec<i32> {
    vec![
        NIRI_SCHEMA_VERSION,
        -1,
        0,
        viewport_width.max(1),
        viewport_height.max(1),
        gap.max(0),
        0,
        0,
    ]
}

pub fn niri_snapshot(packed: &[i32]) -> Result<NiriSnapshot, String> {
    Ok(NiriState::decode(packed)?.snapshot())
}

pub fn niri_layout(
    packed: &[i32],
    visible_ids: &[i32],
    viewport_width: i32,
    viewport_height: i32,
    gap: i32,
) -> Result<Vec<i32>, String> {
    let mut state = NiriState::decode(packed)?;
    state.viewport_width = viewport_width;
    state.viewport_height = viewport_height;
    state.gap = gap.max(0);
    let visible: HashSet<i32> = visible_ids.iter().copied().collect();
    state.normalize_structure(&visible);
    state.layout_visible(visible_ids)?;
    Ok(state.encode())
}

mod actions;

pub use actions::niri_transition;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{shortcut_default, shortcut_pack};

    const VIEWPORT_WIDTH: i32 = 900;
    const VIEWPORT_HEIGHT: i32 = 600;
    const GAP: i32 = 12;

    fn empty() -> Vec<i32> {
        niri_empty_state(VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP)
    }

    fn add(
        state: &[i32],
        id: i32,
        column: i32,
        width_num: i32,
        width_den: i32,
        height_weight: i32,
    ) -> Vec<i32> {
        let mut visible: Vec<i32> = niri_snapshot(state)
            .unwrap()
            .windows
            .into_iter()
            .map(|window| window.id)
            .collect();
        if !visible.contains(&id) {
            visible.push(id);
        }
        niri_transition(
            state,
            &visible,
            NIRI_ACTION_ADD,
            id,
            column,
            width_num,
            width_den,
            height_weight,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap()
    }

    fn set_height(state: &[i32], visible: &[i32], preset: i32) -> Vec<i32> {
        niri_transition(
            state,
            visible,
            NIRI_ACTION_SET_HEIGHT,
            0,
            preset,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap()
    }

    fn act(state: &[i32], visible: &[i32], action: i32) -> Vec<i32> {
        niri_transition(
            state,
            visible,
            action,
            0,
            0,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap()
    }

    fn focus_window(state: &[i32], visible: &[i32], id: i32) -> Vec<i32> {
        niri_transition(
            state,
            visible,
            NIRI_ACTION_FOCUS_WINDOW,
            id,
            0,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap()
    }

    fn layout_all(state: &[i32], visible: &[i32]) -> Vec<i32> {
        niri_layout(state, visible, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap()
    }

    fn windows(state: &[i32]) -> Vec<NiriWindowSnapshot> {
        niri_snapshot(state).unwrap().windows
    }

    fn by_id(state: &[i32], id: i32) -> NiriWindowSnapshot {
        windows(state)
            .into_iter()
            .find(|window| window.id == id)
            .unwrap()
    }

    #[test]
    fn niri_resize_updates_column_and_adjacent_row_persistently() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = add(&state, 12, 0, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let visible = [10, 11, 12, 20];
        let middle = by_id(&state, 11).bounds;
        assert_eq!(
            middle,
            NiriRect {
                left: 12,
                top: 162,
                right: 444,
                bottom: 300
            }
        );
        let resized = niri_transition(
            &state,
            &visible,
            NIRI_ACTION_UPDATE_BOUNDS,
            11,
            middle.left,
            middle.top,
            middle.right + 90,
            middle.bottom + 50,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        let relaid = niri_layout(&resized, &visible, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
        assert_eq!(
            by_id(&relaid, 10).bounds,
            NiriRect {
                left: 12,
                top: 12,
                right: 534,
                bottom: 150
            }
        );
        assert_eq!(
            by_id(&relaid, 11).bounds,
            NiriRect {
                left: 12,
                top: 162,
                right: 534,
                bottom: 350
            }
        );
        assert_eq!(
            by_id(&relaid, 12).bounds,
            NiriRect {
                left: 12,
                top: 362,
                right: 534,
                bottom: 588
            }
        );
        assert_eq!(by_id(&relaid, 20).bounds.left, 546);
    }

    #[test]
    fn niri_resize_top_edge_preserves_hidden_row_weight() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = add(&state, 12, 0, 1, 2, 2);
        let visible = [10, 11];
        let state = niri_layout(&state, &visible, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
        let hidden_weight = by_id(&state, 12).height_weight;
        let before = by_id(&state, 11).bounds;
        let resized = niri_transition(
            &state,
            &visible,
            NIRI_ACTION_UPDATE_BOUNDS,
            11,
            before.left,
            before.top + 40,
            before.right,
            before.bottom,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        assert_eq!(by_id(&resized, 11).bounds.top, before.top + 40);
        assert_eq!(by_id(&resized, 11).bounds.bottom, before.bottom);
        assert_eq!(by_id(&resized, 10).bounds.bottom, before.top + 40 - GAP);
        assert_eq!(by_id(&resized, 12).height_weight, hidden_weight);
    }

    #[test]
    fn niri_schema_uses_new_authoritative_header_and_records() {
        let state = add(&empty(), 10, -1, 1, 3, 2);
        assert_eq!(
            state.len(),
            NIRI_STATE_HEADER_WIDTH + NIRI_WINDOW_RECORD_WIDTH
        );
        assert_eq!(state[0], NIRI_SCHEMA_VERSION);
        assert_eq!(state[1], 10);
        assert_eq!(state[6], 1);

        let snapshot = niri_snapshot(&state).unwrap();
        assert_eq!(snapshot.scroll_x, 0);
        assert_eq!(snapshot.windows.len(), 1);
        assert_eq!(snapshot.windows[0].column_id, 0);
        assert_eq!(snapshot.windows[0].column_sequence, 0);
        assert_eq!(snapshot.windows[0].row_index, 0);
        assert_eq!(snapshot.windows[0].width_numerator, 1);
        assert_eq!(snapshot.windows[0].width_denominator, 3);
        assert_eq!(snapshot.windows[0].height_weight, DEFAULT_HEIGHT_WEIGHT);
        assert!(!snapshot.windows[0].floating);
    }

    #[test]
    fn niri_columns_and_rows_use_exact_fractions_without_overlap() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 20, 0, 1, 2, 4);
        let state = add(&state, 30, -1, 2, 3, 2);

        let snapshot = niri_snapshot(&state).unwrap();
        let first = snapshot.windows.iter().find(|w| w.id == 10).unwrap();
        let second = snapshot.windows.iter().find(|w| w.id == 20).unwrap();
        let third = snapshot.windows.iter().find(|w| w.id == 30).unwrap();
        let proportional_width = VIEWPORT_WIDTH - GAP;
        let usable_height = VIEWPORT_HEIGHT - GAP * 2 - GAP;

        assert_eq!(first.bounds.width(), proportional_width / 2 - GAP);
        assert_eq!(first.bounds.left, GAP);
        assert_eq!(first.bounds.top, GAP);
        assert_eq!(first.bounds.bottom + GAP, second.bounds.top);
        assert_eq!(second.bounds.bottom, VIEWPORT_HEIGHT - GAP);
        assert_eq!(
            first.bounds.height() + second.bounds.height(),
            usable_height
        );
        assert_eq!(third.bounds.width(), proportional_width * 2 / 3 - GAP);
        assert_eq!(third.bounds.left, first.bounds.right + GAP);
    }

    #[test]
    fn niri_fractional_columns_fit_gaps_and_restore_without_scroll() {
        let cases: &[&[(i32, i32)]] = &[
            &[(1, 2), (1, 2)],
            &[(1, 3), (1, 3), (1, 3)],
            &[(2, 3), (1, 3)],
            &[(1, 1)],
        ];
        for widths in cases {
            let mut state = empty();
            for (index, &(numerator, denominator)) in widths.iter().enumerate() {
                state = add(&state, 10 + index as i32, -1, numerator, denominator, 2);
            }
            let snapshot = niri_snapshot(&state).unwrap();
            assert_eq!(snapshot.scroll_x, 0, "widths={widths:?}");
            let mut previous_right = 0;
            for (index, &(numerator, denominator)) in widths.iter().enumerate() {
                let bounds = by_id(&state, 10 + index as i32).bounds;
                let expected = (((VIEWPORT_WIDTH - GAP) * numerator / denominator) - GAP)
                    .clamp(1, VIEWPORT_WIDTH - GAP * 2);
                assert_eq!(bounds.width(), expected, "widths={widths:?}");
                assert_eq!(bounds.left, previous_right + GAP, "widths={widths:?}");
                previous_right = bounds.right;
            }
            assert_eq!(previous_right + GAP, VIEWPORT_WIDTH, "widths={widths:?}");
        }

        let first = add(&empty(), 10, -1, 1, 2, 2);
        let mut state = add(&first, 20, -1, 1, 2, 2);
        let left = by_id(&state, 10).bounds;
        let right = by_id(&state, 20).bounds;
        for _ in 0..2 {
            state = niri_layout(&state, &[10], VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
            state = niri_layout(&state, &[10, 20], VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
            state = niri_transition(
                &state,
                &[10, 20],
                NIRI_ACTION_FOCUS_WINDOW,
                20,
                0,
                0,
                0,
                0,
                VIEWPORT_WIDTH,
                VIEWPORT_HEIGHT,
                GAP,
            )
            .unwrap();
            let snapshot = niri_snapshot(&state).unwrap();
            assert_eq!(snapshot.focused_window_id, 20);
            assert_eq!(snapshot.scroll_x, 0);
            assert_eq!(by_id(&state, 10).bounds, left);
            assert_eq!(by_id(&state, 20).bounds, right);
            assert_eq!(left.left, GAP);
            assert_eq!(left.right + GAP, right.left);
            assert_eq!(right.right + GAP, VIEWPORT_WIDTH);
        }
    }

    #[test]
    fn niri_scroll_preserves_fully_visible_focus_and_uses_shortest_delta() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let state = add(&state, 30, -1, 1, 2, 2);
        assert_eq!(niri_snapshot(&state).unwrap().scroll_x, 432);

        let state = act(&state, &[10, 20, 30], NIRI_ACTION_FOCUS_LEFT);
        let snapshot = niri_snapshot(&state).unwrap();
        assert_eq!(snapshot.focused_window_id, 20);
        assert_eq!(snapshot.scroll_x, 432);
        assert!(by_id(&state, 20).bounds.left - snapshot.scroll_x >= 0);
        assert!(by_id(&state, 20).bounds.right - snapshot.scroll_x <= VIEWPORT_WIDTH);

        let state = act(&state, &[10, 20, 30], NIRI_ACTION_FOCUS_LEFT);
        assert_eq!(niri_snapshot(&state).unwrap().scroll_x, GAP);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 10);
    }

    #[test]
    fn niri_directional_focus_matches_rows_and_stays_inside_visible_columns() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let state = add(&state, 21, 1, 1, 2, 2);
        let state = add(&state, 22, 1, 1, 2, 2);
        let state = niri_transition(
            &state,
            &[10, 11, 20, 21, 22],
            NIRI_ACTION_FOCUS_WINDOW,
            21,
            0,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();

        let state = act(&state, &[10, 11, 20, 21, 22], NIRI_ACTION_FOCUS_LEFT);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 11);
        let state = act(&state, &[10, 11, 20, 21, 22], NIRI_ACTION_FOCUS_RIGHT);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 21);
        let state = act(&state, &[11, 20, 21, 22], NIRI_ACTION_FOCUS_LEFT);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 11);
        assert_eq!(
            niri_snapshot(&act(&state, &[10, 11, 20, 21, 22], NIRI_ACTION_FOCUS_UP))
                .unwrap()
                .focused_window_id,
            10
        );
    }

    #[test]
    fn niri_moves_rows_and_columns_preserve_geometry() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let visible = [10, 11, 20];

        let moved = act(&state, &visible, NIRI_ACTION_MOVE_UP);
        assert_eq!(by_id(&moved, 20).row_index, 0);
        let before = moved.clone();
        let moved = act(&moved, &visible, NIRI_ACTION_MOVE_LEFT);
        assert_ne!(by_id(&moved, 20).column_id, by_id(&moved, 10).column_id);
        assert!(by_id(&moved, 20).bounds.left < by_id(&moved, 10).bounds.left);
        assert_eq!(niri_snapshot(&moved).unwrap().focused_window_id, 20);
        assert_eq!(niri_snapshot(&moved).unwrap().windows.len(), 3);
        for id in [10, 11, 20] {
            assert_eq!(
                by_id(&moved, id).bounds.width(),
                by_id(&before, id).bounds.width()
            );
            assert_eq!(
                by_id(&moved, id).bounds.height(),
                by_id(&before, id).bounds.height()
            );
        }
        let restored = act(&moved, &visible, NIRI_ACTION_MOVE_RIGHT);
        for id in [10, 11, 20] {
            assert_eq!(by_id(&restored, id).bounds, by_id(&before, id).bounds);
        }
    }

    #[test]
    fn niri_consume_or_expel_singleton_appends_to_adjacent_target_column() {
        let target_right = add(&empty(), 20, -1, 1, 3, NIRI_HEIGHT_HALF);
        let target_right = add(&target_right, 21, 0, 1, 3, NIRI_HEIGHT_HALF);
        let target_right = add(&target_right, 10, -1, 2, 3, NIRI_HEIGHT_HALF);
        let consumed_left = act(&target_right, &[20, 21, 10], NIRI_ACTION_CONSUME_LEFT);
        let snapshot = niri_snapshot(&consumed_left).unwrap();
        assert_eq!(snapshot.focused_window_id, 10);
        assert_eq!(snapshot.visible_tiled_count, 3);
        assert_eq!(snapshot.scroll_x, 0);
        let w20 = by_id(&consumed_left, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.height_weight,
                w20.floating,
                w20.full_height,
                w20.maximized
            ),
            (0, 0, 0, 1, 3, DEFAULT_HEIGHT_WEIGHT, false, false, false)
        );
        assert_eq!(
            w20.bounds,
            NiriRect {
                left: GAP,
                top: GAP,
                right: 296,
                bottom: 196
            }
        );
        let w21 = by_id(&consumed_left, 21);
        assert_eq!(
            (
                w21.column_id,
                w21.column_sequence,
                w21.row_index,
                w21.height_weight,
                w21.full_height,
                w21.maximized
            ),
            (0, 0, 1, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w21.bounds,
            NiriRect {
                left: GAP,
                top: 208,
                right: 296,
                bottom: 392
            }
        );
        let w10 = by_id(&consumed_left, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.floating,
                w10.full_height,
                w10.maximized
            ),
            (0, 0, 2, 1, 3, DEFAULT_HEIGHT_WEIGHT, false, false, false)
        );
        assert_eq!(
            w10.bounds,
            NiriRect {
                left: GAP,
                top: 404,
                right: 296,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );

        let target_left = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let target_left = add(&target_left, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let target_left = add(&target_left, 21, 1, 2, 3, NIRI_HEIGHT_HALF);
        let target_left = focus_window(&target_left, &[10, 20, 21], 10);
        let consumed_right = act(&target_left, &[10, 20, 21], NIRI_ACTION_CONSUME_RIGHT);
        let snapshot = niri_snapshot(&consumed_right).unwrap();
        assert_eq!(snapshot.focused_window_id, 10);
        assert_eq!(snapshot.visible_tiled_count, 3);
        let w20 = by_id(&consumed_right, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.height_weight,
                w20.full_height,
                w20.maximized
            ),
            (1, 0, 0, 2, 3, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w20.bounds,
            NiriRect {
                left: GAP,
                top: GAP,
                right: 592,
                bottom: 196
            }
        );
        let w21 = by_id(&consumed_right, 21);
        assert_eq!(
            (w21.column_id, w21.column_sequence, w21.row_index),
            (1, 0, 1)
        );
        assert_eq!(
            w21.bounds,
            NiriRect {
                left: GAP,
                top: 208,
                right: 592,
                bottom: 392
            }
        );
        let w10 = by_id(&consumed_right, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.floating,
                w10.full_height,
                w10.maximized
            ),
            (1, 0, 2, 2, 3, DEFAULT_HEIGHT_WEIGHT, false, false, false)
        );
        assert_eq!(
            w10.bounds,
            NiriRect {
                left: GAP,
                top: 404,
                right: 592,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );

        let first = focus_window(&target_left, &[10, 20, 21], 10);
        assert_eq!(act(&first, &[10, 20, 21], NIRI_ACTION_CONSUME_LEFT), first);
        let last = focus_window(&target_left, &[10, 20, 21], 21);
        let expelled_right = act(&last, &[10, 20, 21], NIRI_ACTION_CONSUME_RIGHT);
        let snapshot = niri_snapshot(&expelled_right).unwrap();
        assert_eq!(snapshot.focused_window_id, 21);
        assert_eq!(snapshot.scroll_x, 580);
        assert_eq!(snapshot.visible_tiled_count, 3);
        let w10 = by_id(&expelled_right, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.bounds
            ),
            (
                0,
                0,
                0,
                1,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w20 = by_id(&expelled_right, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.height_weight,
                w20.bounds
            ),
            (
                1,
                1,
                0,
                2,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 888,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w21 = by_id(&expelled_right, 21);
        assert_eq!(
            (
                w21.column_id,
                w21.column_sequence,
                w21.row_index,
                w21.width_numerator,
                w21.width_denominator,
                w21.height_weight,
                w21.bounds
            ),
            (
                2,
                2,
                0,
                2,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: 900,
                    top: GAP,
                    right: 1480,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );

        let edge = add(&empty(), 30, -1, 1, 3, NIRI_HEIGHT_HALF);
        let edge = add(&edge, 31, -1, 1, 3, NIRI_HEIGHT_HALF);
        let rightmost_singleton = focus_window(&edge, &[30, 31], 31);
        assert_eq!(
            act(&rightmost_singleton, &[30, 31], NIRI_ACTION_CONSUME_RIGHT),
            rightmost_singleton
        );
    }

    #[test]
    fn niri_consume_or_expel_multi_row_column_extracts_focused_window_to_side() {
        let state = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 11, 0, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let state = focus_window(&state, &[10, 11, 20], 11);

        let expelled_left = act(&state, &[10, 11, 20], NIRI_ACTION_CONSUME_LEFT);
        let snapshot = niri_snapshot(&expelled_left).unwrap();
        assert_eq!(snapshot.focused_window_id, 11);
        assert_eq!(snapshot.scroll_x, 0);
        let w11 = by_id(&expelled_left, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.width_numerator,
                w11.width_denominator,
                w11.height_weight,
                w11.full_height,
                w11.maximized
            ),
            (2, 0, 0, 1, 3, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w11.bounds,
            NiriRect {
                left: GAP,
                top: GAP,
                right: 296,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
        let w10 = by_id(&expelled_left, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.height_weight,
                w10.bounds
            ),
            (
                0,
                1,
                0,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 592,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w20 = by_id(&expelled_left, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.bounds
            ),
            (
                1,
                2,
                0,
                2,
                3,
                NiriRect {
                    left: 604,
                    top: GAP,
                    right: 1184,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );

        let expelled_right = act(&state, &[10, 11, 20], NIRI_ACTION_CONSUME_RIGHT);
        assert_eq!(
            niri_snapshot(&expelled_right).unwrap().focused_window_id,
            11
        );
        let w11 = by_id(&expelled_right, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.width_numerator,
                w11.width_denominator,
                w11.height_weight,
                w11.full_height,
                w11.maximized
            ),
            (2, 1, 0, 1, 3, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w11.bounds,
            NiriRect {
                left: 308,
                top: GAP,
                right: 592,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
        let w10 = by_id(&expelled_right, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.height_weight,
                w10.bounds
            ),
            (
                0,
                0,
                0,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w20 = by_id(&expelled_right, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.bounds
            ),
            (
                1,
                2,
                0,
                NiriRect {
                    left: 604,
                    top: GAP,
                    right: 1184,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_expel_window_moves_bottom_row_right_and_keeps_other_weights() {
        let state = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 11, 0, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 12, 0, 1, 3, NIRI_HEIGHT_HALF);
        let state = focus_window(&state, &[10, 11, 12], 10);
        let state = set_height(&state, &[10, 11, 12], NIRI_HEIGHT_TWO_THIRDS);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let visible = [10, 11, 12, 20];
        assert_eq!(by_id(&state, 10).height_weight, 2_000_000);
        assert_eq!(by_id(&state, 11).height_weight, 333_333);
        assert_eq!(by_id(&state, 12).height_weight, 666_667);
        let state = focus_window(&state, &visible, 11);
        let expelled = act(&state, &visible, NIRI_ACTION_EXPEL_WINDOW);
        let snapshot = niri_snapshot(&expelled).unwrap();
        assert_eq!(snapshot.focused_window_id, 11);
        assert_eq!(snapshot.scroll_x, 0);
        assert_eq!(snapshot.visible_tiled_count, 4);
        let w10 = by_id(&expelled, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.full_height,
                w10.maximized
            ),
            (0, 0, 0, 1, 3, 2_000_000, false, false)
        );
        assert_eq!(
            w10.bounds,
            NiriRect {
                left: GAP,
                top: GAP,
                right: 296,
                bottom: 495
            }
        );
        let w11 = by_id(&expelled, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.height_weight,
                w11.bounds
            ),
            (
                0,
                0,
                1,
                333_333,
                NiriRect {
                    left: GAP,
                    top: 507,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w12 = by_id(&expelled, 12);
        assert_eq!(
            (
                w12.column_id,
                w12.column_sequence,
                w12.row_index,
                w12.width_numerator,
                w12.width_denominator,
                w12.height_weight,
                w12.full_height,
                w12.maximized
            ),
            (2, 1, 0, 1, 3, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w12.bounds,
            NiriRect {
                left: 308,
                top: GAP,
                right: 592,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
        let w20 = by_id(&expelled, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.bounds
            ),
            (
                1,
                2,
                0,
                NiriRect {
                    left: 604,
                    top: GAP,
                    right: 1184,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );

        let two = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let two = add(&two, 11, 0, 1, 3, NIRI_HEIGHT_HALF);
        let moved_focus = act(&two, &[10, 11], NIRI_ACTION_EXPEL_WINDOW);
        assert_eq!(niri_snapshot(&moved_focus).unwrap().focused_window_id, 10);
        let w10 = by_id(&moved_focus, 10);
        let w11 = by_id(&moved_focus, 11);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.height_weight,
                w10.bounds
            ),
            (
                0,
                0,
                0,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.height_weight,
                w11.bounds
            ),
            (
                1,
                1,
                0,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 592,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_full_height_expels_a_singleton_column_without_zero_rows() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = niri_transition(
            &state,
            &[10, 11],
            NIRI_ACTION_FOCUS_WINDOW,
            10,
            0,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        let state = set_height(&state, &[10, 11], NIRI_HEIGHT_FULL);

        let full = by_id(&state, 10);
        let other = by_id(&state, 11);
        assert!(full.full_height);
        assert_ne!(full.column_id, other.column_id);
        assert!(other.bounds.height() > 0);
        assert_eq!(full.bounds.height(), VIEWPORT_HEIGHT - GAP * 2);
        assert_eq!(full.row_index, 0);
    }

    #[test]
    fn niri_full_height_splits_to_right_with_exact_metadata() {
        let state = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 11, 0, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let state = focus_window(&state, &[10, 11, 20], 11);
        let state = set_height(&state, &[10, 11, 20], NIRI_HEIGHT_FULL);
        let snapshot = niri_snapshot(&state).unwrap();
        assert_eq!(snapshot.focused_window_id, 11);
        assert_eq!(snapshot.scroll_x, 0);
        assert_eq!(snapshot.visible_tiled_count, 3);
        let w10 = by_id(&state, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.full_height,
                w10.maximized
            ),
            (0, 0, 0, 1, 3, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w10.bounds,
            NiriRect {
                left: GAP,
                top: GAP,
                right: 296,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
        let w11 = by_id(&state, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.width_numerator,
                w11.width_denominator,
                w11.height_weight,
                w11.full_height,
                w11.maximized
            ),
            (2, 1, 0, 1, 3, DEFAULT_HEIGHT_WEIGHT, true, false)
        );
        assert_eq!(
            w11.bounds,
            NiriRect {
                left: 308,
                top: GAP,
                right: 592,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
        let w20 = by_id(&state, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.height_weight,
                w20.full_height,
                w20.maximized
            ),
            (1, 2, 0, 2, 3, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w20.bounds,
            NiriRect {
                left: 604,
                top: GAP,
                right: 1184,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
    }

    #[test]
    fn niri_consume_window_pulls_top_right_row_without_renormalizing() {
        let state = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 11, 0, 1, 3, NIRI_HEIGHT_HALF);
        let state = focus_window(&state, &[10, 11], 10);
        let state = set_height(&state, &[10, 11], NIRI_HEIGHT_TWO_THIRDS);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 21, 1, 2, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 22, 1, 2, 3, NIRI_HEIGHT_HALF);
        let visible = [10, 11, 20, 21, 22];
        assert_eq!(by_id(&state, 10).height_weight, 1_333_333);
        assert_eq!(by_id(&state, 11).height_weight, 666_667);
        assert_eq!(by_id(&state, 20).height_weight, 750_000);
        assert_eq!(by_id(&state, 21).height_weight, 750_000);
        assert_eq!(by_id(&state, 22).height_weight, 1_500_000);
        let state = focus_window(&state, &visible, 11);
        let consumed = act(&state, &visible, NIRI_ACTION_CONSUME_WINDOW);
        let snapshot = niri_snapshot(&consumed).unwrap();
        assert_eq!(snapshot.focused_window_id, 11);
        assert_eq!(snapshot.scroll_x, 0);
        assert_eq!(snapshot.visible_tiled_count, 5);
        let w10 = by_id(&consumed, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.full_height,
                w10.maximized
            ),
            (0, 0, 0, 1, 3, 1_333_333, false, false)
        );
        assert_eq!(
            w10.bounds,
            NiriRect {
                left: GAP,
                top: GAP,
                right: 296,
                bottom: 257
            }
        );
        let w11 = by_id(&consumed, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.height_weight,
                w11.bounds
            ),
            (
                0,
                0,
                1,
                666_667,
                NiriRect {
                    left: GAP,
                    top: 269,
                    right: 296,
                    bottom: 392
                }
            )
        );
        let w20 = by_id(&consumed, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.height_weight,
                w20.full_height,
                w20.maximized
            ),
            (0, 0, 2, 1, 3, DEFAULT_HEIGHT_WEIGHT, false, false)
        );
        assert_eq!(
            w20.bounds,
            NiriRect {
                left: GAP,
                top: 404,
                right: 296,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
        let w21 = by_id(&consumed, 21);
        assert_eq!(
            (
                w21.column_id,
                w21.column_sequence,
                w21.row_index,
                w21.width_numerator,
                w21.width_denominator,
                w21.height_weight,
                w21.bounds
            ),
            (
                1,
                1,
                0,
                2,
                3,
                750_000,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 888,
                    bottom: 200
                }
            )
        );
        let w22 = by_id(&consumed, 22);
        assert_eq!(
            (
                w22.column_id,
                w22.column_sequence,
                w22.row_index,
                w22.height_weight,
                w22.bounds
            ),
            (
                1,
                1,
                1,
                1_500_000,
                NiriRect {
                    left: 308,
                    top: 212,
                    right: 888,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_consume_window_clears_target_full_height_and_maximize() {
        let state = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = set_height(&state, &[10], NIRI_HEIGHT_FULL);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let state = focus_window(&state, &[10, 20], 10);
        let state = act(&state, &[10, 20], NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN);
        assert_eq!(
            (
                by_id(&state, 10).bounds.left,
                by_id(&state, 10).bounds.right,
                by_id(&state, 10).full_height,
                by_id(&state, 10).maximized
            ),
            (GAP, VIEWPORT_WIDTH - GAP, true, true)
        );
        let consumed = act(&state, &[10, 20], NIRI_ACTION_CONSUME_WINDOW);
        let snapshot = niri_snapshot(&consumed).unwrap();
        assert_eq!(snapshot.focused_window_id, 10);
        assert_eq!(snapshot.scroll_x, 0);
        let w10 = by_id(&consumed, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.full_height,
                w10.maximized,
                w10.bounds
            ),
            (
                0,
                0,
                0,
                1,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                false,
                false,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: 294
                }
            )
        );
        let w20 = by_id(&consumed, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.height_weight,
                w20.full_height,
                w20.maximized,
                w20.bounds
            ),
            (
                0,
                0,
                1,
                1,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                false,
                false,
                NiriRect {
                    left: GAP,
                    top: 306,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_maximize_column_expels_focused_row_and_restores_width() {
        let state = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 11, 0, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let visible = [10, 11, 20];
        let state = focus_window(&state, &visible, 11);
        let maximized = act(&state, &visible, NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN);
        let maximized_snapshot = niri_snapshot(&maximized).unwrap();
        assert_eq!(maximized_snapshot.focused_window_id, 11);
        assert_eq!(maximized_snapshot.scroll_x, 284);
        let w11 = by_id(&maximized, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.width_numerator,
                w11.width_denominator,
                w11.maximized,
                w11.bounds
            ),
            (
                2,
                1,
                1,
                3,
                true,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 1184,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w10 = by_id(&maximized, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.maximized,
                w10.bounds
            ),
            (
                0,
                0,
                false,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let restored = act(&maximized, &visible, NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN);
        let w11 = by_id(&restored, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.width_numerator,
                w11.width_denominator,
                w11.maximized,
                w11.bounds
            ),
            (
                2,
                1,
                1,
                3,
                false,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 592,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_height_presets_are_exact_column_shares_with_three_rows() {
        for (preset, numerator, denominator) in [
            (NIRI_HEIGHT_THIRD, 1, 3),
            (NIRI_HEIGHT_HALF, 1, 2),
            (NIRI_HEIGHT_TWO_THIRDS, 2, 3),
        ] {
            let state = add(&empty(), 10, -1, 1, 2, 2);
            let state = add(&state, 11, 0, 1, 2, 2);
            let state = add(&state, 12, 0, 1, 2, 2);
            let state = niri_transition(
                &state,
                &[10, 11, 12],
                NIRI_ACTION_FOCUS_WINDOW,
                11,
                0,
                0,
                0,
                0,
                VIEWPORT_WIDTH,
                VIEWPORT_HEIGHT,
                GAP,
            )
            .unwrap();
            let state = set_height(&state, &[10, 11, 12], preset);
            let usable_height = VIEWPORT_HEIGHT - GAP * 2 - GAP * 2;
            let middle = by_id(&state, 11);
            assert_eq!(
                middle.bounds.height(),
                usable_height * numerator / denominator
            );
            assert!(by_id(&state, 10).bounds.height() > 0);
            assert!(by_id(&state, 12).bounds.height() > 0);
            assert_eq!(by_id(&state, 10).bounds.bottom + GAP, middle.bounds.top);
            assert_eq!(middle.bounds.bottom + GAP, by_id(&state, 12).bounds.top);
        }
    }

    #[test]
    fn niri_rejects_zero_height_and_unknown_schema() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        assert!(niri_transition(
            &state,
            &[10],
            NIRI_ACTION_SET_HEIGHT,
            0,
            0,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .is_err());
        let mut old = state;
        old[0] = 0;
        assert!(niri_snapshot(&old).is_err());
    }

    #[test]
    fn niri_layout_reselects_focus_when_current_window_is_not_visible() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = add(&state, 12, 0, 1, 2, 2);
        let state = niri_transition(
            &state,
            &[10, 11, 12],
            NIRI_ACTION_FOCUS_WINDOW,
            11,
            0,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        let state = niri_layout(&state, &[10, 12], VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 10);
    }

    #[test]
    fn niri_initial_header_accepts_real_viewport() {
        let state = [1, -1, 0, 1, 1, GAP, 0, 0];
        let state = niri_layout(&state, &[], VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
        assert_eq!(&state[3..5], &[VIEWPORT_WIDTH, VIEWPORT_HEIGHT]);
        let state = add(&state, 10, -1, 1, 2, 2);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 10);
        let mut invalid = state;
        invalid[3] = 0;
        assert!(niri_snapshot(&invalid).is_err());
    }

    #[test]
    fn niri_focus_and_consume_skip_hidden_columns() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let state = add(&state, 30, -1, 1, 2, 2);
        let right_column = by_id(&state, 30).column_id;
        let right_sequence = by_id(&state, 30).column_sequence;
        let state = act(&state, &[10, 30], NIRI_ACTION_FOCUS_LEFT);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 10);
        let hidden_before = by_id(&state, 20);
        let consumed = act(&state, &[10, 30], NIRI_ACTION_CONSUME_RIGHT);
        assert_eq!(niri_snapshot(&consumed).unwrap().focused_window_id, 10);
        assert_eq!(by_id(&consumed, 20), hidden_before);
        assert_eq!(by_id(&consumed, 10).column_id, right_column);
        assert_eq!(by_id(&consumed, 30).column_id, right_column);
        assert_eq!(by_id(&consumed, 30).column_sequence, right_sequence);
        assert_eq!(by_id(&consumed, 30).row_index, 0);
        assert_eq!(by_id(&consumed, 10).row_index, 1);
        assert_eq!(by_id(&consumed, 10).width_numerator, 1);
        assert_eq!(by_id(&consumed, 10).width_denominator, 2);
        assert_eq!(by_id(&consumed, 10).height_weight, DEFAULT_HEIGHT_WEIGHT);
        assert_eq!(
            by_id(&consumed, 30).bounds,
            NiriRect {
                left: GAP,
                top: GAP,
                right: 444,
                bottom: 294
            }
        );
        assert_eq!(
            by_id(&consumed, 10).bounds,
            NiriRect {
                left: GAP,
                top: 306,
                right: 444,
                bottom: VIEWPORT_HEIGHT - GAP
            }
        );
    }

    #[test]
    fn niri_move_row_retains_focus_on_moved_window() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = act(&state, &[10, 11], NIRI_ACTION_MOVE_UP);
        assert_eq!(by_id(&state, 11).row_index, 0);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 11);
    }

    #[test]
    fn niri_added_half_window_gets_half_available_column_height() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = add(&state, 12, 0, 1, 2, 2);
        assert_eq!(
            by_id(&state, 12).bounds.height(),
            (VIEWPORT_HEIGHT - GAP * 4) / 2
        );
    }

    #[test]
    fn niri_added_full_window_gets_its_own_column() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 11, 0, 1, 2, 2);
        let state = add(&state, 12, 0, 1, 2, NIRI_HEIGHT_FULL);
        let full = by_id(&state, 12);
        assert!(full.full_height);
        assert_ne!(full.column_id, by_id(&state, 10).column_id);
        assert_eq!(full.bounds.height(), VIEWPORT_HEIGHT - GAP * 2);
        assert_eq!(by_id(&state, 10).column_id, by_id(&state, 11).column_id);
    }

    #[test]
    fn niri_pack_grid_wide_desktop_keeps_nine_windows_in_two_rows() {
        let mut state = empty();
        let ids: Vec<i32> = (10..19).collect();
        for &id in &ids {
            state = add(&state, id, -1, 1, 2, 2);
        }
        let packed = niri_transition(&state, &ids, NIRI_ACTION_PACK_GRID, 18, 0, 0, 0, 0,
            2374, 964, 32).unwrap();
        let snapshot = niri_snapshot(&packed).unwrap();
        assert_eq!(snapshot.scroll_x, 0);
        assert_eq!(snapshot.visible_tiled_count, 9);
        for window in snapshot.windows {
            assert!(window.row_index < 2);
            assert_eq!(window.width_denominator, 5);
            assert!(window.bounds.left >= 32 && window.bounds.right <= 2342);
            assert!(window.bounds.height() >= 434);
        }
    }

    #[test]
    fn niri_pack_grid_extreme_counts_stay_on_screen() {
        let cases = [
            (10, 5, 2),
            (12, 6, 2),
            (16, 8, 2),
            (17, 6, 3),
            (24, 8, 3),
            (30, 10, 3),
        ];
        for (count, columns, rows) in cases {
            let mut state = empty();
            let ids: Vec<i32> = (10..10 + count).collect();
            for &id in &ids {
                state = add(&state, id, -1, 1, 2, 2);
            }
            let packed = niri_transition(&state, &ids, NIRI_ACTION_PACK_GRID, 18, 0, 0, 0, 0,
                2374, 964, 32).unwrap();
            let snapshot = niri_snapshot(&packed).unwrap();
            assert_eq!(snapshot.scroll_x, 0, "count={count}");
            assert_eq!(snapshot.visible_tiled_count, count, "count={count}");
            for window in snapshot.windows {
                assert_eq!(window.width_denominator, columns, "count={count}");
                assert!(window.row_index < rows, "count={count} row={}", window.row_index);
                assert!(window.bounds.left >= 32 && window.bounds.right <= 2342, "count={count}");
                assert!(window.bounds.top >= 32 && window.bounds.bottom <= 932, "count={count}");
                assert!(window.bounds.width() > 100 && window.bounds.height() > 100, "count={count}");
            }
        }
    }

    #[test]
    fn niri_pack_grid_fits_four_half_windows_into_two_columns() {
        let mut state = empty();
        for id in 10..14 {
            state = add(&state, id, -1, 1, 2, 2);
        }
        let state = act(&state, &[10, 11, 12, 13], NIRI_ACTION_PACK_GRID);
        let snapshot = niri_snapshot(&state).unwrap();
        assert_eq!(snapshot.visible_tiled_count, 4);
        let windows = snapshot.windows;
        let expected_column = [0, 1, 0, 1];
        let expected_row = [0, 0, 1, 1];
        for (index, window) in windows.iter().enumerate() {
            assert_eq!(window.column_id, expected_column[index]);
            assert_eq!(window.row_index, expected_row[index]);
            assert_eq!(window.width_numerator, 1);
            assert_eq!(window.width_denominator, 2);
            assert_eq!(window.bounds.width(), 432);
            assert_eq!(window.bounds.height(), 282);
            assert!(window.bounds.left >= 0 && window.bounds.right <= VIEWPORT_WIDTH);
            assert!(window.bounds.top >= 0 && window.bounds.bottom <= VIEWPORT_HEIGHT);
        }
        assert_eq!(windows[0].bounds.left, windows[2].bounds.left);
        assert_eq!(windows[1].bounds.left, windows[3].bounds.left);
        assert_eq!(windows[0].bounds.top, windows[1].bounds.top);
        assert_eq!(windows[2].bounds.top, windows[3].bounds.top);
    }

    #[test]
    fn niri_pack_grid_keeps_floating_windows_separate_and_uses_three_columns_for_five() {
        let mut state = add(&empty(), 10, -1, 1, 2, 2);
        state = add(&state, 11, -1, 1, 2, 2);
        state = add(&state, 12, -1, 1, 2, 2);
        state = add(&state, 13, -1, 1, 2, 2);
        state = add(&state, 14, -1, 1, 2, 2);
        state = niri_transition(
            &state,
            &[10, 11, 12, 13, 14, 15],
            NIRI_ACTION_ADD,
            15,
            0,
            0,
            0,
            NIRI_HEIGHT_HALF,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        state = act(&state, &[10, 11, 12, 13, 14, 15], NIRI_ACTION_TOGGLE_FLOATING);
        state = act(&state, &[10, 11, 12, 13, 14, 15], NIRI_ACTION_PACK_GRID);
        let snapshot = niri_snapshot(&state).unwrap();
        assert_eq!(snapshot.visible_tiled_count, 5);
        assert_eq!(snapshot.scroll_x, 0);
        for window in &snapshot.windows {
            if window.id == 15 {
                assert!(window.floating);
                continue;
            }
            assert_eq!(window.width_numerator, 1);
            assert_eq!(window.width_denominator, 3);
            assert!(window.bounds.left >= 0 && window.bounds.right <= VIEWPORT_WIDTH);
            assert!(window.bounds.top >= 0 && window.bounds.bottom <= VIEWPORT_HEIGHT);
        }
    }

    #[test]
    fn niri_expand_column_to_available_width_keeps_visible_neighbor_and_hidden_window() {
        let state = add(&empty(), 5, -1, 1, 2, NIRI_HEIGHT_HALF);
        let state = add(&state, 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let mut state = add(&state, 11, -1, 1, 3, NIRI_HEIGHT_HALF);
        let visible = [10, 11];
        state[2] = 0;
        let state = niri_layout(&state, &visible, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
        let hidden_before = by_id(&state, 5);
        let neighbor_before = by_id(&state, 10);
        let expanded = act(
            &state,
            &visible,
            NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH,
        );
        let snapshot = niri_snapshot(&expanded).unwrap();
        assert_eq!(snapshot.focused_window_id, 11);
        assert_eq!(snapshot.scroll_x, 0);
        assert_eq!(by_id(&expanded, 5), hidden_before);
        assert_eq!(by_id(&expanded, 10), neighbor_before);
        let active = by_id(&expanded, 11);
        assert_eq!(
            (
                active.column_id,
                active.column_sequence,
                active.width_numerator,
                active.width_denominator,
                active.maximized,
                active.bounds
            ),
            (
                2,
                2,
                592,
                888,
                false,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 888,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_expand_column_to_available_width_aligns_leftmost_visible_column() {
        let mut state = empty();
        for id in [10, 20, 30, 40] {
            state = add(&state, id, -1, 1, 3, NIRI_HEIGHT_HALF);
        }
        let visible = [10, 20, 30, 40];
        state = focus_window(&state, &visible, 30);
        state[2] = 200;
        state = niri_layout(&state, &visible, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
        let before_10 = by_id(&state, 10);
        let before_20 = by_id(&state, 20);
        let before_40 = by_id(&state, 40);
        let expanded = act(
            &state,
            &visible,
            NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH,
        );
        let snapshot = niri_snapshot(&expanded).unwrap();
        assert_eq!(snapshot.focused_window_id, 30);
        assert_eq!(snapshot.scroll_x, 296);
        assert_eq!(by_id(&expanded, 10), before_10);
        assert_eq!(by_id(&expanded, 20), before_20);
        let after_40 = by_id(&expanded, 40);
        assert_eq!(
            (
                after_40.column_id,
                after_40.column_sequence,
                after_40.width_numerator,
                after_40.width_denominator,
                after_40.maximized,
                after_40.bounds
            ),
            (
                before_40.column_id,
                before_40.column_sequence,
                before_40.width_numerator,
                before_40.width_denominator,
                before_40.maximized,
                NiriRect {
                    left: 1196,
                    top: GAP,
                    right: 1480,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let active = by_id(&expanded, 30);
        assert_eq!(
            (
                active.width_numerator,
                active.width_denominator,
                active.maximized,
                active.bounds
            ),
            (
                592,
                888,
                false,
                NiriRect {
                    left: 604,
                    top: GAP,
                    right: 1184,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_expand_column_toggles_full_width_when_only_active_column_is_visible() {
        let state = add(&empty(), 10, -1, 1, 2, NIRI_HEIGHT_HALF);
        let visible = [10];
        let expanded = act(
            &state,
            &visible,
            NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH,
        );
        let active = by_id(&expanded, 10);
        assert_eq!(
            (
                active.width_numerator,
                active.width_denominator,
                active.maximized,
                active.bounds
            ),
            (
                1,
                2,
                true,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: VIEWPORT_WIDTH - GAP,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        assert_eq!(niri_snapshot(&expanded).unwrap().scroll_x, 0);
        let repeated = act(
            &expanded,
            &visible,
            NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH,
        );
        assert_eq!(
            niri_snapshot(&repeated).unwrap(),
            niri_snapshot(&expanded).unwrap()
        );
        let restored = act(&expanded, &visible, NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN);
        let restored_active = by_id(&restored, 10);
        assert_eq!(
            (
                restored_active.width_numerator,
                restored_active.width_denominator,
                restored_active.maximized,
                restored_active.bounds
            ),
            (
                1,
                2,
                false,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 444,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_expand_column_leaves_layout_when_no_space_or_active_not_fully_visible() {
        let state = add(&empty(), 10, -1, 1, 2, NIRI_HEIGHT_HALF);
        let state = add(&state, 20, -1, 1, 2, NIRI_HEIGHT_HALF);
        let visible = [10, 20];
        let unchanged = act(
            &state,
            &visible,
            NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH,
        );
        assert_eq!(
            niri_snapshot(&unchanged).unwrap(),
            niri_snapshot(&state).unwrap()
        );

        let mut partial = empty();
        for id in [10, 20, 30, 40] {
            partial = add(&partial, id, -1, 1, 3, NIRI_HEIGHT_HALF);
        }
        let visible = [10, 20, 30, 40];
        partial = focus_window(&partial, &visible, 10);
        partial[2] = GAP;
        partial = niri_layout(&partial, &visible, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
        let partial_unchanged = act(
            &partial,
            &visible,
            NIRI_ACTION_EXPAND_COLUMN_TO_AVAILABLE_WIDTH,
        );
        assert_eq!(
            niri_snapshot(&partial_unchanged).unwrap(),
            niri_snapshot(&partial).unwrap()
        );
    }

    #[test]
    fn niri_added_row_follows_hidden_rows_when_they_return() {
        let mut state = add(&empty(), 10, -1, 1, 2, 2);
        for id in 11..=14 {
            state = add(&state, id, 0, 1, 2, 2);
        }
        state = niri_transition(
            &state,
            &[10, 14, 15],
            NIRI_ACTION_ADD,
            15,
            0,
            1,
            2,
            NIRI_HEIGHT_HALF,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        assert_eq!(by_id(&state, 15).row_index, 5);
        state = niri_layout(
            &state,
            &[10, 11, 12, 13, 14, 15],
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        for (row, id) in (10..=15).enumerate() {
            assert_eq!(by_id(&state, id).row_index, row as i32);
        }
    }

    #[test]
    fn niri_repeated_height_presets_do_not_overflow() {
        let mut state = add(&empty(), 10, -1, 1, 2, 2);
        state = add(&state, 11, 0, 1, 2, 2);
        state = add(&state, 12, 0, 1, 2, 2);
        let visible = [10, 11, 12];
        let half = (VIEWPORT_HEIGHT - GAP * 4) / 2;
        for id in visible.into_iter().cycle().take(100) {
            state = niri_transition(
                &state,
                &visible,
                NIRI_ACTION_FOCUS_WINDOW,
                id,
                0,
                0,
                0,
                0,
                VIEWPORT_WIDTH,
                VIEWPORT_HEIGHT,
                GAP,
            )
            .unwrap();
            state = set_height(&state, &visible, NIRI_HEIGHT_HALF);
            assert!((by_id(&state, id).bounds.height() - half).abs() <= 1);
        }
    }

    #[test]
    fn niri_hidden_row_keeps_its_share_after_visible_rows_resize() {
        let mut state = add(&empty(), 10, -1, 1, 2, 2);
        state = add(&state, 20, 0, 1, 2, 2);
        state = add(&state, 21, 0, 1, 2, 2);
        state = act(&state, &[10, 20, 21], NIRI_ACTION_RESET_HEIGHT);
        for _ in 0..100 {
            state = niri_layout(&state, &[10, 21], VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
            state = set_height(&state, &[10, 21], NIRI_HEIGHT_HALF);
            state =
                niri_layout(&state, &[10, 20, 21], VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP).unwrap();
            let share = (VIEWPORT_HEIGHT - GAP * 4) / 3;
            for window in windows(&state) {
                assert!((window.bounds.height() - share).abs() <= 1);
                assert!(window.height_weight <= DEFAULT_HEIGHT_WEIGHT * 3);
            }
        }
    }

    #[test]
    fn niri_consume_window_preserves_hidden_rows_and_their_weights() {
        let state = add(&empty(), 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 11, 0, 1, 3, NIRI_HEIGHT_HALF);
        let state = focus_window(&state, &[10, 11], 10);
        let state = set_height(&state, &[10, 11], NIRI_HEIGHT_TWO_THIRDS);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 21, 1, 2, 3, NIRI_HEIGHT_HALF);
        let visible = [10, 20, 21];
        let state = focus_window(&state, &visible, 10);
        let hidden_before = by_id(&state, 11);
        assert_eq!(hidden_before.height_weight, 666_667);
        let consumed = act(&state, &visible, NIRI_ACTION_CONSUME_WINDOW);
        let snapshot = niri_snapshot(&consumed).unwrap();
        assert_eq!(snapshot.focused_window_id, 10);
        assert_eq!(snapshot.scroll_x, 0);
        assert_eq!(snapshot.visible_tiled_count, 3);
        assert_eq!(by_id(&consumed, 11), hidden_before);
        let w10 = by_id(&consumed, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.bounds
            ),
            (
                0,
                0,
                0,
                1,
                3,
                1_333_333,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: 334
                }
            )
        );
        let w20 = by_id(&consumed, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.width_numerator,
                w20.width_denominator,
                w20.height_weight,
                w20.bounds
            ),
            (
                0,
                0,
                2,
                1,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: GAP,
                    top: 346,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w21 = by_id(&consumed, 21);
        assert_eq!(
            (
                w21.column_id,
                w21.column_sequence,
                w21.row_index,
                w21.height_weight,
                w21.bounds
            ),
            (
                1,
                1,
                0,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 888,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );

        let returned = layout_all(&consumed, &[10, 11, 20, 21]);
        let hidden = by_id(&returned, 11);
        assert_eq!(
            (
                hidden.column_id,
                hidden.column_sequence,
                hidden.row_index,
                hidden.height_weight,
                hidden.bounds
            ),
            (
                0,
                0,
                1,
                666_667,
                NiriRect {
                    left: GAP,
                    top: 269,
                    right: 296,
                    bottom: 392
                }
            )
        );
    }

    #[test]
    fn niri_expel_and_full_height_leave_preceding_hidden_column_untouched() {
        let state = add(&empty(), 5, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 10, -1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 11, 1, 1, 3, NIRI_HEIGHT_HALF);
        let state = add(&state, 20, -1, 2, 3, NIRI_HEIGHT_HALF);
        let visible = [10, 11, 20];
        let state = focus_window(&state, &visible, 11);
        let hidden_before_expel = by_id(&state, 5);
        let expelled = act(&state, &visible, NIRI_ACTION_EXPEL_WINDOW);
        assert_eq!(by_id(&expelled, 5), hidden_before_expel);
        assert_eq!(niri_snapshot(&expelled).unwrap().focused_window_id, 10);
        let w10 = by_id(&expelled, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.height_weight,
                w10.bounds
            ),
            (
                1,
                1,
                0,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w11 = by_id(&expelled, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.width_numerator,
                w11.width_denominator,
                w11.height_weight,
                w11.bounds
            ),
            (
                3,
                2,
                0,
                1,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 592,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w20 = by_id(&expelled, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.bounds
            ),
            (
                2,
                3,
                0,
                NiriRect {
                    left: 604,
                    top: GAP,
                    right: 1184,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );

        let full_base = focus_window(&state, &visible, 10);
        let hidden_before_full = by_id(&full_base, 5);
        let full = set_height(&full_base, &visible, NIRI_HEIGHT_FULL);
        assert_eq!(by_id(&full, 5), hidden_before_full);
        assert_eq!(niri_snapshot(&full).unwrap().focused_window_id, 10);
        let w10 = by_id(&full, 10);
        assert_eq!(
            (
                w10.column_id,
                w10.column_sequence,
                w10.row_index,
                w10.width_numerator,
                w10.width_denominator,
                w10.height_weight,
                w10.full_height,
                w10.maximized,
                w10.bounds
            ),
            (
                3,
                2,
                0,
                1,
                3,
                DEFAULT_HEIGHT_WEIGHT,
                true,
                false,
                NiriRect {
                    left: 308,
                    top: GAP,
                    right: 592,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w11 = by_id(&full, 11);
        assert_eq!(
            (
                w11.column_id,
                w11.column_sequence,
                w11.row_index,
                w11.height_weight,
                w11.full_height,
                w11.bounds
            ),
            (
                1,
                1,
                0,
                DEFAULT_HEIGHT_WEIGHT,
                false,
                NiriRect {
                    left: GAP,
                    top: GAP,
                    right: 296,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
        let w20 = by_id(&full, 20);
        assert_eq!(
            (
                w20.column_id,
                w20.column_sequence,
                w20.row_index,
                w20.bounds
            ),
            (
                2,
                3,
                0,
                NiriRect {
                    left: 604,
                    top: GAP,
                    right: 1184,
                    bottom: VIEWPORT_HEIGHT - GAP
                }
            )
        );
    }

    #[test]
    fn niri_floating_direction_focuses_visible_neighbor() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let state = niri_transition(
            &state,
            &[10, 20],
            NIRI_ACTION_SET_ALL_FLOATING,
            0,
            1,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        let state = niri_transition(
            &state,
            &[10, 20],
            NIRI_ACTION_UPDATE_BOUNDS,
            10,
            10,
            10,
            110,
            110,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        let state = niri_transition(
            &state,
            &[10, 20],
            NIRI_ACTION_UPDATE_BOUNDS,
            20,
            210,
            10,
            310,
            110,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        let state = act(&state, &[10, 20], NIRI_ACTION_FOCUS_LEFT);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 10);
    }

    #[test]
    fn niri_floating_bounds_all_floating_and_removal_use_schema_one() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let state = act(&state, &[10, 20], NIRI_ACTION_TOGGLE_FLOATING);
        let state = niri_transition(
            &state,
            &[10, 20],
            NIRI_ACTION_UPDATE_BOUNDS,
            20,
            5,
            6,
            705,
            506,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        assert_eq!(
            by_id(&state, 20).bounds,
            NiriRect {
                left: 5,
                top: 6,
                right: 705,
                bottom: 506
            }
        );
        let state = niri_transition(
            &state,
            &[10, 20],
            NIRI_ACTION_SET_ALL_FLOATING,
            0,
            1,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        assert!(windows(&state).iter().all(|window| window.floating));
        let state = niri_transition(
            &state,
            &[10],
            NIRI_ACTION_REMOVE,
            20,
            0,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        assert_eq!(windows(&state).len(), 1);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 10);
    }

    #[test]
    fn niri_floating_horizontal_move_preserves_size_and_focus() {
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let visible = [10];
        let state = act(&state, &visible, NIRI_ACTION_TOGGLE_FLOATING);
        let before = by_id(&state, 10).bounds;
        let moved = niri_transition(
            &state,
            &visible,
            NIRI_ACTION_MOVE_RIGHT,
            0,
            50,
            0,
            0,
            0,
            VIEWPORT_WIDTH,
            VIEWPORT_HEIGHT,
            GAP,
        )
        .unwrap();
        let after = by_id(&moved, 10).bounds;
        assert_eq!(after.left, before.left + 50);
        assert_eq!(after.width(), before.width());
        assert_eq!(after.height(), before.height());
        assert_eq!(niri_snapshot(&moved).unwrap().focused_window_id, 10);
        assert_eq!(niri_snapshot(&moved).unwrap().windows.len(), 1);
    }

    #[test]
    fn shortcut_defaults_keep_existing_values_and_add_niri_directions_and_sizes() {
        assert_eq!(
            shortcut_default(4).unwrap(),
            shortcut_pack(21, true, false, false, false)
        );
        assert_eq!(
            shortcut_default(5).unwrap(),
            shortcut_pack(22, true, false, false, false)
        );
        assert_eq!(
            shortcut_default(0).unwrap(),
            shortcut_pack(32, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(10).unwrap(),
            shortcut_pack(50, false, false, true, true)
        );
        assert_eq!(
            shortcut_default(11).unwrap(),
            shortcut_pack(19, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(12).unwrap(),
            shortcut_pack(20, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(13).unwrap(),
            shortcut_pack(19, true, false, false, true)
        );
        assert_eq!(
            shortcut_default(14).unwrap(),
            shortcut_pack(20, true, false, false, true)
        );
        assert_eq!(
            shortcut_default(15).unwrap(),
            shortcut_pack(8, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(16).unwrap(),
            shortcut_pack(9, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(17).unwrap(),
            shortcut_pack(10, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(18).unwrap(),
            shortcut_pack(11, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(19).unwrap(),
            shortcut_pack(8, false, false, true, true)
        );
        assert_eq!(
            shortcut_default(20).unwrap(),
            shortcut_pack(9, false, false, true, true)
        );
        assert_eq!(
            shortcut_default(21).unwrap(),
            shortcut_pack(10, false, false, true, true)
        );
        assert_eq!(
            shortcut_default(22).unwrap(),
            shortcut_pack(11, false, false, true, true)
        );
        assert!(shortcut_default(i32::MAX).is_err());
    }
}
