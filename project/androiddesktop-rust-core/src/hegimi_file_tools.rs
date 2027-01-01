//! File operations below the same pinned, no-follow project roots as read_file.
use super::{failure, fd_path, jni_command_result, jni_string_arg, Project, Result};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use serde_json::{json, Value};
use std::ffi::CString;
use std::fs::{self, File, OpenOptions};
use std::io;
use std::os::fd::{AsRawFd, IntoRawFd};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::{Path, PathBuf};

fn child(project: &Project, path: &Path) -> Result<(File, PathBuf)> {
    let parent = project
        .walk(path.parent().ok_or("不能修改根目录")?, false)
        .map_err(failure)?;
    let target = fd_path(&parent).join(path.file_name().ok_or("缺少文件名")?);
    Ok((parent, target))
}

fn move_new(src_dir: &File, src: &Path, dest_dir: &File, dest: &Path) -> Result<()> {
    let name = |p: &Path| -> Result<CString> {
        CString::new(p.file_name().ok_or("缺少文件名")?.as_bytes()).map_err(|_| "文件名无效".into())
    };
    let source = name(src)?;
    let target = name(dest)?;
    // Android's renameTo replaces a competing destination. Do not fall back to
    // copy-and-delete on storage providers that lack atomic no-replace moves.
    let rc = unsafe {
        libc::syscall(
            libc::SYS_renameat2,
            src_dir.as_raw_fd(),
            source.as_ptr(),
            dest_dir.as_raw_fd(),
            target.as_ptr(),
            libc::RENAME_NOREPLACE,
        )
    };
    if rc != 0 {
        return Err(format!(
            "无法无覆盖移动文件，{}",
            io::Error::last_os_error()
        ));
    }
    Ok(())
}

fn operate(root: &str, op: &str, raw: &str) -> Result<Value> {
    let project = Project::open(root)?;
    let args: Value = serde_json::from_str(raw).map_err(|_| "文件参数无效")?;
    let path = project.relative(args["path"].as_str().ok_or("缺少路径")?)?;
    let absolute = project.root.join(&path);
    if op == "files_stat" {
        let meta = if path.as_os_str().is_empty() {
            project.dir.metadata().map_err(failure)?
        } else {
            let (_parent, file) = child(&project, &path)?;
            fs::symlink_metadata(file).map_err(failure)?
        };
        if !meta.is_dir() && !(meta.is_file() && meta.nlink() == 1) {
            return Err("仅支持普通单链接文件或目录".into());
        }
        return Ok(
            json!({"ok":true,"path":absolute,"name":absolute.file_name().and_then(|n| n.to_str()),
            "directory":meta.is_dir(),"size":meta.is_file().then_some(meta.len()),
            "modifiedAt":meta.mtime()*1000 + meta.mtime_nsec()/1_000_000,"readOnly":meta.permissions().readonly()}),
        );
    }
    let (parent, source) = child(&project, &path)?;
    if op == "files_create_directory" {
        fs::create_dir(source).map_err(failure)?;
        return Ok(json!({"ok":true,"path":absolute}));
    }
    let mut input = OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(&source)
        .map_err(failure)?;
    let meta = input.metadata().map_err(failure)?;
    if !meta.is_file() || meta.nlink() != 1 {
        return Err("仅支持普通单链接文件".into());
    }
    if op == "files_open" {
        return Ok(json!({"path":absolute,"fd":input.into_raw_fd()}));
    }
    let destination = if op == "files_rename" {
        let name = args["new_name"].as_str().ok_or("缺少新名称")?;
        if name.is_empty() || name.contains('/') || matches!(name, "." | "..") {
            return Err("请输入单个文件名".into());
        }
        let renamed = path.with_file_name(name);
        project.relative(renamed.to_str().ok_or("文件名无效")?)?
    } else {
        project.relative(args["destination"].as_str().ok_or("缺少目标文件路径")?)?
    };
    let (dest_parent, target) = child(&project, &destination)?;
    match op {
        "files_copy_file" => {
            let mut output = OpenOptions::new()
                .create_new(true)
                .write(true)
                .custom_flags(libc::O_NOFOLLOW)
                .open(target)
                .map_err(failure)?;
            io::copy(&mut input, &mut output)
                .and_then(|_| output.sync_all())
                .map_err(|e| format!("复制失败，目标可能包含部分内容，{e}"))?;
        }
        "files_rename" | "files_move" => {
            let current = fs::symlink_metadata(&source).map_err(failure)?;
            if current.dev() != meta.dev() || current.ino() != meta.ino() || current.nlink() != 1 {
                return Err("源文件已改变".into());
            }
            move_new(&parent, &source, &dest_parent, &target)?;
        }
        _ => return Err("未知文件操作".into()),
    }
    Ok(json!({"ok":true,"source":absolute,"path":project.root.join(destination)}))
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiFileToolsNative_invoke(
    mut env: JNIEnv,
    _class: JClass,
    root: JString,
    op: JString,
    args: JString,
) -> jstring {
    let result = (|| {
        let root = jni_string_arg(&mut env, &root, "root")?;
        let op = jni_string_arg(&mut env, &op, "op")?;
        let raw = jni_string_arg(&mut env, &args, "args")?;
        operate(&root, &op, &raw).map(|v| v.to_string())
    })();
    jni_command_result(&mut env, result, "file tools")
}
