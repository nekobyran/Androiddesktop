//! Android-only project files. Descendants are opened relative to pinned directory
//! descriptors. No caller-controlled path is resolved through a symbolic link.
#![cfg(target_os = "android")]

use crate::{jni_command_result, jni_string_arg};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use regex::RegexBuilder;
use serde_json::{json, Value};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read};
use std::os::fd::AsRawFd;
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::{Component, Path, PathBuf};
use std::sync::Mutex;

#[path = "hegimi_codex_patch.rs"]
mod patch;

const MAX_FILE: u64 = 4 * 1024 * 1024;
const MAX_OUTPUT: usize = 64 * 1024;
type Result<T> = std::result::Result<T, String>;

fn failure(e: io::Error) -> String {
    e.to_string()
}

fn fd_path(file: &File) -> PathBuf {
    PathBuf::from(format!("/proc/self/fd/{}", file.as_raw_fd()))
}

fn directory(path: &Path) -> io::Result<File> {
    OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_DIRECTORY | libc::O_NOFOLLOW | libc::O_PATH)
        .open(path)
}

struct Project {
    root: PathBuf,
    dir: File,
}

impl Project {
    fn open(root: &str) -> Result<Self> {
        let root = PathBuf::from(root);
        if !root.is_absolute() || root.parent().is_none() {
            return Err("缺少项目目录".into());
        }
        let mut dir = directory(Path::new("/")).map_err(failure)?;
        for component in root.components().skip(1) {
            let Component::Normal(name) = component else {
                return Err("项目路径无效".into());
            };
            dir = directory(&fd_path(&dir).join(name)).map_err(failure)?;
        }
        Ok(Self { root, dir })
    }

    fn relative(&self, raw: &str) -> Result<PathBuf> {
        if raw.is_empty() || raw.contains(['\\', '\0']) {
            return Err("路径无效".into());
        }
        let path = Path::new(raw);
        let path = if path.is_absolute() {
            path.strip_prefix(&self.root)
                .map_err(|_| "路径超出项目目录")?
        } else {
            path
        };
        let mut result = PathBuf::new();
        for component in path.components() {
            match component {
                Component::CurDir => continue,
                Component::Normal(name) => result.push(name),
                _ => return Err("不能访问上级目录".into()),
            }
        }
        if restricted(&self.root.join(&result)) {
            return Err("不能访问受限目录".into());
        }
        Ok(result)
    }

    fn walk(&self, relative: &Path, create: bool) -> io::Result<File> {
        let mut dir = self.dir.try_clone()?;
        for name in relative.iter() {
            let path = fd_path(&dir).join(name);
            dir = match directory(&path) {
                Err(e) if create && e.kind() == io::ErrorKind::NotFound => {
                    fs::create_dir(&path)?;
                    directory(&path)?
                }
                result => result?,
            };
        }
        Ok(dir)
    }
}

fn restricted(path: &Path) -> bool {
    let mut android = false;
    for name in path.iter() {
        let part = name.to_string_lossy().to_ascii_lowercase();
        if part == ".androiddesktop-trash" || (android && matches!(part.as_str(), "data" | "obb")) {
            return true;
        }
        android = part == "android";
    }
    false
}

fn text_file(path: &Path) -> Result<(String, fs::Metadata)> {
    let file = OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)
        .map_err(failure)?;
    let meta = file.metadata().map_err(failure)?;
    if !meta.is_file() || meta.nlink() != 1 || meta.len() > MAX_FILE {
        return Err("仅支持不超过 4 MiB 的普通单链接文件".into());
    }
    let mut text = String::new();
    file.take(MAX_FILE + 1)
        .read_to_string(&mut text)
        .map_err(failure)?;
    if text.len() > MAX_FILE as usize || text.contains('\0') {
        return Err("文件过大或不是 UTF-8 文本".into());
    }
    Ok((text, meta))
}

struct Page {
    skip: u64,
    limit: usize,
    bytes: usize,
    rows: Vec<Value>,
    truncated: bool,
}

impl Page {
    fn push(&mut self, row: Value) -> bool {
        if self.skip > 0 {
            self.skip -= 1;
            return true;
        }
        self.bytes += row.to_string().len();
        if self.rows.len() >= self.limit || self.bytes > MAX_OUTPUT {
            self.truncated = true;
            return false;
        }
        self.rows.push(row);
        true
    }
}

