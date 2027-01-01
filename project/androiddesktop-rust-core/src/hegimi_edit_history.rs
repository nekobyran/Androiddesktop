//! Host-only edit receipts. Keep original text out of tool responses and persistent chat logs.
use super::{
    absent, child, commit, failure, fd_path, fs, io, original, parent, text_file, File, Metadata,
    MetadataExt, NamedTempFile, Path, PathBuf, Permissions, PermissionsExt, Plan, Project, Result,
    Write, MAX_FILE,
};
use serde_json::{json, Value};
use std::collections::VecDeque;
use std::ffi::CString;
use std::os::fd::AsRawFd;
use std::os::unix::ffi::OsStrExt;
use std::sync::Mutex;

struct Edit {
    id: String,
    session: String,
    root: PathBuf,
    root_id: (u64, u64),
    plan: Plan,
    installed: Option<Metadata>,
    undone: bool,
}

static HISTORY: Mutex<VecDeque<Edit>> = Mutex::new(VecDeque::new());
const HISTORY_BYTES: usize = 32 * 1024 * 1024;

fn size(plan: &Plan) -> usize {
    plan.output.len() + plan.original.as_ref().map_or(0, |p| p.0.len())
}

fn identity(meta: &Metadata) -> (u64, u64) {
    (meta.dev(), meta.ino())
}

fn record_index(items: &VecDeque<Edit>, args: &Value) -> Result<usize> {
    let session = args["session"]
        .as_str()
        .filter(|v| !v.is_empty())
        .ok_or("缺少会话")?;
    let id = args["edit_id"].as_str().ok_or("缺少编辑编号")?;
    items
        .iter()
        .position(|e| e.id == id && e.session == session)
        .ok_or_else(|| "编辑记录已失效或不属于当前会话".into())
}

pub(in super::super) fn root(args: &Value) -> Result<String> {
    let history = HISTORY.lock().map_err(|_| "编辑记录不可用")?;
    let index = record_index(&history, args)?;
    Ok(history[index].root.to_string_lossy().into_owned())
}

pub(super) fn execute(project: &Project, plans: Vec<Plan>, args: &Value) -> Result<Value> {
    let session = args["_session"].as_str().unwrap_or("");
    let batch = args["_batch"].as_str().ok_or("缺少编辑批次")?;
    let root_id = identity(&project.dir.metadata().map_err(failure)?);
    if batch.len() != 36 || !batch.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-') {
        return Err("无效的编辑批次".into());
    }
    let mut history = HISTORY.lock().map_err(|_| "编辑记录不可用")?;
    if plans.iter().any(|plan| plan.output.contains('\0')) {
        return Err("不支持含空字符的文本".into());
    }
    let mut changed = Vec::new();
    for (index, mut plan) in plans.into_iter().enumerate() {
        let mut installed = None;
        let outcome = commit(project, &plan, &mut installed);
        if outcome.is_ok() || installed.is_some() {
            // Moving is a no-clobber write followed by removal. If removal failed,
            // the only completed change was creation of the destination.
            if outcome.is_err() {
                plan.from = None;
                plan.original = None;
            }
            let id = format!("{batch}-{index}");
            let (added, removed, _) = difference(&plan, false);
            changed.push(
                json!({"from":plan.from,"to":plan.to,"added":added,"removed":removed,"edit_id":id}),
            );
            if !session.is_empty() {
                while history.len() >= 512
                    || history.iter().map(|e| size(&e.plan)).sum::<usize>() + size(&plan)
                        > HISTORY_BYTES
                {
                    history.pop_front();
                }
                history.push_back(Edit {
                    id,
                    session: session.to_owned(),
                    root: project.root.clone(),
                    root_id,
                    plan,
                    installed,
                    undone: false,
                });
            }
        }
        if let Err(error) = outcome {
            return Ok(json!({"ok":false,"error":error,"changed":changed}));
        }
    }
    Ok(json!({"ok":true,"changed":changed}))
}

pub(in super::super) fn write_ide(project: &Project, args: &Value) -> Result<Value> {
    let path = project.relative(args["path"].as_str().ok_or("缺少 IDE 文件路径")?)?;
    let output = args["content"].as_str().ok_or("缺少 IDE 文件内容")?;
    if output.len() > MAX_FILE as usize || output.contains('\0') {
        return Err("仅支持不超过 4 MiB 的 UTF-8 文本".into());
    }
    let dir = parent(project, &path, false)?;
    let prior = match fs::symlink_metadata(child(&dir, &path)?) {
        Ok(_) => Some(original(project, &path)?),
        Err(e) if e.kind() == io::ErrorKind::NotFound => None,
        Err(e) => return Err(failure(e)),
    };
    let plan = Plan {
        from: prior.as_ref().map(|_| path.clone()),
        to: Some(path),
        original: prior,
        output: output.to_owned(),
    };
    execute(project, vec![plan], args)
}

