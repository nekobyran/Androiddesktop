// PaperFly Stage v2.3.0 ParallelLayout, copyright 2026 businiaoyo.
// LicenseRef-MITNC-1.0, see project/stage/LICENSE.
use super::stage_layout::Scene;

// Indices follow ParallelLayout.Preset in the pinned source.
fn default_preset(count: i32, portrait: bool, pair_axis: i32) -> i32 {
    match count {
        2 if pair_axis == 2 || (pair_axis == 0 && portrait) => 1,
        2 => 0,
        3 if portrait => 4,
        3 => 2,
        4 => 7,
        _ => -1,
    }
}

fn fraction(values: &[f32], index: usize, fallback: f32) -> f32 {
    values
        .get(index)
        .copied()
        .filter(|x| x.is_finite())
        .unwrap_or(fallback)
}

fn thirds(
    start: f32,
    extent: f32,
    gap: f32,
    values: &[f32],
    first: usize,
    second: usize,
) -> [f32; 4] {
    let usable = (extent - gap * 2.0).max(1.0);
    let a = fraction(values, first, 1.0 / 3.0).clamp(0.18, 0.56);
    let b = fraction(values, second, 2.0 / 3.0).clamp((a + 0.18).max(0.36), 0.82);
    let end = start + usable * a;
    let next = start + gap + usable * b;
    [end, end + gap, next, next + gap]
}

pub(super) fn layout(scene: &mut Scene, template: i32, values: &[f32]) {
    let (w, h) = (scene.w, scene.h);
    let n = scene.count().min(4);
    let capacity = match template {
        0..=1 => 2,
        2..=6 => 3,
        7..=11 => 4,
        _ => 0,
    };
    let preset = if capacity == n {
        template
    } else {
        default_preset(n as i32, h > w, 0)
    };
    let l = scene.dp(6.0).min((w - 2.0).max(0.0) / 2.0);
    let r = w - l;
    let gx = scene.dp(4.0).min((r - l - 2.0).max(0.0));
    let gy = scene.dp(4.0).min((h - 2.0).max(0.0));
    let half = |i| fraction(values, i, 0.5).clamp(0.28, 0.72);
    let x = l + (r - l - gx) * half(0);
    let y = (h - gy) * half(1);
    let z = (h - gy) * half(2);
    let [a, b, c, d] = thirds(l, r - l, gx, values, 0, 3);
    let [e, f, g, j] = thirds(0.0, h, gy, values, if preset == 10 { 2 } else { 1 }, 4);
    let left = [l, 0.0, x, h];
    let right = [x + gx, 0.0, r, h];
    let top = [l, 0.0, r, y];
    let bottom = [l, y + gy, r, h];
    let tl = [l, 0.0, x, y];
    let bl = [l, y + gy, x, h];
    let tr = [x + gx, 0.0, r, z];
    let br = [x + gx, z + gy, r, h];
    let tiles: &[[f32; 4]] = match preset {
        0 => &[left, right],
        1 => &[top, bottom],
        2 => &[left, tr, br],
        3 => &[tl, bl, right],
        4 => &[top, bl, [x + gx, y + gy, r, h]],
        5 => &[tl, [x + gx, 0.0, r, y], bottom],
        6 => &[[l, 0.0, a, h], [b, 0.0, c, h], [d, 0.0, r, h]],
        7 => &[tl, tr, bl, br],
        8 => &[[l, 0.0, a, y], [b, 0.0, c, y], [d, 0.0, r, y], bottom],
        9 => &[top, [l, y + gy, a, h], [b, y + gy, c, h], [d, y + gy, r, h]],
        10 => &[
            left,
            [x + gx, 0.0, r, e],
            [x + gx, f, r, g],
            [x + gx, j, r, h],
        ],
        11 => &[[l, 0.0, x, e], [l, f, x, g], [l, j, x, h], right],
        _ => &[[l, 0.0, r, h]],
    };
    for (index, bounds) in tiles.iter().take(n).enumerate() {
        scene.put(index, *bounds);
    }
}
