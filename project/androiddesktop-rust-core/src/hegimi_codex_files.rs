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
#[path = "hegimi_file_tools.rs"]
mod file_tools;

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

// Codex read_file/list_dir before removal, openai/codex c6ffe9abab04 (Apache-2.0).
fn number(args: &Value, key: &str, default: usize) -> Result<usize> {
    match args.get(key) {
        None => Ok(default),
        Some(value) => value
            .as_u64()
            .and_then(|n| usize::try_from(n).ok())
            .filter(|&n| n > 0 || key == "max_levels")
            .ok_or_else(|| format!("{key} 必须是有效的整数，行号和数量从 1 开始")),
    }
}

fn flag(args: &Value, key: &str, default: bool) -> Result<bool> {
    args.get(key).map_or(Ok(default), |v| {
        v.as_bool().ok_or_else(|| format!("{key} 必须是布尔值"))
    })
}

fn block(
    lines: &[&str],
    options: &Value,
    offset: usize,
    limit: usize,
) -> Result<std::ops::Range<usize>> {
    if !options.is_null() && !options.is_object() {
        return Err("indentation 必须是对象".into());
    }
    let anchor = number(options, "anchor_line", offset)? - 1;
    if anchor >= lines.len() {
        return Err("anchor_line 超过文件行数".into());
    }
    let cap = limit
        .min(number(options, "max_lines", limit)?)
        .min(lines.len());
    let levels = number(options, "max_levels", 0)?;
    let siblings = flag(options, "include_siblings", false)?;
    let header = flag(options, "include_header", true)?;
    let mut previous = 0usize;
    let indents: Vec<usize> = lines
        .iter()
        .map(|line| {
            if !line.trim().is_empty() {
                previous = line
                    .bytes()
                    .take_while(|b| matches!(*b, b' ' | b'\t'))
                    .map(|b| if b == b'\t' { 4 } else { 1 })
                    .sum();
            }
            previous
        })
        .collect();
    let min = if levels == 0 {
        0
    } else {
        indents[anchor].saturating_sub(levels.saturating_mul(4))
    };
    let (mut lo, mut hi) = (anchor, anchor + 1);
    let (mut top, mut bottom) = (false, false);
    while hi - lo < cap {
        let old = (lo, hi);
        if lo > 0 {
            let indent = indents[lo - 1];
            let line = lines[lo - 1].trim_start();
            let comment = header
                && indent == min
                && top
                && ["#", "//", "--"].iter().any(|p| line.starts_with(*p));
            if indent > min || (indent == min && (siblings || !top || comment)) {
                lo -= 1;
                top |= indent == min;
            }
        }
        if hi - lo < cap && hi < lines.len() {
            let indent = indents[hi];
            if indent > min || (indent == min && (siblings || !bottom)) {
                hi += 1;
                bottom |= indent == min;
            }
        }
        if old == (lo, hi) {
            break;
        }
    }
    if cap > 1 {
        while lo < hi && lines[lo].trim().is_empty() {
            lo += 1;
        }
        while hi > lo && lines[hi - 1].trim().is_empty() {
            hi -= 1;
        }
    }
    Ok(lo..hi)
}

fn read(project: &Project, args: &Value, page: &mut Page, offset: usize) -> Result<()> {
    let path = project.relative(args["file_path"].as_str().ok_or("缺少文件路径")?)?;
    let parent = project
        .walk(path.parent().ok_or("缺少文件名")?, false)
        .map_err(failure)?;
    let (text, _) = text_file(&fd_path(&parent).join(path.file_name().ok_or("缺少文件名")?))?;
    let lines: Vec<_> = text.lines().collect();
    let range = match args.get("mode").map(Value::as_str) {
        None | Some(Some("slice")) => {
            if offset > lines.len() {
                return Err("offset 超过文件行数".into());
            }
            offset - 1..lines.len()
        }
        Some(Some("indentation")) => block(&lines, &args["indentation"], offset, page.limit)?,
        _ => return Err("mode 必须为 slice 或 indentation".into()),
    };
    page.skip = 0;
    for index in range {
        let line = lines[index];
        let mut end = line.len().min(500);
        while !line.is_char_boundary(end) {
            end -= 1;
        }
        if !page.push(json!({"line":index+1,"text":&line[..end],"clipped":end < line.len()})) {
            break;
        }
    }
    Ok(())
}

fn pattern(expr: &str) -> Result<regex::Regex> {
    RegexBuilder::new(expr)
        .size_limit(2 * 1024 * 1024)
        .build()
        .map_err(|_| "检索表达式无效或过大".to_string())
}

fn glob(expr: &str) -> Result<regex::Regex> {
    let mut out = String::from("^");
    let mut chars = expr.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '*' if chars.peek() == Some(&'*') => {
                chars.next();
                if chars.peek() == Some(&'/') {
                    chars.next();
                    out.push_str("(?:.*/)?");
                } else {
                    out.push_str(".*");
                }
            }
            '*' => out.push_str("[^/]*"),
            '?' => out.push_str("[^/]"),
            _ => out.push_str(&regex::escape(&c.to_string())),
        }
    }
    out.push('$');
    pattern(&out)
}

