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
    let foreground = ids.iter().enumerate().find_map(|(i, id)| {
        (*id == focused && flags[i] & 2 == 0).then_some(identities[i].as_str())
    });
    let mut groups: HashMap<&str, (i32, Option<i32>)> = HashMap::new();
    for (i, id) in ids.iter().enumerate() {
        let group = groups.entry(identities[i].as_str()).or_insert((*id, None));
        group.0 = *id;
        if flags[i] & 2 != 0 {
            group.1 = Some(*id);
        }
    }
    let targets: Vec<i32> = pinned
        .iter()
        .map(|key| {
            groups.get(key.as_str()).map_or(-1, |group| {
                if to_icon {
                    group.1.unwrap_or(group.0)
                } else {
                    group.0
                }
            })
        })
        .collect();
    let mut running = Vec::new();
    let mut previews = Vec::new();
    let mut seen = HashSet::new();
    for (i, id) in ids.iter().enumerate() {
        let key = identities[i].as_str();
        let builtin = flags[i] & 1 != 0;
        let minimized = flags[i] & 2 != 0;
        if !to_icon && minimized {
            previews.push(*id);
        }
        if pinned_set.contains(key) {
            continue;
        }
        if builtin {
            if (*id != focused || minimized) && (to_icon || !minimized) {
                previews.push(*id);
            }
        } else if foreground != Some(key) && seen.insert(key) {
            let group = groups[key];
            running.push(if to_icon {
                group.1.unwrap_or(group.0)
            } else {
                group.0
            });
        }
    }
    let mut packed = vec![
        targets.len() as i32,
        running.len() as i32,
        previews.len() as i32,
    ];
    packed.extend(targets);
    packed.extend(running);
    packed.extend(previews);
    Ok(packed)
}
