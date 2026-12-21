use super::{jni_int_array, jni_read_int_array};
use jni::objects::{JClass, JIntArray};
use jni::sys::{jboolean, jint, jintArray};
use jni::JNIEnv;
use std::collections::BTreeSet;

// Stable workspace IDs keep the remembered focus and tab groups valid after
// empty workspaces disappear. A trailing empty workspace is always available.
fn plan_with_edges(
    current: i32,
    previous: i32,
    occupied: &[i32],
    action: i32,
    order: &[i32],
    moving: i32,
    target_index: i32,
    above_first: bool,
) -> Vec<i32> {
    let occupied: BTreeSet<i32> = occupied.iter().copied().collect();
    let mut next_id = order
        .iter()
        .copied()
        .chain(occupied.iter().copied())
        .chain(std::iter::once(current))
        .max()
        .map_or(0, |id| id + 1);

    let mut seen = BTreeSet::new();
    let mut ids = Vec::with_capacity(order.len() + occupied.len() + 2);
    for &id in order {
        if seen.insert(id) {
            ids.push(id);
        }
    }
    let mut missing = occupied.clone();
    missing.insert(current);
    for id in missing {
        if seen.insert(id) {
            ids.push(id);
        }
    }

    if moving >= 0 {
        if let Some(index) = ids.iter().position(|&id| id == moving) {
            ids.remove(index);
            let target = (target_index.max(0) as usize).min(ids.len());
            ids.insert(target, moving);
        }
    }

    let last_index = ids.len().saturating_sub(1);
    ids = ids
        .into_iter()
        .enumerate()
        .filter_map(|(index, id)| {
            (index == last_index || (above_first && index == 0) || id == current || occupied.contains(&id))
                .then_some(id)
        })
        .collect();
    if occupied.contains(ids.last().unwrap()) {
        ids.push(next_id);
        next_id += 1;
    }
    if above_first {
        if occupied.is_empty() {
            // The single empty workspace must still own the current focus and viewport.
            ids.clear();
            ids.push(current);
        } else if occupied.contains(&ids[0]) {
            ids.insert(0, next_id);
            next_id += 1;
        }
    }

    let inserted = if moving < 0 && matches!(action, -4 | -5) {
        let reference = if target_index >= 0 { target_index } else { current };
        let index = ids
            .iter()
            .position(|&id| id == reference)
            .or_else(|| ids.iter().position(|&id| id == current))
            .unwrap();
        let target = if action == -4 { index } else { index + 1 };
        let edge = match action {
            -4 if above_first && index == 1 => Some(ids[0]),
            -5 if above_first && target == ids.len() - 1 => ids.last().copied(),
            _ => None,
        };
        Some(edge.unwrap_or_else(|| {
            ids.insert(target, next_id);
            next_id
        }))
    } else {
        None
    };

    let destination = if let Some(id) = inserted {
        id
    } else if moving >= 0 {
        current
    } else {
        let index = ids.iter().position(|&id| id == current).unwrap();
        match action {
            -1 => index.checked_sub(1).map_or(current, |previous| ids[previous]),
            -2 => ids.get(index + 1).copied().unwrap_or(current),
            -3 if previous >= 0 && ids.contains(&previous) => previous,
            id if id >= 0 && ids.contains(&id) => id,
            _ => current,
        }
    };
    let history = if destination == current { previous } else { current };
    let mut result = vec![destination, history];
    result.extend(ids);
    result
}

#[cfg(test)]
fn workspace_plan(
    current: i32,
    previous: i32,
    occupied: &[i32],
    action: i32,
    order: &[i32],
    moving: i32,
    target_index: i32,
) -> Vec<i32> {
    plan_with_edges(current, previous, occupied, action, order, moving, target_index, false)
}

#[cfg(test)]
fn transition(current: i32, previous: i32, occupied: &[i32], action: i32) -> Vec<i32> {
    workspace_plan(current, previous, occupied, action, &[], -1, -1)
}

#[cfg(test)]
mod tests {
    use super::{plan_with_edges, transition, workspace_plan};
    use crate::niri::*;
    use crate::shortcut_default;
    use std::collections::HashSet;

    #[test]
    fn niri_workspace_edges_are_stable_and_refill_after_move() {
        let initial = plan_with_edges(0, -1, &[0], -1, &[], -1, -1, true);
        assert_eq!(initial, [2, 0, 2, 0, 1]);
        let ids = &initial[2..];
        assert_eq!(plan_with_edges(2, 0, &[0], -3, ids, -1, -1, true), [0, 2, 2, 0, 1]);
        assert_eq!(plan_with_edges(0, -1, &[0], -4, ids, -1, 0, true), initial);
        assert_eq!(plan_with_edges(0, -1, &[0], -5, ids, -1, 0, true), [1, 0, 2, 0, 1]);
        let filled = plan_with_edges(2, 0, &[0, 2], 2, ids, -1, -1, true);
        assert_eq!(filled, [2, 0, 3, 2, 0, 1]);
        assert_eq!(plan_with_edges(0, 2, &[0], 0, &filled[2..], -1, -1, true), [0, 2, 3, 0, 1]);
    }

