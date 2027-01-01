use super::*;

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_displayScaleProfile(
    mut env: JNIEnv,
    _class: JClass,
    desktop: jboolean,
    source_dpi: jint,
    system_font_permille: jint,
    scale: jint,
    font: jint,
    width_dp: jint,
    height_dp: jint,
) -> jintArray {
    let values = display_profiles::resolve(
        desktop == JNI_TRUE,
        source_dpi,
        system_font_permille,
        scale,
        font,
        width_dp,
        height_dp,
    );
    jni_int_array(&mut env, &values, "display profile")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_normalizeDisplayScale(
    _env: JNIEnv,
    _class: JClass,
    desktop: jboolean,
    value: jint,
) -> jint {
    display_profiles::normalize_scale(desktop == JNI_TRUE, value)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_normalizeDisplayFont(
    _env: JNIEnv,
    _class: JClass,
    value: jint,
) -> jint {
    display_profiles::normalize_font(value)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockGenieMeshDimensions(
    _env: JNIEnv,
    _class: JClass,
    source_left: jfloat,
    source_top: jfloat,
    source_right: jfloat,
    source_bottom: jfloat,
    target_left: jfloat,
    target_top: jfloat,
    target_right: jfloat,
    target_bottom: jfloat,
) -> jlong {
    let (columns, rows) = dock_genie_mesh_dimensions(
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
    );
    ((columns as i64) << 32 | rows as i64) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockGenieMeshVertices(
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
    let vertices = dock_genie_mesh(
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
    jni_float_array(&mut env, &vertices, "dock genie")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockMinimizeMeshVertices(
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
    effect: jint,
) -> jfloatArray {
    let vertices = dock_minimize_mesh(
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
        effect,
    );
    jni_float_array(&mut env, &vertices, "dock minimize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockMetricLayout(
    mut env: JNIEnv,
    _class: JClass,
    dock_height_dp: jint,
    icon_size_dp: jint,
    icon_scaled_size_dp: jint,
    icon_spacing_dp: jint,
    density: jfloat,
) -> jfloatArray {
    let values = match dock_metric_layout(
        dock_height_dp,
        icon_size_dp,
        icon_scaled_size_dp,
        icon_spacing_dp,
        density,
    ) {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_float_array(&mut env, &values, "dock metric")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockReflectionLayout(
    mut env: JNIEnv,
    _class: JClass,
    icon_size_px: jfloat,
    strength_percent: jint,
    gap_px: jfloat,
) -> jfloatArray {
    let values = dock_reflection_layout(icon_size_px, strength_percent, gap_px);
    jni_float_array(&mut env, &values, "dock reflection")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockPreviewSize(
    mut env: JNIEnv,
    _class: JClass,
    width_dp: jint,
    height_dp: jint,
    radius_dp: jint,
    density: jfloat,
) -> jfloatArray {
    let values = match dock_preview_size(width_dp, height_dp, radius_dp, density) {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_float_array(&mut env, &values, "dock preview")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockMinimizeProfile(
    _env: JNIEnv,
    _class: JClass,
    speed_percent: jint,
    frame_wait: jint,
    shift_held: jboolean,
) -> jlong {
    dock_minimize_profile(speed_percent, frame_wait, shift_held != 0)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockInteractionLayout(
    mut env: JNIEnv,
    _class: JClass,
    count: jint,
    separator_index: jint,
    separator_cells: jfloat,
    pointer_cell: jfloat,
    cell_size_px: jfloat,
    style: jint,
    max_scale_percent: jint,
    radius_percent: jint,
    lift_percent: jint,
    glow_percent: jint,
) -> jfloatArray {
    let values = match dock_interaction_layout(
        count.max(0) as usize,
        separator_index as usize,
        separator_cells,
        pointer_cell,
        cell_size_px,
        DockInteractionSpec {
            style,
            max_scale_percent,
            radius_percent,
            lift_percent,
            glow_percent,
        },
    ) {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_float_array(&mut env, &values, "dock interaction")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_ruleLayout(
    mut env: JNIEnv,
    _class: JClass,
    requested_widths: JIntArray,
    focus_index: jint,
    workspace_width: jint,
    workspace_height: jint,
    gap: jint,
) -> jintArray {
    let len = match env.get_array_length(&requested_widths) {
        Ok(len) => len.max(0) as usize,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                format!("rule layout width array length failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    let mut requested = vec![0_i32; len];
    if let Err(error) = env.get_int_array_region(&requested_widths, 0, &mut requested) {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            format!("rule layout width array read failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    let rects = rule_layout(
        &requested,
        focus_index.max(0) as usize,
        workspace_width,
        workspace_height,
        gap,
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
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemsFitGrid(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
    columns: jint,
    rows: jint,
    old_pitch_x: jint,
    old_pitch_y: jint,
    old_padding: jint,
    pitch_x: jint,
    pitch_y: jint,
    padding: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &state, "desktop item state").and_then(|json| {
        desktop_items_fit_grid(
            &json,
            columns,
            rows,
            [old_pitch_x, old_pitch_y, old_padding],
            [pitch_x, pitch_y, padding],
        )
    });
    jni_command_result(&mut env, result, "desktop grid")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemsTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    id: JString,
    title: JString,
    package_name: JString,
    user_id: jint,
    file_path: JString,
    parent_folder_id: JString,
    value0: jint,
    value1: jint,
    value2: jint,
    value3: jint,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "desktop item state")?;
        let id = jni_string_arg(&mut env, &id, "desktop item id")?;
        let title = jni_string_arg(&mut env, &title, "desktop item title")?;
        let package_name = jni_string_arg(&mut env, &package_name, "desktop item package")?;
        let file_path = jni_string_arg(&mut env, &file_path, "desktop item file path")?;
        let parent_folder_id = jni_string_arg(&mut env, &parent_folder_id, "desktop item parent")?;
        desktop_items_transition(DesktopItemsTransition {
            state_json: &state_json,
            action,
            id: &id,
            title: &title,
            package_name: &package_name,
            user_id,
            file_path: &file_path,
            parent_folder_id: &parent_folder_id,
            values: [value0, value1, value2, value3],
        })
    })();
    jni_command_result(&mut env, result, "desktop item transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemIds(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_ids(&state));
    jni_string_array_result(&mut env, result, "desktop item ids")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemTitles(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_titles(&state));
    jni_string_array_result(&mut env, result, "desktop item titles")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemPackages(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_packages(&state));
    jni_string_array_result(&mut env, result, "desktop item packages")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemFilePaths(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_file_paths(&state));
    jni_string_array_result(&mut env, result, "desktop item file paths")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemParents(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_parents(&state));
    jni_string_array_result(&mut env, result, "desktop item parents")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemData(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jintArray {
    let values = match jni_string_arg(&mut env, &state_json, "desktop item state")
        .and_then(|state| desktop_item_data(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_int_array(&mut env, &values, "desktop item data")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetsNormalize(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "desktop widget state")
        .and_then(|state| desktop_widgets_normalize(&state));
    jni_command_result(&mut env, result, "desktop widget normalize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetIds(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jlongArray {
    let values = match jni_string_arg(&mut env, &state_json, "desktop widget state")
        .and_then(|state| desktop_widget_ids(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let array: JLongArray = match env.new_long_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("desktop widget ids allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_long_array_region(&array, 0, &values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("desktop widget ids write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetData(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jintArray {
    let values = match jni_string_arg(&mut env, &state_json, "desktop widget state")
        .and_then(|state| desktop_widget_data(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let array: JIntArray = match env.new_int_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("desktop widget data allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("desktop widget data write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetsTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    id: jlong,
    widget_type: jint,
    value0: jint,
    value1: jint,
    value2: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "desktop widget state").and_then(|state| {
        desktop_widgets_transition(&state, action, id, widget_type, value0, value1, value2)
    });
    jni_command_result(&mut env, result, "desktop widget transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopWidgetClampPosition(
    mut env: JNIEnv,
    _class: JClass,
    left: jint,
    top: jint,
    host_width: jint,
    host_height: jint,
    widget_width: jint,
    widget_height: jint,
) -> jintArray {
    let (left, top) = match desktop_widget_clamp_position(
        left,
        top,
        host_width,
        host_height,
        widget_width,
        widget_height,
    ) {
        Ok(position) => position,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let array: JIntArray = match env.new_int_array(2) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("desktop widget clamp result allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &[left, top]) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("desktop widget clamp result write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_appWidgetsNormalize(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "app widget state")
        .and_then(|state| app_widgets_normalize(&state));
    jni_command_result(&mut env, result, "app widget normalize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_appWidgetsTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    command_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "app widget state").and_then(|state| {
        jni_string_arg(&mut env, &command_json, "app widget command")
            .and_then(|command| app_widgets_transition(&state, &command))
    });
    jni_command_result(&mut env, result, "app widget transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    identity: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "workbench state")?;
        let identity = jni_string_arg(&mut env, &identity, "workbench identity")?;
        workbench_transition(&state_json, action, &identity)
    })();
    jni_command_result(&mut env, result, "workbench transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchIdentitiesNative(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "workbench state")
        .and_then(|state| workbench_identities(&state));
    jni_command_result(&mut env, result, "workbench identities")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchSelectedIdentityNative(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "workbench state")
        .and_then(|state| workbench_selected_identity(&state));
    jni_command_result(&mut env, result, "workbench selected identity")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopItemsMigrateV1(
    mut env: JNIEnv,
    _class: JClass,
    old_json: JString,
    current_user_id: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &old_json, "desktop items migration")
        .and_then(|old_json| desktop_items_migrate_v1(&old_json, current_user_id));
    jni_command_result(&mut env, result, "desktop items migration")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_workbenchMigrateV1(
    mut env: JNIEnv,
    _class: JClass,
    old_json: JString,
    current_user_id: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &old_json, "workbench migration")
        .and_then(|old_json| workbench_migrate_v1(&old_json, current_user_id));
    jni_command_result(&mut env, result, "workbench migration")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineCount(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    browser_search_engine_count() as jint
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineTitleNative(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
) -> jstring {
    jni_command_result(
        &mut env,
        browser_search_engine_spec(engine_id).map(|spec| spec.title.to_string()),
        "browser search engine title",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineShortLabelNative(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
) -> jstring {
    jni_command_result(
        &mut env,
        browser_search_engine_spec(engine_id).map(|spec| spec.short_label.to_string()),
        "browser search engine short label",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserSearchEngineHomeHintNative(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
) -> jstring {
    jni_command_result(
        &mut env,
        browser_search_engine_spec(engine_id).map(|spec| spec.home_hint.to_string()),
        "browser search engine home hint",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserResolveInput(
    mut env: JNIEnv,
    _class: JClass,
    engine_id: jint,
    input: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &input, "browser input")
        .and_then(|input| browser_resolve_input(engine_id, &input));
    jni_command_result(&mut env, result, "browser resolve input")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryTransition(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    action: jint,
    url: JString,
    title: JString,
    timestamp: jlong,
    old_url: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "browser library state")?;
        let url = jni_string_arg(&mut env, &url, "browser library url")?;
        let title = jni_string_arg(&mut env, &title, "browser library title")?;
        let old_url = jni_string_arg(&mut env, &old_url, "browser library old url")?;
        browser_library_transition(BrowserLibraryTransition {
            state_json: &state_json,
            action,
            url: &url,
            title: &title,
            timestamp,
            old_url: &old_url,
        })
    })();
    jni_command_result(&mut env, result, "browser library transition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryEntries(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    collection: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "browser library state")
        .and_then(|state_json| browser_library_entries(&state_json, collection));
    jni_command_result(&mut env, result, "browser library entries")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryQuery(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    collection: jint,
    query: JString,
    offset: jint,
    limit: jint,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "browser library state")?;
        let query = jni_string_arg(&mut env, &query, "browser library query")?;
        browser_library_query(&state_json, collection, &query, offset, limit)
    })();
    jni_command_result(&mut env, result, "browser library query")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryNormalizeUrl(
    mut env: JNIEnv,
    _class: JClass,
    url: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &url, "browser library url")
        .and_then(|url| browser_library_normalize_url(&url));
    jni_command_result(&mut env, result, "browser library normalize url")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_browserLibraryEmptyState(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        browser_library_empty_state(),
        "browser library empty state",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowRouteStorageV1ToCurrentId(
    mut env: JNIEnv,
    _class: JClass,
    stored: JString,
) -> jint {
    let result = jni_string_arg(&mut env, &stored, "persisted window route")
        .and_then(|stored| window_route_storage_v1_to_current_id(&stored));
    match result {
        Ok(route) => route,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowRouteLabelNative(
    mut env: JNIEnv,
    _class: JClass,
    route: jint,
) -> jstring {
    match window_route_label(route) {
        Ok(label) => jni_string_result(&mut env, label.to_string(), "window route label"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_windowRouteSummaryNative(
    mut env: JNIEnv,
    _class: JClass,
    route: jint,
) -> jstring {
    match window_route_summary(route) {
        Ok(summary) => jni_string_result(&mut env, summary.to_string(), "window route summary"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegeChannelPlan(
    mut env: JNIEnv,
    _class: JClass,
    channel: jint,
) -> jintArray {
    match privilege_channel_plan(channel) {
        Ok(plan) => jni_int_array(&mut env, &plan, "privilege channel plan"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegeChannelLabelNative(
    mut env: JNIEnv,
    _class: JClass,
    channel: jint,
) -> jstring {
    match privilege_channel_label(channel) {
        Ok(label) => jni_string_result(&mut env, label.to_string(), "privilege channel label"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegeChannelSummaryNative(
    mut env: JNIEnv,
    _class: JClass,
    channel: jint,
) -> jstring {
    match privilege_channel_summary(channel) {
        Ok(summary) => {
            jni_string_result(&mut env, summary.to_string(), "privilege channel summary")
        }
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_coreReadinessReadyNative(
    _env: JNIEnv,
    _class: JClass,
    wireless_debug_connected: jboolean,
    privileged_transport_ready: jboolean,
    display_session_ready: jboolean,
    input_bridge_ready: jboolean,
    target_task_attached: jboolean,
) -> jboolean {
    if core_readiness_ready(
        wireless_debug_connected != JNI_FALSE,
        privileged_transport_ready != JNI_FALSE,
        display_session_ready != JNI_FALSE,
        input_bridge_ready != JNI_FALSE,
        target_task_attached != JNI_FALSE,
    ) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_coreReadinessReportNative(
    mut env: JNIEnv,
    _class: JClass,
    wireless_debug_connected: jboolean,
    privileged_transport_ready: jboolean,
    display_session_ready: jboolean,
    input_bridge_ready: jboolean,
    target_task_attached: jboolean,
) -> jstring {
    jni_string_result(
        &mut env,
        core_readiness_report(
            wireless_debug_connected != JNI_FALSE,
            privileged_transport_ready != JNI_FALSE,
            display_session_ready != JNI_FALSE,
            input_bridge_ready != JNI_FALSE,
            target_task_attached != JNI_FALSE,
        ),
        "core readiness report",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerPrincipleNative(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        container_principle().to_string(),
        "container principle",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerSessionBlueprintNative(
    mut env: JNIEnv,
    _class: JClass,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    requested_density_dpi: jint,
) -> jstring {
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        container_session_blueprint(
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
            requested_density_dpi,
        ),
        "container session blueprint",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerCoreLaunchScriptNative(
    mut env: JNIEnv,
    _class: JClass,
    host_package: JString,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
) -> jstring {
    let host_package = match jni_string_arg(&mut env, &host_package, "host package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        container_core_launch_script(
            &host_package,
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
        ),
        "container core launch script",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_containerWirelessDebugCommandsNative(
    mut env: JNIEnv,
    _class: JClass,
    host_package: JString,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    display_id: jint,
) -> jstring {
    let host_package = match jni_string_arg(&mut env, &host_package, "host package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        container_wireless_debug_commands(
            &host_package,
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
            display_id,
        ),
        "wireless debug command plan",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegedCommandExplainNative(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        privileged_command_explain().to_string(),
        "privileged command explanation",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_privilegedCommandPlanNative(
    mut env: JNIEnv,
    _class: JClass,
    host_package: JString,
    target_package: JString,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    display_id: jint,
) -> jstring {
    let host_package = match jni_string_arg(&mut env, &host_package, "host package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_string_result(
        &mut env,
        privileged_command_plan(
            &host_package,
            &target_package,
            WindowRect {
                left,
                top,
                right,
                bottom,
            },
            display_id,
        ),
        "privileged command plan",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperUrisDecode(
    mut env: JNIEnv,
    _class: JClass,
    encoded: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &encoded, "wallpaper URI list")
        .and_then(|encoded| wallpaper_uris_decode(&encoded));
    jni_string_array_result(&mut env, result, "wallpaper URI list")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperUrisEncode(
    mut env: JNIEnv,
    _class: JClass,
    uris: JObjectArray,
) -> jstring {
    let result = jni_string_array_arg(&mut env, &uris, "wallpaper URI list")
        .and_then(|uris| wallpaper_uris_encode(&uris));
    jni_command_result(&mut env, result, "wallpaper URI list")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adaptiveDesktopMetrics(
    mut env: JNIEnv,
    _class: JClass,
    width_dp: jint,
    height_dp: jint,
) -> jintArray {
    jni_int_array(
        &mut env,
        &adaptive_desktop_metrics(width_dp, height_dp),
        "adaptive desktop metrics",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_normalizeCustomizationInt(
    mut env: JNIEnv,
    _class: JClass,
    setting: jint,
    value: jint,
) -> jint {
    match normalize_customization_int(setting, value) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_customizationEnumCurrentId(
    mut env: JNIEnv,
    _class: JClass,
    setting: jint,
    stored: JString,
) -> jint {
    let result = jni_string_arg(&mut env, &stored, "customization enum")
        .and_then(|stored| customization_enum_current_id(setting, &stored));
    match result {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopAppLaunchStrategy(
    mut env: JNIEnv,
    _class: JClass,
    display_mode: jint,
    android_launch_style: jint,
    built_in: jboolean,
) -> jint {
    match desktop_app_launch_strategy(display_mode, android_launch_style, built_in != JNI_FALSE) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            DESKTOP_APP_LAUNCH_WINDOW
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperRotationIndex(
    mut env: JNIEnv,
    _class: JClass,
    item_count: jint,
    interval_minutes: jint,
    epoch_minute: jlong,
) -> jint {
    match wallpaper_rotation_index(item_count, interval_minutes, epoch_minute) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_wallpaperDayPeriodId(
    mut env: JNIEnv,
    _class: JClass,
    day_start_hour: jint,
    night_start_hour: jint,
    current_hour: jint,
) -> jint {
    match wallpaper_day_period_id(day_start_hour, night_start_hour, current_hour) {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_defaultLandscapeWindowBoundsPacked(
    mut env: JNIEnv,
    _class: JClass,
    parent_width: jint,
    parent_height: jint,
    inset: jint,
    preferred_height: jint,
    cascade_index: jint,
    cascade_step: jint,
) -> jintArray {
    let rect = default_landscape_window_bounds(
        parent_width,
        parent_height,
        inset,
        preferred_height,
        cascade_index,
        cascade_step,
    );
    jni_int_array(
        &mut env,
        &[rect.left, rect.top, rect.right, rect.bottom],
        "default landscape bounds",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_defaultCenteredWindowBoundsPacked(
    mut env: JNIEnv,
    _class: JClass,
    parent_width: jint,
    parent_height: jint,
    inset: jint,
    preferred_width: jint,
    preferred_height: jint,
    cascade_index: jint,
    cascade_step: jint,
) -> jintArray {
    let rect = default_centered_window_bounds(
        parent_width,
        parent_height,
        inset,
        preferred_width,
        preferred_height,
        cascade_index,
        cascade_step,
    );
    jni_int_array(
        &mut env,
        &[rect.left, rect.top, rect.right, rect.bottom],
        "default centered bounds",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_snapWindowTargetPacked(
    mut env: JNIEnv,
    _class: JClass,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
    parent_width: jint,
    parent_height: jint,
    threshold: jint,
) -> jintArray {
    let (kind, target) = snap_window_target(
        WindowRect {
            left,
            top,
            right,
            bottom,
        },
        parent_width,
        parent_height,
        threshold,
    );
    match target {
        Some(rect) => jni_int_array(
            &mut env,
            &[kind, rect.left, rect.top, rect.right, rect.bottom],
            "window snap target",
        ),
        None => jni_int_array(&mut env, &[SNAP_NONE], "window snap target"),
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopSingleInstanceWindowId(
    mut env: JNIEnv,
    _class: JClass,
    target_package: JString,
    open_windows: JString,
) -> jint {
    let target_package = match jni_string_arg(&mut env, &target_package, "target package") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return -1;
        }
    };
    let open_windows = match jni_string_arg(&mut env, &open_windows, "open windows") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return -1;
        }
    };
    match desktop_single_instance_window_id(&target_package, &open_windows) {
        Ok(window_id) => window_id,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_desktopAppIdentity(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
    user_id: jint,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "application package")
        .and_then(|package_name| desktop_app_identity(&package_name, user_id));
    jni_command_result(&mut env, result, "application identity")
}

/// Cheap container sniffing for file routing; an empty string means "unknown".
#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_fileSignature(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &path, "file path").map(|path| {
        file_signature::file_signature(&path)
            .unwrap_or_default()
            .to_owned()
    });
    jni_command_result(&mut env, result, "file signature")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherCloneAdd(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
    package_name: JString,
    user_id: jint,
    label: JString,
) -> jstring {
    let result = (|| {
        let state = jni_string_arg(&mut env, &state, "clone catalog")?;
        let package_name = jni_string_arg(&mut env, &package_name, "clone package")?;
        let label = jni_string_arg(&mut env, &label, "clone label")?;
        launcher_clone_add(&state, &package_name, user_id, &label)
    })();
    jni_command_result(&mut env, result, "clone catalog")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherClonePackages(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state, "clone catalog")
        .and_then(|state| launcher_clone_packages(&state));
    jni_string_array_result(&mut env, result, "clone packages")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherCloneLabels(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state, "clone catalog")
        .and_then(|state| launcher_clone_labels(&state));
    jni_string_array_result(&mut env, result, "clone labels")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherCloneUserIds(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
) -> jintArray {
    let result = jni_string_arg(&mut env, &state, "clone catalog")
        .and_then(|state| launcher_clone_user_ids(&state));
    match result {
        Ok(users) => jni_int_array(&mut env, &users, "clone users"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_niriTransition(
    mut env: JNIEnv,
    _class: JClass,
    state: JIntArray,
    visible_ids: JIntArray,
    action: jint,
    target_id: jint,
    arg0: jint,
    arg1: jint,
    arg2: jint,
    arg3: jint,
    viewport_width: jint,
    viewport_height: jint,
    gap_px: jint,
    center_mode: jint,
    center_single: jboolean,
) -> jintArray {
    let result = (|| {
        let packed = jni_read_int_array(&env, &state)?;
        let visible = jni_read_int_array(&env, &visible_ids)?;
        niri::niri_transition(
            &packed,
            &visible,
            action,
            target_id,
            arg0,
            arg1,
            arg2,
            arg3,
            viewport_width,
            viewport_height,
            gap_px,
        )
        .and_then(|next| niri::centering::apply(&packed, next, &visible, center_mode, center_single != 0))
    })();
    match result {
        Ok(result) => jni_int_array(&mut env, &result, "niri transition"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_niriLayout(
    mut env: JNIEnv,
    _class: JClass,
    state: JIntArray,
    visible_ids: JIntArray,
    viewport_width: jint,
    viewport_height: jint,
    gap_px: jint,
    center_mode: jint,
    center_single: jboolean,
) -> jintArray {
    let result = (|| {
        let packed = jni_read_int_array(&env, &state)?;
        let visible = jni_read_int_array(&env, &visible_ids)?;
        niri::niri_layout(&packed, &visible, viewport_width, viewport_height, gap_px)
            .and_then(|next| niri::centering::apply(&packed, next, &visible, center_mode, center_single != 0))
    })();
    match result {
        Ok(result) => jni_int_array(&mut env, &result, "niri layout"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutPack(
    _env: JNIEnv,
    _class: JClass,
    key_code: jint,
    ctrl: jboolean,
    alt: jboolean,
    shift: jboolean,
    meta: jboolean,
) -> jlong {
    shortcut_pack(
        key_code,
        ctrl != JNI_FALSE,
        alt != JNI_FALSE,
        shift != JNI_FALSE,
        meta != JNI_FALSE,
    ) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutDefaultPacked(
    mut env: JNIEnv,
    _class: JClass,
    action: jint,
) -> jlong {
    match shortcut_default(action) {
        Ok(value) => value as jlong,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutIsModifierOnly(
    _env: JNIEnv,
    _class: JClass,
    key_code: jint,
) -> jboolean {
    if shortcut_is_modifier_only(key_code) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutConflictIndex(
    mut env: JNIEnv,
    _class: JClass,
    current: JLongArray,
    candidate: jlong,
    except_index: jint,
) -> jint {
    let length = match env.get_array_length(&current) {
        Ok(length) => length.max(0) as usize,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("shortcut array length read failed: {error}"),
            );
            return -1;
        }
    };
    let mut values = vec![0 as jlong; length];
    if let Err(error) = env.get_long_array_region(&current, 0, &mut values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("shortcut array read failed: {error}"),
        );
        return -1;
    }
    shortcut_conflict_index(&values, candidate, except_index)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutUnpack(
    mut env: JNIEnv,
    _class: JClass,
    packed: jlong,
) -> jintArray {
    let values = shortcut_unpack(packed);
    let array: JIntArray = match env.new_int_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("shortcut unpack allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_int_array_region(&array, 0, &values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("shortcut unpack write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutEncodeRecord(
    mut env: JNIEnv,
    _class: JClass,
    packed: jlong,
) -> jstring {
    jni_command_result(
        &mut env,
        Ok(shortcut_encode_record(packed)),
        "shortcut encode record",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shortcutDecodeRecord(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
) -> jlong {
    let result = jni_string_arg(&mut env, &raw, "shortcut record")
        .and_then(|raw| shortcut_decode_record(&raw));
    match result {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidPairingCode(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "pairing code") {
        Ok(value) => jni_bool(adb_valid_pairing_code(value.trim())),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidPackage(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "package") {
        Ok(value) => jni_bool(adb_valid_package(&value)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidToken(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "token") {
        Ok(value) => jni_bool(adb_valid_token(&value)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbValidComponent(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &value, "component") {
        Ok(value) => jni_bool(adb_valid_component(&value)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbShellQuote(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jstring {
    match jni_string_arg(&mut env, &value, "shell quote") {
        Ok(value) => jni_string_result(&mut env, adb_shell_quote(&value), "shell quote"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbParseShellUid(
    mut env: JNIEnv,
    _class: JClass,
    output: JString,
) -> jint {
    match jni_string_arg(&mut env, &output, "shell uid output") {
        Ok(output) => adb_parse_shell_uid(&output).unwrap_or(-1),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbParseLauncherComponent(
    mut env: JNIEnv,
    _class: JClass,
    output: JString,
) -> jstring {
    match jni_string_arg(&mut env, &output, "launcher component output") {
        Ok(output) => jni_string_result(
            &mut env,
            adb_parse_launcher_component(&output).unwrap_or_default(),
            "launcher component",
        ),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbFirstPid(
    mut env: JNIEnv,
    _class: JClass,
    output: JString,
) -> jint {
    match jni_string_arg(&mut env, &output, "pid output") {
        Ok(output) => adb_first_pid(&output).unwrap_or(-1),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbIsClassesDexEntry(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jboolean {
    match jni_string_arg(&mut env, &name, "dex entry name") {
        Ok(name) => jni_bool(adb_is_classes_dex_entry(&name)),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbShellUidProbeCommand(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_shell_uid_probe_command().to_string(),
        "shell uid probe",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbLaunchOnDisplayCommand(
    mut env: JNIEnv,
    _class: JClass,
    display_id: jint,
    component: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &component, "launcher component")
        .and_then(|component| adb_launch_on_display_command(display_id, &component));
    jni_command_result(&mut env, result, "launch on display command")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreGrantCommands(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "core grant package")
        .and_then(|package| adb_core_grant_commands(&package));
    jni_command_result(&mut env, result, "core grant commands")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreApkPathCommands(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "core APK package")
        .and_then(|package| adb_core_apk_path_commands(&package));
    jni_command_result(&mut env, result, "core APK path commands")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreOrderedRuntimes(
    mut env: JNIEnv,
    _class: JClass,
    app_process_paths: JString,
    abi_list: JString,
    zygote: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let app_process_paths = jni_string_arg(&mut env, &app_process_paths, "app_process paths")?;
        let abi_list = jni_string_arg(&mut env, &abi_list, "ABI list")?;
        let zygote = jni_string_arg(&mut env, &zygote, "zygote")?;
        Ok(adb_core_ordered_runtimes(
            &app_process_paths,
            &abi_list,
            &zygote,
        ))
    })();
    jni_command_result(&mut env, result, "core ordered runtimes")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreDetachModes(
    mut env: JNIEnv,
    _class: JClass,
    has_setsid: jboolean,
    has_nohup: jboolean,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_core_detach_modes(has_setsid != JNI_FALSE, has_nohup != JNI_FALSE),
        "core detach modes",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreStopCommand(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_core_stop_command().to_string(),
        "core stop command",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreQueryPidsCommand(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(
        &mut env,
        adb_core_query_pids_command().to_string(),
        "core PID query command",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbCoreStartCommand(
    mut env: JNIEnv,
    _class: JClass,
    runtime_path: JString,
    classpath: JString,
    detach_mode: JString,
    token_file: JString,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let runtime_path = jni_string_arg(&mut env, &runtime_path, "runtime path")?;
        let classpath = jni_string_arg(&mut env, &classpath, "runtime classpath")?;
        let detach_mode = jni_string_arg(&mut env, &detach_mode, "detach mode")?;
        let token_file = jni_string_arg(&mut env, &token_file, "core token file")?;
        adb_core_start_command(&runtime_path, &classpath, &detach_mode, &token_file)
    })();
    jni_command_result(&mut env, result, "core start command")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_adbLauncherResolveCommands(
    mut env: JNIEnv,
    _class: JClass,
    package_name: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &package_name, "launcher package")
        .and_then(|package| adb_launcher_resolve_commands(&package));
    jni_command_result(&mut env, result, "launcher resolve commands")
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

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotNormalize(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_normalize(&state));
    jni_command_result(&mut env, result, "launcher snapshot normalize")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotAdd(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    package_name: JString,
    label: JString,
    source_modified_ms: jlong,
) -> jstring {
    let result = (|| -> Result<String, String> {
        let state_json = jni_string_arg(&mut env, &state_json, "launcher snapshot")?;
        let package_name = jni_string_arg(&mut env, &package_name, "launcher package")?;
        let label = jni_string_arg(&mut env, &label, "launcher label")?;
        launcher_snapshot_add(&state_json, &package_name, &label, source_modified_ms)
    })();
    jni_command_result(&mut env, result, "launcher snapshot add")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotPackages(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_packages(&state));
    jni_string_array_result(&mut env, result, "launcher snapshot packages")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotLabels(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jobjectArray {
    let result = jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_labels(&state));
    jni_string_array_result(&mut env, result, "launcher snapshot labels")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_launcherSnapshotModified(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jlongArray {
    let values = match jni_string_arg(&mut env, &state_json, "launcher snapshot")
        .and_then(|state| launcher_snapshot_modified(&state))
    {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    jni_long_array(&mut env, &values, "launcher snapshot modified")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_remoteProtocolSanitizeField(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jstring {
    match jni_string_arg(&mut env, &value, "remote protocol field") {
        Ok(value) => jni_string_result(
            &mut env,
            remote_protocol_sanitize_field(&value),
            "remote protocol field",
        ),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_remoteIsPrivatePeer(
    mut env: JNIEnv,
    _class: JClass,
    address: JString,
) -> jboolean {
    let result = jni_string_arg(&mut env, &address, "remote peer address")
        .and_then(|address| remote_is_private_peer(&address));
    match result {
        Ok(value) => jni_bool(value),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            JNI_FALSE
        }
    }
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

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockWindowPlan(
    mut env: JNIEnv,
    _class: JClass,
    ids: JIntArray,
    identities: JObjectArray,
    flags: JIntArray,
    focused: jint,
    pinned: JObjectArray,
    to_icon: jboolean,
) -> jintArray {
    let result = (|| -> Result<Vec<i32>, String> {
        let ids = jni_read_int_array(&env, &ids)?;
        let flags = jni_read_int_array(&env, &flags)?;
        let identities = jni_string_array_arg(&mut env, &identities, "Dock identities")?;
        let pinned = jni_string_array_arg(&mut env, &pinned, "Dock pinned identities")?;
        dock_window_plan(
            &ids,
            &identities,
            &flags,
            focused,
            &pinned,
            to_icon == JNI_TRUE,
        )
    })();
    match result {
        Ok(values) => jni_int_array(&mut env, &values, "Dock plan"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_dockDragLayout(
    mut env: JNIEnv,
    _class: JClass,
    centers: JIntArray,
    source: jint,
    pinned: jint,
    pointer: jfloat,
    ghost: jfloat,
    divider: jfloat,
    pitch: jfloat,
    outside: jboolean,
    external: jboolean,
) -> jintArray {
    let positions = match jni_read_int_array(&env, &centers) {
        Ok(values) => values,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            return std::ptr::null_mut();
        }
    };
    let plan = dock_windows::drag_layout(
        &positions, source, pinned as usize, pointer, ghost, divider, pitch,
        outside == JNI_TRUE, external == JNI_TRUE,
    );
    jni_int_array(&mut env, &plan, "dock drag")
}
