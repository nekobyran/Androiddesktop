use androiddesktop_core::dock_window_plan;
fn plan(
    ids: &[i32],
    keys: &[&str],
    flags: &[i32],
    focused: i32,
    pinned: &[&str],
    to_icon: bool,
) -> Vec<i32> {
    dock_window_plan(
        ids,
        &keys.iter().map(|s| s.to_string()).collect::<Vec<_>>(),
        flags,
        focused,
        &pinned.iter().map(|s| s.to_string()).collect::<Vec<_>>(),
        to_icon,
    )
    .unwrap()
}
#[test]
fn focused_window_keeps_one_running_icon_and_its_clone_has_another() {
    assert_eq!(
        plan(
            &[1, 2, 3],
            &["a#0", "a#0", "a#12"],
            &[0, 2, 0],
            1,
            &[],
            true
        ),
        vec![0, 2, 0, 1, 3]
    );
}
#[test]
fn pinned_target_prefers_focus_then_last_minimized_and_persists_without_window() {
    assert_eq!(
        plan(
            &[1, 2, 3],
            &["a", "a", "a"],
            &[2, 2, 0],
            3,
            &["a", "b"],
            true
        ),
        vec![2, 0, 0, 3, -1]
    );
    assert_eq!(
        plan(&[1, 2, 3], &["a", "a", "a"], &[2, 2, 0], -1, &["a"], true),
        vec![1, 0, 0, 2]
    );
}
#[test]
fn builtin_windows_share_one_app_icon_and_only_minimized_windows_get_tiles() {
    assert_eq!(
        plan(
            &[1, 2, 3],
            &["files", "files", "browser"],
            &[1, 1, 3],
            1,
            &[],
            true
        ),
        vec![0, 2, 0, 1, 3]
    );
    assert_eq!(
        plan(
            &[1, 2, 3],
            &["files", "files", "browser"],
            &[1, 1, 3],
            -1,
            &[],
            false
        ),
        vec![0, 2, 1, 2, 3, 3]
    );
}
#[test]
fn every_minimized_window_has_exactly_one_preview_when_icons_disabled() {
    assert_eq!(
        plan(
            &[1, 2, 3],
            &["a", "files", "b"],
            &[2, 3, 2],
            -1,
            &["a"],
            false
        ),
        vec![1, 2, 3, 1, 2, 3, 1, 2, 3]
    );
}
#[test]
fn running_groups_keep_first_identity_order_and_latest_target() {
    assert_eq!(
        plan(
            &[1, 2, 3, 4],
            &["a", "b", "a", "a"],
            &[0, 0, 2, 0],
            -1,
            &[],
            true
        ),
        vec![0, 2, 0, 3, 2]
    );
}
#[test]
fn pinned_foreground_retains_icon_and_minimized_focus_is_background() {
    assert_eq!(
        plan(&[1, 2], &["a", "b"], &[0, 2], 1, &["a"], true),
        vec![1, 1, 0, 1, 2]
    );
    assert_eq!(plan(&[1], &["a"], &[2], 1, &[], true), vec![0, 1, 0, 1]);
}
#[test]
fn empty_plan_is_valid() {
    assert_eq!(plan(&[], &[], &[], -1, &[], true), vec![0, 0, 0]);
}
#[test]
fn mismatched_arrays_are_rejected() {
    assert!(dock_window_plan(&[1], &[], &[0], -1, &[], true).is_err());
    assert!(dock_window_plan(&[1], &["a".into()], &[], -1, &[], true).is_err());
}
