use std::collections::{BTreeMap, BTreeSet, HashSet};

pub const NIRI_SCHEMA_VERSION: i32 = 1;
pub const NIRI_STATE_HEADER_WIDTH: usize = 8;
pub const NIRI_WINDOW_RECORD_WIDTH: usize = 12;
pub const NIRI_WINDOW_FLAG_FLOATING: i32 = 1;
pub const NIRI_WINDOW_FLAG_FULL_HEIGHT: i32 = 2;
pub const NIRI_WINDOW_FLAG_MAXIMIZED: i32 = 4;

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

    fn normalize_structure(&mut self) {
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
            let (width_numerator, width_denominator) = if column.maximized {
                (1, 1)
            } else {
                (column.width_numerator, column.width_denominator)
            };
            let width = ((i64::from(self.viewport_width - self.gap)
                * i64::from(width_numerator))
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
    state.normalize_structure();
    state.layout_visible(visible_ids)?;
    Ok(state.encode())
}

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
    let adjusted_numerator =
        100_i64 * base_numerator + i64::from(percent) * base_denominator;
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

fn focused_height_pixels(
    state: &NiriState,
    column: &NiriColumn,
    focused_id: i32,
) -> Option<i32> {
    let usable_height = usable_column_height(
        state.viewport_height,
        state.gap,
        column.rows.len() as i32,
    );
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
    }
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
            let mut maximized = false;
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
                    maximized = column.maximized;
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
            });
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
            let delta = if action == NIRI_ACTION_MOVE_LEFT { -1 } else { 1 };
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
            let delta = if action == NIRI_ACTION_CONSUME_LEFT { -1 } else { 1 };
            if let Some(neighbor) = adjacent_column(&columns, &focused, delta) {
                let source = &columns[neighbor];
                let target = &columns[target_column(&columns, &focused).unwrap()];
                let (target_width_numerator, target_width_denominator, target_maximized) = (
                    target.width_numerator,
                    target.width_denominator,
                    target.maximized,
                );
                normalize_column_weights(&mut state, focused.column_id);
                normalize_column_weights(&mut state, source.id);
                let next_row = state
                    .windows
                    .iter()
                    .filter(|window| !window.floating && window.column_id == focused.column_id)
                    .map(|window| window.row_index + 1)
                    .max()
                    .unwrap_or(0);
                for (offset, index) in source.rows.iter().copied().enumerate() {
                    state.windows[index].column_id = focused.column_id;
                    state.windows[index].column_sequence = focused.column_sequence;
                    state.windows[index].row_index = next_row + offset as i32;
                    state.windows[index].width_numerator = target_width_numerator;
                    state.windows[index].width_denominator = target_width_denominator;
                    state.windows[index].full_height = false;
                    state.windows[index].maximized = target_maximized;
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
                        let column_id = state
                            .windows
                            .iter()
                            .map(|window| window.column_id)
                            .max()
                            .unwrap_or(-1)
                            .saturating_add(1);
                        let sequence = focused.column_sequence + 1;
                        for window in state.windows.iter_mut().filter(|window| !window.floating) {
                            if window.id != focused.id && window.column_sequence >= sequence {
                                window.column_sequence += 1;
                            }
                        }
                        state.windows[focused_index].column_id = column_id;
                        state.windows[focused_index].column_sequence = sequence;
                        state.windows[focused_index].row_index = 0;
                    }
                } else {
                    set_height_share(&mut state, focused_index, &visible, arg0);
                    state.focused_window_id = state.windows[focused_index].id;
                }
            }
        }
        NIRI_ACTION_TOGGLE_FLOATING => {
            if let Some(index) = state.window_index(target_id) {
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
                                    state.scroll_x =
                                        (left + last_right - state.viewport_width) / 2;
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
                            set_height_share(
                                &mut state,
                                focused_index,
                                &visible,
                                NIRI_HEIGHT_HALF,
                            );
                        }
                    }
                }
            }
        }
        NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN => {
            if let Some(focused_index) = state.window_index(0) {
                let focused = state.windows[focused_index].clone();
                if !focused.floating {
                    let column_id = focused.column_id;
                    let currently_maximized = state.windows.iter().any(|window| {
                        !window.floating && window.column_id == column_id && window.maximized
                    });
                    for window in state
                        .windows
                        .iter_mut()
                        .filter(|window| !window.floating && window.column_id == column_id)
                    {
                        window.maximized = !currently_maximized;
                    }
                    state.focused_window_id = focused.id;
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
                            let delta_weight =
                                (delta_px * visible_total as f64 / usable_height as f64).round()
                                    as i64;
                            let sibling_count = column.rows.len() as i64 - 1;
                            let max_focused = (visible_total - sibling_count).max(1);
                            let current_weight =
                                i64::from(state.windows[focused_index].height_weight);
                            let new_focused =
                                (current_weight + delta_weight).clamp(1, max_focused);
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
                                cumulative +=
                                    i64::from(state.windows[index].height_weight);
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
                            let source_id = source.id;
                            let source_sequence = source.sequence;
                            let bottom_index = *source.rows.last().unwrap();
                            let bottom_id = state.windows[bottom_index].id;
                            let new_column_id = state
                                .windows
                                .iter()
                                .map(|window| window.column_id)
                                .max()
                                .unwrap_or(-1)
                                .saturating_add(1);
                            let (width_numerator, width_denominator, maximized) = (
                                source.width_numerator,
                                source.width_denominator,
                                source.maximized,
                            );
                            for window in
                                state.windows.iter_mut().filter(|window| !window.floating)
                            {
                                if window.column_sequence > source_sequence {
                                    window.column_sequence += 1;
                                }
                            }
                            {
                                let moved = &mut state.windows[bottom_index];
                                moved.column_id = new_column_id;
                                moved.column_sequence = source_sequence + 1;
                                moved.row_index = 0;
                                moved.width_numerator = width_numerator;
                                moved.width_denominator = width_denominator;
                                moved.maximized = maximized;
                                moved.height_weight = DEFAULT_HEIGHT_WEIGHT;
                                moved.full_height = false;
                            }
                            normalize_column_weights(&mut state, source_id);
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
                            let target_id = target.id;
                            let target_sequence = target.sequence;
                            let source_id = source.id;
                            let (width_numerator, width_denominator, maximized) = (
                                target.width_numerator,
                                target.width_denominator,
                                target.maximized,
                            );
                            let moved_index = source.rows[0];
                            normalize_column_weights(&mut state, target_id);
                            normalize_column_weights(&mut state, source_id);
                            let next_row = state
                                .windows
                                .iter()
                                .filter(|window| !window.floating && window.column_id == target_id)
                                .map(|window| window.row_index + 1)
                                .max()
                                .unwrap_or(0);
                            {
                                let moved = &mut state.windows[moved_index];
                                moved.column_id = target_id;
                                moved.column_sequence = target_sequence;
                                moved.row_index = next_row;
                                moved.width_numerator = width_numerator;
                                moved.width_denominator = width_denominator;
                                moved.maximized = maximized;
                                moved.height_weight = DEFAULT_HEIGHT_WEIGHT;
                                moved.full_height = false;
                            }
                            normalize_column_weights(&mut state, source_id);
                            state.focused_window_id = focused.id;
                        }
                    }
                }
            }
        }
        _ => return Err(format!("unknown niri action id: {action}")),
    }

    state.normalize_structure();
    state.layout_visible(visible_ids)?;
    Ok(state.encode())
}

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
    fn niri_moves_rows_columns_and_consumes_neighbor_as_rows() {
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
            assert_eq!(by_id(&moved, id).bounds.width(), by_id(&before, id).bounds.width());
            assert_eq!(by_id(&moved, id).bounds.height(), by_id(&before, id).bounds.height());
        }
        let restored = act(&moved, &visible, NIRI_ACTION_MOVE_RIGHT);
        for id in [10, 11, 20] {
            assert_eq!(by_id(&restored, id).bounds, by_id(&before, id).bounds);
        }
        let share = (VIEWPORT_HEIGHT - GAP * 4) / 3;

        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let state = add(&state, 21, 1, 1, 2, 2);
        let consumed = act(&state, &[10, 20, 21], NIRI_ACTION_CONSUME_LEFT);
        let snapshot = niri_snapshot(&consumed).unwrap();
        let column = snapshot
            .windows
            .iter()
            .filter(|window| window.column_id == by_id(&consumed, 21).column_id)
            .count();
        assert_eq!(column, 3);
        for id in [10, 20, 21] {
            assert!((by_id(&consumed, id).bounds.height() - share).abs() <= 1);
        }

        let state = set_height(&state, &[10, 20, 21], NIRI_HEIGHT_TWO_THIRDS);
        let consumed = act(&state, &[10, 20, 21], NIRI_ACTION_CONSUME_LEFT);
        let small = by_id(&consumed, 20).bounds.height();
        let large = by_id(&consumed, 21).bounds.height();
        assert!((large - small * 2).abs() <= 2);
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
        let state = act(&state, &[10, 30], NIRI_ACTION_FOCUS_LEFT);
        assert_eq!(niri_snapshot(&state).unwrap().focused_window_id, 10);
        let consumed = act(&state, &[10, 30], NIRI_ACTION_CONSUME_RIGHT);
        assert_eq!(
            by_id(&consumed, 10).column_id,
            by_id(&consumed, 30).column_id
        );
        assert_ne!(
            by_id(&consumed, 20).column_id,
            by_id(&consumed, 10).column_id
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
        let state = add(&empty(), 10, -1, 1, 2, 2);
        let state = add(&state, 20, -1, 1, 2, 2);
        let state = add(&state, 21, 1, 1, 2, 2);
        let mut state = act(&state, &[10, 20, 21], NIRI_ACTION_CONSUME_LEFT);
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
            &state, &visible, NIRI_ACTION_MOVE_RIGHT, 0, 50, 0, 0, 0,
            VIEWPORT_WIDTH, VIEWPORT_HEIGHT, GAP,
        ).unwrap();
        let after = by_id(&moved, 10).bounds;
        assert_eq!(after.left, before.left + 50);
        assert_eq!(after.width(), before.width());
        assert_eq!(after.height(), before.height());
        assert_eq!(niri_snapshot(&moved).unwrap().focused_window_id, 10);
        assert_eq!(niri_snapshot(&moved).unwrap().windows.len(), 1);
    }

    #[test]
    fn shortcut_defaults_keep_existing_values_and_add_niri_directions_and_sizes() {
        assert_eq!(shortcut_default(4).unwrap(), shortcut_pack(21, true, false, false, false));
        assert_eq!(shortcut_default(5).unwrap(), shortcut_pack(22, true, false, false, false));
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
