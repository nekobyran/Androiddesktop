use super::OfficeBridge;
use serde_json::{json, Value};
use tempfile::tempdir;

const STYLED: &str = "A😀B C";
const COLOR: u32 = 1_193_046;

fn read(bridge: &OfficeBridge, id: i64, request: Value) -> Value {
    serde_json::from_str(&bridge.query(id, &request.to_string()).unwrap()).unwrap()
}

fn info(bridge: &OfficeBridge, id: i64) -> Value {
    read(bridge, id, json!({"query": "info"}))
}

fn paragraph(bridge: &OfficeBridge, id: i64) -> Value {
    read(
        bridge,
        id,
        json!({"query": "paragraphs", "offset": 0, "limit": 1}),
    )["paragraphs"][0]
        .clone()
}

/// Style of the run covering a UTF-16 offset, resolved through the inline map.
fn style_at(page: &Value, offset: u64) -> Value {
    let inlines = page["inlines"].as_array().unwrap();
    let inline = inlines
        .iter()
        .find(|inline| {
            inline["startUtf16"].as_u64().unwrap() <= offset
                && offset < inline["endUtf16"].as_u64().unwrap()
        })
        .expect("offset is covered by an inline");
    let run = inline["run"].as_u64().unwrap() as usize;
    page["runs"][run]["computedStyle"].clone()
}

fn apply_style(bridge: &OfficeBridge, id: i64, start: usize, end: usize, size: f64) {
    bridge
        .execute(
            id,
            &json!({
                "action": "apply_text_style",
                "paragraph": 0,
                "start_utf16": start,
                "end_utf16": end,
                "style": {
                    "bold": true, "italic": true, "underline": true, "strikeout": true,
                    "fontSizePt": size, "fontFamily": "Noto Sans", "colorRgb": COLOR
                }
            })
            .to_string(),
        )
        .unwrap();
}

fn assert_styled(style: &Value) {
    assert_eq!(style["bold"], true);
    assert_eq!(style["italic"], true);
    assert_eq!(style["underline"], true);
    assert_eq!(style["strikeout"], true);
    assert_eq!(style["fontSizePt"], 14.0);
    assert_eq!(style["fontFamily"], "Noto Sans");
    assert_eq!(style["colorRgb"].as_u64().unwrap(), u64::from(COLOR));
}

fn assert_plain(path: &str, expected_styled: bool) {
    let bridge = OfficeBridge::default();
    let id = bridge.open(path).unwrap();
    let page = paragraph(&bridge, id);
    assert_eq!(
        read(
            &bridge,
            id,
            json!({"query":"paragraph_text", "paragraph":0})
        )["text"],
        STYLED
    );
    if expected_styled {
        assert_styled(&style_at(&page, 1));
        assert_eq!(style_at(&page, 1), style_at(&page, 2));
    } else {
        assert_ne!(
            style_at(&page, 1)["bold"],
            json!(true),
            "undo restores plain style"
        );
    }
    bridge.close(id).unwrap();
}

