//! Android transport and handle ownership; document behavior lives in office::bridge.
use crate::office::bridge::OfficeBridge;
use crate::{jni_command_result, jni_string_arg};
use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use std::sync::OnceLock;

fn bridge() -> &'static OfficeBridge {
    static BRIDGE: OnceLock<OfficeBridge> = OnceLock::new();
    BRIDGE.get_or_init(OfficeBridge::default)
}

fn handle_result(env: &mut JNIEnv, result: Result<i64, String>) -> jlong {
    match result {
        Ok(handle) => handle,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_selfOfficeCreate(
    mut env: JNIEnv,
    _class: JClass,
    format: JString,
) -> jlong {
    let result = jni_string_arg(&mut env, &format, "office format")
        .and_then(|format| bridge().create_text(&format));
    handle_result(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_selfOfficeCreateWorkbook(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    sheet: JString,
) -> jlong {
    let result = (|| {
        let path = jni_string_arg(&mut env, &path, "office path")?;
        let sheet = jni_string_arg(&mut env, &sheet, "office sheet")?;
        bridge().create_workbook(&path, &sheet)
    })();
    handle_result(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_selfOfficeOpen(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jlong {
    let result =
        jni_string_arg(&mut env, &path, "office path").and_then(|path| bridge().open(&path));
    handle_result(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_selfOfficeQuery(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    request: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &request, "office query")
        .and_then(|request| bridge().query(handle, &request));
    jni_command_result(&mut env, result, "office query")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_selfOfficeExecute(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    request: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &request, "office command")
        .and_then(|request| bridge().execute(handle, &request));
    jni_command_result(&mut env, result, "office command")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_selfOfficeClose(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Err(error) = bridge().close(handle) {
        let _ = env.throw_new("java/lang/IllegalArgumentException", error);
    }
}
