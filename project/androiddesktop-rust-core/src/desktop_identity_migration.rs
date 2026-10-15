//! One-time migration from the pre-user desktop and workbench documents.
//!
//! Migration only runs at the old preference boundary. Desktop records keep every existing field and
//! gain a `userId`: apps belong to the current Android user, files and folders stay at user 0 because
//! they live in shared storage. Workbench entries already address an installed package, so the
//! current user is appended as the `package@user` identity. Nothing is guessed, and two users of the
//! same package never collapse into one entry.

/// Rewrites an old desktop record array into the current format.
pub fn desktop_items_migrate_v1(old_json: &str, current_user_id: i32) -> Result<String, String> {
    if current_user_id < 0 {
        return Err(format!(
            "desktop migration requires a non-negative Android user: {current_user_id}"
        ));
    }
    let records: Vec<serde_json::Value> = serde_json::from_str(old_json)
        .map_err(|error| format!("desktop items migration JSON invalid: {error}"))?;
    let mut migrated = Vec::with_capacity(records.len());
    for record in records {
        let mut fields = match record {
            serde_json::Value::Object(fields) => fields,
            _ => return Err("desktop item record must be an object".to_string()),
        };
        // Files and folders live in shared storage, so only installed apps follow the current user.
        let user_id = match fields.get("kind").and_then(serde_json::Value::as_str) {
            Some("App") => current_user_id,
            Some("Folder") | Some("File") => 0,
            _ => return Err("desktop item record has no known kind".to_string()),
        };
        fields.insert("userId".to_string(), serde_json::Value::from(user_id));
        migrated.push(serde_json::Value::Object(fields));
    }
    let migrated_json = serde_json::to_string(&migrated)
        .map_err(|error| format!("desktop items migration encode failed: {error}"))?;
    // The old boundary is the only place the pre-user shape exists, so fail here when a record the
    // legacy writer emitted cannot be read back by the current schema instead of storing it.
    crate::desktop_items_decode(&migrated_json)?;
    Ok(migrated_json)
}

