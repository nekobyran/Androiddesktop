//! Independent implementation of the OpenAI Codex patch grammar and context search.
//! Reference: github.com/openai/codex/tree/rust-v0.169.0/codex-rs/apply-patch (Apache-2.0).
use super::{failure, fd_path, text_file, Project, Result, MAX_FILE};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::fs::{self, File, Metadata, OpenOptions, Permissions};
use std::io::{self, Write};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt, PermissionsExt};
use std::path::{Path, PathBuf};
use tempfile::NamedTempFile;

fn equivalent(a: &str, b: &str, pass: u8) -> bool {
    let punct = |c| match c {
        '‐' | '‑' | '‒' | '–' | '—' | '―' | '−' => '-',
        '‘' | '’' | '‚' | '‛' => '\'',
        '“' | '”' | '„' | '‟' => '"',
        '\u{a0}' | '\u{2002}'..='\u{200a}' | '\u{202f}' | '\u{205f}' | '\u{3000}' => ' ',
        c => c,
    };
    match pass {
        0 => a == b,
        1 => a.trim_end() == b.trim_end(),
        2 => a.trim() == b.trim(),
        _ => a.trim().chars().map(punct).eq(b.trim().chars().map(punct)),
    }
}

fn seek(lines: &[&str], old: &[&str], start: usize, eof: bool) -> Option<usize> {
    if old.is_empty() {
        return Some(start);
    }
    let last = lines.len().checked_sub(old.len())?;
    if start > last {
        return None;
    }
    let begin = if eof { last } else { start };
    for pass in 0..4 {
        if let Some(i) = (begin..=last).find(|&i| {
            lines[i..i + old.len()]
                .iter()
                .zip(old)
                .all(|(a, b)| equivalent(a, b, pass))
        }) {
            return Some(i);
        }
    }
    None
}

fn update(source: &str, body: &[&str]) -> Result<String> {
    let bom = if source.starts_with('\u{feff}') {
        "\u{feff}"
    } else {
        ""
    };
    let plain = &source[bom.len()..];
    let mut lines = Vec::new();
    let mut endings = Vec::new();
    let mut rest = plain;
    while let Some(end) = rest.find(['\r', '\n']) {
        lines.push(&rest[..end]);
        rest = &rest[end..];
        let len = if rest.starts_with("\r\n") { 2 } else { 1 };
        endings.push(&rest[..len]);
        rest = &rest[len..];
    }
    let newline = endings.first().copied().unwrap_or("\n");
    if !rest.is_empty() {
        lines.push(rest);
        endings.push(newline);
    }
    let mut out = String::from(bom);
    let mut append = String::new();
    let copy = |out: &mut String, index: usize| {
        out.push_str(lines[index]);
        out.push_str(endings[index]);
    };
    let mut cursor = 0;
    let mut i = 0;
    while i < body.len() {
        let mut start = cursor;
        if body[i].trim_end() == "@@" {
            i += 1;
        } else if let Some(anchor) = body[i].trim_end().strip_prefix("@@ ") {
            start = seek(&lines, &[anchor], cursor, false).ok_or("找不到补丁定位行")? + 1;
            i += 1;
        } else if i > 0 {
            return Err("缺少 @@ 分块标记".into());
        }
        let mut old = Vec::new();
        let mut new = Vec::new();
        let mut context = Vec::new();
        let mut eof = false;

        while i < body.len() && !body[i].starts_with("@@") {
            let line = body[i];
            i += 1;
            if line.trim_end() == "*** End of File" {
                while i < body.len() && body[i].trim().is_empty() {
                    i += 1;
                }
                eof = true;
                break;
            }
            if let Some(value) = line.strip_prefix('+') {
                new.push(value);
            } else if let Some(value) = line.strip_prefix('-') {
                old.push(value);
            } else if line.is_empty() || line.starts_with(' ') {
                let value = line.strip_prefix(' ').unwrap_or("");
                context.push((old.len(), new.len()));
                old.push(value);
                new.push(value);
            } else {
                return Err("补丁行必须以空格、+ 或 - 开头".into());
            }
        }
        if old.is_empty() && new.is_empty() {
            return Err("更新块没有修改内容".into());
        }
        if old.is_empty() {
            for value in new {
                append.push_str(value);
                append.push_str(newline);
            }
            continue;
        }
        let pos = {
            let mut found = seek(&lines, &old, start, eof);
            if found.is_none() && old.last() == Some(&"") {
                old.pop();
                if new.last() == Some(&"") {
                    new.pop();
                }
                found = seek(&lines, &old, start, eof);
            }
            found.ok_or("补丁上下文与文件不匹配")?
        };
        for n in cursor..pos {
            copy(&mut out, n);
        }
        let mut unchanged = context.into_iter().peekable();
        for (index, value) in new.into_iter().enumerate() {
            if let Some(&(before, after)) = unchanged.peek() {
                if index == after && before < old.len() {
                    copy(&mut out, pos + before);
                    unchanged.next();
                    continue;
                }
            }
            out.push_str(value);
            out.push_str(newline);
        }
        cursor = pos + old.len();
    }
    for n in cursor..lines.len() {
        copy(&mut out, n);
    }
    out.push_str(&append);
    Ok(out)
}

