//! niri 87b8944: input/swipe_tracker, layout/monitor and rubber_band.
//! Input is a centroid displacement in logical units, velocity in units/second.
use super::jni_float_array;
use jni::objects::JClass;
use jni::sys::{jfloat, jfloatArray};
use jni::JNIEnv;

fn swipe(distance: f64, velocity: f64, span: f64, low: f64, high: f64) -> [f32; 3] {
    let position = distance / span;
    let edge = position.clamp(low, high);
    let overflow = position - edge;
    let factor = 1.0 + 0.5 * overflow.abs() / 0.05;
    let drag = edge + overflow * 0.5 / factor;
    let projected = (distance - velocity / (1000.0 * 0.997_f64.ln())) / span;
    let derivative = if overflow == 0.0 { 1.0 } else { 0.5 / (factor * factor) };
    [drag as f32, projected.clamp(low, high).round() as f32, (velocity * derivative / span) as f32]
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_niriSwipe(
    mut env: JNIEnv,
    _class: JClass,
    distance: jfloat,
    velocity: jfloat,
    span: jfloat,
    low: jfloat,
    high: jfloat,
) -> jfloatArray {
    let out = swipe(distance.into(), velocity.into(), span.into(), low.into(), high.into());
    jni_float_array(&mut env, &out, "niri swipe")
}

#[cfg(test)]
mod tests {
    use super::swipe;

    #[test]
    fn swipe_projection_edges_and_reversal() {
        assert_eq!(swipe(150., 0., 300., -1., 1.), [0.5, 1., 0.]);
        assert_eq!(swipe(90., 0., 300., -1., 1.)[1], 0.);
        assert_eq!(swipe(90., 600., 300., -1., 1.)[1], 1.);
        assert_eq!(swipe(90., -900., 300., -1., 1.)[1], -1.);
        let edge = swipe(-30., -600., 300., 0., 1.);
        assert_eq!(edge[0].to_le_bytes(), (-0.025_f32).to_le_bytes());
        assert_eq!(edge[1], 0.);
        assert_eq!(edge[2], -0.25);
    }
}
