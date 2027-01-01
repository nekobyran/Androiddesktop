    use super::*;

    #[test]
    fn clone_identity_keeps_each_android_user_in_a_separate_window() {
        let original = desktop_app_identity("com.example.app", 0).unwrap();
        let first_clone = desktop_app_identity("com.example.app", 10).unwrap();
        let second_clone = desktop_app_identity("com.example.app", 11).unwrap();
        let open = format!("1\t{original}\n2\t{first_clone}\n3\t{second_clone}\n4\t{first_clone}");
        assert_eq!(
            desktop_single_instance_window_id(&original, &open).unwrap(),
            1
        );
        assert_eq!(
            desktop_single_instance_window_id(&first_clone, &open).unwrap(),
            4
        );
        assert_eq!(
            desktop_single_instance_window_id(&second_clone, &open).unwrap(),
            3
        );
        assert!(desktop_app_identity("com.example.app", -1).is_err());
    }

    #[test]
    fn clone_catalog_preserves_independent_users_and_renames_one_identity() {
        let first = launcher_clone_add("[]", "com.example.app", 10, "工作账户").unwrap();
        let both = launcher_clone_add(&first, "com.example.app", 11, "个人账户").unwrap();
        let renamed = launcher_clone_add(&both, "com.example.app", 10, "工作 | 账户").unwrap();
        assert_eq!(
            launcher_clone_packages(&renamed).unwrap(),
            vec!["com.example.app", "com.example.app"]
        );
        assert_eq!(launcher_clone_user_ids(&renamed).unwrap(), vec![10, 11]);
        assert_eq!(
            launcher_clone_labels(&renamed).unwrap(),
            vec!["工作 | 账户", "个人账户"]
        );
        assert!(launcher_clone_add("[]", "com.example.app", 0, "original").is_err());
        assert!(launcher_clone_user_ids("invalid json").is_err());
    }

    #[test]
    fn dock_minimize_effects_share_endpoints_and_stay_distinct() {
        let source = FloatRect {
            left: 40.0,
            top: 240.0,
            right: 1040.0,
            bottom: 1560.0,
        };
        let target = FloatRect {
            left: 460.0,
            top: 2020.0,
            right: 540.0,
            bottom: 2100.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let expected = (columns + 1) * (rows + 1) * 2;

        for effect in [
            DOCK_MINIMIZE_EFFECT_GENIE,
            DOCK_MINIMIZE_EFFECT_SCALE,
            DOCK_MINIMIZE_EFFECT_SUCK,
        ] {
            let start = dock_minimize_mesh(source, target, 0.0, effect);
            let end = dock_minimize_mesh(source, target, 1.0, effect);
            assert_eq!(start.len(), expected, "effect {effect} vertex count");
            assert_eq!(end.len(), expected, "effect {effect} vertex count");
            assert_eq!(start, rectangular_mesh(source, columns, rows));
            assert_eq!(end, rectangular_mesh(target, columns, rows));
        }

        let genie = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_GENIE);
        let scale = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SCALE);
        let suck = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SUCK);
        assert_ne!(genie, scale);
        assert_ne!(genie, suck);
        assert_ne!(scale, suck);
    }

    #[test]
    fn dock_minimize_suck_pinches_cross_axis_below_the_target_width() {
        let source = FloatRect {
            left: 40.0,
            top: 240.0,
            right: 1040.0,
            bottom: 1560.0,
        };
        let target = FloatRect {
            left: 460.0,
            top: 2020.0,
            right: 540.0,
            bottom: 2100.0,
        };
        // Dock is below the window, so the mesh runs Bottom: main axis is Y and the cross axis is X.
        assert_eq!(
            dock_genie_direction(source, target),
            DockGenieDirection::Bottom
        );
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let mesh = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SUCK);
        let stride = (columns + 1) * 2;

        // Row 0 lags (local 0.25) and the last row leads; the middle row sits exactly at local 0.5,
        // where travel = 0.25 and the pinch narrows the row to 65% of the un-pinched interpolation.
        let row_width = |row: usize| -> f32 {
            let start = row * stride;
            let mut min_x = f32::MAX;
            let mut max_x = f32::MIN;
            for pair in mesh[start..start + stride].chunks_exact(2) {
                min_x = min_x.min(pair[0]);
                max_x = max_x.max(pair[0]);
            }
            max_x - min_x
        };
        let unpinched = 1000.0 + (80.0 - 1000.0) * 0.25;
        let middle = row_width(rows / 2);
        assert!(
            (middle - unpinched * (1.0 - DOCK_MINIMIZE_SUCK_PINCH)).abs() < 0.5,
            "middle row width {middle} should be the pinched {:.1}",
            unpinched * (1.0 - DOCK_MINIMIZE_SUCK_PINCH)
        );
        assert!(
            middle < unpinched,
            "suck must pinch below the un-pinched width"
        );
        assert!(
            row_width(0) > row_width(rows),
            "the Dock-facing edge must lead"
        );
    }

    #[test]
    fn dock_minimize_scale_mesh_has_no_row_stagger() {
        let source = FloatRect {
            left: 0.0,
            top: 0.0,
            right: 800.0,
            bottom: 1200.0,
        };
        let target = FloatRect {
            left: 300.0,
            top: 900.0,
            right: 500.0,
            bottom: 1100.0,
        };
        let mesh = dock_minimize_mesh(source, target, 0.5, DOCK_MINIMIZE_EFFECT_SCALE);
        let (columns, _rows) = dock_genie_mesh_dimensions(source, target);
        let stride = (columns + 1) * 2;
        // Every row must be the same uniform scale of the source row, so the row-to-row spacing
        // stays proportional to the source rectangle rather than lagging like the Genie mesh.
        let first_top = mesh[1];
        let second_top = mesh[stride + 1];
        let last_top = mesh[mesh.len() - stride + 1];
        let step_one = second_top - first_top;
        let step_last = last_top - mesh[mesh.len() - 2 * stride + 1];
        assert!((step_one - step_last).abs() < 0.001);
    }

    fn desktop_transition<'a>(
        state_json: &'a str,
        action: i32,
        id: &'a str,
        title: &'a str,
        package_name: &'a str,
        parent_folder_id: &'a str,
        values: [i32; 4],
    ) -> Result<String, String> {
        desktop_items_transition(DesktopItemsTransition {
            state_json,
            action,
            id,
            title,
            package_name,
            user_id: 0,
            file_path: "",
            parent_folder_id,
            values,
        })
    }

    #[test]
    fn browser_search_engine_contract_is_rust_owned() {
        assert_eq!(browser_search_engine_count(), 4);
        let bing = browser_search_engine_spec(0).unwrap();
        assert_eq!(bing.title, "Bing");
        assert_eq!(bing.short_label, "B");
        assert!(bing.home_hint.contains("Bing"));
        assert!(browser_search_engine_spec(4).is_err());
    }

    #[test]
    fn browser_input_resolution_handles_urls_hosts_and_searches() {
        assert_eq!(
            browser_resolve_input(0, " https://example.com/a ").unwrap(),
            "https://example.com/a"
        );
        assert_eq!(
            browser_resolve_input(0, "example.com/path").unwrap(),
            "https://example.com/path"
        );
        assert_eq!(
            browser_resolve_input(0, "localhost:8080").unwrap(),
            "https://localhost:8080"
        );
        assert_eq!(
            browser_resolve_input(0, "猫 猫").unwrap(),
            "https://www.bing.com/search?q=%E7%8C%AB%20%E7%8C%AB"
        );
        assert!(browser_resolve_input(0, "   ").is_err());
    }

    #[test]
    fn focused_rule_column_stays_visible_in_scrolling_layout() {
        let layout = rule_layout(&[380, 580, 800], 1, 1200, 700, 20);
        assert_eq!(layout.len(), 3);
        assert!(layout[0].left < layout[1].left);
        assert!(layout[2].left > layout[1].left);
        assert!(layout[1].right <= 1180);
        assert_eq!(layout[1].top, 20);
        assert_eq!(layout[1].bottom, 680);
        assert_eq!(layout[0].right - layout[0].left, 386);
        assert_eq!(layout[1].right - layout[1].left, 580);
        assert_eq!(layout[2].right - layout[2].left, 773);
    }

    #[test]
    fn rule_column_widths_snap_to_niri_default_proportions() {
        let thirds = rule_layout(&[350, 600, 900], 0, 1200, 700, 20);
        let widths: Vec<i32> = thirds.iter().map(|rect| rect.right - rect.left).collect();
        assert_eq!(widths, vec![386, 580, 773]);
    }

    #[test]
    fn monet_seed_prefers_the_dominant_opaque_color_bucket() {
        let red = 0xFFFF3030u32 as i32;
        let blue = 0xFF3040FFu32 as i32;
        let mut pixels = vec![red; 100];
        pixels.extend(vec![blue; 12]);
        assert_eq!(monet_seed_from_pixels(&pixels), red);
    }

    #[test]
    fn monet_seed_ignores_transparent_pixels() {
        let opaque = 0xFF123456u32 as i32;
        assert_eq!(
            monet_seed_from_pixels(&[0x0000FF00u32 as i32, opaque]),
            opaque
        );
    }
    #[test]
    fn launcher_snapshot_schema_is_rust_owned() {
        let state = launcher_snapshot_add("[]", " com.example.browser ", " ", 12).unwrap();
        let state = launcher_snapshot_add(&state, "com.example.notes", " Notes ", 7).unwrap();
        let state = launcher_snapshot_add(&state, "com.example.browser", "Browser", 14).unwrap();
        assert_eq!(
            launcher_snapshot_packages(&state).unwrap(),
            vec![
                "com.example.browser".to_string(),
                "com.example.notes".to_string()
            ]
        );
        assert_eq!(
            launcher_snapshot_labels(&state).unwrap(),
            vec!["Browser".to_string(), "Notes".to_string()]
        );
        assert_eq!(launcher_snapshot_modified(&state).unwrap(), vec![14, 7]);
        assert_eq!(launcher_snapshot_normalize(&state).unwrap(), state);
        assert_eq!(
            launcher_snapshot_normalize(r#"[{"packageName":"bad","label":"x"}]"#).unwrap(),
            "[]"
        );
    }

    #[test]
    fn remote_protocol_field_sanitization_is_rust_owned() {
        assert_eq!(
            remote_protocol_sanitize_field("  Pixel  Tablet\nLab  "),
            "Pixel_Tablet_Lab"
        );
        assert_eq!(remote_protocol_sanitize_field(&"x".repeat(120)).len(), 80);
    }

    #[test]
    fn remote_private_peer_policy_is_rust_owned() {
        assert!(remote_is_private_peer("127.0.0.1").unwrap());
        assert!(remote_is_private_peer("10.0.0.2").unwrap());
        assert!(remote_is_private_peer("172.31.10.5").unwrap());
        assert!(remote_is_private_peer("192.168.1.20").unwrap());
        assert!(remote_is_private_peer("169.254.12.8").unwrap());
        assert!(remote_is_private_peer("198.18.0.1").unwrap());
        assert!(remote_is_private_peer("::1").unwrap());
        assert!(remote_is_private_peer("fe80::1234%wlan0").unwrap());
        assert!(remote_is_private_peer("fec0::1").unwrap());
        assert!(remote_is_private_peer("fd12:3456::1").unwrap());
        assert!(!remote_is_private_peer("8.8.8.8").unwrap());
        assert!(!remote_is_private_peer("2001:4860:4860::8888").unwrap());
        assert!(remote_is_private_peer("not-an-ip").is_err());
    }

    #[test]
    fn launcher_icon_refresh_uses_version_and_cache_facts() {
        assert!(launcher_icon_needs_refresh(false, 0, 10, true));
        assert!(launcher_icon_needs_refresh(true, 10, 11, true));
        assert!(launcher_icon_needs_refresh(true, 10, 10, false));
        assert!(!launcher_icon_needs_refresh(true, 10, 10, true));
    }

    #[test]
    fn launcher_paging_defaults_to_thirty_five_items() {
        assert_eq!(page_count(36, 5, 7), 2);
        assert_eq!(page_range(36, 5, 7, 0), (0, 35));
        assert_eq!(page_range(36, 5, 7, 1), (35, 36));
    }

    #[test]
    fn core_planning_and_readiness_are_rust_owned() {
        assert!(!core_readiness_ready(true, true, true, true, false));
        assert!(core_readiness_ready(true, true, true, true, true));
        let report = core_readiness_report(false, false, false, false, false);
        assert!(report.contains("readyForRealEmbedding=false"));

        let bounds = WindowRect {
            left: 80,
            top: 80,
            right: 920,
            bottom: 720,
        };
        let blueprint = container_session_blueprint("com.example.app", bounds, 420);
        assert!(blueprint.contains("request.targetPackage=com.example.app"));
        assert!(blueprint.contains("request.size=840x640"));
        assert!(blueprint.contains("descriptor.sessionId=pending-com-example-app"));

        let script = container_core_launch_script("io.github.androiddesktop", "", bounds);
        assert!(script.contains("target=com.android.settings"));
        assert!(script.contains("bounds=80,80,920,720"));
        assert!(script.contains("pidof adesktop_core"));
        assert!(!script.contains("windowingMode"));
        assert!(!script.contains("enable_freeform_support"));

        let commands =
            privileged_command_plan("io.github.androiddesktop", "com.example.app", bounds, 4);
        assert!(commands.contains("displayHint=4"));
        assert!(commands.contains("Androiddesktop-trusted"));
        assert!(!commands.contains("windowingMode"));
        assert!(!commands.contains("freeform_window_management"));
    }

    #[test]
    fn adb_protocol_parsing_and_commands_are_rust_owned() {
        assert!(adb_valid_pairing_code("123456"));
        assert!(!adb_valid_pairing_code("12345x"));
        assert!(adb_valid_package("io.github.androiddesktop"));
        assert!(!adb_valid_package("androiddesktop"));
        assert!(adb_valid_token("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN"));
        assert!(!adb_valid_token("short"));
        assert!(adb_valid_component("com.example.app/.MainActivity"));
        assert_eq!(adb_parse_shell_uid("shellUid=2000"), Some(2000));
        assert_eq!(adb_parse_shell_uid("unexpected shellUid=1000"), Some(1000));
        assert_eq!(adb_shell_quote("a'b"), "'a'\\''b'");
        assert_eq!(adb_first_pid("noise\n  123 456"), Some(123));
        assert_eq!(adb_first_pid("no pid here"), None);
        assert!(adb_is_classes_dex_entry("classes.dex"));
        assert!(adb_is_classes_dex_entry("classes2.dex"));
        assert!(!adb_is_classes_dex_entry("classesx.dex"));
        assert!(!adb_is_classes_dex_entry("resources.dex"));

        assert_eq!(
            adb_parse_launcher_component("No activity\ncom.example.app/.MainActivity\n"),
            Some("com.example.app/.MainActivity".to_string())
        );
        assert_eq!(
            adb_launch_on_display_command(3, "com.example.app/.MainActivity").unwrap(),
            "am start --user current --display 3 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n 'com.example.app/.MainActivity'"
        );

        let ordered = adb_core_ordered_runtimes(
            "/system/bin/app_process32\n/system/bin/app_process64\n/system/bin/app_process",
            "arm64-v8a,armeabi-v7a",
            "zygote64_32",
        );
        let rows: Vec<_> = ordered.lines().collect();
        assert_eq!(rows[0], "/system/bin/app_process");
        assert_eq!(rows[1], "/system/bin/app_process64");
        assert_eq!(adb_core_detach_modes(true, false), "setsid\ntrap-hup");
        let grants = adb_core_grant_commands("io.github.androiddesktop").unwrap();
        assert!(grants.contains("WRITE_SECURE_SETTINGS"));
        assert!(!grants.contains("SYSTEM_ALERT_WINDOW"));
        assert!(!grants.contains("freeform"));
        assert!(!grants.contains("force_resizable"));
        assert_eq!(
            adb_core_stop_command(),
            "for pid in $(pidof adesktop_core 2>/dev/null); do kill \"$pid\" 2>/dev/null || true; done; true"
        );
        assert_eq!(
            adb_core_query_pids_command(),
            "pidof adesktop_core 2>/dev/null || true"
        );
        assert!(!adb_core_stop_command().contains("/proc/"));
        assert!(!adb_core_stop_command().contains("androiddesktop_core"));
        let start = adb_core_start_command(
            "/system/bin/app_process64",
            "/data/app/base.apk",
            "setsid",
            "/sdcard/Android/data/io.github.androiddesktop.dev/files/androiddesktop-core.token",
        )
        .unwrap();
        assert!(start.contains("--nice-name=adesktop_core"));
        assert!(start.contains("--token-file"));
        assert!(start.contains("androiddesktop-core.token"));
        assert!(start.contains("setsid"));
    }

    #[test]
    fn clone_identity_desktop_packing_keeps_each_android_user() {
        let state = r#"[
            {"id":"owner","kind":"App","title":"原应用","package":"com.example.shared","userId":0,"x":1,"y":2},
            {"id":"work","kind":"App","title":"工作分身Ω","package":"com.example.shared","userId":12,"x":3,"y":4},
            {"id":"personal","kind":"App","title":"个人分身🐱","package":"com.example.shared","userId":13,"x":5,"y":6},
            {"id":"report","kind":"File","title":"生产报告","filePath":"/storage/emulated/0/Download/报告Ω.txt","userId":0,"x":7,"y":8}
        ]"#;
        assert_eq!(
            desktop_item_data(state).unwrap(),
            [0, 1, 2, 0, 0, 3, 4, 12, 0, 5, 6, 13, 2, 7, 8, 0]
        );
        let renamed = desktop_transition(
            state,
            DESKTOP_ITEM_ACTION_RENAME,
            "work",
            "新的工作分身",
            "",
            "",
            [0; 4],
        )
        .unwrap();
        let records: serde_json::Value = serde_json::from_str(&renamed).unwrap();
        assert_eq!(records[1]["userId"], 12);
        assert_eq!(
            records[3]["filePath"],
            "/storage/emulated/0/Download/报告Ω.txt"
        );
    }

    #[test]
    fn clone_identity_workbench_selects_and_removes_only_the_requested_user() {
        let mut state = r#"{"apps":[],"selected":null}"#.to_string();
        for user in [0, 12, 13] {
            let identity = desktop_app_identity("com.example.shared", user).unwrap();
            state = workbench_transition(&state, WORKBENCH_ACTION_ADD, &identity).unwrap();
        }
        let selected =
            workbench_transition(&state, WORKBENCH_ACTION_SELECT, "com.example.shared@12").unwrap();
        let removed =
            workbench_transition(&selected, WORKBENCH_ACTION_REMOVE, "com.example.shared@13")
                .unwrap();
        let value: serde_json::Value = serde_json::from_str(&removed).unwrap();
        assert_eq!(
            value["apps"],
            serde_json::json!(["com.example.shared@0", "com.example.shared@12"])
        );
        assert_eq!(value["selected"], "com.example.shared@12");
        assert!(
            workbench_transition(&removed, WORKBENCH_ACTION_ADD, "com.example.shared").is_err()
        );
        assert!(
            workbench_transition(&removed, WORKBENCH_ACTION_ADD, "com.example.shared@-1").is_err()
        );
        assert!(
            workbench_transition(&removed, WORKBENCH_ACTION_ADD, "com.example.shared@no-user")
                .is_err()
        );
    }

    #[test]
    fn desktop_item_state_machine_is_rust_owned() {
        let state = desktop_transition(
            "[]",
            DESKTOP_ITEM_ACTION_ADD_FOLDER,
            "folder-1",
            " Work ",
            "",
            "",
            [12, 18, 0, 0],
        )
        .unwrap();
        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-1",
            "Browser",
            "com.example.browser",
            "",
            [40, 50, 0, 0],
        )
        .unwrap();
        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_MOVE_TO_FOLDER,
            "app-1",
            "",
            "",
            "folder-1",
            [0, 0, 0, 0],
        )
        .unwrap();
        let items = desktop_items_decode(&state).unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].title, "Work");
        assert_eq!(items[1].parent_folder_id.as_deref(), Some("folder-1"));

        assert!(desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-2",
            "Browser duplicate",
            "com.example.browser",
            "folder-1",
            [0, 0, 0, 0],
        )
        .is_err());

        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_DELETE_FOLDER,
            "folder-1",
            "",
            "",
            "",
            [0, 0, 0, 0],
        )
        .unwrap();
        let items = desktop_items_decode(&state).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].parent_folder_id, None);

        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ARRANGE_ROOT,
            "",
            "",
            "",
            "",
            [3, 100, 80, 10],
        )
        .unwrap();
        let items = desktop_items_decode(&state).unwrap();
        assert_eq!((items[0].x, items[0].y), (10, 10));
    }

    #[test]
    fn desktop_apps_merge_into_one_root_folder_atomically() {
        let state = desktop_transition(
            "[]",
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-a",
            "Alpha",
            "com.example.alpha",
            "",
            [20, 30, 0, 0],
        )
        .unwrap();
        let state = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_ADD_APP,
            "app-b",
            "Beta",
            "com.example.beta",
            "",
            [140, 30, 0, 0],
        )
        .unwrap();
        let merged = desktop_transition(
            &state,
            DESKTOP_ITEM_ACTION_MERGE_ITEMS,
            "app-a",
            "Utilities",
            "folder-new",
            "app-b",
            [0, 0, 0, 0],
        )
        .unwrap();
        let items = desktop_items_decode(&merged).unwrap();
        let folder = items.iter().find(|item| item.id == "folder-new").unwrap();
        assert_eq!(folder.kind, DesktopItemKindCore::Folder);
        assert_eq!(folder.title, "Utilities");
        assert_eq!((folder.x, folder.y), (140, 30));
        assert_eq!(
            items
                .iter()
                .filter(|item| item.parent_folder_id.is_none())
                .count(),
            1
        );
        assert_eq!(
            items
                .iter()
                .filter(|item| item.parent_folder_id.as_deref() == Some("folder-new"))
                .count(),
            2,
        );
        assert!(desktop_transition(
            &merged,
            DESKTOP_ITEM_ACTION_MERGE_ITEMS,
            "app-a",
            "Again",
            "folder-again",
            "app-b",
            [0, 0, 0, 0],
        )
        .is_err());
    }
    #[test]
    fn window_route_policy_is_rust_owned() {
        for legacy in [
            "Auto",
            "ShellTaskFreeform",
            "AdbNativeFreeform",
            "NativeFreeformAdb",
            "AndroidTilingWmAdb",
            "ActivityOptionsCompatibility",
            "ActivityOptions",
            "SystemServiceWindowControl",
            "ShizukuSystemFreeform",
            "DroidOsShizuku",
            "BinderFreeformControl",
            "HybridPrivilegedFreeform",
            "FreeformShellHybrid",
            "VirtualDisplayWorkspace",
            "VirtualDisplayEmbedded",
            "TrustedShizuku",
            "TrustedWirelessAdb",
            "DextopVirtualDisplay",
        ] {
            assert_eq!(
                window_route_storage_v1_to_current_id(legacy).unwrap(),
                0,
                "persisted route {legacy} must migrate onto the single current route"
            );
        }
        assert!(window_route_storage_v1_to_current_id("UnknownRoute").is_err());

        assert_eq!(
            privilege_channel_plan(0).unwrap(),
            vec![
                PRIVILEGE_BACKEND_ROOT,
                PRIVILEGE_BACKEND_SHIZUKU_SUI,
                PRIVILEGE_BACKEND_WIRELESS_ADB,
                PRIVILEGE_BACKEND_STELLAR
            ]
        );
        assert_eq!(
            privilege_channel_plan(1).unwrap(),
            vec![PRIVILEGE_BACKEND_SHIZUKU_SUI]
        );
        assert_eq!(
            privilege_channel_plan(2).unwrap(),
            vec![PRIVILEGE_BACKEND_WIRELESS_ADB]
        );
        assert_eq!(
            privilege_channel_plan(3).unwrap(),
            vec![PRIVILEGE_BACKEND_STELLAR]
        );
        assert_eq!(
            window_route_label(0).unwrap(),
            "应用内 VirtualDisplay Workspace"
        );
        assert!(window_route_label(1).is_err());
        assert!(window_route_label(4).is_err());
        assert!(window_route_summary(0)
            .unwrap()
            .contains("trusted VirtualDisplay"));
        assert!(window_route_summary(2).is_err());
        assert_eq!(privilege_channel_label(2).unwrap(), "无线调试 ADB");
        assert!(privilege_channel_plan(99).is_err());
    }
    #[test]
    fn root_authorization_is_a_distinct_persistent_privilege_channel() {
        assert_eq!(privilege_channel_plan(4).unwrap(), vec![3]);
        assert!(privilege_channel_plan(0).unwrap().contains(&3));
        assert_eq!(privilege_channel_label(4).unwrap(), "Root");
        assert!(privilege_channel_summary(4).unwrap().contains("授权"));
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_PRIVILEGE_CHANNEL, "Root").unwrap(),
            4
        );
    }

    #[test]
    fn customization_int_constraints_are_rust_owned() {
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_COLUMNS, 99).unwrap(),
            12
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_OPACITY_PERCENT, 3).unwrap(),
            12
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_WALLPAPER_REFRESH_MINUTES, 0).unwrap(),
            1
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_FINDER_CORNER_RADIUS_DP, 99).unwrap(),
            32
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_WINDOW_WIDTH_DP, 200).unwrap(),
            420
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_WINDOW_HEIGHT_DP, 9000).unwrap(),
            1200
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_WALLPAPER_DAY_START_HOUR, -4).unwrap(),
            0
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_WALLPAPER_NIGHT_START_HOUR, 28).unwrap(),
            23
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_SPACING_DP, 99).unwrap(),
            48
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_EDGE_MARGIN_DP, -8).unwrap(),
            0
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_SIZE_DP, 4).unwrap(),
            24
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_SCALED_SIZE_DP, 900).unwrap(),
            180
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_ICON_GLOW_PERCENT, 260).unwrap(),
            100
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_REFLECTION_PERCENT, 130).unwrap(),
            90
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_REFLECTION_GAP_DP, 40).unwrap(),
            12
        );
        assert_eq!(
            normalize_customization_int(
                CUSTOMIZATION_DOCK_ICON_BACKGROUND_GLOW_COLOR_RGB,
                0x1FF0000
            )
            .unwrap(),
            0xFFFFFF
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_IDLE_DELAY_MS, 90000).unwrap(),
            8000
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_WIDTH_DP, 10).unwrap(),
            96
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_HEIGHT_DP, 1000).unwrap(),
            240
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_RADIUS_DP, 99).unwrap(),
            28
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_PREVIEW_ANIMATION_MS, 900).unwrap(),
            480
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_MINIMIZE_ANIMATION_SPEED_PERCENT, 5)
                .unwrap(),
            25
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_MINIMIZE_FRAME_WAIT, 20).unwrap(),
            6
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DOCK_MINIMIZE_ICON_OFFSET_DP, 9000).unwrap(),
            320
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_COLUMNS, 6).unwrap(),
            6
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_ROWS, 6).unwrap(),
            6
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_COLUMNS, 99).unwrap(),
            24
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_DESKTOP_ROWS, 1).unwrap(),
            3
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_ICON_SIZE_DP, 999).unwrap(),
            124
        );
        assert_eq!(
            normalize_customization_int(CUSTOMIZATION_LAUNCHER_ICON_SIZE_DP, 20).unwrap(),
            40
        );
        assert!(normalize_customization_int(999, 10).is_err());
    }

    #[test]
    fn adaptive_desktop_metrics_are_rust_owned() {
        assert_eq!(
            adaptive_desktop_metrics(1080, 500),
            [1, 6, 3, 16, 56, 54, 44, 22, 7, 420, 12, 92, 68, 30, 360, 150]
        );
        assert_eq!(
            adaptive_desktop_metrics(320, 240),
            [1, 6, 3, 16, 56, 54, 44, 22, 7, 340, 12, 92, 68, 30, 304, 144]
        );
        assert_eq!(
            adaptive_desktop_metrics(900, 600),
            [0, 12, 6, 20, 68, 62, 48, 24, 8, 470, 18, 104, 88, 38, 430, 190]
        );
    }

    #[test]
    fn wallpaper_uri_list_schema_is_rust_owned() {
        let uris = vec![
            "content://wallpapers/one".to_string(),
            "file:///sdcard/Pictures/two.png".to_string(),
        ];
        let encoded = wallpaper_uris_encode(&uris).unwrap();
        assert_eq!(wallpaper_uris_decode(&encoded).unwrap(), uris);
        assert_eq!(wallpaper_uris_decode("[]").unwrap(), Vec::<String>::new());
        assert!(wallpaper_uris_decode("{}").is_err());
        assert!(wallpaper_uris_decode("[1]").is_err());
    }

    #[test]
    fn wallpaper_rotation_is_deterministic_and_core_owned() {
        assert_eq!(wallpaper_rotation_index(3, 15, 0).unwrap(), 0);
        assert_eq!(wallpaper_rotation_index(3, 15, 14).unwrap(), 0);
        assert_eq!(wallpaper_rotation_index(3, 15, 15).unwrap(), 1);
        assert_eq!(wallpaper_rotation_index(3, 15, 45).unwrap(), 0);
        assert_eq!(wallpaper_rotation_index(3, 15, -1).unwrap(), 2);
        assert!(wallpaper_rotation_index(0, 15, 0).is_err());
        assert!(wallpaper_rotation_index(3, 0, 0).is_err());
    }

    #[test]
    fn wallpaper_day_night_period_is_core_owned() {
        assert_eq!(wallpaper_day_period_id(7, 19, 7).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(7, 19, 18).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(7, 19, 19).unwrap(), 1);
        assert_eq!(wallpaper_day_period_id(20, 6, 23).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(20, 6, 3).unwrap(), 0);
        assert_eq!(wallpaper_day_period_id(20, 6, 12).unwrap(), 1);
        assert_eq!(wallpaper_day_period_id(8, 8, 3).unwrap(), 0);
        assert!(wallpaper_day_period_id(-1, 19, 12).is_err());
    }

    #[test]
    fn customization_enum_schema_is_rust_owned() {
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_WINDOW_MODE, "Rules").unwrap(),
            0
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_WINDOW_MODE, "Freeform").unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_THEME_MODE, "Dark").unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_COLOR_SOURCE, "unknown").unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_BAR_DIRECTION, "Right").unwrap(),
            3
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_HOVER_STYLE, "Disabled").unwrap(),
            4
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_START_MENU_STYLE, "unknown").unwrap(),
            0
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_CHROME_LAUNCH_STYLE, "SeamlessScale")
                .unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DESKTOP_DISPLAY_MODE, "Desktop")
                .unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_ANDROID_LAUNCH_STYLE, "PseudoDirect")
                .unwrap(),
            1
        );
        assert!(customization_enum_current_id(999, "anything").is_err());
    }

    #[test]
    fn window_transition_styles_keep_kotlin_ordinal_roundtrip() {
        let styles = ["OvershootScale", "CenterReveal", "VerticalReveal", "Niri"];
        for (ordinal, name) in styles.iter().enumerate() {
            let actual =
                customization_enum_current_id(CUSTOMIZATION_ENUM_WINDOW_TRANSITION_STYLE, name)
                    .unwrap();
            assert_eq!(actual, ordinal as i32);
            assert_eq!(styles[actual as usize], *name);
        }
    }
    #[test]
    fn desktop_app_launch_policy_is_rust_owned() {
        assert_eq!(
            desktop_app_launch_strategy(0, 0, false).unwrap(),
            DESKTOP_APP_LAUNCH_ANDROID_DIRECT
        );
        assert_eq!(
            desktop_app_launch_strategy(0, 1, false).unwrap(),
            DESKTOP_APP_LAUNCH_ANDROID_PSEUDO_DIRECT
        );
        assert_eq!(
            desktop_app_launch_strategy(1, 0, false).unwrap(),
            DESKTOP_APP_LAUNCH_WINDOW
        );
        assert_eq!(
            desktop_app_launch_strategy(0, 1, true).unwrap(),
            DESKTOP_APP_LAUNCH_WINDOW
        );
        assert!(desktop_app_launch_strategy(0, 9, false).is_err());
        assert!(desktop_app_launch_strategy(9, 0, false).is_err());
    }

    #[test]
    fn surface_style_enum_policy_is_rust_owned() {
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Gaussian").unwrap(),
            0
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Acrylic").unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Transparent").unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "Solid").unwrap(),
            3
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_SURFACE_STYLE, "unknown").unwrap(),
            0
        );
    }

    #[test]
    fn window_geometry_and_snap_policy_are_rust_owned() {
        let landscape = default_landscape_window_bounds(1200, 800, 8, 360, 2, 14);
        assert_eq!(landscape.right - landscape.left, 576);
        assert_eq!(landscape.bottom - landscape.top, 360);
        assert!(landscape.left > (1200 - 576) / 2);

        let centered = default_centered_window_bounds(1000, 700, 8, 780, 470, 1, 12);
        assert_eq!(centered.right - centered.left, 780);
        assert_eq!(centered.bottom - centered.top, 470);

        let (full_kind, full) = snap_window_target(
            WindowRect {
                left: 300,
                top: 10,
                right: 700,
                bottom: 400,
            },
            1000,
            700,
            28,
        );
        assert_eq!(full_kind, SNAP_FULLSCREEN);
        assert_eq!(
            full.unwrap(),
            WindowRect {
                left: 0,
                top: 0,
                right: 1000,
                bottom: 700
            }
        );

        let (left_kind, left) = snap_window_target(
            WindowRect {
                left: 5,
                top: 80,
                right: 405,
                bottom: 480,
            },
            1000,
            700,
            28,
        );
        assert_eq!(left_kind, SNAP_LEFT);
        assert_eq!(left.unwrap().right, 500);
    }

    #[test]
    fn desktop_single_instance_reuses_latest_matching_window() {
        let open = "11\tio.github.androiddesktop.internal.settings\n12\tcom.example.app\n13\tcom.example.app\n";
        assert_eq!(
            desktop_single_instance_window_id("com.example.app", open).unwrap(),
            13
        );
        assert_eq!(
            desktop_single_instance_window_id("io.github.androiddesktop.internal.files", open)
                .unwrap(),
            -1
        );
        assert!(desktop_single_instance_window_id("", open).is_err());
        assert!(desktop_single_instance_window_id("com.example.app", "bad-row").is_err());
    }

    #[test]
    fn shortcut_defaults_and_conflicts_are_rust_owned() {
        let search = shortcut_default(0).unwrap();
        let launcher = shortcut_default(1).unwrap();
        assert_eq!(search, shortcut_pack(32, false, false, false, true));
        assert_eq!(launcher, shortcut_pack(43, false, false, false, true));
        assert_eq!(
            shortcut_default(8).unwrap(),
            shortcut_pack(45, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(9).unwrap(),
            shortcut_pack(50, false, false, false, true)
        );
        assert_eq!(
            shortcut_default(10).unwrap(),
            shortcut_pack(50, false, false, true, true)
        );
        assert!(shortcut_is_modifier_only(113));
        assert!(!shortcut_is_modifier_only(34));
        assert_eq!(shortcut_conflict_index(&[search, launcher], search, 1), 0);
        assert_eq!(shortcut_conflict_index(&[search, launcher], search, 0), -1);
        let record = shortcut_encode_record(shortcut_pack(34, true, false, true, true));
        assert_eq!(record, "34,1,0,1,1");
        assert_eq!(
            shortcut_decode_record(&record).unwrap(),
            shortcut_pack(34, true, false, true, true),
        );
        assert!(shortcut_decode_record("34,1,0,maybe,1").is_err());
        assert!(shortcut_decode_record("34,1,0,1").is_err());
    }

    fn mesh_vertex(mesh: &[f32], columns: usize, row: usize, column: usize) -> (f32, f32) {
        let index = (row * (columns + 1) + column) * 2;
        (mesh[index], mesh[index + 1])
    }

    #[test]
    fn dock_genie_has_exact_window_and_anchor_endpoints() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 600.0,
            right: 880.0,
            bottom: 660.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        assert_eq!(
            (columns, rows),
            (DOCK_GENIE_GRID_CROSS, DOCK_GENIE_GRID_MAIN)
        );

        let full = dock_genie_mesh(source, target, 0.0);
        let collapsed = dock_genie_mesh(source, target, 1.0);
        assert_eq!(mesh_vertex(&full, columns, 0, 0), (source.left, source.top));
        assert_eq!(
            mesh_vertex(&full, columns, rows, columns),
            (source.right, source.bottom)
        );
        assert_eq!(
            mesh_vertex(&collapsed, columns, 0, 0),
            (target.left, target.top)
        );
        assert_eq!(
            mesh_vertex(&collapsed, columns, rows, columns),
            (target.right, target.bottom)
        );
    }

    #[test]
    fn bottom_genie_forms_a_curved_neck_before_the_trailing_edge_catches_up() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 700.0,
            right: 880.0,
            bottom: 760.0,
        };
        assert_eq!(
            dock_genie_direction(source, target),
            DockGenieDirection::Bottom
        );
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let mesh = dock_genie_mesh(source, target, 0.5);

        let top_left = mesh_vertex(&mesh, columns, 0, 0);
        let top_right = mesh_vertex(&mesh, columns, 0, columns);
        let middle_left = mesh_vertex(&mesh, columns, rows / 2, 0);
        let middle_right = mesh_vertex(&mesh, columns, rows / 2, columns);
        let bottom_left = mesh_vertex(&mesh, columns, rows, 0);
        let bottom_right = mesh_vertex(&mesh, columns, rows, columns);

        let top_width = top_right.0 - top_left.0;
        let middle_width = middle_right.0 - middle_left.0;
        let bottom_width = bottom_right.0 - bottom_left.0;
        assert!(top_width > middle_width);
        assert!(middle_width > bottom_width);
        assert!(top_width > source.width() * 0.70);
        assert!(bottom_width < source.width() * 0.35);

        assert!(top_left.1 > source.top);
        assert!(middle_left.1 > (source.top + source.bottom) * 0.5);
        assert!(bottom_left.1 > source.bottom);
    }

    #[test]
    fn bottom_genie_starts_at_the_dock_edge_without_global_startup_stall() {
        let source = FloatRect {
            left: 100.0,
            top: 80.0,
            right: 900.0,
            bottom: 620.0,
        };
        let target = FloatRect {
            left: 820.0,
            top: 700.0,
            right: 880.0,
            bottom: 760.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        let mesh = dock_genie_mesh(source, target, 0.10);
        let far_left = mesh_vertex(&mesh, columns, 0, 0);
        let near_left = mesh_vertex(&mesh, columns, rows, 0);

        assert!((far_left.0 - source.left).abs() < 0.01);
        assert!((far_left.1 - source.top).abs() < 0.01);
        assert!(near_left.0 > source.left + 20.0);
        assert!(near_left.1 > source.bottom + 4.0);
    }

    #[test]
    fn dock_interaction_is_symmetric_and_reflows_neighbors_away_from_hover() {
        let layout = dock_interaction_layout(
            5,
            5,
            0.0,
            2.5,
            48.0,
            DockInteractionSpec {
                style: 0,
                max_scale_percent: 200,
                radius_percent: 250,
                lift_percent: 28,
                glow_percent: 60,
            },
        )
        .unwrap();
        let scale = |index: usize| layout[index * 4];
        let offset = |index: usize| layout[index * 4 + 1];
        let lift = |index: usize| layout[index * 4 + 2];
        let glow = |index: usize| layout[index * 4 + 3];

        assert!((scale(2) - 2.0).abs() < 0.001);
        assert!(scale(2) > scale(1));
        assert!(scale(1) > scale(0));
        assert!((scale(0) - scale(4)).abs() < 0.001);
        assert!((scale(1) - scale(3)).abs() < 0.001);
        assert!(offset(0) < 0.0);
        assert!(offset(4) > 0.0);
        assert!(offset(2).abs() < 0.001);
        assert!(lift(2) > lift(1));
        assert!(glow(2) > glow(1));
    }

    #[test]
    fn dock_hover_keeps_spacing_across_the_running_separator() {
        let spec = DockInteractionSpec {
            style: 0,
            max_scale_percent: 150,
            radius_percent: 280,
            lift_percent: 0,
            glow_percent: 0,
        };
        let divider = 11.0 / 68.0;
        let expected = 1.0 + 0.5 * (1.0 - (79.0_f32 / 190.4).powi(2)).powi(2);
        for (pointer, peak, neighbor) in [(0.5, 0, 4), (1.5 + divider, 4, 0)] {
            let layout = dock_interaction_layout(2, 1, divider, pointer, 58.0, spec).unwrap();
            assert_eq!(layout[peak], 1.5);
            assert!((layout[neighbor] - expected).abs() < 1e-6);
        }
    }

    #[test]
    fn dock_interaction_presets_disable_optional_effects_without_disabling_reflow() {
        let scale_only = dock_interaction_layout(
            3,
            3,
            0.0,
            1.5,
            48.0,
            DockInteractionSpec {
                style: 2,
                max_scale_percent: 180,
                radius_percent: 240,
                lift_percent: 50,
                glow_percent: 100,
            },
        )
        .unwrap();
        assert!(scale_only[4] > 1.0);
        assert_eq!(scale_only[6], 0.0);
        assert_eq!(scale_only[7], 0.0);

        let disabled = dock_interaction_layout(
            3,
            3,
            0.0,
            1.5,
            48.0,
            DockInteractionSpec {
                style: 4,
                max_scale_percent: 240,
                radius_percent: 500,
                lift_percent: 60,
                glow_percent: 100,
            },
        )
        .unwrap();
        assert!(disabled
            .chunks_exact(4)
            .all(|chunk| chunk == [1.0, 0.0, 0.0, 0.0]));
    }

    #[test]
    fn dock_genie_direction_uses_the_closest_window_edge() {
        let source = FloatRect {
            left: 200.0,
            top: 100.0,
            right: 900.0,
            bottom: 600.0,
        };
        let bottom_target = FloatRect {
            left: 780.0,
            top: 640.0,
            right: 840.0,
            bottom: 700.0,
        };
        let right_target = FloatRect {
            left: 940.0,
            top: 300.0,
            right: 1000.0,
            bottom: 360.0,
        };
        let left_target = FloatRect {
            left: 100.0,
            top: 300.0,
            right: 160.0,
            bottom: 360.0,
        };
        assert_eq!(
            dock_genie_direction(source, bottom_target),
            DockGenieDirection::Bottom
        );
        assert_eq!(
            dock_genie_direction(source, right_target),
            DockGenieDirection::Right
        );
        assert_eq!(
            dock_genie_direction(source, left_target),
            DockGenieDirection::Left
        );
        assert_eq!(
            dock_genie_mesh_dimensions(source, right_target),
            (DOCK_GENIE_GRID_MAIN, DOCK_GENIE_GRID_CROSS)
        );
    }

    #[test]
    fn side_genie_uses_a_two_dimensional_mesh_and_tapers_toward_the_icon() {
        let source = FloatRect {
            left: 200.0,
            top: 100.0,
            right: 900.0,
            bottom: 600.0,
        };
        let target = FloatRect {
            left: 940.0,
            top: 300.0,
            right: 1000.0,
            bottom: 360.0,
        };
        let (columns, rows) = dock_genie_mesh_dimensions(source, target);
        assert_eq!(
            (columns, rows),
            (DOCK_GENIE_GRID_MAIN, DOCK_GENIE_GRID_CROSS)
        );
        let mesh = dock_genie_mesh(source, target, 0.5);
        let left_top = mesh_vertex(&mesh, columns, 0, 0);
        let left_bottom = mesh_vertex(&mesh, columns, rows, 0);
        let right_top = mesh_vertex(&mesh, columns, 0, columns);
        let right_bottom = mesh_vertex(&mesh, columns, rows, columns);
        assert!(left_bottom.1 - left_top.1 > right_bottom.1 - right_top.1);
    }
    #[test]
    fn dock_metric_layout_keeps_the_icon_inside_the_adaptive_dock_height() {
        let defaults = dock_metric_layout(68, 53, 100, 6, 3.0).unwrap();
        assert_eq!(defaults[0], 222.0);
        assert_eq!(defaults[1], 159.0);
        assert_eq!(defaults[2], 300.0);
        assert_eq!(defaults[3], 18.0);
        let clamped = dock_metric_layout(68, 96, 40, 99, 2.0).unwrap();
        assert_eq!(clamped[1], 128.0);
        assert_eq!(clamped[2], 128.0);
        assert_eq!(clamped[3], 96.0);
        assert!(dock_metric_layout(68, 53, 100, 6, 0.0).is_err());
    }

    #[test]
    fn dock_reflection_scales_with_strength_and_disables_at_zero() {
        assert_eq!(dock_reflection_layout(159.0, 0, 4.0), [0.0, 0.0]);
        let soft = dock_reflection_layout(159.0, 40, 4.0);
        let strong = dock_reflection_layout(159.0, 80, 4.0);
        assert!(strong[0] > soft[0]);
        assert!((soft[0] - 67.6).abs() < 0.01);
        assert!((strong[0] - 131.2).abs() < 0.01);
        assert!(strong[1] > soft[1] && strong[1] <= 1.0);
    }

    #[test]
    fn dock_preview_size_keeps_the_radius_within_half_the_height() {
        let standard = dock_preview_size(184, 116, 14, 3.0).unwrap();
        assert_eq!(standard, [552.0, 348.0, 42.0]);
        assert_eq!(dock_preview_size(184, 116, 28, 2.0).unwrap()[2], 56.0);
        assert!(dock_preview_size(184, 116, 14, -1.0).is_err());
    }

    #[test]
    fn dock_minimize_profile_packs_speed_and_frame_wait() {
        assert_eq!(dock_minimize_profile(100, 2, false), (2i64 << 32) | 100);
        assert_eq!(dock_minimize_profile(300, 9, false), (6i64 << 32) | 300);
        assert_eq!(dock_minimize_profile(100, 0, true), 33);
        assert_eq!(dock_minimize_profile(25, 0, true), 10);
    }

    #[test]
    fn dock_minimize_effect_ids_round_trip_through_the_enum_table() {
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Genie")
                .unwrap(),
            1
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Scale")
                .unwrap(),
            2
        );
        assert_eq!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Suck").unwrap(),
            0
        );
        assert!(
            customization_enum_current_id(CUSTOMIZATION_ENUM_DOCK_MINIMIZE_EFFECT, "Nope").is_ok()
        );
    }

    #[test]
    fn workbench_state_preserves_order_and_selection() {
        let empty = r#"{"apps":[],"selected":null}"#;
        let one = workbench_transition(empty, WORKBENCH_ACTION_ADD, "com.example.one@0").unwrap();
        let two = workbench_transition(&one, WORKBENCH_ACTION_ADD, "com.example.two@0").unwrap();
        assert_eq!(
            workbench_identities(&two).unwrap(),
            "com.example.one@0\ncom.example.two@0"
        );
        let selected =
            workbench_transition(&two, WORKBENCH_ACTION_SELECT, "com.example.two@0").unwrap();
        assert_eq!(
            workbench_selected_identity(&selected).unwrap(),
            "com.example.two@0"
        );
        let removed =
            workbench_transition(&selected, WORKBENCH_ACTION_REMOVE, "com.example.two@0").unwrap();
        assert_eq!(workbench_identities(&removed).unwrap(), "com.example.one@0");
        assert_eq!(workbench_selected_identity(&removed).unwrap(), "");
    }

    #[test]
    fn workbench_requires_added_apps_before_selection() {
        let empty = r#"{"apps":[],"selected":null}"#;
        let error = workbench_transition(empty, WORKBENCH_ACTION_SELECT, "com.example.missing@0")
            .unwrap_err();
        assert!(error.contains("must be added"));
    }

    #[test]
    fn workbench_rejects_identities_without_a_valid_user() {
        let empty = r#"{"apps":[],"selected":null}"#;
        for invalid in [
            "com.example.one",
            "com.example.one@",
            "com.example.one@-1",
            "com.example.one@no-user",
            "@0",
            "com.example.one@0@1",
        ] {
            assert!(
                workbench_transition(empty, WORKBENCH_ACTION_ADD, invalid).is_err(),
                "identity should be rejected: {invalid}"
            );
        }
    }

    #[test]
    fn workbench_keeps_same_package_across_users_separate() {
        let empty = r#"{"apps":[],"selected":null}"#;
        let state =
            workbench_transition(empty, WORKBENCH_ACTION_ADD, "com.example.shared@0").unwrap();
        let state =
            workbench_transition(&state, WORKBENCH_ACTION_ADD, "com.example.shared@12").unwrap();
        assert_eq!(
            workbench_identities(&state).unwrap(),
            "com.example.shared@0\ncom.example.shared@12"
        );
        let removed =
            workbench_transition(&state, WORKBENCH_ACTION_REMOVE, "com.example.shared@0").unwrap();
        assert_eq!(
            workbench_identities(&removed).unwrap(),
            "com.example.shared@12"
        );
    }
