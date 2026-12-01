package io.github.androiddesktop.files

import android.system.Os
import android.system.OsConstants
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.exception.CrcErrorException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import com.github.junrar.exception.WrongPasswordException
import com.github.junrar.rarfile.FileHeader
import com.github.junrar.rarfile.rar5.Rar5MainHeader
import io.github.androiddesktop.DesktopCoreNative
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * RAR reading uses Junrar; the UnRAR license prohibits using this code to
 * develop a RAR-compatible compressor. https://github.com/junrar/junrar
 */
internal object RarArchiveCommand {
    private const val MAX_DICTIONARY = 256L * 1024 * 1024

    fun supports(file: File): Boolean {
        val sniffed = FileFormatRegistry.sniffExtension(file)
        return sniffed == "rar" || (sniffed == null && file.name.endsWith(".rar", true))
    }

    fun execute(request: JSONObject, progress: DesktopCoreNative.ArchiveProgress): JSONObject {
        val password = request.optString("password").takeIf { it.isNotEmpty() }
        checkProgress(progress, 0, 0)
        try {
            val options = ArchiveOptions.builder()
                .password(password)
                .maxDictionarySize(MAX_DICTIONARY)
                .build()
            Archive(File(request.getString("archive")), options).use { archive ->
                checkProgress(progress, 0, 0)
                if (archive.mainHeader?.isMultiVolume == true ||
                    archive.headers.filterIsInstance<Rar5MainHeader>().any { it.isVolume }) {
                    throw IOException("暂不支持分卷 RAR，请使用其他解压应用")
                }
                if (archive.mainHeader?.isEncrypted == true && password == null) throw IOException("需要密码")
                if (archive.hasBrokenHeaders()) {
                    if (archive.mainHeader?.isEncrypted == true) throw IOException("密码错误或压缩包损坏")
                    throw IOException("RAR 文件头损坏")
                }
                val headers = archive.fileHeaders
                val entries = headers.map { header ->
                    checkProgress(progress, 0, 0)
                    Entry(header, safeName(header))
                }
                val names = mutableSetOf<String>()
                for (entry in entries) {
                    if (!names.add(entry.name)) throw IOException("压缩包包含重复路径：${entry.name}")
                }
                return when (request.getString("action")) {
                    "list" -> {
                        val array = JSONArray()
                        for (entry in entries) {
                            array.put(JSONObject()
                                .put("name", entry.name + if (entry.header.isDirectory) "/" else "")
                                .put("directory", entry.header.isDirectory)
                                .put("size", entry.header.fullUnpackSize.coerceAtLeast(0)))
                        }
                        JSONObject().put("entries", array)
                            .put("encrypted", archive.isPasswordProtected)
                            .put("solid", archive.mainHeader?.isSolid == true ||
                                headers.any { it.isSolid } ||
                                archive.headers.filterIsInstance<Rar5MainHeader>().any { it.isSolid })
                    }
                    "extract" -> {
                        extract(archive, entries, request, password, progress)
                        JSONObject()
                    }
                    else -> throw IOException("未知压缩包操作")
                }
            }
        } catch (error: Exception) {
            val chain = generateSequence(error as Throwable?) { it.cause }.toList()
            if (chain.any { it is WrongPasswordException || it is UnsupportedRarEncryptedException ||
                    it.message?.contains("Header CRC mismatch on encrypted header") == true }) {
                throw IOException(if (password == null) "需要密码" else "密码错误或压缩包损坏", error)
            }
            throw error
        }
    }

    private data class Entry(val header: FileHeader, val name: String)

    private fun safeName(header: FileHeader): String {
        if (header.redirection != null || (header.fileAttr and 0xF000) == 0xA000) {
            throw IOException("RAR 中的链接暂不支持")
        }
        val name = header.fileName.replace('\\', '/').trimEnd('/')
        val parts = name.split('/')
        if (name.isEmpty() || name.startsWith('/') || parts.any { it.isEmpty() || it == "." || it == ".." } ||
            (parts[0].length >= 2 && parts[0][1] == ':')) {
            throw IOException("压缩包路径无效：$name")
        }
        return name
    }

