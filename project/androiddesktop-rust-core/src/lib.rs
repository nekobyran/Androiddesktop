use androiddesktop_pairing_core::{server_finish, server_start, tls_binding};
use jni::objects::{JClass, JFloatArray, JIntArray, JLongArray, JObject, JObjectArray, JString};
use jni::sys::{
    jboolean, jfloat, jfloatArray, jint, jintArray, jlong, jlongArray, jobjectArray, jstring,
    JNI_FALSE, JNI_TRUE,
};

use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use std::net::IpAddr;
mod browser_library;
mod desktop_identity_migration;
mod dock_windows;
pub use desktop_identity_migration::{desktop_items_migrate_v1, workbench_migrate_v1};
pub use dock_windows::dock_window_plan;
mod display_profiles;
pub mod office;
mod office_comments;
mod office_jni;
mod office_tiles;

mod desktop_app_widgets;
pub use desktop_app_widgets::{
    app_widgets_normalize, app_widgets_transition, AppWidgetPending, AppWidgetRecord,
    AppWidgetStage, AppWidgetState,
};

pub use browser_library::{
    browser_library_empty_state, browser_library_entries, browser_library_normalize_url,
    browser_library_query, browser_library_transition, BrowserLibraryEntry, BrowserLibraryState,
    BrowserLibraryTransition, BROWSER_LIBRARY_ACTION_BOOKMARK_ADD,
    BROWSER_LIBRARY_ACTION_BOOKMARK_CLEAR, BROWSER_LIBRARY_ACTION_BOOKMARK_EDIT,
    BROWSER_LIBRARY_ACTION_BOOKMARK_REMOVE, BROWSER_LIBRARY_ACTION_HISTORY_CLEAR,
    BROWSER_LIBRARY_ACTION_HISTORY_REMOVE, BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
    BROWSER_LIBRARY_COLLECTION_BOOKMARKS, BROWSER_LIBRARY_COLLECTION_HISTORY,
};

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_officeVisibleTiles(
    mut env: JNIEnv,
    _class: JClass,
    doc_width: jfloat,
    doc_height: jfloat,
    zoom: jfloat,
    dpr: jfloat,
    left: jfloat,
    top: jfloat,
    width: jfloat,
    height: jfloat,
) -> jfloatArray {
    let values = office_tiles::visible_tiles(
        [doc_width, doc_height],
        [zoom, dpr],
        [left, top, width, height],
    );
    jni_float_array(&mut env, &values, "office tiles")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_officeCommentText(
    mut env: JNIEnv,
    _class: JClass,
    html: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &html, "office comment html")
        .map(|html| office_comments::comment_text_from_html(&html));
    jni_command_result(&mut env, result, "office comment text")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_displayScaleProfile(
    mut env: JNIEnv,
    _class: JClass,
    desktop: jboolean,
    source_dpi: jint,
    system_font_permille: jint,
    scale: jint,
    font: jint,
    width_dp: jint,
    height_dp: jint,
) -> jintArray {
    let values = display_profiles::resolve(
        desktop == JNI_TRUE,
        source_dpi,
        system_font_permille,
        scale,
        font,
        width_dp,
        height_dp,
    );
    jni_int_array(&mut env, &values, "display profile")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_normalizeDisplayScale(
    _env: JNIEnv,
    _class: JClass,
    desktop: jboolean,
    value: jint,
) -> jint {
    display_profiles::normalize_scale(desktop == JNI_TRUE, value)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_normalizeDisplayFont(
    _env: JNIEnv,
    _class: JClass,
    value: jint,
) -> jint {
    display_profiles::normalize_font(value)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WindowRect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

pub fn rule_layout(
    requested_widths: &[i32],
    focus_index: usize,
    workspace_width: i32,
    workspace_height: i32,
    gap: i32,
) -> Vec<WindowRect> {
    if requested_widths.is_empty() || workspace_width <= 0 || workspace_height <= 0 {
        return Vec::new();
    }
    let gap = gap.max(0);
    let usable_width = (workspace_width - gap * 2).max(1);
    let column_height = (workspace_height - gap * 2).max(1);
    let preset_width = |requested: i32| {
        let candidates = [
            (usable_width / 3).max(1),
            (usable_width / 2).max(1),
            (usable_width * 2 / 3).max(1),
        ];
        let requested = if requested > 0 {
            requested.clamp(candidates[0], candidates[2])
        } else {
            candidates[1]
        };
        candidates
            .into_iter()
            .min_by_key(|candidate| (candidate - requested).abs())
            .unwrap_or(candidates[1])
    };
    let widths: Vec<i32> = requested_widths
        .iter()
        .map(|requested| preset_width(*requested))
        .collect();
    let focus = focus_index.min(widths.len() - 1);
    let content_width = gap
        .saturating_mul(2)
        .saturating_add(widths.iter().copied().sum::<i32>())
        .saturating_add(gap.saturating_mul(widths.len().saturating_sub(1) as i32));
    let focused_right_world = gap
        .saturating_add(widths.iter().take(focus + 1).copied().sum::<i32>())
        .saturating_add(gap.saturating_mul(focus as i32));
    let max_scroll = (content_width - workspace_width).max(0);
    let scroll_x = (focused_right_world - (workspace_width - gap))
        .max(0)
        .min(max_scroll);

    let mut left = gap - scroll_x;
    widths
        .into_iter()
        .map(|width| {
            let rect = WindowRect {
                left,
                top: gap,
                right: left + width,
                bottom: gap + column_height,
            };
            left = left.saturating_add(width).saturating_add(gap);
            rect
        })
        .collect()
}
pub fn page_count(total: usize, rows: usize, columns: usize) -> usize {
    let size = rows.saturating_mul(columns);
    if total == 0 || size == 0 {
        0
    } else {
        total.div_ceil(size)
    }
}

pub fn page_range(total: usize, rows: usize, columns: usize, page: usize) -> (usize, usize) {
    let size = rows.saturating_mul(columns);
    if total == 0 || size == 0 {
        return (0, 0);
    }
    let start = page.saturating_mul(size).min(total);
    let end = start.saturating_add(size).min(total);
    (start, end)
}

pub const DESKTOP_ITEM_ACTION_ADD_FOLDER: i32 = 0;
pub const DESKTOP_ITEM_ACTION_ADD_APP: i32 = 1;
pub const DESKTOP_ITEM_ACTION_RENAME: i32 = 2;
pub const DESKTOP_ITEM_ACTION_MOVE: i32 = 3;
pub const DESKTOP_ITEM_ACTION_MOVE_TO_FOLDER: i32 = 4;
pub const DESKTOP_ITEM_ACTION_REMOVE_ITEM: i32 = 5;
pub const DESKTOP_ITEM_ACTION_DELETE_FOLDER: i32 = 6;
pub const DESKTOP_ITEM_ACTION_ARRANGE_ROOT: i32 = 7;
pub const DESKTOP_ITEM_ACTION_MERGE_ITEMS: i32 = 8;
pub const DESKTOP_ITEM_ACTION_ADD_FILE: i32 = 9;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
enum DesktopItemKindCore {
    App,
    Folder,
    File,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
struct DesktopItemCore {
    id: String,
    kind: DesktopItemKindCore,
    title: String,
    #[serde(rename = "package", default)]
    package_name: String,
    #[serde(rename = "userId")]
    user_id: i32,
    #[serde(rename = "filePath", skip_serializing_if = "Option::is_none")]
    file_path: Option<String>,
    #[serde(rename = "parent", default)]
    parent_folder_id: Option<String>,
    #[serde(default)]
    x: i32,
    #[serde(default)]
    y: i32,
}

fn desktop_items_decode(state_json: &str) -> Result<Vec<DesktopItemCore>, String> {
    serde_json::from_str(state_json).map_err(|error| format!("desktop items JSON invalid: {error}"))
}

fn desktop_items_encode(items: &[DesktopItemCore]) -> Result<String, String> {
    serde_json::to_string(items)
        .map_err(|error| format!("desktop items JSON encode failed: {error}"))
}

pub fn desktop_item_ids(state_json: &str) -> Result<Vec<String>, String> {
    Ok(desktop_items_decode(state_json)?
        .into_iter()
        .map(|item| item.id)
        .collect())
}

pub fn desktop_item_titles(state_json: &str) -> Result<Vec<String>, String> {
    Ok(desktop_items_decode(state_json)?
        .into_iter()
        .map(|item| item.title)
        .collect())
}

pub fn desktop_item_packages(state_json: &str) -> Result<Vec<String>, String> {
    Ok(desktop_items_decode(state_json)?
        .into_iter()
        .map(|item| item.package_name)
        .collect())
}

pub fn desktop_item_file_paths(state_json: &str) -> Result<Vec<String>, String> {
    Ok(desktop_items_decode(state_json)?
        .into_iter()
        .map(|item| item.file_path.unwrap_or_default())
        .collect())
}

pub fn desktop_item_parents(state_json: &str) -> Result<Vec<String>, String> {
    Ok(desktop_items_decode(state_json)?
        .into_iter()
        .map(|item| item.parent_folder_id.unwrap_or_default())
        .collect())
}

pub fn desktop_item_data(state_json: &str) -> Result<Vec<i32>, String> {
    let items = desktop_items_decode(state_json)?;
    let mut packed = Vec::with_capacity(items.len() * 4);
    for item in items {
        let kind = match item.kind {
            DesktopItemKindCore::App => 0,
            DesktopItemKindCore::Folder => 1,
            DesktopItemKindCore::File => 2,
        };
        packed.extend_from_slice(&[kind, item.x, item.y, item.user_id]);
    }
    Ok(packed)
}

pub struct DesktopItemsTransition<'a> {
    pub state_json: &'a str,
    pub action: i32,
    pub id: &'a str,
    pub title: &'a str,
    pub package_name: &'a str,
    pub user_id: i32,
    pub file_path: &'a str,
    pub parent_folder_id: &'a str,
    pub values: [i32; 4],
}

pub fn desktop_items_transition(request: DesktopItemsTransition<'_>) -> Result<String, String> {
    let DesktopItemsTransition {
        state_json,
        action,
        id,
        title,
        package_name,
        user_id,
        file_path,
        parent_folder_id,
        values: [value0, value1, value2, value3],
    } = request;
    let mut items = desktop_items_decode(state_json)?;

    let parent = if parent_folder_id.is_empty() {
        None
    } else {
        Some(parent_folder_id.to_string())
    };
    match action {
        DESKTOP_ITEM_ACTION_ADD_FOLDER => {
            let normalized = title.trim();
            if normalized.is_empty() {
                return Err("Folder title cannot be blank".to_string());
            }
            items.push(DesktopItemCore {
                id: id.to_string(),
                kind: DesktopItemKindCore::Folder,
                title: normalized.to_string(),
                package_name: String::new(),
                user_id: 0,
                file_path: None,
                parent_folder_id: None,
                x: value0,
                y: value1,
            });
        }
        DESKTOP_ITEM_ACTION_ADD_APP | DESKTOP_ITEM_ACTION_ADD_FILE => {
            let kind = if action == DESKTOP_ITEM_ACTION_ADD_FILE {
                DesktopItemKindCore::File
            } else {
                DesktopItemKindCore::App
            };
            if kind == DesktopItemKindCore::App && package_name.trim().is_empty() {
                return Err("Desktop app requires a package id".to_string());
            }
            if kind == DesktopItemKindCore::File && !file_path.starts_with('/') {
                return Err("Desktop file requires an absolute Android path".to_string());
            }
            if items.iter().any(|item| {
                item.kind == kind
                    && match kind {
                        DesktopItemKindCore::App => {
                            item.package_name == package_name && item.user_id == user_id
                        }
                        DesktopItemKindCore::File => item.file_path.as_deref() == Some(file_path),
                        DesktopItemKindCore::Folder => unreachable!(),
                    }
                    && item.parent_folder_id == parent
            }) {
                return Err("Item already exists in this desktop location".to_string());
            }
            if let Some(folder_id) = parent.as_deref() {
                if !items
                    .iter()
                    .any(|item| item.id == folder_id && item.kind == DesktopItemKindCore::Folder)
                {
                    return Err("Folder does not exist".to_string());
                }
            }
            items.push(DesktopItemCore {
                id: id.to_string(),
                kind,
                title: title.to_string(),
                package_name: if kind == DesktopItemKindCore::App {
                    package_name.to_string()
                } else {
                    String::new()
                },
                user_id: if kind == DesktopItemKindCore::App {
                    user_id
                } else {
                    0
                },
                file_path: (kind == DesktopItemKindCore::File).then(|| file_path.to_string()),
                parent_folder_id: parent,
                x: value0,
                y: value1,
            });
        }
        DESKTOP_ITEM_ACTION_RENAME => {
            let normalized = title.trim();
            if normalized.is_empty() {
                return Err("Desktop item title cannot be blank".to_string());
            }
            for item in items.iter_mut().filter(|item| item.id == id) {
                item.title = normalized.to_string();
            }
        }
        DESKTOP_ITEM_ACTION_MOVE => {
            for item in items.iter_mut().filter(|item| item.id == id) {
                item.x = value0.max(0);
                item.y = value1.max(0);
            }
        }
        DESKTOP_ITEM_ACTION_MOVE_TO_FOLDER => {
            let target_index = items
                .iter()
                .position(|item| item.id == id)
                .ok_or_else(|| "Desktop item does not exist".to_string())?;
            if items[target_index].kind == DesktopItemKindCore::Folder {
                return Err("Folders cannot be moved into folders".to_string());
            }
            if let Some(folder_id) = parent.as_deref() {
                if !items
                    .iter()
                    .any(|item| item.id == folder_id && item.kind == DesktopItemKindCore::Folder)
                {
                    return Err("Folder does not exist".to_string());
                }
            }
            let target = &items[target_index];
            if items.iter().enumerate().any(|(index, item)| {
                index != target_index
                    && desktop_items_same_source(item, target)
                    && item.parent_folder_id == parent
            }) {
                return Err("Item already exists in destination location".to_string());
            }
            items[target_index].parent_folder_id = parent;
        }
        DESKTOP_ITEM_ACTION_REMOVE_ITEM => {
            let target = items
                .iter()
                .find(|item| item.id == id)
                .ok_or_else(|| "Desktop item does not exist".to_string())?;
            if target.kind == DesktopItemKindCore::Folder {
                return Err("Folders require the delete folder action".to_string());
            }
            items.retain(|item| item.id != id);
        }
        DESKTOP_ITEM_ACTION_DELETE_FOLDER => {
            if !items
                .iter()
                .any(|item| item.id == id && item.kind == DesktopItemKindCore::Folder)
            {
                return Err("Folder does not exist".to_string());
            }
            let duplicate_children: Vec<String> = items
                .iter()
                .filter(|child| child.parent_folder_id.as_deref() == Some(id))
                .filter(|child| {
                    items.iter().any(|root| {
                        root.parent_folder_id.is_none() && desktop_items_same_source(root, child)
                    })
                })
                .map(|child| child.id.clone())
                .collect();
            items.retain(|item| item.id != id && !duplicate_children.contains(&item.id));
            for item in items
                .iter_mut()
                .filter(|item| item.parent_folder_id.as_deref() == Some(id))
            {
                item.parent_folder_id = None;
            }
        }
        DESKTOP_ITEM_ACTION_MERGE_ITEMS => {
            let source_index = items
                .iter()
                .position(|item| item.id == id)
                .ok_or_else(|| "Dragged desktop item does not exist".to_string())?;
            let target_id = parent_folder_id;
            let target_index = items
                .iter()
                .position(|item| item.id == target_id)
                .ok_or_else(|| "Folder merge target does not exist".to_string())?;
            if source_index == target_index {
                return Err("Cannot merge a desktop item with itself".to_string());
            }
            if items[source_index].kind == DesktopItemKindCore::Folder
                || items[target_index].kind == DesktopItemKindCore::Folder
                || items[source_index].parent_folder_id.is_some()
                || items[target_index].parent_folder_id.is_some()
            {
                return Err("Folder merge requires two root desktop items".to_string());
            }
            if desktop_items_same_source(&items[source_index], &items[target_index]) {
                return Err("Folder cannot contain duplicate sources".to_string());
            }
            let folder_id = package_name.trim();
            if folder_id.is_empty() || items.iter().any(|item| item.id == folder_id) {
                return Err("Folder merge requires a unique folder id".to_string());
            }
            let folder_title = title.trim();
            if folder_title.is_empty() {
                return Err("Folder title cannot be blank".to_string());
            }
            let folder_x = items[target_index].x;
            let folder_y = items[target_index].y;
            items[source_index].parent_folder_id = Some(folder_id.to_string());
            items[target_index].parent_folder_id = Some(folder_id.to_string());
            let insert_index = source_index.min(target_index);
            items.insert(
                insert_index,
                DesktopItemCore {
                    id: folder_id.to_string(),
                    kind: DesktopItemKindCore::Folder,
                    title: folder_title.to_string(),
                    package_name: String::new(),
                    user_id: 0,
                    file_path: None,
                    parent_folder_id: None,
                    x: folder_x,
                    y: folder_y,
                },
            );
        }
        DESKTOP_ITEM_ACTION_ARRANGE_ROOT => {
            let columns = value0;
            if columns <= 0 {
                return Err("Desktop columns must be positive".to_string());
            }
            let mut root_index = 0i32;
            for item in &mut items {
                if item.parent_folder_id.is_some() {
                    continue;
                }
                let index = root_index;
                root_index += 1;
                item.x = value3 + (index % columns) * value1;
                item.y = value3 + (index / columns) * value2;
            }
        }
        _ => return Err(format!("unknown desktop item action: {action}")),
    }
    desktop_items_encode(&items)
}

fn desktop_items_same_source(left: &DesktopItemCore, right: &DesktopItemCore) -> bool {
    left.kind == right.kind
        && match left.kind {
            DesktopItemKindCore::App => {
                left.package_name == right.package_name && left.user_id == right.user_id
            }
            DesktopItemKindCore::File => left.file_path == right.file_path,
            DesktopItemKindCore::Folder => false,
        }
}

pub const DESKTOP_WIDGET_ACTION_ADD: i32 = 0;
pub const DESKTOP_WIDGET_ACTION_REMOVE: i32 = 1;
pub const DESKTOP_WIDGET_ACTION_MOVE: i32 = 2;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
enum DesktopWidgetTypeCore {
    Clock,
    Battery,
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
        let type_id = match widget.widget_type {
            DesktopWidgetTypeCore::Clock => 0,
            DesktopWidgetTypeCore::Battery => 1,
        };
        packed.extend_from_slice(&[type_id, widget.left_px, widget.top_px]);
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

pub const WORKBENCH_ACTION_ADD: i32 = 0;

pub const WORKBENCH_ACTION_REMOVE: i32 = 1;
pub const WORKBENCH_ACTION_SELECT: i32 = 2;
pub const WORKBENCH_ACTION_CLEAR_SELECTION: i32 = 3;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
struct WorkbenchStateCore {
    #[serde(default)]
    apps: Vec<String>,
    #[serde(default)]
    selected: Option<String>,
}

/// Workbench identities address an installed package for one Android user: `package@user`.
fn normalize_workbench_identity(identity: &str) -> Result<&str, String> {
    let normalized = identity.trim();
    if normalized.is_empty() {
        return Err("Workbench identity cannot be blank".to_string());
    }
    let (package, user) = normalized
        .rsplit_once('@')
        .ok_or_else(|| format!("Invalid workbench identity: {normalized}"))?;
    if !adb_valid_package(package) {
        return Err(format!("Invalid workbench identity: {normalized}"));
    }
    let user = user
        .parse::<i32>()
        .map_err(|_| format!("Invalid workbench identity: {normalized}"))?;
    if user < 0 {
        return Err(format!("Invalid workbench identity: {normalized}"));
    }
    Ok(normalized)
}

fn workbench_decode(state_json: &str) -> Result<WorkbenchStateCore, String> {
    serde_json::from_str(state_json).map_err(|error| format!("workbench JSON invalid: {error}"))
}

fn workbench_encode(state: &WorkbenchStateCore) -> Result<String, String> {
    serde_json::to_string(state).map_err(|error| format!("workbench JSON encode failed: {error}"))
}

pub fn workbench_transition(
    state_json: &str,
    action: i32,
    identity: &str,
) -> Result<String, String> {
    let mut state = workbench_decode(state_json)?;
    match action {
        WORKBENCH_ACTION_ADD => {
            let identity = normalize_workbench_identity(identity)?;
            if !state.apps.iter().any(|existing| existing == identity) {
                state.apps.push(identity.to_string());
            }
        }
        WORKBENCH_ACTION_REMOVE => {
            let identity = normalize_workbench_identity(identity)?;
            if !state.apps.iter().any(|existing| existing == identity) {
                return Err("Workbench app is not present".to_string());
            }
            state.apps.retain(|existing| existing != identity);
            if state.selected.as_deref() == Some(identity) {
                state.selected = None;
            }
        }
        WORKBENCH_ACTION_SELECT => {
            let identity = normalize_workbench_identity(identity)?;
            if !state.apps.iter().any(|existing| existing == identity) {
                return Err("Workbench app must be added before selection".to_string());
            }
            state.selected = Some(identity.to_string());
        }
        WORKBENCH_ACTION_CLEAR_SELECTION => {
            state.selected = None;
        }
        _ => return Err(format!("unknown workbench action: {action}")),
    }
    workbench_encode(&state)
}

pub fn workbench_identities(state_json: &str) -> Result<String, String> {
    Ok(workbench_decode(state_json)?.apps.join("\n"))
}

pub fn workbench_selected_identity(state_json: &str) -> Result<String, String> {
    Ok(workbench_decode(state_json)?.selected.unwrap_or_default())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BrowserSearchEngineSpec {
    pub title: &'static str,
    pub short_label: &'static str,
    pub home_hint: &'static str,
    pub search_prefix: &'static str,
}

const BROWSER_SEARCH_ENGINES: [BrowserSearchEngineSpec; 4] = [
    BrowserSearchEngineSpec {
        title: "Bing",
        short_label: "B",
        home_hint: "使用 Bing 搜索或输入网址",
        search_prefix: "https://www.bing.com/search?q=",
    },
    BrowserSearchEngineSpec {
        title: "Google",
        short_label: "G",
        home_hint: "使用 Google 搜索或输入网址",
        search_prefix: "https://www.google.com/search?q=",
    },
    BrowserSearchEngineSpec {
        title: "DuckDuckGo",
        short_label: "D",
        home_hint: "使用 DuckDuckGo 搜索或输入网址",
        search_prefix: "https://duckduckgo.com/?q=",
    },
    BrowserSearchEngineSpec {
        title: "百度",
        short_label: "百",
        home_hint: "使用百度搜索或输入网址",
        search_prefix: "https://www.baidu.com/s?wd=",
    },
];

pub fn browser_search_engine_count() -> usize {
    BROWSER_SEARCH_ENGINES.len()
}

pub fn browser_search_engine_spec(engine_id: i32) -> Result<BrowserSearchEngineSpec, String> {
    BROWSER_SEARCH_ENGINES
        .get(engine_id as usize)
        .copied()
        .ok_or_else(|| format!("unknown browser search engine: {engine_id}"))
}

fn browser_percent_encode_query(input: &str) -> String {
    let mut encoded = String::with_capacity(input.len());
    for byte in input.as_bytes() {
        if byte.is_ascii_alphanumeric() || matches!(*byte, b'-' | b'.' | b'_' | b'~') {
            encoded.push(*byte as char);
        } else {
            use std::fmt::Write as _;
            let _ = write!(encoded, "%{byte:02X}");
        }
    }
    encoded
}

pub fn browser_resolve_input(engine_id: i32, raw_input: &str) -> Result<String, String> {
    let input = raw_input.trim();
    if input.is_empty() {
        return Err("browser input cannot be blank".to_string());
    }
    let lower = input.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return Ok(input.to_string());
    }
    if !input.chars().any(char::is_whitespace)
        && (input.contains('.') || lower.starts_with("localhost") || lower.starts_with("127.0.0.1"))
    {
        return Ok(format!("https://{input}"));
    }
    let engine = browser_search_engine_spec(engine_id)?;
    Ok(format!(
        "{}{}",
        engine.search_prefix,
        browser_percent_encode_query(input)
    ))
}

pub const CUSTOMIZATION_WALLPAPER_REFRESH_MINUTES: i32 = 0;

pub const CUSTOMIZATION_WALLPAPER_CROSSFADE_MS: i32 = 1;
pub const CUSTOMIZATION_LAUNCHER_COLUMNS: i32 = 2;
pub const CUSTOMIZATION_LAUNCHER_ROWS: i32 = 3;
pub const CUSTOMIZATION_LAUNCHER_BLUR_RADIUS_DP: i32 = 4;
pub const CUSTOMIZATION_DOCK_SIZE_PERCENT: i32 = 5;
pub const CUSTOMIZATION_DOCK_OPACITY_PERCENT: i32 = 6;
pub const CUSTOMIZATION_DOCK_OFFSET_DP: i32 = 7;
pub const CUSTOMIZATION_FINDER_HEIGHT_DP: i32 = 8;
pub const CUSTOMIZATION_BOTTOM_BAR_SIZE_PERCENT: i32 = 10;
pub const CUSTOMIZATION_BOTTOM_BAR_OPACITY_PERCENT: i32 = 11;
pub const CUSTOMIZATION_DOCK_BLUR_RADIUS_DP: i32 = 12;
pub const CUSTOMIZATION_FINDER_BLUR_RADIUS_DP: i32 = 13;
pub const CUSTOMIZATION_DOCK_HOVER_SCALE_PERCENT: i32 = 14;
pub const CUSTOMIZATION_DOCK_HOVER_RADIUS_PERCENT: i32 = 15;
pub const CUSTOMIZATION_DOCK_HOVER_LIFT_PERCENT: i32 = 16;
pub const CUSTOMIZATION_DOCK_HOVER_GLOW_PERCENT: i32 = 17;
pub const CUSTOMIZATION_DOCK_HOVER_ANIMATION_MS: i32 = 18;
pub const CUSTOMIZATION_DOCK_SEPARATOR_THICKNESS_DP: i32 = 19;
pub const CUSTOMIZATION_DOCK_SEPARATOR_LENGTH_PERCENT: i32 = 20;
pub const CUSTOMIZATION_DOCK_SEPARATOR_OPACITY_PERCENT: i32 = 21;
pub const CUSTOMIZATION_DOCK_SEPARATOR_MARGIN_DP: i32 = 22;
pub const CUSTOMIZATION_FINDER_CORNER_RADIUS_DP: i32 = 23;
pub const CUSTOMIZATION_LAUNCHER_WINDOW_WIDTH_DP: i32 = 24;
pub const CUSTOMIZATION_LAUNCHER_WINDOW_HEIGHT_DP: i32 = 25;
pub const CUSTOMIZATION_WALLPAPER_DAY_START_HOUR: i32 = 26;
pub const CUSTOMIZATION_WALLPAPER_NIGHT_START_HOUR: i32 = 27;
pub const CUSTOMIZATION_WINDOW_TITLE_BAR_HEIGHT_DP: i32 = 28;

pub const CUSTOMIZATION_DOCK_ICON_SPACING_DP: i32 = 29;
pub const CUSTOMIZATION_DOCK_EDGE_MARGIN_DP: i32 = 30;
pub const CUSTOMIZATION_DOCK_ICON_SIZE_DP: i32 = 31;
pub const CUSTOMIZATION_DOCK_ICON_SCALED_SIZE_DP: i32 = 32;
pub const CUSTOMIZATION_DOCK_ICON_GLOW_PERCENT: i32 = 33;
pub const CUSTOMIZATION_DOCK_ICON_BACKGROUND_GLOW_PERCENT: i32 = 34;
pub const CUSTOMIZATION_DOCK_REFLECTION_PERCENT: i32 = 35;
pub const CUSTOMIZATION_DOCK_REFLECTION_GAP_DP: i32 = 36;
pub const CUSTOMIZATION_DOCK_ICON_BACKGROUND_GLOW_COLOR_RGB: i32 = 37;
pub const CUSTOMIZATION_DOCK_IDLE_DELAY_MS: i32 = 38;
pub const CUSTOMIZATION_DOCK_PREVIEW_WIDTH_DP: i32 = 39;
pub const CUSTOMIZATION_DOCK_PREVIEW_HEIGHT_DP: i32 = 40;
pub const CUSTOMIZATION_DOCK_PREVIEW_RADIUS_DP: i32 = 41;
pub const CUSTOMIZATION_DOCK_PREVIEW_ANIMATION_MS: i32 = 42;
pub const CUSTOMIZATION_DOCK_MINIMIZE_ANIMATION_SPEED_PERCENT: i32 = 43;
pub const CUSTOMIZATION_DOCK_MINIMIZE_FRAME_WAIT: i32 = 44;
pub const CUSTOMIZATION_DOCK_MINIMIZE_ICON_OFFSET_DP: i32 = 45;
/// 移动模式桌面图标网格：列数与行数，与启动台网格互相独立。
pub const CUSTOMIZATION_DESKTOP_COLUMNS: i32 = 46;
pub const CUSTOMIZATION_DESKTOP_ROWS: i32 = 47;
pub const CUSTOMIZATION_LAUNCHER_ICON_SIZE_DP: i32 = 48;

/// One-time migration boundary for persisted route values created before the desktop was
/// standardized on the application-owned trusted VirtualDisplay workspace. Historical names
/// are accepted only so an existing installation can migrate once; runtime routing has one path.
pub fn window_route_storage_v1_to_current_id(stored: &str) -> Result<i32, String> {
    match stored {
        "Auto"
        | "ShellTaskFreeform"
        | "AdbNativeFreeform"
        | "NativeFreeformAdb"
        | "AndroidTilingWmAdb"
        | "ActivityOptionsCompatibility"
        | "ActivityOptions"
        | "SystemServiceWindowControl"
        | "ShizukuSystemFreeform"
        | "DroidOsShizuku"
        | "BinderFreeformControl"
        | "HybridPrivilegedFreeform"
        | "FreeformShellHybrid"
        | "VirtualDisplayWorkspace"
        | "VirtualDisplayEmbedded"
        | "TrustedShizuku"
        | "TrustedWirelessAdb"
        | "DextopVirtualDisplay" => Ok(0),
        _ => Err(format!("unknown persisted window route: {stored}")),
    }
}

pub const PRIVILEGE_BACKEND_SHIZUKU_SUI: i32 = 0;
pub const PRIVILEGE_BACKEND_WIRELESS_ADB: i32 = 1;
pub const PRIVILEGE_BACKEND_STELLAR: i32 = 2;
pub const PRIVILEGE_BACKEND_ROOT: i32 = 3;

pub fn privilege_channel_plan(channel: i32) -> Result<Vec<i32>, String> {
    match channel {
        0 => Ok(vec![
            PRIVILEGE_BACKEND_ROOT,
            PRIVILEGE_BACKEND_SHIZUKU_SUI,
            PRIVILEGE_BACKEND_WIRELESS_ADB,
            PRIVILEGE_BACKEND_STELLAR,
        ]),
        1 => Ok(vec![PRIVILEGE_BACKEND_SHIZUKU_SUI]),
        2 => Ok(vec![PRIVILEGE_BACKEND_WIRELESS_ADB]),
        3 => Ok(vec![PRIVILEGE_BACKEND_STELLAR]),
        4 => Ok(vec![PRIVILEGE_BACKEND_ROOT]),
        _ => Err(format!("unknown privilege channel id: {channel}")),
    }
}

pub fn window_route_label(route: i32) -> Result<&'static str, String> {
    match route {
        0 => Ok("应用内 VirtualDisplay Workspace"),
        _ => Err(format!("unknown window route id: {route}")),
    }
}

pub fn window_route_summary(route: i32) -> Result<&'static str, String> {
    match route {
        0 => Ok("由 shell/root CORE 创建 trusted VirtualDisplay 与 AVC 流，Androiddesktop 在自己的窗口 Surface 中显示第三方应用并回传输入；不创建 Android 分屏或外部 Task 窗口。"),
        _ => Err(format!("unknown window route id: {route}")),
    }
}
pub fn privilege_channel_label(channel: i32) -> Result<&'static str, String> {
    match channel {
        0 => Ok("自动"),
        1 => Ok("Shizuku / Sui"),
        2 => Ok("无线调试 ADB"),
        3 => Ok("Stellar"),
        4 => Ok("Root"),
        _ => Err(format!("unknown privilege channel id: {channel}")),
    }
}

pub fn privilege_channel_summary(channel: i32) -> Result<&'static str, String> {
    match channel {
        0 => Ok("优先使用已经明确授权的 Root，然后选择其他可用特权通道。"),
        1 => Ok("通过 Shizuku/Sui UserService 或 Binder 权限执行所选技术路线。"),
        2 => Ok("通过设备本机无线调试 ADB shell/app_process 权限执行所选技术路线。"),
        3 => Ok("通过 Stellar 特权服务执行所选技术路线；当前 Androiddesktop 尚未接入 Stellar SDK 时必须明确报告不可用。"),
        4 => Ok("先在设置中明确授予 Root；授权后可恢复系统身份的窗口核心。撤销授权后停止自动尝试。"),
        _ => Err(format!("unknown privilege channel id: {channel}")),
    }
}

pub fn wallpaper_rotation_index(
    item_count: i32,
    interval_minutes: i32,
    epoch_minute: i64,
) -> Result<i32, String> {
    if item_count <= 0 {
        return Err("wallpaper item count must be positive".to_string());
    }
    if interval_minutes <= 0 {
        return Err("wallpaper rotation interval must be positive".to_string());
    }
    Ok(epoch_minute
        .div_euclid(i64::from(interval_minutes))
        .rem_euclid(i64::from(item_count)) as i32)
}

pub fn wallpaper_day_period_id(
    day_start_hour: i32,
    night_start_hour: i32,
    current_hour: i32,
) -> Result<i32, String> {
    if !(0..=23).contains(&day_start_hour)
        || !(0..=23).contains(&night_start_hour)
        || !(0..=23).contains(&current_hour)
    {
        return Err("wallpaper day/night hours must be within 0..=23".to_string());
    }
    if day_start_hour == night_start_hour {
        return Ok(0);
    }
    let is_day = if day_start_hour < night_start_hour {
        current_hour >= day_start_hour && current_hour < night_start_hour
    } else {
        current_hour >= day_start_hour || current_hour < night_start_hour
    };
    Ok(if is_day { 0 } else { 1 })
}
pub fn wallpaper_uris_decode(encoded: &str) -> Result<Vec<String>, String> {
    serde_json::from_str::<Vec<String>>(encoded)
        .map_err(|error| format!("wallpaper URI list JSON is invalid: {error}"))
}

pub fn wallpaper_uris_encode(uris: &[String]) -> Result<String, String> {
    serde_json::to_string(uris)
        .map_err(|error| format!("wallpaper URI list JSON encode failed: {error}"))
}

pub fn adaptive_desktop_metrics(width_dp: i32, height_dp: i32) -> [i32; 16] {
    let width_dp = width_dp.max(320);
    let height_dp = height_dp.max(240);
    if height_dp < 600 {
        [
            1,
            6,
            3,
            16,
            56,
            54,
            44,
            22,
            7,
            (width_dp - 16).clamp(340, 420),
            12,
            92,
            68,
            30,
            (width_dp - 16).clamp(300, 360),
            (height_dp - 96).clamp(112, 150),
        ]
    } else {
        [
            0, 12, 6, 20, 68, 62, 48, 24, 8, 470, 18, 104, 88, 38, 430, 190,
        ]
    }
}

pub fn normalize_customization_int(setting: i32, value: i32) -> Result<i32, String> {
    let range = match setting {
        CUSTOMIZATION_WALLPAPER_REFRESH_MINUTES => 1..=1440,
        CUSTOMIZATION_WALLPAPER_CROSSFADE_MS => 120..=1500,
        CUSTOMIZATION_LAUNCHER_COLUMNS => 3..=12,
        CUSTOMIZATION_LAUNCHER_ROWS => 2..=8,
        CUSTOMIZATION_LAUNCHER_BLUR_RADIUS_DP => 8..=40,
        CUSTOMIZATION_DOCK_SIZE_PERCENT => 70..=150,
        CUSTOMIZATION_DOCK_OPACITY_PERCENT => 12..=100,
        CUSTOMIZATION_DOCK_OFFSET_DP => 0..=48,
        CUSTOMIZATION_FINDER_HEIGHT_DP => 56..=72,
        CUSTOMIZATION_BOTTOM_BAR_SIZE_PERCENT => 75..=140,
        CUSTOMIZATION_BOTTOM_BAR_OPACITY_PERCENT => 20..=100,
        CUSTOMIZATION_DOCK_BLUR_RADIUS_DP | CUSTOMIZATION_FINDER_BLUR_RADIUS_DP => 4..=40,
        CUSTOMIZATION_DOCK_HOVER_SCALE_PERCENT => 100..=240,
        CUSTOMIZATION_DOCK_HOVER_RADIUS_PERCENT => 100..=500,
        CUSTOMIZATION_DOCK_HOVER_LIFT_PERCENT => 0..=60,
        CUSTOMIZATION_DOCK_HOVER_GLOW_PERCENT => 0..=100,
        CUSTOMIZATION_DOCK_HOVER_ANIMATION_MS => 0..=240,
        CUSTOMIZATION_DOCK_SEPARATOR_THICKNESS_DP => 1..=4,
        CUSTOMIZATION_DOCK_SEPARATOR_LENGTH_PERCENT => 30..=100,
        CUSTOMIZATION_DOCK_SEPARATOR_OPACITY_PERCENT => 0..=100,
        CUSTOMIZATION_DOCK_SEPARATOR_MARGIN_DP => 0..=24,
        CUSTOMIZATION_FINDER_CORNER_RADIUS_DP => 8..=32,
        CUSTOMIZATION_LAUNCHER_WINDOW_WIDTH_DP => 420..=1600,
        CUSTOMIZATION_LAUNCHER_WINDOW_HEIGHT_DP => 320..=1200,
        CUSTOMIZATION_WALLPAPER_DAY_START_HOUR | CUSTOMIZATION_WALLPAPER_NIGHT_START_HOUR => 0..=23,
        CUSTOMIZATION_WINDOW_TITLE_BAR_HEIGHT_DP => 32..=72,
        CUSTOMIZATION_DOCK_ICON_SPACING_DP => 0..=48,
        CUSTOMIZATION_DOCK_EDGE_MARGIN_DP => 0..=120,
        CUSTOMIZATION_DOCK_ICON_SIZE_DP => 24..=96,
        CUSTOMIZATION_DOCK_ICON_SCALED_SIZE_DP => 48..=180,
        CUSTOMIZATION_DOCK_ICON_GLOW_PERCENT => 0..=100,
        CUSTOMIZATION_DOCK_ICON_BACKGROUND_GLOW_PERCENT => 0..=100,
        CUSTOMIZATION_DOCK_REFLECTION_PERCENT => 0..=90,
        CUSTOMIZATION_DOCK_REFLECTION_GAP_DP => 0..=12,
        CUSTOMIZATION_DOCK_ICON_BACKGROUND_GLOW_COLOR_RGB => 0..=0x00FF_FFFF,
        CUSTOMIZATION_DOCK_IDLE_DELAY_MS => 0..=8000,
        CUSTOMIZATION_DOCK_PREVIEW_WIDTH_DP => 96..=320,
        CUSTOMIZATION_DOCK_PREVIEW_HEIGHT_DP => 64..=240,
        CUSTOMIZATION_DOCK_PREVIEW_RADIUS_DP => 0..=28,
        CUSTOMIZATION_DOCK_PREVIEW_ANIMATION_MS => 0..=480,
        CUSTOMIZATION_DOCK_MINIMIZE_ANIMATION_SPEED_PERCENT => 25..=300,
        CUSTOMIZATION_DOCK_MINIMIZE_FRAME_WAIT => 0..=6,
        CUSTOMIZATION_DOCK_MINIMIZE_ICON_OFFSET_DP => 0..=320,
        CUSTOMIZATION_DESKTOP_COLUMNS | CUSTOMIZATION_DESKTOP_ROWS => 3..=12,
        CUSTOMIZATION_LAUNCHER_ICON_SIZE_DP => 40..=124,

        _ => return Err(format!("unknown customization setting id: {setting}")),
    };
    Ok(value.clamp(*range.start(), *range.end()))
}

pub const CUSTOMIZATION_ENUM_WINDOW_MODE: i32 = 0;
pub const CUSTOMIZATION_ENUM_PRIVILEGE_CHANNEL: i32 = 1;
pub const CUSTOMIZATION_ENUM_THEME_MODE: i32 = 2;
pub const CUSTOMIZATION_ENUM_COLOR_SOURCE: i32 = 3;
pub const CUSTOMIZATION_ENUM_WALLPAPER_MODE: i32 = 4;
pub const CUSTOMIZATION_ENUM_LAUNCHER_PRESENTATION: i32 = 5;
pub const CUSTOMIZATION_ENUM_LAUNCHER_LAYOUT: i32 = 6;
pub const CUSTOMIZATION_ENUM_BAR_DIRECTION: i32 = 7;
pub const CUSTOMIZATION_ENUM_SURFACE_STYLE: i32 = 8;
pub const CUSTOMIZATION_ENUM_DOCK_HOVER_STYLE: i32 = 9;
pub const CUSTOMIZATION_ENUM_START_MENU_STYLE: i32 = 10;
pub const CUSTOMIZATION_ENUM_WINDOW_TRANSITION_STYLE: i32 = 11;
pub const CUSTOMIZATION_ENUM_WINDOW_RESTORE_STYLE: i32 = 12;
pub const CUSTOMIZATION_ENUM_CHROME_LAUNCH_STYLE: i32 = 13;
pub const CUSTOMIZATION_ENUM_DESKTOP_DISPLAY_MODE: i32 = 14;
pub const CUSTOMIZATION_ENUM_ANDROID_LAUNCH_STYLE: i32 = 15;
pub const CUSTOMIZATION_ENUM_WINDOW_CHROME_STYLE: i32 = 16;
pub const CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT: i32 = 17;

pub const DESKTOP_APP_LAUNCH_WINDOW: i32 = 0;
pub const DESKTOP_APP_LAUNCH_ANDROID_DIRECT: i32 = 1;
pub const DESKTOP_APP_LAUNCH_ANDROID_PSEUDO_DIRECT: i32 = 2;

pub fn desktop_app_launch_strategy(
    display_mode: i32,
    android_launch_style: i32,
    built_in: bool,
) -> Result<i32, String> {
    if built_in {
        return Ok(DESKTOP_APP_LAUNCH_WINDOW);
    }
    match display_mode {
        0 => match android_launch_style {
            0 => Ok(DESKTOP_APP_LAUNCH_ANDROID_DIRECT),
            1 => Ok(DESKTOP_APP_LAUNCH_ANDROID_PSEUDO_DIRECT),
            _ => Err(format!(
                "unknown Android launch style id: {android_launch_style}"
            )),
        },
        1 => Ok(DESKTOP_APP_LAUNCH_WINDOW),
        _ => Err(format!("unknown desktop display mode id: {display_mode}")),
    }
}

pub fn customization_enum_current_id(setting: i32, stored: &str) -> Result<i32, String> {
    let id = match setting {
        CUSTOMIZATION_ENUM_WINDOW_MODE => match stored {
            "Freeform" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_PRIVILEGE_CHANNEL => match stored {
            "ShizukuSui" => 1,
            "WirelessAdb" => 2,
            "Stellar" => 3,
            "Root" => 4,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_THEME_MODE => match stored {
            "Light" => 1,
            "Dark" => 2,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_COLOR_SOURCE => match stored {
            "System" => 0,
            "Wallpaper" => 1,
            _ => 2,
        },
        CUSTOMIZATION_ENUM_WALLPAPER_MODE => match stored {
            "Local" => 1,
            "Remote" => 2,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_LAUNCHER_PRESENTATION => match stored {
            "Window" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_LAUNCHER_LAYOUT => match stored {
            "AlphabeticalList" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_BAR_DIRECTION => match stored {
            "Top" => 1,
            "Left" => 2,
            "Right" => 3,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_SURFACE_STYLE => match stored {
            "Acrylic" => 1,
            "Transparent" => 2,
            "Solid" => 3,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_DOCK_HOVER_STYLE => match stored {
            "MyDockFinder" => 1,
            "ScaleOnly" => 2,
            "GlowScale" => 3,
            "Disabled" => 4,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_START_MENU_STYLE => match stored {
            "Tiles" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_WINDOW_TRANSITION_STYLE => match stored {
            "CenterReveal" => 1,
            "VerticalReveal" => 2,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_WINDOW_RESTORE_STYLE => match stored {
            "ContinuousScaleMove" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_CHROME_LAUNCH_STYLE => match stored {
            "SeamlessScale" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_DESKTOP_DISPLAY_MODE => match stored {
            "Desktop" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_ANDROID_LAUNCH_STYLE => match stored {
            "PseudoDirect" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_WINDOW_CHROME_STYLE => match stored {
            "TitleBar" => 1,
            _ => 0,
        },
        CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT => match stored {
            "Genie" => 1,
            "Scale" => 2,
            _ => 0,
        },
        _ => return Err(format!("unknown customization enum setting id: {setting}")),
    };
    Ok(id)
}

const NIRI_STATE_HEADER_WIDTH: usize = 2;
const NIRI_WINDOW_RECORD_WIDTH: usize = 6;
pub const NIRI_ACTION_ADD: i32 = 0;
pub const NIRI_ACTION_REMOVE: i32 = 1;
pub const NIRI_ACTION_UPDATE_BOUNDS: i32 = 2;
pub const NIRI_ACTION_FOCUS_NEXT: i32 = 3;
pub const NIRI_ACTION_FOCUS_PREVIOUS: i32 = 4;
pub const NIRI_ACTION_FOCUS_WINDOW: i32 = 5;
pub const NIRI_ACTION_MOVE_FOCUSED: i32 = 6;
pub const NIRI_ACTION_TOGGLE_FLOATING: i32 = 7;
pub const NIRI_ACTION_SWITCH_LAYOUT_FOCUS: i32 = 8;
pub const NIRI_ACTION_SET_ALL_FLOATING: i32 = 9;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct NiriWindowCore {
    id: i32,
    bounds: WindowRect,
    floating: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct NiriStateCore {
    windows: Vec<NiriWindowCore>,
    focused_index: i32,
}

impl NiriStateCore {
    fn decode(packed: &[i32]) -> Result<Self, String> {
        if packed.len() < NIRI_STATE_HEADER_WIDTH {
            return Err("niri state header is missing".into());
        }
        let records = &packed[NIRI_STATE_HEADER_WIDTH..];
        if !records.len().is_multiple_of(NIRI_WINDOW_RECORD_WIDTH) {
            return Err("niri state window payload is malformed".into());
        }
        let mut windows = Vec::with_capacity(records.len() / NIRI_WINDOW_RECORD_WIDTH);
        for record in records.chunks_exact(NIRI_WINDOW_RECORD_WIDTH) {
            let window = NiriWindowCore {
                id: record[0],
                bounds: WindowRect {
                    left: record[1],
                    top: record[2],
                    right: record[3],
                    bottom: record[4],
                },
                floating: record[5] != 0,
            };
            if windows
                .iter()
                .any(|existing: &NiriWindowCore| existing.id == window.id)
            {
                return Err(format!("duplicate niri window id: {}", window.id));
            }
            windows.push(window);
        }
        let focused_index = packed[0];
        if windows.is_empty() {
            if focused_index != -1 {
                return Err("empty niri state must use focused index -1".into());
            }
        } else if focused_index < 0 || focused_index as usize >= windows.len() {
            return Err(format!("niri focused index out of range: {focused_index}"));
        }
        Ok(Self {
            windows,
            focused_index,
        })
    }

    fn encode(&self) -> Vec<i32> {
        let mut packed = Vec::with_capacity(
            NIRI_STATE_HEADER_WIDTH + self.windows.len() * NIRI_WINDOW_RECORD_WIDTH,
        );
        packed.push(self.focused_index);
        packed.push(0);
        for window in &self.windows {
            packed.extend_from_slice(&[
                window.id,
                window.bounds.left,
                window.bounds.top,
                window.bounds.right,
                window.bounds.bottom,
                i32::from(window.floating),
            ]);
        }
        packed
    }
}

pub fn desktop_app_identity(package_name: &str, user_id: i32) -> Result<String, String> {
    if package_name.is_empty() || user_id < 0 {
        return Err(
            "application identity requires a package and a non-negative Android user".into(),
        );
    }
    Ok(format!("{package_name}@{user_id}"))
}

#[derive(serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct LauncherCloneRecordCore {
    package_name: String,
    user_id: i32,
    label: String,
}

fn launcher_clone_records(state: &str) -> Result<Vec<LauncherCloneRecordCore>, String> {
    serde_json::from_str(state).map_err(|error| format!("clone catalog: {error}"))
}

pub fn launcher_clone_add(
    state: &str,
    package_name: &str,
    user_id: i32,
    label: &str,
) -> Result<String, String> {
    if user_id <= 0 || package_name.is_empty() || label.trim().is_empty() {
        return Err("clone catalog requires an isolated user, package, and label".into());
    }
    let mut records = launcher_clone_records(state)?;
    if let Some(record) = records
        .iter_mut()
        .find(|record| record.package_name == package_name && record.user_id == user_id)
    {
        record.label = label.trim().to_owned();
    } else {
        records.push(LauncherCloneRecordCore {
            package_name: package_name.to_owned(),
            user_id,
            label: label.trim().to_owned(),
        });
    }
    serde_json::to_string(&records).map_err(|error| format!("clone catalog write: {error}"))
}

pub fn launcher_clone_packages(state: &str) -> Result<Vec<String>, String> {
    Ok(launcher_clone_records(state)?
        .into_iter()
        .map(|record| record.package_name)
        .collect())
}

pub fn launcher_clone_labels(state: &str) -> Result<Vec<String>, String> {
    Ok(launcher_clone_records(state)?
        .into_iter()
        .map(|record| record.label)
        .collect())
}

pub fn launcher_clone_user_ids(state: &str) -> Result<Vec<i32>, String> {
    Ok(launcher_clone_records(state)?
        .into_iter()
        .map(|record| record.user_id)
        .collect())
}

pub fn desktop_single_instance_window_id(
    target_package: &str,
    open_windows: &str,
) -> Result<i32, String> {
    if target_package.is_empty() {
        return Err("target package must not be empty".into());
    }
    let mut matched_window_id = -1;
    for (index, line) in open_windows.lines().enumerate() {
        if line.is_empty() {
            continue;
        }
        let (window_id, package_name) = line
            .split_once('\t')
            .ok_or_else(|| format!("single-instance window row {} is malformed", index + 1))?;
        let window_id = window_id
            .parse::<i32>()
            .map_err(|_| format!("single-instance window id is invalid on row {}", index + 1))?;
        if window_id <= 0 {
            return Err(format!(
                "single-instance window id must be positive on row {}",
                index + 1
            ));
        }
        if package_name == target_package {
            matched_window_id = window_id;
        }
    }
    Ok(matched_window_id)
}

#[allow(clippy::too_many_arguments)]
pub fn niri_transition(
    packed: &[i32],
    action: i32,
    target_id: i32,
    arg0: i32,
    arg1: i32,
    arg2: i32,
    arg3: i32,
    gap_px: i32,
    column_width_px: i32,
    column_height_px: i32,
) -> Result<Vec<i32>, String> {
    let mut state = NiriStateCore::decode(packed)?;
    match action {
        NIRI_ACTION_ADD => {
            if state.windows.iter().any(|window| window.id == target_id) {
                return Err(format!("niri window id already exists: {target_id}"));
            }
            let width = arg0.max(column_width_px);
            let left = state
                .windows
                .last()
                .map(|window| window.bounds.right.saturating_add(gap_px))
                .unwrap_or(gap_px);
            state.windows.push(NiriWindowCore {
                id: target_id,
                bounds: WindowRect {
                    left,
                    top: gap_px,
                    right: left.saturating_add(width),
                    bottom: gap_px.saturating_add(column_height_px),
                },
                floating: false,
            });
            state.focused_index = state.windows.len() as i32 - 1;
        }
        NIRI_ACTION_REMOVE => {
            if let Some(index) = state
                .windows
                .iter()
                .position(|window| window.id == target_id)
            {
                state.windows.remove(index);
                state.focused_index = if state.windows.is_empty() {
                    -1
                } else if state.focused_index as usize >= state.windows.len() {
                    state.windows.len() as i32 - 1
                } else if state.focused_index > index as i32 {
                    (state.focused_index - 1).max(0)
                } else {
                    state.focused_index.max(0)
                };
            }
        }
        NIRI_ACTION_UPDATE_BOUNDS => {
            if let Some(window) = state
                .windows
                .iter_mut()
                .find(|window| window.id == target_id)
            {
                window.bounds = WindowRect {
                    left: arg0,
                    top: arg1,
                    right: arg2,
                    bottom: arg3,
                };
            }
        }
        NIRI_ACTION_FOCUS_NEXT => {
            if !state.windows.is_empty() {
                state.focused_index = (state.focused_index + 1).min(state.windows.len() as i32 - 1);
            }
        }
        NIRI_ACTION_FOCUS_PREVIOUS => {
            if !state.windows.is_empty() {
                state.focused_index = (state.focused_index - 1).max(0);
            }
        }
        NIRI_ACTION_FOCUS_WINDOW => {
            if let Some(index) = state
                .windows
                .iter()
                .position(|window| window.id == target_id)
            {
                state.focused_index = index as i32;
            }
        }
        NIRI_ACTION_MOVE_FOCUSED => {
            if state.focused_index >= 0 {
                let current = state.focused_index as usize;
                let target = if arg0 != 0 {
                    current.checked_add(1)
                } else {
                    current.checked_sub(1)
                };
                if let Some(target) = target.filter(|target| *target < state.windows.len()) {
                    state.windows.swap(current, target);
                    state.focused_index = target as i32;
                }
            }
        }
        NIRI_ACTION_TOGGLE_FLOATING => {
            if let Some(index) = state
                .windows
                .iter()
                .position(|window| window.id == target_id)
            {
                state.windows[index].floating = !state.windows[index].floating;
                state.focused_index = index as i32;
            } else {
                state.focused_index = -1;
            }
        }
        NIRI_ACTION_SWITCH_LAYOUT_FOCUS => {
            if state.focused_index >= 0 {
                let current = state.focused_index as usize;
                let current_floating = state.windows[current].floating;
                if let Some((index, _)) = state
                    .windows
                    .iter()
                    .enumerate()
                    .filter(|(_, window)| window.floating != current_floating)
                    .min_by_key(|(index, _)| index.abs_diff(current))
                {
                    state.focused_index = index as i32;
                }
            }
        }
        NIRI_ACTION_SET_ALL_FLOATING => {
            let floating = arg0 != 0;
            for window in &mut state.windows {
                window.floating = floating;
            }
        }
        _ => return Err(format!("unknown niri action id: {action}")),
    }
    Ok(state.encode())
}

const SHORTCUT_FLAG_CTRL: i64 = 1 << 32;
const SHORTCUT_FLAG_ALT: i64 = 1 << 33;
const SHORTCUT_FLAG_SHIFT: i64 = 1 << 34;
const SHORTCUT_FLAG_META: i64 = 1 << 35;

pub fn shortcut_pack(key_code: i32, ctrl: bool, alt: bool, shift: bool, meta: bool) -> i64 {
    i64::from(key_code)
        | if ctrl { SHORTCUT_FLAG_CTRL } else { 0 }
        | if alt { SHORTCUT_FLAG_ALT } else { 0 }
        | if shift { SHORTCUT_FLAG_SHIFT } else { 0 }
        | if meta { SHORTCUT_FLAG_META } else { 0 }
}

pub fn shortcut_default(action: i32) -> Result<i64, String> {
    let packed = match action {
        0 => shortcut_pack(32, false, false, false, true),
        1 => shortcut_pack(43, false, false, false, true),
        2 => shortcut_pack(21, false, false, false, true),
        3 => shortcut_pack(22, false, false, false, true),
        4 => shortcut_pack(21, true, false, false, true),
        5 => shortcut_pack(22, true, false, false, true),
        6 => shortcut_pack(34, false, false, true, true),
        7 => shortcut_pack(41, false, true, false, false),
        8 => shortcut_pack(45, false, false, false, true),
        9 => shortcut_pack(50, false, false, false, true),
        10 => shortcut_pack(50, false, false, true, true),
        _ => return Err(format!("unknown shortcut action id: {action}")),
    };
    Ok(packed)
}

pub fn shortcut_is_modifier_only(key_code: i32) -> bool {
    matches!(key_code, 57 | 58 | 59 | 60 | 113 | 114 | 117 | 118)
}

pub fn shortcut_conflict_index(current: &[i64], candidate: i64, except_index: i32) -> i32 {
    current
        .iter()
        .enumerate()
        .find(|(index, value)| *index as i32 != except_index && **value == candidate)
        .map(|(index, _)| index as i32)
        .unwrap_or(-1)
}
pub fn shortcut_unpack(packed: i64) -> [i32; 5] {
    [
        packed as i32,
        i32::from(packed & SHORTCUT_FLAG_CTRL != 0),
        i32::from(packed & SHORTCUT_FLAG_ALT != 0),
        i32::from(packed & SHORTCUT_FLAG_SHIFT != 0),
        i32::from(packed & SHORTCUT_FLAG_META != 0),
    ]
}

pub fn shortcut_encode_record(packed: i64) -> String {
    let flag = |mask: i64| if packed & mask != 0 { 1 } else { 0 };
    format!(
        "{},{},{},{},{}",
        packed as i32,
        flag(SHORTCUT_FLAG_CTRL),
        flag(SHORTCUT_FLAG_ALT),
        flag(SHORTCUT_FLAG_SHIFT),
        flag(SHORTCUT_FLAG_META),
    )
}

pub fn shortcut_decode_record(raw: &str) -> Result<i64, String> {
    let parts = raw.split(',').collect::<Vec<_>>();
    if parts.len() != 5 {
        return Err("invalid shortcut record field count".to_string());
    }
    let key_code = parts[0]
        .parse::<i32>()
        .map_err(|_| "invalid shortcut key code".to_string())?;
    let parse_flag = |value: &str| -> Result<bool, String> {
        match value {
            "0" => Ok(false),
            "1" => Ok(true),
            _ => Err("invalid shortcut modifier flag".to_string()),
        }
    };
    Ok(shortcut_pack(
        key_code,
        parse_flag(parts[1])?,
        parse_flag(parts[2])?,
        parse_flag(parts[3])?,
        parse_flag(parts[4])?,
    ))
}

pub fn default_landscape_window_bounds(
    parent_width: i32,
    parent_height: i32,
    inset: i32,
    preferred_height: i32,
    cascade_index: i32,
    cascade_step: i32,
) -> WindowRect {
    let width_limit = (parent_width - inset * 2).max(1);
    let height_limit = (parent_height - inset * 2).max(1);
    let mut height = preferred_height.min(height_limit);
    let mut width = height * 16 / 10;
    if width > width_limit {
        width = width_limit;
        height = (width * 10 / 16).min(height_limit);
    }
    let cascade = cascade_step * cascade_index.rem_euclid(4);
    let max_left = (parent_width - width).max(0);
    let max_top = (parent_height - height).max(0);
    let left = ((parent_width - width) / 2 + cascade).clamp(0, max_left);
    let top = ((parent_height - height) / 2 + cascade / 2).clamp(0, max_top);
    WindowRect {
        left,
        top,
        right: left + width,
        bottom: top + height,
    }
}

pub fn default_centered_window_bounds(
    parent_width: i32,
    parent_height: i32,
    inset: i32,
    preferred_width: i32,
    preferred_height: i32,
    cascade_index: i32,
    cascade_step: i32,
) -> WindowRect {
    let width = preferred_width.min((parent_width - inset * 2).max(1));
    let height = preferred_height.min((parent_height - inset * 2).max(1));
    let cascade = cascade_step * cascade_index.rem_euclid(4);
    let max_left = (parent_width - width).max(0);
    let max_top = (parent_height - height).max(0);
    let left = ((parent_width - width) / 2 + cascade).clamp(0, max_left);
    let top = ((parent_height - height) / 2 + cascade / 2).clamp(0, max_top);
    WindowRect {
        left,
        top,
        right: left + width,
        bottom: top + height,
    }
}

pub const SNAP_NONE: i32 = 0;
pub const SNAP_FULLSCREEN: i32 = 1;
pub const SNAP_LEFT: i32 = 2;
pub const SNAP_RIGHT: i32 = 3;

pub fn core_readiness_ready(
    wireless_debug_connected: bool,
    privileged_transport_ready: bool,
    display_session_ready: bool,
    input_bridge_ready: bool,
    target_task_attached: bool,
) -> bool {
    wireless_debug_connected
        && privileged_transport_ready
        && display_session_ready
        && input_bridge_ready
        && target_task_attached
}

pub fn core_readiness_report(
    wireless_debug_connected: bool,
    privileged_transport_ready: bool,
    display_session_ready: bool,
    input_bridge_ready: bool,
    target_task_attached: bool,
) -> String {
    let ready = core_readiness_ready(
        wireless_debug_connected,
        privileged_transport_ready,
        display_session_ready,
        input_bridge_ready,
        target_task_attached,
    );
    let mut report = format!(
        "== Core readiness ==\nwirelessDebugConnected={wireless_debug_connected}\nprivilegedTransportReady={privileged_transport_ready}\ndisplaySessionReady={display_session_ready}\ninputBridgeReady={input_bridge_ready}\ntargetTaskAttached={target_task_attached}\nreadyForRealEmbedding={ready}\n"
    );
    if !ready {
        report.push_str(
            "当前仍只能显示容器占位 Surface；必须完成全部 true 才能标记为真实 App 画面嵌入。\n",
        );
    }
    report
}

pub fn container_principle() -> &'static str {
    "== 正确软件模型 ==\n目标不是把系统 App 拉到 Android 系统自由窗，而是在 Androiddesktop 内部构建一个类 Windows 桌面容器。\n每个窗口应对应一个被托管 App 的显示会话: Surface/VirtualDisplay + ActivityTask + 输入转发。\n\n== 推测的特权核心链路 ==\n1. 手机开启无线调试，用户完成 adb pair/connect。\n2. App 通过 Shizuku、自建 adb shell core、root 或系统签名服务获得 Binder 调用能力。\n3. 特权核心创建 display/session，启动目标 App 到该 display/task。\n4. Androiddesktop 窗口分配 SurfaceView/TextureView 插槽并绑定 session descriptor。\n5. 窗口移动/缩放映射为目标 display 的裁剪、缩放和输入坐标转换。\n6. 输入事件通过 shell input 或 Binder 注入回目标显示。\n\n== 当前开源版状态 ==\n已实现 Material 3 桌面壳、Dock、启动台、可拖动窗口、核心 contract、命令规划。\n真实第三方 App 画面嵌入仍需完成 core 进程，不伪装已完成。\n"
}

fn normalized_target_package(target_package: &str) -> &str {
    let trimmed = target_package.trim();
    if trimmed.is_empty() {
        "com.android.settings"
    } else {
        trimmed
    }
}

pub fn container_session_blueprint(
    target_package: &str,
    bounds: WindowRect,
    requested_density_dpi: i32,
) -> String {
    let pkg = normalized_target_package(target_package);
    let width = (bounds.right - bounds.left).max(1);
    let height = (bounds.bottom - bounds.top).max(1);
    let session_id = format!("pending-{}", pkg.replace('.', "-"));
    format!(
        "== Session contract ==\nrequest.targetPackage={pkg}\nrequest.bounds={},{},{},{}\nrequest.size={}x{}\nrequest.densityDpi={requested_density_dpi}\nrequest.transport=WirelessAdbShell\n\ndescriptor.sessionId={session_id}\ndescriptor.displayId=<not-bound>\ndescriptor.surfaceState=Missing\ndescriptor.inputState=Missing\ndescriptor.lifecycleState=Created\ndescriptor.message=Host window created; privileged display session is not attached yet.\n\n{}",
        bounds.left,
        bounds.top,
        bounds.right,
        bounds.bottom,
        width,
        height,
        core_readiness_report(false, false, false, false, false),
    )
}

pub fn container_core_launch_script(
    host_package_name: &str,
    target_package: &str,
    bounds: WindowRect,
) -> String {
    let pkg = normalized_target_package(target_package);
    let width = (bounds.right - bounds.left).max(1);
    let height = (bounds.bottom - bounds.top).max(1);
    format!(
        "# Androiddesktop trusted VirtualDisplay bootstrap\n# Wireless ADB is only the shell execution channel; Androiddesktop owns CORE auth and never places its token on the command line.\nadb pair <phone-ip>:<pair-port> <pair-code>\nadb connect <phone-ip>:<adb-port>\nadb devices\n\n# Current route prerequisites.\nadb shell appops set {host_package_name} GET_USAGE_STATS allow\nadb shell pm grant {host_package_name} android.permission.WRITE_SECURE_SETTINGS\nadb shell command -v app_process\nadb shell cmd package resolve-activity --brief {pkg}\n\n# Requested in-app window: target={pkg} bounds={},{},{},{} size={}x{}\n# Launch Androiddesktop; it bootstraps adesktop_core, creates FLAG_TRUSTED VirtualDisplay, streams AVC, and launches the target on that display.\nadb shell monkey -p {host_package_name} 1\n\n# Evidence\nadb shell pidof adesktop_core\nadb shell dumpsys display | grep -F Androiddesktop-trusted\nadb shell dumpsys activity activities | grep -F {pkg}\n",
        bounds.left,
        bounds.top,
        bounds.right,
        bounds.bottom,
        width,
        height,
    )
}
pub fn container_wireless_debug_commands(
    host_package_name: &str,
    target_package: &str,
    bounds: WindowRect,
    display_id: i32,
) -> String {
    let pkg = normalized_target_package(target_package);
    let display_hint = if display_id >= 0 {
        display_id.to_string()
    } else {
        "auto".to_string()
    };
    let width = (bounds.right - bounds.left).max(1);
    let height = (bounds.bottom - bounds.top).max(1);
    [
        "# 1) 手机设置 > 开发者选项 > 无线调试，读取配对地址、连接地址和配对码".to_string(),
        "adb pair <phone-ip>:<pair-port> <pair-code>".to_string(),
        "adb connect <phone-ip>:<adb-port>".to_string(),
        "adb devices".to_string(),
        "# 2) Wireless ADB 只提供 shell 执行通道；窗口实现固定为 Androiddesktop 内部 trusted VirtualDisplay。".to_string(),
        format!("adb shell appops set {host_package_name} GET_USAGE_STATS allow"),
        format!("adb shell pm grant {host_package_name} android.permission.WRITE_SECURE_SETTINGS"),
        "adb shell command -v app_process".to_string(),
        format!("adb shell cmd package resolve-activity --brief {pkg}"),
        format!("# 3) 请求 target={pkg} size={width}x{height} displayHint={display_hint}; 实际 display 由 adesktop_core 分配。"),
        "adb shell pidof adesktop_core".to_string(),
        "adb shell dumpsys display | grep -F Androiddesktop-trusted".to_string(),
        format!("adb shell dumpsys activity activities | grep -F {pkg}"),
        "adb shell dumpsys input".to_string(),
    ]
    .join("\n")
}
pub fn privileged_command_explain() -> &'static str {
    "窗口技术原理规划:\n1. 唯一窗口路线: 特权 CORE 按实际权限创建 trusted 或 public own-content VirtualDisplay，Androiddesktop 内部窗口只负责 AVC 显示与输入转发。\n2. Wireless ADB、Shizuku/Sui、Stellar、Root 仅作为特权授予/执行通道，不是窗口技术路线。\n3. 目标 Activity 只启动到 CORE 分配的真实 display，确认任务归属和可见首帧后才报告成功；不启用 Android system freeform/split，不使用 am task resize/remove。\n4. 输入由 CORE 的持久认证 socket 直接注入目标 display，public 显示的安全内容和任务限制由 Android 决定。\n"
}
pub fn privileged_command_plan(
    host_package_name: &str,
    target_package: &str,
    bounds: WindowRect,
    display_id: i32,
) -> String {
    let target = normalized_target_package(target_package);
    let display_hint = if display_id >= 0 {
        display_id.to_string()
    } else {
        "auto".to_string()
    };
    let width = (bounds.right - bounds.left).max(1);
    let height = (bounds.bottom - bounds.top).max(1);
    [
        "adb devices".to_string(),
        format!("adb shell pm grant {host_package_name} android.permission.WRITE_SECURE_SETTINGS"),
        format!("adb shell appops set {host_package_name} GET_USAGE_STATS allow"),
        "adb shell command -v app_process".to_string(),
        format!("adb shell cmd package resolve-activity --brief {target}"),
        format!("# trusted VirtualDisplay request target={target} size={width}x{height} displayHint={display_hint}"),
        "adb shell pidof adesktop_core".to_string(),
        "adb shell dumpsys display | grep -F Androiddesktop-trusted".to_string(),
        format!("adb shell dumpsys activity activities | grep -F {target}"),
        "adb shell dumpsys input".to_string(),
    ]
    .join("\n")
}
pub fn adb_valid_pairing_code(value: &str) -> bool {
    value.len() == 6 && value.bytes().all(|byte| byte.is_ascii_digit())
}

pub fn adb_valid_package(value: &str) -> bool {
    let value = value.trim();
    let mut segments = value.split('.');
    let Some(first) = segments.next() else {
        return false;
    };
    if first.is_empty()
        || !first
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
    {
        return false;
    }
    let mut count = 1usize;
    for segment in segments {
        count += 1;
        if segment.is_empty()
            || !segment
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
        {
            return false;
        }
    }
    count >= 2
}

pub fn adb_valid_token(value: &str) -> bool {
    (40..=64).contains(&value.len())
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
}

pub fn adb_valid_component(value: &str) -> bool {
    let value = value.trim();
    let Some((package, activity)) = value.split_once('/') else {
        return false;
    };
    adb_valid_package(package)
        && !activity.is_empty()
        && activity
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'.' | b'$'))
}

pub fn adb_shell_quote(value: &str) -> String {
    format!("'{}'", value.replace('\'', "'\\''"))
}

pub fn adb_parse_shell_uid(output: &str) -> Option<i32> {
    ["shellUid=", "unexpected shellUid="]
        .into_iter()
        .find_map(|marker| parse_positive_or_zero_after(output, marker))
}

fn parse_positive_or_zero_after(text: &str, marker: &str) -> Option<i32> {
    let start = text.find(marker)? + marker.len();
    let digits: String = text[start..]
        .chars()
        .take_while(|character| character.is_ascii_digit())
        .collect();
    if digits.is_empty() {
        None
    } else {
        digits.parse().ok()
    }
}

pub fn adb_parse_launcher_component(output: &str) -> Option<String> {
    output
        .lines()
        .map(str::trim)
        .find(|line| adb_valid_component(line))
        .map(str::to_owned)
}

pub fn adb_first_pid(output: &str) -> Option<i32> {
    output
        .split_whitespace()
        .find_map(|token| token.parse::<i32>().ok())
        .filter(|pid| *pid > 0)
}

pub fn adb_is_classes_dex_entry(name: &str) -> bool {
    let Some(stem) = name.strip_suffix(".dex") else {
        return false;
    };
    stem == "classes"
        || stem.strip_prefix("classes").is_some_and(|suffix| {
            !suffix.is_empty() && suffix.bytes().all(|byte| byte.is_ascii_digit())
        })
}

pub fn adb_shell_uid_probe_command() -> &'static str {
    "uid=$(id -u 2>/dev/null); if [ \"$uid\" = \"2000\" ]; then printf 'shellUid=%s' \"$uid\"; else printf 'unexpected shellUid=%s' \"$uid\"; false; fi"
}

pub fn adb_launch_on_display_command(display_id: i32, component: &str) -> Result<String, String> {
    if display_id < 0 {
        return Err("displayId must be non-negative".to_string());
    }
    if !adb_valid_component(component) {
        return Err("invalid launcher component".to_string());
    }
    Ok(format!(
        "am start --user current --display {display_id} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n {}",
        adb_shell_quote(component)
    ))
}

const CORE_PROCESS_NAME: &str = "adesktop_core";
const CORE_LOG_PATH: &str = "/data/local/tmp/androiddesktop-core.log";

pub fn adb_core_grant_commands(package_name: &str) -> Result<String, String> {
    if !adb_valid_package(package_name) {
        return Err("invalid package name".to_string());
    }
    Ok([
        format!("appops set {package_name} GET_USAGE_STATS allow"),
        format!("pm grant {package_name} android.permission.WRITE_SECURE_SETTINGS"),
    ]
    .join("\n"))
}

pub fn adb_core_apk_path_commands(package_name: &str) -> Result<String, String> {
    if !adb_valid_package(package_name) {
        return Err("invalid package name".to_string());
    }
    Ok(format!(
        "pm path {package_name}\ncmd package path {package_name}"
    ))
}

pub fn adb_core_ordered_runtimes(app_process_paths: &str, abi_list: &str, zygote: &str) -> String {
    let prefer_64 = abi_list
        .split(',')
        .next()
        .unwrap_or_default()
        .contains("64")
        || zygote.contains("64");
    let mut runtimes = Vec::<String>::new();
    for path in app_process_paths
        .lines()
        .map(str::trim)
        .filter(|path| path.starts_with('/'))
    {
        if !runtimes.iter().any(|existing| existing == path) {
            runtimes.push(path.to_string());
        }
    }
    runtimes.sort_by_key(|path| {
        let name = path.rsplit('/').next().unwrap_or(path.as_str());
        let width_rank = if !name.ends_with("32") && !name.ends_with("64") {
            0
        } else if (prefer_64 && name.ends_with("64")) || (!prefer_64 && name.ends_with("32")) {
            1
        } else {
            2
        };
        (width_rank, path.clone())
    });
    runtimes.join("\n")
}
pub fn adb_core_detach_modes(has_setsid: bool, has_nohup: bool) -> String {
    let mut modes = Vec::with_capacity(3);
    if has_setsid {
        modes.push("setsid");
    }
    if has_nohup {
        modes.push("nohup");
    }
    modes.push("trap-hup");
    modes.join("\n")
}

pub fn adb_core_stop_command() -> &'static str {
    "for pid in $(pidof adesktop_core 2>/dev/null); do kill \"$pid\" 2>/dev/null || true; done; true"
}

pub fn adb_core_query_pids_command() -> &'static str {
    "pidof adesktop_core 2>/dev/null || true"
}

pub fn adb_core_start_command(
    runtime_path: &str,
    classpath: &str,
    detach_mode: &str,
    token_file: &str,
) -> Result<String, String> {
    if !runtime_path.starts_with('/') || classpath.is_empty() || !classpath.starts_with('/') {
        return Err("invalid runtime/classpath path".to_string());
    }
    if !matches!(detach_mode, "setsid" | "nohup" | "trap-hup") {
        return Err("invalid detach mode".to_string());
    }
    if token_file.is_empty() || !token_file.starts_with('/') {
        return Err("invalid core token file path".to_string());
    }
    let runtime = adb_shell_quote(runtime_path);
    let classpath = adb_shell_quote(classpath);
    let token_file = adb_shell_quote(token_file);
    let invocation = format!("{runtime} /system/bin --nice-name={CORE_PROCESS_NAME} io.github.androiddesktop.ShellCoreMain --token-file {token_file}");
    let env_prefix = format!("CLASSPATH={classpath} ANDROID_DATA=/data ANDROID_ROOT=/system");
    Ok(match detach_mode {
        "setsid" => format!("{env_prefix} setsid {invocation} >{CORE_LOG_PATH} 2>&1 </dev/null & echo $!"),
        "nohup" => format!("{env_prefix} nohup {invocation} >{CORE_LOG_PATH} 2>&1 </dev/null & echo $!"),
        _ => format!("(trap '' HUP; export CLASSPATH={classpath} ANDROID_DATA=/data ANDROID_ROOT=/system; {invocation} >{CORE_LOG_PATH} 2>&1 </dev/null) & echo $!"),
    })
}

pub fn adb_launcher_resolve_commands(package_name: &str) -> Result<String, String> {
    if !adb_valid_package(package_name) {
        return Err("invalid package name".to_string());
    }
    let package = adb_shell_quote(package_name);
    Ok(format!(
        "cmd package resolve-activity --brief --user current -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p {package}\npm resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {package}"
    ))
}

pub fn snap_window_target(
    bounds: WindowRect,
    parent_width: i32,
    parent_height: i32,
    threshold: i32,
) -> (i32, Option<WindowRect>) {
    let center_x = bounds.left + (bounds.right - bounds.left) / 2;
    if bounds.top <= threshold && center_x >= parent_width / 4 && center_x <= parent_width * 3 / 4 {
        return (
            SNAP_FULLSCREEN,
            Some(WindowRect {
                left: 0,
                top: 0,
                right: parent_width,
                bottom: parent_height,
            }),
        );
    }
    if bounds.left <= threshold {
        return (
            SNAP_LEFT,
            Some(WindowRect {
                left: 0,
                top: 0,
                right: parent_width / 2,
                bottom: parent_height,
            }),
        );
    }
    if bounds.right >= parent_width - threshold {
        return (
            SNAP_RIGHT,
            Some(WindowRect {
                left: parent_width / 2,
                top: 0,
                right: parent_width,
                bottom: parent_height,
            }),
        );
    }
    (SNAP_NONE, None)
}

const DEFAULT_MONET_SEED: i32 = 0xFF4E6478u32 as i32;
const MONET_BUCKET_COUNT: usize = 16 * 16 * 16;

/// Picks a stable wallpaper seed from sampled ARGB pixels.
///
/// Android owns bitmap sampling; Rust owns deterministic bucketing/scoring so the Kotlin layer
/// only forwards platform pixels and consumes one Material seed color.
pub fn monet_seed_from_pixels(pixels: &[i32]) -> i32 {
    let mut counts = [0u32; MONET_BUCKET_COUNT];
    let mut red_sums = [0u64; MONET_BUCKET_COUNT];
    let mut green_sums = [0u64; MONET_BUCKET_COUNT];
    let mut blue_sums = [0u64; MONET_BUCKET_COUNT];

    for &pixel in pixels {
        let argb = pixel as u32;
        let alpha = (argb >> 24) & 0xFF;
        if alpha < 0x80 {
            continue;
        }
        let red = (argb >> 16) & 0xFF;
        let green = (argb >> 8) & 0xFF;
        let blue = argb & 0xFF;
        let bucket = (((red >> 4) << 8) | ((green >> 4) << 4) | (blue >> 4)) as usize;
        counts[bucket] += 1;
        red_sums[bucket] += red as u64;
        green_sums[bucket] += green as u64;
        blue_sums[bucket] += blue as u64;
    }

    let mut best_bucket = None;
    let mut best_score = 0u64;
    for bucket in 0..MONET_BUCKET_COUNT {
        let count = counts[bucket] as u64;
        if count == 0 {
            continue;
        }
        let red = red_sums[bucket] / count;
        let green = green_sums[bucket] / count;
        let blue = blue_sums[bucket] / count;
        let max_channel = red.max(green).max(blue);
        let min_channel = red.min(green).min(blue);
        let chroma = max_channel - min_channel;
        let luminance = (red * 2126 + green * 7152 + blue * 722) / 10_000;
        let center_distance = (luminance as i64 - 128).unsigned_abs().min(127);

        let brightness_balance = 255 - center_distance;
        let score = count * (256 + chroma * 3) * brightness_balance;
        if score > best_score {
            best_score = score;
            best_bucket = Some(bucket);
        }
    }

    let Some(bucket) = best_bucket else {
        return DEFAULT_MONET_SEED;
    };
    let count = counts[bucket] as u64;
    let red = (red_sums[bucket] / count) as u32;
    let green = (green_sums[bucket] / count) as u32;
    let blue = (blue_sums[bucket] / count) as u32;
    (0xFF00_0000u32 | (red << 16) | (green << 8) | blue) as i32
}
const DOCK_GENIE_GRID_CROSS: usize = 12;
const DOCK_GENIE_GRID_MAIN: usize = 48;
const DOCK_GENIE_STAGGER: f32 = 0.50;
const DOCK_GENIE_WIDTH_BULGE: f32 = 0.35;
const DOCK_GENIE_SHAPE_END: f32 = 0.66;
const DOCK_GENIE_DESCEND_START: f32 = 0.0;
const DOCK_MINIMIZE_SUCK_PINCH: f32 = 0.35;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FloatRect {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

impl FloatRect {
    fn width(self) -> f32 {
        (self.right - self.left).abs()
    }

    fn height(self) -> f32 {
        (self.bottom - self.top).abs()
    }

    fn center_x(self) -> f32 {
        (self.left + self.right) * 0.5
    }

    fn center_y(self) -> f32 {
        (self.top + self.bottom) * 0.5
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DockGenieDirection {
    Bottom,
    Top,
    Right,
    Left,
}

/// Returns a high-resolution rubber-sheet mesh for a macOS/MyDockFinder-style Genie transition.
///
/// The Dock-facing rows lead, trailing rows lag, and each row independently pinches, bulges, and
/// travels toward the icon. The model follows the phase structure used by Dockable's open-source
/// Genie animator while preserving a real target rectangle so minimize and restore are exact reverses.
pub fn dock_genie_mesh_dimensions(source: FloatRect, target: FloatRect) -> (usize, usize) {
    match dock_genie_direction(source, target) {
        DockGenieDirection::Bottom | DockGenieDirection::Top => {
            (DOCK_GENIE_GRID_CROSS, DOCK_GENIE_GRID_MAIN)
        }
        DockGenieDirection::Right | DockGenieDirection::Left => {
            (DOCK_GENIE_GRID_MAIN, DOCK_GENIE_GRID_CROSS)
        }
    }
}

pub fn dock_genie_mesh(source: FloatRect, target: FloatRect, raw_progress: f32) -> Vec<f32> {
    let direction = dock_genie_direction(source, target);
    let (columns, rows) = dock_genie_mesh_dimensions(source, target);
    if raw_progress <= 0.0 {
        return rectangular_mesh(source, columns, rows);
    }
    if raw_progress >= 1.0 {
        return rectangular_mesh(target, columns, rows);
    }

    let progress = raw_progress.clamp(0.0, 1.0);
    let vertical = matches!(
        direction,
        DockGenieDirection::Bottom | DockGenieDirection::Top
    );
    let source_cross_center = if vertical {
        source.center_x()
    } else {
        source.center_y()
    };
    let target_cross_center = if vertical {
        target.center_x()
    } else {
        target.center_y()
    };
    let source_cross_size = if vertical {
        source.width()
    } else {
        source.height()
    };
    let target_cross_size = if vertical {
        target.width()
    } else {
        target.height()
    };

    let mut vertices = Vec::with_capacity((columns + 1) * (rows + 1) * 2);
    for row in 0..=rows {
        let v = row as f32 / rows as f32;
        for column in 0..=columns {
            let u = column as f32 / columns as f32;
            let (main_norm, cross_norm) = match direction {
                DockGenieDirection::Bottom => (v, u),
                DockGenieDirection::Top => (1.0 - v, u),
                DockGenieDirection::Right => (u, v),
                DockGenieDirection::Left => (1.0 - u, v),
            };
            let trailing_lag = 1.0 - main_norm;
            let local_progress = (progress * (1.0 + DOCK_GENIE_STAGGER)
                - trailing_lag * DOCK_GENIE_STAGGER)
                .clamp(0.0, 1.0);
            let shape_progress =
                smoothstep01((local_progress / DOCK_GENIE_SHAPE_END).clamp(0.0, 1.0));
            let travel_progress = smoothstep01(
                ((local_progress - DOCK_GENIE_DESCEND_START) / (1.0 - DOCK_GENIE_DESCEND_START))
                    .clamp(0.0, 1.0),
            );

            let base_cross_size = lerp_f32(source_cross_size, target_cross_size, shape_progress);
            let bulge = DOCK_GENIE_WIDTH_BULGE
                * source_cross_size
                * (std::f32::consts::PI * shape_progress).sin();
            let cross_size = (base_cross_size + bulge).max(target_cross_size);
            let cross_center = lerp_f32(source_cross_center, target_cross_center, shape_progress);
            let cross = cross_center + (cross_norm - 0.5) * cross_size;

            let (source_main, target_main) = if vertical {
                (
                    lerp_f32(source.top, source.bottom, v),
                    lerp_f32(target.top, target.bottom, v),
                )
            } else {
                (
                    lerp_f32(source.left, source.right, u),
                    lerp_f32(target.left, target.right, u),
                )
            };
            let main = lerp_f32(source_main, target_main, travel_progress);

            if vertical {
                vertices.push(cross);
                vertices.push(main);
            } else {
                vertices.push(main);
                vertices.push(cross);
            }
        }
    }
    vertices
}

/// MyDockFinder 最小化窗口特效：0 = 神奇效果（Genie），1 = 缩放效果，2 = 吮吸效果。
pub const DOCK_MINIMIZE_EFFECT_GENIE: i32 = 0;
pub const DOCK_MINIMIZE_EFFECT_SCALE: i32 = 1;
pub const DOCK_MINIMIZE_EFFECT_SUCK: i32 = 2;

/// Dispatches the minimize/restore mesh for the configured effect.
///
/// Every effect returns the same `(columns + 1) * (rows + 1) * 2` vertex layout and is an exact
/// geometric reverse at `progress = 0` (source rectangle) and `progress = 1` (target rectangle),
/// which keeps minimize and restore symmetric for all three effects.
pub fn dock_minimize_mesh(
    source: FloatRect,
    target: FloatRect,
    raw_progress: f32,
    effect: i32,
) -> Vec<f32> {
    let (columns, rows) = dock_genie_mesh_dimensions(source, target);
    let progress = raw_progress.clamp(0.0, 1.0);
    if progress <= 0.0 {
        return rectangular_mesh(source, columns, rows);
    }
    if progress >= 1.0 {
        return rectangular_mesh(target, columns, rows);
    }
    match effect {
        DOCK_MINIMIZE_EFFECT_SCALE => {
            dock_minimize_scale_mesh(source, target, columns, rows, progress)
        }
        DOCK_MINIMIZE_EFFECT_SUCK => {
            dock_minimize_suck_mesh(source, target, columns, rows, progress)
        }
        _ => dock_genie_mesh(source, target, progress),
    }
}

/// 缩放效果：整块窗口作为刚体均匀缩放到目标矩形，没有逐行滞后，也没有宽度鼓包。
fn dock_minimize_scale_mesh(
    source: FloatRect,
    target: FloatRect,
    columns: usize,
    rows: usize,
    progress: f32,
) -> Vec<f32> {
    let p = smoothstep01(progress);
    let mut vertices = Vec::with_capacity((columns + 1) * (rows + 1) * 2);
    for row in 0..=rows {
        let v = row as f32 / rows as f32;
        for column in 0..=columns {
            let u = column as f32 / columns as f32;
            let source_x = lerp_f32(source.left, source.right, u);
            let source_y = lerp_f32(source.top, source.bottom, v);
            let target_x = lerp_f32(target.left, target.right, u);
            let target_y = lerp_f32(target.top, target.bottom, v);
            vertices.push(lerp_f32(source_x, target_x, p));
            vertices.push(lerp_f32(source_y, target_y, p));
        }
    }
    vertices
}

/// 吮吸效果：面向 Dock 的边先被吸走，远端滞后，横轴在中途收缩到目标宽度的 65% 再回弹。
fn dock_minimize_suck_mesh(
    source: FloatRect,
    target: FloatRect,
    columns: usize,
    rows: usize,
    progress: f32,
) -> Vec<f32> {
    let direction = dock_genie_direction(source, target);
    let vertical = matches!(
        direction,
        DockGenieDirection::Bottom | DockGenieDirection::Top
    );
    let source_cross_center = if vertical {
        source.center_x()
    } else {
        source.center_y()
    };
    let target_cross_center = if vertical {
        target.center_x()
    } else {
        target.center_y()
    };
    let source_cross_size = if vertical {
        source.width()
    } else {
        source.height()
    };
    let target_cross_size = if vertical {
        target.width()
    } else {
        target.height()
    };

    let mut vertices = Vec::with_capacity((columns + 1) * (rows + 1) * 2);
    for row in 0..=rows {
        let v = row as f32 / rows as f32;
        for column in 0..=columns {
            let u = column as f32 / columns as f32;
            let (main_norm, cross_norm) = match direction {
                DockGenieDirection::Bottom => (v, u),
                DockGenieDirection::Top => (1.0 - v, u),
                DockGenieDirection::Right => (u, v),
                DockGenieDirection::Left => (1.0 - u, v),
            };
            let trailing_lag = 1.0 - main_norm;
            let local = (progress * (1.0 + DOCK_GENIE_STAGGER) - trailing_lag * DOCK_GENIE_STAGGER)
                .clamp(0.0, 1.0);
            let travel = local * local;
            let pinch = 1.0 - DOCK_MINIMIZE_SUCK_PINCH * (std::f32::consts::PI * local).sin();
            let cross_size =
                (lerp_f32(source_cross_size, target_cross_size, travel) * pinch).max(0.0);
            let cross_center = lerp_f32(source_cross_center, target_cross_center, travel);
            let cross = cross_center + (cross_norm - 0.5) * cross_size;

            let (source_main, target_main) = if vertical {
                (
                    lerp_f32(source.top, source.bottom, v),
                    lerp_f32(target.top, target.bottom, v),
                )
            } else {
                (
                    lerp_f32(source.left, source.right, u),
                    lerp_f32(target.left, target.right, u),
                )
            };
            let main = lerp_f32(source_main, target_main, travel);

            if vertical {
                vertices.push(cross);
                vertices.push(main);
            } else {
                vertices.push(main);
                vertices.push(cross);
            }
        }
    }
    vertices
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DockInteractionSpec {
    pub style: i32,
    pub max_scale_percent: i32,
    pub radius_percent: i32,
    pub lift_percent: i32,
    pub glow_percent: i32,
}

/// Returns [scale, main-axis offset, edge lift, glow alpha] tuples for Dock hover interaction.
/// Rust owns the continuous neighborhood falloff and cumulative reflow so enlarged icons never overlap;
/// Android only applies the returned transforms and visual alpha.
pub fn dock_interaction_layout(
    count: usize,
    pointer_cell: f32,
    cell_size_px: f32,
    spec: DockInteractionSpec,
) -> Result<Vec<f32>, String> {
    let DockInteractionSpec {
        style,
        max_scale_percent,
        radius_percent,
        lift_percent,
        glow_percent,
    } = spec;
    if !cell_size_px.is_finite() || cell_size_px <= 0.0 || !pointer_cell.is_finite() {
        return Err("dock interaction geometry must be finite and positive".to_string());
    }
    if count == 0 {
        return Ok(Vec::new());
    }

    let (lift_profile, glow_profile) = match style {
        0 => (1.0, 0.65),
        1 => (1.15, 1.0),
        2 => (0.0, 0.0),
        3 => (0.55, 1.0),
        4 => return Ok((0..count).flat_map(|_| [1.0, 0.0, 0.0, 0.0]).collect()),
        _ => return Err(format!("unknown dock hover style id: {style}")),
    };

    let pointer = pointer_cell.clamp(0.0, count as f32);
    let max_scale = (max_scale_percent.clamp(100, 240) as f32 / 100.0).max(1.0);
    let radius_cells = (radius_percent.clamp(100, 500) as f32 / 100.0).max(1.0);
    let lift_px = cell_size_px * lift_percent.clamp(0, 60) as f32 / 100.0 * lift_profile;
    let glow_strength = glow_percent.clamp(0, 100) as f32 / 100.0 * glow_profile;

    let mut weights = Vec::with_capacity(count);
    let mut scales = Vec::with_capacity(count);
    for index in 0..count {
        let center = index as f32 + 0.5;
        let distance_cells = (center - pointer).abs();
        let weight = if distance_cells >= radius_cells {
            0.0
        } else {
            0.5 * (1.0 + (std::f32::consts::PI * distance_cells / radius_cells).cos())
        };
        weights.push(weight);
        scales.push(1.0 + (max_scale - 1.0) * weight);
    }

    let base_total = count as f32 * cell_size_px;
    let grown_total: f32 = scales.iter().map(|scale| scale * cell_size_px).sum();
    let mut cursor = (base_total - grown_total) * 0.5;
    let mut result = Vec::with_capacity(count * 4);
    for (index, scale) in scales.into_iter().enumerate() {
        let width = scale * cell_size_px;
        let center = cursor + width * 0.5;
        let base_center = (index as f32 + 0.5) * cell_size_px;
        let weight = weights[index];
        result.push(scale);
        result.push(center - base_center);
        result.push(lift_px * weight.powf(1.25));
        result.push((glow_strength * weight.powf(0.72)).clamp(0.0, 1.0));
        cursor += width;
    }
    Ok(result)
}

/// Returns [item_size_px, icon_size_px, icon_scaled_size_px, icon_spacing_px] for one Dock item.
///
/// `dock_height_dp` is the adaptive metrics value; the stored icon size acts as an upper bound so a
/// user-picked value never overflows the Dock surface and defaults keep the historical 0.78 ratio.
pub fn dock_metric_layout(
    dock_height_dp: i32,
    icon_size_dp: i32,
    icon_scaled_size_dp: i32,
    icon_spacing_dp: i32,
    density: f32,
) -> Result<[f32; 4], String> {
    if !density.is_finite() || density <= 0.0 {
        return Err("dock metric density must be finite and positive".to_string());
    }
    let dock_height_dp = dock_height_dp.clamp(36, 120);
    let icon_size_dp = icon_size_dp.clamp(24, 96).min(dock_height_dp - 4).max(24);
    let icon_scaled_size_dp = icon_scaled_size_dp.clamp(48, 180).max(icon_size_dp);
    let icon_spacing_dp = icon_spacing_dp.clamp(0, 48);
    Ok([
        (dock_height_dp + icon_spacing_dp) as f32 * density,
        icon_size_dp as f32 * density,
        icon_scaled_size_dp as f32 * density,
        icon_spacing_dp as f32 * density,
    ])
}

/// Returns [reflection_height_px, reflection_alpha] for the mirrored icon image below a Dock item.
///
/// A strength of zero removes the reflection entirely, so Android can skip the extra draw pass.
pub fn dock_reflection_layout(icon_size_px: f32, strength_percent: i32, gap_px: f32) -> [f32; 2] {
    let strength = strength_percent.clamp(0, 90) as f32 / 100.0;
    if strength <= 0.0 || !icon_size_px.is_finite() || icon_size_px <= 0.0 {
        return [0.0, 0.0];
    }
    let gap = if gap_px.is_finite() {
        gap_px.max(0.0)
    } else {
        0.0
    };
    [
        icon_size_px * strength + gap,
        (strength * 0.92).clamp(0.0, 1.0),
    ]
}

/// Returns [width_px, height_px, corner_radius_px] for one window preview card.
pub fn dock_preview_size(
    width_dp: i32,
    height_dp: i32,
    radius_dp: i32,
    density: f32,
) -> Result<[f32; 3], String> {
    if !density.is_finite() || density <= 0.0 {
        return Err("dock preview density must be finite and positive".to_string());
    }
    let width_dp = width_dp.clamp(96, 320);
    let height_dp = height_dp.clamp(64, 240);
    let radius_dp = radius_dp.clamp(0, 28).min(height_dp / 2);
    Ok([
        width_dp as f32 * density,
        height_dp as f32 * density,
        radius_dp as f32 * density,
    ])
}

/// Returns a packed fraction pair for the minimized-window motion.
///
/// The low word holds `speed_percent` (25..=300) and the high word holds `frame_wait` (0..=6).
pub fn dock_minimize_profile(speed_percent: i32, frame_wait: i32, shift_held: bool) -> i64 {
    let mut speed = speed_percent.clamp(25, 300);
    if shift_held {
        speed = (speed / 3).max(10);
    }
    let frame_wait = frame_wait.clamp(0, 6);
    i64::from(speed) | (i64::from(frame_wait) << 32)
}

fn rectangular_mesh(rect: FloatRect, columns: usize, rows: usize) -> Vec<f32> {
    let mut vertices = Vec::with_capacity((columns + 1) * (rows + 1) * 2);
    for row in 0..=rows {
        let v = row as f32 / rows as f32;
        for column in 0..=columns {
            let u = column as f32 / columns as f32;
            vertices.push(lerp_f32(rect.left, rect.right, u));
            vertices.push(lerp_f32(rect.top, rect.bottom, v));
        }
    }
    vertices
}

fn dock_genie_direction(source: FloatRect, target: FloatRect) -> DockGenieDirection {
    let x = target.center_x();
    let y = target.center_y();
    if y >= source.bottom {
        return DockGenieDirection::Bottom;
    }
    if y <= source.top {
        return DockGenieDirection::Top;
    }
    if x >= source.right {
        return DockGenieDirection::Right;
    }
    if x <= source.left {
        return DockGenieDirection::Left;
    }

    let candidates = [
        (DockGenieDirection::Bottom, source.bottom - y),
        (DockGenieDirection::Top, y - source.top),
        (DockGenieDirection::Right, source.right - x),
        (DockGenieDirection::Left, x - source.left),
    ];
    candidates
        .into_iter()
        .min_by(|left, right| left.1.total_cmp(&right.1))
        .map(|candidate| candidate.0)
        .expect("dock genie direction candidates are non-empty")
}

fn smoothstep01(value: f32) -> f32 {
    let t = value.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn lerp_f32(start: f32, end: f32, fraction: f32) -> f32 {
    start + (end - start) * fraction
}

fn jni_float_array(env: &mut JNIEnv, values: &[f32], label: &str) -> jfloatArray {
    let array: JFloatArray = match env.new_float_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("{label} result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_float_array_region(&array, 0, values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("{label} result write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

fn jni_int_array(env: &mut JNIEnv, values: &[jint], label: &str) -> jintArray {
    let array: JIntArray = match env.new_int_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("{label} allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("{label} write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

fn jni_long_array(env: &mut JNIEnv, values: &[jlong], label: &str) -> jlongArray {
    let array: JLongArray = match env.new_long_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("{label} allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_long_array_region(&array, 0, values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("{label} write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

fn jni_string_arg(env: &mut JNIEnv, value: &JString, label: &str) -> Result<String, String> {
    env.get_string(value)
        .map(Into::into)
        .map_err(|error| format!("{label} JNI read failed: {error}"))
}

fn jni_string_result(env: &mut JNIEnv, value: String, label: &str) -> jstring {
    match env.new_string(value) {
        Ok(value) => value.into_raw(),
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("{label} JNI response allocation failed: {error}"),
            );
            std::ptr::null_mut()
        }
    }
}

fn jni_command_result(env: &mut JNIEnv, result: Result<String, String>, label: &str) -> jstring {
    match result {
        Ok(value) => jni_string_result(env, value, label),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

fn jni_string_array_result(
    env: &mut JNIEnv,
    result: Result<Vec<String>, String>,
    label: &str,
) -> jobjectArray {
    let values = match result {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let string_class = match env.find_class("java/lang/String") {
        Ok(class) => class,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("{label} String class lookup failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    let array: JObjectArray =
        match env.new_object_array(values.len() as i32, string_class, JObject::null()) {
            Ok(array) => array,
            Err(error) => {
                let _ = env.throw_new(
                    "java/lang/IllegalStateException",
                    format!("{label} allocation failed: {error}"),
                );
                return std::ptr::null_mut();
            }
        };
    for (index, value) in values.into_iter().enumerate() {
        let value = match env.new_string(value) {
            Ok(value) => value,
            Err(error) => {
                let _ = env.throw_new(
                    "java/lang/IllegalStateException",
                    format!("{label} string allocation failed: {error}"),
                );
                return std::ptr::null_mut();
            }
        };
        if let Err(error) = env.set_object_array_element(&array, index as i32, value) {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("{label} write failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    }
    array.into_raw()
}

fn jni_string_array_arg(
    env: &mut JNIEnv,
    array: &JObjectArray,
    label: &str,
) -> Result<Vec<String>, String> {
    let length = env
        .get_array_length(array)
        .map_err(|error| format!("{label} length read failed: {error}"))?;
    let mut values = Vec::with_capacity(length.max(0) as usize);
    for index in 0..length {
        let value = env
            .get_object_array_element(array, index)
            .map_err(|error| format!("{label} element {index} read failed: {error}"))?;
        let value = JString::from(value);
        values.push(
            env.get_string(&value)
                .map(Into::into)
                .map_err(|error| format!("{label} element {index} string read failed: {error}"))?,
        );
    }
    Ok(values)
}

fn jni_bool(value: bool) -> jboolean {
    if value {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockGenieMeshDimensions(
    _env: JNIEnv,
    _class: JClass,
    source_left: jfloat,
    source_top: jfloat,
    source_right: jfloat,
    source_bottom: jfloat,
    target_left: jfloat,
    target_top: jfloat,
    target_right: jfloat,
    target_bottom: jfloat,
) -> jlong {
    let (columns, rows) = dock_genie_mesh_dimensions(
        FloatRect {
            left: source_left,
            top: source_top,
            right: source_right,
            bottom: source_bottom,
        },
        FloatRect {
            left: target_left,
            top: target_top,
            right: target_right,
            bottom: target_bottom,
        },
    );
    ((columns as i64) << 32 | rows as i64) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockGenieMeshVertices(
    mut env: JNIEnv,
    _class: JClass,
    source_left: jfloat,
    source_top: jfloat,
    source_right: jfloat,
    source_bottom: jfloat,
    target_left: jfloat,
    target_top: jfloat,
    target_right: jfloat,
    target_bottom: jfloat,
    progress: jfloat,
) -> jfloatArray {
    let vertices = dock_genie_mesh(
        FloatRect {
            left: source_left,
            top: source_top,
            right: source_right,
            bottom: source_bottom,
        },
        FloatRect {
            left: target_left,
            top: target_top,
            right: target_right,
            bottom: target_bottom,
        },
        progress,
    );
    jni_float_array(&mut env, &vertices, "dock genie")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockMinimizeMeshVertices(
    mut env: JNIEnv,
    _class: JClass,
    source_left: jfloat,
    source_top: jfloat,
    source_right: jfloat,
    source_bottom: jfloat,
    target_left: jfloat,
    target_top: jfloat,
    target_right: jfloat,
    target_bottom: jfloat,
    progress: jfloat,
    effect: jint,
) -> jfloatArray {
    let vertices = dock_minimize_mesh(
        FloatRect {
            left: source_left,
            top: source_top,
            right: source_right,
            bottom: source_bottom,
        },
        FloatRect {
            left: target_left,
            top: target_top,
            right: target_right,
            bottom: target_bottom,
        },
        progress,
        effect,
    );
    jni_float_array(&mut env, &vertices, "dock minimize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockMetricLayout(
    mut env: JNIEnv,
    _class: JClass,
    dock_height_dp: jint,
    icon_size_dp: jint,
    icon_scaled_size_dp: jint,
    icon_spacing_dp: jint,
    density: jfloat,
) -> jfloatArray {
    let values = match dock_metric_layout(
        dock_height_dp,
        icon_size_dp,
        icon_scaled_size_dp,
        icon_spacing_dp,
        density,
    ) {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_float_array(&mut env, &values, "dock metric")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockReflectionLayout(
    mut env: JNIEnv,
    _class: JClass,
    icon_size_px: jfloat,
    strength_percent: jint,
    gap_px: jfloat,
) -> jfloatArray {
    let values = dock_reflection_layout(icon_size_px, strength_percent, gap_px);
    jni_float_array(&mut env, &values, "dock reflection")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockPreviewSize(
    mut env: JNIEnv,
    _class: JClass,
    width_dp: jint,
    height_dp: jint,
    radius_dp: jint,
    density: jfloat,
) -> jfloatArray {
    let values = match dock_preview_size(width_dp, height_dp, radius_dp, density) {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_float_array(&mut env, &values, "dock preview")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockMinimizeProfile(
    _env: JNIEnv,
    _class: JClass,
    speed_percent: jint,
    frame_wait: jint,
    shift_held: jboolean,
) -> jlong {
    dock_minimize_profile(speed_percent, frame_wait, shift_held != 0)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockInteractionLayout(
    mut env: JNIEnv,
    _class: JClass,
    count: jint,
    pointer_cell: jfloat,
    cell_size_px: jfloat,
    style: jint,
    max_scale_percent: jint,
    radius_percent: jint,
    lift_percent: jint,
    glow_percent: jint,
) -> jfloatArray {
    let values = match dock_interaction_layout(
        count.max(0) as usize,
        pointer_cell,
        cell_size_px,
        DockInteractionSpec {
            style,
            max_scale_percent,
            radius_percent,
            lift_percent,
            glow_percent,
        },
    ) {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_float_array(&mut env, &values, "dock interaction")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_ruleLayout(
    mut env: JNIEnv,
    _class: JClass,
    requested_widths: JIntArray,
    focus_index: jint,
    workspace_width: jint,
    workspace_height: jint,
    gap: jint,
) -> jintArray {
    let len = match env.get_array_length(&requested_widths) {
        Ok(len) => len.max(0) as usize,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                format!("rule layout width array length failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    let mut requested = vec![0_i32; len];
    if let Err(error) = env.get_int_array_region(&requested_widths, 0, &mut requested) {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            format!("rule layout width array read failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    let rects = rule_layout(
        &requested,
        focus_index.max(0) as usize,
        workspace_width,
        workspace_height,
        gap,
    );
    let mut packed = Vec::<jint>::with_capacity(rects.len() * 4);
    for rect in rects {
        packed.extend_from_slice(&[rect.left, rect.top, rect.right, rect.bottom]);
    }
    let array: JIntArray = match env.new_int_array(packed.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("rule layout result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &packed) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("rule layout result write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}
#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_pageCount(
    _env: JNIEnv,
    _class: JClass,
    total: jint,
    rows: jint,
    columns: jint,
) -> jint {
    page_count(
        total.max(0) as usize,
        rows.max(0) as usize,
        columns.max(0) as usize,
    ) as jint
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_pageRange(
    _env: JNIEnv,
    _class: JClass,
    total: jint,
    rows: jint,
    columns: jint,
    page: jint,
) -> jlong {
    let (start, end) = page_range(
        total.max(0) as usize,
        rows.max(0) as usize,
        columns.max(0) as usize,
        page.max(0) as usize,
    );
    ((start as i64) << 32 | end as i64) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemsTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    id: JString,
    title: JString,
    package_name: JString,
    user_id: jint,
    file_path: JString,
    parent_folder_id: JString,
    value0: jint,
    value1: jint,
    value2: jint,
    value3: jint,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "desktop item state")?;
        let id = jni_string_arg(&mut env, &id, "desktop item id")?;
        let title = jni_string_arg(&mut env, &title, "desktop item title")?;
        let package_name = jni_string_arg(&mut env, &package_name, "desktop item package")?;
        let file_path = jni_string_arg(&mut env, &file_path, "desktop item file path")?;
        let parent_folder_id = jni_string_arg(&mut env, &parent_folder_id, "desktop item parent")?;
        desktop_items_transition(DesktopItemsTransition {
            state_json: &state_json,
            action,
            id: &id,
            title: &title,
            package_name: &package_name,
            user_id,
            file_path: &file_path,
            parent_folder_id: &parent_folder_id,
            values: [value0, value1, value2, value3],
        })
    })();
    jni_command_result(&mut env, result, "desktop item transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemIds(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_ids(&state));
    jni_string_array_result(&mut env, result, "desktop item ids")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemTitles(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_titles(&state));
    jni_string_array_result(&mut env, result, "desktop item titles")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemPackages(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_packages(&state));
    jni_string_array_result(&mut env, result, "desktop item packages")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemFilePaths(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_file_paths(&state));
    jni_string_array_result(&mut env, result, "desktop item file paths")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemParents(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_parents(&state));
    jni_string_array_result(&mut env, result, "desktop item parents")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemData(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jintArray {
    let values = match jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_data(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_int_array(&mut env, &values, "desktop item data")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetsNormalize(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "desktop widget state")
        .and_then(|state| desktop_widgets_normalize(&state));
    jni_command_result(&mut env, result, "desktop widget normalize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetIds(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jlongArray {
    let values = match jni_string_arg(&mut env, &state_json, "desktop widget state")
        .and_then(|state| desktop_widget_ids(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let array: JLongArray = match env.new_long_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("desktop widget ids allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_long_array_region(&array, 0, &values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("desktop widget ids write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetData(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jintArray {
    let values = match jni_string_arg(&mut env, &state_json, "desktop widget state")
        .and_then(|state| desktop_widget_data(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let array: JIntArray = match env.new_int_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("desktop widget data allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("desktop widget data write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetsTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    id: jlong,
    widget_type: jint,
    value0: jint,
    value1: jint,
    value2: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "desktop widget state").and_then(|state| {
        desktop_widgets_transition(&state, action, id, widget_type, value0, value1, value2)
    });
    jni_command_result(&mut env, result, "desktop widget transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetClampPosition(
    mut env: JNIEnv,
    _class: JClass,
    left: jint,
    top: jint,
    host_width: jint,
    host_height: jint,
    widget_width: jint,
    widget_height: jint,
) -> jintArray {
    let (left, top) = match desktop_widget_clamp_position(
        left,
        top,
        host_width,
        host_height,
        widget_width,
        widget_height,
    ) {
        Ok(position) => position,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let array: JIntArray = match env.new_int_array(2) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("desktop widget clamp result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &[left, top]) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("desktop widget clamp result write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_appWidgetsNormalize(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "app widget state")
        .and_then(|state| app_widgets_normalize(&state));
    jni_command_result(&mut env, result, "app widget normalize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_appWidgetsTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    command_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "app widget state").and_then(|state| {
        jni_string_arg(&mut env, &command_json, "app widget command")
            .and_then(|command| app_widgets_transition(&state, &command))
    });
    jni_command_result(&mut env, result, "app widget transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    identity: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "workbench state")?;
        let identity = jni_string_arg(&mut env, &identity, "workbench identity")?;
        workbench_transition(&state_json, action, &identity)
    })();
    jni_command_result(&mut env, result, "workbench transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchIdentitiesNative(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "workbench state")
        .and_then(|state| workbench_identities(&state));
    jni_command_result(&mut env, result, "workbench identities")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchSelectedIdentityNative(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "workbench state")
        .and_then(|state| workbench_selected_identity(&state));
    jni_command_result(&mut env, result, "workbench selected identity")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemsMigrateV1(
    mut env: JNIEnv,
    _class: JClass,
    old_json: JString,
    current_user_id: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &old_json, "desktop items migration")
        .and_then(|old_json| desktop_items_migrate_v1(&old_json, current_user_id));
    jni_command_result(&mut env, result, "desktop items migration")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchMigrateV1(
    mut env: JNIEnv,
    _class: JClass,
    old_json: JString,
    current_user_id: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &old_json, "workbench migration")
        .and_then(|old_json| workbench_migrate_v1(&old_json, current_user_id));
    jni_command_result(&mut env, result, "workbench migration")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineCount(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    browser_search_engine_count() as jint
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineTitleNative(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
) -> jstring {
    jni_command_result(
        &mut env,
        browser_search_engine_spec(engine_id).map(|spec| spec.title.to_string()),
        "browser search engine title",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineShortLabelNative(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
) -> jstring {
    jni_command_result(
        &mut env,
        browser_search_engine_spec(engine_id).map(|spec| spec.short_label.to_string()),
        "browser search engine short label",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineHomeHintNative(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
) -> jstring {
    jni_command_result(
        &mut env,
        browser_search_engine_spec(engine_id).map(|spec| spec.home_hint.to_string()),
        "browser search engine home hint",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserResolveInput(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
    input: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &input, "browser input")
        .and_then(|input| browser_resolve_input(engine_id, &input));
    jni_command_result(&mut env, result, "browser resolve input")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    url: JString,
    title: JString,
    timestamp: jlong,
    old_url: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "browser library state")?;
        let url = jni_string_arg(&mut env, &url, "browser library url")?;
        let title = jni_string_arg(&mut env, &title, "browser library title")?;
        let old_url = jni_string_arg(&mut env, &old_url, "browser library old url")?;
        browser_library_transition(BrowserLibraryTransition {
            state_json: &state_json,
            action,
            url: &url,
            title: &title,
            timestamp,
            old_url: &old_url,
        })
    })();
    jni_command_result(&mut env, result, "browser library transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryEntries(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    collection: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "browser library state")
        .and_then(|state_json| browser_library_entries(&state_json, collection));
    jni_command_result(&mut env, result, "browser library entries")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryQuery(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    collection: jint,
    query: JString,
    offset: jint,
    limit: jint,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "browser library state")?;
        let query = jni_string_arg(&mut env, &query, "browser library query")?;
        browser_library_query(&state_json, collection, &query, offset, limit)
    })();
    jni_command_result(&mut env, result, "browser library query")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryNormalizeUrl(
    mut env: JNIEnv,
    _class: JClass,
    url: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &url, "browser library url")
        .and_then(|url| browser_library_normalize_url(&url));
    jni_command_result(&mut env, result, "browser library normalize url")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryEmptyState(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        browser_library_empty_state(),
        "browser library empty state",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowRouteStorageV1ToCurrentId(
    mut env: JNIEnv,
    _class: JClass,
    stored: JString,
) -> jint {
    let result = jni_string_arg(&mut env, &stored, "persisted window route")
        .and_then(|stored| window_route_storage_v1_to_current_id(&stored));
    match result {
        Ok(route) => route,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowRouteLabelNative(
    mut env: JNIEnv,
    _class: JClass,
    route: jint,
) -> jstring {
    match window_route_label(route) {
        Ok(label) => jni_string_result(&mut env, label.to_string(), "window route label"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowRouteSummaryNative(
    mut env: JNIEnv,
    _class: JClass,
    route: jint,
) -> jstring {
    match window_route_summary(route) {
        Ok(summary) => jni_string_result(&mut env, summary.to_string(), "window route summary"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegeChannelPlan(
    mut env: JNIEnv,
    _class: JClass,
    channel: jint,
) -> jintArray {
    match privilege_channel_plan(channel) {
        Ok(plan) => jni_int_array(&mut env, &plan, "privilege channel plan"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegeChannelLabelNative(
    mut env: JNIEnv,
    _class: JClass,
    channel: jint,
) -> jstring {
    match privilege_channel_label(channel) {
        Ok(label) => jni_string_result(&mut env, label.to_string(), "privilege channel label"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegeChannelSummaryNative(
    mut env: JNIEnv,
    _class: JClass,
    channel: jint,
) -> jstring {
    match privilege_channel_summary(channel) {
        Ok(summary) => {
            jni_string_result(&mut env, summary.to_string(), "privilege channel summary")
        }
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_coreReadinessReadyNative(
    _env: JNIEnv,
    _class: JClass,
    wireless_debug_connected: jboolean,
    privileged_transport_ready: jboolean,
    display_session_ready: jboolean,
    input_bridge_ready: jboolean,
    target_task_attached: jboolean,
) -> jboolean {
    if core_readiness_ready(
        wireless_debug_connected != JNI_FALSE,
        privileged_transport_ready != JNI_FALSE,
        display_session_ready != JNI_FALSE,
        input_bridge_ready != JNI_FALSE,
        target_task_attached != JNI_FALSE,
    ) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_coreReadinessReportNative(
    mut env: JNIEnv,
    _class: JClass,
    wireless_debug_connected: jboolean,
    privileged_transport_ready: jboolean,
    display_session_ready: jboolean,
    input_bridge_ready: jboolean,
    target_task_attached: jboolean,
) -> jstring {
    jni_string_result(
        &mut env,
        core_readiness_report(
            wireless_debug_connected != JNI_FALSE,
            privileged_transport_ready != JNI_FALSE,
            display_session_ready != JNI_FALSE,
            input_bridge_ready != JNI_FALSE,
            target_task_attached != JNI_FALSE,
        ),
        "core readiness report",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerPrincipleNative(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        container_principle().to_string(),
        "container principle",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerSessionBlueprintNative(
    mut env: JNIEnv,
    _class: JClass,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    requested_density_dpi: jint,
) -> jstring {
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        container_session_blueprint(
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
            requested_density_dpi,
        ),
        "container session blueprint",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerCoreLaunchScriptNative(
    mut env: JNIEnv,
    _class: JClass,
    host_package: JString,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
) -> jstring {
    let host_package = match jni_string_arg(&mut env, &host_package, "host package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        container_core_launch_script(
            &host_package,
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
        ),
        "container core launch script",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerWirelessDebugCommandsNative(
    mut env: JNIEnv,
    _class: JClass,
    host_package: JString,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    display_id: jint,
) -> jstring {
    let host_package = match jni_string_arg(&mut env, &host_package, "host package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        container_wireless_debug_commands(
            &host_package,
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
            display_id,
        ),
        "wireless debug command plan",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegedCommandExplainNative(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        privileged_command_explain().to_string(),
        "privileged command explanation",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegedCommandPlanNative(
    mut env: JNIEnv,
    _class: JClass,
    host_package: JString,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    display_id: jint,
) -> jstring {
    let host_package = match jni_string_arg(&mut env, &host_package, "host package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        privileged_command_plan(
            &host_package,
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
            display_id,
        ),
        "privileged command plan",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperUrisDecode(
    mut env: JNIEnv,
    _class: JClass,
    encoded: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &encoded, "wallpaper URI list")
        .and_then(|encoded| wallpaper_uris_decode(&encoded));
    jni_string_array_result(&mut env, result, "wallpaper URI list")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperUrisEncode(
    mut env: JNIEnv,
    _class: JClass,
    uris: JObjectArray,
) -> jstring {
    let result = jni_string_array_arg(&mut env, &uris, "wallpaper URI list")
        .and_then(|uris| wallpaper_uris_encode(&uris));
    jni_command_result(&mut env, result, "wallpaper URI list")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adaptiveDesktopMetrics(
    mut env: JNIEnv,
    _class: JClass,
    width_dp: jint,
    height_dp: jint,
) -> jintArray {
    jni_int_array(
        &mut env,
        &adaptive_desktop_metrics(width_dp, height_dp),
        "adaptive desktop metrics",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_normalizeCustomizationInt(
    mut env: JNIEnv,
    _class: JClass,
    setting: jint,
    value: jint,
) -> jint {
    match normalize_customization_int(setting, value) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_customizationEnumCurrentId(
    mut env: JNIEnv,
    _class: JClass,
    setting: jint,
    stored: JString,
) -> jint {
    let result = jni_string_arg(&mut env, &stored, "customization enum")
        .and_then(|stored| customization_enum_current_id(setting, &stored));
    match result {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopAppLaunchStrategy(
    mut env: JNIEnv,
    _class: JClass,
    display_mode: jint,
    android_launch_style: jint,
    built_in: jboolean,
) -> jint {
    match desktop_app_launch_strategy(display_mode, android_launch_style, built_in != JNI_FALSE) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            DESKTOP_APP_LAUNCH_WINDOW
        }
    }
}
#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperRotationIndex(
    mut env: JNIEnv,
    _class: JClass,
    item_count: jint,
    interval_minutes: jint,
    epoch_minute: jlong,
) -> jint {
    match wallpaper_rotation_index(item_count, interval_minutes, epoch_minute) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperDayPeriodId(
    mut env: JNIEnv,
    _class: JClass,
    day_start_hour: jint,
    night_start_hour: jint,
    current_hour: jint,
) -> jint {
    match wallpaper_day_period_id(day_start_hour, night_start_hour, current_hour) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_defaultLandscapeWindowBoundsPacked(
    mut env: JNIEnv,
    _class: JClass,
    parent_width: jint,
    parent_height: jint,
    inset: jint,
    preferred_height: jint,
    cascade_index: jint,
    cascade_step: jint,
) -> jintArray {
    let rect = default_landscape_window_bounds(
        parent_width,
        parent_height,
        inset,
        preferred_height,
        cascade_index,
        cascade_step,
    );
    jni_int_array(
        &mut env,
        &[rect.left, rect.top, rect.right, rect.bottom],
        "default landscape bounds",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_defaultCenteredWindowBoundsPacked(
    mut env: JNIEnv,
    _class: JClass,
    parent_width: jint,
    parent_height: jint,
    inset: jint,
    preferred_width: jint,
    preferred_height: jint,
    cascade_index: jint,
    cascade_step: jint,
) -> jintArray {
    let rect = default_centered_window_bounds(
        parent_width,
        parent_height,
        inset,
        preferred_width,
        preferred_height,
        cascade_index,
        cascade_step,
    );
    jni_int_array(
        &mut env,
        &[rect.left, rect.top, rect.right, rect.bottom],
        "default centered bounds",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_snapWindowTargetPacked(
    mut env: JNIEnv,
    _class: JClass,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    parent_width: jint,
    parent_height: jint,
    threshold: jint,
) -> jintArray {
    let (kind, target) = snap_window_target(
        WindowRect {
            left,
            top,
            right,
            bottom,
        },
        parent_width,
        parent_height,
        threshold,
    );
    match target {
        Some(rect) => jni_int_array(
            &mut env,
            &[kind, rect.left, rect.top, rect.right, rect.bottom],
            "window snap target",
        ),
        None => jni_int_array(&mut env, &[SNAP_NONE], "window snap target"),
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopSingleInstanceWindowId(
    mut env: JNIEnv,
    _class: JClass,
    target_package: JString,
    open_windows: JString,
) -> jint {
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return -1;
        }
    };
    let open_windows = match jni_string_arg(&mut env, &open_windows, "open windows") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return -1;
        }
    };
    match desktop_single_instance_window_id(&target_package, &open_windows) {
        Ok(window_id) => window_id,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopAppIdentity(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
    user_id: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "application package")
        .and_then(|package_name| desktop_app_identity(&package_name, user_id));
    jni_command_result(&mut env, result, "application identity")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherCloneAdd(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
    package_name: JString,
    user_id: jint,
    label: JString,
) -> jstring {
    let result = (|| {
        let state = jni_string_arg(&mut env, &state, "clone catalog")?;
        let package_name = jni_string_arg(&mut env, &package_name, "clone package")?;
        let label = jni_string_arg(&mut env, &label, "clone label")?;
        launcher_clone_add(&state, &package_name, user_id, &label)
    })();
    jni_command_result(&mut env, result, "clone catalog")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherClonePackages(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state, "clone catalog")
        .and_then(|state| launcher_clone_packages(&state));
    jni_string_array_result(&mut env, result, "clone packages")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherCloneLabels(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state, "clone catalog")
        .and_then(|state| launcher_clone_labels(&state));
    jni_string_array_result(&mut env, result, "clone labels")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherCloneUserIds(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
) -> jintArray {
    let result = jni_string_arg(&mut env, &state, "clone catalog")
        .and_then(|state| launcher_clone_user_ids(&state));
    match result {
        Ok(users) => jni_int_array(&mut env, &users, "clone users"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_niriTransition(
    mut env: JNIEnv,
    _class: JClass,
    state: JIntArray,
    action: jint,
    target_id: jint,
    arg0: jint,
    arg1: jint,
    arg2: jint,
    arg3: jint,
    gap_px: jint,
    column_width_px: jint,
    column_height_px: jint,
) -> jintArray {
    let length = match env.get_array_length(&state) {
        Ok(length) => length.max(0) as usize,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("niri state length read failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    let mut packed = vec![0 as jint; length];
    if let Err(error) = env.get_int_array_region(&state, 0, &mut packed) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("niri state read failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    let result = match niri_transition(
        &packed,
        action,
        target_id,
        arg0,
        arg1,
        arg2,
        arg3,
        gap_px,
        column_width_px,
        column_height_px,
    ) {
        Ok(result) => result,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let array: JIntArray = match env.new_int_array(result.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("niri state result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &result) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("niri state result write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutPack(
    _env: JNIEnv,
    _class: JClass,
    key_code: jint,
    ctrl: jboolean,
    alt: jboolean,
    shift: jboolean,
    meta: jboolean,
) -> jlong {
    shortcut_pack(
        key_code,
        ctrl != JNI_FALSE,
        alt != JNI_FALSE,
        shift != JNI_FALSE,
        meta != JNI_FALSE,
    ) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutDefaultPacked(
    mut env: JNIEnv,
    _class: JClass,
    action: jint,
) -> jlong {
    match shortcut_default(action) {
        Ok(value) => value as jlong,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutIsModifierOnly(
    _env: JNIEnv,
    _class: JClass,
    key_code: jint,
) -> jboolean {
    if shortcut_is_modifier_only(key_code) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutConflictIndex(
    mut env: JNIEnv,
    _class: JClass,
    current: JLongArray,
    candidate: jlong,
    except_index: jint,
) -> jint {
    let length = match env.get_array_length(&current) {
        Ok(length) => length.max(0) as usize,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("shortcut array length read failed: {error}"),
            );
            return -1;
        }
    };
    let mut values = vec![0 as jlong; length];
    if let Err(error) = env.get_long_array_region(&current, 0, &mut values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("shortcut array read failed: {error}"),
        );
        return -1;
    }
    shortcut_conflict_index(&values, candidate, except_index)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutUnpack(
    mut env: JNIEnv,
    _class: JClass,
    packed: jlong,
) -> jintArray {
    let values = shortcut_unpack(packed);
    let array: JIntArray = match env.new_int_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("shortcut unpack allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("shortcut unpack write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutEncodeRecord(
    mut env: JNIEnv,
    _class: JClass,
    packed: jlong,
) -> jstring {
    jni_command_result(
        &mut env,
        Ok(shortcut_encode_record(packed)),
        "shortcut encode record",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutDecodeRecord(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
) -> jlong {
    let result = jni_string_arg(&mut env, &raw, "shortcut record")
        .and_then(|raw| shortcut_decode_record(&raw));
    match result {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidPairingCode(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "pairing code") {
        Ok(value) => jni_bool(adb_valid_pairing_code(value.trim())),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidPackage(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "package") {
        Ok(value) => jni_bool(adb_valid_package(&value)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidToken(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "token") {
        Ok(value) => jni_bool(adb_valid_token(&value)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidComponent(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "component") {
        Ok(value) => jni_bool(adb_valid_component(&value)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbShellQuote(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jstring {
    match jni_string_arg(&mut env, &value, "shell quote") {
        Ok(value) => jni_string_result(&mut env, adb_shell_quote(&value), "shell quote"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbParseShellUid(
    mut env: JNIEnv,
    _class: JClass,
    output: JString,
) -> jint {
    match jni_string_arg(&mut env, &output, "shell uid output") {
        Ok(output) => adb_parse_shell_uid(&output).unwrap_or(-1),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbParseLauncherComponent(
    mut env: JNIEnv,
    _class: JClass,
    output: JString,
) -> jstring {
    match jni_string_arg(&mut env, &output, "launcher component output") {
        Ok(output) => jni_string_result(
            &mut env,
            adb_parse_launcher_component(&output).unwrap_or_default(),
            "launcher component",
        ),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbFirstPid(
    mut env: JNIEnv,
    _class: JClass,
    output: JString,
) -> jint {
    match jni_string_arg(&mut env, &output, "pid output") {
        Ok(output) => adb_first_pid(&output).unwrap_or(-1),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbIsClassesDexEntry(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &name, "dex entry name") {
        Ok(name) => jni_bool(adb_is_classes_dex_entry(&name)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbShellUidProbeCommand(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_shell_uid_probe_command().to_string(),
        "shell uid probe",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbLaunchOnDisplayCommand(
    mut env: JNIEnv,
    _class: JClass,
    display_id: jint,
    component: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &component, "launcher component")
        .and_then(|component| adb_launch_on_display_command(display_id, &component));
    jni_command_result(&mut env, result, "launch on display command")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreGrantCommands(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "core grant package")
        .and_then(|package| adb_core_grant_commands(&package));
    jni_command_result(&mut env, result, "core grant commands")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreApkPathCommands(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "core APK package")
        .and_then(|package| adb_core_apk_path_commands(&package));
    jni_command_result(&mut env, result, "core APK path commands")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreOrderedRuntimes(
    mut env: JNIEnv,
    _class: JClass,
    app_process_paths: JString,
    abi_list: JString,
    zygote: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let app_process_paths = jni_string_arg(&mut env, &app_process_paths, "app_process paths")?;
        let abi_list = jni_string_arg(&mut env, &abi_list, "ABI list")?;
        let zygote = jni_string_arg(&mut env, &zygote, "zygote")?;
        Ok(adb_core_ordered_runtimes(
            &app_process_paths,
            &abi_list,
            &zygote,
        ))
    })();
    jni_command_result(&mut env, result, "core ordered runtimes")
}
#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreDetachModes(
    mut env: JNIEnv,
    _class: JClass,
    has_setsid: jboolean,
    has_nohup: jboolean,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_core_detach_modes(has_setsid != JNI_FALSE, has_nohup != JNI_FALSE),
        "core detach modes",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreStopCommand(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_core_stop_command().to_string(),
        "core stop command",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreQueryPidsCommand(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_core_query_pids_command().to_string(),
        "core PID query command",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreStartCommand(
    mut env: JNIEnv,
    _class: JClass,
    runtime_path: JString,
    classpath: JString,
    detach_mode: JString,
    token_file: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let runtime_path = jni_string_arg(&mut env, &runtime_path, "runtime path")?;
        let classpath = jni_string_arg(&mut env, &classpath, "runtime classpath")?;
        let detach_mode = jni_string_arg(&mut env, &detach_mode, "detach mode")?;
        let token_file = jni_string_arg(&mut env, &token_file, "core token file")?;
        adb_core_start_command(&runtime_path, &classpath, &detach_mode, &token_file)
    })();
    jni_command_result(&mut env, result, "core start command")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbLauncherResolveCommands(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "launcher package")
        .and_then(|package| adb_launcher_resolve_commands(&package));
    jni_command_result(&mut env, result, "launcher resolve commands")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_monetSeedFromPixels(
    mut env: JNIEnv,
    _class: JClass,
    pixels: JIntArray,
) -> jint {
    let length = match env.get_array_length(&pixels) {
        Ok(length) => length.max(0) as usize,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("Monet pixel length read failed: {error}"),
            );
            return DEFAULT_MONET_SEED as jint;
        }
    };
    let mut values = vec![0 as jint; length];
    if let Err(error) = env.get_int_array_region(&pixels, 0, &mut values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("Monet pixel read failed: {error}"),
        );
        return DEFAULT_MONET_SEED as jint;
    }
    monet_seed_from_pixels(&values) as jint
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
struct LauncherSnapshotRecordCore {
    #[serde(rename = "packageName")]
    package_name: String,
    label: String,
    #[serde(rename = "sourceModifiedMs", default)]
    source_modified_ms: i64,
}

fn launcher_snapshot_normalize_records(
    records: Vec<LauncherSnapshotRecordCore>,
) -> Vec<LauncherSnapshotRecordCore> {
    let mut by_package = std::collections::BTreeMap::<String, LauncherSnapshotRecordCore>::new();
    for record in records {
        let package_name = record.package_name.trim().to_string();
        if package_name.is_empty() || !adb_valid_package(&package_name) {
            continue;
        }
        let label = record.label.trim();
        let normalized_label = if label.is_empty() {
            package_name
                .rsplit('.')
                .next()
                .unwrap_or(package_name.as_str())
                .to_string()
        } else {
            label.to_string()
        };
        by_package.insert(
            package_name.clone(),
            LauncherSnapshotRecordCore {
                package_name,
                label: normalized_label,
                source_modified_ms: record.source_modified_ms.max(0),
            },
        );
    }
    by_package.into_values().collect()
}

pub fn launcher_snapshot_normalize(state_json: &str) -> Result<String, String> {
    let records: Vec<LauncherSnapshotRecordCore> = serde_json::from_str(state_json)
        .map_err(|error| format!("launcher snapshot JSON invalid: {error}"))?;
    serde_json::to_string(&launcher_snapshot_normalize_records(records))
        .map_err(|error| format!("launcher snapshot JSON encode failed: {error}"))
}

pub fn launcher_snapshot_add(
    state_json: &str,
    package_name: &str,
    label: &str,
    source_modified_ms: i64,
) -> Result<String, String> {
    let mut records: Vec<LauncherSnapshotRecordCore> = serde_json::from_str(state_json)
        .map_err(|error| format!("launcher snapshot JSON invalid: {error}"))?;
    records.push(LauncherSnapshotRecordCore {
        package_name: package_name.to_string(),
        label: label.to_string(),
        source_modified_ms,
    });
    serde_json::to_string(&launcher_snapshot_normalize_records(records))
        .map_err(|error| format!("launcher snapshot JSON encode failed: {error}"))
}

fn launcher_snapshot_records(state_json: &str) -> Result<Vec<LauncherSnapshotRecordCore>, String> {
    let normalized = launcher_snapshot_normalize(state_json)?;
    serde_json::from_str(&normalized)
        .map_err(|error| format!("launcher snapshot normalized JSON invalid: {error}"))
}

pub fn launcher_snapshot_packages(state_json: &str) -> Result<Vec<String>, String> {
    Ok(launcher_snapshot_records(state_json)?
        .into_iter()
        .map(|record| record.package_name)
        .collect())
}

pub fn launcher_snapshot_labels(state_json: &str) -> Result<Vec<String>, String> {
    Ok(launcher_snapshot_records(state_json)?
        .into_iter()
        .map(|record| record.label)
        .collect())
}

pub fn launcher_snapshot_modified(state_json: &str) -> Result<Vec<i64>, String> {
    Ok(launcher_snapshot_records(state_json)?
        .into_iter()
        .map(|record| record.source_modified_ms)
        .collect())
}

pub fn remote_protocol_sanitize_field(value: &str) -> String {
    value
        .split_whitespace()
        .collect::<Vec<_>>()
        .join("_")
        .chars()
        .take(80)
        .collect()
}

pub fn remote_is_private_peer(address: &str) -> Result<bool, String> {
    let address = address.split('%').next().unwrap_or(address);
    let parsed = address
        .parse::<IpAddr>()
        .map_err(|error| format!("remote peer address is invalid: {error}"))?;
    Ok(match parsed {
        IpAddr::V4(address) => {
            let [a, b, _, _] = address.octets();
            a == 127
                || (a == 169 && b == 254)
                || a == 10
                || (a == 172 && (16..=31).contains(&b))
                || (a == 192 && b == 168)
                || (a == 198 && (b == 18 || b == 19))
        }
        IpAddr::V6(address) => {
            let bytes = address.octets();
            address.is_loopback()
                || (bytes[0] == 0xfe && bytes[1] & 0xc0 == 0x80)
                || (bytes[0] == 0xfe && bytes[1] & 0xc0 == 0xc0)
                || bytes[0] & 0xfe == 0xfc
        }
    })
}

pub fn launcher_icon_needs_refresh(
    had_previous: bool,
    previous_modified_ms: i64,
    current_modified_ms: i64,
    cached_icon_exists: bool,
) -> bool {
    !had_previous || previous_modified_ms != current_modified_ms || !cached_icon_exists
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotNormalize(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_normalize(&state));
    jni_command_result(&mut env, result, "launcher snapshot normalize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotAdd(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    package_name: JString,
    label: JString,
    source_modified_ms: jlong,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "launcher snapshot")?;
        let package_name = jni_string_arg(&mut env, &package_name, "launcher package")?;
        let label = jni_string_arg(&mut env, &label, "launcher label")?;
        launcher_snapshot_add(&state_json, &package_name, &label, source_modified_ms)
    })();
    jni_command_result(&mut env, result, "launcher snapshot add")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotPackages(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_packages(&state));
    jni_string_array_result(&mut env, result, "launcher snapshot packages")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotLabels(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_labels(&state));
    jni_string_array_result(&mut env, result, "launcher snapshot labels")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotModified(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jlongArray {
    let values = match jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_modified(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_long_array(&mut env, &values, "launcher snapshot modified")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_remoteProtocolSanitizeField(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jstring {
    match jni_string_arg(&mut env, &value, "remote protocol field") {
        Ok(value) => jni_string_result(
            &mut env,
            remote_protocol_sanitize_field(&value),
            "remote protocol field",
        ),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_remoteIsPrivatePeer(
    mut env: JNIEnv,
    _class: JClass,
    address: JString,
) -> jboolean {
    let result = jni_string_arg(&mut env, &address, "remote peer address")
        .and_then(|address| remote_is_private_peer(&address));
    match result {
        Ok(value) => jni_bool(value),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherIconNeedsRefresh(
    _env: JNIEnv,
    _class: JClass,
    had_previous: jboolean,
    previous_modified_ms: jlong,
    current_modified_ms: jlong,
    cached_icon_exists: jboolean,
) -> jboolean {
    if launcher_icon_needs_refresh(
        had_previous != JNI_FALSE,
        previous_modified_ms,
        current_modified_ms,
        cached_icon_exists != JNI_FALSE,
    ) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_remotePairServerExchange(
    mut env: JNIEnv,
    _class: JClass,
    code: JString,
    client_id: JString,
    device_id: JString,
    client_message: JString,
    certificate_sha256: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let code: String = env
            .get_string(&code)
            .map_err(|error| format!("pairing code JNI read failed: {error}"))?
            .into();
        let client_id: String = env
            .get_string(&client_id)
            .map_err(|error| format!("client id JNI read failed: {error}"))?
            .into();
        let device_id: String = env
            .get_string(&device_id)
            .map_err(|error| format!("device id JNI read failed: {error}"))?
            .into();
        let client_message: String = env
            .get_string(&client_message)
            .map_err(|error| format!("client message JNI read failed: {error}"))?
            .into();
        let certificate_sha256: String = env
            .get_string(&certificate_sha256)
            .map_err(|error| format!("certificate fingerprint JNI read failed: {error}"))?
            .into();
        let (server, server_message) = server_start(&code, &client_id, &device_id)?;
        let material = server_finish(server, &client_message)?;
        let binding = tls_binding(&material.access_token, &certificate_sha256)?;
        Ok(format!(
            "OK|{}|{}|{}|{}|{}",
            server_message,
            material.server_proof,
            material.client_proof,
            material.access_token,
            binding
        ))
    })()
    .unwrap_or_else(|error| format!("ERR|{}", error.replace('|', "/")));

    match env.new_string(result) {
        Ok(value) => value.into_raw(),
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("pairing JNI response allocation failed: {error}"),
            );
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockWindowPlan(
    mut env: JNIEnv,
    _class: JClass,
    ids: JIntArray,
    identities: JObjectArray,
    flags: JIntArray,
    focused: jint,
    pinned: JObjectArray,
    to_icon: jboolean,
) -> jintArray {
    let result = (|| -> Result<Vec<i32>, String> {
        let ids = jni_dock_ints(&env, &ids)?;
        let flags = jni_dock_ints(&env, &flags)?;
        let identities = jni_string_array_arg(&mut env, &identities, "Dock identities")?;
        let pinned = jni_string_array_arg(&mut env, &pinned, "Dock pinned identities")?;
        dock_window_plan(
            &ids,
            &identities,
            &flags,
            focused,
            &pinned,
            to_icon == JNI_TRUE,
        )
    })();
    match result {
        Ok(values) => jni_int_array(&mut env, &values, "Dock plan"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}
fn jni_dock_ints(env: &JNIEnv, array: &JIntArray) -> Result<Vec<i32>, String> {
    let length = env.get_array_length(array).map_err(|e| e.to_string())?;
    let mut values = vec![0; length as usize];
    env.get_int_array_region(array, 0, &mut values)
        .map_err(|e| e.to_string())?;
    Ok(values)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clone_identity_keeps_each_android_user_in_a_separate_window() {
        let original = desktop_app_identity("com.example.app", 0).unwrap();
        let first_clone = desktop_app_identity("com.example.app", 10).unwrap();
        let second_clone = desktop_app_identity("com.example.app", 11).unwrap();
        let open = format!("1\t{original}\n2\t{first_clone}\n3\t{second_clone}\n4\t{first_clone}");
        assert_eq!(
            desktop_single_instance_window_id(&original, &open).unwrap(),
            1
        );
        assert_eq!(
            desktop_single_instance_window_id(&first_clone, &open).unwrap(),
            4
        );
        assert_eq!(
            desktop_single_instance_window_id(&second_clone, &open).unwrap(),
            3
        );
        assert!(desktop_app_identity("com.example.app", -1).is_err());
    }

    #[test]
    fn clone_catalog_preserves_independent_users_and_renames_one_identity() {
        let first = launcher_clone_add("[]", "com.example.app", 10, "工作账户").unwrap();
        let both = launcher_clone_add(&first, "com.example.app", 11, "个人账户").unwrap();
        let renamed = launcher_clone_add(&both, "com.example.app", 10, "工作 | 账户").unwrap();
        assert_eq!(
            launcher_clone_packages(&renamed).unwrap(),
            vec!["com.example.app", "com.example.app"]
        );
        assert_eq!(launcher_clone_user_ids(&renamed).unwrap(), vec![10, 11]);
        assert_eq!(
            launcher_clone_labels(&renamed).unwrap(),
            vec!["工作 | 账户", "个人账户"]
        );
        assert!(launcher_clone_add("[]", "com.example.app", 0, "original").is_err());
        assert!(launcher_clone_user_ids("invalid json").is_err());
    }

    #[test]
    fn dock_minimize_effects_share_endpoints_and_stay_distinct() {
        let source = FloatRect {
            left: 40.0,
            top: 240.0,
            right: 1040.0,
            bottom: 1560.0,
        };
        let target = FloatRect {
            left: 460.0,
            top: 2020.0,
            right: 540.0,
            bottom: 2100.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let expected = (columns + 1) * (rows + 1) * 2;

        for effect in [
            DOCK_MINIMIZE_EFFECT_GENIE,
            DOCK_MINIMIZE_EFFECT_SCALE,
            DOCK_MINIMIZE_EFFECT_SUCK,
        ] {
            let start = dock_minimize_mesh(source, target, 0.0, effect);
            let end = dock_minimize_mesh(source, target, 1.0, effect);
            assert_eq!(start.len(), expected, "effect {effect} vertex count");
            assert_eq!(end.len(), expected, "effect {effect} vertex count");
            assert_eq!(start, rectangular_mesh(source, columns, rows));
            assert_eq!(end, rectangular_mesh(target, columns, rows));
        }

        let genie = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_GENIE);
        let scale = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SCALE);
        let suck = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SUCK);
        assert_ne!(genie, scale);
        assert_ne!(genie, suck);
        assert_ne!(scale, suck);
    }

    #[test]
    fn dock_minimize_suck_pinches_cross_axis_below_the_target_width() {
        let source = FloatRect {
            left: 40.0,
            top: 240.0,
            right: 1040.0,
            bottom: 1560.0,
        };
        let target = FloatRect {
            left: 460.0,
            top: 2020.0,
            right: 540.0,
            bottom: 2100.0,
        };
        // Dock is below the window, so the mesh runs Bottom: main axis is Y and the cross axis is X.
        assert_eq!(
            dock_genie_direction(source, target),
            DockGenieDirection::Bottom
        );
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let mesh = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SUCK);
        let stride = (columns + 1) * 2;

        // Row 0 lags (local 0.25) and the last row leads; the middle row sits exactly at local 0.5,
        // where travel = 0.25 and the pinch narrows the row to 65% of the un-pinched interpolation.
        let row_width = |row: usize| -> f32 {
            let start = row * stride;
            let mut min_x = f32::MAX;
            let mut max_x = f32::MIN;
            for pair in mesh[start..start + stride].chunks_exact(2) {
                min_x = min_x.min(pair[0]);
                max_x = max_x.max(pair[0]);
            }
            max_x - min_x
        };
        let unpinched = 1000.0 + (80.0 - 1000.0) * 0.25;
        let middle = row_width(rows / 2);
        assert!(
            (middle - unpinched * (1.0 - DOCK_MINIMIZE_SUCK_PINCH)).abs() < 0.5,
            "middle row width {middle} should be the pinched {:.1}",
            unpinched * (1.0 - DOCK_MINIMIZE_SUCK_PINCH)
        );
        assert!(
            middle < unpinched,
            "suck must pinch below the un-pinched width"
        );
        assert!(
            row_width(0) > row_width(rows),
            "the Dock-facing edge must lead"
        );
    }

    #[test]
    fn dock_minimize_scale_mesh_has_no_row_stagger() {
        let source = FloatRect {
            left: 0.0,
            top: 0.0,
            right: 800.0,
            bottom: 1200.0,
        };
        let target = FloatRect {
            left: 300.0,
            top: 900.0,
            right: 500.0,
            bottom: 1100.0,
        };
        let mesh = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SCALE);
        let (columns, _rows) = dock_genie_mesh_dimensions(source, target);
        let stride = (columns + 1) * 2;
        // Every row must be the same uniform scale of the source row, so the row-to-row spacing
        // stays proportional to the source rectangle rather than lagging like the Genie mesh.
        let first_top = mesh[1];
        let second_top = mesh[stride + 1];
        let last_top = mesh[mesh.len() - stride + 1];
        let step_one = second_top - first_top;
        let step_last = last_top - mesh[mesh.len() - 2 * stride + 1];
        assert!((step_one - step_last).abs() < 0.001);
    }

    fn desktop_transition<'a>(
        state_json: &'a str,
        action: i32,
        id: &'a str,
        title: &'a str,
        package_name: &'a str,
        parent_folder_id: &'a str,
        values: [i32; 4],
    ) -> Result<String, String> {
        desktop_items_transition(DesktopItemsTransition {
            state_json,
            action,
            id,
            title,
            package_name,
            user_id: 0,
            file_path: "",
            parent_folder_id,
            values,
        })
    }

    #[test]
    fn browser_search_engine_contract_is_rust_owned() {
        assert_eq!(browser_search_engine_count(), 4);
        let bing = browser_search_engine_spec(0).unwrap();
        assert_eq!(bing.title, "Bing");
        assert_eq!(bing.short_label, "B");
        assert!(bing.home_hint.contains("Bing"));
        assert!(browser_search_engine_spec(4).is_err());
    }

    #[test]
    fn browser_input_resolution_handles_urls_hosts_and_searches() {
        assert_eq!(
            browser_resolve_input(0, " https://example.com/a ").unwrap(),
            "https://example.com/a"
        );
        assert_eq!(
            browser_resolve_input(0, "example.com/path").unwrap(),
            "https://example.com/path"
        );
        assert_eq!(
            browser_resolve_input(0, "localhost:8080").unwrap(),
            "https://localhost:8080"
        );
        assert_eq!(
            browser_resolve_input(0, "猫 猫").unwrap(),
            "https://www.bing.com/search?q=%E7%8C%AB%20%E7%8C%AB"
        );
        assert!(browser_resolve_input(0, "   ").is_err());
    }

    #[test]
    fn focused_rule_column_stays_visible_in_scrolling_layout() {
        let layout = rule_layout(&[380, 580, 800], 1, 1200, 700, 20);
        assert_eq!(layout.len(), 3);
        assert!(layout[0].left < layout[1].left);
        assert!(layout[2].left > layout[1].left);
        assert!(layout[1].right <= 1180);
        assert_eq!(layout[1].top, 20);
        assert_eq!(layout[1].bottom, 680);
        assert_eq!(layout[0].right - layout[0].left, 386);
        assert_eq!(layout[1].right - layout[1].left, 580);
        assert_eq!(layout[2].right - layout[2].left, 773);
    }

    #[test]
    fn rule_column_widths_snap_to_niri_default_proportions() {
        let thirds = rule_layout(&[350, 600, 900], 0, 1200, 700, 20);
        let widths: Vec<i32> = thirds.iter().map(|rect| rect.right - rect.left).collect();
        assert_eq!(widths, vec![386, 580, 773]);
    }

    #[test]
    fn monet_seed_prefers_the_dominant_opaque_color_bucket() {
        let red = 0xFFFF3030u32 as i32;
        let blue = 0xFF3040FFu32 as i32;
        let mut pixels = vec![red; 100];
        pixels.extend(vec![blue; 12]);
        assert_eq!(monet_seed_from_pixels(&pixels), red);
    }

    #[test]
    fn monet_seed_ignores_transparent_pixels() {
        let opaque = 0xFF123456u32 as i32;
        assert_eq!(
            monet_seed_from_pixels(&[0x0000FF00u32 as i32, opaque]),
            opaque
        );
    }
    #[test]
    fn launcher_snapshot_schema_is_rust_owned() {
        let state = launcher_snapshot_add("[]", " com.example.browser ", " ", 12).unwrap();
        let state = launcher_snapshot_add(&state, "com.example.notes", " Notes ", 7).unwrap();
        let state = launcher_snapshot_add(&state, "com.example.browser", "Browser", 14).unwrap();
        assert_eq!(
            launcher_snapshot_packages(&state).unwrap(),
            vec![
                "com.example.browser".to_string(),
                "com.example.notes".to_string()
            ]
        );
        assert_eq!(
            launcher_snapshot_labels(&state).unwrap(),
            vec!["Browser".to_string(), "Notes".to_string()]
        );
        assert_eq!(launcher_snapshot_modified(&state).unwrap(), vec![14, 7]);
        assert_eq!(launcher_snapshot_normalize(&state).unwrap(), state);
        assert_eq!(
            launcher_snapshot_normalize(r#"[{"packageName":"bad","label":"x"}]"#).unwrap(),
            "[]"
        );
    }

    #[test]
    fn remote_protocol_field_sanitization_is_rust_owned() {
        assert_eq!(
            remote_protocol_sanitize_field("  Pixel  Tablet\nLab  "),
            "Pixel_Tablet_Lab"
        );
        assert_eq!(remote_protocol_sanitize_field(&"x".repeat(120)).len(), 80);
    }

    #[test]
    fn remote_private_peer_policy_is_rust_owned() {
        assert!(remote_is_private_peer("127.0.0.1").unwrap());
        assert!(remote_is_private_peer("10.0.0.2").unwrap());
        assert!(remote_is_private_peer("172.31.10.5").unwrap());
        assert!(remote_is_private_peer("192.168.1.20").unwrap());
        assert!(remote_is_private_peer("169.254.12.8").unwrap());
        assert!(remote_is_private_peer("198.18.0.1").unwrap());
        assert!(remote_is_private_peer("::1").unwrap());
        assert!(remote_is_private_peer("fe80::1234%wlan0").unwrap());
        assert!(remote_is_private_peer("fec0::1").unwrap());
        assert!(remote_is_private_peer("fd12:3456::1").unwrap());
        assert!(!remote_is_private_peer("8.8.8.8").unwrap());
        assert!(!remote_is_private_peer("2001:4860:4860::8888").unwrap());
        assert!(remote_is_private_peer("not-an-ip").is_err());
    }

    #[test]
    fn launcher_icon_refresh_uses_version_and_cache_facts() {
        assert!(launcher_icon_needs_refresh(false, 0, 10, true));
        assert!(launcher_icon_needs_refresh(true, 10, 11, true));
        assert!(launcher_icon_needs_refresh(true, 10, 10, false));
        assert!(!launcher_icon_needs_refresh(true, 10, 10, true));
    }

    #[test]
    fn launcher_paging_defaults_to_thirty_five_items() {
        assert_eq!(page_count(36, 5, 7), 2);
        assert_eq!(page_range(36, 5, 7, 0), (0, 35));
        assert_eq!(page_range(36, 5, 7, 1), (35, 36));
    }

    #[test]
    fn core_planning_and_readiness_are_rust_owned() {
        assert!(!core_readiness_ready(true, true, true, true, false));
        assert!(core_readiness_ready(true, true, true, true, true));
        let report = core_readiness_report(false, false, false, false, false);
        assert!(report.contains("readyForRealEmbedding=false"));

        let bounds = WindowRect {
            left: 80,
            top: 80,
            right: 920,
            bottom: 720,
        };
        let blueprint = container_session_blueprint("com.example.app", bounds, 420);
        assert!(blueprint.contains("request.targetPackage=com.example.app"));
        assert!(blueprint.contains("request.size=840x640"));
        assert!(blueprint.contains("descriptor.sessionId=pending-com-example-app"));

        let script = container_core_launch_script("io.github.androiddesktop", "", bounds);
        assert!(script.contains("target=com.android.settings"));
        assert!(script.contains("bounds=80,80,920,720"));
        assert!(script.contains("pidof adesktop_core"));
        assert!(!script.contains("windowingMode"));
        assert!(!script.contains("enable_freeform_support"));

        let commands =
            privileged_command_plan("io.github.androiddesktop", "com.example.app", bounds, 4);
        assert!(commands.contains("displayHint=4"));
        assert!(commands.contains("Androiddesktop-trusted"));
        assert!(!commands.contains("windowingMode"));
        assert!(!commands.contains("freeform_window_management"));
    }

    #[test]
    fn adb_protocol_parsing_and_commands_are_rust_owned() {
        assert!(adb_valid_pairing_code("123456"));
        assert!(!adb_valid_pairing_code("12345x"));
        assert!(adb_valid_package("io.github.androiddesktop"));
        assert!(!adb_valid_package("androiddesktop"));
        assert!(adb_valid_token("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN"));
        assert!(!adb_valid_token("short"));
        assert!(adb_valid_component("com.example.app/.MainActivity"));
        assert_eq!(adb_parse_shell_uid("shellUid=2000"), Some(2000));
        assert_eq!(adb_parse_shell_uid("unexpected shellUid=1000"), Some(1000));
        assert_eq!(adb_shell_quote("a'b"), "'a'\\''b'");
        assert_eq!(adb_first_pid("noise\n  123 456"), Some(123));
        assert_eq!(adb_first_pid("no pid here"), None);
        assert!(adb_is_classes_dex_entry("classes.dex"));
        assert!(adb_is_classes_dex_entry("classes2.dex"));
        assert!(!adb_is_classes_dex_entry("classesx.dex"));
        assert!(!adb_is_classes_dex_entry("resources.dex"));

        assert_eq!(
            adb_parse_launcher_component("No activity\ncom.example.app/.MainActivity\n"),
            Some("com.example.app/.MainActivity".to_string())
        );
        assert_eq!(
            adb_launch_on_display_command(3, "com.example.app/.MainActivity").unwrap(),
            "am start --user current --display 3 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n 'com.example.app/.MainActivity'"
        );

        let ordered = adb_core_ordered_runtimes(
            "/system/bin/app_process32\n/system/bin/app_process64\n/system/bin/app_process",
            "arm64-v8a,armeabi-v7a",
            "zygote64_32",
        );
        let rows: Vec<_> = ordered.lines().collect();
        assert_eq!(rows[0], "/system/bin/app_process");
        assert_eq!(rows[1], "/system/bin/app_process64");
        assert_eq!(adb_core_detach_modes(true, false), "setsid\ntrap-hup");
        let grants = adb_core_grant_commands("io.github.androiddesktop").unwrap();
        assert!(grants.contains("WRITE_SECURE_SETTINGS"));
        assert!(!grants.contains("SYSTEM_ALERT_WINDOW"));
        assert!(!grants.contains("freeform"));
        assert!(!grants.contains("force_resizable"));
        assert_eq!(
            adb_core_stop_command(),
            "for pid in $(pidof adesktop_core 2>/dev/null); do kill \"$pid\" 2>/dev/null || true; done; true"
        );
        assert_eq!(
            adb_core_query_pids_command(),
            "pidof adesktop_core 2>/dev/null || true"
        );
        assert!(!adb_core_stop_command().contains("/proc/"));
        assert!(!adb_core_stop_command().contains("androiddesktop_core"));
        let start = adb_core_start_command(
            "/system/bin/app_process64",
            "/data/app/base.apk",
            "setsid",
            "/sdcard/Android/data/io.github.androiddesktop.dev/files/androiddesktop-core.token",
        )
        .unwrap();
        assert!(start.contains("--nice-name=adesktop_core"));
        assert!(start.contains("--token-file"));
        assert!(start.contains("androiddesktop-core.token"));
        assert!(start.contains("setsid"));
    }

    #[test]
    fn clone_identity_desktop_packing_keeps_each_android_user() {
        let state = r#"[
            {"id":"owner","kind":"App","title":"原应用","package":"com.example.shared","userId":0,"x":1,"y":2},
            {"id":"work","kind":"App","title":"工作分身Ω","package":"com.example.shared","userId":12,"x":3,"y":4},
            {"id":"personal","kind":"App","title":"个人分身🐱","package":"com.example.shared","userId":13,"x":5,"y":6},
            {"id":"report","kind":"File","title":"生产报告","filePath":"/storage/emulated/0/Download/报告Ω.txt","userId":0,"x":7,"y":8}
        ]"#;
        assert_eq!(
            desktop_item_data(state).unwrap(),
            [0, 1, 2, 0, 0, 3, 4, 12, 0, 5, 6, 13, 2, 7, 8, 0]
        );
        let renamed = desktop_transition(
            state,
            DESKTOP_ITEM_ACTION_RENAME,
            "work",
            "新的工作分身",
            "",
            "",
            [0; 4],
        )
        .unwrap();
        let records: serde_json::Value = serde_json::from_str(&renamed).unwrap();
        assert_eq!(records[1]["userId"], 12);
        assert_eq!(
            records[3]["filePath"],
            "/storage/emulated/0/Download/报告Ω.txt"
        );
    }

    #[test]
    fn clone_identity_workbench_selects_and_removes_only_the_requested_user() {
        let mut state = r#"{"apps":[],"selected":null}"#.to_string();
        for user in [0, 12, 13] {
            let identity = desktop_app_identity("com.example.shared", user).unwrap();
            state = workbench_transition(&state, WORKBENCH_ACTION_ADD, &identity).unwrap();
        }
        let selected =
            workbench_transition(&state, WORKBENCH_ACTION_SELECT, "com.example.shared@12").unwrap();
        let removed =
            workbench_transition(&selected, WORKBENCH_ACTION_REMOVE, "com.example.shared@13")
                .unwrap();
        let value: serde_json::Value = serde_json::from_str(&removed).unwrap();
        assert_eq!(
            value["apps"],
            serde_json::json!(["com.example.shared@0", "com.example.shared@12"])
        );
        assert_eq!(value["selected"], "com.example.shared@12");
        assert!(
            workbench_transition(&removed, WORKBENCH_ACTION_ADD, "com.example.shared").is_err()
        );
        assert!(
            workbench_transition(&removed, WORKBENCH_ACTION_ADD, "com.example.shared@-1").is_err()
        );
        assert!(
            workbench_transition(&removed, WORKBENCH_ACTION_ADD, "com.example.shared@no-user")
                .is_err()
        );
    }

    #[test]
    fn desktop_item_state_machine_is_rust_owned() {
        let state = desktop_transition(
            "[]",
            DESKTOP_ITEM_ACTION_ADD_FOLDER,
            "folder-1",
            " Work ",
            "",
            "",
            [12, 18, 0, 0],
        )
        .unwrap();
        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-1",
            "Browser",
            "com.example.browser",
            "",
            [40, 50, 0, 0],
        )
        .unwrap();
        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_MOVE_TO_FOLDER,
            "app-1",
            "",
            "",
            "folder-1",
            [0, 0, 0, 0],
        )
        .unwrap();
        let items = desktop_items_decode(&state).unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].title, "Work");
        assert_eq!(items[1].parent_folder_id.as_deref(), Some("folder-1"));

        assert!(desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-2",
            "Browser duplicate",
            "com.example.browser",
            "folder-1",
            [0, 0, 0, 0],
        )
        .is_err());

        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_DELETE_FOLDER,
            "folder-1",
            "",
            "",
            "",
            [0, 0, 0, 0],
        )
        .unwrap();
        let items = desktop_items_decode(&state).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].parent_folder_id, None);

        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ARRANGE_ROOT,
            "",
            "",
            "",
            "",
            [3, 100, 80, 10],
        )
        .unwrap();
        let items = desktop_items_decode(&state).unwrap();
        assert_eq!((items[0].x, items[0].y), (10, 10));
    }

    #[test]
    fn desktop_apps_merge_into_one_root_folder_atomically() {
        let state = desktop_transition(
            "[]",
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-a",
            "Alpha",
            "com.example.alpha",
            "",
            [20, 30, 0, 0],
        )
        .unwrap();
        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-b",
            "Beta",
            "com.example.beta",
            "",
            [140, 30, 0, 0],
        )
        .unwrap();
        let merged = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_MERGE_ITEMS,
            "app-a",
            "Utilities",
            "folder-new",
            "app-b",
            [0, 0, 0, 0],
        )
        .unwrap();
        let items = desktop_items_decode(&merged).unwrap();
        let folder = items.iter().find(|item| item.id == "folder-new").unwrap();
        assert_eq!(folder.kind, DesktopItemKindCore::Folder);
        assert_eq!(folder.title, "Utilities");
        assert_eq!((folder.x, folder.y), (140, 30));
        assert_eq!(
            items
                .iter()
                .filter(|item| item.parent_folder_id.is_none())
                .count(),
            1
        );
        assert_eq!(
            items
                .iter()
                .filter(|item| item.parent_folder_id.as_deref() == Some("folder-new"))
                .count(),
            2,
        );
        assert!(desktop_transition(
            &merged,
            DESKTOP_ITEM_ACTION_MERGE_ITEMS,
            "app-a",
            "Again",
            "folder-again",
            "app-b",
            [0, 0, 0, 0],
        )
        .is_err());
    }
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
    fn window_route_policy_is_rust_owned() {
        for legacy in [
            "Auto",
            "ShellTaskFreeform",
            "AdbNativeFreeform",
            "NativeFreeformAdb",
            "AndroidTilingWmAdb",
            "ActivityOptionsCompatibility",
            "ActivityOptions",
            "SystemServiceWindowControl",
            "ShizukuSystemFreeform",
            "DroidOsShizuku",
            "BinderFreeformControl",
            "HybridPrivilegedFreeform",
            "FreeformShellHybrid",
            "VirtualDisplayWorkspace",
            "VirtualDisplayEmbedded",
            "TrustedShizuku",
            "TrustedWirelessAdb",
            "DextopVirtualDisplay",
        ] {
            assert_eq!(
                window_route_storage_v1_to_current_id(legacy).unwrap(),
                0,
                "persisted route {legacy} must migrate onto the single current route"
            );
        }
        assert!(window_route_storage_v1_to_current_id("UnknownRoute").is_err());

        assert_eq!(
            privilege_channel_plan(0).unwrap(),
            vec![
                PRIVILEGE_BACKEND_ROOT,
                PRIVILEGE_BACKEND_SHIZUKU_SUI,
                PRIVILEGE_BACKEND_WIRELESS_ADB,
                PRIVILEGE_BACKEND_STELLAR
            ]
        );
        assert_eq!(
            privilege_channel_plan(1).unwrap(),
            vec![PRIVILEGE_BACKEND_SHIZUKU_SUI]
        );
        assert_eq!(
            privilege_channel_plan(2).unwrap(),
            vec![PRIVILEGE_BACKEND_WIRELESS_ADB]
        );
        assert_eq!(
            privilege_channel_plan(3).unwrap(),
            vec![PRIVILEGE_BACKEND_STELLAR]
        );
        assert_eq!(
            window_route_label(0).unwrap(),
            "应用内 VirtualDisplay Workspace"
        );
        assert!(window_route_label(1).is_err());
        assert!(window_route_label(4).is_err());
        assert!(window_route_summary(0)
            .unwrap()
            .contains("trusted VirtualDisplay"));
        assert!(window_route_summary(2).is_err());
        assert_eq!(privilege_channel_label(2).unwrap(), "无线调试 ADB");
        assert!(privilege_channel_plan(99).is_err());
    }
    #[test]
    fn root_authorization_is_a_distinct_persistent_privilege_channel() {
        assert_eq!(privilege_channel_plan(4).unwrap(), vec![3]);
        assert!(privilege_channel_plan(0).unwrap().contains(&3));
        assert_eq!(privilege_channel_label(4).unwrap(), "Root");
        assert!(privilege_channel_summary(4).unwrap().contains("授权"));
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_PRIVILEGE_CHANNEL, "Root").unwrap(),
            4
        );
    }

    #[test]
    fn customization_int_constraints_are_rust_owned() {
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_COLUMNS, 99).unwrap(),
            12
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_OPACITY_PERCENT, 3).unwrap(),
            12
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_WALLPAPER_REFRESH_MINUTES, 0).unwrap(),
            1
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_FINDER_CORNER_RADIUS_DP, 99).unwrap(),
            32
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_WINDOW_WIDTH_DP, 200).unwrap(),
            420
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_WINDOW_HEIGHT_DP, 9000).unwrap(),
            1200
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_WALLPAPER_DAY_START_HOUR, -4).unwrap(),
            0
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_WALLPAPER_NIGHT_START_HOUR, 28).unwrap(),
            23
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_SPACING_DP, 99).unwrap(),
            48
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_EDGE_MARGIN_DP, -8).unwrap(),
            0
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_SIZE_DP, 4).unwrap(),
            24
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_SCALED_SIZE_DP, 900).unwrap(),
            180
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_GLOW_PERCENT, 260).unwrap(),
            100
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_REFLECTION_PERCENT, 130).unwrap(),
            90
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_REFLECTION_GAP_DP, 40).unwrap(),
            12
        );
        assert_eq!(
            normalize_customization_int(
                CUSTOMIZATION_DOCK_ICON_BACKGROUND_GLOW_COLOR_RGB,
                0x1FF0000
            )
            .unwrap(),
            0xFFFFFF
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_IDLE_DELAY_MS, 90000).unwrap(),
            8000
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_WIDTH_DP, 10).unwrap(),
            96
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_HEIGHT_DP, 1000).unwrap(),
            240
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_RADIUS_DP, 99).unwrap(),
            28
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_ANIMATION_MS, 900).unwrap(),
            480
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_MINIMIZE_ANIMATION_SPEED_PERCENT, 5)
                .unwrap(),
            25
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_MINIMIZE_FRAME_WAIT, 20).unwrap(),
            6
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_MINIMIZE_ICON_OFFSET_DP, 9000).unwrap(),
            320
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_COLUMNS, 6).unwrap(),
            6
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_ROWS, 6).unwrap(),
            6
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_COLUMNS, 99).unwrap(),
            12
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_ROWS, 1).unwrap(),
            3
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_ICON_SIZE_DP, 999).unwrap(),
            124
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_ICON_SIZE_DP, 20).unwrap(),
            40
        );
        assert!(normalize_customization_int(999, 10).is_err());
    }

    #[test]
    fn adaptive_desktop_metrics_are_rust_owned() {
        assert_eq!(
            adaptive_desktop_metrics(1080, 500),
            [1, 6, 3, 16, 56, 54, 44, 22, 7, 420, 12, 92, 68, 30, 360, 150]
        );
        assert_eq!(
            adaptive_desktop_metrics(320, 240),
            [1, 6, 3, 16, 56, 54, 44, 22, 7, 340, 12, 92, 68, 30, 304, 144]
        );
        assert_eq!(
            adaptive_desktop_metrics(900, 600),
            [0, 12, 6, 20, 68, 62, 48, 24, 8, 470, 18, 104, 88, 38, 430, 190]
        );
    }

    #[test]
    fn wallpaper_uri_list_schema_is_rust_owned() {
        let uris = vec![
            "content://wallpapers/one".to_string(),
            "file:///sdcard/Pictures/two.png".to_string(),
        ];
        let encoded = wallpaper_uris_encode(&uris).unwrap();
        assert_eq!(wallpaper_uris_decode(&encoded).unwrap(), uris);
        assert_eq!(wallpaper_uris_decode("[]").unwrap(), Vec::<String>::new());
        assert!(wallpaper_uris_decode("{}").is_err());
        assert!(wallpaper_uris_decode("[1]").is_err());
    }

    #[test]
    fn wallpaper_rotation_is_deterministic_and_core_owned() {
        assert_eq!(wallpaper_rotation_index(3, 15, 0).unwrap(), 0);
        assert_eq!(wallpaper_rotation_index(3, 15, 14).unwrap(), 0);
        assert_eq!(wallpaper_rotation_index(3, 15, 15).unwrap(), 1);
        assert_eq!(wallpaper_rotation_index(3, 15, 45).unwrap(), 0);
        assert_eq!(wallpaper_rotation_index(3, 15, -1).unwrap(), 2);
        assert!(wallpaper_rotation_index(0, 15, 0).is_err());
        assert!(wallpaper_rotation_index(3, 0, 0).is_err());
    }

    #[test]
    fn wallpaper_day_night_period_is_core_owned() {
        assert_eq!(wallpaper_day_period_id(7, 19, 7).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(7, 19, 18).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(7, 19, 19).unwrap(), 1);
        assert_eq!(wallpaper_day_period_id(20, 6, 23).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(20, 6, 3).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(20, 6, 12).unwrap(), 1);
        assert_eq!(wallpaper_day_period_id(8, 8, 3).unwrap(), 0);
        assert!(wallpaper_day_period_id(-1, 19, 12).is_err());
    }

    #[test]
    fn customization_enum_schema_is_rust_owned() {
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_WINDOW_MODE, "Rules").unwrap(),
            0
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_WINDOW_MODE, "Freeform").unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_THEME_MODE, "Dark").unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_COLOR_SOURCE, "unknown").unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_BAR_DIRECTION, "Right").unwrap(),
            3
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_HOVER_STYLE, "Disabled").unwrap(),
            4
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_START_MENU_STYLE, "unknown").unwrap(),
            0
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_CHROME_LAUNCH_STYLE, "SeamlessScale")
                .unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DESKTOP_DISPLAY_MODE, "Desktop")
                .unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_ANDROID_LAUNCH_STYLE, "PseudoDirect")
                .unwrap(),
            1
        );
        assert!(customization_enum_current_id(999, "anything").is_err());
    }
    #[test]
    fn desktop_app_launch_policy_is_rust_owned() {
        assert_eq!(
            desktop_app_launch_strategy(0, 0, false).unwrap(),
            DESKTOP_APP_LAUNCH_ANDROID_DIRECT
        );
        assert_eq!(
            desktop_app_launch_strategy(0, 1, false).unwrap(),
            DESKTOP_APP_LAUNCH_ANDROID_PSEUDO_DIRECT
        );
        assert_eq!(
            desktop_app_launch_strategy(1, 0, false).unwrap(),
            DESKTOP_APP_LAUNCH_WINDOW
        );
        assert_eq!(
            desktop_app_launch_strategy(0, 1, true).unwrap(),
            DESKTOP_APP_LAUNCH_WINDOW
        );
        assert!(desktop_app_launch_strategy(0, 9, false).is_err());
        assert!(desktop_app_launch_strategy(9, 0, false).is_err());
    }

    #[test]
    fn surface_style_enum_policy_is_rust_owned() {
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Gaussian").unwrap(),
            0
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Acrylic").unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Transparent").unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Solid").unwrap(),
            3
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "unknown").unwrap(),
            0
        );
    }

    #[test]
    fn window_geometry_and_snap_policy_are_rust_owned() {
        let landscape = default_landscape_window_bounds(1200, 800, 8, 360, 2, 14);
        assert_eq!(landscape.right - landscape.left, 576);
        assert_eq!(landscape.bottom - landscape.top, 360);
        assert!(landscape.left > (1200 - 576) / 2);

        let centered = default_centered_window_bounds(1000, 700, 8, 780, 470, 1, 12);
        assert_eq!(centered.right - centered.left, 780);
        assert_eq!(centered.bottom - centered.top, 470);

        let (full_kind, full) = snap_window_target(
            WindowRect {
                left: 300,
                top: 10,
                right: 700,
                bottom: 400,
            },
            1000,
            700,
            28,
        );
        assert_eq!(full_kind, SNAP_FULLSCREEN);
        assert_eq!(
            full.unwrap(),
            WindowRect {
                left: 0,
                top: 0,
                right: 1000,
                bottom: 700
            }
        );

        let (left_kind, left) = snap_window_target(
            WindowRect {
                left: 5,
                top: 80,
                right: 405,
                bottom: 480,
            },
            1000,
            700,
            28,
        );
        assert_eq!(left_kind, SNAP_LEFT);
        assert_eq!(left.unwrap().right, 500);
    }

    #[test]
    fn desktop_single_instance_reuses_latest_matching_window() {
        let open = "11\tio.github.androiddesktop.internal.settings\n12\tcom.example.app\n13\tcom.example.app\n";
        assert_eq!(
            desktop_single_instance_window_id("com.example.app", open).unwrap(),
            13
        );
        assert_eq!(
            desktop_single_instance_window_id("io.github.androiddesktop.internal.files", open)
                .unwrap(),
            -1
        );
        assert!(desktop_single_instance_window_id("", open).is_err());
        assert!(desktop_single_instance_window_id("com.example.app", "bad-row").is_err());
    }

    #[test]
    fn niri_state_machine_owns_order_focus_bounds_and_floating() {
        let empty = [-1, 0];
        let first =
            niri_transition(&empty, NIRI_ACTION_ADD, 10, 500, 0, 0, 0, 18, 560, 320).unwrap();
        assert_eq!(first, vec![0, 0, 10, 18, 18, 578, 338, 0]);

        let second =
            niri_transition(&first, NIRI_ACTION_ADD, 20, 600, 0, 0, 0, 18, 560, 320).unwrap();
        assert_eq!(second[0], 1);
        assert_eq!(&second[2..8], &[10, 18, 18, 578, 338, 0]);
        assert_eq!(&second[8..14], &[20, 596, 18, 1196, 338, 0]);

        let moved = niri_transition(
            &second,
            NIRI_ACTION_MOVE_FOCUSED,
            0,
            0,
            0,
            0,
            0,
            18,
            560,
            320,
        )
        .unwrap();
        assert_eq!(moved[0], 0);
        assert_eq!(moved[2], 20);
        assert_eq!(moved[8], 10);

        let floating = niri_transition(
            &moved,
            NIRI_ACTION_TOGGLE_FLOATING,
            20,
            0,
            0,
            0,
            0,
            18,
            560,
            320,
        )
        .unwrap();
        assert_eq!(floating[0], 0);
        assert_eq!(floating[7], 1);

        let updated = niri_transition(
            &floating,
            NIRI_ACTION_UPDATE_BOUNDS,
            20,
            5,
            6,
            705,
            506,
            18,
            560,
            320,
        )
        .unwrap();
        assert_eq!(&updated[3..7], &[5, 6, 705, 506]);

        let all_floating = niri_transition(
            &updated,
            NIRI_ACTION_SET_ALL_FLOATING,
            0,
            1,
            0,
            0,
            0,
            18,
            560,
            320,
        )
        .unwrap();
        assert_eq!(all_floating[0], updated[0]);
        assert_eq!(all_floating[7], 1);
        assert_eq!(all_floating[13], 1);

        let removed = niri_transition(
            &all_floating,
            NIRI_ACTION_REMOVE,
            20,
            0,
            0,
            0,
            0,
            18,
            560,
            320,
        )
        .unwrap();
        assert_eq!(removed[0], 0);
        assert_eq!(removed[2], 10);
    }

    #[test]
    fn shortcut_defaults_and_conflicts_are_rust_owned() {
        let search = shortcut_default(0).unwrap();
        let launcher = shortcut_default(1).unwrap();
        assert_eq!(search, shortcut_pack(32, false, false, false, true));
        assert_eq!(launcher, shortcut_pack(43, false, false, false, true));
        assert_eq!(
            shortcut_default(8).unwrap(),
            shortcut_pack(45, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(9).unwrap(),
            shortcut_pack(50, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(10).unwrap(),
            shortcut_pack(50, false, false, true, true)
        );
        assert!(shortcut_is_modifier_only(113));
        assert!(!shortcut_is_modifier_only(34));
        assert_eq!(shortcut_conflict_index(&[search, launcher], search, 1), 0);
        assert_eq!(shortcut_conflict_index(&[search, launcher], search, 0), -1);
        let record = shortcut_encode_record(shortcut_pack(34, true, false, true, true));
        assert_eq!(record, "34,1,0,1,1");
        assert_eq!(
            shortcut_decode_record(&record).unwrap(),
            shortcut_pack(34, true, false, true, true),
        );
        assert!(shortcut_decode_record("34,1,0,maybe,1").is_err());
        assert!(shortcut_decode_record("34,1,0,1").is_err());
    }

    fn mesh_vertex(mesh: &[f32], columns: usize, row: usize, column: usize) -> (f32, f32) {
        let index = (row * (columns + 1) + column) * 2;
        (mesh[index], mesh[index + 1])
    }

    #[test]
    fn dock_genie_has_exact_window_and_anchor_endpoints() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 600.0,
            right: 880.0,
            bottom: 660.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        assert_eq!(
            (columns, rows),
            (DOCK_GENIE_GRID_CROSS, DOCK_GENIE_GRID_MAIN)
        );

        let full = dock_genie_mesh(source, target, 0.0);
        let collapsed = dock_genie_mesh(source, target, 1.0);
        assert_eq!(mesh_vertex(&full, columns, 0, 0), (source.left, source.top));
        assert_eq!(
            mesh_vertex(&full, columns, rows, columns),
            (source.right, source.bottom)
        );
        assert_eq!(
            mesh_vertex(&collapsed, columns, 0, 0),
            (target.left, target.top)
        );
        assert_eq!(
            mesh_vertex(&collapsed, columns, rows, columns),
            (target.right, target.bottom)
        );
    }

    #[test]
    fn bottom_genie_forms_a_curved_neck_before_the_trailing_edge_catches_up() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 700.0,
            right: 880.0,
            bottom: 760.0,
        };
        assert_eq!(
            dock_genie_direction(source, target),
            DockGenieDirection::Bottom
        );
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let mesh = dock_genie_mesh(source, target, 0.5);

        let top_left = mesh_vertex(&mesh, columns, 0, 0);
        let top_right = mesh_vertex(&mesh, columns, 0, columns);
        let middle_left = mesh_vertex(&mesh, columns, rows / 2, 0);
        let middle_right = mesh_vertex(&mesh, columns, rows / 2, columns);
        let bottom_left = mesh_vertex(&mesh, columns, rows, 0);
        let bottom_right = mesh_vertex(&mesh, columns, rows, columns);

        let top_width = top_right.0 - top_left.0;
        let middle_width = middle_right.0 - middle_left.0;
        let bottom_width = bottom_right.0 - bottom_left.0;
        assert!(top_width > middle_width);
        assert!(middle_width > bottom_width);
        assert!(top_width > source.width() * 0.70);
        assert!(bottom_width < source.width() * 0.35);

        assert!(top_left.1 > source.top);
        assert!(middle_left.1 > (source.top + source.bottom) * 0.5);
        assert!(bottom_left.1 > source.bottom);
    }

    #[test]
    fn bottom_genie_starts_at_the_dock_edge_without_global_startup_stall() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 700.0,
            right: 880.0,
            bottom: 760.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let mesh = dock_genie_mesh(source, target, 0.10);
        let far_left = mesh_vertex(&mesh, columns, 0, 0);
        let near_left = mesh_vertex(&mesh, columns, rows, 0);

        assert!((far_left.0 - source.left).abs() < 0.01);
        assert!((far_left.1 - source.top).abs() < 0.01);
        assert!(near_left.0 > source.left + 20.0);
        assert!(near_left.1 > source.bottom + 4.0);
    }

    #[test]
    fn dock_interaction_is_symmetric_and_reflows_neighbors_away_from_hover() {
        let layout = dock_interaction_layout(
            5,
            2.5,
            48.0,
            DockInteractionSpec {
                style: 0,
                max_scale_percent: 200,
                radius_percent: 250,
                lift_percent: 28,
                glow_percent: 60,
            },
        )
        .unwrap();
        let scale = |index: usize| layout[index * 4];
        let offset = |index: usize| layout[index * 4 + 1];
        let lift = |index: usize| layout[index * 4 + 2];
        let glow = |index: usize| layout[index * 4 + 3];

        assert!((scale(2) - 2.0).abs() < 0.001);
        assert!(scale(2) > scale(1));
        assert!(scale(1) > scale(0));
        assert!((scale(0) - scale(4)).abs() < 0.001);
        assert!((scale(1) - scale(3)).abs() < 0.001);
        assert!(offset(0) < 0.0);
        assert!(offset(4) > 0.0);
        assert!(offset(2).abs() < 0.001);
        assert!(lift(2) > lift(1));
        assert!(glow(2) > glow(1));
    }

    #[test]
    fn dock_interaction_presets_disable_optional_effects_without_disabling_reflow() {
        let scale_only = dock_interaction_layout(
            3,
            1.5,
            48.0,
            DockInteractionSpec {
                style: 2,
                max_scale_percent: 180,
                radius_percent: 240,
                lift_percent: 50,
                glow_percent: 100,
            },
        )
        .unwrap();
        assert!(scale_only[4] > 1.0);
        assert_eq!(scale_only[6], 0.0);
        assert_eq!(scale_only[7], 0.0);

        let disabled = dock_interaction_layout(
            3,
            1.5,
            48.0,
            DockInteractionSpec {
                style: 4,
                max_scale_percent: 240,
                radius_percent: 500,
                lift_percent: 60,
                glow_percent: 100,
            },
        )
        .unwrap();
        assert!(disabled
            .chunks_exact(4)
            .all(|chunk| chunk == [1.0, 0.0, 0.0, 0.0]));
    }

    #[test]
    fn dock_genie_direction_uses_the_closest_window_edge() {
        let source = FloatRect {
            left: 200.0,
            top: 100.0,
            right: 900.0,
            bottom: 600.0,
        };
        let bottom_target = FloatRect {
            left: 780.0,
            top: 640.0,
            right: 840.0,
            bottom: 700.0,
        };
        let right_target = FloatRect {
            left: 940.0,
            top: 300.0,
            right: 1000.0,
            bottom: 360.0,
        };
        let left_target = FloatRect {
            left: 100.0,
            top: 300.0,
            right: 160.0,
            bottom: 360.0,
        };
        assert_eq!(
            dock_genie_direction(source, bottom_target),
            DockGenieDirection::Bottom
        );
        assert_eq!(
            dock_genie_direction(source, right_target),
            DockGenieDirection::Right
        );
        assert_eq!(
            dock_genie_direction(source, left_target),
            DockGenieDirection::Left
        );
        assert_eq!(
            dock_genie_mesh_dimensions(source, right_target),
            (DOCK_GENIE_GRID_MAIN, DOCK_GENIE_GRID_CROSS)
        );
    }

    #[test]
    fn side_genie_uses_a_two_dimensional_mesh_and_tapers_toward_the_icon() {
        let source = FloatRect {
            left: 200.0,
            top: 100.0,
            right: 900.0,
            bottom: 600.0,
        };
        let target = FloatRect {
            left: 940.0,
            top: 300.0,
            right: 1000.0,
            bottom: 360.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        assert_eq!(
            (columns, rows),
            (DOCK_GENIE_GRID_MAIN, DOCK_GENIE_GRID_CROSS)
        );
        let mesh = dock_genie_mesh(source, target, 0.5);
        let left_top = mesh_vertex(&mesh, columns, 0, 0);
        let left_bottom = mesh_vertex(&mesh, columns, rows, 0);
        let right_top = mesh_vertex(&mesh, columns, 0, columns);
        let right_bottom = mesh_vertex(&mesh, columns, rows, columns);
        assert!(left_bottom.1 - left_top.1 > right_bottom.1 - right_top.1);
    }
    #[test]
    fn dock_metric_layout_keeps_the_icon_inside_the_adaptive_dock_height() {
        let defaults = dock_metric_layout(68, 53, 100, 6, 3.0).unwrap();
        assert_eq!(defaults[0], 222.0);
        assert_eq!(defaults[1], 159.0);
        assert_eq!(defaults[2], 300.0);
        assert_eq!(defaults[3], 18.0);
        let clamped = dock_metric_layout(68, 96, 40, 99, 2.0).unwrap();
        assert_eq!(clamped[1], 128.0);
        assert_eq!(clamped[2], 128.0);
        assert_eq!(clamped[3], 96.0);
        assert!(dock_metric_layout(68, 53, 100, 6, 0.0).is_err());
    }

    #[test]
    fn dock_reflection_scales_with_strength_and_disables_at_zero() {
        assert_eq!(dock_reflection_layout(159.0, 0, 4.0), [0.0, 0.0]);
        let soft = dock_reflection_layout(159.0, 40, 4.0);
        let strong = dock_reflection_layout(159.0, 80, 4.0);
        assert!(strong[0] > soft[0]);
        assert!((soft[0] - 67.6).abs() < 0.01);
        assert!((strong[0] - 131.2).abs() < 0.01);
        assert!(strong[1] > soft[1] && strong[1] <= 1.0);
    }

    #[test]
    fn dock_preview_size_keeps_the_radius_within_half_the_height() {
        let standard = dock_preview_size(184, 116, 14, 3.0).unwrap();
        assert_eq!(standard, [552.0, 348.0, 42.0]);
        assert_eq!(dock_preview_size(184, 116, 28, 2.0).unwrap()[2], 56.0);
        assert!(dock_preview_size(184, 116, 14, -1.0).is_err());
    }

    #[test]
    fn dock_minimize_profile_packs_speed_and_frame_wait() {
        assert_eq!(dock_minimize_profile(100, 2, false), (2i64 << 32) | 100);
        assert_eq!(dock_minimize_profile(300, 9, false), (6i64 << 32) | 300);
        assert_eq!(dock_minimize_profile(100, 0, true), 33);
        assert_eq!(dock_minimize_profile(25, 0, true), 10);
    }

    #[test]
    fn dock_minimize_effect_ids_round_trip_through_the_enum_table() {
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Genie")
                .unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Scale")
                .unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Suck").unwrap(),
            0
        );
        assert!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Nope").is_ok()
        );
    }

    #[test]
    fn workbench_state_preserves_order_and_selection() {
        let empty = r#"{"apps":[],"selected":null}"#;
        let one = workbench_transition(empty, WORKBENCH_ACTION_ADD, "com.example.one@0").unwrap();
        let two = workbench_transition(&one, WORKBENCH_ACTION_ADD, "com.example.two@0").unwrap();
        assert_eq!(
            workbench_identities(&two).unwrap(),
            "com.example.one@0\ncom.example.two@0"
        );
        let selected =
            workbench_transition(&two, WORKBENCH_ACTION_SELECT, "com.example.two@0").unwrap();
        assert_eq!(
            workbench_selected_identity(&selected).unwrap(),
            "com.example.two@0"
        );
        let removed =
            workbench_transition(&selected, WORKBENCH_ACTION_REMOVE, "com.example.two@0").unwrap();
        assert_eq!(workbench_identities(&removed).unwrap(), "com.example.one@0");
        assert_eq!(workbench_selected_identity(&removed).unwrap(), "");
    }

    #[test]
    fn workbench_requires_added_apps_before_selection() {
        let empty = r#"{"apps":[],"selected":null}"#;
        let error = workbench_transition(empty, WORKBENCH_ACTION_SELECT, "com.example.missing@0")
            .unwrap_err();
        assert!(error.contains("must be added"));
    }

    #[test]
    fn workbench_rejects_identities_without_a_valid_user() {
        let empty = r#"{"apps":[],"selected":null}"#;
        for invalid in [
            "com.example.one",
            "com.example.one@",
            "com.example.one@-1",
            "com.example.one@no-user",
            "@0",
            "com.example.one@0@1",
        ] {
            assert!(
                workbench_transition(empty, WORKBENCH_ACTION_ADD, invalid).is_err(),
                "identity should be rejected: {invalid}"
            );
        }
    }

    #[test]
    fn workbench_keeps_same_package_across_users_separate() {
        let empty = r#"{"apps":[],"selected":null}"#;
        let state =
            workbench_transition(empty, WORKBENCH_ACTION_ADD, "com.example.shared@0").unwrap();
        let state =
            workbench_transition(&state, WORKBENCH_ACTION_ADD, "com.example.shared@12").unwrap();
        assert_eq!(
            workbench_identities(&state).unwrap(),
            "com.example.shared@0\ncom.example.shared@12"
        );
        let removed =
            workbench_transition(&state, WORKBENCH_ACTION_REMOVE, "com.example.shared@0").unwrap();
        assert_eq!(
            workbench_identities(&removed).unwrap(),
            "com.example.shared@12"
        );
    }
}
