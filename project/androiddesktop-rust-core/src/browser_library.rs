//! Bookmark and history rules for the built-in browser.
//!
//! The URL is the identity of an entry, so each collection holds a URL at most once. Bookmarks keep
//! insertion order; history is most-recent-first. Bookmarks and history never mutate each other.
//! Kotlin owns file IO only; parsing, transitions and the search/pagination contract live here.

use serde::{Deserialize, Serialize};

pub const BROWSER_LIBRARY_COLLECTION_BOOKMARKS: i32 = 0;
pub const BROWSER_LIBRARY_COLLECTION_HISTORY: i32 = 1;

pub const BROWSER_LIBRARY_ACTION_BOOKMARK_ADD: i32 = 0;
pub const BROWSER_LIBRARY_ACTION_BOOKMARK_REMOVE: i32 = 1;
pub const BROWSER_LIBRARY_ACTION_BOOKMARK_EDIT: i32 = 2;
pub const BROWSER_LIBRARY_ACTION_BOOKMARK_CLEAR: i32 = 3;
pub const BROWSER_LIBRARY_ACTION_HISTORY_VISIT: i32 = 4;
pub const BROWSER_LIBRARY_ACTION_HISTORY_REMOVE: i32 = 5;
pub const BROWSER_LIBRARY_ACTION_HISTORY_CLEAR: i32 = 6;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BrowserLibraryEntry {
    pub url: String,
    pub title: String,
    pub timestamp: i64,
}

/// Both collections must be present in a stored document. A missing field is a damaged file, so
/// decoding fails instead of silently turning it into an empty library.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BrowserLibraryState {
    pub bookmarks: Vec<BrowserLibraryEntry>,
    pub history: Vec<BrowserLibraryEntry>,
}

#[derive(Debug, Serialize)]
struct BrowserLibraryQueryPage {
    total: usize,
    offset: usize,
    entries: Vec<BrowserLibraryEntry>,
}

pub struct BrowserLibraryTransition<'a> {
    pub state_json: &'a str,
    pub action: i32,
    pub url: &'a str,
    pub title: &'a str,
    pub timestamp: i64,
    pub old_url: &'a str,
}

/// The initial document for a library that has no stored file yet.
pub fn browser_library_empty_state() -> String {
    "{\"bookmarks\":[],\"history\":[]}".to_string()
}

/// Accepts real web pages only: an http(s) scheme, a non-empty host, no embedded whitespace.
/// Path, query and fragment are preserved exactly because they stay part of the identity.
pub fn browser_library_normalize_url(raw: &str) -> Result<String, String> {
    let url = raw.trim();
    if url.is_empty() {
        return Err("browser library url cannot be blank".to_string());
    }
    let lower = url.to_ascii_lowercase();
    let scheme_len = if lower.starts_with("https://") {
        "https://".len()
    } else if lower.starts_with("http://") {
        "http://".len()
    } else {
        return Err("browser library url must be an http or https page".to_string());
    };
    if url.chars().any(char::is_whitespace) {
        return Err("browser library url cannot contain whitespace".to_string());
    }
    let after_scheme = &url[scheme_len..];
    let host_end = after_scheme
        .find(['/', '?', '#'])
        .unwrap_or(after_scheme.len());
    if host_end == 0 {
        return Err("browser library url must include a host".to_string());
    }
    Ok(url.to_string())
}

fn browser_library_collection(
    state: &BrowserLibraryState,
    collection: i32,
) -> Result<&Vec<BrowserLibraryEntry>, String> {
    match collection {
        BROWSER_LIBRARY_COLLECTION_BOOKMARKS => Ok(&state.bookmarks),
        BROWSER_LIBRARY_COLLECTION_HISTORY => Ok(&state.history),
        other => Err(format!("unknown browser library collection: {other}")),
    }
}

fn browser_library_decode(state_json: &str) -> Result<BrowserLibraryState, String> {
    serde_json::from_str(state_json)
        .map_err(|error| format!("browser library JSON invalid: {error}"))
}

fn browser_library_encode(state: &BrowserLibraryState) -> Result<String, String> {
    serde_json::to_string(state)
        .map_err(|error| format!("browser library JSON encode failed: {error}"))
}

