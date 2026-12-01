//! Shared budget for work the desktop actually controls.
//!
//! The host retains the user's own per-window idle and release settings. This
//! plan only caps the aggregate background work and limits the number of live
//! producers. A focused producer is always outside the background budget.

const VISIBLE: i32 = 1;
const FOCUSED: i32 = 2;
const CONTROLLED: i32 = 4;
const PROTECTED: i32 = 8;
const LOCAL_CODEC_PAIR: i32 = 16;

/// Returns `[background_fps, max_live_background, fps..., worker_cpu_percent...]`
/// in input order. A frame rate of -1 means normal service and 0 means paused.
/// CPU percentages refer to one logical CPU. An embedded window divides its
/// allocation between the shell encoder pump and the app's decoder pump.
/// Larger `recency` values indicate a more recently focused window. Protected
/// producers, such as an active recording, are never paused by this plan.
pub(crate) fn plan(
    ids: &[i32],
    flags: &[i32],
    recency: &[i32],
    available_cpu: i32,
    refresh_fps: i32,
) -> Vec<i32> {
    let cpus = available_cpu.clamp(1, 64);
    let refresh = refresh_fps.clamp(1, 120);
    let cpu_start = 2 + ids.len();
    let mut result = vec![0; cpu_start + ids.len()];
    let mut candidates = Vec::new();

    for index in 0..ids.len() {
        let flag = flags.get(index).copied().unwrap_or(0);
        if flag & VISIBLE == 0 {
            continue;
        }
        if flag & CONTROLLED == 0 || flag & FOCUSED != 0 {
            result[index + 2] = -1;
            result[cpu_start + index] = 100;
        } else {
            candidates.push(index);
        }
    }

    candidates.sort_by(|&a, &b| {
        let a_flag = flags[a];
        let b_flag = flags[b];
        let a_recent = recency.get(a).copied().unwrap_or(0);
        let b_recent = recency.get(b).copied().unwrap_or(0);
        (b_flag & PROTECTED != 0)
            .cmp(&(a_flag & PROTECTED != 0))
            .then_with(|| b_recent.cmp(&a_recent))
            .then_with(|| ids[a].cmp(&ids[b]))
    });

    let protected = candidates
        .iter()
        .filter(|&&index| flags[index] & PROTECTED != 0)
        .count();
    // Reserve one CPU for the focused window when possible. An active
    // recording remains live even if it exceeds this normal concurrency cap.
    let max_live = ((cpus - 1).clamp(1, 4) as usize)
        .max(protected)
        .min(candidates.len());
    let budget = (cpus * 15)
        .min(refresh)
        .min((max_live as i32) * refresh)
        .max(max_live as i32);
    result[0] = budget;
    result[1] = max_live as i32;

    if max_live == 0 {
        return result;
    }

    // The most recently focused background window gets the largest share.
    // Give every live producer at least one FPS, then divide the remainder.
    let active = &candidates[..max_live];
    let distributable = (budget - max_live as i32).max(0);
    let weight_sum = (max_live * (max_live + 1) / 2) as i32;
    let mut assigned = 0;
    for (rank, &index) in active.iter().enumerate() {
        let share = 1 + distributable * (max_live - rank) as i32 / weight_sum;
        result[index + 2] = share;
        assigned += share;
    }
    let mut remainder = budget - assigned;
    for &index in active {
        if remainder <= 0 {
            break;
        }
        result[index + 2] += 1;
        remainder -= 1;
    }

    // Recordings retain their existing frame allocation without a CPU wait.
    // Other background windows share 25% of one CPU per available core, up to
    // 75% of a CPU, independent of how many older windows stay open.
    for &index in &active[..protected] {
        result[cpu_start + index] = 100;
    }
    let normal = &active[protected..];
    let total_weight = (normal.len() * (normal.len() + 1) / 2) as i32;
    let cpu_pool = (cpus * 25).min(75);
    for (rank, &index) in normal.iter().enumerate() {
        let share = cpu_pool * (normal.len() - rank) as i32 / total_weight;
        let workers = if flags[index] & LOCAL_CODEC_PAIR != 0 {
            2
        } else {
            1
        };
        result[cpu_start + index] = share / workers;
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn budget_follows_focus_recency_visibility_and_available_cpu() {
        let ids = [1, 2, 3, 4, 5];
        let flags = [7, 5, 5, 5, 4];
        let allocation = plan(&ids, &flags, &[4, 3, 2, 1, 0], 3, 60);
        assert_eq!(&allocation[..2], &[45, 2]);
        assert_eq!(allocation[2], -1); // focus is never throttled
        assert!(allocation[3] > allocation[4]);
        assert_eq!(allocation[5], 0); // oldest background producer is paused
        assert_eq!(allocation[6], 0); // hidden producer is paused
        assert_eq!(allocation[3] + allocation[4], 45);
        assert_eq!(&allocation[7..], &[100, 50, 25, 0, 0]);

        let focused_oldest = plan(
            &ids,
            &[5 | LOCAL_CODEC_PAIR, 5, 5, 7, 4],
            &[4, 3, 2, 5, 0],
            3,
            60,
        );
        assert_eq!(focused_oldest[5], -1);
        assert_eq!(focused_oldest[4], 0);
        assert_eq!(&focused_oldest[7..], &[25, 25, 0, 100, 0]);
    }

    #[test]
    fn recording_is_kept_live_even_when_cpu_capacity_is_small() {
        let allocation = plan(&[1, 2, 3], &[7, 5, 13], &[3, 2, 1], 1, 60);
        assert_eq!(&allocation[..2], &[15, 1]);
        assert_eq!(&allocation[2..], &[-1, 0, 15, 100, 0, 100]);
    }
}