fn inspect(project: &Project, name: &str, args: &Value) -> Result<Value> {
    let offset = number(args, "offset", 1)?;
    let default = match name {
        "read_file" => 2000,
        "list_dir" => 25,
        _ => 100,
    };
    let mut page = Page {
        skip: (offset - 1) as u64,
        limit: number(args, "limit", default)?,
        bytes: 0,
        rows: Vec::new(),
        truncated: false,
    };
    let mut skipped = 0;
    if name == "read_file" {
        read(project, args, &mut page, offset)?;
    } else {
        let searching = name == "grep_files";
        let field = if searching { "path" } else { "dir_path" };
        let start = project.relative(match args.get(field) {
            Some(value) => value.as_str().ok_or("路径必须是字符串")?,
            None => ".",
        })?;
        let depth = if searching {
            usize::MAX
        } else {
            number(args, "depth", 2)?
        };
        let search = if searching {
            page.limit = page.limit.min(2000);
            let expr = args["pattern"]
                .as_str()
                .filter(|s| !s.trim().is_empty())
                .ok_or("缺少检索表达式")?;
            Some(pattern(expr)?)
        } else {
            None
        };
        let include = args
            .get("include")
            .map(|v| v.as_str().ok_or("include 必须是字符串"))
            .transpose()?;
        let filter = include.map(glob).transpose()?;
        let mut entries = Vec::new();
        let mut stack = vec![(start.clone(), 1usize)];
        if searching && start.file_name().is_some() {
            let parent = project
                .walk(start.parent().ok_or("缺少目录")?, false)
                .map_err(failure)?;
            let meta =
                fs::symlink_metadata(fd_path(&parent).join(start.file_name().ok_or("缺少文件名")?))
                    .map_err(failure)?;
            if meta.is_file() {
                stack.clear();
                let base = start
                    .file_name()
                    .and_then(|s| s.to_str())
                    .ok_or("文件名无效")?;
                if !filter.as_ref().is_some_and(|re| !re.is_match(base)) {
                    entries.push((start.clone(), false, 1, (meta.mtime(), meta.mtime_nsec())));
                }
            }
        }
        let mut scanned = 0;
        'walk: while let Some((relative, level)) = stack.pop() {
            let dir = project.walk(&relative, false).map_err(failure)?;
            for item in fs::read_dir(fd_path(&dir)).map_err(failure)? {
                let entry = item.map_err(failure)?;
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
                if kind.is_dir() && level < depth {
                    stack.push((path.clone(), level + 1));
                }
                if searching && kind.is_file() {
                    let candidate = if include.is_some_and(|s| s.contains('/')) {
                        path.strip_prefix(&start).unwrap_or(&path).to_string_lossy()
                    } else {
                        std::borrow::Cow::Borrowed(base.as_str())
                    };
                    if filter.as_ref().is_some_and(|re| !re.is_match(&candidate)) {
                        continue;
                    }
                    let meta = entry.metadata().map_err(failure)?;
                    entries.push((path, false, level, (meta.mtime(), meta.mtime_nsec())));
                } else if !searching && (kind.is_dir() || kind.is_file()) {
                    entries.push((path, kind.is_dir(), level, (0, 0)));
                }
            }
        }
        entries.sort_unstable_by(|a, b| {
            b.3.cmp(&a.3)
                .then_with(|| a.0.as_os_str().cmp(b.0.as_os_str()))
        });
        if !searching && !entries.is_empty() && offset > entries.len() && !page.truncated {
            return Err("offset 超过目录条目数".into());
        }
        let mut bytes = 0;
        for (path, directory, level, _) in entries {
            if let Some(re) = &search {
                let parent = project
                    .walk(path.parent().ok_or("缺少目录")?, false)
                    .map_err(failure)?;
                let target = fd_path(&parent).join(path.file_name().ok_or("缺少文件名")?);
                let (text, _) = match text_file(&target) {
                    Ok(data) => data,
                    Err(error) if path == start => return Err(error),
                    Err(_) => {
                        skipped += 1;
                        continue;
                    }
                };
                bytes += text.len();
                if bytes > 32 * 1024 * 1024 {
                    page.truncated = true;
                    break;
                }
                if let Some((i, line)) =
                    text.lines().enumerate().find(|(_, line)| re.is_match(line))
                {
                    if !page.push(json!({"path":path,"line":i+1,
                        "text":line.chars().take(1024).collect::<String>(),"clipped":line.chars().nth(1024).is_some()})) {
                        break;
                    }
                }
            } else if !page.push(json!({"path":path,"directory":directory,"depth":level})) {
                break;
            }
        }
    }
    Ok(json!({"ok":true,"items":page.rows,"truncated":page.truncated,"skipped":skipped}))
}

fn invoke(root: &str, name: &str, raw: &str) -> Result<String> {
    static WRITE: Mutex<()> = Mutex::new(());
    let args: Value = serde_json::from_str(raw).map_err(|_| "文件参数格式无效")?;
    if name == "__edit_root" {
        return patch::edits::root(&args);
    }
    let project = Project::open(root)?;
    let result = match name {
        "__edit_review" | "__ide_write" => {
            let _guard = WRITE.lock().map_err(|_| "文件写入锁不可用")?;
            if name == "__edit_review" {
                patch::edits::review(&project, &args)?
            } else {
                patch::edits::write_ide(&project, &args)?
            }
        }
        "apply_patch" => {
            let _guard = WRITE.lock().map_err(|_| "文件写入锁不可用")?;
            let raw = match (args.get("patch"), args.get("input")) {
                (Some(v), None) | (None, Some(v)) => v.as_str().ok_or("补丁必须是文本")?,
                _ => return Err("请提供唯一的补丁文本".into()),
            };
            patch::apply(&project, raw, &args)?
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
