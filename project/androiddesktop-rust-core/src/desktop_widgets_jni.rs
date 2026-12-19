use super::{
    desktop_widgets_drag_preview, desktop_widgets_place_new, desktop_widgets_resolve_layout,
    desktop_widgets_snap_position,
};
use crate::{jni_int_array, jni_read_int_array, jni_string_arg};
use jni::objects::{JClass, JIntArray, JString};
use jni::sys::{jint, jintArray, jlong};
use jni::JNIEnv;

fn desktop_widget_geometry(
    env: &JNIEnv,
    widths: &JIntArray,
    heights: &JIntArray,
) -> Result<(Vec<i32>, Vec<i32>), String> {
    Ok((
        jni_read_int_array(env, widths).map_err(|error| format!("widget widths: {error}"))?,
        jni_read_int_array(env, heights).map_err(|error| format!("widget heights: {error}"))?,
    ))
}

fn desktop_widget_int_array_result(
    env: &mut JNIEnv,
    result: Result<Vec<i32>, String>,
    label: &str,
) -> jintArray {
    match result {
        Ok(values) => jni_int_array(env, &values, label),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopWidgetNative_desktopWidgetsResolveLayout(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    widths: JIntArray,
    heights: JIntArray,
    host_width: jint,
    host_height: jint,
    gap: jint,
    step: jint,
    preferred_id: jlong,
) -> jintArray {
    let result = (|| {
        let state_json = jni_string_arg(&mut env, &state_json, "desktop widget state")?;
        let (widths, heights) = desktop_widget_geometry(&env, &widths, &heights)?;
        desktop_widgets_resolve_layout(
            &state_json,
            &widths,
            &heights,
            host_width,
            host_height,
            gap,
            step,
            preferred_id,
        )
    })();
    desktop_widget_int_array_result(&mut env, result, "desktop widget layout")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopWidgetNative_desktopWidgetsPlaceNew(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    widths: JIntArray,
    heights: JIntArray,
    new_id: jlong,
    host_width: jint,
    host_height: jint,
    gap: jint,
    step: jint,
) -> jintArray {
    let result = (|| {
        let state_json = jni_string_arg(&mut env, &state_json, "desktop widget state")?;
        let (widths, heights) = desktop_widget_geometry(&env, &widths, &heights)?;
        desktop_widgets_place_new(
            &state_json,
            &widths,
            &heights,
            new_id,
            host_width,
            host_height,
            gap,
            step,
        )
    })();
    desktop_widget_int_array_result(&mut env, result, "desktop widget placement")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopWidgetNative_desktopWidgetsDragPreview(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    widths: JIntArray,
    heights: JIntArray,
    dragged_id: jlong,
    dragged_left: jint,
    dragged_top: jint,
    host_width: jint,
    host_height: jint,
    gap: jint,
    step: jint,
) -> jintArray {
    let result = (|| {
        let state_json = jni_string_arg(&mut env, &state_json, "desktop widget state")?;
        let (widths, heights) = desktop_widget_geometry(&env, &widths, &heights)?;
        desktop_widgets_drag_preview(
            &state_json,
            &widths,
            &heights,
            dragged_id,
            dragged_left,
            dragged_top,
            host_width,
            host_height,
            gap,
            step,
        )
    })();
    desktop_widget_int_array_result(&mut env, result, "desktop widget drag preview")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopWidgetNative_desktopWidgetsSnapPosition(
    mut env: JNIEnv,
    _class: JClass,
    left: jint,
    top: jint,
    widget_width: jint,
    widget_height: jint,
    host_width: jint,
    host_height: jint,
    step: jint,
) -> jintArray {
    let result = desktop_widgets_snap_position(
        left,
        top,
        widget_width,
        widget_height,
        host_width,
        host_height,
        step,
    )
    .map(|(left, top)| vec![left, top]);
    desktop_widget_int_array_result(&mut env, result, "desktop widget snap")
}
