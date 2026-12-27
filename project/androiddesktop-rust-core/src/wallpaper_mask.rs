//! CPU fallback for the wallpaper masks on Android versions before RuntimeShader.
//! Operates on the incoming layer only. The compositor retains the old picture.
use crate::android_bitmap::{with_pixels, Pixels, Rgba};
use jni::objects::{JClass, JObject};
use jni::sys::{jfloat, jint};
use jni::JNIEnv;

const FADE: i32 = 0;
const WIPE: i32 = 1;
const DISC: i32 = 2;
const IRIS: i32 = 3;
const PORTAL: i32 = 4;
const STRIPES: i32 = 6;

fn smooth(t: f32) -> f32 {
    let u = t.clamp(0.0, 1.0);
    u * u * (3.0 - 2.0 * u)
}

fn ramp(low: f32, high: f32, x: f32) -> f32 {
    smooth((x - low) / (high - low))
}

// The Qt reference surface truncates to twelve fractional bits before
// resolving to an 8-bit channel. Halfway values land on the lower byte.
fn channel(x: f32) -> u8 {
    let fixed = (x * 4096.0) as u32;
    ((fixed * 255 + 2047) >> 12) as u8
}

// Porter-Duff modulation consumes premultiplied RGBA. Resolve the two
// weights independently so the old picture can also receive a shadow.
fn weights(old: f32, new: f32) -> Rgba {
    let gray = channel(new);
    [gray, gray, gray, 255 - channel(old)]
}

fn wipe(pixels: Pixels, p: f32, direction: f32) {
    let reverse = direction < 0.5 || (1.5..2.5).contains(&direction);
    let soft = 0.00599;
    let edge = p * 1.01198 - soft;
    let edge = if reverse { 1.0 - edge } else { edge };
    let size = pixels.data.len() as f32;
    for (i, dst) in pixels.data.iter_mut().enumerate() {
        let t = ramp(edge - soft, edge + soft, (i as f32 + 0.5) / size);
        *dst = if reverse {
            weights(1.0 - t, t)
        } else {
            weights(t, 1.0 - t)
        };
    }
}

fn radial(pixels: Pixels, p: f32, kind: i32, x: f32, y: f32) {
    let width = pixels.width as f32;
    let height = pixels.height as f32;
    let aspect = width / height;
    let (cx, cy) = if kind == IRIS { (0.5, 0.5) } else { (x, y) };
    let far_x = cx.max(1.0 - cx) * aspect;
    let far_y = cy.max(1.0 - cy);
    let far = (far_x * far_x + far_y * far_y).sqrt();
    let soft = if kind == DISC {
        0.00599 * aspect.max(1.0)
    } else {
        0.00549
    };
    let eased = smooth(p);
    let radius = match kind {
        DISC => (far + soft) * p,
        IRIS => far * eased,
        _ => (1.0 - eased) * (far + soft) - soft,
    };
    let squash = if kind == IRIS { 0.2 + 0.8 * eased } else { 1.0 };
    let (low, high) = (radius - soft, radius + soft);
    let (inside, outside) = if kind == PORTAL {
        ([0; 4], [255; 4])
    } else {
        ([255; 4], [0; 4])
    };
    for (j, row) in pixels.data.chunks_exact_mut(pixels.width).enumerate() {
        let dy = ((j as f32 + 0.5) / height - cy) / squash;
        let yy = dy * dy;
        if dy.abs() >= high {
            row.fill(outside);
            continue;
        }
        // Fill solid spans in bulk. Only pixels along the two intersections
        // of this row with the feathered contour require a distance sample.
        let outer = (high * high - yy).sqrt() * height;
        let inner = (low.max(0.0).powi(2) - yy).max(0.0).sqrt() * height;
        let center = cx * width;
        let index = |x: f32| (x.clamp(0.0, width)) as usize;
        let start = index(center - outer);
        let stop = index((center + outer).ceil());
        let left = index(center - inner + 0.5);
        let right = index(center + inner + 0.5);
        row[..start].fill(outside);
        row[stop..].fill(outside);
        row[left..right].fill(inside);
        let mut edge = |a: usize, b: usize| {
            for (i, dst) in row[a..b].iter_mut().enumerate() {
                let dx = (((a + i) as f32 + 0.5) / width - cx) * aspect;
                let t = ramp(low, high, (dx * dx + yy).sqrt());
                *dst = if kind == PORTAL {
                    weights(1.0 - t, t)
                } else {
                    weights(t, 1.0 - t)
                };
            }
        };
        edge(start, left);
        edge(right, stop);
    }
}