/// Rewrites the old workbench document into `package@user` identities.
pub fn workbench_migrate_v1(old_json: &str, current_user_id: i32) -> Result<String, String> {
    if current_user_id < 0 {
        return Err(format!(
            "workbench migration requires a non-negative Android user: {current_user_id}"
        ));
    }
    let document: serde_json::Value = serde_json::from_str(old_json)
        .map_err(|error| format!("workbench migration JSON invalid: {error}"))?;
    let mut fields = match document {
        serde_json::Value::Object(fields) => fields,
        _ => return Err("workbench document must be an object".to_string()),
    };
    let apps = match fields.remove("apps") {
        Some(serde_json::Value::Array(apps)) => apps,
        _ => return Err("workbench document requires an apps array".to_string()),
    };
    let mut identities = Vec::with_capacity(apps.len());
    for app in apps {
        let package_name = match app {
            serde_json::Value::String(package_name) => package_name,
            _ => return Err("workbench app entry must be a package name".to_string()),
        };
        identities.push(serde_json::Value::from(crate::desktop_app_identity(
            &package_name,
            current_user_id,
        )?));
    }
    fields.insert("apps".to_string(), serde_json::Value::Array(identities));
    match fields.remove("selected") {
        None | Some(serde_json::Value::Null) => {
            fields.insert("selected".to_string(), serde_json::Value::Null);
        }
        Some(serde_json::Value::String(package_name)) => {
            let selected = crate::desktop_app_identity(&package_name, current_user_id)?;
            fields.insert("selected".to_string(), serde_json::Value::from(selected));
        }
        Some(_) => return Err("workbench selected must be a package name or null".to_string()),
    }
    serde_json::to_string(&serde_json::Value::Object(fields))
        .map_err(|error| format!("workbench migration encode failed: {error}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn migrated_items(old_json: &str, user_id: i32) -> Vec<Value> {
        serde_json::from_str(&desktop_items_migrate_v1(old_json, user_id).unwrap()).unwrap()
    }

    #[test]
    fn desktop_owner_records_keep_every_kind_at_user_zero() {
        let old = r#"[
            {"id":"app-1","kind":"App","title":"Settings","package":"com.android.settings","x":1,"y":2},
            {"id":"folder-1","kind":"Folder","title":"Tools","package":"","x":3,"y":4},
            {"id":"file-1","kind":"File","title":"notes.txt","filePath":"/storage/emulated/0/notes.txt","parent":"folder-1","x":5,"y":6}
        ]"#;
        let records = migrated_items(old, 0);
        let kinds: Vec<&str> = records
            .iter()
            .map(|record| record["kind"].as_str().unwrap())
            .collect();
        assert_eq!(kinds, ["App", "Folder", "File"]);
        assert_eq!(records[0]["userId"], 0);
        assert_eq!(records[1]["userId"], 0);
        assert_eq!(records[2]["userId"], 0);
    }

    #[test]
    fn desktop_user_ten_apps_move_but_shared_files_and_folders_stay_at_zero() {
        let old = r#"[
            {"id":"work","kind":"App","title":"工作分身Ω","package":"com.example.shared","x":12,"y":24,"badge":"pinned"},
            {"id":"report","kind":"File","title":"生产报告🐱","filePath":"/storage/emulated/0/Download/报告Ω.txt","parent":"folder-9","x":7,"y":8,"badge":"new"}
        ]"#;
        let records = migrated_items(old, 10);
        assert_eq!(records[0]["userId"], 10);
        assert_eq!(records[0]["title"], "工作分身Ω");
        assert_eq!(records[0]["x"], 12);
        assert_eq!(records[0]["y"], 24);
        assert_eq!(records[0]["badge"], "pinned");
        assert_eq!(records[1]["userId"], 0);
        assert_eq!(
            records[1]["filePath"],
            "/storage/emulated/0/Download/报告Ω.txt"
        );
        assert_eq!(records[1]["parent"], "folder-9");
        assert_eq!(records[1]["badge"], "new");
    }

    #[test]
    fn desktop_empty_array_migrates_to_an_empty_array() {
        assert_eq!(desktop_items_migrate_v1("[]", 12).unwrap(), "[]");
    }

    #[test]
    fn desktop_migration_rejects_damaged_json_and_negative_users() {
        assert!(desktop_items_migrate_v1("not json", 0).is_err());
        assert!(desktop_items_migrate_v1("{\"items\":[]}", 0).is_err());
        assert!(desktop_items_migrate_v1("[]", -1).is_err());
        assert!(desktop_items_migrate_v1(
            r#"[{"id":"a","kind":"App","package":"com.example.one","x":0,"y":0}]"#,
            -3
        )
        .is_err());
    }

    #[test]
    fn desktop_migration_rejects_records_missing_current_required_fields() {
        // Unknown fields survive a real record; the migrated document must still decode under the
        // current desktop schema, otherwise Kotlin would fail when it reads the new preference back.
        let kept: Value = serde_json::from_str(
            &desktop_items_migrate_v1(
                r#"[{"id":"app-1","kind":"App","title":"Settings","package":"com.example.one","zenith":"kept","x":4,"y":9}]"#,
                10,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(kept[0]["zenith"], json!("kept"));
        assert_eq!(kept[0]["userId"], 10);

        // Valid JSON that the current desktop schema cannot decode must fail here instead of being
        // written to the new preference and only exploding later.
        assert!(
            desktop_items_migrate_v1(r#"[{"kind":"App","package":"com.example.one"}]"#, 0).is_err()
        );
        assert!(desktop_items_migrate_v1(r#"[{"id":"app-1","kind":"App"}]"#, 10).is_err());
        assert!(desktop_items_migrate_v1(
            r#"[{"id":"app-1","title":"Settings","package":"com.example.one"}]"#,
            10
        )
        .is_err());
        assert!(
            desktop_items_migrate_v1(r#"[{"id":"f-1","kind":"Folder","x":0,"y":0}]"#, 0).is_err()
        );
    }

    #[test]
    fn workbench_migration_appends_the_current_user_in_order() {
        let old = r#"{"apps":["com.example.one","com.example.two"],"selected":null}"#;
        let value: Value = serde_json::from_str(&workbench_migrate_v1(old, 10).unwrap()).unwrap();
        assert_eq!(
            value["apps"],
            json!(["com.example.one@10", "com.example.two@10"])
        );
        assert_eq!(value["selected"], Value::Null);
    }

    #[test]
    fn workbench_selected_entry_migrates_with_the_same_user() {
        let old = r#"{"apps":["com.example.one","com.example.two"],"selected":"com.example.two"}"#;
        let value: Value = serde_json::from_str(&workbench_migrate_v1(old, 12).unwrap()).unwrap();
        assert_eq!(value["selected"], "com.example.two@12");
    }

    #[test]
    fn workbench_owner_migration_uses_user_zero_and_rejects_damaged_input() {
        let old = r#"{"apps":["com.example.one"],"selected":"com.example.one"}"#;
        let value: Value = serde_json::from_str(&workbench_migrate_v1(old, 0).unwrap()).unwrap();
        assert_eq!(value["apps"], json!(["com.example.one@0"]));
        assert_eq!(value["selected"], "com.example.one@0");
        assert!(workbench_migrate_v1("{\"apps\":\"com.example.one\"}", 0).is_err());
        assert!(workbench_migrate_v1("{}", -1).is_err());
    }
}
