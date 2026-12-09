use crate::{jni_int_array, jni_read_int_array, window_resource};
use jni::objects::{JClass, JIntArray};
use jni::sys::{jboolean, jint, jintArray};
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowResourcePlan(
    mut env: JNIEnv,
    _class: JClass,
    ids: JIntArray,
    flags: JIntArray,
    recency: JIntArray,
    available_cpu: jint,
    refresh_fps: jint,
) -> jintArray {
    let result = (|| {
        let ids = jni_read_int_array(&env, &ids)?;
        let flags = jni_read_int_array(&env, &flags)?;
        let recency = jni_read_int_array(&env, &recency)?;
        if ids.len() != flags.len() || ids.len() != recency.len() {
            return Err("Window resource input arrays must have equal lengths".to_owned());
        }
        Ok(window_resource::plan(
            &ids,
            &flags,
            &recency,
            available_cpu,
            refresh_fps,
        ))
    })();
    match result {
        Ok(values) => jni_int_array(&mut env, &values, "Window resource plan"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowResizePlan(
    mut env: JNIEnv,
    _class: JClass,
    current_w: jint,
    current_h: jint,
    requested_w: jint,
    requested_h: jint,
    min_edge: jint,
    max_edge: jint,
    even_only: jboolean,
) -> jintArray {
    let result = (|| {
        if current_w < 0 || current_h < 0 || requested_w < 0 || requested_h < 0 {
            return Err("Window resize dimensions must not be negative".to_owned());
        }
        if min_edge < 1 || max_edge < min_edge {
            return Err("Window resize edge bounds must satisfy 1 <= min_edge <= max_edge".to_owned());
        }
        Ok(window_resource::resize_plan(
            current_w,
            current_h,
            requested_w,
            requested_h,
            min_edge,
            max_edge,
            even_only != 0,
        ))
    })();
    match result {
        Ok(values) => jni_int_array(&mut env, &values, "Window resize plan"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowFrameSampleStrides(
    mut env: JNIEnv,
    _class: JClass,
    width: jint,
    height: jint,
) -> jintArray {
    let result = (|| {
        if width < 1 || height < 1 {
            return Err("Window frame size must be positive".to_owned());
        }
        Ok(window_resource::frame_sample_strides(width, height))
    })();
    match result {
        Ok(values) => jni_int_array(&mut env, &values, "Window frame sample strides"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}
