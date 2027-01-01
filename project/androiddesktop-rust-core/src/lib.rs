use androiddesktop_pairing_core::{server_finish, server_start, tls_binding};
use jni::objects::{JClass, JFloatArray, JIntArray, JLongArray, JObject, JObjectArray, JString};
use jni::sys::{
    jboolean, jfloat, jfloatArray, jint, jintArray, jlong, jlongArray, jobjectArray, jstring,
    JNI_FALSE, JNI_TRUE,
};

use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use std::net::IpAddr;
#[cfg(target_os = "android")]
mod android_bitmap;
#[cfg(target_os = "android")]
mod wallpaper_mask;
mod archives;
mod browser_library;
mod desktop_core_jni;
pub use desktop_core_jni::*;
mod desktop_identity_migration;
mod dock_windows;
mod editor_search;
mod file_signature;
mod hegimi_actions;
mod hegimi_memory;
mod hegimi_codex_files;
mod hegimi_goals;
mod hegimi_markdown;
mod niri;
mod niri_drag;
mod niri_gesture;
mod segment_raster;
mod stage_parallel;
mod shell_sampler;
mod workspaces;
mod window_resource;
mod window_resource_jni;
pub use desktop_identity_migration::{desktop_items_migrate_v1, workbench_migrate_v1};
pub use dock_windows::dock_window_plan;
mod display_profiles;
pub mod office;
mod office_jni;
#[cfg(unix)]
pub mod terminal_pty;

