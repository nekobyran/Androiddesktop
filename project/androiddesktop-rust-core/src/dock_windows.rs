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