pub fn browser_library_transition(request: BrowserLibraryTransition<'_>) -> Result<String, String> {
    let BrowserLibraryTransition {
        state_json,
        action,
        url,
        title,
        timestamp,
        old_url,
    } = request;
    let mut state = browser_library_decode(state_json)?;
    let title = title.trim();

    match action {
        BROWSER_LIBRARY_ACTION_BOOKMARK_ADD => {
            let url = browser_library_normalize_url(url)?;
            match state.bookmarks.iter().position(|entry| entry.url == url) {
                Some(index) => {
                    let existing = &mut state.bookmarks[index];
                    existing.title = title.to_string();
                    existing.timestamp = timestamp;
                }
                None => state.bookmarks.push(BrowserLibraryEntry {
                    url,
                    title: title.to_string(),
                    timestamp,
                }),
            }
        }
        BROWSER_LIBRARY_ACTION_BOOKMARK_REMOVE => {
            let url = browser_library_normalize_url(url)?;
            let index = state
                .bookmarks
                .iter()
                .position(|entry| entry.url == url)
                .ok_or_else(|| "browser bookmark does not exist".to_string())?;
            state.bookmarks.remove(index);
        }
        BROWSER_LIBRARY_ACTION_BOOKMARK_EDIT => {
            if old_url.trim().is_empty() {
                return Err("browser bookmark edit requires the previous url".to_string());
            }
            let previous = browser_library_normalize_url(old_url)?;
            let url = browser_library_normalize_url(url)?;
            let index = state
                .bookmarks
                .iter()
                .position(|entry| entry.url == previous)
                .ok_or_else(|| "browser bookmark does not exist".to_string())?;
            if url != previous
                && state
                    .bookmarks
                    .iter()
                    .enumerate()
                    .any(|(other, entry)| other != index && entry.url == url)
            {
                return Err("browser bookmark already exists for the new url".to_string());
            }
            state.bookmarks[index] = BrowserLibraryEntry {
                url,
                title: title.to_string(),
                timestamp,
            };
        }
        BROWSER_LIBRARY_ACTION_BOOKMARK_CLEAR => state.bookmarks.clear(),
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT => {
            let url = browser_library_normalize_url(url)?;
            match state.history.iter().position(|entry| entry.url == url) {
                Some(index) => {
                    // WebView reports an empty title while a page is still loading; keep the last
                    // known title until a real one arrives.
                    let existing = state.history.remove(index);
                    let title = if title.is_empty() {
                        existing.title
                    } else {
                        title.to_string()
                    };
                    state.history.insert(
                        0,
                        BrowserLibraryEntry {
                            url,
                            title,
                            timestamp,
                        },
                    );
                }
                None => state.history.insert(
                    0,
                    BrowserLibraryEntry {
                        url,
                        title: title.to_string(),
                        timestamp,
                    },
                ),
            }
        }
        BROWSER_LIBRARY_ACTION_HISTORY_REMOVE => {
            let url = browser_library_normalize_url(url)?;
            let index = state
                .history
                .iter()
                .position(|entry| entry.url == url)
                .ok_or_else(|| "browser history entry does not exist".to_string())?;
            state.history.remove(index);
        }
        BROWSER_LIBRARY_ACTION_HISTORY_CLEAR => state.history.clear(),
        other => return Err(format!("unknown browser library action: {other}")),
    }

    browser_library_encode(&state)
}

/// Ordered entries for one collection as a JSON array.
pub fn browser_library_entries(state_json: &str, collection: i32) -> Result<String, String> {
    let state = browser_library_decode(state_json)?;
    let entries = browser_library_collection(&state, collection)?;
    serde_json::to_string(entries)
        .map_err(|error| format!("browser library entries encode failed: {error}"))
}

/// Case-insensitive Unicode search over title and url with an explicit offset/limit window.
///
/// A negative offset or limit is an error and is never clamped, and the page always reports the full
/// match count so callers can paginate without guessing.
pub fn browser_library_query(
    state_json: &str,
    collection: i32,
    query: &str,
    offset: i32,
    limit: i32,
) -> Result<String, String> {
    if offset < 0 {
        return Err(format!(
            "browser library query offset must not be negative: {offset}"
        ));
    }
    if limit < 0 {
        return Err(format!(
            "browser library query limit must not be negative: {limit}"
        ));
    }
    let state = browser_library_decode(state_json)?;
    let entries = browser_library_collection(&state, collection)?;
    let needle = query.trim().to_lowercase();
    let requested = offset as usize;
    let window_end = requested.saturating_add(limit as usize);
    let mut total = 0usize;
    let mut page_entries = Vec::new();
    for entry in entries {
        if !browser_library_matches(entry, &needle) {
            continue;
        }
        let match_index = total;
        total += 1;
        if match_index >= requested && match_index < window_end {
            page_entries.push(entry.clone());
        }
    }
    let page = BrowserLibraryQueryPage {
        total,
        offset: requested.min(total),
        entries: page_entries,
    };
    serde_json::to_string(&page)
        .map_err(|error| format!("browser library query encode failed: {error}"))
}

/// Case-insensitive while keeping Unicode characters intact, because titles are user text.
fn browser_library_matches(entry: &BrowserLibraryEntry, needle: &str) -> bool {
    needle.is_empty()
        || entry.title.to_lowercase().contains(needle)
        || entry.url.to_lowercase().contains(needle)
}
