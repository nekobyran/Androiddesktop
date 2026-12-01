package io.github.androiddesktop.files

import android.os.ParcelFileDescriptor
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.ArrayDeque
import java.util.UUID

/** The host supplies only an already authorized, currently selected privileged shell. */
data class RestrictedStorageShell(
    val label: String,
    val available: Boolean = true,
    val run: (String) -> RestrictedShellResult,
)
data class RestrictedShellResult(val success: Boolean, val output: String)

/** Android/data adapter for a selected wireless-ADB or root shell. All calls run on the file worker. */
internal class ShellRestrictedStorageService(
    private val shell: RestrictedStorageShell,
    private val sharedRoot: File,
    private val externalCacheDir: File?,
) : IRestrictedStorageService.Stub() {
    private val root = sharedRoot.absoluteFile.normalize().path

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    private fun restricted(path: String): String {
        val clean = File(path).absoluteFile.normalize().path
        val prefixes = listOf("$root/Android/data", "$root/Android/obb")
        val prefix = prefixes.firstOrNull { clean == it || clean.startsWith("$it/") }
            ?: throw SecurityException("路径不在 Android 受限目录中")
        var current = prefix
        val checks = mutableListOf("[ ! -L ${quote(current)} ]")
        clean.removePrefix(prefix).split('/').filter { it.isNotEmpty() }.forEach { segment ->
            current += "/$segment"
            checks += "[ ! -L ${quote(current)} ]"
        }
        if (!shell.run(checks.joinToString(" && ")).success) throw SecurityException("拒绝通过符号链接访问受限目录")
        return clean
    }
    private fun command(value: String): String {
        val result = shell.run(value)
        if (!result.success) throw IOException(result.output.ifBlank { "${shell.label} 文件操作失败" })
        return result.output
    }
    override fun listDirectory(path: String): String {
        val directory = restricted(path)
        val q = quote(directory)
        val quotedParent = quote(File(directory).parent ?: "/")
        val script = "[ -x $quotedParent ] || { echo NEKO_ACCESS_DENIED; exit 13; }; " +
            "[ -e $q ] || { echo NEKO_NOT_FOUND; exit 1; }; " +
            "[ -d $q ] || { echo NEKO_NOT_DIRECTORY; exit 1; }; " +
            "[ -r $q ] && [ -x $q ] || { echo NEKO_ACCESS_DENIED; exit 13; }; for p in $q/* $q/.[!.]* $q/..?*; do " +
            "[ -e \"\$p\" ] || [ -L \"\$p\" ] || continue; " +
            "n=\$(printf %s \"\${p##*/}\" | base64 | tr -d '\\n'); " +
            "if [ -d \"\$p\" ]; then t=d; else t=f; fi; " +
            "m=\$(stat -c '%s %Y' \"\$p\") || exit 1; if [ -w \"\$p\" ]; then w=1; else w=0; fi; " +
            "printf '%s %s %s %s\\n' \"\$t\" \"\$n\" \"\$m\" \"\$w\"; done"
        val entries = JSONArray()
        val output = try { command(script) } catch (error: IOException) {
            when {
                error.message?.contains("NEKO_ACCESS_DENIED") == true -> throw SecurityException("无权读取目录: $directory")
                error.message?.contains("NEKO_NOT_FOUND") == true -> throw FileNotFoundException("目录不存在: $directory")
                error.message?.contains("NEKO_NOT_DIRECTORY") == true -> throw IOException("不是目录: $directory")
                else -> throw error
            }
        }
        output.lineSequence().forEach { line ->
            val parts = line.trim().split(' ', limit = 5)
            if (parts.size == 5 && parts[0] in setOf("d", "f")) {
                val name = String(Base64.decode(parts[1], Base64.DEFAULT), Charsets.UTF_8)
                val isDirectory = parts[0] == "d"
                entries.put(JSONObject().apply {
                    put("path", "$directory/$name"); put("name", name); put("isDirectory", isDirectory)
                    put("size", if (isDirectory) JSONObject.NULL else parts[2].toLongOrNull() ?: 0L)
                    put("modifiedAt", (parts[3].toLongOrNull() ?: 0L) * 1000L)
                    put("hidden", name.startsWith('.')); put("readOnly", parts[4] != "1")
                })
            }
        }
        val parent = File(directory).parentFile?.path?.takeIf { runCatching { restricted(it) }.isSuccess }
        return JSONObject().put("path", directory).put("parentPath", parent ?: JSONObject.NULL).put("entries", entries).toString()
    }
    override fun searchDirectory(path: String, query: String, maxResults: Int): String {
        val rootPath = restricted(path)
        val queue = ArrayDeque<String>(); queue.add(rootPath)
        val found = JSONArray(); var scanned = 0
        while (queue.isNotEmpty() && scanned < 8000 && found.length() < maxResults) {
            val listing = JSONObject(listDirectory(queue.removeFirst())).getJSONArray("entries")
            for (i in 0 until listing.length()) {
                val item = listing.getJSONObject(i); scanned++
                if (item.getString("name").contains(query, ignoreCase = true)) found.put(item)
                if (item.getBoolean("isDirectory") && queue.size < 2000) queue.add(item.getString("path"))
                if (scanned >= 8000 || found.length() >= maxResults) break
            }
        }
        return JSONObject().put("path", rootPath).put("parentPath", JSONObject.NULL)
            .put("entries", found).put("searchedNodes", scanned).toString()
    }
    private fun stage(): File {
        val stageDirectory = File(externalCacheDir ?: throw IOException("外部缓存不可用，无法暂存文件"), ".androiddesktop-file-stage")
        if (!stageDirectory.isDirectory && !stageDirectory.mkdirs()) throw IOException("无法创建文件暂存目录")
        return File(stageDirectory, UUID.randomUUID().toString()).also {
            if (!it.createNewFile()) throw IOException("无法创建文件暂存项")
        }
    }
    override fun openRead(path: String): ParcelFileDescriptor {
        val temp = stage()
        try {
            command("cp -- ${quote(restricted(path))} ${quote(temp.path)}")
            val descriptor = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
            temp.delete()
            return descriptor
        } catch (failure: Exception) { temp.delete(); throw failure }
    }
    override fun openWrite(path: String): ParcelFileDescriptor = throw UnsupportedOperationException("使用同步文件复制")
    fun copyFile(source: String, destination: String, sourceRestricted: Boolean, targetRestricted: Boolean) {
        val temp = stage()
        try {
            if (sourceRestricted) command("cp -- ${quote(restricted(source))} ${quote(temp.path)}")
            else File(source).inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
            if (targetRestricted) {
                val target = quote(restricted(destination))
                command("[ ! -e $target ] || exit 1; cp -- ${quote(temp.path)} $target || { rm -f -- $target; exit 1; }")
            } else {
                val target = File(destination)
                if (!target.createNewFile()) throw IOException("目标已存在")
                try { temp.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } } }
                catch (failure: Exception) { target.delete(); throw failure }
            }
        } finally { temp.delete() }
    }
    override fun revision(path: String): String = command("stat -c '%s:%Y' -- ${quote(restricted(path))}").trim()
    override fun createDirectory(path: String) { command("mkdir -- ${quote(restricted(path))}") }
    override fun move(fromPath: String, toPath: String) {
        val from = quote(restricted(fromPath)); val to = quote(restricted(toPath))
        command("[ ! -e $to ] && mv -- $from $to")
    }
    override fun delete(path: String) { command("rm -r -- ${quote(restricted(path))}") }
    override fun canAccess(path: String): Boolean = shell.run("[ -e ${quote(restricted(path))} ]").success
    override fun destroy() = Unit
}