fn stripes(pixels: Pixels, p: f32, angle: f32, count: f32) {
    let (sin, cos) = angle.to_radians().sin_cos();
    let min = (-sin).min(0.0) + cos.min(0.0);
    let max = (-sin).max(0.0) + cos.max(0.0);
    let span = max - min + 0.01596;
    let width = pixels.width as f32;
    for (j, row) in pixels.data.chunks_exact_mut(pixels.width).enumerate() {
        let v = (j as f32 + 0.5) / pixels.height as f32;
        for (i, dst) in row.iter_mut().enumerate() {
            let u = (i as f32 + 0.5) / width;
            let lane = u * cos + v * sin;
            let odd = ((lane * count).floor() as i32 & 1) != 0;
            let delay = lane.clamp(0.0, 1.0) * 0.1;
            let part = smooth((p - delay) / 0.9);
            let edge = if odd {
                max + 0.00798 - part * span
            } else {
                min - 0.00798 + part * span
            };
            let delta = v * cos - u * sin - edge;
            let strength = 1.0 - (2.0 * part - 1.0).abs();
            let mut light = 1.0 - p * 0.1 * strength;
            if delta.abs() >= 0.009975 {
                let level = channel(light);
                *dst = if odd == (delta > 0.0) {
                    [level, level, level, 255]
                } else {
                    [0, 0, 0, 255 - level]
                };
            } else {
                let shadow = 1.0 - smooth(delta.abs() / 0.009975);
                light *= 1.0 - strength * 0.2 * shadow;
                let t = smooth((delta + 0.00399) / 0.00798);
                let new = if odd { t } else { 1.0 - t };
                *dst = weights((1.0 - new) * light, new * light);
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperMask(
    mut env: JNIEnv,
    _class: JClass,
    target: JObject,
    kind: jint,
    progress: jfloat,
    x: jfloat,
    y: jfloat,
    angle: jfloat,
    count: jint,
    direction: jfloat,
) {
    let result = with_pixels(&env, &target, |pixels| match kind {
        FADE => pixels.data.fill(weights(1.0 - progress, progress)),
        WIPE => wipe(pixels, progress, direction),
        DISC | IRIS | PORTAL => radial(pixels, progress, kind, x, y),
        STRIPES => stripes(pixels, progress, angle, count as f32),
        _ => unreachable!("Invalid wallpaper mask"),
    });
    if let Err(error) = result {
        let _ = env.throw_new("java/lang/IllegalStateException", error);
    }
}

// A cell center on an integer coordinate lies between adjacent texels.
// The doubled coordinate keeps partial cells and half pixels exact.
fn axis(center: usize, extent: usize, repeat: bool, tile: bool) -> Option<(usize, usize)> {
    let limit = 2 * extent;
    if !tile && center > limit {
        return None;
    }
    let q = if repeat {
        center % limit
    } else {
        center.min(limit)
    };
    let low = q.saturating_sub(1) / 2;
    let high = (q / 2).min(extent - 1);
    Some((low, high))
}

fn sample(source: &Pixels, x: usize, y: usize, mode: i32) -> [f32; 3] {
    let tile = (3..=5).contains(&mode);
    let xs = axis(x, source.width, mode == 3 || mode == 5, tile);
    let ys = axis(y, source.height, mode == 3 || mode == 4, tile);
    let (Some((l, r)), Some((t, b))) = (xs, ys) else {
        return [0.0; 3];
    };
    let pixel = |i: usize, j: usize| source.data[j * source.width + i];
    let taps = [pixel(l, t), pixel(l, b), pixel(r, t), pixel(r, b)];
    std::array::from_fn(|i| {
        let sum: u16 = taps.iter().map(|color| u16::from(color[i])).sum();
        f32::from(sum) / (4.0 * 255.0)
    })
}

fn pixelate(source: Pixels, target: Pixels, mode: i32, step: usize, progress: f32) {
    let opacity = smooth(progress);
    let alpha = 255 - channel(1.0 - opacity);
    let sharpen = smooth((progress - 0.75) * 4.0);
    let block = |x: usize, y: usize| sample(&source, x * 2 + step, y * 2 + step, mode);
    if sharpen == 0.0 {
        // Before sharpening every cell is uniform. The compositor expands
        // this small grid with nearest-neighbour sampling.
        for (j, row) in target.data.chunks_exact_mut(target.width).enumerate() {
            for (i, dst) in row.iter_mut().enumerate() {
                let [r, g, b] = block(i * step, j * step).map(|v| channel(v * opacity));
                *dst = [r, g, b, alpha];
            }
        }
        return;
    }
    for y in (0..source.height).step_by(step) {
        for x in (0..source.width).step_by(step) {
            let [r, g, b] = block(x, y).map(|v| v * (1.0 - sharpen));
            let blend = |base: f32, value: u8| {
                channel((base + f32::from(value) / 255.0 * sharpen) * opacity)
            };
            for sy in y..(y + step).min(source.height) {
                let start = sy * source.width + x;
                let end = start + step.min(source.width - x);
                let input = &source.data[start..end];
                let output = &mut target.data[start..end];
                for (dst, src) in output.iter_mut().zip(input) {
                    *dst = [blend(r, src[0]), blend(g, src[1]), blend(b, src[2]), alpha];
                }
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperBlocks(
    mut env: JNIEnv,
    _class: JClass,
    image: JObject,
    target: JObject,
    mode: jint,
    step: jint,
    progress: jfloat,
) {
    if !matches!(env.is_same_object(&image, &target), Ok(false)) {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            "Overlapping wallpaper buffers",
        );
        return;
    }
    let result = with_pixels(&env, &image, |source| {
        with_pixels(&env, &target, |output| {
            pixelate(source, output, mode, step as usize, progress);
        })
    });
    if let Err(error) = result.and_then(|r| r) {
        let _ = env.throw_new("java/lang/IllegalStateException", error);
    }
}
