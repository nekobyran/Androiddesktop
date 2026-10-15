use androiddesktop_core::{
    desktop_item_data, desktop_item_file_paths, desktop_item_packages, desktop_item_parents,
    desktop_items_transition, DesktopItemsTransition, DESKTOP_ITEM_ACTION_ADD_APP,
    DESKTOP_ITEM_ACTION_ADD_FILE, DESKTOP_ITEM_ACTION_ADD_FOLDER,
    DESKTOP_ITEM_ACTION_DELETE_FOLDER, DESKTOP_ITEM_ACTION_MERGE_ITEMS,
    DESKTOP_ITEM_ACTION_MOVE_TO_FOLDER, DESKTOP_ITEM_ACTION_REMOVE_ITEM,
};
use serde_json::Value;

fn transition(
    state_json: &str,
    action: i32,
    id: &str,
    title: &str,
    package_name: &str,
    file_path: &str,
    parent_folder_id: &str,
) -> Result<String, String> {
    desktop_items_transition(DesktopItemsTransition {
        state_json,
        action,
        id,
        title,
        package_name,
        user_id: 0,
        file_path,
        parent_folder_id,
        values: [24, 48, 0, 0],
    })
}

fn add_file(state: &str, id: &str, path: &str, parent: &str) -> String {
    transition(
        state,
        DESKTOP_ITEM_ACTION_ADD_FILE,
        id,
        "Report",
        "",
        path,
        parent,
    )
    .unwrap()
}

#[test]
fn test_desktop_file_add_persists_reference_and_kind_without_changing_other_kinds() {
    let app = transition(
        "[]",
        DESKTOP_ITEM_ACTION_ADD_APP,
        "app-1",
        "Browser",
        "com.example.browser",
        "",
        "",
    )
    .unwrap();
    let folder = transition(
        &app,
        DESKTOP_ITEM_ACTION_ADD_FOLDER,
        "folder-1",
        "Documents",
        "",
        "",
        "",
    )
    .unwrap();
    let state = add_file(
        &folder,
        "file-1",
        "/storage/emulated/0/Documents/report.pdf",
        "",
    );
    let rows: Vec<Value> = serde_json::from_str(&state).unwrap();

    assert_eq!(rows.len(), 3);
    assert_eq!(rows[2]["kind"], "File");
    assert_eq!(
        rows[2]["filePath"],
        "/storage/emulated/0/Documents/report.pdf"
    );
    assert_eq!(rows[2]["package"], "");
    assert!(rows[0].get("filePath").is_none());
    assert!(rows[1].get("filePath").is_none());
    assert_eq!(
        desktop_item_file_paths(&state).unwrap(),
        ["", "", "/storage/emulated/0/Documents/report.pdf"]
    );
    assert_eq!(
        desktop_item_packages(&state).unwrap(),
        ["com.example.browser", "", ""]
    );
    assert_eq!(
        desktop_item_data(&state).unwrap(),
        [0, 24, 48, 0, 1, 24, 48, 0, 2, 24, 48, 0]
    );
}

#[test]
fn test_desktop_file_add_rejects_relative_paths_and_location_duplicates() {
    assert!(transition(
        "[]",
        DESKTOP_ITEM_ACTION_ADD_FILE,
        "bad-1",
        "Bad",
        "",
        "Documents/report.pdf",
        ""
    )
    .is_err());
    assert!(transition(
        "[]",
        DESKTOP_ITEM_ACTION_ADD_FILE,
        "bad-2",
        "Bad",
        "",
        "",
        ""
    )
    .is_err());

    let state = add_file("[]", "file-1", "/storage/emulated/0/report.pdf", "");
    assert!(transition(
        &state,
        DESKTOP_ITEM_ACTION_ADD_FILE,
        "file-2",
        "Duplicate",
        "",
        "/storage/emulated/0/report.pdf",
        ""
    )
    .is_err());
    assert!(transition(
        &state,
        DESKTOP_ITEM_ACTION_ADD_FILE,
        "file-3",
        "Invalid parent",
        "",
        "/storage/emulated/0/different.pdf",
        "missing-folder"
    )
    .is_err());

    let with_folder = transition(
        &state,
        DESKTOP_ITEM_ACTION_ADD_FOLDER,
        "folder-1",
        "Folder",
        "",
        "",
        "",
    )
    .unwrap();
    let with_folder_file = add_file(
        &with_folder,
        "file-2",
        "/storage/emulated/0/report.pdf",
        "folder-1",
    );
    assert_eq!(desktop_item_file_paths(&with_folder_file).unwrap().len(), 3);
}

