use std::collections::{HashMap, HashSet};

/// Pure Dock policy. Input order is window creation order; identity includes Android user id.
pub fn dock_window_plan(
    ids: &[i32],
    identities: &[String],
    flags: &[i32],
    focused: i32,
    pinned: &[String],
    to_icon: bool,
) -> Result<Vec<i32>, String> {
    if ids.len() != identities.len() || ids.len() != flags.len() {
        return Err("Dock window arrays must have equal lengths".into());
    }
    let pinned_set: HashSet<&str> = pinned.iter().map(String::as_str).collect();
    let mut targets = HashMap::new();
    let mut running_apps = Vec::new();
    let mut previews = Vec::new();
    for ((&id, identity), &flags) in ids.iter().zip(identities).zip(flags) {
        let key = identity.as_str();
        let minimized = flags & 2 != 0;
        if minimized && !to_icon {
            previews.push(id);
        }
        // Equal priorities choose the most recently opened window of this app.
        let priority = if id == focused && !minimized {
            2
        } else if to_icon && minimized {
            1
        } else {
            0
        };
        let target = targets.entry(key).or_insert_with(|| {
            if !pinned_set.contains(key) {
                running_apps.push(key);
            }
            (priority, id)
        });
        if priority >= target.0 {
            *target = (priority, id);
        }
    }
    let mut packed = vec![
        pinned.len() as i32,
        running_apps.len() as i32,
        previews.len() as i32,
    ];
    packed.extend(
        pinned
            .iter()
            .map(|key| targets.get(key.as_str()).map_or(-1, |&(_, id)| id)),
    );
    packed.extend(running_apps.iter().map(|key| targets[key].1));
    packed.extend(previews);
    Ok(packed)
}

// Return the destination section, insertion index within it, then main-axis
// displacements in pixels. Source indices always refer to the press snapshot.
const PIN: i32 = 0;
const RUNNING: i32 = 1;
const REMOVE: i32 = 2;

pub(super) fn drag_layout(
    centers: &[i32],
    source: i32,
    pinned: usize,
    pointer: f32,
    ghost: f32,
    divider: f32,
    pitch: f32,
    outside: bool,
    external: bool,
) -> Vec<i32> {
    let from = source as usize;
    let crossing = from >= pinned && pointer < divider;
    let section = if outside {
        REMOVE
    } else if external || from < pinned || crossing {
        PIN
    } else {
        RUNNING
    };
    let to_pin = section == PIN;
    let mut slot = 0;
    let mut remaining = Vec::with_capacity(centers.len());
    for (index, &center) in centers.iter().enumerate() {
        if index == from {
            continue;
        }
        if (index < pinned) == to_pin && ghost > center as f32 {
            slot += 1;
        }
        remaining.push(index);
    }
    let first_running = pinned - usize::from(from < pinned);
    let insertion = if to_pin { slot } else { first_running + slot };
    let balance = match (section, source) {
        (REMOVE, -1) => 0.0,
        (REMOVE, _) => 0.5,
        (_, -1) => -0.5,
        _ => 0.0,
    };
    let mut result = vec![0; centers.len() + 2];
    result[0] = section;
    result[1] = slot as i32;
    for (rank, index) in remaining.into_iter().enumerate() {
        let gap = usize::from(section != REMOVE && rank >= insertion);
        let cells = (rank + gap) as f32 - index as f32 + balance;
        result[index + 2] = (cells * pitch).round() as i32;
    }
    result
}

#[cfg(test)]
mod drag_tests {
    use super::*;

    #[test]
    fn reorder_pin_remove_and_external_gap() {
        let centers = [29, 97, 176, 244];
        let plan = |src, x, away, ext| drag_layout(&centers, src, 2, x, x, 136.5, 68., away, ext);
        assert_eq!(plan(0, 98., false, false), [PIN, 1, 0, -68, 0, 0]);
        assert_eq!(plan(3, 160., false, false), [RUNNING, 0, 0, 0, 68, 0]);
        assert_eq!(plan(3, 96., false, false), [PIN, 1, 0, 68, 68, 0]);
        assert_eq!(plan(1, 97., true, false), [REMOVE, 0, 34, 0, -34, -34]);
        assert_eq!(plan(-1, 80., false, true), [PIN, 1, -34, 34, 34, 34]);
    }
}
