use bzip2::read::MultiBzDecoder;
use flate2::read::MultiGzDecoder;
use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::jstring;
use jni::JNIEnv;
use lzma_rust2::XzReader;
use serde::Serialize;
use serde_json::Value;
use sevenz_rust2::{
    Archive as SevenZArchive, BlockDecoder as SevenZBlockDecoder, Error as SevenZError, Password,
};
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

#[derive(Serialize)]
struct Listing {
    entries: Vec<Entry>,
    #[serde(skip_serializing_if = "is_false")]
    encrypted: bool,
    #[serde(skip_serializing_if = "is_false")]
    solid: bool,
}

fn is_false(value: &bool) -> bool {
    !*value
}

impl Listing {
    fn new(entries: Vec<Entry>) -> Self {
        Self {
            entries,
            encrypted: false,
            solid: false,
        }
    }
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
        match path.persist_noclobber(target) {
            Ok(()) => Ok(()),
            #[cfg(target_os = "android")]
            Err(error) if error.error.kind() == std::io::ErrorKind::PermissionDenied => {
                // Android 15 shared-storage FUSE rejects RENAME_NOREPLACE and hard links.
                let mut source = File::open(&error.path)?;
                let mut destination = fs::OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .open(target)?;
                let result = std::io::copy(&mut source, &mut destination);
                drop(destination);
                if let Err(error) = result {
                    let _ = fs::remove_file(target);
                    return Err(error);
                }
                Ok(())
            }
            Err(error) => Err(error.error),
        }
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
    reader: &mut (impl Read + ?Sized),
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

struct ArchiveInput<'a, 'p> {
    file: File,
    done: &'a mut u64,
    total: u64,
    progress: &'a mut Progress<'p>,
}

impl Read for ArchiveInput<'_, '_> {
    fn read(&mut self, buffer: &mut [u8]) -> std::io::Result<usize> {
        let bytes = self.file.read(buffer)?;
        *self.done += bytes as u64;
        if !(self.progress)(*self.done, self.total) {
            return Err(std::io::Error::other("操作已取消"));
        }
        Ok(bytes)
    }
}

fn write_tar<W: Write>(
    output: W,
    entries: &[(PathBuf, String, bool, u64)],
    total: u64,
    progress: &mut Progress<'_>,
) -> ArchiveResult<W> {
    let mut tar = tar::Builder::new(output);
    let mut done = 0;
    for (path, name, directory, size) in entries {
        checked_progress(progress, done, total)?;
        if *directory {
            tar.append_dir(name, path).map_err(error)?;
        } else {
            let file = File::open(path).map_err(error)?;
            let mut header = tar::Header::new_gnu();
            header.set_metadata(&file.metadata().map_err(error)?);
            header.set_size(*size);
            let input = ArchiveInput { file, done: &mut done, total, progress };
            let before = *input.done;
            tar.append_data(&mut header, name, input.take(*size)).map_err(error)?;
            if done - before != *size {
                return Err(format!("读取时文件长度发生变化：{name}"));
            }
        }
    }
    tar.into_inner().map_err(error)
}

fn create(
    sources: &[PathBuf],
    destination: &Path,
    level: u32,
    password: &str,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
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
    match format(&target)? {
        Format::Stream(_) if !password.is_empty() => {
            return Err("仅 ZIP 和 7z 支持密码加密".into());
        }
        Format::Stream(StreamFormat::Tar(Some(Compression::Bzip2))) => {
            let encoder = bzip2::write::BzEncoder::new(
                &mut pending.file,
                bzip2::Compression::new(level.max(1)),
            );
            write_tar(encoder, &entries, total, progress)?.finish().map_err(error)?;
        }
        Format::Stream(StreamFormat::Tar(Some(Compression::Xz))) => {
            let mut options = lzma_rust2::XzOptions::with_preset(level);
            // Limit the encoder dictionary on mobile devices.
            options.lzma_options.dict_size = options.lzma_options.dict_size.min(16 << 20);
            let encoder = lzma_rust2::XzWriter::new(&mut pending.file, options).map_err(error)?;
            write_tar(encoder, &entries, total, progress)?.finish().map_err(error)?;
        }
        Format::SevenZ => {
            use sevenz_rust2::encoder_options::{AesEncoderOptions, Lzma2Options};
            use sevenz_rust2::{ArchiveEntry, ArchiveWriter};
            reject_sevenz_volume(&target)?;
            let mut writer = ArchiveWriter::new(&mut pending.file).map_err(error)?;
            let methods = || {
                let mut options = Lzma2Options::from_level(level);
                if level > 7 {
                    options.set_dictionary_size(16 << 20);
                }
                let mut methods = Vec::new();
                if !password.is_empty() {
                    methods.push(AesEncoderOptions::new(Password::from(password)).into());
                }
                methods.push(options.into());
                methods
            };
            let mut done = 0;
            for (path, name, directory, _) in entries {
                checked_progress(progress, done, total)?;
                if directory {
                    writer.push_archive_entry(ArchiveEntry::new_directory(&name), None::<File>)
                        .map_err(error)?;
                } else {
                    let input = ArchiveInput {
                        file: File::open(path).map_err(error)?,
                        done: &mut done,
                        total,
                        progress,
                    };
                    writer.set_content_methods(methods());
                    writer.push_archive_entry(ArchiveEntry::new_file(&name), Some(input))
                        .map_err(error)?;
                }
            }
            // Generate independent salt and IV for the encrypted header.
            writer.set_content_methods(methods());
            writer.finish().map_err(error)?;
        }
        Format::Stream(StreamFormat::Tar(None)) => {
            write_tar(&mut pending.file, &entries, total, progress)?;
        }
        Format::Stream(StreamFormat::Tar(Some(Compression::Gzip))) => {
            let encoder = flate2::write::GzEncoder::new(&mut pending.file, flate2::Compression::new(level));
            write_tar(encoder, &entries, total, progress)?.finish().map_err(error)?;
        }
        Format::Zip => {
            let mut writer = ZipWriter::new(&mut pending.file);
            let options = if level == 0 {
                SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored)
            } else {
                SimpleFileOptions::default()
                    .compression_method(zip::CompressionMethod::Deflated)
                    .compression_level(Some(i64::from(level)))
            };
            let mut done = 0;
            for (path, name, directory, _) in entries {
                checked_progress(progress, done, total)?;
                if directory {
                    writer
                        .add_directory(format!("{name}/"), options)
                        .map_err(error)?;
                } else {
                    let file_options = if password.is_empty() {
                        options
                    } else {
                        options.with_aes_encryption(zip::AesMode::Aes256, password)
                    };
                    writer.start_file(name, file_options).map_err(error)?;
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
        _ => return Err("仅支持创建 ZIP、7z、TAR、TAR.GZ、TAR.BZ2 和 TAR.XZ".into()),
    }
    checked_progress(progress, total, total)?;
    pending
        .persist_noclobber(&target)
        .map_err(|e| format!("无法创建压缩包（目标可能已存在）：{e}"))?;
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

fn list_zip(path: &Path, progress: &mut Progress<'_>) -> ArchiveResult<Listing> {
    let mut encrypted = false;
    let mut archive = open_archive(path)?;
    let mut entries = Vec::new();
    for index in 0..archive.len() {
        checked_progress(progress, 0, 0)?;
        let item = archive.by_index_raw(index).map_err(error)?;
        encrypted |= item.encrypted();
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
    Ok(Listing { entries, encrypted, solid: false })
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

fn extract_zip(
    path: &Path,
    password: &str,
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
        let item = archive.by_index_raw(index).map_err(error)?;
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
        if item.encrypted() && password.is_empty() {
            return Err("压缩包已加密，需要密码".into());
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
        let mut item = archive.by_index_decrypt(index, password.as_bytes()).map_err(|e| {
            match e {
                zip::result::ZipError::InvalidPassword => "密码错误或加密数据已损坏".to_owned(),
                other => error(other),
            }
        })?;
        copy_progress(&mut item, &mut pending.file, &mut done, total, progress)
            .map_err(|e| format!("{e}；已完成的解压文件会保留"))?;
        checked_progress(progress, done, total)?;
        pending
            .persist_noclobber(&target)
            .map_err(|e| format!("无法写入目标（可能已存在）：{e}；已完成的解压文件会保留"))?;
    }
    Ok(())
}

fn sevenz_error(error: SevenZError) -> String {
    use SevenZError::*;
    match error {
        PasswordRequired => "压缩包已加密，需要密码".into(),
        MaybeBadPassword(_) => "密码错误或加密数据已损坏".into(),
        BadSignature(_) => "不是有效的 7z 压缩包".into(),
        UnsupportedVersion { major, minor } => {
            format!("不支持的 7z 版本：{major}.{minor}")
        }
        UnsupportedCompressionMethod(method) => {
            format!("7z 使用了暂不支持的压缩算法：{method}")
        }
        Unsupported(message) => format!("7z 暂不支持：{message}"),
        ChecksumVerificationFailed => "7z 数据校验失败，压缩包可能已损坏".into(),
        NextHeaderCrcMismatch => "7z 目录头校验失败，压缩包可能已损坏".into(),
        ExternalUnsupported => "7z 使用了外部数据头，内置暂不支持".into(),
        FileNotFound => "7z 中找不到所选文件".into(),
        MaxMemLimited { .. } => "7z 所需内存超出限制".into(),
        Io(cause, _) if cause.kind() == std::io::ErrorKind::UnexpectedEof => {
            "7z 数据不完整，可能为分卷压缩包或文件已损坏；内置暂不支持分卷".into()
        }
        Io(cause, _) => format!("读取 7z 失败：{cause}"),
        FileOpen(cause, path) => format!("无法打开 7z：{path}（{cause}）"),
        Other(message) if message.contains("next header offset out of range") => {
            "7z 数据不完整，可能为分卷压缩包或文件已损坏；内置暂不支持分卷".into()
        }
        Other(message) => message.into_owned(),
        _ => format!("7z 读取失败：{error}"),
    }
}

fn sevenz_other(message: String) -> SevenZError {
    SevenZError::Other(message.into())
}

fn sevenz_volume_suffix(name: &str) -> Option<&str> {
    let index = name.rfind(".7z.")?;
    let suffix = &name[index + 4..];
    (suffix.len() == 3 && suffix.bytes().all(|byte| byte.is_ascii_digit())).then_some(suffix)
}

fn reject_sevenz_volume(path: &Path) -> ArchiveResult<()> {
    let name = path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or_default()
        .to_ascii_lowercase();
    if let Some(volume) = sevenz_volume_suffix(&name) {
        return Err(format!(
            "检测到 7z 分卷压缩包（.7z.{volume}），内置暂不支持分卷；请先合并分卷或交给系统解压应用"
        ));
    }
    Ok(())
}

fn sevenz_symlink(item: &sevenz_rust2::ArchiveEntry) -> bool {
    item.has_windows_attributes
        && (item.windows_attributes >> 16) & 0o170000 == 0o120000
}

/// 7z 目录头与解压字典/模型的单项内存上限，避免 32 位或低内存设备 OOM。
const SEVENZ_MEMORY_LIMIT_KB: usize = 256 * 1024;

struct SevenZSource {
    file: File,
    archive: SevenZArchive,
    password: Password,
}

fn open_sevenz(path: &Path, password: &str) -> ArchiveResult<SevenZSource> {
    let mut file = File::open(path).map_err(error)?;
    let password = Password::from(password);
    let archive = SevenZArchive::read_with_memory_limit(
        &mut file,
        &password,
        SEVENZ_MEMORY_LIMIT_KB,
    )
    .map_err(sevenz_error)?;
    Ok(SevenZSource {
        file,
        archive,
        password,
    })
}

fn write_sevenz_entry(
    root: &Path,
    relative: &Path,
    data: &mut dyn Read,
    done: &mut u64,
    total: u64,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    let parent = relative.parent().unwrap_or_else(|| Path::new(""));
    ensure_directories(root, parent)?;
    check_path(root, relative, false)?;
    let mut pending = PendingFile::new_in(&root.join(parent)).map_err(error)?;
    copy_progress(data, &mut pending.file, &mut *done, total, &mut *progress)
        .map_err(|cause| format!("{cause}；已完成的解压文件会保留"))?;
    checked_progress(&mut *progress, *done, total)?;
    pending
        .persist_noclobber(&root.join(relative))
        .map_err(|cause| format!("无法写入目标（可能已存在）：{cause}；已完成的解压文件会保留"))
}

fn write_sevenz_stream_entry(
    item: &sevenz_rust2::ArchiveEntry,
    data: &mut dyn Read,
    names: &BTreeMap<PathBuf, bool>,
    root: &Path,
    done: &mut u64,
    total: u64,
    progress: &mut Progress<'_>,
) -> Result<bool, SevenZError> {
    checked_progress(&mut *progress, *done, total).map_err(sevenz_other)?;
    if !item.has_stream {
        return Ok(false);
    }
    let Some(relative) = tar_name(&item.name).map_err(sevenz_other)? else {
        return Ok(false);
    };
    let Some(directory) = names.get(&relative).copied() else {
        // A solid block must be decoded up to the selected entry; allow cancellation
        // while consuming preceding entries without counting them as output.
        let mut buffer = [0u8; 65536];
        while data
            .read(&mut buffer)
            .map_err(SevenZError::from)?
            != 0
        {
            checked_progress(&mut *progress, *done, total).map_err(sevenz_other)?;
        }
        return Ok(false);
    };
    if directory {
        ensure_directories(root, &relative).map_err(sevenz_other)?;
        return Ok(false);
    }
    write_sevenz_entry(root, &relative, data, &mut *done, total, &mut *progress)
        .map_err(sevenz_other)?;
    Ok(true)
}

fn list_sevenz(
    path: &Path,
    password: &str,
    progress: &mut Progress<'_>,
) -> ArchiveResult<(Vec<Entry>, bool, bool)> {
    reject_sevenz_volume(path)?;
    checked_progress(progress, 0, 0)?;
    let SevenZSource { archive, .. } = open_sevenz(path, password)?;
    let mut entries = Vec::with_capacity(archive.files.len());
    let mut encrypted = !password.is_empty();
    for (index, item) in archive.files.iter().enumerate() {
        checked_progress(progress, 0, 0)?;
        if item.is_anti_item {
            return Err("7z 包含删除标记条目，暂不支持".into());
        }
        if sevenz_symlink(item) {
            return Err("7z 包含符号链接".into());
        }
        let Some(relative) = tar_name(&item.name)? else {
            if item.is_directory {
                continue;
            }
            return Err("7z 包含空文件名".into());
        };
        let mut name = relative
            .to_str()
            .ok_or("7z 文件名不是有效的 UTF-8")?
            .replace('\\', "/");
        if item.is_directory {
            name.push('/');
        }
        encrypted |= archive.is_file_encrypted(index);
        entries.push(Entry {
            name,
            directory: item.is_directory,
            size: item.size,
        });
    }
    Ok((entries, encrypted, archive.is_solid))
}

fn extract_sevenz(
    path: &Path,
    destination: &Path,
    selected: Option<&str>,
    password: &str,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    reject_sevenz_volume(path)?;
    checked_progress(progress, 0, 0)?;
    let root = destination.canonicalize().map_err(error)?;
    if !root.is_dir() {
        return Err("解压目标不是目录".into());
    }
    let SevenZSource {
        mut file,
        archive,
        password,
    } = open_sevenz(path, password)?;
    let selected = selected.map(|name| name.trim_end_matches('/').to_owned());
    let mut names = BTreeMap::<PathBuf, bool>::new();
    let mut total = 0u64;
    let mut selected_index = None;
    for (index, item) in archive.files.iter().enumerate() {
        checked_progress(progress, 0, 0)?;
        if item.is_anti_item {
            return Err("7z 包含删除标记条目，暂不支持".into());
        }
        if sevenz_symlink(item) {
            return Err("7z 包含符号链接".into());
        }
        let Some(relative) = tar_name(&item.name)? else {
            if item.is_directory {
                continue;
            }
            return Err("7z 包含空文件名".into());
        };
        let name = relative
            .to_str()
            .ok_or("7z 文件名不是有效的 UTF-8")?
            .replace('\\', "/");
        if selected.as_deref().is_some_and(|selected| selected != name.as_str()) {
            continue;
        }
        if selected.is_some() {
            selected_index = Some(index);
        }
        if names.insert(relative.clone(), item.is_directory).is_some() {
            return Err(format!("7z 包含重复路径：{}", relative.display()));
        }
        check_path(&root, &relative, item.is_directory)?;
        if !item.is_directory {
            total = total.saturating_add(item.size);
        }
    }
    if selected.is_some() && names.is_empty() {
        return Err("7z 中找不到所选文件".into());
    }
    for name in names.keys() {
        for ancestor in name
            .ancestors()
            .skip(1)
            .filter(|part| !part.as_os_str().is_empty())
        {
            if names.get(ancestor) == Some(&false) {
                return Err("7z 中的文件与目录路径冲突".into());
            }
        }
    }
    checked_progress(progress, 0, total)?;
    let mut done = 0u64;
    if let Some(index) = selected_index {
        let item = &archive.files[index];
        let Some(relative) = tar_name(&item.name)? else {
            return Err("7z 包含空文件名".into());
        };
        if item.is_directory {
            ensure_directories(&root, &relative)?;
            return Ok(());
        }
        if !item.has_stream {
            let mut empty = std::io::empty();
            write_sevenz_entry(&root, &relative, &mut empty, &mut done, total, progress)?;
            return Ok(());
        }
    }
    let mut wrote_selected = false;
    let mut write_entry = |item: &sevenz_rust2::ArchiveEntry, data: &mut dyn Read| {
        let wrote = write_sevenz_stream_entry(
            item,
            data,
            &names,
            &root,
            &mut done,
            total,
            progress,
        )?;
        if wrote {
            wrote_selected = true;
            Ok(selected.is_none())
        } else {
            Ok(true)
        }
    };
    if let Some(index) = selected_index {
        let block_index = archive.stream_map.file_block_index[index].ok_or("7z 条目缺少数据块")?;
        SevenZBlockDecoder::new_with_memory_limit(
            1,
            SEVENZ_MEMORY_LIMIT_KB,
            block_index,
            &archive,
            &password,
            &mut file,
        )
        .for_each_entries(&mut write_entry)
        .map_err(sevenz_error)?;
        drop(write_entry);
        if !wrote_selected {
            return Err("7z 中找不到所选文件".into());
        }
        return Ok(());
    }
    for block_index in 0..archive.blocks.len() {
        SevenZBlockDecoder::new_with_memory_limit(
            1,
            SEVENZ_MEMORY_LIMIT_KB,
            block_index,
            &archive,
            &password,
            &mut file,
        )
        .for_each_entries(&mut write_entry)
        .map_err(sevenz_error)?;
    }
    drop(write_entry);
    for item in &archive.files {
        if item.has_stream {
            continue;
        }
        let Some(relative) = tar_name(&item.name)? else {
            if item.is_directory {
                continue;
            }
            return Err("7z 包含空文件名".into());
        };
        let Some(directory) = names.get(&relative).copied() else {
            continue;
        };
        if directory {
            ensure_directories(&root, &relative)?;
        } else {
            let mut empty = std::io::empty();
            write_sevenz_entry(&root, &relative, &mut empty, &mut done, total, progress)?;
        }
    }
    Ok(())
}

#[derive(Clone, Copy)]
enum Compression {
    Gzip,
    Bzip2,
    Xz,
}

impl Compression {
    fn suffix(self) -> &'static str {
        match self {
            Self::Gzip => ".gz",
            Self::Bzip2 => ".bz2",
            Self::Xz => ".xz",
        }
    }

    fn reader(self, file: File) -> Box<dyn Read> {
        match self {
            Self::Gzip => Box::new(MultiGzDecoder::new(file)),
            Self::Bzip2 => Box::new(MultiBzDecoder::new(file)),
            Self::Xz => Box::new(XzReader::new_mem_limit(
                file,
                true,
                XZ_MEMORY_LIMIT_KB,
            )),
        }
    }
}

/// XZ 每个块按字典和 LZMA2 解码器估算的上限；XzReader 在分配前检查。
const XZ_MEMORY_LIMIT_KB: u32 = 256 * 1024;

#[derive(Clone, Copy)]
enum StreamFormat {
    Tar(Option<Compression>),
    Single(Compression),
}

#[derive(Clone, Copy)]
enum Format {
    Zip,
    Stream(StreamFormat),
    SevenZ,
}

fn format(path: &Path) -> ArchiveResult<Format> {
    let name = path
        .file_name()
        .and_then(|name| name.to_str())
        .ok_or("文件名无效")?
        .to_ascii_lowercase();
    if name.ends_with(".tar.gz") || name.ends_with(".tgz") {
        Ok(Format::Stream(StreamFormat::Tar(Some(Compression::Gzip))))
    } else if name.ends_with(".tar.bz2") || name.ends_with(".tbz") || name.ends_with(".tbz2") {
        Ok(Format::Stream(StreamFormat::Tar(Some(Compression::Bzip2))))
    } else if name.ends_with(".tar.xz") || name.ends_with(".txz") {
        Ok(Format::Stream(StreamFormat::Tar(Some(Compression::Xz))))
    } else if name.ends_with(".tar") {
        Ok(Format::Stream(StreamFormat::Tar(None)))
    } else if name.ends_with(".gz") {
        Ok(Format::Stream(StreamFormat::Single(Compression::Gzip)))
    } else if name.ends_with(".bz2") {
        Ok(Format::Stream(StreamFormat::Single(Compression::Bzip2)))
    } else if name.ends_with(".xz") {
        Ok(Format::Stream(StreamFormat::Single(Compression::Xz)))
    } else if name.ends_with(".7z") || sevenz_volume_suffix(&name).is_some() {
        Ok(Format::SevenZ)
    } else if [".zip", ".zipx", ".jar", ".war", ".cbz"]
        .iter()
        .any(|suffix| name.ends_with(suffix))
    {
        Ok(Format::Zip)
    } else {
        Err("不支持此压缩格式".into())
    }
}

fn tar_reader(path: &Path, compression: Option<Compression>) -> ArchiveResult<Box<dyn Read>> {
    let file = File::open(path).map_err(error)?;
    Ok(match compression {
        Some(compression) => compression.reader(file),
        None => Box::new(file),
    })
}

// TAR writers commonly prepend './'; normalize it but reject all parent traversal.
fn tar_name(name: &str) -> ArchiveResult<Option<PathBuf>> {
    if name.starts_with('/') || name.contains('\\') {
        return Err(format!("压缩包包含无效路径：{name}"));
    }
    let mut result = PathBuf::new();
    for part in name.split('/') {
        match part {
            "" | "." => (),
            ".." => return Err(format!("压缩包包含无效路径：{name}")),
            _ => {
                if !matches!(
                    Path::new(part).components().next(),
                    Some(Component::Normal(_))
                ) {
                    return Err(format!("压缩包包含无效路径：{name}"));
                }
                result.push(part);
            }
        }
    }
    if result.as_os_str().is_empty() {
        Ok(None)
    } else {
        Ok(Some(result))
    }
}

fn tar_entries(
    path: &Path,
    compression: Option<Compression>,
    progress: &mut Progress<'_>,
) -> ArchiveResult<Vec<Entry>> {
    let mut archive = tar::Archive::new(tar_reader(path, compression)?);
    let mut result = Vec::new();
    for item in archive.entries().map_err(error)? {
        checked_progress(progress, 0, 0)?;
        let item = item.map_err(error)?;
        let kind = item.header().entry_type();
        if !kind.is_file() && !kind.is_dir() {
            return Err("TAR 包含链接或不支持的文件类型".into());
        }
        let raw = item.path_bytes();
        let raw = std::str::from_utf8(&raw).map_err(error)?;
        let Some(relative) = tar_name(raw)? else {
            if kind.is_dir() {
                continue;
            }
            return Err("TAR 包含空文件名".into());
        };
        let mut name = relative
            .to_str()
            .ok_or("TAR 文件名不是有效的 UTF-8")?
            .replace('\\', "/");
        if kind.is_dir() {
            name.push('/');
        }
        result.push(Entry {
            name,
            directory: kind.is_dir(),
            size: item.size(),
        });
    }
    if compression.is_some() {
        let mut reader = archive.into_inner();
        copy_progress(&mut reader, &mut std::io::sink(), &mut 0, 0, progress)?;
    }
    Ok(result)
}

fn single_stream_name(path: &Path, compression: Compression) -> ArchiveResult<String> {
    let name = path
        .file_name()
        .and_then(|name| name.to_str())
        .ok_or("文件名无效")?;
    let name = name
        .get(..name.len().saturating_sub(compression.suffix().len()))
        .ok_or("文件名无效")?;
    if name.is_empty() || name == "." || name == ".." || name.contains('\\') {
        return Err("压缩流文件名无效".into());
    }
    Ok(name.to_owned())
}

fn list_single_stream(
    path: &Path,
    compression: Compression,
    progress: &mut Progress<'_>,
) -> ArchiveResult<Vec<Entry>> {
    checked_progress(progress, 0, 0)?;
    let mut reader = compression.reader(File::open(path).map_err(error)?);
    let mut size = 0;
    copy_progress(&mut reader, &mut std::io::sink(), &mut size, 0, progress)?;
    Ok(vec![Entry {
        name: single_stream_name(path, compression)?,
        directory: false,
        size,
    }])
}

fn list(
    path: &Path,
    password: &str,
    progress: &mut Progress<'_>,
) -> ArchiveResult<Listing> {
    match format(path)? {
        Format::Zip => list_zip(path, progress),
        Format::Stream(StreamFormat::Tar(compression)) => {
            Ok(Listing::new(tar_entries(path, compression, progress)?))
        }
        Format::Stream(StreamFormat::Single(compression)) => {
            Ok(Listing::new(list_single_stream(path, compression, progress)?))
        }
        Format::SevenZ => {
            let (entries, encrypted, solid) = list_sevenz(path, password, progress)?;
            Ok(Listing {
                entries,
                encrypted,
                solid,
            })
        }
    }
}

fn extract_streams(
    path: &Path,
    destination: &Path,
    selected: Option<&str>,
    stream: StreamFormat,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    let root = destination.canonicalize().map_err(error)?;
    if !root.is_dir() {
        return Err("解压目标不是目录".into());
    }
    let entries = match stream {
        StreamFormat::Tar(compression) => tar_entries(path, compression, progress)?,
        StreamFormat::Single(compression) => list_single_stream(path, compression, progress)?,
    };
    let mut names = BTreeMap::new();
    let mut total = 0u64;
    for item in &entries {
        if selected.is_some_and(|name| name != item.name) {
            continue;
        }
        let relative = PathBuf::from(item.name.trim_end_matches('/'));
        if names.insert(relative.clone(), item.directory).is_some() {
            return Err(format!("压缩包包含重复路径：{}", relative.display()));
        }
        check_path(&root, &relative, item.directory)?;
        if !item.directory {
            total = total.saturating_add(item.size);
        }
    }
    if selected.is_some() && names.is_empty() {
        return Err("压缩包中找不到所选文件".into());
    }
    for name in names.keys() {
        for ancestor in name
            .ancestors()
            .skip(1)
            .filter(|part| !part.as_os_str().is_empty())
        {
            if names.get(ancestor) == Some(&false) {
                return Err("压缩包中的文件与目录路径冲突".into());
            }
        }
    }
    checked_progress(progress, 0, total)?;
    let mut done = 0;
    let mut write_entry =
        |relative: &Path, directory: bool, reader: &mut dyn Read| -> ArchiveResult<()> {
            checked_progress(progress, done, total)?;
            if directory {
                return ensure_directories(&root, relative);
            }
            let parent = relative.parent().unwrap_or_else(|| Path::new(""));
            ensure_directories(&root, parent)?;
            check_path(&root, relative, false)?;
            let mut pending = PendingFile::new_in(&root.join(parent)).map_err(error)?;
            copy_progress(reader, &mut pending.file, &mut done, total, progress)
                .map_err(|e| format!("{e}；已完成的解压文件会保留"))?;
            checked_progress(progress, done, total)?;
            pending
                .persist_noclobber(&root.join(relative))
                .map_err(|e| format!("无法写入目标（可能已存在）：{e}；已完成的解压文件会保留"))
        };
    match stream {
        StreamFormat::Tar(compression) => {
            let mut archive = tar::Archive::new(tar_reader(path, compression)?);
            for item in archive.entries().map_err(error)? {
                let mut item = item.map_err(error)?;
                let raw = item.path_bytes();
                let Some(relative) = tar_name(std::str::from_utf8(&raw).map_err(error)?)? else {
                    continue;
                };
                drop(raw);
                if let Some(directory) = names.get(&relative) {
                    write_entry(&relative, *directory, &mut item)?;
                }
            }
        }
        StreamFormat::Single(compression) => {
            if let Some((relative, directory)) = names.iter().next() {
                let mut reader = compression.reader(File::open(path).map_err(error)?);
                write_entry(relative, *directory, &mut reader)?;
            }
        }
    }
    Ok(())
}

fn extract(
    path: &Path,
    destination: &Path,
    selected: Option<&str>,
    password: &str,
    progress: &mut Progress<'_>,
) -> ArchiveResult<()> {
    match format(path)? {
        Format::Zip => extract_zip(path, password, destination, selected, progress),
        Format::Stream(stream) => extract_streams(path, destination, selected, stream, progress),
        Format::SevenZ => extract_sevenz(path, destination, selected, password, progress),
    }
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
            let password = request.get("password").and_then(Value::as_str).unwrap_or("");
            serde_json::to_string(&list(Path::new(field("archive")?), password, progress)?)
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
            if sources.is_empty() && request.get("allowEmpty").and_then(Value::as_bool) != Some(true) {
                return Err("请选择要压缩的文件".into());
            }
            let password = request.get("password").and_then(Value::as_str).unwrap_or("");
            let level = request.get("level").and_then(Value::as_u64).unwrap_or(6);
            if level > 9 {
                return Err("压缩级别应为 0 到 9".into());
            }
            create(&sources, Path::new(field("destination")?), level as u32, password, progress)?;
            Ok("{}".into())
        }
        "extract" => {
            let password = request.get("password").and_then(Value::as_str).unwrap_or("");
            extract(
                Path::new(field("archive")?),
                Path::new(field("destination")?),
                request.get("entry").and_then(Value::as_str),
                password,
                progress,
            )?;
            Ok("{}".into())
        }
        _ => Err("未知压缩包操作".into()),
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
    use serde_json::json;
    use std::io::Write;

    #[test]
    fn test_tar_bzip2_and_single_stream_extract() {
        let temp = tempfile::tempdir().unwrap();
        let tar_path = temp.path().join("sample.tar");
        let mut builder = tar::Builder::new(File::create(&tar_path).unwrap());
        for (name, content) in [
            ("folder/hello.txt", "hello"),
            ("folder/world.txt", "world"),
        ] {
            let content = content.as_bytes();
            let mut header = tar::Header::new_gnu();
            header.set_size(content.len() as u64);
            header.set_mode(0o644);
            header.set_cksum();
            builder.append_data(&mut header, name, content).unwrap();
        }
        builder.finish().unwrap();
        drop(builder);

        let tar_gz = temp.path().join("sample.tar.gz");
        let mut encoder = flate2::write::GzEncoder::new(
            File::create(&tar_gz).unwrap(),
            flate2::Compression::default(),
        );
        std::io::copy(&mut File::open(&tar_path).unwrap(), &mut encoder).unwrap();
        encoder.finish().unwrap();

        let tar_bz2 = temp.path().join("sample.tar.bz2");
        let mut encoder = bzip2::write::BzEncoder::new(
            File::create(&tar_bz2).unwrap(),
            bzip2::Compression::default(),
        );
        std::io::copy(&mut File::open(&tar_path).unwrap(), &mut encoder).unwrap();
        encoder.finish().unwrap();

        for (index, path) in [&tar_path, &tar_gz, &tar_bz2].iter().enumerate() {
            let entries = list(path, "", &mut |_, _| true).unwrap().entries;
            assert_eq!(entries.len(), 2);
            assert_eq!(entries[1].name, "folder/world.txt");
            let output = temp.path().join(format!("tar-out{index}"));
            fs::create_dir(&output).unwrap();
            extract(path, &output, None, "", &mut |_, _| true).unwrap();
            assert_eq!(fs::read(output.join("folder/hello.txt")).unwrap(), b"hello");
            assert_eq!(fs::read(output.join("folder/world.txt")).unwrap(), b"world");
        }

        for extension in ["tbz", "tbz2"] {
            let alias = temp.path().join(format!("sample.{extension}"));
            fs::copy(&tar_bz2, &alias).unwrap();
            assert_eq!(list(&alias, "", &mut |_, _| true).unwrap().entries.len(), 2);
        }
        let selected = temp.path().join("selected");
        fs::create_dir(&selected).unwrap();
        extract(
            &tar_bz2,
            &selected,
            Some("folder/world.txt"),
            "",
            &mut |_, _| true,
        )
        .unwrap();
        assert_eq!(fs::read(selected.join("folder/world.txt")).unwrap(), b"world");
        assert!(!selected.join("folder/hello.txt").exists());

        let gz = temp.path().join("single.txt.GZ");
        let mut encoder = flate2::write::GzEncoder::new(
            File::create(&gz).unwrap(),
            flate2::Compression::default(),
        );
        encoder.write_all(b"hello").unwrap();
        encoder.finish().unwrap();

        let bz2 = temp.path().join("single.txt.bz2");
        let mut encoder = bzip2::write::BzEncoder::new(
            File::create(&bz2).unwrap(),
            bzip2::Compression::default(),
        );
        encoder.write_all(b"hello").unwrap();
        encoder.finish().unwrap();

        for (index, path) in [&gz, &bz2].iter().enumerate() {
            let entries = list(path, "", &mut |_, _| true).unwrap().entries;
            assert_eq!(entries[0].name, "single.txt");
            assert_eq!(entries[0].size, 5);
            let output = temp.path().join(format!("stream-out{index}"));
            fs::create_dir(&output).unwrap();
            extract(path, &output, Some("single.txt"), "", &mut |_, _| true).unwrap();
            assert_eq!(fs::read(output.join("single.txt")).unwrap(), b"hello");
            assert!(extract(path, &output, None, "", &mut |_, _| true).is_err());
        }
    }

    #[test]
    fn test_tar_xz_and_single_xz_extract() {
        const TAR_XZ: &[u8] = &[
            0xfd, 0x37, 0x7a, 0x58, 0x5a, 0x00, 0x00, 0x04, 0xe6, 0xd6, 0xb4, 0x46,
            0x02, 0x00, 0x21, 0x01, 0x16, 0x00, 0x00, 0x00, 0x74, 0x2f, 0xe5, 0xa3,
            0xe0, 0x27, 0xff, 0x00, 0x75, 0x5d, 0x00, 0x33, 0x1b, 0xc9, 0xcd, 0x8a,
            0xa9, 0x60, 0x42, 0xbd, 0x13, 0xdb, 0x61, 0xe3, 0x78, 0xd8, 0xee, 0xce,
            0x83, 0x48, 0xeb, 0xc0, 0x6a, 0x17, 0x4a, 0xc5, 0xa1, 0x88, 0xa8, 0x1a,
            0x4a, 0xcc, 0x9d, 0x9b, 0x70, 0x48, 0x04, 0x6a, 0xa7, 0x1e, 0x22, 0xfa,
            0x93, 0x1e, 0xbe, 0xbb, 0x46, 0x74, 0x5e, 0xa6, 0x25, 0x55, 0x62, 0xf8,
            0x6a, 0x79, 0x79, 0xcd, 0x2d, 0xa9, 0xaa, 0x31, 0x7e, 0xed, 0x4b, 0x93,
            0x30, 0xb4, 0xb1, 0x6a, 0x8d, 0x7a, 0x25, 0x70, 0x9b, 0x99, 0xd4, 0xb4,
            0xfb, 0x41, 0x73, 0xc0, 0xaa, 0xc2, 0x69, 0xb2, 0x0e, 0x9b, 0xf4, 0x05,
            0x2f, 0x00, 0x19, 0x12, 0x20, 0x64, 0xa9, 0xcd, 0xf4, 0x16, 0xba, 0x62,
            0x42, 0x01, 0x77, 0x36, 0x2d, 0x63, 0xae, 0x40, 0xbb, 0xdb, 0xf7, 0xc0,
            0xf7, 0xfb, 0x57, 0x00, 0x00, 0x00, 0x00, 0x00, 0xd4, 0x1d, 0x48, 0x75,
            0xea, 0xe9, 0xb8, 0x2c, 0x00, 0x01, 0x91, 0x01, 0x80, 0x50, 0x00, 0x00,
            0x00, 0xa0, 0xea, 0xa9, 0xb1, 0xc4, 0x67, 0xfb, 0x02, 0x00, 0x00, 0x00,
            0x00, 0x04, 0x59, 0x5a,
        ];
        const SINGLE_XZ: &[u8] = &[
            0xfd, 0x37, 0x7a, 0x58, 0x5a, 0x00, 0x00, 0x04, 0xe6, 0xd6, 0xb4, 0x46,
            0x02, 0x00, 0x21, 0x01, 0x16, 0x00, 0x00, 0x00, 0x74, 0x2f, 0xe5, 0xa3,
            0x01, 0x00, 0x04, 0x68, 0x65, 0x6c, 0x6c, 0x6f, 0x00, 0x00, 0x00, 0x00,
            0xb1, 0x37, 0xb9, 0xdb, 0xe5, 0xda, 0x1e, 0x9b, 0x00, 0x01, 0x1d, 0x05,
            0xb8, 0x2d, 0x80, 0xaf, 0x1f, 0xb6, 0xf3, 0x7d, 0x01, 0x00, 0x00, 0x00,
            0x00, 0x04, 0x59, 0x5a,
        ];
        let temp = tempfile::tempdir().unwrap();
        let tar_xz = temp.path().join("sample.tar.xz");
        fs::write(&tar_xz, TAR_XZ).unwrap();
        let entries = list(&tar_xz, "", &mut |_, _| true).unwrap().entries;
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[1].name, "folder/world.txt");
        let output = temp.path().join("tar-xz-out");
        fs::create_dir(&output).unwrap();
        extract(&tar_xz, &output, None, "", &mut |_, _| true).unwrap();
        assert_eq!(fs::read(output.join("folder/hello.txt")).unwrap(), b"hello");
        assert_eq!(fs::read(output.join("folder/world.txt")).unwrap(), b"world");

        let txz = temp.path().join("sample.txz");
        fs::copy(&tar_xz, &txz).unwrap();
        let txz_output = temp.path().join("txz-out");
        fs::create_dir(&txz_output).unwrap();
        extract(&txz, &txz_output, None, "", &mut |_, _| true).unwrap();
        assert_eq!(fs::read(txz_output.join("folder/hello.txt")).unwrap(), b"hello");

        let xz = temp.path().join("single.txt.XZ");
        fs::write(&xz, SINGLE_XZ).unwrap();
        let entries = list(&xz, "", &mut |_, _| true).unwrap().entries;
        assert_eq!(entries[0].name, "single.txt");
        assert_eq!(entries[0].size, 5);
        let single_output = temp.path().join("single-xz-out");
        fs::create_dir(&single_output).unwrap();
        extract(&xz, &single_output, Some("single.txt"), "", &mut |_, _| true).unwrap();
        assert_eq!(fs::read(single_output.join("single.txt")).unwrap(), b"hello");
        assert!(extract(&xz, &single_output, None, "", &mut |_, _| true).is_err());
    }

    #[test]
    fn test_tar_rejects_traversal_and_symlinks() {
        let temp = tempfile::tempdir().unwrap();
        for (index, kind) in [tar::EntryType::Regular, tar::EntryType::Symlink]
            .iter()
            .enumerate()
        {
            let path = temp.path().join(format!("bad{index}.tar"));
            let mut builder = tar::Builder::new(File::create(&path).unwrap());
            let mut header = tar::Header::new_gnu();
            header.set_entry_type(*kind);
            header.set_size(0);
            header.set_mode(0o644);
            let name = if index == 0 { "../outside" } else { "link" };
            header.as_mut_bytes()[..name.len()].copy_from_slice(name.as_bytes());
            header.set_cksum();
            builder.append(&header, std::io::empty()).unwrap();
            builder.finish().unwrap();
            drop(builder);
            assert!(list(&path, "", &mut |_, _| true).is_err());
            assert!(extract(&path, temp.path(), None, "", &mut |_, _| true).is_err());
        }
        assert!(!temp.path().join("outside").exists());
    }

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
        let result = create(&[source], &archive, 6, "", &mut |_, total| {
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
        create(&[source], &archive, 6, "", &mut |_, _| true).unwrap();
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
        create(&[source], &archive, 6, "", &mut |_, _| true).unwrap();
        let output = temp.path().join("output");
        std::fs::create_dir(&output).unwrap();
        let mut scans = 0;
        assert!(extract(&archive, &output, None, "", &mut |_, total| {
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
        create(&[source], &archive, 6, "", &mut |_, _| true).unwrap();
        let output = temp.path().join("output");
        std::fs::create_dir(&output).unwrap();
        assert!(extract(&archive, &output, None, "", &mut |done, total| {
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
        assert!(create(&[source], &archive, 6, "", &mut |done, total| {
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
        create(&[source], &archive, 6, "", &mut |_, _| true).unwrap();
        let entries = list(&archive, "", &mut |_, _| true).unwrap().entries;
        assert!(entries.iter().any(|entry| entry.name == "folder/hello.txt"));
        let output = temp.path().join("output");
        std::fs::create_dir(&output).unwrap();
        extract(&archive, &output, None, "", &mut |_, _| true).unwrap();
        assert_eq!(
            std::fs::read(output.join("folder/hello.txt")).unwrap(),
            b"hello"
        );
        assert!(extract(&archive, &output, None, "", &mut |_, _| true).is_err());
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
        assert!(extract(&archive, &output, None, "", &mut |_, _| true).is_err());
        assert!(!temp.path().join("outside.txt").exists());
        let source = temp.path().join("source.txt");
        std::fs::write(&source, b"data").unwrap();
        let cancelled = temp.path().join("cancelled.zip");
        assert!(create(&[source], &cancelled, 6, "", &mut |_, _| false).is_err());
        assert!(!cancelled.exists());
    }
}
