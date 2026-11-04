use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::Serialize;
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Component, Path, PathBuf};
use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

#[derive(Serialize)]
struct Entry {
    name: String,
    directory: bool,
    size: u64,
}

type ArchiveResult<T> = Result<T, String>;
type Progress<'a> = dyn FnMut(u64, u64) -> bool + 'a;

// The file must close before TempPath tries to unlink on every error path.
struct PendingFile {
    file: File,
    path: tempfile::TempPath,
}

impl PendingFile {
    fn new_in(directory: &Path) -> std::io::Result<Self> {
        let (file, path) = tempfile::NamedTempFile::new_in(directory)?.into_parts();
        Ok(Self { file, path })
    }

    fn persist_noclobber(self, target: &Path) -> std::io::Result<()> {
        let Self { file, path } = self;
        drop(file);
        path.persist_noclobber(target).map_err(|error| error.error)
    }
}

fn error(error: impl std::fmt::Display) -> String {
    error.to_string()
}

fn checked_progress(progress: &mut Progress<'_>, done: u64, total: u64) -> ArchiveResult<()> {
    if progress(done, total) {
        Ok(())
    } else {
        Err("操作已取消".into())
    }
}

fn copy_progress(
    reader: &mut impl Read,
    writer: &mut impl Write,
    done: &mut u64,
    total: u64,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    let mut buffer = [0u8; 65536];
    loop {
        let count = reader.read(&mut buffer).map_err(error)?;
        if count == 0 {
            break;
        }
        writer.write_all(&buffer[..count]).map_err(error)?;
        *done = done.saturating_add(count as u64);
        checked_progress(progress, *done, total)?;
    }
    Ok(())
}

fn collect(
    source: &Path,
    name: String,
    entries: &mut Vec<(PathBuf, String, bool, u64)>,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    checked_progress(progress, 0, 0)?;
    let metadata = fs::symlink_metadata(source).map_err(error)?;
    if metadata.file_type().is_symlink() {
        return Err(format!("不支持符号链接：{}", source.display()));
    }
    if !metadata.is_file() && !metadata.is_dir() {
        return Err(format!("不支持此文件类型：{}", source.display()));
    }
    let directory = metadata.is_dir();
    entries.push((source.to_owned(), name.clone(), directory, metadata.len()));
    if directory {
        let mut children = Vec::new();
        for child in fs::read_dir(source).map_err(error)? {
            checked_progress(progress, 0, 0)?;
            children.push(child.map_err(error)?);
        }
        children.sort_by_key(|item| item.file_name());
        for child in children {
            let child_name = child
                .file_name()
                .into_string()
                .map_err(|_| "文件名不是有效的 UTF-8".to_owned())?;
            if child_name.contains('\\') {
                return Err("文件名不能包含反斜杠".into());
            }
            collect(
                &child.path(),
                format!("{name}/{child_name}"),
                entries,
                progress,
            )?;
        }
    }
    Ok(())
}

fn create(
    sources: &[PathBuf],
    destination: &Path,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    if sources.is_empty() {
        return Err("请选择要压缩的文件".into());
    }
    let parent = destination
        .parent()
        .ok_or("缺少目标目录")?
        .canonicalize()
        .map_err(error)?;
    let target = parent.join(destination.file_name().ok_or("缺少目标文件名")?);
    let mut entries = Vec::new();
    let mut roots = BTreeMap::new();
    for source in sources {
        checked_progress(progress, 0, 0)?;
        let canonical = source.canonicalize().map_err(error)?;
        if target == canonical || (canonical.is_dir() && target.starts_with(&canonical)) {
            return Err("压缩包不能位于待压缩的文件或文件夹内".into());
        }
        let name = source
            .file_name()
            .and_then(|name| name.to_str())
            .ok_or("文件名无效")?
            .to_owned();
        if name.contains('\\') || roots.insert(name.clone(), ()).is_some() {
            return Err("所选项目名称重复或无效".into());
        }
        collect(source, name, &mut entries, progress)?;
    }
    let total = entries
        .iter()
        .filter(|entry| !entry.2)
        .map(|entry| entry.3)
        .sum();
    checked_progress(progress, 0, total)?;
    let mut pending = PendingFile::new_in(&parent).map_err(error)?;
    {
        let mut writer = ZipWriter::new(&mut pending.file);
        let options =
            SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        let mut done = 0;
        for (path, name, directory, _) in entries {
            checked_progress(progress, done, total)?;
            if directory {
                writer
                    .add_directory(format!("{name}/"), options)
                    .map_err(error)?;
            } else {
                writer.start_file(name, options).map_err(error)?;
                copy_progress(
                    &mut File::open(path).map_err(error)?,
                    &mut writer,
                    &mut done,
                    total,
                    progress,
                )?;
            }
        }
        writer.finish().map_err(error)?;
    }
    checked_progress(progress, total, total)?;
    pending
        .persist_noclobber(&target)
        .map_err(|e| format!("无法创建 ZIP（目标可能已存在）：{e}"))?;
    Ok(())
}

