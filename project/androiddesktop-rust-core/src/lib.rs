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
pub const DOCK_FOLD_MESH_COLUMNS: usize = 32;
pub const DOCK_FOLD_MESH_ROWS: usize = 24;
const DOCK_FOLD_FRONT_BAND: f32 = 0.18;
const DOCK_FOLD_CROSS_AXIS_SCALE: f32 = 0.58;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FloatRect {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

impl FloatRect {
    fn width(self) -> f32 {
        self.right - self.left
    }

    fn height(self) -> f32 {
        self.bottom - self.top
    }

    fn center_x(self) -> f32 {
        (self.left + self.right) * 0.5
    }

    fn center_y(self) -> f32 {
        (self.top + self.bottom) * 0.5
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DockFoldDirection {
    Bottom,
    Top,
    Right,
    Left,
}

/// Returns a bitmap-mesh destination for the Dock/launcher "origami" transition.
///
/// `progress=0` is the complete window and `progress=1` is the collapsed app-icon rectangle.
/// Intermediate frames intentionally do not transform the whole window as one homography: the
/// wavefront starts at the icon-facing corner and sweeps diagonally across the final window, which
/// matches the reference sequence where a triangular strip unfolds first and the already-open area
/// quickly settles into its final, undistorted position.
pub fn dock_fold_mesh(source: FloatRect, target: FloatRect, progress: f32) -> Vec<f32> {
    let direction = dock_fold_direction(source, target);
    let open_progress = 1.0 - progress.clamp(0.0, 1.0);
    let exact_collapsed = open_progress <= f32::EPSILON;
    let exact_open = open_progress >= 1.0 - f32::EPSILON;
    let front = smoothstep01(open_progress);
    let main_extent = match direction {
        DockFoldDirection::Bottom | DockFoldDirection::Top => source.height().abs().max(1.0),
        DockFoldDirection::Right | DockFoldDirection::Left => source.width().abs().max(1.0),
    };
    let cross_extent = match direction {
        DockFoldDirection::Bottom | DockFoldDirection::Top => source.width().abs().max(1.0),
        DockFoldDirection::Right | DockFoldDirection::Left => source.height().abs().max(1.0),
    } * DOCK_FOLD_CROSS_AXIS_SCALE;
    let distance_extent = (main_extent + cross_extent).max(1.0);
    let target_cross_positive = match direction {
        DockFoldDirection::Bottom | DockFoldDirection::Top => {
            target.center_x() >= source.center_x()
        }
        DockFoldDirection::Right | DockFoldDirection::Left => {
            target.center_y() >= source.center_y()
        }
    };

    let mut vertices =
        Vec::with_capacity((DOCK_FOLD_MESH_COLUMNS + 1) * (DOCK_FOLD_MESH_ROWS + 1) * 2);
    for row in 0..=DOCK_FOLD_MESH_ROWS {
        let v = row as f32 / DOCK_FOLD_MESH_ROWS as f32;
        for column in 0..=DOCK_FOLD_MESH_COLUMNS {
            let u = column as f32 / DOCK_FOLD_MESH_COLUMNS as f32;
            let source_x = lerp_f32(source.left, source.right, u);
            let source_y = lerp_f32(source.top, source.bottom, v);
            let target_x = lerp_f32(target.left, target.right, u);
            let target_y = lerp_f32(target.top, target.bottom, v);

            let main_distance = match direction {
                DockFoldDirection::Bottom => 1.0 - v,
                DockFoldDirection::Top => v,
                DockFoldDirection::Right => 1.0 - u,
                DockFoldDirection::Left => u,
            };
            let cross_distance = match direction {
                DockFoldDirection::Bottom | DockFoldDirection::Top => {
                    if target_cross_positive {
                        1.0 - u
                    } else {
                        u
                    }
                }
                DockFoldDirection::Right | DockFoldDirection::Left => {
                    if target_cross_positive {
                        1.0 - v
                    } else {
                        v
                    }
                }
            };
            let normalized_distance =
                (main_distance * main_extent + cross_distance * cross_extent) / distance_extent;

            let phase = if exact_collapsed {
                0.0
            } else if exact_open {
                1.0
            } else {
                let local =
                    ((front - normalized_distance) / DOCK_FOLD_FRONT_BAND + 0.5).clamp(0.0, 1.0);
                smoothstep01(local)
            };

            vertices.push(lerp_f32(target_x, source_x, phase));
            vertices.push(lerp_f32(target_y, source_y, phase));
        }
    }
    vertices
}

fn dock_fold_direction(source: FloatRect, target: FloatRect) -> DockFoldDirection {
    let dx = target.center_x() - source.center_x();
    let dy = target.center_y() - source.center_y();
    if dy.abs() >= dx.abs() {
        if dy >= 0.0 {
            DockFoldDirection::Bottom
        } else {
            DockFoldDirection::Top
        }
    } else if dx >= 0.0 {
        DockFoldDirection::Right
    } else {
        DockFoldDirection::Left
    }
}

fn smoothstep01(value: f32) -> f32 {
    let x = value.clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

fn lerp_f32(start: f32, end: f32, fraction: f32) -> f32 {
    start + (end - start) * fraction
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockFoldMeshDimensions(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    ((DOCK_FOLD_MESH_COLUMNS as i64) << 32 | DOCK_FOLD_MESH_ROWS as i64) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockFoldMeshVertices(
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
    let vertices = dock_fold_mesh(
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
                format!("dock fold result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_float_array_region(&array, 0, &vertices) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("dock fold result write failed: {error}"),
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

    fn fold_vertex(mesh: &[f32], row: usize, column: usize) -> (f32, f32) {
        let index = (row * (DOCK_FOLD_MESH_COLUMNS + 1) + column) * 2;
        (mesh[index], mesh[index + 1])
    }

    #[test]
    fn dock_fold_has_exact_window_and_anchor_endpoints() {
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
        let full = dock_fold_mesh(source, target, 0.0);
        let collapsed = dock_fold_mesh(source, target, 1.0);

        assert_eq!(fold_vertex(&full, 0, 0), (source.left, source.top));
        assert_eq!(
            fold_vertex(&full, DOCK_FOLD_MESH_ROWS, DOCK_FOLD_MESH_COLUMNS),
            (source.right, source.bottom)
        );
        assert_eq!(fold_vertex(&collapsed, 0, 0), (target.left, target.top));
        assert_eq!(
            fold_vertex(&collapsed, DOCK_FOLD_MESH_ROWS, DOCK_FOLD_MESH_COLUMNS,),
            (target.right, target.bottom)
        );
    }

    #[test]
    fn bottom_right_anchor_unfolds_near_corner_before_opposite_corner() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 700.0,
            right: 880.0,
            bottom: 760.0,
        };
        assert_eq!(
            dock_fold_direction(source, target),
            DockFoldDirection::Bottom
        );
        let mesh = dock_fold_mesh(source, target, 0.72);
        let top_left = fold_vertex(&mesh, 0, 0);
        let bottom_right = fold_vertex(&mesh, DOCK_FOLD_MESH_ROWS, DOCK_FOLD_MESH_COLUMNS);

        let top_left_open = (top_left.0 - target.left).abs();
        let bottom_right_open = (bottom_right.0 - target.right).abs();
        assert!(bottom_right_open > top_left_open * 8.0);
        assert!((bottom_right.0 - source.right).abs() < 2.0);
        assert!((bottom_right.1 - source.bottom).abs() < 2.0);
    }

    #[test]
    fn bottom_left_anchor_mirrors_the_diagonal_wavefront() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 120.0,
            top: 700.0,
            right: 180.0,
            bottom: 760.0,
        };
        let mesh = dock_fold_mesh(source, target, 0.72);
        let bottom_left = fold_vertex(&mesh, DOCK_FOLD_MESH_ROWS, 0);
        let bottom_right = fold_vertex(&mesh, DOCK_FOLD_MESH_ROWS, DOCK_FOLD_MESH_COLUMNS);
        let left_open = (bottom_left.0 - target.left).abs();
        let right_open = (bottom_right.0 - target.right).abs();
        assert!(left_open > right_open * 4.0);
    }

    #[test]
    fn dock_fold_midframe_contains_settled_fold_and_collapsed_regions() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 700.0,
            right: 880.0,
            bottom: 760.0,
        };
        let mesh = dock_fold_mesh(source, target, 0.5);
        let mut settled = 0usize;
        let mut transitioning = 0usize;
        let mut collapsed = 0usize;
        for row in 0..=DOCK_FOLD_MESH_ROWS {
            let v = row as f32 / DOCK_FOLD_MESH_ROWS as f32;
            for column in 0..=DOCK_FOLD_MESH_COLUMNS {
                let u = column as f32 / DOCK_FOLD_MESH_COLUMNS as f32;
                let point = fold_vertex(&mesh, row, column);
                let sx = lerp_f32(source.left, source.right, u);
                let sy = lerp_f32(source.top, source.bottom, v);
                let tx = lerp_f32(target.left, target.right, u);
                let ty = lerp_f32(target.top, target.bottom, v);
                let to_source = (point.0 - sx).abs() + (point.1 - sy).abs();
                let to_target = (point.0 - tx).abs() + (point.1 - ty).abs();
                if to_source < 0.5 {
                    settled += 1;
                } else if to_target < 0.5 {
                    collapsed += 1;
                } else {
                    transitioning += 1;
                }
            }
        }
        assert!(settled > 30);
        assert!(transitioning > 20);
        assert!(collapsed > 30);
    }

    #[test]
    fn dock_fold_direction_supports_side_anchors() {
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
            dock_fold_direction(source, right_target),
            DockFoldDirection::Right
        );
        assert_eq!(
            dock_fold_direction(source, left_target),
            DockFoldDirection::Left
        );

        let right_mesh = dock_fold_mesh(source, right_target, 0.72);
        let right_near = fold_vertex(&right_mesh, DOCK_FOLD_MESH_ROWS / 2, DOCK_FOLD_MESH_COLUMNS);
        let right_far = fold_vertex(&right_mesh, DOCK_FOLD_MESH_ROWS / 2, 0);
        assert!((right_near.0 - source.right).abs() < (right_far.0 - source.left).abs());
    }
}
