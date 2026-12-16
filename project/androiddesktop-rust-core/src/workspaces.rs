use super::{jni_int_array, jni_read_int_array};
use jni::objects::{JClass, JIntArray};
use jni::sys::{jint, jintArray};
use jni::JNIEnv;
use std::collections::BTreeSet;

// Stable workspace IDs keep the remembered focus and tab groups valid after
// empty workspaces disappear. A trailing empty workspace is always available.
fn transition(current: i32, previous: i32, occupied: &[i32], action: i32) -> Vec<i32> {
    let mut spaces: BTreeSet<i32> = occupied.iter().copied().collect();
    spaces.insert(current);
    let last = *spaces.last().unwrap();
    if occupied.contains(&last) {
        spaces.insert(last + 1);
    }
    let destination = match action {
        -1 => spaces.range(..current).next_back().copied(),
        -2 => spaces.range((current + 1)..).next().copied(),
        -3 => (previous >= 0).then_some(previous),
        id => spaces.get(&id).copied(),
    }
    .unwrap_or(current);
    let history = if destination == current { previous } else { current };
    let mut result = vec![destination, history];
    result.extend(spaces);
    result
}

#[cfg(test)]
mod tests {
    use super::transition;
    use crate::niri::*;
    use crate::shortcut_default;
    use std::collections::HashSet;

    #[test]
    fn niri_space_history_and_empty_tail() {
        assert_eq!(transition(0, -1, &[], -2), [0, -1, 0]);
        assert_eq!(transition(0, -1, &[0, 0], -2), [1, 0, 0, 1]);
        assert_eq!(transition(4, 0, &[0, 4], -3), [0, 4, 0, 4, 5]);
        assert_eq!(transition(5, 4, &[0, 4], -1), [4, 5, 0, 4, 5]);
    }

    #[test]
    fn niri_default_bindings_are_unique() {
        for base in [0, 1000] {
            let mut seen = HashSet::new();
            for index in 0..68 {
                assert!(seen.insert(shortcut_default(base + index).unwrap()), "{index}");
            }
        }
    }

    #[test]
    fn niri_center_and_maximize_round_trip() {
        let state = niri_empty_state(1012, 612, 12);
        let half = niri_transition(&state, &[1], NIRI_ACTION_ADD, 1, -1, 1, 2, 2, 1012, 612, 12).unwrap();
        let apply = |s: &[i32], action| {
            niri_transition(s, &[1], action, 0, 0, 0, 0, 0, 1012, 612, 12).unwrap()
        };
        let centered = apply(&half, NIRI_ACTION_CENTER_COLUMN);
        assert_eq!(centered[2], -250);
        assert_eq!(niri_layout(&centered, &[1], 1012, 612, 12).unwrap(), centered);
        let full = apply(&half, NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN);
        assert_eq!(niri_snapshot(&full).unwrap().windows[0].bounds.width(), 988);
        assert_eq!(apply(&full, NIRI_ACTION_TOGGLE_MAXIMIZE_COLUMN), half);
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workspacePlan(
    mut env: JNIEnv,
    _class: JClass,
    current: jint,
    previous: jint,
    occupied: JIntArray,
    action: jint,
) -> jintArray {
    match jni_read_int_array(&env, &occupied) {
        Ok(ids) => jni_int_array(
            &mut env,
            &transition(current, previous, &ids, action),
            "workspace plan",
        ),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}