fn safe_name(name: &str, enclosed: Option<PathBuf>) -> ArchiveResult<PathBuf> {
    if name.contains('\\') || name.starts_with('/') {
        return Err(format!("ZIP 包含无效路径：{name}"));
    }
    let path = enclosed.ok_or_else(|| format!("ZIP 包含无效路径：{name}"))?;
    if path.as_os_str().is_empty()
        || path
            .components()
            .any(|part| !matches!(part, Component::Normal(_)))
    {
        return Err(format!("ZIP 包含无效路径：{name}"));
    }
    Ok(path)
}

fn open_archive(path: &Path) -> ArchiveResult<ZipArchive<File>> {
    ZipArchive::new(File::open(path).map_err(error)?).map_err(error)
}

fn list(path: &Path, progress: &mut Progress<'_>) -> ArchiveResult<Vec<Entry>> {
    let mut archive = open_archive(path)?;
    let mut entries = Vec::new();
    for index in 0..archive.len() {
        checked_progress(progress, 0, 0)?;
        let item = archive.by_index(index).map_err(error)?;
        safe_name(item.name(), item.enclosed_name())?;
        if item
            .unix_mode()
            .is_some_and(|mode| mode & 0o170000 == 0o120000)
        {
            return Err("ZIP 包含符号链接".into());
        }
        entries.push(Entry {
            name: item.name().to_owned(),
            directory: item.is_dir(),
            size: item.size(),
        });
    }
    Ok(entries)
}

fn check_path(root: &Path, relative: &Path, directory: bool) -> ArchiveResult<()> {
    let mut current = root.to_path_buf();
    let count = relative.components().count();
    for (index, component) in relative.components().enumerate() {
        current.push(component.as_os_str());
        match fs::symlink_metadata(&current) {
            Ok(metadata) => {
                if metadata.file_type().is_symlink()
                    || !metadata.is_dir()
                    || (index + 1 == count && !directory)
                {
                    return Err(format!("目标已存在或不可安全访问：{}", current.display()));
                }
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
            Err(e) => return Err(error(e)),
        }
    }
    Ok(())
}

fn ensure_directories(root: &Path, relative: &Path) -> ArchiveResult<()> {
    let mut path = root.to_path_buf();
    for part in relative.components() {
        path.push(part.as_os_str());
        match fs::create_dir(&path) {
            Ok(()) => (),
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                let metadata = fs::symlink_metadata(&path).map_err(error)?;
                if metadata.file_type().is_symlink() || !metadata.is_dir() {
                    return Err(format!("目标目录不可安全访问：{}", path.display()));
                }
            }
            Err(e) => return Err(error(e)),
        }
    }
    Ok(())
}

