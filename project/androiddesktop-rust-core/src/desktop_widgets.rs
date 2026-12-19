//! Built-in desktop widget placement state and geometry.
//!
//! Type ids are persisted through JNI and mirrored by `DesktopWidgetType.nativeId`
//! in `DesktopWidgetHost.kt`; keep the order stable.

use serde::{Deserialize, Serialize};

const DESKTOP_WIDGET_ACTION_ADD: i32 = 0;
const DESKTOP_WIDGET_ACTION_REMOVE: i32 = 1;
const DESKTOP_WIDGET_ACTION_MOVE: i32 = 2;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
enum DesktopWidgetTypeCore {
    Clock,
    Battery,
    Calendar,
    Network,
    Storage,
    Memory,
}

impl DesktopWidgetTypeCore {
    fn id(self) -> i32 {
        match self {
            DesktopWidgetTypeCore::Clock => 0,
            DesktopWidgetTypeCore::Battery => 1,
            DesktopWidgetTypeCore::Calendar => 2,
            DesktopWidgetTypeCore::Network => 3,
            DesktopWidgetTypeCore::Storage => 4,
            DesktopWidgetTypeCore::Memory => 5,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
struct DesktopWidgetCore {
    id: i64,
    #[serde(rename = "type")]
    widget_type: DesktopWidgetTypeCore,
    #[serde(rename = "leftPx")]
    left_px: i32,
    #[serde(rename = "topPx")]
    top_px: i32,
}

fn desktop_widgets_decode(state_json: &str) -> Result<Vec<DesktopWidgetCore>, String> {
    let widgets: Vec<DesktopWidgetCore> = serde_json::from_str(state_json)
        .map_err(|error| format!("desktop widgets JSON invalid: {error}"))?;
    let mut ids = std::collections::HashSet::with_capacity(widgets.len());
    for widget in &widgets {
        if widget.id <= 0 {
            return Err("desktop widget id must be positive".to_string());
        }
        if !ids.insert(widget.id) {
            return Err(format!("duplicate desktop widget id: {}", widget.id));
        }
    }
    Ok(widgets)
}

fn desktop_widgets_encode(widgets: &[DesktopWidgetCore]) -> Result<String, String> {
    serde_json::to_string(widgets)
        .map_err(|error| format!("desktop widgets JSON encode failed: {error}"))
}

fn desktop_widget_type(widget_type: i32) -> Result<DesktopWidgetTypeCore, String> {
    match widget_type {
        0 => Ok(DesktopWidgetTypeCore::Clock),
        1 => Ok(DesktopWidgetTypeCore::Battery),
        2 => Ok(DesktopWidgetTypeCore::Calendar),
        3 => Ok(DesktopWidgetTypeCore::Network),
        4 => Ok(DesktopWidgetTypeCore::Storage),
        5 => Ok(DesktopWidgetTypeCore::Memory),
        _ => Err(format!("unknown desktop widget type id: {widget_type}")),
    }
}

pub fn desktop_widgets_normalize(state_json: &str) -> Result<String, String> {
    desktop_widgets_decode(state_json).and_then(|widgets| desktop_widgets_encode(&widgets))
}

pub fn desktop_widget_ids(state_json: &str) -> Result<Vec<i64>, String> {
    Ok(desktop_widgets_decode(state_json)?
        .into_iter()
        .map(|widget| widget.id)
        .collect())
}

pub fn desktop_widget_data(state_json: &str) -> Result<Vec<i32>, String> {
    let widgets = desktop_widgets_decode(state_json)?;
    let mut packed = Vec::with_capacity(widgets.len() * 3);
    for widget in widgets {
        packed.extend_from_slice(&[widget.widget_type.id(), widget.left_px, widget.top_px]);
    }
    Ok(packed)
}

pub fn desktop_widgets_transition(
    state_json: &str,
    action: i32,
    id: i64,
    widget_type: i32,
    value0: i32,
    value1: i32,
    value2: i32,
) -> Result<String, String> {
    let mut widgets = desktop_widgets_decode(state_json)?;
    match action {
        DESKTOP_WIDGET_ACTION_ADD => {
            if id <= 0 {
                return Err("desktop widget id must be positive".to_string());
            }
            if widgets.iter().any(|widget| widget.id == id) {
                return Err(format!("desktop widget id already exists: {id}"));
            }
            let offset_step = value2.max(0);
            let offset = offset_step.saturating_mul(widgets.len() as i32);
            widgets.push(DesktopWidgetCore {
                id,
                widget_type: desktop_widget_type(widget_type)?,
                left_px: value0.saturating_add(offset),
                top_px: value1.saturating_add(offset),
            });
        }
        DESKTOP_WIDGET_ACTION_REMOVE => {
            let before = widgets.len();
            widgets.retain(|widget| widget.id != id);
            if widgets.len() == before {
                return Err(format!("desktop widget does not exist: {id}"));
            }
        }
        DESKTOP_WIDGET_ACTION_MOVE => {
            let widget = widgets
                .iter_mut()
                .find(|widget| widget.id == id)
                .ok_or_else(|| format!("desktop widget does not exist: {id}"))?;
            widget.left_px = value0;
            widget.top_px = value1;
        }
        _ => return Err(format!("unknown desktop widget action: {action}")),
    }
    desktop_widgets_encode(&widgets)
}

pub fn desktop_widget_clamp_position(
    left: i32,
    top: i32,
    host_width: i32,
    host_height: i32,
    widget_width: i32,
    widget_height: i32,
) -> Result<(i32, i32), String> {
    if host_width <= 0 || host_height <= 0 || widget_width < 0 || widget_height < 0 {
        return Err("desktop widget geometry must be positive".to_string());
    }
    Ok((
        left.clamp(0, (host_width - widget_width).max(0)),
        top.clamp(0, (host_height - widget_height).max(0)),
    ))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct DesktopWidgetRect {
    id: i64,
    x: i32,
    y: i32,
    width: i32,
    height: i32,
}

fn desktop_widget_validate_layout(
    widgets: &[DesktopWidgetCore],
    widths: &[i32],
    heights: &[i32],
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
) -> Result<(), String> {
    if widths.len() != widgets.len() || heights.len() != widgets.len() {
        return Err("desktop widget geometry length does not match widget count".to_string());
    }
    if host_width <= 0 || host_height <= 0 {
        return Err("desktop widget host size must be positive".to_string());
    }
    if gap < 0 || step < 0 {
        return Err("desktop widget gap and snap step must not be negative".to_string());
    }
    if widths.iter().any(|width| *width <= 0) || heights.iter().any(|height| *height <= 0) {
        return Err("desktop widget card size must be positive".to_string());
    }
    Ok(())
}

fn desktop_widget_grid_snap(value: i32, maximum: i32, step: i32) -> i32 {
    let maximum = maximum.max(0);
    if step <= 0 {
        return value.clamp(0, maximum);
    }
    let limit = maximum / step * step;
    let rounded = ((f64::from(value) / f64::from(step)) + 0.5).floor() * f64::from(step);
    (rounded as i64).clamp(0, i64::from(limit)) as i32
}

fn desktop_widget_grid_overlaps(
    first: &DesktopWidgetRect,
    second: &DesktopWidgetRect,
    gap: i32,
) -> bool {
    let gap = i64::from(gap.max(0));
    let fx = i64::from(first.x);
    let fy = i64::from(first.y);
    let fw = i64::from(first.width);
    let fh = i64::from(first.height);
    let sx = i64::from(second.x);
    let sy = i64::from(second.y);
    let sw = i64::from(second.width);
    let sh = i64::from(second.height);
    fx < sx + sw + gap && fx + fw + gap > sx && fy < sy + sh + gap && fy + fh + gap > sy
}

fn desktop_widget_push_coordinate(values: &mut Vec<i32>, value: i32, maximum: i32, step: i32) {
    let limit = if step > 0 {
        maximum / step * step
    } else {
        maximum
    };
    let mut push = |candidate: i32| {
        let bounded = candidate.clamp(0, limit.max(0));
        if !values.contains(&bounded) {
            values.push(bounded);
        }
    };
    if step > 0 {
        let value = i64::from(value);
        let step = i64::from(step);
        let floor = value.div_euclid(step) * step;
        let ceil = if value.rem_euclid(step) == 0 {
            floor
        } else {
            floor + step
        };
        let limit = i64::from(limit);
        push(floor.clamp(0, limit) as i32);
        push(ceil.clamp(0, limit) as i32);
    } else {
        push(value);
    }
}

fn desktop_widget_grid_candidates(
    card: &DesktopWidgetRect,
    occupied: &[DesktopWidgetRect],
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
) -> Vec<(i32, i32)> {
    let max_x = (host_width - card.width).max(0);
    let max_y = (host_height - card.height).max(0);
    let mut xs = Vec::new();
    let mut ys = Vec::new();
    desktop_widget_push_coordinate(&mut xs, card.x, max_x, step);
    desktop_widget_push_coordinate(&mut ys, card.y, max_y, step);
    desktop_widget_push_coordinate(&mut xs, 0, max_x, step);
    desktop_widget_push_coordinate(&mut ys, 0, max_y, step);
    desktop_widget_push_coordinate(&mut xs, max_x, max_x, step);
    desktop_widget_push_coordinate(&mut ys, max_y, max_y, step);
    for other in occupied {
        desktop_widget_push_coordinate(&mut xs, other.x - card.width - gap, max_x, step);
        desktop_widget_push_coordinate(&mut xs, other.x + other.width + gap, max_x, step);
        desktop_widget_push_coordinate(&mut ys, other.y - card.height - gap, max_y, step);
        desktop_widget_push_coordinate(&mut ys, other.y + other.height + gap, max_y, step);
    }
    let mut points = Vec::with_capacity(xs.len() * ys.len());
    for y in &ys {
        for x in &xs {
            points.push((*x, *y));
        }
    }
    points
}

fn desktop_widget_nearest_free(
    card: &DesktopWidgetRect,
    occupied: &[DesktopWidgetRect],
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
) -> Option<DesktopWidgetRect> {
    if card.width > host_width || card.height > host_height {
        return None;
    }
    let mut candidates =
        desktop_widget_grid_candidates(card, occupied, host_width, host_height, gap, step);
    candidates.sort_by_key(|(x, y)| {
        let dx = i128::from(*x) - i128::from(card.x);
        let dy = i128::from(*y) - i128::from(card.y);
        (dx * dx + dy * dy, *y, *x)
    });
    candidates.into_iter().find_map(|(x, y)| {
        let rect = DesktopWidgetRect {
            id: card.id,
            x,
            y,
            width: card.width,
            height: card.height,
        };
        (!occupied
            .iter()
            .any(|other| desktop_widget_grid_overlaps(&rect, other, gap)))
        .then_some(rect)
    })
}

fn desktop_widget_collision_order(
    cards: &[DesktopWidgetRect],
    preferred_id: i64,
) -> Vec<DesktopWidgetRect> {
    let mut ordered = cards.to_vec();
    ordered.sort_by(|first, second| {
        let first_preferred = first.id == preferred_id;
        let second_preferred = second.id == preferred_id;
        if first_preferred != second_preferred {
            return if first_preferred {
                std::cmp::Ordering::Less
            } else {
                std::cmp::Ordering::Greater
            };
        }
        let first_area = i64::from(first.width) * i64::from(first.height);
        let second_area = i64::from(second.width) * i64::from(second.height);
        second_area
            .cmp(&first_area)
            .then_with(|| first.id.to_string().cmp(&second.id.to_string()))
    });
    ordered
}

fn desktop_widget_resolve_with_step(
    cards: &[DesktopWidgetRect],
    preferred_id: i64,
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
) -> Option<Vec<DesktopWidgetRect>> {
    let mut occupied = Vec::with_capacity(cards.len());
    let mut resolved = Vec::with_capacity(cards.len());
    for card in desktop_widget_collision_order(cards, preferred_id) {
        let placed =
            desktop_widget_nearest_free(&card, &occupied, host_width, host_height, gap, step)?;
        occupied.push(placed);
        resolved.push(placed);
    }
    Some(resolved)
}

fn desktop_widget_resolve_all(
    cards: &[DesktopWidgetRect],
    preferred_id: i64,
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
) -> Option<Vec<DesktopWidgetRect>> {
    if let Some(resolved) =
        desktop_widget_resolve_with_step(cards, preferred_id, host_width, host_height, gap, step)
    {
        return Some(resolved);
    }
    if gap == 0 {
        return None;
    }
    desktop_widget_resolve_with_step(cards, preferred_id, host_width, host_height, 0, step)
}

fn desktop_widget_desired_rects(
    widgets: &[DesktopWidgetCore],
    widths: &[i32],
    heights: &[i32],
) -> Vec<DesktopWidgetRect> {
    widgets
        .iter()
        .enumerate()
        .map(|(index, widget)| DesktopWidgetRect {
            id: widget.id,
            x: widget.left_px,
            y: widget.top_px,
            width: widths[index],
            height: heights[index],
        })
        .collect()
}

fn desktop_widget_flat_positions(
    widgets: &[DesktopWidgetCore],
    resolved: &[DesktopWidgetRect],
) -> Vec<i32> {
    let mut packed = Vec::with_capacity(widgets.len() * 2);
    for widget in widgets {
        if let Some(rect) = resolved.iter().find(|rect| rect.id == widget.id) {
            packed.extend_from_slice(&[rect.x, rect.y]);
        }
    }
    packed
}

pub fn desktop_widgets_snap_position(
    left: i32,
    top: i32,
    widget_width: i32,
    widget_height: i32,
    host_width: i32,
    host_height: i32,
    step: i32,
) -> Result<(i32, i32), String> {
    if host_width <= 0 || host_height <= 0 || widget_width <= 0 || widget_height <= 0 {
        return Err("desktop widget geometry must be positive".to_string());
    }
    if step < 0 {
        return Err("desktop widget snap step must not be negative".to_string());
    }
    Ok((
        desktop_widget_grid_snap(left, host_width - widget_width, step),
        desktop_widget_grid_snap(top, host_height - widget_height, step),
    ))
}

#[allow(clippy::too_many_arguments)]
pub fn desktop_widgets_resolve_layout(
    state_json: &str,
    widths: &[i32],
    heights: &[i32],
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
    preferred_id: i64,
) -> Result<Vec<i32>, String> {
    let widgets = desktop_widgets_decode(state_json)?;
    desktop_widget_validate_layout(
        &widgets,
        widths,
        heights,
        host_width,
        host_height,
        gap,
        step,
    )?;
    let cards = desktop_widget_desired_rects(&widgets, widths, heights);
    let Some(resolved) =
        desktop_widget_resolve_all(&cards, preferred_id, host_width, host_height, gap, step)
    else {
        return Ok(Vec::new());
    };
    Ok(desktop_widget_flat_positions(&widgets, &resolved))
}

#[allow(clippy::too_many_arguments)]
pub fn desktop_widgets_place_new(
    state_json: &str,
    widths: &[i32],
    heights: &[i32],
    new_id: i64,
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
) -> Result<Vec<i32>, String> {
    let widgets = desktop_widgets_decode(state_json)?;
    desktop_widget_validate_layout(
        &widgets,
        widths,
        heights,
        host_width,
        host_height,
        gap,
        step,
    )?;
    let Some(new_index) = widgets.iter().position(|widget| widget.id == new_id) else {
        return Err(format!("desktop widget does not exist: {new_id}"));
    };
    let cards = desktop_widget_desired_rects(&widgets, widths, heights);
    let existing: Vec<DesktopWidgetRect> = cards
        .iter()
        .enumerate()
        .filter(|(index, _)| *index != new_index)
        .map(|(_, card)| *card)
        .collect();
    let Some(mut resolved) =
        desktop_widget_resolve_all(&existing, 0, host_width, host_height, gap, step)
    else {
        return Ok(Vec::new());
    };
    let new_card = cards[new_index];
    let occupied: Vec<DesktopWidgetRect> = resolved.clone();
    let mut placed =
        desktop_widget_nearest_free(&new_card, &occupied, host_width, host_height, gap, step);
    if placed.is_none() && gap > 0 {
        placed =
            desktop_widget_nearest_free(&new_card, &occupied, host_width, host_height, 0, step);
    }
    let Some(placed) = placed else {
        return Ok(Vec::new());
    };
    resolved.push(placed);
    Ok(desktop_widget_flat_positions(&widgets, &resolved))
}

#[allow(clippy::too_many_arguments)]
pub fn desktop_widgets_drag_preview(
    state_json: &str,
    widths: &[i32],
    heights: &[i32],
    dragged_id: i64,
    dragged_left: i32,
    dragged_top: i32,
    host_width: i32,
    host_height: i32,
    gap: i32,
    step: i32,
) -> Result<Vec<i32>, String> {
    let widgets = desktop_widgets_decode(state_json)?;
    desktop_widget_validate_layout(
        &widgets,
        widths,
        heights,
        host_width,
        host_height,
        gap,
        step,
    )?;
    let Some(dragged_index) = widgets.iter().position(|widget| widget.id == dragged_id) else {
        return Err(format!("desktop widget does not exist: {dragged_id}"));
    };
    let mut cards = desktop_widget_desired_rects(&widgets, widths, heights);
    cards[dragged_index].x = dragged_left;
    cards[dragged_index].y = dragged_top;
    let Some(resolved) =
        desktop_widget_resolve_all(&cards, dragged_id, host_width, host_height, gap, step)
    else {
        return Ok(Vec::new());
    };
    Ok(desktop_widget_flat_positions(&widgets, &resolved))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn desktop_widget_state_and_geometry_are_rust_owned() {
        let state =
            desktop_widgets_transition("[]", DESKTOP_WIDGET_ACTION_ADD, 1001, 0, 24, 48, 18)
                .unwrap();
        let state =
            desktop_widgets_transition(&state, DESKTOP_WIDGET_ACTION_ADD, 1002, 1, 24, 48, 18)
                .unwrap();
        let widgets = desktop_widgets_decode(&state).unwrap();
        assert_eq!(widgets.len(), 2);
        assert_eq!((widgets[0].left_px, widgets[0].top_px), (24, 48));
        assert_eq!((widgets[1].left_px, widgets[1].top_px), (42, 66));
        assert_eq!(desktop_widget_ids(&state).unwrap(), vec![1001, 1002]);
        assert_eq!(
            desktop_widget_data(&state).unwrap(),
            vec![0, 24, 48, 1, 42, 66]
        );
        assert_eq!(desktop_widgets_normalize(&state).unwrap(), state);

        let (left, top) = desktop_widget_clamp_position(900, -10, 1000, 600, 210, 92).unwrap();
        assert_eq!((left, top), (790, 0));
        let state =
            desktop_widgets_transition(&state, DESKTOP_WIDGET_ACTION_MOVE, 1002, 0, left, top, 0)
                .unwrap();
        let widgets = desktop_widgets_decode(&state).unwrap();
        assert_eq!((widgets[1].left_px, widgets[1].top_px), (790, 0));

        let state =
            desktop_widgets_transition(&state, DESKTOP_WIDGET_ACTION_REMOVE, 1001, 0, 0, 0, 0)
                .unwrap();
        assert_eq!(desktop_widgets_decode(&state).unwrap().len(), 1);
        assert!(
            desktop_widgets_transition(&state, DESKTOP_WIDGET_ACTION_ADD, 1002, 0, 0, 0, 0,)
                .is_err()
        );
    }

    #[test]
    fn desktop_widget_type_ids_and_names_are_stable() {
        let expected = [
            (0, "Clock"),
            (1, "Battery"),
            (2, "Calendar"),
            (3, "Network"),
            (4, "Storage"),
            (5, "Memory"),
        ];
        for (id, name) in expected {
            let state = desktop_widgets_transition(
                "[]",
                DESKTOP_WIDGET_ACTION_ADD,
                2000 + i64::from(id),
                id,
                0,
                0,
                0,
            )
            .unwrap();
            let widgets = desktop_widgets_decode(&state).unwrap();
            assert_eq!(widgets[0].widget_type.id(), id);
            assert_eq!(widgets[0].widget_type, desktop_widget_type(id).unwrap());
            assert_eq!(
                serde_json::to_string(&widgets[0].widget_type).unwrap(),
                format!("\"{name}\"")
            );
        }
    }

    #[test]
    fn desktop_widget_snap_respects_grid_and_host_bounds() {
        assert_eq!(
            desktop_widgets_snap_position(13, 19, 100, 60, 240, 160, 8).unwrap(),
            (16, 16)
        );
        assert_eq!(
            desktop_widgets_snap_position(300, -10, 100, 60, 240, 160, 8).unwrap(),
            (136, 0)
        );
        assert_eq!(
            desktop_widgets_snap_position(13, 19, 100, 60, 240, 160, 0).unwrap(),
            (13, 19)
        );
    }

    #[test]
    fn desktop_widget_collision_resolution_keeps_requested_gap() {
        let state = r#"[
            {"id":1,"type":"Clock","leftPx":0,"topPx":0},
            {"id":2,"type":"Battery","leftPx":80,"topPx":0}
        ]"#;
        let widths = [100, 100];
        let heights = [60, 60];
        assert_eq!(
            desktop_widgets_resolve_layout(state, &widths, &heights, 240, 160, 8, 8, 0).unwrap(),
            vec![0, 0, 112, 0]
        );
        assert_eq!(
            desktop_widgets_place_new(state, &widths, &heights, 2, 240, 160, 8, 8).unwrap(),
            vec![0, 0, 112, 0]
        );
    }

    #[test]
    fn desktop_widget_drag_preview_is_authoritative_and_snaps() {
        let state = r#"[
            {"id":1,"type":"Clock","leftPx":0,"topPx":0},
            {"id":2,"type":"Battery","leftPx":80,"topPx":0}
        ]"#;
        let widths = [100, 100];
        let heights = [60, 60];
        assert_eq!(
            desktop_widgets_drag_preview(state, &widths, &heights, 2, 13, 3, 240, 160, 8, 8,)
                .unwrap(),
            vec![0, 72, 16, 0]
        );
        assert_eq!(
            desktop_widgets_drag_preview(state, &widths, &heights, 2, 0, 0, 240, 160, 8, 0,)
                .unwrap(),
            vec![0, 68, 0, 0]
        );
        assert!(
            desktop_widgets_drag_preview(state, &[100], &heights, 2, 0, 0, 240, 160, 8, 8,)
                .is_err()
        );
    }
}

#[path = "desktop_widgets_jni.rs"]
mod jni;
