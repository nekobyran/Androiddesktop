package io.github.androiddesktop.files

import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.ArrayDeque

/**
 * Shizuku/Sui user-service used only for Android/data and Android/obb.
 * The restricted path gate mirrors NekoStar's file-injector boundary: this is
 * deliberately not a general privileged filesystem API.
 */
class AndroidRestrictedStorageUserService : IRestrictedStorageService.Stub() {
    override fun listDirectory(path: String): String {
        val directory = restrictedFile(path)
        if (!directory.isDirectory) throw IOException(if (directory.exists()) "不是目录: ${directory.path}" else "目录不存在或无法访问: ${directory.path}")
        val files = directory.listFiles() ?: throw IOException("无法读取目录: ${directory.path}")
        val entries = files.asSequence()
            .map(::entryJson)
            .sortedWith(
                compareByDescending<JSONObject> { it.optBoolean("isDirectory") }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.optString("name") }
                    .thenBy { it.optString("name") },
            )
            .toList()
        val parent = directory.parentFile?.takeIf(::isRestrictedFile)?.absolutePath
        return JSONObject().apply {
            put("path", directory.absolutePath)
            if (parent == null) put("parentPath", JSONObject.NULL) else put("parentPath", parent)
            put("entries", JSONArray(entries))
        }.toString()
    }

    override fun searchDirectory(path: String, query: String, maxResults: Int): String {
        val root = restrictedFile(path)
        if (!root.isDirectory) throw IOException(if (root.exists()) "不是目录: ${root.path}" else "目录不存在或无法访问: ${root.path}")
        val needle = query.trim().lowercase()
        val limit = maxResults.coerceIn(1, 400)
        if (needle.isEmpty()) return listDirectory(path)

        val queue = ArrayDeque<File>()
        queue.add(root)
        val results = JSONArray()
        var scanned = 0
        while (queue.isNotEmpty() && results.length() < limit && scanned < MAX_SEARCH_NODES) {
            val directory = queue.removeFirst()
            val children = directory.listFiles() ?: if (directory == root) {
                throw IOException("无法读取搜索目录: ${directory.path}")
            } else continue
            for (child in children) {
                if (++scanned > MAX_SEARCH_NODES) break
                if (!isRestrictedFile(child) || isSymbolicLink(child)) continue
                if (child.name.lowercase().contains(needle)) results.put(entryJson(child))
                if (child.isDirectory && queue.size < MAX_SEARCH_QUEUE) queue.addLast(child)
                if (results.length() >= limit) break
            }
        }
        return JSONObject().apply {
            put("path", root.absolutePath)
            put("parentPath", JSONObject.NULL)
            put("entries", results)
            put("searchedNodes", scanned)
        }.toString()
    }

    override fun openRead(path: String): ParcelFileDescriptor {
        val file = restrictedFile(path)
        if (!file.isFile) throw FileNotFoundException("文件不存在: ${file.path}")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openWrite(path: String): ParcelFileDescriptor {
        val file = restrictedFile(path)
        val parent = file.parentFile ?: throw IOException("目标文件缺少父目录")
        if (!isRestrictedFile(parent) || !parent.isDirectory) throw FileNotFoundException("目标目录不存在: ${parent.path}")
        if (!file.createNewFile()) throw IOException("目标已存在")
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY)
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }

    override fun revision(path: String): String {
        val file = restrictedFile(path)
        if (!file.exists()) return "missing"
        return "${file.length()}:${file.lastModified()}"
    }

    override fun createDirectory(path: String) {
        val directory = restrictedFile(path)
        if (directory.exists()) throw IOException("目标已存在")
        val parent = directory.parentFile ?: throw IOException("目标目录缺少父目录")
        if (!isRestrictedFile(parent) || !parent.isDirectory) throw FileNotFoundException("父目录不存在: ${parent.path}")
        if (!directory.mkdir()) throw IOException("无法创建目录: ${directory.path}")
    }

    override fun move(fromPath: String, toPath: String) {
        val source = restrictedFile(fromPath)
        val destination = restrictedFile(toPath)
        if (!source.exists()) throw FileNotFoundException("源文件不存在: ${source.path}")
        if (destination.exists()) throw IOException("目标已存在")
        val parent = destination.parentFile ?: throw IOException("目标路径缺少父目录")
        if (!isRestrictedFile(parent) || !parent.isDirectory) throw FileNotFoundException("目标目录不存在: ${parent.path}")
        if (!source.renameTo(destination)) throw IOException("移动或重命名失败: ${source.path}")
    }

    override fun delete(path: String) = deleteRestricted(restrictedFile(path))

    override fun canAccess(path: String): Boolean = try {
        val file = restrictedFile(path)
        // This method is used to choose a non-conflicting destination name; an existing
        // unreadable entry must still count as occupied so it cannot be overwritten.
        file.exists()
    } catch (_: Exception) {
        false
    }

    override fun destroy() {
        System.exit(0)
    }

    private fun entryJson(file: File): JSONObject = JSONObject().apply {
        put("path", file.absolutePath)
        put("name", file.name)
        put("isDirectory", file.isDirectory)
        if (file.isFile) put("size", file.length()) else put("size", JSONObject.NULL)
        val modifiedAt = file.lastModified()
        if (modifiedAt > 0L) put("modifiedAt", modifiedAt) else put("modifiedAt", JSONObject.NULL)
        put("hidden", file.name.startsWith('.'))
        put("readOnly", !file.canWrite())
    }

    private fun deleteRestricted(file: File) {
        if (!file.exists()) throw FileNotFoundException("文件不存在: ${file.path}")
        if (isSymbolicLink(file) || file.isFile) {
            if (!file.delete()) throw IOException("无法删除文件: ${file.path}")
            return
        }
        if (!file.isDirectory) throw IOException("不支持的文件类型: ${file.path}")
        val children = file.listFiles() ?: throw IOException("无法读取目录: ${file.path}")
        for (child in children) {
            if (!isRestrictedFile(child)) throw SecurityException("拒绝越出 Android 受限目录")
            deleteRestricted(child)
        }
        if (!file.delete()) throw IOException("无法删除目录: ${file.path}")
    }

    private fun restrictedFile(path: String): File {
        if (path.isBlank() || path.indexOf('\u0000') >= 0) throw IllegalArgumentException("文件路径无效")
        val normalized = normalizePath(path)
        if (!isRestrictedPath(normalized)) throw SecurityException("仅允许访问 Android/data 与 Android/obb")
        val requested = File(normalized)
        if (isSymbolicLink(requested)) throw SecurityException("拒绝通过符号链接访问 Android 受限目录")
        val safeFile = if (requested.exists()) {
            requested.canonicalFile
        } else {
            val parent = requested.parentFile ?: throw SecurityException("文件路径缺少父目录")
            val canonicalParent = parent.canonicalFile
            if (!isRestrictedPath(normalizePath(canonicalParent.absolutePath))) throw SecurityException("拒绝越出 Android 受限目录")
            File(canonicalParent, requested.name)
        }
        if (!isRestrictedPath(normalizePath(safeFile.absolutePath))) throw SecurityException("拒绝越出 Android 受限目录")
        return safeFile
    }

    private fun isRestrictedFile(file: File): Boolean = try {
        isRestrictedPath(normalizePath(file.canonicalPath))
    } catch (_: IOException) {
        false
    }

    private fun normalizePath(source: String): String {
        val segments = ArrayList<String>()
        for (segment in source.replace('\\', '/').split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> throw SecurityException("文件路径不得包含父目录穿越")
                else -> segments += segment
            }
        }
        return "/" + segments.joinToString("/")
    }

    private fun isRestrictedPath(path: String): Boolean {
        val segments = path.split('/').filter(String::isNotEmpty)
        val androidIndex = segments.indexOf("Android")
        if (androidIndex < 0 || androidIndex + 1 >= segments.size) return false
        val restrictedName = segments[androidIndex + 1]
        if (restrictedName != "data" && restrictedName != "obb") return false
        return when {
            androidIndex == 3 && segments[0] == "storage" && segments[1] == "emulated" -> true
            androidIndex == 2 && segments[0] == "storage" -> true
            androidIndex == 1 && segments[0] == "sdcard" -> true
            androidIndex == 4 && segments[0] == "mnt" && segments[1] == "user" -> true
            else -> false
        }
    }

    private fun isSymbolicLink(file: File): Boolean = try {
        val parent = file.parentFile ?: return false
        File(parent.canonicalFile, file.name).canonicalFile != file.absoluteFile
    } catch (_: IOException) {
        true
    }

    private companion object {
        const val MAX_SEARCH_NODES = 8_000
        const val MAX_SEARCH_QUEUE = 2_000
    }
}
