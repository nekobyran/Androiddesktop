use androiddesktop_pairing_core::{server_finish, server_start, tls_binding};
use jni::objects::{JClass, JFloatArray, JIntArray, JString};
use jni::sys::{
    jboolean, jfloat, jfloatArray, jint, jintArray, jlong, jstring, JNI_FALSE, JNI_TRUE,
};

use jni::JNIEnv;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WindowRect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

pub fn rule_layout(
    count: usize,
    focus_index: usize,
    workspace_width: i32,
    workspace_height: i32,
    gap: i32,
    column_width_percent: i32,
) -> Vec<WindowRect> {
    if count == 0 || workspace_width <= 0 || workspace_height <= 0 {
        return Vec::new();
    }
    let gap = gap.max(0);
    let width_percent = column_width_percent.clamp(40, 92);
    let usable_width = (workspace_width - gap * 2).max(1);
    let column_width = (usable_width * width_percent / 100).max(1);
    let column_height = (workspace_height - gap * 2).max(1);
    let stride = column_width + gap;
    let focus = focus_index.min(count - 1) as i32;
    let focused_left = (workspace_width - column_width) / 2;

    (0..count)
        .map(|index| {
            let left = focused_left + (index as i32 - focus) * stride;
            WindowRect {
                left,
                top: gap,
                right: left + column_width,
                bottom: gap + column_height,
            }
        })
        .collect()
}

pub fn page_count(total: usize, rows: usize, columns: usize) -> usize {
    let size = rows.saturating_mul(columns);
    if total == 0 || size == 0 {
        0
    } else {
        total.div_ceil(size)
    }
}

pub fn page_range(total: usize, rows: usize, columns: usize, page: usize) -> (usize, usize) {
    let size = rows.saturating_mul(columns);
    if total == 0 || size == 0 {
        return (0, 0);
    }
    let start = page.saturating_mul(size).min(total);
    let end = start.saturating_add(size).min(total);
    (start, end)
}

const DEFAULT_MONET_SEED: i32 = 0xFF4E6478u32 as i32;
const MONET_BUCKET_COUNT: usize = 16 * 16 * 16;