struct Plan {
    from: Option<PathBuf>,
    to: Option<PathBuf>,
    original: Option<(String, Metadata)>,
    output: String,
}

fn child(dir: &File, path: &Path) -> Result<PathBuf> {
    Ok(fd_path(dir).join(path.file_name().ok_or("缺少目标文件名")?))
}

fn parent(project: &Project, path: &Path, create: bool) -> Result<File> {
    project
        .walk(path.parent().ok_or("不能修改项目目录本身")?, create)
        .map_err(failure)
}

fn absent(project: &Project, path: &Path) -> Result<()> {
    let dir = match project.walk(path.parent().ok_or("缺少目标路径")?, false) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(()),
        result => result.map_err(failure)?,
    };
    match fs::symlink_metadata(child(&dir, path)?) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(failure(e)),
        Ok(_) => Err("新增或移动目标已存在".into()),
    }
}

fn original(project: &Project, path: &Path) -> Result<(String, Metadata)> {
    let dir = parent(project, path, false)?;
    let target = child(&dir, path)?;
    let original = text_file(&target)?;
    OpenOptions::new()
        .write(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(target)
        .map_err(failure)?;
    Ok(original)
}

fn parse(project: &Project, patch: &str) -> Result<Vec<Plan>> {
    if patch.len() > 1024 * 1024 {
        return Err("补丁超过 1 MiB".into());
    }
    let raw_lines: Vec<_> = patch.trim().lines().collect();
    let lines = match raw_lines.as_slice() {
        [first, inner @ .., last]
            if matches!(*first, "<<EOF" | "<<'EOF'" | "<<\"EOF\"") && *last == "EOF" =>
        {
            inner
        }
        other => other,
    };
    if lines.first().map(|s| s.trim()) != Some("*** Begin Patch")
        || lines.last().map(|s| s.trim()) != Some("*** End Patch")
    {
        return Err("补丁起止标记无效".into());
    }
    if lines[1].trim().starts_with("*** Environment ID:") {
        return Err("仅支持当前授权的本地项目，不接受环境切换".into());
    }
    let mut paths = HashSet::new();
    let mut unique = |raw: &str| -> Result<PathBuf> {
        if raw.ends_with('/') || raw.ends_with("/.") {
            return Err("补丁路径必须指向文件".into());
        }
        let path = project.relative(raw)?;
        if path.file_name().is_none() || !paths.insert(path.clone()) {
            return Err("路径为空或重复修改同一文件".into());
        }
        Ok(path)
    };
    let mut plans = Vec::new();
    let mut size = 0;
    let mut i = 1;
    while i < lines.len() - 1 {
        let header = lines[i].trim();
        i += 1;
        let moved = lines[i].trim_end().strip_prefix("*** Move to: ");
        if moved.is_some() {
            i += 1;
        }
        let start = i;
        while i < lines.len() - 1
            && (!lines[i].starts_with("*** ") || lines[i].trim_end() == "*** End of File")
        {
            i += 1;
        }
        let body = &lines[start..i];
        let plan = if let Some(raw) = header.strip_prefix("*** Add File: ") {
            if moved.is_some() {
                return Err("新增文件不能同时移动".into());
            }
            let path = unique(raw)?;
            absent(project, &path)?;
            let mut output = String::new();
            for line in body {
                output.push_str(line.strip_prefix('+').ok_or("新增文件内容缺少 +")?);
                output.push('\n');
            }
            Plan {
                from: None,
                to: Some(path),
                original: None,
                output,
            }
        } else if let Some(raw) = header.strip_prefix("*** Delete File: ") {
            if moved.is_some() || !body.is_empty() {
                return Err("删除文件格式无效".into());
            }
            let path = unique(raw)?;
            let source = original(project, &path)?;
            Plan {
                from: Some(path),
                to: None,
                original: Some(source),
                output: String::new(),
            }
        } else if let Some(raw) = header.strip_prefix("*** Update File: ") {
            let path = unique(raw)?;
            let dest = if let Some(raw) = moved {
                let to = unique(raw)?;
                absent(project, &to)?;
                to
            } else {
                path.clone()
            };
            let source = original(project, &path)?;
            let output = if body.is_empty() {
                if moved.is_none() {
                    return Err("空更新".into());
                }
                source.0.clone()
            } else {
                update(&source.0, body).map_err(|e| format!("{raw}，{e}"))?
            };
            Plan {
                from: Some(path),
                to: Some(dest),
                original: Some(source),
                output,
            }
        } else {
            return Err("补丁文件标记无效".into());
        };
        size += plan.original.as_ref().map_or(0, |v| v.0.len()) + plan.output.len();
        if plan.output.len() > MAX_FILE as usize || size > 16 * 1024 * 1024 || plans.len() >= 128 {
            return Err("补丁涉及文件过大或过多".into());
        }
        plans.push(plan);
    }
    if plans.is_empty() {
        return Err("补丁为空".into());
    }
    for path in &paths {
        if path.ancestors().skip(1).any(|p| paths.contains(p)) {
            return Err("文件路径与所需父目录冲突".into());
        }
    }
    Ok(plans)
}

fn unchanged(path: &Path, expected: &(String, Metadata)) -> Result<()> {
    let (text, meta) = text_file(path)?;
    if text != expected.0 || meta.ino() != expected.1.ino() || meta.dev() != expected.1.dev() {
        return Err("文件已被其他操作更改，未覆盖".into());
    }
    Ok(())
}

fn commit(project: &Project, plan: &Plan) -> Result<()> {
    if let Some(to) = &plan.to {
        let dir = parent(project, to, true)?;
        let target = child(&dir, to)?;
        let mut temp = NamedTempFile::new_in(fd_path(&dir)).map_err(failure)?;
        temp.write_all(plan.output.as_bytes()).map_err(failure)?;
        if let Some((_, meta)) = &plan.original {
            let mode = meta.mode() & 0o777;
            if temp.as_file().metadata().map_err(failure)?.mode() & 0o777 != mode {
                temp.as_file()
                    .set_permissions(Permissions::from_mode(mode))
                    .map_err(failure)?;
            }
        }
        temp.as_file().sync_all().map_err(failure)?;
        if plan.from.as_ref() == Some(to) {
            unchanged(&target, plan.original.as_ref().ok_or("缺少原文")?)?;
            temp.persist(target).map_err(|e| failure(e.error))?;
            return Ok(());
        }
        temp.persist_noclobber(target)
            .map_err(|e| failure(e.error))?;
    }
    if let (Some(from), Some(expected)) = (&plan.from, &plan.original) {
        let remove = || -> Result<()> {
            let dir = parent(project, from, false)?;
            let target = child(&dir, from)?;
            unchanged(&target, expected)?;
            fs::remove_file(target).map_err(failure)
        };
        if let Err(reason) = remove() {
            return Err(if plan.to.is_some() {
                format!("移动目标已写入，未能删除原文件，{reason}")
            } else {
                reason
            });
        }
    }
    Ok(())
}

pub(super) fn apply(project: &Project, raw: &str) -> Result<Value> {
    let plans = parse(project, raw)?;
    let mut changed = Vec::new();
    for plan in &plans {
        if let Err(error) = commit(project, plan) {
            return Ok(
                json!({"ok":false,"error":error,"changed":changed,"from":plan.from,"to":plan.to}),
            );
        }
        changed.push(json!({"from":plan.from,"to":plan.to}));
    }
    Ok(json!({"ok":true,"changed":changed}))
}