fn extract(
    path: &Path,
    destination: &Path,
    selected: Option<&str>,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    checked_progress(progress, 0, 0)?;
    let root = destination.canonicalize().map_err(error)?;
    if !root.is_dir() {
        return Err("解压目标不是目录".into());
    }
    let mut archive = open_archive(path)?;
    let mut work = Vec::new();
    let mut names = BTreeMap::<PathBuf, bool>::new();
    let mut total = 0u64;
    for index in 0..archive.len() {
        checked_progress(progress, 0, 0)?;
        let item = archive.by_index(index).map_err(error)?;
        let relative = safe_name(item.name(), item.enclosed_name())?;
        if item
            .unix_mode()
            .is_some_and(|mode| mode & 0o170000 == 0o120000)
        {
            return Err("ZIP 包含符号链接".into());
        }
        if selected.is_some_and(|name| name != item.name()) {
            continue;
        }
        let directory = item.is_dir();
        if names.insert(relative.clone(), directory).is_some() {
            return Err(format!("ZIP 包含重复路径：{}", relative.display()));
        }
        check_path(&root, &relative, directory)?;
        if !directory {
            total = total.saturating_add(item.size());
        }
        work.push((index, relative, directory));
    }
    if selected.is_some() && work.is_empty() {
        return Err("ZIP 中找不到所选文件".into());
    }
    for (path, _) in &names {
        for ancestor in path
            .ancestors()
            .skip(1)
            .filter(|part| !part.as_os_str().is_empty())
        {
            if names.get(ancestor) == Some(&false) {
                return Err("ZIP 中的文件与目录路径冲突".into());
            }
        }
    }
    checked_progress(progress, 0, total)?;
    let mut done = 0;
    for (index, relative, directory) in work {
        checked_progress(progress, done, total)?;
        if directory {
            ensure_directories(&root, &relative)?;
            continue;
        }
        let parent = relative.parent().unwrap_or_else(|| Path::new(""));
        ensure_directories(&root, parent)?;
        check_path(&root, &relative, false)?;
        let target = root.join(&relative);
        let mut pending = PendingFile::new_in(&root.join(parent)).map_err(error)?;
        let mut item = archive.by_index(index).map_err(error)?;
        copy_progress(&mut item, &mut pending.file, &mut done, total, progress)
            .map_err(|e| format!("{e}；已完成的解压文件会保留"))?;
        checked_progress(progress, done, total)?;
        pending
            .persist_noclobber(&target)
            .map_err(|e| format!("无法写入目标（可能已存在）：{e}；已完成的解压文件会保留"))?;
    }
    Ok(())
}