mod desktop_app_widgets;
pub use desktop_app_widgets::{
    app_widgets_normalize, app_widgets_transition, AppWidgetPending, AppWidgetRecord,
    AppWidgetStage, AppWidgetState,
};
mod desktop_widgets;
pub use desktop_widgets::{
    desktop_widget_clamp_position, desktop_widget_data, desktop_widget_ids,
    desktop_widgets_normalize, desktop_widgets_transition,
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
pub const DESKTOP_ITEM_ACTION_REORDER_CHILD: i32 = 10;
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

/// Keep valid cells occupied before relocating duplicates or out-of-bounds items.
/// Decode and encode once per layout change, including full desktops.
fn desktop_items_fit_grid(
    state_json: &str,
    columns: i32,
    rows: i32,
    old: [i32; 3],
    new: [i32; 3],
) -> Result<String, String> {
    let mut items = desktop_items_decode(state_json)?;
    let [old_x, old_y, old_pad] = old;
    let [pitch_x, pitch_y, pad] = new;
    let mut occupied = vec![false; (columns * rows) as usize];
    let mut displaced = Vec::new();
    for item in items.iter_mut().filter(|item| item.parent_folder_id.is_none()) {
        let col = (item.x - old_pad + old_x / 2) / old_x;
        let row = (item.y - old_pad + old_y / 2) / old_y;
        if (0..columns).contains(&col) && (0..rows).contains(&row) {
            let index = (row * columns + col) as usize;
            if !occupied[index] {
                occupied[index] = true;
                item.x = pad + col * pitch_x;
                item.y = pad + row * pitch_y;
                continue;
            }
        }
        displaced.push(item);
    }
    let mut free = occupied.iter().enumerate().filter(|(_, used)| !**used);
    for item in displaced {
        let (cell, _) = free.next().ok_or("Desktop grid is full")?;
        item.x = pad + cell as i32 % columns * pitch_x;
        item.y = pad + cell as i32 / columns * pitch_y;
    }
    desktop_items_encode(&items)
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
        DESKTOP_ITEM_ACTION_REORDER_CHILD => {
            let from = items.iter().position(|item| item.id == id)
                .ok_or_else(|| "Missing folder child".to_string())?;
            let to = items.iter().position(|item| item.id == parent_folder_id)
                .ok_or_else(|| "Missing target child".to_string())?;
            if items[from].parent_folder_id.is_none()
                || items[from].parent_folder_id != items[to].parent_folder_id
            {
                return Err("Reorder requires children of one folder".to_string());
            }
            let item = items.remove(from);
            items.insert(to, item);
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
                || items[target_index].parent_folder_id.is_some()
            {
                return Err("Folder merge requires a leaf and a root target".to_string());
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
        CUSTOMIZATION_WALLPAPER_CROSSFADE_MS => 0..=5000,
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
        CUSTOMIZATION_DESKTOP_COLUMNS | CUSTOMIZATION_DESKTOP_ROWS => 3..=24,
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
            "Niri" => 3,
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
    // The niri keymap reserves Mod+digits for workspaces. Keep saved custom bindings intact.
    let niri = action >= 1000;
    let action = if niri { action - 1000 } else { action };
    let packed = match action {
        4 | 5 if niri => shortcut_pack(21 + action - 4, true, false, false, true),
        15..=18 if niri => shortcut_pack(8 + action - 15, false, true, false, true),
        49..=57 => shortcut_pack(8 + action - 49, false, !niri, false, true),
        58..=66 => shortcut_pack(8 + action - 58, true, false, false, true),
        0 => shortcut_pack(32, false, false, false, true),
        1 => shortcut_pack(43, false, false, false, true),
        2 => shortcut_pack(21, false, false, false, true),
        3 => shortcut_pack(22, false, false, false, true),
        4 => shortcut_pack(21, true, false, false, false),
        5 => shortcut_pack(22, true, false, false, false),
        6 => shortcut_pack(34, false, false, true, true),
        7 => shortcut_pack(41, false, true, false, false),
        8 => shortcut_pack(45, false, false, false, true),
        9 => shortcut_pack(50, false, false, false, true),
        10 => shortcut_pack(50, false, false, true, true),
        11 => shortcut_pack(19, false, false, false, true),
        12 => shortcut_pack(20, false, false, false, true),
        13 => shortcut_pack(19, true, false, false, true),
        14 => shortcut_pack(20, true, false, false, true),
        15 => shortcut_pack(8, false, false, false, true),
        16 => shortcut_pack(9, false, false, false, true),
        17 => shortcut_pack(10, false, false, false, true),
        18 => shortcut_pack(11, false, false, false, true),
        19 => shortcut_pack(8, false, false, true, true),
        20 => shortcut_pack(9, false, false, true, true),
        21 => shortcut_pack(10, false, false, true, true),
        22 => shortcut_pack(11, false, false, true, true),
        23 => shortcut_pack(122, false, false, false, true), // FocusFirst
        24 => shortcut_pack(123, false, false, false, true), // FocusLast
        25 => shortcut_pack(122, true, false, false, true), // MoveFirst
        26 => shortcut_pack(123, true, false, false, true), // MoveLast
        27 => shortcut_pack(31, false, false, false, true), // CenterColumn
        28 => shortcut_pack(31, true, false, false, true), // CenterVisible
        29 => shortcut_pack(46, false, false, false, true), // CycleWidth
        30 => shortcut_pack(46, false, false, true, true), // CycleWidthBack
        31 => shortcut_pack(46, true, false, true, true), // CycleHeight
        32 => shortcut_pack(46, true, false, false, true), // ResetHeight
        33 => shortcut_pack(34, false, false, false, true), // MaximizeColumn
        34 => shortcut_pack(70, false, false, false, true), // GrowWidth
        35 => shortcut_pack(69, false, false, false, true), // ShrinkWidth
        36 => shortcut_pack(70, false, false, true, true), // GrowHeight
        37 => shortcut_pack(69, false, false, true, true), // ShrinkHeight
        38 => shortcut_pack(55, false, false, false, true), // ConsumeWindow
        39 => shortcut_pack(56, false, false, false, true), // ExpelWindow
        40 => shortcut_pack(71, false, false, false, true), // ConsumeLeft
        41 => shortcut_pack(72, false, false, false, true), // ConsumeRight
        42 => shortcut_pack(92, false, false, false, true), // WorkspaceUp
        43 => shortcut_pack(93, false, false, false, true), // WorkspaceDown
        44 => shortcut_pack(92, true, false, false, true), // MoveWorkspaceUp
        45 => shortcut_pack(93, true, false, false, true), // MoveWorkspaceDown
        46 => shortcut_pack(61, false, false, false, true), // WorkspacePrevious
        47 => shortcut_pack(62, false, false, false, true), // Overview
        48 => shortcut_pack(51, false, false, false, true), // ToggleTabs
        67 => shortcut_pack(68, false, false, false, true), // Scratchpad
        68 => shortcut_pack(34, true, false, false, true), // Expand column to available width
        69 => shortcut_pack(41, false, false, false, true), // Maximize window to edges
        70 => shortcut_pack(76, false, false, true, true), // Show shortcut map
        71 | 72 => shortcut_pack(21 + action - 71, false, false, true, true), // Swap and follow
        73 | 74 => shortcut_pack(21 + action - 73, true, false, true, true), // Swap in place
        75 | 76 => shortcut_pack(19 + action - 75, false, false, true, true), // Window or workspace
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

fn jni_read_int_array(env: &JNIEnv, array: &JIntArray) -> Result<Vec<i32>, String> {
    let length = env.get_array_length(array).map_err(|e| e.to_string())?;
    let mut values = vec![0; length as usize];
    env.get_int_array_region(array, 0, &mut values)
        .map_err(|e| e.to_string())?;
    Ok(values)
}

#[cfg(test)]
mod tests;