fn same_version(metadata: &Metadata, expected: &Metadata, parked: bool) -> bool {
    identity(metadata) == identity(expected)
        && metadata.mode() == expected.mode()
        && (metadata.mtime(), metadata.mtime_nsec()) == (expected.mtime(), expected.mtime_nsec())
        && (parked
            || (metadata.ctime(), metadata.ctime_nsec())
                == (expected.ctime(), expected.ctime_nsec()))
}

fn matches_after(path: &Path, entry: &Edit, parked: bool) -> Result<()> {
    let (actual, metadata) = text_file(path)?;
    let expected = entry.installed.as_ref().ok_or("缺少写入后的文件身份")?;
    if actual != entry.plan.output || !same_version(&metadata, expected, parked) {
        return Err("文件在编辑后已变更，记录不再匹配".into());
    }
    Ok(())
}

fn move_exclusive(dir: &File, from: &Path, to: &Path) -> Result<()> {
    let name = |p: &Path| -> Result<CString> {
        CString::new(p.file_name().ok_or("文件名为空")?.as_bytes()).map_err(|_| "文件名无效".into())
    };
    let left = name(from)?;
    let right = name(to)?;
    // Never use rename() over a destination that might have been recreated.
    let result = unsafe {
        libc::syscall(
            libc::SYS_renameat2,
            dir.as_raw_fd(),
            left.as_ptr(),
            dir.as_raw_fd(),
            right.as_ptr(),
            libc::RENAME_NOREPLACE,
        )
    };
    if result != 0 {
        return Err(format!("无法安全移动文件，{}", io::Error::last_os_error()));
    }
    Ok(())
}

fn undo(project: &Project, entry: &Edit) -> Result<Option<File>> {
    let plan = &entry.plan;
    if let Some(from) = &plan.from {
        if plan.to.as_ref() != Some(from) {
            absent(project, from)?;
        }
    }
    // Stage the original before touching the current file. The pinned parent and
    // temp file stay alive through publication, also for cross-directory moves.
    let restore = match (&plan.from, &plan.original) {
        (Some(from), Some((text, meta))) => {
            let dir = parent(project, from, false)?;
            let target = child(&dir, from)?;
            let mut temp = NamedTempFile::new_in(fd_path(&dir)).map_err(failure)?;
            temp.write_all(text.as_bytes()).map_err(failure)?;
            let mode = meta.mode() & 0o777;
            if temp.as_file().metadata().map_err(failure)?.mode() & 0o777 != mode {
                temp.as_file()
                    .set_permissions(Permissions::from_mode(mode))
                    .map_err(failure)?;
            }
            temp.as_file().sync_all().map_err(failure)?;
            Some((dir, target, temp))
        }
        _ => None,
    };
    let publish = || -> Result<Option<File>> {
        if let Some((_dir, target, temp)) = restore {
            let file = temp.persist_noclobber(target)
                .map_err(|e| failure(e.error))?;
            return Ok(Some(file));
        }
        Ok(None)
    };
    let Some(to) = &plan.to else {
        return publish();
    };
    let dir = parent(project, to, false)?;
    let current = child(&dir, to)?;
    matches_after(&current, entry, false)?;
    let name = format!(".hegimi-undo-{}", entry.id);
    let parked = fd_path(&dir).join(&name);
    move_exclusive(&dir, &current, &parked)?;
    // An external editor may have raced our first check. Inspect the exact inode
    // we moved aside and refuse to overwrite any new entry at the original path.
    let restored = match matches_after(&parked, entry, true).and_then(|_| publish()) {
        Ok(file) => file,
        Err(reason) => {
            if let Err(recovery) = move_exclusive(&dir, &parked, &current) {
                return Err(format!(
                    "{reason}，{recovery}，文件保留在 {}",
                    to.with_file_name(name).display()
                ));
            }
            return Err(reason);
        }
    };
    matches_after(&parked, entry, true)
        .and_then(|_| fs::remove_file(&parked).map_err(failure))
        .map_err(|reason| {
            format!(
                "已撤销，保留冲突文件 {}，{reason}",
                to.with_file_name(name).display()
            )
        })?;
    Ok(restored)
}

fn predecessor<'a>(prior: &'a mut [Edit], item: &Edit) -> Option<&'a mut Edit> {
    let path = item.plan.from.as_ref()?;
    let (text, original) = item.plan.original.as_ref()?;
    // Never skip over an intervening write, delete or move at this path.
    let previous = prior.iter_mut().rev().find(|e| {
        !e.undone && e.root == item.root && e.root_id == item.root_id
            && (e.plan.to.as_ref() == Some(path) || e.plan.from.as_ref() == Some(path))
    })?;
    if previous.session == item.session
        && previous.plan.to.as_ref() == Some(path)
        && previous.plan.output == *text
        && same_version(previous.installed.as_ref()?, original, false)
    {
        Some(previous)
    } else {
        None
    }
}