#[test]
fn bridge_apply_text_style_only_reformats_selection_and_survives_history() {
    for (format, extension) in [("docx", "docx"), ("odt", "odt")] {
        let folder = tempdir().unwrap();
        let first = folder.path().join(format!("first.{extension}"));
        let undone = folder.path().join(format!("undone.{extension}"));
        let redone = folder.path().join(format!("redone.{extension}"));
        let bridge = OfficeBridge::default();
        let id = bridge.create_text(format).unwrap();
        bridge
            .execute(
                id,
                &json!({"action": "replace_run_text", "paragraph": 0, "run": 0, "text": STYLED})
                    .to_string(),
            )
            .unwrap();
        let base = paragraph(&bridge, id);
        let outside = style_at(&base, 0);
        assert_eq!(outside, style_at(&base, 3), "single original run");

        apply_style(&bridge, id, 1, 3, 14.0);
        let styled = paragraph(&bridge, id);
        assert_eq!(
            read(
                &bridge,
                id,
                json!({"query":"paragraph_text", "paragraph":0})
            )["text"],
            STYLED
        );
        assert_styled(&style_at(&styled, 1));
        assert_eq!(style_at(&styled, 0), outside, "A keeps its style");
        assert_eq!(style_at(&styled, 3), outside, "B C keeps its style");

        let before = info(&bridge, id);
        apply_style(&bridge, id, 1, 3, 14.0);
        let after = info(&bridge, id);
        assert_eq!(after["revision"], before["revision"], "repeat is a no-op");
        assert_eq!(after["dirty"], before["dirty"]);
        assert_eq!(after["canRedo"], before["canRedo"]);

        bridge
            .execute(id, &json!({"action": "save_to", "path": first}).to_string())
            .unwrap();
        bridge
            .execute(id, &json!({"action": "undo"}).to_string())
            .unwrap();
        bridge
            .execute(
                id,
                &json!({"action": "save_to", "path": undone}).to_string(),
            )
            .unwrap();
        bridge
            .execute(id, &json!({"action": "redo"}).to_string())
            .unwrap();
        bridge
            .execute(
                id,
                &json!({"action": "save_to", "path": redone}).to_string(),
            )
            .unwrap();

        let snapshot = info(&bridge, id);
        assert!(
            bridge
                .execute(
                    id,
                    &json!({
                        "action": "apply_text_style", "paragraph": 0,
                        "start_utf16": 2, "end_utf16": 3,
                        "style": {"bold": true}
                    })
                    .to_string()
                )
                .is_err(),
            "split surrogate must be rejected"
        );
        assert_eq!(info(&bridge, id)["revision"], snapshot["revision"]);
        assert_eq!(info(&bridge, id)["canRedo"], snapshot["canRedo"]);
        assert_eq!(info(&bridge, id)["dirty"], snapshot["dirty"]);

        assert!(
            bridge
                .execute(
                    id,
                    &json!({
                        "action": "apply_text_style", "paragraph": 0,
                        "start_utf16": 0, "end_utf16": 1,
                        "style": {"fontSizePt": -1.0}
                    })
                    .to_string()
                )
                .is_err(),
            "negative font size must be rejected"
        );
        assert_eq!(info(&bridge, id)["revision"], snapshot["revision"]);
        assert_eq!(info(&bridge, id)["dirty"], snapshot["dirty"]);

        let undid: Value = serde_json::from_str(
            &bridge
                .execute(id, &json!({"action": "undo"}).to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(undid["canRedo"], true);
        let with_redo = info(&bridge, id);
        assert_eq!(with_redo["canRedo"], true);
        assert!(
            bridge
                .execute(
                    id,
                    &json!({
                        "action": "apply_text_style", "paragraph": 0,
                        "start_utf16": 0, "end_utf16": 1,
                        "style": {"fontSizePt": -2.0}
                    })
                    .to_string()
                )
                .is_err(),
            "invalid style after undo must fail"
        );
        let kept = info(&bridge, id);
        assert_eq!(kept["revision"], with_redo["revision"]);
        assert_eq!(kept["canRedo"], true, "failed edit must keep redo");
        assert_eq!(kept["dirty"], with_redo["dirty"]);

        bridge.close(id).unwrap();
        assert_plain(first.to_str().unwrap(), true);
        assert_plain(undone.to_str().unwrap(), false);
        assert_plain(redone.to_str().unwrap(), true);
    }
}

/// Logical text plus the style of every non-whitespace character, independent of run splitting.
fn signature(bridge: &OfficeBridge, id: i64) -> (String, Vec<Value>) {
    let text = read(bridge, id, json!({"query":"paragraph_text", "paragraph":0}));
    let node = read(
        bridge,
        id,
        json!({"query":"paragraphs", "offset":0, "limit":1}),
    )["paragraphs"][0]
        .clone();
    let logical = text["text"].as_str().unwrap().to_string();
    let mut offset = 0u64;
    let mut styles = Vec::new();
    for character in logical.chars() {
        if !character.is_whitespace() {
            styles.push(style_at(&node, offset));
        }
        offset += character.len_utf16() as u64;
    }
    (logical, styles)
}

#[test]
fn bridge_style_history_is_not_mutated_by_later_text_edits() {
    for (format, extension) in [("docx", "docx"), ("odt", "odt")] {
        let folder = tempdir().unwrap();
        let saved = folder.path().join(format!("branch.{extension}"));
        let bridge = OfficeBridge::default();
        let id = bridge.create_text(format).unwrap();
        bridge
            .execute(
                id,
                &json!({"action": "replace_run_text", "paragraph": 0, "run": 0, "text": STYLED})
                    .to_string(),
            )
            .unwrap();
        let initial = signature(&bridge, id);
        bridge
            .execute(
                id,
                &json!({
                    "action": "apply_text_style", "paragraph": 0,
                    "start_utf16": 1, "end_utf16": 3, "style": {"bold": true}
                })
                .to_string(),
            )
            .unwrap();
        assert_eq!(style_at(&paragraph(&bridge, id), 1)["bold"], true);

        bridge
            .execute(
                id,
                &json!({
                    "action": "replace_text_range", "paragraph": 0,
                    "start_utf16": 1, "end_utf16": 3, "text": "Z"
                })
                .to_string(),
            )
            .unwrap();
        let replaced = signature(&bridge, id);
        assert_eq!(replaced.0, "AZB C");
        assert_eq!(style_at(&paragraph(&bridge, id), 1)["bold"], true);

        bridge
            .execute(id, &json!({"action": "undo"}).to_string())
            .unwrap();
        let emoji_back = signature(&bridge, id);
        assert_eq!(emoji_back.0, STYLED, "undo restores the emoji text");
        assert_eq!(style_at(&paragraph(&bridge, id), 1)["bold"], true);
        assert_eq!(style_at(&paragraph(&bridge, id), 2)["bold"], true);

        bridge
            .execute(id, &json!({"action": "undo"}).to_string())
            .unwrap();
        assert_eq!(
            signature(&bridge, id),
            initial,
            "undo restores original style"
        );

        bridge
            .execute(id, &json!({"action": "redo"}).to_string())
            .unwrap();
        let style_redone = signature(&bridge, id);
        assert_eq!(style_redone.0, STYLED);
        assert_eq!(style_at(&paragraph(&bridge, id), 1)["bold"], true);

        bridge
            .execute(id, &json!({"action": "redo"}).to_string())
            .unwrap();
        let text_redone = signature(&bridge, id);
        assert_eq!(text_redone.0, "AZB C");
        assert_eq!(style_at(&paragraph(&bridge, id), 1)["bold"], true);
        assert_eq!(
            style_at(&paragraph(&bridge, id), 0)["bold"],
            initial.1[0]["bold"]
        );
        bridge
            .execute(id, &json!({"action": "save_to", "path": saved}).to_string())
            .unwrap();
        bridge.close(id).unwrap();

        let reopened = OfficeBridge::default();
        let opened = reopened.open(saved.to_str().unwrap()).unwrap();
        let after = signature(&reopened, opened);
        assert_eq!(after.0, "AZB C");
        assert_eq!(style_at(&paragraph(&reopened, opened), 1)["bold"], true);
        reopened.close(opened).unwrap();
    }
}
