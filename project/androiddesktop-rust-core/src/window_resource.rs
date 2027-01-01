//! Shared frame budget for work the desktop actually controls.
//!
//! The host retains the user's own per-window idle and release settings. Every
//! visible producer stays live; the plan distributes one stable refresh budget
//! across all of them. Hidden producers are paused by the host. Focus is kept
//! out of the split: changing it must not change an encoder's frame limit and
//! rebuild a codec during a focus handoff.

const VISIBLE: i32 = 1;
/// Host flag recorded for diagnostics; the allocation deliberately ignores it.
#[allow(dead_code)]
const FOCUSED: i32 = 2;
const CONTROLLED: i32 = 4;
const PROTECTED: i32 = 8;
const MIN_BACKGROUND_FPS: i32 = 5;
const FRAME_BUDGET_PER_CORE: i32 = 15;

/// Returns `[total_fps, live_window_count, fps..., worker_cpu_percent...]`
/// in input order. A frame rate of -1 means normal service and 0 means paused.
/// Visible producers are never paused and keep their codec pumps unthrottled so
/// a low CPU quota cannot back up the display stream. The frame budget bounds
/// their work instead. Protected windows receive uneven remainder frames before
/// other windows, with the window id keeping the split stable across focus
/// changes. `_recency` remains in the call shape for compatibility.
pub(crate) fn plan(
    ids: &[i32],
    flags: &[i32],
    _recency: &[i32],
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
        if flag & CONTROLLED == 0 {
            result[index + 2] = -1;
            result[cpu_start + index] = 100;
        } else {
            candidates.push(index);
        }
    }

    candidates.sort_by(|&a, &b| {
        let a_flag = flags[a];
        let b_flag = flags[b];
        (b_flag & PROTECTED != 0)
            .cmp(&(a_flag & PROTECTED != 0))
            .then_with(|| ids[a].cmp(&ids[b]))
    });

    let live = candidates.len() as i32;
    if live == 0 {
        return result;
    }
    if live == 1 {
        let only = candidates[0];
        result[0] = refresh;
        result[1] = 1;
        result[only + 2] = refresh;
        result[cpu_start + only] = 100;
        return result;
    }

    // Scale the aggregate budget with the available cores, but keep every
    // visible producer at a usable minimum and never exceed its display rate.
    // Extra frames on uneven splits follow protected then window-id order.
    let floor = MIN_BACKGROUND_FPS.min(refresh);
    // Four interactive tiles on an eight-core device can each use a full
    // 60 Hz display. Keep the split unchanged across focus handoffs. Beyond
    // four, reserve capacity for the compositor and the other app processes.
    let per_core = if cpus >= 8 && live <= 4 { 30 } else { FRAME_BUDGET_PER_CORE };
    let budget = (cpus * per_core)
        .min(live.saturating_mul(refresh))
        .max(live.saturating_mul(floor));
    let base = budget / live;
    let extra = budget % live;
    result[0] = budget;
    result[1] = live;
    for (rank, &index) in candidates.iter().enumerate() {
        result[index + 2] = base + i32::from((rank as i32) < extra);
        result[cpu_start + index] = 100;
    }
    result
}

/// Aligns one requested display edge for an in-place resize.
///
/// The edge is clamped into `min_edge..max_edge`; when `even_only` is set the
/// result rounds down to the nearest even value that still fits the same
/// bounds. Degenerate ranges without any even value keep the plain clamp.
fn align_edge(value: i32, min_edge: i32, max_edge: i32, even_only: bool) -> i32 {
    let low = min_edge.max(1);
    let high = max_edge.max(low);
    let clamped = value.clamp(low, high);
    if !even_only {
        return clamped;
    }
    let even_low = (low + 1) & !1;
    let even_high = high & !1;
    if even_low > even_high {
        return clamped;
    }
    (clamped & !1).clamp(even_low, even_high)
}