/// Picks a stable wallpaper seed from sampled ARGB pixels.
///
/// Android owns bitmap sampling; Rust owns deterministic bucketing/scoring so the Kotlin layer
/// only forwards platform pixels and consumes one Material seed color.
pub fn monet_seed_from_pixels(pixels: &[i32]) -> i32 {
    let mut counts = [0u32; MONET_BUCKET_COUNT];
    let mut red_sums = [0u64; MONET_BUCKET_COUNT];
    let mut green_sums = [0u64; MONET_BUCKET_COUNT];
    let mut blue_sums = [0u64; MONET_BUCKET_COUNT];

    for &pixel in pixels {
        let argb = pixel as u32;
        let alpha = (argb >> 24) & 0xFF;
        if alpha < 0x80 {
            continue;
        }
        let red = (argb >> 16) & 0xFF;
        let green = (argb >> 8) & 0xFF;
        let blue = argb & 0xFF;
        let bucket = (((red >> 4) << 8) | ((green >> 4) << 4) | (blue >> 4)) as usize;
        counts[bucket] += 1;
        red_sums[bucket] += red as u64;
        green_sums[bucket] += green as u64;
        blue_sums[bucket] += blue as u64;
    }

    let mut best_bucket = None;
    let mut best_score = 0u64;
    for bucket in 0..MONET_BUCKET_COUNT {
        let count = counts[bucket] as u64;
        if count == 0 {
            continue;
        }
        let red = red_sums[bucket] / count;
        let green = green_sums[bucket] / count;
        let blue = blue_sums[bucket] / count;
        let max_channel = red.max(green).max(blue);
        let min_channel = red.min(green).min(blue);
        let chroma = max_channel - min_channel;
        let luminance = (red * 2126 + green * 7152 + blue * 722) / 10_000;
        let center_distance = (luminance as i64 - 128).unsigned_abs().min(127) as u64;
        let brightness_balance = 255 - center_distance;
        let score = count * (256 + chroma * 3) * brightness_balance;
        if score > best_score {
            best_score = score;
            best_bucket = Some(bucket);
        }
    }

    let Some(bucket) = best_bucket else {
        return DEFAULT_MONET_SEED;
    };
    let count = counts[bucket] as u64;
    let red = (red_sums[bucket] / count) as u32;
    let green = (green_sums[bucket] / count) as u32;
    let blue = (blue_sums[bucket] / count) as u32;
    (0xFF00_0000u32 | (red << 16) | (green << 8) | blue) as i32
}
pub const DOCK_WARP_CORNER_COUNT: usize = 4;
const DOCK_WARP_FAR_EDGE_END: f32 = 0.58;
const DOCK_WARP_NEAR_EDGE_DELAY: f32 = 0.42;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FloatRect {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

impl FloatRect {
    fn center_x(self) -> f32 {
        (self.left + self.right) * 0.5
    }

    fn center_y(self) -> f32 {
        (self.top + self.bottom) * 0.5
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DockWarpDirection {
    Bottom,
    Top,
    Right,
    Left,
}

/// Returns four destination corners (TL, TR, BR, BL) for the projective Dock transition.
/// progress=0 is the full window; progress=1 is the collapsed Dock/app-icon rectangle.
pub fn dock_warp_quad(source: FloatRect, target: FloatRect, progress: f32) -> [f32; 8] {
    let direction = dock_warp_direction(source, target);

    let open_progress = 1.0 - progress.clamp(0.0, 1.0);

    // Reference frames show a projective trapezoid, not a curved Genie funnel. The edge farthest
    // from the Dock opens first while the Dock-facing edge stays narrow until late in the motion.
    let far = ease_out_cubic((open_progress / DOCK_WARP_FAR_EDGE_END).clamp(0.0, 1.0));
    let near = smoothstep01(
        ((open_progress - DOCK_WARP_NEAR_EDGE_DELAY) / (1.0 - DOCK_WARP_NEAR_EDGE_DELAY))
            .clamp(0.0, 1.0),
    );

    let target_corners = [
        (target.left, target.top),
        (target.right, target.top),
        (target.right, target.bottom),
        (target.left, target.bottom),
    ];
    let source_corners = [
        (source.left, source.top),
        (source.right, source.top),
        (source.right, source.bottom),
        (source.left, source.bottom),
    ];
    let phases = match direction {
        DockWarpDirection::Bottom => [far, far, near, near],
        DockWarpDirection::Top => [near, near, far, far],
        DockWarpDirection::Right => [far, near, near, far],
        DockWarpDirection::Left => [near, far, far, near],
    };

    let mut output = [0.0_f32; 8];
    for index in 0..DOCK_WARP_CORNER_COUNT {
        output[index * 2] = lerp_f32(
            target_corners[index].0,
            source_corners[index].0,
            phases[index],
        );
        output[index * 2 + 1] = lerp_f32(
            target_corners[index].1,
            source_corners[index].1,
            phases[index],
        );
    }
    output
}

fn dock_warp_direction(source: FloatRect, target: FloatRect) -> DockWarpDirection {
    let dx = target.center_x() - source.center_x();
    let dy = target.center_y() - source.center_y();
    if dy.abs() >= dx.abs() {
        if dy >= 0.0 {
            DockWarpDirection::Bottom
        } else {
            DockWarpDirection::Top
        }
    } else if dx >= 0.0 {
        DockWarpDirection::Right
    } else {
        DockWarpDirection::Left
    }
}

fn ease_out_cubic(value: f32) -> f32 {
    let x = value.clamp(0.0, 1.0);
    1.0 - (1.0 - x).powi(3)
}

fn smoothstep01(value: f32) -> f32 {
    let x = value.clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

fn lerp_f32(start: f32, end: f32, fraction: f32) -> f32 {
    start + (end - start) * fraction
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockWarpQuadVertices(
    mut env: JNIEnv,
    _class: JClass,
    source_left: jfloat,
    source_top: jfloat,
    source_right: jfloat,
    source_bottom: jfloat,
    target_left: jfloat,
    target_top: jfloat,
    target_right: jfloat,
    target_bottom: jfloat,
    progress: jfloat,
) -> jfloatArray {
    let vertices = dock_warp_quad(
        FloatRect {
            left: source_left,
            top: source_top,
            right: source_right,
            bottom: source_bottom,
        },
        FloatRect {
            left: target_left,
            top: target_top,
            right: target_right,
            bottom: target_bottom,
        },
        progress,
    );
    let array: JFloatArray = match env.new_float_array(vertices.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("dock warp result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_float_array_region(&array, 0, &vertices) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("dock warp result write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}
#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_ruleLayout(
    mut env: JNIEnv,
    _class: JClass,
    count: jint,
    focus_index: jint,
    workspace_width: jint,
    workspace_height: jint,
    gap: jint,
    column_width_percent: jint,
) -> jintArray {
    let rects = rule_layout(
        count.max(0) as usize,
        focus_index.max(0) as usize,
        workspace_width,
        workspace_height,
        gap,
        column_width_percent,
    );
    let mut packed = Vec::<jint>::with_capacity(rects.len() * 4);
    for rect in rects {
        packed.extend_from_slice(&[rect.left, rect.top, rect.right, rect.bottom]);
    }
    let array: JIntArray = match env.new_int_array(packed.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("rule layout result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &packed) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("rule layout result write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_pageCount(
    _env: JNIEnv,
    _class: JClass,
    total: jint,
    rows: jint,
    columns: jint,
) -> jint {
    page_count(
        total.max(0) as usize,
        rows.max(0) as usize,
        columns.max(0) as usize,
    ) as jint
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_pageRange(
    _env: JNIEnv,
    _class: JClass,
    total: jint,
    rows: jint,
    columns: jint,
    page: jint,
) -> jlong {
    let (start, end) = page_range(
        total.max(0) as usize,
        rows.max(0) as usize,
        columns.max(0) as usize,
        page.max(0) as usize,
    );
    ((start as i64) << 32 | end as i64) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_monetSeedFromPixels(
    mut env: JNIEnv,
    _class: JClass,
    pixels: JIntArray,
) -> jint {
    let length = match env.get_array_length(&pixels) {
        Ok(length) => length.max(0) as usize,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("Monet pixel length read failed: {error}"),
            );
            return DEFAULT_MONET_SEED as jint;
        }
    };
    let mut values = vec![0 as jint; length];
    if let Err(error) = env.get_int_array_region(&pixels, 0, &mut values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("Monet pixel read failed: {error}"),
        );
        return DEFAULT_MONET_SEED as jint;
    }
    monet_seed_from_pixels(&values) as jint
}
pub fn launcher_icon_needs_refresh(
    had_previous: bool,
    previous_modified_ms: i64,
    current_modified_ms: i64,
    cached_icon_exists: bool,
) -> bool {
    !had_previous || previous_modified_ms != current_modified_ms || !cached_icon_exists
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherIconNeedsRefresh(
    _env: JNIEnv,
    _class: JClass,
    had_previous: jboolean,
    previous_modified_ms: jlong,
    current_modified_ms: jlong,
    cached_icon_exists: jboolean,
) -> jboolean {
    if launcher_icon_needs_refresh(
        had_previous != JNI_FALSE,
        previous_modified_ms,
        current_modified_ms,
        cached_icon_exists != JNI_FALSE,
    ) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_remotePairServerExchange(
    mut env: JNIEnv,
    _class: JClass,
    code: JString,
    client_id: JString,
    device_id: JString,
    client_message: JString,
    certificate_sha256: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let code: String = env
            .get_string(&code)
            .map_err(|error| format!("pairing code JNI read failed: {error}"))?
            .into();
        let client_id: String = env
            .get_string(&client_id)
            .map_err(|error| format!("client id JNI read failed: {error}"))?
            .into();
        let device_id: String = env
            .get_string(&device_id)
            .map_err(|error| format!("device id JNI read failed: {error}"))?
            .into();
        let client_message: String = env
            .get_string(&client_message)
            .map_err(|error| format!("client message JNI read failed: {error}"))?
            .into();
        let certificate_sha256: String = env
            .get_string(&certificate_sha256)
            .map_err(|error| format!("certificate fingerprint JNI read failed: {error}"))?
            .into();
        let (server, server_message) = server_start(&code, &client_id, &device_id)?;
        let material = server_finish(server, &client_message)?;
        let binding = tls_binding(&material.access_token, &certificate_sha256)?;
        Ok(format!(
            "OK|{}|{}|{}|{}|{}",
            server_message,
            material.server_proof,
            material.client_proof,
            material.access_token,
            binding
        ))
    })()
    .unwrap_or_else(|error| format!("ERR|{}", error.replace('|', "/")));

    match env.new_string(result) {
        Ok(value) => value.into_raw(),
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("pairing JNI response allocation failed: {error}"),
            );
            std::ptr::null_mut()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn focused_rule_column_is_centered_and_neighbors_are_ordered() {
        let layout = rule_layout(3, 1, 1200, 700, 20, 72);
        assert_eq!(layout.len(), 3);
        assert_eq!(
            layout[1].left,
            (1200 - layout[1].right + layout[1].left) / 2
        );
        assert!(layout[0].left < layout[1].left);
        assert!(layout[2].left > layout[1].left);
        assert_eq!(layout[1].top, 20);
        assert_eq!(layout[1].bottom, 680);
    }

    #[test]
    fn monet_seed_prefers_the_dominant_opaque_color_bucket() {
        let red = 0xFFFF3030u32 as i32;
        let blue = 0xFF3040FFu32 as i32;
        let mut pixels = vec![red; 100];
        pixels.extend(vec![blue; 12]);
        assert_eq!(monet_seed_from_pixels(&pixels), red);
    }

    #[test]
    fn monet_seed_ignores_transparent_pixels() {
        let opaque = 0xFF123456u32 as i32;
        assert_eq!(
            monet_seed_from_pixels(&[0x0000FF00u32 as i32, opaque]),
            opaque
        );
    }
    #[test]
    fn launcher_icon_refresh_uses_version_and_cache_facts() {
        assert!(launcher_icon_needs_refresh(false, 0, 10, true));
        assert!(launcher_icon_needs_refresh(true, 10, 11, true));
        assert!(launcher_icon_needs_refresh(true, 10, 10, false));
        assert!(!launcher_icon_needs_refresh(true, 10, 10, true));
    }
    #[test]
    fn launcher_paging_defaults_to_thirty_five_items() {
        assert_eq!(page_count(36, 5, 7), 2);
        assert_eq!(page_range(36, 5, 7, 0), (0, 35));
        assert_eq!(page_range(36, 5, 7, 1), (35, 36));
    }

    #[test]
    fn dock_warp_has_exact_window_and_anchor_endpoints() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 1060.0,
            top: 680.0,
            right: 1120.0,
            bottom: 740.0,
        };
        let full = dock_warp_quad(source, target, 0.0);

        let collapsed = dock_warp_quad(source, target, 1.0);
        assert_eq!(
            full,
            [
                source.left,
                source.top,
                source.right,
                source.top,
                source.right,
                source.bottom,
                source.left,
                source.bottom,
            ]
        );
        assert_eq!(
            collapsed,
            [
                target.left,
                target.top,
                target.right,
                target.top,
                target.right,
                target.bottom,
                target.left,
                target.bottom,
            ]
        );
    }

    #[test]
    fn bottom_dock_opening_forms_reference_trapezoid() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 470.0,
            top: 700.0,
            right: 530.0,
            bottom: 760.0,
        };
        assert_eq!(
            dock_warp_direction(source, target),
            DockWarpDirection::Bottom
        );
        let quad = dock_warp_quad(source, target, 0.50);
        let top_width = quad[2] - quad[0];
        let bottom_width = quad[4] - quad[6];
        assert!(top_width > bottom_width * 2.0);
        assert!(quad[1] < quad[7]);
    }

    #[test]
    fn bottom_dock_far_edge_moves_before_dock_facing_edge() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 470.0,
            top: 700.0,
            right: 530.0,
            bottom: 760.0,
        };
        let early_open = dock_warp_quad(source, target, 0.75);
        let top_travel = (early_open[1] - target.top).abs();
        let bottom_travel = (early_open[7] - target.bottom).abs();

        assert!(top_travel > bottom_travel * 4.0);
    }

    #[test]
    fn bottom_dock_reference_frame_phase_calibration() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 470.0,
            top: 700.0,
            right: 530.0,
            bottom: 760.0,
        };
        let phase = |open_progress: f32, corner_x_index: usize| {
            let quad = dock_warp_quad(source, target, 1.0 - open_progress);
            (target.left - quad[corner_x_index]) / (target.left - source.left)
        };

        let far_at_22 = phase(0.22, 0);
        let near_at_56 = phase(0.56, 6);
        let near_at_67 = phase(0.67, 6);
        let near_at_89 = phase(0.89, 6);

        assert!((0.70..0.84).contains(&far_at_22));
        assert!((0.10..0.22).contains(&near_at_56));
        assert!((0.32..0.48).contains(&near_at_67));
        assert!((0.84..0.96).contains(&near_at_89));
    }

    #[test]
    fn dock_warp_direction_supports_side_anchors() {
        let source = FloatRect {
            left: 200.0,
            top: 100.0,
            right: 900.0,
            bottom: 600.0,
        };
        let right_target = FloatRect {
            left: 1100.0,
            top: 320.0,
            right: 1160.0,
            bottom: 380.0,
        };
        let left_target = FloatRect {
            left: 20.0,
            top: 320.0,
            right: 80.0,
            bottom: 380.0,
        };
        assert_eq!(
            dock_warp_direction(source, right_target),
            DockWarpDirection::Right
        );
        assert_eq!(
            dock_warp_direction(source, left_target),
            DockWarpDirection::Left
        );

        let right_quad = dock_warp_quad(source, right_target, 0.50);
        let left_edge_height = right_quad[7] - right_quad[1];
        let right_edge_height = right_quad[5] - right_quad[3];
        assert!(left_edge_height > right_edge_height * 2.0);
    }
}