    private fun extract(
        archive: Archive,
        entries: List<Entry>,
        request: JSONObject,
        password: String?,
        progress: DesktopCoreNative.ArchiveProgress,
    ) {
        val root = File(request.getString("destination")).canonicalFile
        if (!root.isDirectory) throw IOException("解压目标不是目录")
        val selected = request.optString("entry").takeIf { it.isNotEmpty() }
        val targets = if (selected == null) entries else entries.filter { it.name == selected && !it.header.isDirectory }
        if (selected != null && targets.isEmpty()) throw IOException("压缩包中找不到所选文件")

        val byName = targets.associateBy { it.name }
        for (entry in targets) {
            var parent = entry.name.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                if (byName[parent]?.header?.isDirectory == false) throw IOException("压缩包中的文件与目录路径冲突")
                parent = parent.substringBeforeLast('/', "")
            }
            val target = checkedTarget(root, entry.name)
            if (target.exists() && (!entry.header.isDirectory || !target.isDirectory)) {
                throw IOException("目标已存在：${entry.name}")
            }
        }
        val unknown = targets.any { !it.header.isDirectory && it.header.isUnpSizeUnknown }
        val total = if (unknown) 0L else targets.filterNot { it.header.isDirectory }
            .fold(0L) { sum, item ->
                val size = item.header.fullUnpackSize.coerceAtLeast(0)
                if (Long.MAX_VALUE - sum < size) Long.MAX_VALUE else sum + size
            }
        var done = 0L
        checkProgress(progress, done, total)

        val selectedIndex = if (selected == null) -1 else entries.indexOfFirst { it.name == selected }
        val replay = selectedIndex >= 0 && (entries[selectedIndex].header.isSolid ||
            archive.mainHeader?.isSolid == true)
        val work = if (replay) entries.take(selectedIndex + 1) else targets
        for (entry in work) {
            checkProgress(progress, done, total)
            val isTarget = selected == null || entry.name == selected
            if (entry.header.isDirectory) {
                if (isTarget) ensureDirectory(root, entry.name)
                continue
            }
            if (entry.header.isEncrypted && password == null) throw IOException("需要密码")
            if (!isTarget) {
                extractFile(archive, entry, password, object : OutputStream() {
                    override fun write(value: Int) { checkProgress(progress, done, total) }
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        checkProgress(progress, done, total)
                    }
                })
                continue
            }
            val parentName = entry.name.substringBeforeLast('/', "")
            ensureDirectory(root, parentName)
            val target = checkedTarget(root, entry.name)
            val pending = File.createTempFile(".rar-", ".tmp", target.parentFile)
            try {
                pending.outputStream().use { file ->
                    val output = object : OutputStream() {
                        override fun write(value: Int) {
                            file.write(value)
                            done++
                            checkProgress(progress, done, total)
                        }
                        override fun write(buffer: ByteArray, offset: Int, length: Int) {
                            file.write(buffer, offset, length)
                            done += length
                            checkProgress(progress, done, total)
                        }
                    }
                    extractFile(archive, entry, password, output)
                }
                checkProgress(progress, done, total)
                checkedTarget(root, entry.name)
                val fd = Os.open(target.absolutePath,
                    OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW,
                    0x1B6)
                var committed = false
                try {
                    FileOutputStream(fd).use { output ->
                        pending.inputStream().use { input ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                checkProgress(progress, done, total)
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    checkProgress(progress, done, total)
                    committed = true
                } finally {
                    if (!committed) target.delete()
                }
            } finally {
                pending.delete()
            }
        }
    }

    private fun extractFile(archive: Archive, entry: Entry, password: String?, output: OutputStream) {
        try {
            archive.extractFile(entry.header, output)
        } catch (error: Exception) {
            if (password != null && entry.header.isEncrypted &&
                generateSequence(error as Throwable?) { it.cause }.any { it is CrcErrorException }) {
                throw IOException("密码错误或压缩包损坏", error)
            }
            throw error
        }
    }

    private fun checkedTarget(root: File, name: String): File {
        val target = File(root, name)
        if (!target.canonicalPath.startsWith(root.path + File.separator)) throw IOException("压缩包路径越界：$name")
        var current = root
        for (part in name.split('/')) {
            current = File(current, part)
            if (current.exists()) {
                val stat = Os.lstat(current.absolutePath)
                if (OsConstants.S_ISLNK(stat.st_mode)) throw IOException("目标路径包含链接：$name")
            }
        }
        return target
    }

    private fun ensureDirectory(root: File, name: String) {
        if (name.isEmpty()) return
        val dir = checkedTarget(root, name)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建目录：$name")
        checkedTarget(root, name)
    }

    private fun checkProgress(progress: DesktopCoreNative.ArchiveProgress, done: Long, total: Long) {
        if (!progress.onProgress(done, total)) throw IOException("已取消")
    }
}
