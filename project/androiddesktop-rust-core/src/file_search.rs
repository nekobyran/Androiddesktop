// Direct storage only. Privileged document providers stay outside the filename index.
use jni::{
    objects::{JObject, JString},
    sys::jstring,
    JNIEnv,
};
use std::{fs, io};

// Encode names with NUL separators (not legal in a filesystem name) so a large
// folder needs one JNI result and no per-entry local references.
fn read_folder(path: &str) -> io::Result<String> {
    let mut rows = String::new();
    for entry in fs::read_dir(path)? {
        let entry = entry?;
        let kind = match entry.file_type() {
            Ok(kind) => kind,
            Err(e) if e.kind() == io::ErrorKind::NotFound => continue,
            Err(e) => return Err(e),
        };
        if !kind.is_dir() && !kind.is_file() {
            continue;
        }
        let Ok(name) = entry.file_name().into_string() else {
            continue;
        };
        rows.push(if kind.is_dir() { 'd' } else { 'f' });
        rows.push_str(&name);
        rows.push('\0');
        name_key(&name, &mut rows);
        rows.push('\0');
    }
    Ok(rows)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_files_FileSearchIndex_readFolder(
    mut env: JNIEnv,
    _: JObject,
    path: JString,
) -> jstring {
    let path = match super::jni_string_arg(&mut env, &path, "file index path") {
        Ok(path) => path,
        Err(message) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", message);
            return std::ptr::null_mut();
        }
    };
    match read_folder(&path) {
        Ok(data) => super::jni_string_result(&mut env, data, "file index"),
        Err(e)
            if matches!(
                e.kind(),
                io::ErrorKind::PermissionDenied | io::ErrorKind::NotFound
            ) =>
        {
            std::ptr::null_mut()
        }
        Err(e) => {
            let _ = env.throw_new("java/io/IOException", format!("读取目录 {path} 失败，{e}"));
            std::ptr::null_mut()
        }
    }
}

// SQLite's stock tokenizer splits at punctuation and does not segment CJK.
// Encode adjacent Unicode scalars as single ASCII tokens. MATCH retrieves
// candidates; instr on the original folded name checks order and repetition.
fn name_key(name: &str, output: &mut String) {
    use std::fmt::Write;
    let folded = name.to_lowercase();
    output.push_str(&folded);
    output.push('\0');
    for (a, b) in folded.chars().zip(folded.chars().skip(1)) {
        let pair = (u64::from(a as u32) << 21) | u64::from(b as u32);
        write!(output, "{pair:x} ").unwrap();
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_files_FileSearchIndex_queryKey(
    mut env: JNIEnv,
    _: JObject,
    query: JString,
) -> jstring {
    let result = super::jni_string_arg(&mut env, &query, "file query").map(|query| {
        let mut output = String::new();
        name_key(&query, &mut output);
        output
    });
    super::jni_command_result(&mut env, result, "file search key")
}
