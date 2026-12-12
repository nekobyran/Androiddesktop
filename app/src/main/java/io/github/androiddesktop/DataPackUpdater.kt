package io.github.androiddesktop

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File

/** 兼容已启用的本地壁纸、配置及离线文档。 */
class DataPackUpdater(context: Context) {
    private val root = File(context.filesDir, "datapacks")

    fun activeDir(): File? {
        val pointer = File(root, "active.json")
        if (!pointer.isFile) return null
        val current = runCatching { JSONObject(pointer.readText()).optString("current") }.getOrNull() ?: return null
        val name = versionDirectoryName(current) ?: return null
        return confinedChild(File(root, "versions"), name)?.takeIf { it.isDirectory }
    }


    /** 读取数据包内的配置对象（config/app.json），供桌面功能按需读取。 */
    fun readConfig(): JSONObject? {
        val dir = activeDir() ?: return null
        val file = File(dir, "config/app.json")
        if (!file.isFile) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    /**
     * 解析数据包内相对资源路径：优先 activeDir/relPath，存在则返回文件，否则 null。
     * 只读取当前生效版本，未安装数据包时一律返回 null，不改动全局 assets 加载方式。
     */
    fun resolveAsset(relPath: String): File? {
        val rel = normalizeRel(relPath) ?: return null
        val dir = activeDir() ?: return null
        return File(dir, rel).takeIf { it.isFile }
    }

    /**
     * 数据包是否覆盖了某资源：与 [resolveAsset] 一致，但语义上强调“覆盖”，
     * 返回非空即表示应使用该文件替换内置资源。
     */
    fun activeOverrideFor(relPath: String): File? = resolveAsset(relPath)

    /** 规范化数据包内相对路径；拒绝绝对路径与路径穿越。 */
    private fun normalizeRel(relPath: String): String? {
        val rel = relPath.trim().replace('\\', '/').trimStart('/')
        if (rel.isEmpty() || rel.contains("..")) return null
        return rel
    }

    companion object {
        /** 返回可用于单个文件名的版本标签。 */
        fun safeVersion(version: String): String = versionDirectoryName(version) ?: "unknown"

        private fun versionDirectoryName(version: String): String? =
            version.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
                .takeUnless { it.isEmpty() || it == "." || it == ".." }

        /** 仅接受命名位置和解析位置都指向目标目录直接子项的路径。 */
        private fun confinedChild(directory: File, name: String): File? {
            val file = File(directory, name).absoluteFile
            if (name.isEmpty() || file.parentFile != directory.absoluteFile) return null
            return runCatching {
                val attributes = try {
                    Os.lstat(file.path)
                } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.ENOENT) throw error
                    null
                }
                if (attributes != null && OsConstants.S_ISLNK(attributes.st_mode)) return@runCatching null
                val resolved = file.canonicalFile
                file.takeIf { resolved.parentFile == directory.canonicalFile && resolved.name == name }
            }.getOrNull()
        }

        /**
         * 点分段版本比较：数字段按数值比较，非数字段按字符串比较。
         * 比较结果 > 0 表示 [a] 更新。
         */
        fun compareVersion(a: String, b: String): Int {
            if (a.isEmpty() && b.isEmpty()) return 0
            if (b.isEmpty()) return 1
            if (a.isEmpty()) return -1
            val left = a.split('.', '-', '_')
            val right = b.split('.', '-', '_')
            val size = maxOf(left.size, right.size)
            for (index in 0 until size) {
                val l = left.getOrNull(index) ?: "0"
                val r = right.getOrNull(index) ?: "0"
                val ln = l.toLongOrNull()
                val rn = r.toLongOrNull()
                val compared = when {
                    ln != null && rn != null -> ln.compareTo(rn)
                    else -> l.compareTo(r, ignoreCase = true)
                }
                if (compared != 0) return compared
            }
            return 0
        }
    }
}
