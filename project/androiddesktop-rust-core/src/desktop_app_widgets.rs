//! Hosted app-widget placement transactions (Android AppWidgetHost bind/configure).
//!
//! This is a strict command/transition core owned by Rust: Kotlin only performs the platform
//! `bind`/`configure` calls and projects the returned document. Records use integer dp geometry and
//! an explicit Android `userId`, so the same provider can hold several instances for one user and
//! the same provider can also live in two users at once. The id is the only global identity: it must
//! stay unique across every user, and a second instance never collapses into an existing record.

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AppWidgetRecord {
    pub id: i32,
    pub provider: String,
    #[serde(rename = "userId")]
    pub user_id: i32,
    pub left: i32,
    pub top: i32,
    pub width: i32,
    pub height: i32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum AppWidgetStage {
    Bind,
    Configure,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AppWidgetPending {
    pub widget: AppWidgetRecord,
    pub stage: AppWidgetStage,
    pub reconfigure: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AppWidgetState {
    pub widgets: Vec<AppWidgetRecord>,
    pub pending: Option<AppWidgetPending>,
}

#[derive(Debug, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum AppWidgetCommand {
    Begin {
        widget: AppWidgetRecord,
    },
    Bound {
        id: i32,
    },
    Commit {
        id: i32,
    },
    Cancel,
    Reconfigure {
        id: i32,
    },
    Remove {
        id: i32,
    },
    Place {
        id: i32,
        left: i32,
        top: i32,
        width: i32,
        height: i32,
        #[serde(rename = "hostWidth")]
        host_width: i32,
        #[serde(rename = "hostHeight")]
        host_height: i32,
        #[serde(rename = "minWidth")]
        min_width: i32,
        #[serde(rename = "minHeight")]
        min_height: i32,
        #[serde(rename = "maxWidth")]
        max_width: i32,
        #[serde(rename = "maxHeight")]
        max_height: i32,
        #[serde(rename = "resizeMode")]
        resize_mode: i32,
    },
}

/// Android `AppWidgetProviderInfo.resizeMode`: bit 0 unlocks width, bit 1 unlocks height.
const RESIZE_HORIZONTAL: i32 = 1;
const RESIZE_VERTICAL: i32 = 2;

pub fn app_widgets_normalize(state_json: &str) -> Result<String, String> {
    let state = app_widgets_decode(state_json)?;
    app_widgets_encode(&state)
}

pub fn app_widgets_transition(state_json: &str, command_json: &str) -> Result<String, String> {
    let mut state = app_widgets_decode(state_json)?;
    let command: AppWidgetCommand = serde_json::from_str(command_json)
        .map_err(|error| format!("app widget command JSON invalid: {error}"))?;

    match command {
        AppWidgetCommand::Begin { widget } => {
            if state.pending.is_some() {
                return Err("app widget transaction already pending".to_string());
            }
            validate_record(&widget)?;
            if state.widgets.iter().any(|record| record.id == widget.id) {
                return Err(format!("app widget id already exists: {}", widget.id));
            }
            state.pending = Some(AppWidgetPending {
                widget,
                stage: AppWidgetStage::Bind,
                reconfigure: false,
            });
        }
        AppWidgetCommand::Bound { id } => {
            let pending = state
                .pending
                .as_mut()
                .ok_or_else(|| "app widget transaction not started".to_string())?;
            if pending.stage != AppWidgetStage::Bind || pending.widget.id != id {
                return Err(format!("app widget bind is out of order for id={id}"));
            }
            pending.stage = AppWidgetStage::Configure;
        }
        AppWidgetCommand::Commit { id } => {
            let pending = state
                .pending
                .as_ref()
                .ok_or_else(|| "app widget transaction not started".to_string())?;
            if pending.stage != AppWidgetStage::Configure || pending.widget.id != id {
                return Err(format!("app widget commit is out of order for id={id}"));
            }
            let pending = state.pending.take().expect("pending checked above");
            // A reconfigure closes a transaction against an existing record; only a fresh bind adds.
            if !pending.reconfigure {
                if state
                    .widgets
                    .iter()
                    .any(|record| record.id == pending.widget.id)
                {
                    return Err(format!(
                        "app widget id already exists: {}",
                        pending.widget.id
                    ));
                }
                state.widgets.push(pending.widget);
            }
        }
        AppWidgetCommand::Cancel => {
            state.pending = None;
        }
        AppWidgetCommand::Reconfigure { id } => {
            if state.pending.is_some() {
                return Err("app widget transaction already pending".to_string());
            }
            let record = state
                .widgets
                .iter()
                .find(|record| record.id == id)
                .cloned()
                .ok_or_else(|| format!("app widget does not exist: {id}"))?;
            state.pending = Some(AppWidgetPending {
                widget: record,
                stage: AppWidgetStage::Configure,
                reconfigure: true,
            });
        }
        AppWidgetCommand::Remove { id } => {
            let before = state.widgets.len();
            state.widgets.retain(|record| record.id != id);
            if state.widgets.len() == before {
                return Err(format!("app widget does not exist: {id}"));
            }
            // A pending reconfigure targets this record; dropping the record leaves no transaction
            // behind, so its pending must go with it. A pending for another id is left alone.
            if state
                .pending
                .as_ref()
                .is_some_and(|pending| pending.widget.id == id)
            {
                state.pending = None;
            }
        }
        AppWidgetCommand::Place {
            id,
            left,
            top,
            width,
            height,
            host_width,
            host_height,
            min_width,
            min_height,
            max_width,
            max_height,
            resize_mode,
        } => {
            if host_width <= 0 || host_height <= 0 {
                return Err("app widget host size must be positive".to_string());
            }
            if min_width < 0 || min_height < 0 || max_width < 0 || max_height < 0 {
                return Err("app widget size bounds must not be negative".to_string());
            }
            if !(0..=3).contains(&resize_mode) {
                return Err(format!("unknown app widget resize mode: {resize_mode}"));
            }
            let record = state
                .widgets
                .iter_mut()
                .find(|record| record.id == id)
                .ok_or_else(|| format!("app widget does not exist: {id}"))?;
            if resize_mode & RESIZE_HORIZONTAL != 0 {
                record.width = resolve_size(width, min_width, max_width, host_width);
            }
            if resize_mode & RESIZE_VERTICAL != 0 {
                record.height = resolve_size(height, min_height, max_height, host_height);
            }
            // A locked axis keeps the record size, but the host is still the final authority: every
            // axis is capped by the host before the position is clamped.
            record.width = record.width.min(host_width).max(1);
            record.height = record.height.min(host_height).max(1);
            record.left = left.clamp(0, (host_width - record.width).max(0));
            record.top = top.clamp(0, (host_height - record.height).max(0));
        }
    }

    app_widgets_encode(&state)
}

/// Provider bounds shrink the request first; the host is the final authority, so a provider minimum
/// larger than the host still yields the host size.
fn resolve_size(requested: i32, min: i32, max: i32, host: i32) -> i32 {
    let upper = if max == 0 { i32::MAX } else { max.max(min) };
    let lower = min.max(0).min(upper);
    requested.clamp(lower, upper).min(host).max(1)
}

fn app_widgets_decode(state_json: &str) -> Result<AppWidgetState, String> {
    let state: AppWidgetState = serde_json::from_str(state_json)
        .map_err(|error| format!("app widgets JSON invalid: {error}"))?;
    let mut ids = BTreeSet::new();
    for record in &state.widgets {
        validate_record(record)?;
        if !ids.insert(record.id) {
            return Err(format!("duplicate app widget id: {}", record.id));
        }
    }
    if let Some(pending) = &state.pending {
        validate_record(&pending.widget)?;
        if pending.reconfigure
            && !state
                .widgets
                .iter()
                .any(|record| record.id == pending.widget.id)
        {
            return Err(format!(
                "app widget reconfigure target missing: {}",
                pending.widget.id
            ));
        }
    }
    Ok(state)
}

fn app_widgets_encode(state: &AppWidgetState) -> Result<String, String> {
    serde_json::to_string(state).map_err(|error| format!("app widgets JSON encode failed: {error}"))
}

fn validate_record(record: &AppWidgetRecord) -> Result<(), String> {
    if record.id <= 0 {
        return Err("app widget id must be positive".to_string());
    }
    if record.provider.trim().is_empty() {
        return Err("app widget provider must not be blank".to_string());
    }
    if record.user_id < 0 {
        return Err("app widget user must not be negative".to_string());
    }
    if record.width <= 0 || record.height <= 0 {
        return Err("app widget size must be positive".to_string());
    }
    if record.left < 0 || record.top < 0 {
        return Err("app widget position must not be negative".to_string());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn empty() -> &'static str {
        r#"{"widgets":[],"pending":null}"#
    }

    fn transition(state: &str, command: Value) -> Result<String, String> {
        app_widgets_transition(state, &command.to_string())
    }

    fn parse(state: &str) -> Value {
        serde_json::from_str(state).unwrap()
    }

    fn widget(id: i32, user: i32, left: i32, top: i32, width: i32, height: i32) -> Value {
        json!({
            "id": id,
            "provider": "com.example.appwidget",
            "userId": user,
            "left": left,
            "top": top,
            "width": width,
            "height": height,
        })
    }

    fn begin(id: i32, user: i32) -> Value {
        json!({"op": "begin", "widget": widget(id, user, 16, 32, 200, 120)})
    }

    fn open_widget(state: &str, id: i32, user: i32) -> String {
        let begun = transition(state, begin(id, user)).unwrap();
        let bound = transition(&begun, json!({"op": "bound", "id": id})).unwrap();
        transition(&bound, json!({"op": "commit", "id": id})).unwrap()
    }

    fn place(id: i32, resize_mode: i32, host_width: i32, host_height: i32) -> Value {
        json!({
            "op": "place", "id": id, "left": 900, "top": 900, "width": 500, "height": 500,
            "hostWidth": host_width, "hostHeight": host_height, "minWidth": 10, "minHeight": 10,
            "maxWidth": 0, "maxHeight": 0, "resizeMode": resize_mode,
        })
    }

    #[test]
    fn begin_then_bound_then_commit_adds_exactly_one_record_and_clears_pending() {
        let begun = transition(empty(), begin(7, 0)).unwrap();
        let state = parse(&begun);
        assert_eq!(state["pending"]["stage"], "bind");
        assert_eq!(state["pending"]["reconfigure"], false);
        assert_eq!(state["widgets"].as_array().unwrap().len(), 0);
        assert_eq!(state["pending"]["widget"], widget(7, 0, 16, 32, 200, 120));

        let bound = transition(&begun, json!({"op": "bound", "id": 7})).unwrap();
        assert_eq!(parse(&bound)["pending"]["stage"], "configure");
        assert_eq!(parse(&bound)["widgets"].as_array().unwrap().len(), 0);

        let committed = transition(&bound, json!({"op": "commit", "id": 7})).unwrap();
        let state = parse(&committed);
        assert_eq!(state["pending"], Value::Null);
        assert_eq!(state["widgets"], json!([widget(7, 0, 16, 32, 200, 120)]));
        assert_eq!(app_widgets_normalize(&committed).unwrap(), committed);
    }

    #[test]
    fn same_provider_and_user_may_hold_several_instances_and_user_is_not_an_identity_key() {
        // Three instances of one provider in one user, then a fourth in a different user: nothing
        // beyond the id is an identity, so the same provider/user pair never collapses.
        let first = open_widget(empty(), 11, 12);
        let second = open_widget(&first, 12, 12);
        let third = open_widget(&second, 13, 12);
        let ids: Vec<i64> = parse(&third)["widgets"]
            .as_array()
            .unwrap()
            .iter()
            .map(|record| record["id"].as_i64().unwrap())
            .collect();
        assert_eq!(ids, vec![11, 12, 13]);

        let other_user = open_widget(&third, 21, 13);
        let records = parse(&other_user)["widgets"].as_array().unwrap().clone();
        assert_eq!(records.len(), 4);
        assert_eq!(records[0]["userId"], 12);
        assert_eq!(records[1]["userId"], 12);
        assert_eq!(records[2]["userId"], 12);
        assert_eq!(records[3]["userId"], 13);
    }

    #[test]
    fn reconfigure_keeps_the_existing_record_and_commit_only_clears_pending() {
        let state = open_widget(empty(), 31, 0);
        let pending = transition(&state, json!({"op": "reconfigure", "id": 31})).unwrap();
        let value = parse(&pending);
        assert_eq!(value["pending"]["stage"], "configure");
        assert_eq!(value["pending"]["reconfigure"], true);
        assert_eq!(value["pending"]["widget"], widget(31, 0, 16, 32, 200, 120));
        assert_eq!(value["widgets"], json!([widget(31, 0, 16, 32, 200, 120)]));

        let committed = transition(&pending, json!({"op": "commit", "id": 31})).unwrap();
        let value = parse(&committed);
        assert_eq!(value["pending"], Value::Null);
        assert_eq!(value["widgets"], json!([widget(31, 0, 16, 32, 200, 120)]));

        // A reconfigure may also be cancelled; either way the original record is untouched.
        let cancelled = transition(&pending, json!({"op": "cancel"})).unwrap();
        let value = parse(&cancelled);
        assert_eq!(value["pending"], Value::Null);
        assert_eq!(value["widgets"], json!([widget(31, 0, 16, 32, 200, 120)]));
    }

    #[test]
    fn cancel_clears_any_pending_stage_without_touching_widgets() {
        let empty_cancel = transition(empty(), json!({"op": "cancel"})).unwrap();
        assert_eq!(parse(&empty_cancel), parse(empty()));

        let begun = transition(empty(), begin(41, 0)).unwrap();
        let cancelled = transition(&begun, json!({"op": "cancel"})).unwrap();
        assert_eq!(parse(&cancelled), parse(empty()));

        let state = open_widget(empty(), 42, 0);
        let bound = transition(
            &transition(&state, begin(43, 0)).unwrap(),
            json!({"op": "bound", "id": 43}),
        )
        .unwrap();
        let cancelled = transition(&bound, json!({"op": "cancel"})).unwrap();
        assert_eq!(cancelled, state);
    }

    #[test]
    fn remove_deletes_only_the_requested_record() {
        let state = open_widget(empty(), 51, 0);
        let state = transition(&state, begin(52, 13)).unwrap();
        let state = transition(&state, json!({"op": "bound", "id": 52})).unwrap();
        let state = transition(&state, json!({"op": "commit", "id": 52})).unwrap();

        let removed = transition(&state, json!({"op": "remove", "id": 51})).unwrap();
        let value = parse(&removed);
        assert_eq!(value["widgets"].as_array().unwrap().len(), 1);
        assert_eq!(value["widgets"][0]["id"], 52);
        assert!(transition(&removed, json!({"op": "remove", "id": 51})).is_err());
    }

    #[test]
    fn remove_drops_the_pending_reconfigure_that_targets_the_deleted_record() {
        let state = open_widget(empty(), 71, 0);
        let pending = transition(&state, json!({"op": "reconfigure", "id": 71})).unwrap();
        assert_eq!(parse(&pending)["pending"]["reconfigure"], true);

        // Deleting the record must clear its own pending too; a surviving document must decode, so
        // the returned state is re-normalized here as the persistence boundary would.
        let removed = transition(&pending, json!({"op": "remove", "id": 71})).unwrap();
        let value = parse(&removed);
        assert_eq!(value["widgets"].as_array().unwrap().len(), 0);
        assert_eq!(value["pending"], Value::Null);
        assert_eq!(app_widgets_normalize(&removed).unwrap(), removed);
    }

    #[test]
    fn remove_leaves_a_pending_that_targets_another_record_intact() {
        let state = open_widget(empty(), 81, 0);
        let state = open_widget(&state, 82, 0);
        let pending = transition(&state, json!({"op": "reconfigure", "id": 82})).unwrap();

        let removed = transition(&pending, json!({"op": "remove", "id": 81})).unwrap();
        let value = parse(&removed);
        assert_eq!(value["widgets"], json!([widget(82, 0, 16, 32, 200, 120)]));
        assert_eq!(value["pending"]["widget"]["id"], 82);
        assert_eq!(value["pending"]["reconfigure"], true);
        assert_eq!(app_widgets_normalize(&removed).unwrap(), removed);
    }

    #[test]
    fn place_resizes_supported_axes_shrinks_to_bounds_and_clamps_after_host_priority() {
        let state = r#"{"widgets":[{"id":1,"provider":"com.example.appwidget","userId":0,"left":10,"top":20,"width":100,"height":80}],"pending":null}"#;

        // resizeMode 0 keeps both axes at the record size; the position still clamps into the host.
        let locked = transition(
            state,
            json!({"op": "place", "id": 1, "left": 900, "top": 900, "width": 500, "height": 500,
                "hostWidth": 640, "hostHeight": 480, "minWidth": 10, "minHeight": 10,
                "maxWidth": 0, "maxHeight": 0, "resizeMode": 0}),
        )
        .unwrap();
        let record = parse(&locked)["widgets"][0].clone();
        assert_eq!(record["width"], 100);
        assert_eq!(record["height"], 80);
        assert_eq!(record["left"], 540);
        assert_eq!(record["top"], 400);

        // resizeMode 1 resizes only the horizontal axis; the locked axis keeps its record height.
        let horizontal = transition(
            state,
            json!({"op": "place", "id": 1, "left": 0, "top": 0, "width": 500, "height": 40,
                "hostWidth": 300, "hostHeight": 480, "minWidth": 10, "minHeight": 10,
                "maxWidth": 0, "maxHeight": 0, "resizeMode": 1}),
        )
        .unwrap();
        let record = parse(&horizontal)["widgets"][0].clone();
        assert_eq!(record["width"], 300);
        assert_eq!(record["height"], 80);

        // A provider max bounds the requested size, and max 0 means "unbounded" (host still clamps).
        let bounded = transition(
            state,
            json!({"op": "place", "id": 1, "left": 0, "top": 0, "width": 1000, "height": 1000,
                "hostWidth": 640, "hostHeight": 480, "minWidth": 120, "minHeight": 10,
                "maxWidth": 150, "maxHeight": 0, "resizeMode": 3}),
        )
        .unwrap();
        let record = parse(&bounded)["widgets"][0].clone();
        assert_eq!(record["width"], 150);
        assert_eq!(record["height"], 480);

        // The host wins when the provider minimum is larger than the space the host offers.
        let host_wins = transition(
            state,
            json!({"op": "place", "id": 1, "left": 0, "top": 0, "width": 900, "height": 900,
                "hostWidth": 200, "hostHeight": 150, "minWidth": 400, "minHeight": 400,
                "maxWidth": 0, "maxHeight": 0, "resizeMode": 3}),
        )
        .unwrap();
        let record = parse(&host_wins)["widgets"][0].clone();
        assert_eq!(record["width"], 200);
        assert_eq!(record["height"], 150);
        assert_eq!(record["left"], 0);
        assert_eq!(record["top"], 0);
    }

    #[test]
    fn place_caps_every_axis_to_the_host_even_when_the_axis_is_locked() {
        let state = r#"{"widgets":[{"id":1,"provider":"com.example.appwidget","userId":0,"left":10,"top":20,"width":100,"height":80}],"pending":null}"#;

        // resizeMode 0: both axes keep the record size, but a shrinking host caps both and then
        // clamps the position into the remaining space.
        let both_locked = transition(state, place(1, 0, 60, 40)).unwrap();
        let record = parse(&both_locked)["widgets"][0].clone();
        assert_eq!(record["width"], 60);
        assert_eq!(record["height"], 40);
        assert_eq!(record["left"], 0);
        assert_eq!(record["top"], 0);

        // resizeMode 2 unlocks only the vertical axis: width is locked, still capped by the host.
        let vertical_only = transition(state, place(1, 2, 90, 480)).unwrap();
        let record = parse(&vertical_only)["widgets"][0].clone();
        assert_eq!(record["width"], 90);
        assert_eq!(record["height"], 480);
        assert_eq!(record["left"], 0);
    }

    #[test]
    fn place_and_pending_errors_keep_the_previous_document() {
        let state = open_widget(empty(), 61, 0);

        assert!(app_widgets_normalize("not json").is_err());
        assert!(app_widgets_normalize(r#"{"widgets":[{"id":1}]}"#).is_err());
        assert!(app_widgets_normalize("[]").is_err());
        assert!(app_widgets_normalize(r#"{"widgets":[],"pending":{"widget":{"id":1,"provider":"p","userId":0,"left":0,"top":0,"width":1,"height":1},"stage":"unknown","reconfigure":false}}"#).is_err());
        assert!(app_widgets_normalize(r#"{"widgets":[{"id":1,"provider":"p","userId":0,"left":0,"top":0,"width":1,"height":1},{"id":1,"provider":"p","userId":0,"left":0,"top":0,"width":1,"height":1}],"pending":null}"#).is_err());
        assert!(app_widgets_normalize(r#"{"widgets":[],"pending":{"widget":{"id":9,"provider":"p","userId":0,"left":0,"top":0,"width":1,"height":1},"stage":"configure","reconfigure":true}}"#).is_err());
        assert!(transition("not json", json!({"op": "cancel"})).is_err());
        assert!(transition(empty(), json!({"op": "nope"})).is_err());
        assert!(transition(empty(), json!({"op": "bound", "id": 1})).is_err());
        assert!(transition(empty(), json!({"op": "commit", "id": 1})).is_err());
        assert!(transition(&state, json!({"op": "reconfigure", "id": 999})).is_err());
        assert!(transition(&state, json!({"op": "remove", "id": 999})).is_err());
        assert!(transition(
            &state,
            json!({"op": "place", "id": 999, "left": 0, "top": 0})
        )
        .is_err());
        assert!(transition(&state, json!({"op": "place", "id": 61, "left": 0, "top": 0, "hostWidth": 0, "hostHeight": 10, "resizeMode": 3})).is_err());
        assert!(transition(&state, json!({"op": "place", "id": 61, "left": 0, "top": 0, "hostWidth": 10, "hostHeight": 10, "resizeMode": 7})).is_err());

        // A duplicate id is rejected at begin, and a commit before bound is an ordering error.
        assert!(transition(&state, begin(61, 0)).is_err());
        let begun = transition(&state, begin(62, 0)).unwrap();
        assert!(transition(&begun, json!({"op": "commit", "id": 62})).is_err());
        assert!(transition(&begun, json!({"op": "bound", "id": 63})).is_err());
        assert!(transition(&begun, begin(64, 0)).is_err());
        assert_eq!(parse(&state)["widgets"].as_array().unwrap().len(), 1);
    }
}