/// Returns `[aligned_width, aligned_height, changed, coalesced_key]` for a live resize.
///
/// `changed` is 1 when the aligned size differs from the current size, so the
/// caller can skip redundant core round trips. `coalesced_key` is a stable 32-bit
/// mix of the aligned size, used to merge repeated drag events per display.
pub(crate) fn resize_plan(
    current_w: i32,
    current_h: i32,
    requested_w: i32,
    requested_h: i32,
    min_edge: i32,
    max_edge: i32,
    even_only: bool,
) -> Vec<i32> {
    let aligned_w = align_edge(requested_w, min_edge, max_edge, even_only);
    let aligned_h = align_edge(requested_h, min_edge, max_edge, even_only);
    let changed = if aligned_w != current_w || aligned_h != current_h { 1 } else { 0 };
    let coalesced_key = (aligned_w << 16) ^ aligned_h;
    vec![aligned_w, aligned_h, changed, coalesced_key]
}

/// Returns `[x_step, y_step]` for sampled frame visibility checks.
///
/// The stride targets roughly 4096..8192 samples for a full frame, which is
/// enough to separate real app output from an empty or near-black launch
/// surface without reading every pixel. Both steps stay in `1..=16`.
pub(crate) fn frame_sample_strides(width: i32, height: i32) -> Vec<i32> {
    const TARGET_SAMPLES: i64 = 6144;
    let pixels = (width.max(1) as i64) * (height.max(1) as i64);
    let area_per_sample = (pixels / TARGET_SAMPLES).max(1);
    let step = ((area_per_sample as f64).sqrt().ceil() as i64).clamp(1, 16) as i32;
    vec![step, step]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn focused_hidden_and_visible_windows_share_the_frame_budget() {
        let ids = [1, 2, 3, 4, 5];
        let flags = [7, 5, 5, 5, 4];
        let allocation = plan(&ids, &flags, &[4, 3, 2, 1, 0], 3, 60);
        assert_eq!(&allocation[..2], &[45, 4]);
        assert_eq!(&allocation[2..6], &[12, 11, 11, 11]);
        assert_eq!(allocation[6], 0); // hidden producer is paused
        assert_eq!(&allocation[7..], &[100, 100, 100, 100, 0]);
        assert_eq!(allocation[2..6].iter().sum::<i32>(), allocation[0]);
    }

    #[test]
    fn every_visible_background_window_stays_live_beyond_the_old_concurrency_cap() {
        let mut ids = vec![100];
        let mut flags = vec![VISIBLE | FOCUSED | CONTROLLED];
        let mut recency = vec![100];
        for index in 1..=12 {
            ids.push(index);
            flags.push(VISIBLE | CONTROLLED);
            recency.push(index);
        }

        let allocation = plan(&ids, &flags, &recency, 8, 60);
        assert_eq!(allocation[0], 120);
        assert_eq!(allocation[1], 13);
        for fps in &allocation[2..15] {
            assert!(
                *fps >= MIN_BACKGROUND_FPS,
                "visible window was paused: {allocation:?}"
            );
            assert!(
                *fps <= 60,
                "visible window exceeded display refresh: {allocation:?}"
            );
        }
        assert_eq!(allocation[2..15].iter().sum::<i32>(), allocation[0]);
        assert!(allocation[15..].iter().all(|percent| *percent == 100));
    }

    #[test]
    fn visible_windows_keep_a_frame_floor_on_a_single_core() {
        let ids: Vec<i32> = (1..=10).collect();
        let flags = vec![VISIBLE | CONTROLLED; 10];
        let allocation = plan(&ids, &flags, &[0; 10], 1, 60);
        assert_eq!(allocation[0], 50);
        assert_eq!(allocation[1], 10);
        assert!(allocation[2..12]
            .iter()
            .all(|fps| *fps == MIN_BACKGROUND_FPS));
        assert!(allocation[12..].iter().all(|percent| *percent == 100));
    }

    #[test]
    fn protected_windows_receive_extra_frames_independent_of_recency() {
        let ids = [1, 2, 3, 4];
        let flags = [
            VISIBLE | CONTROLLED,
            VISIBLE | CONTROLLED | PROTECTED,
            VISIBLE | CONTROLLED,
            VISIBLE | CONTROLLED,
        ];
        let allocation = plan(&ids, &flags, &[1, 2, 3, 4], 2, 60);
        assert_eq!(allocation[0], 30);
        assert_eq!(&allocation[2..6], &[8, 8, 7, 7]);
        assert_eq!(allocation, plan(&ids, &flags, &[4, 3, 2, 1], 2, 60));
    }

    #[test]
    fn recording_and_other_visible_windows_stay_live_on_a_single_core() {
        let allocation = plan(&[1, 2, 3], &[7, 5, 13], &[3, 2, 1], 1, 60);
        assert_eq!(&allocation[..2], &[15, 3]);
        assert_eq!(&allocation[2..], &[5, 5, 5, 100, 100, 100]);
    }

    #[test]
    fn focus_handoff_keeps_every_visible_window_at_the_same_rate() {
        let ids = [11, 12, 13, 14];
        let focused_first = [VISIBLE | CONTROLLED | FOCUSED, VISIBLE | CONTROLLED,
            VISIBLE | CONTROLLED, VISIBLE | CONTROLLED];
        let focused_second = [VISIBLE | CONTROLLED, VISIBLE | CONTROLLED | FOCUSED,
            VISIBLE | CONTROLLED, VISIBLE | CONTROLLED];
        let first = plan(&ids, &focused_first, &[4, 3, 2, 1], 8, 60);
        let second = plan(&ids, &focused_second, &[3, 4, 2, 1], 8, 60);
        assert_eq!(&first[2..6], &[60, 60, 60, 60]);
        assert_eq!(&second[2..6], &[60, 60, 60, 60]);
        assert_eq!(first, second);
    }

    #[test]
    fn resize_plan_clamps_edges_into_range() {
        let plan = resize_plan(800, 600, 40, 9_000, 160, 4_096, false);
        assert_eq!(&plan[..2], &[160, 4_096]);
        assert_eq!(plan[2], 1);
        assert_eq!(plan[3], (160 << 16) ^ 4_096);
    }

    #[test]
    fn resize_plan_rounds_down_to_even_and_reports_unchanged() {
        assert_eq!(&resize_plan(800, 600, 801, 601, 160, 4_096, true)[..2], &[800, 600]);
        assert_eq!(resize_plan(800, 600, 801, 601, 160, 4_096, true)[2], 0);
        assert_eq!(&resize_plan(800, 600, 999, 1_001, 160, 4_096, true)[..2], &[998, 1_000]);
        // A requested size already differing from the committed size is a change.
        assert_eq!(resize_plan(798, 600, 998, 1_000, 160, 4_096, true)[2], 1);
        // Even alignment never escapes the clamped bounds.
        assert_eq!(&resize_plan(800, 600, 161, 162, 160, 161, true)[..2], &[160, 160]);
        // Without even alignment the odd request is kept verbatim.
        assert_eq!(&resize_plan(800, 600, 801, 601, 160, 4_096, false)[..2], &[801, 601]);
    }

    #[test]
    fn frame_sample_strides_targets_a_bounded_sample_count() {
        fn count(edge: i32, step: i32) -> i32 {
            (edge - 1) / step + 1
        }
        for (width, height) in [(16, 16), (480, 1_000), (800, 600), (1_080, 1_920), (3_840, 2_160)] {
            let strides = frame_sample_strides(width, height);
            assert_eq!(strides.len(), 2);
            let (x_step, y_step) = (strides[0], strides[1]);
            assert!((1..=16).contains(&x_step), "x step {x_step} for {width}x{height}");
            assert!((1..=16).contains(&y_step), "y step {y_step} for {width}x{height}");
            let samples = count(width, x_step) * count(height, y_step);
            assert!(samples >= 1);
            if (65_536..=2_100_000).contains(&(width * height)) {
                assert!(
                    (4_096..=8_192).contains(&samples),
                    "{samples} samples for {width}x{height}"
                );
            }
        }
        assert_eq!(frame_sample_strides(0, -5), vec![1, 1]);
    }
}
