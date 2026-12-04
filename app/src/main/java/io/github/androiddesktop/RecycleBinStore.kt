package io.github.androiddesktop

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 桌面回收站（需求 05）。
 *
 * 被「删除」的桌面项目先进入回收站，屏幕上的图标消失但源文件保持原样；只有清空回收站或
 * 单项永久删除时才真正处理底层数据。区分两种删除：
 *  - 删除快捷方式：仅移除桌面条目，永远不动磁盘文件（默认行为）；
 *  - 删除源文件：仅当该文件是 App 自己导入的「受管副本」（位于本应用 cache 的
 *    file_manager_open 目录）时才允许，且必须由调用方二次确认（[permanentlyDelete] 的
 *    deleteSource 参数），防止误删用户原始数据。
 */
class RecycleBinStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = AtomicFile(File(appContext.filesDir, "desktop/recycle-bin.json"))
    /** 回收站图标位置与桌面条目分开存放，避免重写条目 JSON。 */
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 读取回收站图标位置（桌面层内的左上角坐标）；没有保存过时返回 null。 */
    fun iconPosition(): Pair<Int, Int>? {
        if (!prefs.contains(KEY_POS_X) || !prefs.contains(KEY_POS_Y)) return null
        return prefs.getInt(KEY_POS_X, 0) to prefs.getInt(KEY_POS_Y, 0)
    }

    /** 保存回收站图标位置（桌面层内的左上角坐标）。 */
    fun saveIconPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_POS_X, x).putInt(KEY_POS_Y, y).apply()
    }

    data class Entry(
        val id: String,
        val title: String,
        val kind: DesktopItemKind,
        val packageName: String,
        val filePath: String?,
        val userId: Int,
        val deletedAt: Long,
        /** 删除时所属的桌面文件夹 id；根条目为 null。用于整folder结构还原。 */
        val parentFolderId: String? = null,
    )

    @Synchronized
    fun load(): List<Entry> {
        if (!file.baseFile.exists()) return emptyList()
        val text = runCatching {
            file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull().orEmpty()
        if (text.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(text)
            List(array.length()) { index ->
                val obj = array.getJSONObject(index)
                Entry(
                    id = obj.getString("id"),
                    title = obj.optString("title"),
                    kind = runCatching { DesktopItemKind.valueOf(obj.optString("kind", "File")) }
                        .getOrDefault(DesktopItemKind.File),
                    packageName = obj.optString("packageName"),
                    filePath = obj.optString("filePath").takeIf { it.isNotEmpty() },
                    userId = obj.optInt("userId", 0),
                    deletedAt = obj.optLong("deletedAt", 0L),
                    // 旧 JSON 没有该字段：optString 返回空串，这里统一视为 null（根条目）。
                    parentFolderId = obj.optString("parentFolderId")
                        .takeIf { it.isNotEmpty() && it != "null" },
                )
            }
        }.getOrDefault(emptyList())
    }

    /** 把桌面条目移入回收站；只记录引用，不触碰源文件。 */
    @Synchronized
    fun addRecords(records: Collection<DesktopItemRecord>) {
        if (records.isEmpty()) return
        val current = load().toMutableList()
        val now = System.currentTimeMillis()
        records.forEach { record ->
            current.removeAll { it.id == record.id }
            current += Entry(
                id = record.id,
                title = record.title,
                kind = record.kind,
                packageName = record.packageName,
                filePath = record.filePath,
                userId = record.userId,
                deletedAt = now,
                parentFolderId = record.parentFolderId,
            )
        }
        write(current)
    }

    @Synchronized
    fun removeEntry(id: String): Entry? {
        val current = load().toMutableList()
        val removed = current.firstOrNull { it.id == id } ?: return null
        current.removeAll { it.id == id }
        write(current)
        return removed
    }

    /** 批量移除回收站条目并一次性落盘；返回实际移除的条目。 */
    @Synchronized
    fun removeEntries(ids: Collection<String>): List<Entry> {
        if (ids.isEmpty()) return emptyList()
        val idSet = ids.toSet()
        val current = load().toMutableList()
        val removed = current.filter { it.id in idSet }
        if (removed.isEmpty()) return emptyList()
        current.removeAll { it.id in idSet }
        write(current)
        return removed
    }

    /** 回收站内以 [id] 为根的全部条目（含自身与全部子孙），供整文件夹还原/永久删除使用。 */
    fun subtreeEntries(id: String): List<Entry> {
        val entries = load()
        val ids = subtreeIds(entries, id)
        return entries.filter { it.id in ids }
    }

    /**
     * 永久删除一条回收站条目。[deleteSource] 仅在文件为受管副本时才生效，
     * 返回是否真的删除了底层文件（供界面提示）。
     *
     * 若 [id] 是文件夹，则连同回收站内的全部子孙一起移除，避免留下孤儿条目。
     */
    @Synchronized
    fun permanentlyDelete(id: String, deleteSource: Boolean = false): Boolean {
        val removed = removeEntries(subtreeIds(load(), id))
        if (!deleteSource) return false
        var deleted = false
        removed.filter { it.kind == DesktopItemKind.File }.forEach { entry ->
            if (deleteManagedSource(entry.filePath)) deleted = true
        }
        return deleted
    }

    /** 清空回收站，返回被真删除的受管副本数量。 */
    @Synchronized
    fun empty(deleteManagedCopies: Boolean = true): Int {
        val current = load()
        var deleted = 0
        current.forEach { entry ->
            if (deleteManagedCopies && entry.kind == DesktopItemKind.File && deleteManagedSource(entry.filePath)) {
                deleted++
            }
        }
        write(emptyList())
        return deleted
    }

    fun isManagedCopy(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return runCatching {
            val managedRoot = File(appContext.cacheDir, "file_manager_open").canonicalPath + File.separator
            File(path).canonicalPath.startsWith(managedRoot)
        }.getOrDefault(false)
    }

    private fun deleteManagedSource(path: String?): Boolean {
        if (!isManagedCopy(path)) return false
        return runCatching { File(requireNotNull(path)).delete() }.getOrDefault(false)
    }

    /** 从 [entries] 里按 parentFolderId 广度展开 [id] 的全部子孙 id（含自身）。 */
    private fun subtreeIds(entries: List<Entry>, id: String): Set<String> {
        if (entries.none { it.id == id }) return emptySet()
        val result = linkedSetOf(id)
        var frontier = listOf(id)
        while (frontier.isNotEmpty()) {
            val children = entries.filter { entry ->
                val parent = entry.parentFolderId
                parent != null && parent in frontier
            }
            frontier = children.map { it.id }.filter { result.add(it) }
        }
        return result
    }

    private fun write(entries: List<Entry>) {
        file.baseFile.parentFile?.mkdirs()
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().apply {
                put("id", entry.id)
                put("title", entry.title)
                put("kind", entry.kind.name)
                put("packageName", entry.packageName)
                put("filePath", entry.filePath.orEmpty())
                put("userId", entry.userId)
                put("deletedAt", entry.deletedAt)
                put("parentFolderId", entry.parentFolderId.orEmpty())
            })
        }
        val output = file.startWrite()
        try {
            output.write(array.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    companion object {
        /** 桌面回收站图标的保留 id，不与真实条目冲突。 */
        const val ICON_ID = "__recycle_bin__"

        /** 回收站是独立桌面系统对象；只按稳定保留 id 识别，不匹配标题或包名。 */
        fun isSystemObjectId(id: String): Boolean = id == ICON_ID

        private const val PREFS_NAME = "androiddesktop.recycle-bin.v1"
        private const val KEY_POS_X = "recycle_bin_pos_x"
        private const val KEY_POS_Y = "recycle_bin_pos_y"
    }
}