pub(in super::super) fn review(project: &Project, args: &Value) -> Result<Value> {
    let mut history = HISTORY.lock().map_err(|_| "编辑记录不可用")?;
    let index = record_index(&history, args)?;
    let (prior, current) = history.make_contiguous().split_at_mut(index);
    let item = &mut current[0];
    if item.root != project.root
        || item.root_id != identity(&project.dir.metadata().map_err(failure)?)
    {
        return Err("项目目录已更换".into());
    }
    if args["undo"].as_bool() == Some(true) {
        if item.undone {
            return Err("此编辑已撤销".into());
        }
        let restored = undo(project, item)?;
        item.undone = true;
        if let (Some(file), Some(previous)) = (restored, predecessor(prior, item)) {
            // Use the descriptor returned by publication, not a potentially replaced path.
            previous.installed = Some(file.metadata().map_err(failure)?);
        }
    }
    let (_, _, diff) = difference(&item.plan, true);
    Ok(json!({"ok":true,"diff":diff,"error":"","undone":item.undone}))
}

// Unified ranges compare the actual stored bytes, including line endings.
// Myers shortest edit path, bounding the trace for whole-file replacements.
struct Lines<'a> {
    text: &'a str,
    ends: Vec<u32>,
}

impl<'a> Lines<'a> {
    fn new(text: &'a str) -> Self {
        let mut ends = vec![0];
        let bytes = text.as_bytes();
        for (i, &b) in bytes.iter().enumerate() {
            if b == b'\n'
                || (b == b'\r' && bytes.get(i + 1) != Some(&b'\n'))
                || i + 1 == bytes.len()
            {
                ends.push((i + 1) as u32);
            }
        }
        Self { text, ends }
    }
    fn len(&self) -> usize {
        self.ends.len() - 1
    }
    fn line(&self, n: usize) -> &str {
        &self.text[self.ends[n] as usize..self.ends[n + 1] as usize]
    }
}

type Range = (usize, usize, usize, usize);

fn ranges(a: &Lines<'_>, b: &Lines<'_>) -> Vec<Range> {
    let (mut n, mut m) = (a.len(), b.len());
    let mut base = 0;
    while base < n.min(m) && a.line(base) == b.line(base) {
        base += 1;
    }
    while base < n.min(m) && a.line(n - 1) == b.line(m - 1) {
        n -= 1;
        m -= 1;
    }
    if n == base && m == base {
        return Vec::new();
    }
    if n == base || m == base {
        return vec![(base, n, base, m)];
    }
    let mut trace: Vec<Vec<usize>> = vec![vec![base]];
    for d in 1..=(n + m - 2 * base).min(1536) {
        let prev = &trace[d - 1];
        let mut next = Vec::with_capacity(d + 1);
        for k in 0..=d {
            let insert = k == 0 || (k < d && prev[k] > prev[k - 1]);
            let mut x = if insert { prev[k] } else { prev[k - 1] + 1 };
            let mut y = x + d - 2 * k;
            while x < n && y < m && a.line(x) == b.line(y) {
                x += 1;
                y += 1;
            }
            next.push(x);
            if x != n || y != m {
                continue;
            }
            let mut result: Vec<Range> = Vec::new();
            let mut col = k;
            for depth in (1..=d).rev() {
                let row = &trace[depth - 1];
                let add = col == 0 || (col < depth && row[col] > row[col - 1]);
                if !add {
                    col -= 1;
                }
                let left = row[col];
                let right = left + depth - 1 - 2 * col;
                let end = (left + usize::from(!add), right + usize::from(add));
                if let Some(last) = result.last_mut() {
                    if end == (last.0, last.2) {
                        last.0 = left;
                        last.2 = right;
                        continue;
                    }
                }
                result.push((left, end.0, right, end.1));
            }
            result.reverse();
            return result;
        }
        trace.push(next);
    }
    // The remaining middle is a single replacement. Never silently drop edits.
    vec![(base, n, base, m)]
}

fn difference(plan: &Plan, render: bool) -> (usize, usize, String) {
    let old = Lines::new(plan.original.as_ref().map_or("", |(s, _)| s.as_str()));
    let new = Lines::new(&plan.output);
    let mut diff = String::new();
    if render {
        let label = |path: &Option<PathBuf>| {
            path.as_ref().map_or_else(
                || "/dev/null".to_owned(),
                |p| {
                    p.display()
                        .to_string()
                        .replace('\n', "\\n")
                        .replace('\r', "\\r")
                },
            )
        };
        diff = format!("--- {}\n+++ {}\n", label(&plan.from), label(&plan.to));
    }
    let (mut added, mut removed) = (0, 0);
    for (i, j, k, l) in ranges(&old, &new) {
        added += l - k;
        removed += j - i;
        if !render {
            continue;
        }
        let left = i + usize::from(j > i);
        let right = k + usize::from(l > k);
        diff.push_str(&format!("@@ -{left},{} +{right},{} @@\n", j - i, l - k));
        for (prefix, lines, span) in [('-', &old, i..j), ('+', &new, k..l)] {
            for index in span {
                let value = lines.line(index);
                diff.push(prefix);
                diff.push_str(value);
                if !value.ends_with(['\n', '\r']) {
                    diff.push_str("\n\\ No newline at end of file\n");
                }
            }
        }
    }
    (added, removed, diff)
}
