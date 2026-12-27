//! Antialiased settings surfaces in device pixels, including animated scale.
//!
//! The quarter curves are subdivided in screen space. Their vertices sit on
//! a 1/64-pixel grid; each edge contributes signed trapezoids in 1/256 units.
//! Unlike a scaled cached image, this covers partially visible boundary pixels
//! only once. See main/requirements/nyxuri-niri.md for the Qt reference.
use jni::objects::JClass;
use jni::sys::{jfloat, jint, jintArray};
use jni::JNIEnv;

const UNIT: i32 = 256;
const KAPPA: f64 = 0.5522847498307936;

#[derive(Clone, Copy)]
struct Point(f64, f64);

impl Point {
    fn mid(self, other: Self) -> Self {
        Self((self.0 + other.0) * 0.5, (self.1 + other.1) * 0.5)
    }

    fn fixed(self) -> (i32, i32) {
        let snap = |x: f64| (x * 64.0).round() as i32 * 4;
        (snap(self.0), snap(self.1))
    }
}

fn quarter(points: &mut Vec<Point>, [a, b, c, d]: [Point; 4]) {
    let dx = d.0 - a.0;
    let dy = d.1 - a.1;
    let span = dx.abs() + dy.abs();
    let offset = |p: Point| {
        let x = p.0 - a.0;
        let y = p.1 - a.1;
        if span > 1.0 {
            (dx * y - dy * x).abs()
        } else {
            x.abs() + y.abs()
        }
    };
    if offset(b) + offset(c) < span.max(1.0) * 0.25 {
        points.push(d);
        return;
    }
    let ab = a.mid(b);
    let bc = b.mid(c);
    let cd = c.mid(d);
    let left = ab.mid(bc);
    let right = bc.mid(cd);
    let center = left.mid(right);
    quarter(points, [a, ab, left, center]);
    quarter(points, [center, right, cd, d]);
}

fn outline(width: i32, height: i32, radii: [f64; 4], scale: f64, padding: i32) -> Vec<Point> {
    let mut vertices = Vec::with_capacity(72);
    let w = width as f64;
    let h = height as f64;
    let limit = w.min(h) * 0.5;
    // QQuickWindow scales around the item origin in a float QMatrix4x4.
    // QPainter then uses that rounded translation for both ends of the path.
    let origin = |extent: i32| {
        let center = extent as f32 * 0.5;
        let translation = center - center * scale as f32;
        f64::from(translation) + f64::from(padding)
    };
    let x = origin(width);
    let y = origin(height);
    let far_x = x + w * scale;
    let far_y = y + h * scale;
    let turns = [
        (Point(far_x, y), 1.0, 0.0),
        (Point(far_x, far_y), 0.0, 1.0),
        (Point(x, far_y), -1.0, 0.0),
        (Point(x, y), 0.0, -1.0),
    ];
    for ((corner, ux, uy), radius) in turns.into_iter().zip(radii) {
        let r = radius.min(limit) * scale;
        let at = |along: f64, across: f64| {
            Point(
                corner.0 + (ux * along - uy * across) * r,
                corner.1 + (uy * along + ux * across) * r,
            )
        };
        let a = at(-1.0, 0.0);
        vertices.push(a);
        quarter(&mut vertices, [a, at(KAPPA - 1.0, 0.0), at(0.0, 1.0 - KAPPA), at(0.0, 1.0)]);
    }
    vertices.push(vertices[0]);
    vertices
}

// Linear interpolation rounded down, also for edges pointing to the left.
fn interpolate(a: i32, b: i32, offset: i32, length: i32) -> i32 {
    let product = i64::from(b - a) * i64::from(offset);
    a + product.div_euclid(i64::from(length)) as i32
}

