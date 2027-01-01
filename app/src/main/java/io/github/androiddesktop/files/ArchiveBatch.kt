package io.github.androiddesktop.files

import io.github.androiddesktop.DesktopCoreNative
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

internal object ArchiveBatch {
    private val formats = setOf("zip", "7z", "tar.gz", "tar.xz", "tar.bz2", "tar")

    fun run(request: JSONObject, progress: DesktopCoreNative.ArchiveProgress): JSONObject {
        val sources = request.getJSONArray("sources")
        require(sources.length() > 0) { "请选择文件" }
        val destination = File(request.getString("destination"))
        require(destination.isDirectory) { "目标目录不存在" }
        val mode = request.getString("mode")
        val password = request.optString("password", "")
        val format = request.optString("format", "zip").lowercase()
        val level = request.optInt("level", 6)
        when (mode) {
            "packEach" -> {
                require(format in formats) { "不支持此压缩格式" }
                require(level in 0..9) { "压缩级别应为 0 到 9" }
                require(password.isEmpty() || format == "zip" || format == "7z") {
                    "仅 ZIP 和 7z 支持密码加密"
                }
            }
            "encrypt", "decrypt" -> require(password.isNotEmpty()) { "请输入密码" }
            "extractEach" -> Unit
            else -> throw IllegalArgumentException("未知批量操作")
        }

        var count = 0
        val failures = JSONArray()
        val outputs = JSONArray()
        var cancelled = false
        val listener = object : DesktopCoreNative.ArchiveProgress {
            override fun onProgress(done: Long, total: Long): Boolean {
                if (!cancelled) cancelled = !progress.onProgress(done, total)
                return !cancelled
            }
        }
        for (index in 0 until sources.length()) {
            if (!listener.onProgress(0, 0)) break
            val source = File(sources.getString(index))
            try {
                when (mode) {
                    "packEach" -> {
                        val target = available(destination, source.name, ".$format")
                        val command = JSONObject()
                            .put("action", "create")
                            .put("sources", JSONArray().put(source.absolutePath))
                            .put("destination", target.absolutePath)
                            .put("password", password)
                            .put("level", level)
                        DesktopCoreNative.archiveCommand(command.toString(), listener)
                        outputs.put(target.path)
                    }
                    "extractEach" -> {
                        val suffix = formats.firstOrNull { source.name.endsWith(".$it", true) }
                            ?: source.extension
                        val stem = if (suffix.isEmpty()) source.name else source.name.dropLast(suffix.length + 1)
                        val folder = available(destination, stem, "")
                        if (!folder.mkdir()) throw IOException("无法新建解压目录")
                        val command = JSONObject()
                            .put("action", "extract")
                            .put("archive", source.absolutePath)
                            .put("destination", folder.absolutePath)
                            .put("password", password)
                        if (RarArchiveCommand.supports(source)) {
                            RarArchiveCommand.execute(command, listener)
                        } else {
                            DesktopCoreNative.archiveCommand(command.toString(), listener)
                        }
                        outputs.put(folder.path)
                    }
                    "encrypt", "decrypt" -> {
                        val encrypt = mode == "encrypt"
                        require(source.isFile) { "仅支持对文件进行加解密" }
                        val target = when {
                            encrypt -> available(destination, source.name, ".enc")
                            source.name.endsWith(".enc", true) ->
                                available(destination, source.name.dropLast(4), "")
                            else -> available(destination, source.name, ".decrypted")
                        }
                        OpenSslEnc.convert(source, target, password, encrypt, listener)
                        outputs.put(target.path)
                    }
                }
                count++
            } catch (e: Exception) {
                if (cancelled) break
                failures.put(JSONObject()
                    .put("source", source.absolutePath)
                    .put("error", e.message ?: e.javaClass.simpleName))
            }
        }
        val result = JSONObject()
            .put("count", count)
            .put("outputs", outputs)
            .put("failed", failures.length())
            .put("failures", failures)
            .put("cancelled", cancelled)
        if (cancelled || failures.length() > 0) {
            val status = if (cancelled) "已取消，" else ""
            val first = failures.optJSONObject(0)
            val detail = if (first == null) "" else {
                val name = File(first.getString("source")).name
                "。$name 处理失败，${first.getString("error")}"
            }
            result.put("message", "${status}已完成 $count 项，失败 ${failures.length()} 项$detail")
        }
        return result
    }

    private fun available(directory: File, stem: String, suffix: String): File {
        val name = stem.takeUnless { it.isBlank() || it == "." || it == ".." } ?: "output"
        var candidate = File(directory, name + suffix)
        var index = 1
        while (Files.exists(candidate.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            candidate = File(directory, "$name (${index++})$suffix")
        }
        return candidate
    }
}