#[test]
fn test_desktop_file_move_to_folder_checks_destination_duplicates() {
    let folder = transition(
        "[]",
        DESKTOP_ITEM_ACTION_ADD_FOLDER,
        "folder-1",
        "Folder",
        "",
        "",
        "",
    )
    .unwrap();
    let state = add_file(&folder, "file-1", "/storage/emulated/0/note.txt", "");
    let state = add_file(&state, "file-2", "/storage/emulated/0/note.txt", "folder-1");
    assert!(transition(
        &state,
        DESKTOP_ITEM_ACTION_MOVE_TO_FOLDER,
        "file-1",
        "",
        "",
        "",
        "folder-1"
    )
    .is_err());

    let state = add_file(&state, "file-3", "/storage/emulated/0/other.txt", "");
    let moved = transition(
        &state,
        DESKTOP_ITEM_ACTION_MOVE_TO_FOLDER,
        "file-3",
        "",
        "",
        "",
        "folder-1",
    )
    .unwrap();
    assert_eq!(
        desktop_item_parents(&moved).unwrap(),
        ["", "", "folder-1", "folder-1"]
    );
}

#[test]
fn test_desktop_merge_items_and_remove_item_support_file_and_app() {
    let app = transition(
        "[]",
        DESKTOP_ITEM_ACTION_ADD_APP,
        "app-1",
        "Browser",
        "com.example.browser",
        "",
        "",
    )
    .unwrap();
    let state = add_file(&app, "file-1", "/storage/emulated/0/invoice.pdf", "");
    let merged = transition(
        &state,
        DESKTOP_ITEM_ACTION_MERGE_ITEMS,
        "file-1",
        "Office",
        "folder-1",
        "",
        "app-1",
    )
    .unwrap();
    let rows: Vec<Value> = serde_json::from_str(&merged).unwrap();
    assert_eq!(rows.len(), 3);
    assert!(rows
        .iter()
        .any(|item| item["id"] == "folder-1" && item["kind"] == "Folder"));
    assert_eq!(
        rows.iter()
            .filter(|item| item["parent"] == "folder-1")
            .count(),
        2
    );

    let without_file = transition(
        &merged,
        DESKTOP_ITEM_ACTION_REMOVE_ITEM,
        "file-1",
        "",
        "",
        "",
        "",
    )
    .unwrap();
    assert_eq!(desktop_item_file_paths(&without_file).unwrap(), ["", ""]);
    let without_app = transition(
        &without_file,
        DESKTOP_ITEM_ACTION_REMOVE_ITEM,
        "app-1",
        "",
        "",
        "",
        "",
    )
    .unwrap();
    assert_eq!(desktop_item_data(&without_app).unwrap().len(), 4);
    assert!(transition(
        &without_app,
        DESKTOP_ITEM_ACTION_REMOVE_ITEM,
        "folder-1",
        "",
        "",
        "",
        ""
    )
    .is_err());
}

#[test]
fn test_desktop_merge_two_files_preserves_source_paths() {
    let state = add_file("[]", "file-1", "/storage/emulated/0/a.txt", "");
    let state = add_file(&state, "file-2", "/storage/emulated/0/b.txt", "");
    let merged = transition(
        &state,
        DESKTOP_ITEM_ACTION_MERGE_ITEMS,
        "file-1",
        "Files",
        "folder-1",
        "",
        "file-2",
    )
    .unwrap();
    assert_eq!(desktop_item_data(&merged).unwrap().len(), 12);
    assert!(desktop_item_file_paths(&merged)
        .unwrap()
        .contains(&"/storage/emulated/0/a.txt".to_string()));
}

#[test]
fn test_desktop_delete_folder_releases_unique_file_references() {
    let folder = transition(
        "[]",
        DESKTOP_ITEM_ACTION_ADD_FOLDER,
        "folder-1",
        "Folder",
        "",
        "",
        "",
    )
    .unwrap();
    let state = add_file(&folder, "root-a", "/storage/emulated/0/a.txt", "");
    let state = add_file(&state, "child-a", "/storage/emulated/0/a.txt", "folder-1");
    let state = add_file(&state, "child-b", "/storage/emulated/0/b.txt", "folder-1");
    let released = transition(
        &state,
        DESKTOP_ITEM_ACTION_DELETE_FOLDER,
        "folder-1",
        "",
        "",
        "",
        "",
    )
    .unwrap();
    assert_eq!(
        desktop_item_file_paths(&released).unwrap(),
        ["/storage/emulated/0/a.txt", "/storage/emulated/0/b.txt"]
    );
    assert_eq!(desktop_item_parents(&released).unwrap(), ["", ""]);
}