fn command(request: &str, progress: &mut Progress<'_>) -> ArchiveResult<String> {
    let request: Value = serde_json::from_str(request).map_err(error)?;
    let field = |key: &str| {
        request
            .get(key)
            .and_then(Value::as_str)
            .ok_or_else(|| format!("缺少参数：{key}"))
    };
    match field("action")? {
        "list" => {
            checked_progress(progress, 0, 0)?;
            serde_json::to_string(
                &json!({"entries": list(Path::new(field("archive")?), progress)?}),
            )
            .map_err(error)
        }
        "create" => {
            let sources = request
                .get("sources")
                .and_then(Value::as_array)
                .ok_or("缺少压缩项目")?
                .iter()
                .map(|item| {
                    item.as_str()
                        .map(PathBuf::from)
                        .ok_or_else(|| "无效压缩项目".to_owned())
                })
                .collect::<ArchiveResult<Vec<_>>>()?;
            create(&sources, Path::new(field("destination")?), progress)?;
            Ok("{}".into())
        }
        "extract" => {
            extract(
                Path::new(field("archive")?),
                Path::new(field("destination")?),
                request.get("entry").and_then(Value::as_str),
                progress,
            )?;
            Ok("{}".into())
        }
        _ => Err("未知 ZIP 操作".into()),
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_archiveCommand(
    mut env: JNIEnv,
    _class: JClass,
    request: JString,
    listener: JObject,
) -> jstring {
    let request = crate::jni_string_arg(&mut env, &request, "archive request");
    let result = request.and_then(|request| {
        let mut progress = |done: u64, total: u64| {
            env.call_method(
                &listener,
                "onProgress",
                "(JJ)Z",
                &[
                    JValue::Long(done.min(i64::MAX as u64) as i64),
                    JValue::Long(total.min(i64::MAX as u64) as i64),
                ],
            )
            .and_then(|value| value.z())
            .unwrap_or(false)
        };
        command(&request, &mut progress)
    });
    crate::jni_command_result(&mut env, result, "archive command")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn scan_fixture(root: &Path) -> PathBuf {
        let source = root.join("folder");
        std::fs::create_dir(&source).unwrap();
        for index in 0..3 {
            std::fs::write(source.join(format!("{index}.txt")), b"data").unwrap();
        }
        source
    }

    #[test]
    fn test_scan_cancel_create() {
        let temp = tempfile::tempdir().unwrap();
        let source = scan_fixture(temp.path());
        let archive = temp.path().join("archive.zip");
        let mut scans = 0;
        let result = create(&[source], &archive, &mut |_, total| {
            if total == 0 {
                scans += 1;
                scans < 3
            } else {
                true
            }
        });
        assert!(result.is_err());
        assert!(!archive.exists());
    }

    #[test]
    fn test_scan_cancel_list() {
        let temp = tempfile::tempdir().unwrap();
        let source = scan_fixture(temp.path());
        let archive = temp.path().join("archive.zip");
        create(&[source], &archive, &mut |_, _| true).unwrap();
        let request = json!({"action": "list", "archive": archive.to_str().unwrap()});
        let mut scans = 0;
        assert!(command(&request.to_string(), &mut |_, _| {
            scans += 1;
            scans < 2
        })
        .is_err());
    }

    #[test]
    fn test_scan_cancel_extract() {
        let temp = tempfile::tempdir().unwrap();
        let source = scan_fixture(temp.path());
        let archive = temp.path().join("archive.zip");
        create(&[source], &archive, &mut |_, _| true).unwrap();
        let output = temp.path().join("output");
        std::fs::create_dir(&output).unwrap();
        let mut scans = 0;
        assert!(extract(&archive, &output, None, &mut |_, total| {
            if total == 0 {
                scans += 1;
                scans < 3
            } else {
                true
            }
        })
        .is_err());
        assert_eq!(std::fs::read_dir(output).unwrap().count(), 0);
    }

    #[test]
    fn test_extract_cancel_keeps_completed_files() {
        let temp = tempfile::tempdir().unwrap();
        let source = scan_fixture(temp.path());
        let archive = temp.path().join("archive.zip");
        create(&[source], &archive, &mut |_, _| true).unwrap();
        let output = temp.path().join("output");
        std::fs::create_dir(&output).unwrap();
        assert!(extract(&archive, &output, None, &mut |done, total| {
            total == 0 || done <= 4
        })
        .is_err());
        assert_eq!(std::fs::read(output.join("folder/0.txt")).unwrap(), b"data");
        assert!(!output.join("folder/1.txt").exists());
        assert_eq!(std::fs::read_dir(output.join("folder")).unwrap().count(), 1);
    }

    #[test]
    fn test_create_cancel_removes_partial_temp() {
        let temp = tempfile::tempdir().unwrap();
        let source = scan_fixture(temp.path());
        let archive = temp.path().join("archive.zip");
        assert!(create(&[source], &archive, &mut |done, total| {
            total == 0 || done == 0
        })
        .is_err());
        assert!(!archive.exists());
        assert_eq!(std::fs::read_dir(temp.path()).unwrap().count(), 1);
    }

    #[test]
    fn test_zip_round_trip_and_existing_destination() {
        let temp = tempfile::tempdir().unwrap();
        let source = temp.path().join("folder");
        std::fs::create_dir(&source).unwrap();
        std::fs::write(source.join("hello.txt"), b"hello").unwrap();
        let archive = temp.path().join("archive.zip");
        create(&[source], &archive, &mut |_, _| true).unwrap();
        let entries = list(&archive, &mut |_, _| true).unwrap();
        assert!(entries.iter().any(|entry| entry.name == "folder/hello.txt"));
        let output = temp.path().join("output");
        std::fs::create_dir(&output).unwrap();
        extract(&archive, &output, None, &mut |_, _| true).unwrap();
        assert_eq!(
            std::fs::read(output.join("folder/hello.txt")).unwrap(),
            b"hello"
        );
        assert!(extract(&archive, &output, None, &mut |_, _| true).is_err());
    }

    #[test]
    fn test_zip_rejects_parent_traversal_and_cancellation() {
        let temp = tempfile::tempdir().unwrap();
        let archive = temp.path().join("unsafe.zip");
        let mut writer = zip::ZipWriter::new(std::fs::File::create(&archive).unwrap());
        writer
            .start_file("../outside.txt", zip::write::SimpleFileOptions::default())
            .unwrap();
        writer.write_all(b"unsafe").unwrap();
        writer.finish().unwrap();
        let output = temp.path().join("output");
        std::fs::create_dir(&output).unwrap();
        assert!(extract(&archive, &output, None, &mut |_, _| true).is_err());
        assert!(!temp.path().join("outside.txt").exists());
        let source = temp.path().join("source.txt");
        std::fs::write(&source, b"data").unwrap();
        let cancelled = temp.path().join("cancelled.zip");
        assert!(create(&[source], &cancelled, &mut |_, _| false).is_err());
        assert!(!cancelled.exists());
    }
}
