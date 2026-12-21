//! Pointer and preview rectangles use physical pixels. Compare distances to
//! gap centres in the same space, rounding only the resulting hint rectangle.
use super::{jni_int_array, jni_read_int_array};
use jni::objects::{JClass, JIntArray};
use jni::sys::{jfloat, jint, jintArray};
use jni::JNIEnv;

// Each visible row contains window, column, left, top, right, bottom and tab flag.
// Input order follows the preview's column sequence and row indices.
const STRIDE: usize = 7;

struct Viewport {
    width: i32,
    height: i32,
    gap: i32,
    density: f64,
}

impl Viewport {
    fn target(&self, rows: &[i32], x: f64, y: f64, scroll: i32) -> [i32; 6] {
        let gap = f64::from(self.gap);
        let x = x + f64::from(scroll);
        let half = 150.0 * self.density;
        let first = &rows[..STRIDE];
        let mut column = first;
        let mut nearest = f64::INFINITY;
        let mut boundary = 0.;
        let mut anchor = first[0];
        let mut last = first;
        for (i, row) in rows.chunks_exact(STRIDE).enumerate() {
            if i > 0 && last[1] == row[1] {
                continue;
            }
            last = row;
            let lane = f64::from(row[2]) - gap / 2.;
            if x >= lane {
                column = row;
            }
            if (x - lane).abs() < nearest {
                nearest = (x - lane).abs();
                boundary = if i == 0 { lane - gap / 2. - half } else { lane };
                anchor = row[0];
            }
        }
        let end = f64::from(last[4]) + gap / 2.;
        let after = (x - end).abs() < nearest;
        if after {
            boundary = end + gap / 2. + half;
            nearest = (x - end).abs();
            anchor = last[0];
        }

        let mut row_target = column[0];
        let mut position = 2;
        let mut top = f64::from(column[3]);
        let mut extent = half;
        let mut row_distance = (top - gap / 2. - y).abs();
        let mut bottom = column;
        for row in rows.chunks_exact(STRIDE).filter(|row| row[1] == column[1]) {
            bottom = row;
            let mid = f64::from(row[3]) - gap / 2.;
            if (mid - y).abs() < row_distance {
                row_distance = (mid - y).abs();
                row_target = row[0];
                top = mid - half;
                extent = half * 2.;
            }
        }
        let edge = f64::from(bottom[5]);
        let final_gap = if column[6] != 0 { edge - gap / 2. } else { edge + gap / 2. };
        if (final_gap - y).abs() < row_distance {
            row_distance = (final_gap - y).abs();
            row_target = bottom[0];
            position = 3;
            top = edge - half;
            extent = half;
        }
        if nearest <= row_distance || x >= end || x < f64::from(first[2]) - gap / 2. {
            let center = (boundary - f64::from(scroll)).clamp(0., f64::from(self.width));
            let left = (center - half).round() as i32;
            [anchor, i32::from(after), left, self.gap, left + (half * 2.).round() as i32,
                self.height - self.gap]
        } else {
            let top = top.round() as i32;
            [row_target, position, column[2] - scroll, top, column[4] - scroll,
                top + extent.round() as i32]
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_niriDropTarget(
    mut env: JNIEnv,
    _class: JClass,
    rows: JIntArray,
    x: jfloat,
    y: jfloat,
    scroll: jint,
    width: jint,
    height: jint,
    gap: jint,
    density: jfloat,
) -> jintArray {
    let result = jni_read_int_array(&env, &rows).and_then(|rows| {
        if rows.is_empty() || rows.len() % STRIDE != 0 || width <= 0 || height <= 0 {
            return Err("invalid niri drag preview".to_owned());
        }
        let view = Viewport { width, height, gap, density: density.into() };
        Ok(view.target(&rows, x.into(), y.into(), scroll))
    });
    match result {
        Ok(target) => jni_int_array(&mut env, &target, "niri drop target"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn drag_gap_centers_and_view_edges() {
        let v = Viewport { width: 1000, height: 800, gap: 20, density: 1. };
        let rows = [
            1, 10, 20, 20, 480, 390, 0,
            2, 10, 20, 410, 480, 780, 0,
            3, 20, 500, 20, 980, 780, 0,
        ];
        assert_eq!(v.target(&rows, 0., 400., 0), [1, 0, -150, 20, 150, 780]);
        assert_eq!(v.target(&rows, 490., 400., 0), [3, 0, 340, 20, 640, 780]);
        assert_eq!(v.target(&rows, 990., 400., 0), [3, 1, 850, 20, 1150, 780]);
        assert_eq!(v.target(&rows, 250., 400., 0), [2, 2, 20, 250, 480, 550]);
        assert_eq!(v.target(&rows, 250., 790., 0), [2, 3, 20, 630, 480, 780]);
        assert_eq!(v.target(&rows, 250., 10., 480), [3, 2, 20, 20, 500, 170]);
    }

    #[test]
    fn drag_tab_top_bottom_and_tie() {
        let v = Viewport { width: 1600, height: 840, gap: 20, density: 2. };
        let rows = [42, 11, 30, 20, 1570, 820, 1];
        assert_eq!(v.target(&rows, 800., 410., 0), [42, 2, 30, 20, 1570, 320]);
        assert_eq!(v.target(&rows, 800., 411., 0), [42, 3, 30, 520, 1570, 820]);
    }
}