    #[test]
    fn niri_workspace_edges_toggle_reorder_and_collapse() {
        let ids = [4, 1, 2, 3];
        assert_eq!(plan_with_edges(2, 1, &[1, 2], 2, &ids, 2, 1, true), [2, 1, 4, 2, 1, 3]);
        assert_eq!(plan_with_edges(2, 1, &[1, 2], 2, &ids, -1, -1, false), [2, 1, 1, 2, 3]);
        assert_eq!(plan_with_edges(4, 1, &[1, 2], 4, &ids, -1, -1, false), [4, 1, 4, 1, 2, 3]);
        for id in ids {
            assert_eq!(plan_with_edges(id, -1, &[], -1, &ids, -1, -1, true), [id, -1, id]);
        }
    }

    #[test]
    fn niri_space_history_and_empty_tail() {
        assert_eq!(transition(0, -1, &[], -2), [0, -1, 0]);
        assert_eq!(transition(0, -1, &[0, 0], -2), [1, 0, 0, 1]);
        assert_eq!(transition(4, 0, &[0, 4], -3), [0, 4, 0, 4, 5]);
        assert_eq!(transition(5, 4, &[0, 4], -1), [4, 5, 0, 4, 5]);
    }

    #[test]
    fn niri_workspace_order_actions_and_previous_validation() {
        assert_eq!(
            workspace_plan(5, 4, &[0, 4], -1, &[4, 0, 5], -1, -1),
            [0, 5, 4, 0, 5]
        );
        assert_eq!(
            workspace_plan(0, 5, &[0, 4], -2, &[4, 0, 5], -1, -1),
            [5, 0, 4, 0, 5]
        );
        assert_eq!(
            workspace_plan(0, 4, &[0], -3, &[0, 1], -1, -1),
            [0, 4, 0, 1]
        );
        assert_eq!(
            workspace_plan(0, 1, &[0, 1], 1, &[1, 0], -1, -1),
            [1, 0, 1, 0, 2]
        );
    }

    #[test]
    fn niri_workspace_cleanup_keeps_current_and_allocates_tail_from_old_ids() {
        assert_eq!(
            workspace_plan(1, 0, &[0], 1, &[0, 1, 3, 2], -1, -1),
            [1, 0, 0, 1, 2]
        );
        assert_eq!(
            workspace_plan(1, 0, &[0, 5], 1, &[8, 0, 1, 5], -1, -1),
            [1, 0, 0, 1, 5, 9]
        );
    }

    #[test]
    fn niri_workspace_move_clamps_index_and_preserves_history() {
        assert_eq!(
            workspace_plan(1, 0, &[0, 2], -2, &[0, 1, 2], 0, 99),
            [1, 0, 1, 2, 0, 3]
        );
        assert_eq!(
            workspace_plan(0, -1, &[0], -2, &[0, 1, 2], 2, 0),
            [0, -1, 0, 1]
        );
        assert_eq!(
            workspace_plan(0, -1, &[0, 1, 2], 0, &[0, 1, 2], 2, -5),
            [0, -1, 2, 0, 1, 3]
        );
    }

    #[test]
    fn niri_workspace_insert_uses_reference_and_reclaims_empty_slots() {
        let reordered = [2, 0, 1, 3];
        assert_eq!(
            workspace_plan(0, -1, &[0, 1, 2], -4, &reordered, -1, -1),
            [4, 0, 2, 4, 0, 1, 3]
        );
        assert_eq!(
            workspace_plan(0, -1, &[0, 1, 2], -5, &reordered, -1, -1),
            [4, 0, 2, 0, 4, 1, 3]
        );
        assert_eq!(
            workspace_plan(0, -1, &[0, 1, 2], -4, &reordered, -1, 1),
            [4, 0, 2, 0, 4, 1, 3]
        );
        assert_eq!(
            workspace_plan(0, -1, &[0, 1, 2], -5, &reordered, -1, 2),
            [4, 0, 2, 4, 0, 1, 3]
        );
        assert_eq!(
            workspace_plan(3, 1, &[0, 1, 2], -5, &[0, 1, 2, 3], -1, -1),
            [4, 3, 0, 1, 2, 3, 4]
        );
        assert_eq!(
            workspace_plan(6, 0, &[0], -4, &[5, 0], -1, -1),
            [7, 6, 0, 7, 6]
        );
        assert_eq!(
            workspace_plan(1, 0, &[0, 1], -5, &[0, 1], -1, -1),
            [3, 1, 0, 1, 3, 2]
        );
        let inserted = [2, 0, 4, 1, 3];
        assert_eq!(
            workspace_plan(4, 0, &[0, 1, 2, 4], 4, &inserted, -1, -1),
            [4, 0, 2, 0, 4, 1, 3]
        );
        assert_eq!(
            workspace_plan(4, 1, &[1, 2, 4], 4, &inserted, -1, -1),
            [4, 1, 2, 4, 1, 3]
        );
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
    order: JIntArray,
    moving: jint,
    target_index: jint,
    above_first: jboolean,
) -> jintArray {
    let ids = match jni_read_int_array(&env, &occupied) {
        Ok(ids) => ids,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let display_order = match jni_read_int_array(&env, &order) {
        Ok(ids) => ids,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_int_array(
        &mut env,
        &plan_with_edges(
            current,
            previous,
            &ids,
            action,
            &display_order,
            moving,
            target_index,
            above_first != 0,
        ),
        "workspace plan",
    )
}
