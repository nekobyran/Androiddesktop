//! Integration coverage for the browser bookmark/history document.

use androiddesktop_core::{
    browser_library_empty_state, browser_library_entries, browser_library_normalize_url,
    browser_library_query, browser_library_transition, BrowserLibraryEntry, BrowserLibraryState,
    BrowserLibraryTransition, BROWSER_LIBRARY_ACTION_BOOKMARK_ADD,
    BROWSER_LIBRARY_ACTION_BOOKMARK_CLEAR, BROWSER_LIBRARY_ACTION_BOOKMARK_EDIT,
    BROWSER_LIBRARY_ACTION_BOOKMARK_REMOVE, BROWSER_LIBRARY_ACTION_HISTORY_CLEAR,
    BROWSER_LIBRARY_ACTION_HISTORY_REMOVE, BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
    BROWSER_LIBRARY_COLLECTION_BOOKMARKS, BROWSER_LIBRARY_COLLECTION_HISTORY,
};
use serde_json::Value;

fn transition(
    state: &str,
    action: i32,
    url: &str,
    title: &str,
    timestamp: i64,
    old_url: &str,
) -> Result<String, String> {
    browser_library_transition(BrowserLibraryTransition {
        state_json: state,
        action,
        url,
        title,
        timestamp,
        old_url,
    })
}

fn add(state: &str, url: &str, title: &str, timestamp: i64) -> String {
    transition(
        state,
        BROWSER_LIBRARY_ACTION_BOOKMARK_ADD,
        url,
        title,
        timestamp,
        "",
    )
    .unwrap()
}

fn entries(state: &str, collection: i32) -> Vec<BrowserLibraryEntry> {
    serde_json::from_str(&browser_library_entries(state, collection).unwrap()).unwrap()
}

fn titles(state: &str, collection: i32) -> Vec<String> {
    entries(state, collection)
        .into_iter()
        .map(|entry| entry.title)
        .collect()
}

#[test]
fn empty_state_is_the_valid_starting_document() {
    let state = browser_library_empty_state();
    let decoded: BrowserLibraryState = serde_json::from_str(&state).unwrap();
    assert!(decoded.bookmarks.is_empty() && decoded.history.is_empty());
    assert!(entries(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS).is_empty());
    assert!(entries(&state, BROWSER_LIBRARY_COLLECTION_HISTORY).is_empty());
}

#[test]
fn both_collections_stay_independent_through_a_full_edit_cycle() {
    let state = add(
        &browser_library_empty_state(),
        "https://fixture.example/alpha",
        "Alpha",
        100,
    );
    let state = transition(
        &state,
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
        "https://fixture.example/beta",
        "Beta",
        200,
        "",
    )
    .unwrap();
    assert_eq!(
        titles(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS),
        ["Alpha"]
    );
    assert_eq!(titles(&state, BROWSER_LIBRARY_COLLECTION_HISTORY), ["Beta"]);

    let state = transition(
        &state,
        BROWSER_LIBRARY_ACTION_BOOKMARK_REMOVE,
        "https://fixture.example/alpha",
        "",
        0,
        "",
    )
    .unwrap();
    assert_eq!(titles(&state, BROWSER_LIBRARY_COLLECTION_HISTORY), ["Beta"]);
    assert!(entries(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS).is_empty());

    let state = transition(&state, BROWSER_LIBRARY_ACTION_HISTORY_CLEAR, "", "", 0, "").unwrap();
    assert!(entries(&state, BROWSER_LIBRARY_COLLECTION_HISTORY).is_empty());
    assert!(transition(
        &state,
        BROWSER_LIBRARY_ACTION_HISTORY_REMOVE,
        "https://fixture.example/beta",
        "",
        0,
        ""
    )
    .is_err());
}

