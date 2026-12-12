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
}
