// PaperFly Stage v2.3.0 ParallelLayout, copyright 2026 businiaoyo.
// LicenseRef-MITNC-1.0, see project/stage/LICENSE.
use jni::{objects::JClass, sys::jboolean, JNIEnv};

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

// Keep the original single-precision division order and the committed grab point.
fn constrain(fraction: f32, cross: f32, extent: f32, anchor: f32) -> f32 {
    let limit = (cross / extent / 3.0).clamp(0.28, 0.38);
    let lower = limit.min(anchor);
    let upper = (1.0 - limit).max(anchor);
    if fraction < lower {
        lower + (fraction - lower) * 0.4
    } else if fraction > upper {
        upper + (fraction - upper) * 0.4
    } else {
        fraction
    }
}

#[no_mangle]
pub extern "system" fn Java_cn_paperfly_workbench_ParallelLayout_presetIndex(
    _: JNIEnv, _: JClass, count: i32, portrait: jboolean, pair_axis: i32,
) -> i32 {
    default_preset(count, portrait != 0, pair_axis)
}

#[no_mangle]
pub extern "system" fn Java_cn_paperfly_workbench_ParallelLayout_constrainDivider(
    _: JNIEnv, _: JClass, fraction: f32, cross: f32, extent: f32, anchor: f32,
) -> f32 {
    constrain(fraction, cross, extent, anchor)
}