#[test]
fn search_is_case_insensitive_over_unicode_titles_and_urls() {
    let state = add(
        &browser_library_empty_state(),
        "https://fixture.example/Wiki/Straße",
        "Straßenkarte",
        1,
    );
    let state = add(&state, "https://fixture.example/other", "OTHER", 2);

    let page: Value = serde_json::from_str(
        &browser_library_query(
            &state,
            BROWSER_LIBRARY_COLLECTION_BOOKMARKS,
            "STRAßE",
            0,
            10,
        )
        .unwrap(),
    )
    .unwrap();
    assert_eq!(page["total"], 1);
    assert_eq!(page["entries"][0]["title"], "Straßenkarte");

    let by_url: Value = serde_json::from_str(
        &browser_library_query(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS, "WIKI", 0, 10)
            .unwrap(),
    )
    .unwrap();
    assert_eq!(by_url["total"], 1);
    let empty: Value = serde_json::from_str(
        &browser_library_query(
            &state,
            BROWSER_LIBRARY_COLLECTION_BOOKMARKS,
            "absent",
            0,
            10,
        )
        .unwrap(),
    )
    .unwrap();
    assert_eq!(empty["total"], 0);
    assert!(empty["entries"].as_array().unwrap().is_empty());
}

#[test]
fn history_revisit_updates_title_and_time_and_moves_to_front() {
    let state = transition(
        &browser_library_empty_state(),
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
        "https://fixture.example/one",
        "First",
        10,
        "",
    )
    .unwrap();
    let state = transition(
        &state,
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
        "https://fixture.example/two",
        "Second",
        20,
        "",
    )
    .unwrap();
    let state = transition(
        &state,
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
        "https://fixture.example/one",
        "First revisited",
        30,
        "",
    )
    .unwrap();

    let history = entries(&state, BROWSER_LIBRARY_COLLECTION_HISTORY);
    assert_eq!(history.len(), 2);
    assert_eq!(history[0].url, "https://fixture.example/one");
    assert_eq!(history[0].timestamp, 30);
    assert_eq!(
        titles(&state, BROWSER_LIBRARY_COLLECTION_HISTORY),
        ["First revisited", "Second"]
    );
}

#[test]
fn history_visit_without_a_title_keeps_the_previous_title() {
    let state = transition(
        &browser_library_empty_state(),
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
        "https://fixture.example/page",
        "Loaded title",
        10,
        "",
    )
    .unwrap();
    let state = transition(
        &state,
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
        "https://fixture.example/page",
        "   ",
        20,
        "",
    )
    .unwrap();
    let history = entries(&state, BROWSER_LIBRARY_COLLECTION_HISTORY);
    assert_eq!(history[0].title, "Loaded title");
    assert_eq!(history[0].timestamp, 20);
}

#[test]
fn query_pagination_reports_total_and_honours_offset_and_limit() {
    let state = add(
        &browser_library_empty_state(),
        "https://fixture.example/1",
        "One",
        1,
    );
    let state = add(&state, "https://fixture.example/2", "Two", 2);
    let state = add(&state, "https://fixture.example/3", "Three", 3);
    let state = add(&state, "https://fixture.example/4", "Four", 4);
    let state = add(&state, "https://fixture.example/5", "Five", 5);

    let first: Value = serde_json::from_str(
        &browser_library_query(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS, "", 0, 2).unwrap(),
    )
    .unwrap();
    assert_eq!(first["total"], 5);
    assert_eq!(first["offset"], 0);
    assert_eq!(first["entries"].as_array().unwrap().len(), 2);

    let second: Value = serde_json::from_str(
        &browser_library_query(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS, "", 2, 2).unwrap(),
    )
    .unwrap();
    assert_eq!(second["total"], 5);
    assert_eq!(second["offset"], 2);
    assert_eq!(second["entries"].as_array().unwrap().len(), 2);
    assert_ne!(first["entries"][0]["url"], second["entries"][0]["url"]);

    let past_end: Value = serde_json::from_str(
        &browser_library_query(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS, "", 9, 2).unwrap(),
    )
    .unwrap();
    assert_eq!(past_end["total"], 5);
    assert_eq!(past_end["offset"], 5);
    assert!(past_end["entries"].as_array().unwrap().is_empty());

    assert!(
        browser_library_query(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS, "", -1, 10).is_err()
    );
    assert!(
        browser_library_query(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS, "", 0, -5).is_err()
    );
}

