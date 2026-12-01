use crate::{jni_int_array, jni_read_int_array, window_resource};
use jni::objects::{JClass, JIntArray};
use jni::sys::{jint, jintArray};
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