fn inspect(project: &Project, name: &str, args: &Value) -> Result<Value> {
    let mut page = Page {
        skip: args["offset"].as_u64().unwrap_or(1).saturating_sub(1),
        limit: args["limit"].as_u64().unwrap_or(100).clamp(1, 500) as usize,
        bytes: 0,
        rows: Vec::new(),
        truncated: false,
    };
    let mut skipped = 0;
    if name == "read_file" {
        let path = project.relative(args["file_path"].as_str().ok_or("缺少文件路径")?)?;
        let parent = project
            .walk(path.parent().ok_or("缺少文件名")?, false)
            .map_err(failure)?;
        let (text, _) = text_file(&fd_path(&parent).join(path.file_name().ok_or("缺少文件名")?))?;
        for (i, line) in text.lines().enumerate() {
            if !page.push(
                json!({"line":i+1,"text":line.chars().take(4096).collect::<String>(),
                "clipped":line.chars().nth(4096).is_some()}),
            ) {
                break;
            }
        }
    } else {
        let searching = name == "grep_files";
        let field = if searching { "path" } else { "dir_path" };
        let start = project.relative(args[field].as_str().unwrap_or("."))?;
        let mut stack = vec![start];
        let compile = |pattern: &str| {
            RegexBuilder::new(pattern)
                .size_limit(2 * 1024 * 1024)
                .build()
                .map_err(|_| "检索表达式无效或过大".to_string())
        };
        let search = if searching {
            Some(compile(args["pattern"].as_str().ok_or("缺少检索表达式")?)?)
        } else {
            None
        };
        let include = args["include"]
            .as_str()
            .map(|glob| {
                let expr = regex::escape(glob).replace(r"\*", ".*").replace(r"\?", ".");
                compile(&format!("^{expr}$"))
            })
            .transpose()?;
        let mut scanned = 0;
        let mut bytes = 0;
        'walk: while let Some(relative) = stack.pop() {
            let dir = project.walk(&relative, false).map_err(failure)?;
            let mut entries = fs::read_dir(fd_path(&dir))
                .map_err(failure)?
                .take(10_001)
                .collect::<io::Result<Vec<_>>>()
                .map_err(failure)?;
            entries.sort_by_key(|e| e.file_name());
            let mut subdirs = Vec::new();
            for entry in entries {
                scanned += 1;
                if scanned > 10_000 {
                    page.truncated = true;
                    break 'walk;
                }
                let Ok(base) = entry.file_name().into_string() else {
                    skipped += 1;
                    continue;
                };
                let path = relative.join(&base);
                if restricted(&project.root.join(&path)) {
                    continue;
                }
                let kind = entry.file_type().map_err(failure)?;
                if !kind.is_dir() && !kind.is_file() {
                    continue;
                }
                if let Some(pattern) = &search {
                    if kind.is_dir() {
                        subdirs.push(path);
                        continue;
                    }
                    if include.as_ref().is_some_and(|re| !re.is_match(&base)) {
                        continue;
                    }
                    let Ok((text, _)) = text_file(&entry.path()) else {
                        skipped += 1;
                        continue;
                    };
                    bytes += text.len();
                    if bytes > 32 * 1024 * 1024 {
                        page.truncated = true;
                        break 'walk;
                    }
                    for (i, line) in text.lines().enumerate() {
                        if pattern.is_match(line) && !page.push(json!({"path":path,"line":i+1,
                            "text":line.chars().take(1024).collect::<String>(),"clipped":line.chars().nth(1024).is_some()})) {
                            break 'walk;
                        }
                    }
                } else if !page.push(json!({"path":path,"directory":kind.is_dir()})) {
                    break 'walk;
                }
            }
            stack.extend(subdirs.into_iter().rev());
        }
    }
    Ok(json!({"ok":true,"items":page.rows,"truncated":page.truncated,"skipped":skipped}))
}

fn invoke(root: &str, name: &str, raw: &str) -> Result<String> {
    static WRITE: Mutex<()> = Mutex::new(());
    let args: Value = serde_json::from_str(raw).map_err(|_| "文件参数格式无效")?;
    let project = Project::open(root)?;
    let result = match name {
        "apply_patch" => {
            let _guard = WRITE.lock().map_err(|_| "文件写入锁不可用")?;
            patch::apply(&project, args["patch"].as_str().ok_or("缺少补丁")?)?
        }
        "list_dir" | "read_file" | "grep_files" => inspect(&project, name, &args)?,
        _ => return Err("未知文件操作".into()),
    };
    Ok(result.to_string())
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiCodexFilesNative_invoke(
    mut env: JNIEnv,
    _class: JClass,
    root: JString,
    name: JString,
    args: JString,
) -> jstring {
    let result = (|| {
        let root = jni_string_arg(&mut env, &root, "root")?;
        let name = jni_string_arg(&mut env, &name, "name")?;
        let args = jni_string_arg(&mut env, &args, "args")?;
        invoke(&root, &name, &args)
    })();
    jni_command_result(&mut env, result, "project files")
}