// One difference row suffices for both the edge areas and the interior.
// The piece to the right of this cell has its full signed height.
fn add_cell(row: &mut [i32], col: i32, x_sum: i32, dy: i32) {
    if col < 0 {
        row[0] += 2 * UNIT * dy;
    } else if let Some(cell) = row.get_mut(col as usize) {
        let area = (x_sum - 2 * col * UNIT) * dy;
        *cell += 2 * UNIT * dy - area;
        if let Some(next) = row.get_mut(col as usize + 1) {
            *next += area;
        }
    }
}

fn accumulate(row: &mut [i32], x0: i32, x1: i32, rise: i32) {
    let start = x0.min(x1);
    let end = x0.max(x1);
    let first = start.div_euclid(UNIT);
    if first == end.div_euclid(UNIT) {
        add_cell(row, first, start + end, rise);
        return;
    }
    let mut previous = 0;
    for col in first..=(end - 1).div_euclid(UNIT) {
        let lo = start.max(col * UNIT);
        let hi = end.min((col + 1) * UNIT);
        let y = if x0 < x1 {
            interpolate(0, rise.abs(), hi - start, end - start)
        } else {
            -interpolate(0, -rise.abs(), hi - start, end - start)
        };
        add_cell(row, col, lo + hi, (y - previous) * rise.signum());
        previous = y;
    }
}

fn rasterize(
    width: i32,
    height: i32,
    radii: [f64; 4],
    scale: f64,
    padding: i32,
    color: impl Fn(u32) -> i32,
) -> Vec<i32> {
    let stride = (width + 2 * padding) as usize;
    let rows = height + 2 * padding;
    let mut pixels = vec![0; stride * rows as usize];
    let path = outline(width, height, radii, scale, padding);
    for pair in path.windows(2) {
        let a = pair[0].fixed();
        let b = pair[1].fixed();
        if a.1 == b.1 {
            continue;
        }
        let ((x0, y0), (x1, y1), sign) = if a.1 < b.1 { (a, b, 1) } else { (b, a, -1) };
        let x_at = |y| interpolate(x0, x1, y - y0, y1 - y0);
        for row in (y0 / UNIT).max(0)..=((y1 - 1) / UNIT).min(rows - 1) {
            let lo = y0.max(row * UNIT);
            let hi = y1.min((row + 1) * UNIT);
            let index = row as usize * stride;
            accumulate(&mut pixels[index..index + stride], x_at(lo), x_at(hi), sign * (hi - lo));
        }
    }

    let solid = color(255);
    for row in pixels.chunks_exact_mut(stride) {
        let mut winding = 0i32;
        for px in row {
            winding += *px;
            *px = match (winding >> 9).unsigned_abs() {
                0 => 0,
                alpha @ 1..=254 => color(alpha),
                _ => solid,
            };
        }
    }
    pixels
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_segmentPixels(
    mut env: JNIEnv,
    _class: JClass,
    width: jint,
    height: jint,
    left: jfloat,
    right: jfloat,
    scale: jfloat,
    fill: jint,
) -> jintArray {
    let fill = fill as u32;
    // Qt's packed channel multiply. Android's native bitmap buffer expects
    // premultiplied RGBA bytes, not the straight-alpha ARGB of setPixels().
    let tint = |a: u32| {
        let component = |channel: u32| {
            let p = ((fill >> channel) & 255) * a;
            ((p + (p >> 8) + 128) >> 8) as u8
        };
        i32::from_le_bytes([component(16), component(8), component(0), a as u8])
    };
    let (l, r) = (left as f64, right as f64);
    // The spring can expand past the original edge by a fraction of a pixel.
    let pixels = rasterize(width, height, [r, r, l, l], scale.into(), 1, tint);
    crate::jni_int_array(&mut env, &pixels, "Segment background")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_settingsCoverage(
    mut env: JNIEnv,
    _class: JClass,
    side: jint,
    top: jfloat,
    bottom: jfloat,
) -> jintArray {
    let (t, b) = (top as f64, bottom as f64);
    let alpha = rasterize(side, side, [t, b, b, t], 1.0, 0, |a| a as i32);
    crate::jni_int_array(&mut env, &alpha, "Settings corner coverage")
}