#[test]
fn bookmark_edit_moves_the_old_url_and_rejects_a_collision() {
    let state = add(
        &browser_library_empty_state(),
        "https://fixture.example/old",
        "Old",
        1,
    );
    let state = add(&state, "https://fixture.example/keep", "Keep", 2);

    let edited = transition(
        &state,
        BROWSER_LIBRARY_ACTION_BOOKMARK_EDIT,
        "https://fixture.example/new",
        "New",
        3,
        "https://fixture.example/old",
    )
    .unwrap();
    let bookmarks = entries(&edited, BROWSER_LIBRARY_COLLECTION_BOOKMARKS);
    assert_eq!(bookmarks.len(), 2);
    assert_eq!(bookmarks[0].url, "https://fixture.example/new");
    assert_eq!(bookmarks[0].title, "New");
    assert!(bookmarks
        .iter()
        .all(|entry| entry.url != "https://fixture.example/old"));

    assert!(transition(
        &edited,
        BROWSER_LIBRARY_ACTION_BOOKMARK_EDIT,
        "https://fixture.example/keep",
        "Clash",
        4,
        "https://fixture.example/new"
    )
    .is_err());
    assert!(transition(
        &edited,
        BROWSER_LIBRARY_ACTION_BOOKMARK_EDIT,
        "https://fixture.example/keep",
        "Missing",
        4,
        "https://fixture.example/absent"
    )
    .is_err());
}

#[test]
fn remove_and_clear_delete_only_single_entries() {
    let state = add(
        &browser_library_empty_state(),
        "https://fixture.example/a",
        "A",
        1,
    );
    let state = add(&state, "https://fixture.example/b", "B", 2);

    let removed = transition(
        &state,
        BROWSER_LIBRARY_ACTION_BOOKMARK_REMOVE,
        "https://fixture.example/a",
        "",
        0,
        "",
    )
    .unwrap();
    assert_eq!(
        titles(&removed, BROWSER_LIBRARY_COLLECTION_BOOKMARKS),
        ["B"]
    );
    assert!(transition(
        &removed,
        BROWSER_LIBRARY_ACTION_BOOKMARK_REMOVE,
        "https://fixture.example/a",
        "",
        0,
        ""
    )
    .is_err());

    let cleared = transition(
        &removed,
        BROWSER_LIBRARY_ACTION_BOOKMARK_CLEAR,
        "",
        "",
        0,
        "",
    )
    .unwrap();
    assert!(entries(&cleared, BROWSER_LIBRARY_COLLECTION_BOOKMARKS).is_empty());
}

#[test]
fn stored_document_reopens_with_both_collections_intact() {
    let state = add(
        &browser_library_empty_state(),
        "https://fixture.example/saved",
        "Saved",
        7,
    );
    let state = transition(
        &state,
        BROWSER_LIBRARY_ACTION_HISTORY_VISIT,
        "https://fixture.example/seen",
        "Seen",
        8,
        "",
    )
    .unwrap();

    let reopened: BrowserLibraryState = serde_json::from_str(&state).unwrap();
    assert_eq!(reopened.bookmarks.len(), 1);
    assert_eq!(reopened.history.len(), 1);
    assert_eq!(reopened.bookmarks[0].title, "Saved");
    assert_eq!(reopened.history[0].title, "Seen");
    assert!(serde_json::from_str::<BrowserLibraryState>("not json").is_err());
    assert!(serde_json::from_str::<BrowserLibraryState>(r#"{"bookmarks":[]}"#).is_err());
}

#[test]
fn only_http_pages_are_accepted_and_identity_keeps_query_and_fragment() {
    assert_eq!(
        browser_library_normalize_url("  https://fixture.example/a?b=1#c  ").unwrap(),
        "https://fixture.example/a?b=1#c"
    );
    assert!(browser_library_normalize_url("file:///sdcard/page.html").is_err());
    assert!(browser_library_normalize_url("about:blank").is_err());
    assert!(browser_library_normalize_url("fixture.example/page").is_err());
    assert!(browser_library_normalize_url("https:///missing-host").is_err());
    assert!(browser_library_normalize_url("https://spa ced.example").is_err());
    assert!(browser_library_normalize_url("   ").is_err());

    // The query and fragment are part of the identity, so two variants stay two bookmarks.
    let state = add(
        &browser_library_empty_state(),
        "https://fixture.example/a?b=1",
        "With query",
        1,
    );
    let state = add(
        &state,
        "https://fixture.example/a?b=1#c",
        "With fragment",
        2,
    );
    let bookmarks = entries(&state, BROWSER_LIBRARY_COLLECTION_BOOKMARKS);
    assert_eq!(bookmarks.len(), 2);
    assert_eq!(bookmarks[0].url, "https://fixture.example/a?b=1");
    assert_eq!(bookmarks[1].url, "https://fixture.example/a?b=1#c");
}
