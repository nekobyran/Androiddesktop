package io.github.androiddesktop.files

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import rikka.shizuku.Shizuku
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.text.Collator
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.json.JSONObject

class AndroidFileManagerController(
    private val activity: Activity,
    private val shellProvider: () -> RestrictedStorageShell? = { null },
) {
    data class Location(
        val label: String,
        val glyph: String,
        val path: String,
        val restricted: Boolean = false,
    )

    data class FileEntry(
        val path: String,
        val name: String,
        val isDirectory: Boolean,
        val size: Long?,
        val modifiedAt: Long?,
        val hidden: Boolean,
        val readOnly: Boolean,
    )

    data class DirectoryListing(
        val path: String,
        val parentPath: String?,
        val entries: List<FileEntry>,
        val searchedNodes: Int? = null,
        val applicationDocuments: Boolean = false,
        val sortMode: SortState = SortState(),
    )

    /** 列表排序：名称 / 日期 / 大小 / 类型，可升降序。 */
    enum class SortField(val label: String) { Name("名称"), Date("日期"), Size("大小"), Type("类型") }
    data class SortState(val field: SortField = SortField.Name, val ascending: Boolean = true) {
        fun next(field: SortField): SortState =
            if (this.field == field) copy(ascending = !ascending) else SortState(field, true)
    }

    data class AccessState(
        val state: String,
        val backend: String,
        val uid: Int?,
        val message: String,
    ) {
        val granted: Boolean get() = state == "granted"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "androiddesktop-file-manager").apply { isDaemon = true }
    }
                private val accessListeners = CopyOnWriteArrayList<(AccessState) -> Unit>()
    private val pendingRestrictedOperations = ArrayList<PendingRestrictedOperation>()
    private val pendingPermissionCallbacks = ArrayList<(AccessState) -> Unit>()
    private var restrictedService: IRestrictedStorageService? = null
    private var bindingRestrictedService = false
    private var disposed = false

    @Suppress("DEPRECATION")
    val sharedRoot: File by lazy { Environment.getExternalStorageDirectory() }
    // Use the same root as direct listings even when Android aliases /data/user/0 to /data/data.
    val documentsRoot = File(activity.filesDir.canonicalFile, "documents")
    val desktopRoot = File(documentsRoot, "桌面")
    internal var desktopTrash: DesktopTrashSource? = null
    private val directoryListeners = mutableSetOf<(String) -> Unit>()

    internal fun addDirectoryListener(listener: (String) -> Unit) { directoryListeners += listener }
    internal fun removeDirectoryListener(listener: (String) -> Unit) { directoryListeners -= listener }
    internal fun directoryChanged(path: String) {
        fileIndex.requestRefresh(path)
        directoryListeners.toList().forEach { it(path) }
    }
    val aswDriveRoot: File by lazy { File(activity.filesDir.canonicalFile, "asw/prefix/drive_c").absoluteFile.normalize() }
    /** 需求 05：文件管理器的回收站。删除先移动到这里，清空或再次删除才真正落盘删除。 */
    val trashRoot: File by lazy { File(sharedRoot, ".androiddesktop-trash") }
    /** 回收站条目的原路径索引（键=回收站内绝对路径，值=原绝对路径）。 */
    private val trashIndexFile: File by lazy { File(activity.filesDir, "file-manager-trash.json") }

    init {
        ioExecutor.execute { documentsRoot.mkdirs() }
    }

    private val fileIndex = FileSearchIndex(activity, this)
    private val activeSearch = AtomicReference<CancellationSignal?>()
    private val searchExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "androiddesktop-file-search").apply { isDaemon = true }
    }

    val locations: List<Location>
        get() = listOf(
            Location("此电脑", "▣", sharedRoot.absolutePath),
            Location("下载", "↓", publicDirectory(Environment.DIRECTORY_DOWNLOADS)),
            Location("文档", "▤", publicDirectory(Environment.DIRECTORY_DOCUMENTS)),
            Location("应用文档", "▤", documentsRoot.absolutePath),
            Location("桌面文件", "▤", desktopRoot.absolutePath),
            Location("图片", "▧", publicDirectory(Environment.DIRECTORY_PICTURES)),
            Location("视频", "▶", publicDirectory(Environment.DIRECTORY_MOVIES)),
            Location("音乐", "♫", publicDirectory(Environment.DIRECTORY_MUSIC)),
            Location("Android/data", "◆", File(sharedRoot, "Android/data").absolutePath, restricted = true),
            Location("Android/obb", "◇", File(sharedRoot, "Android/obb").absolutePath, restricted = true),
        )

    /** 回收站只作为文件管理器的侧栏入口，不混进通用 locations（保存/解压目标等不该出现它）。 */
    val trashLocation: Location get() = Location("回收站", "♻", trashRoot.absolutePath)

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        val version = runCatching {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode.toInt()
            } else {
                activity.packageManager.getPackageInfo(activity.packageName, 0).versionCode
            }
        }.getOrDefault(1)
        val debuggable = activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        Shizuku.UserServiceArgs(
            ComponentName(activity.packageName, AndroidRestrictedStorageUserService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("restricted_storage")
            .debuggable(debuggable)
            .version(version)
    }

    private val bindTimeoutRunnable = Runnable {
        if (!bindingRestrictedService || restrictedService != null) return@Runnable
        bindingRestrictedService = false
        failPendingRestricted("Shizuku 文件服务启动超时，请确认 Shizuku 正在运行后重试")
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            mainHandler.removeCallbacks(bindTimeoutRunnable)
            restrictedService = IRestrictedStorageService.Stub.asInterface(binder)
            bindingRestrictedService = false
            drainPendingRestricted()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mainHandler.removeCallbacks(bindTimeoutRunnable)
            restrictedService = null
            bindingRestrictedService = false
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != REQUEST_SHIZUKU_PERMISSION) return@OnRequestPermissionResultListener
        val state = if (grantResult == PackageManager.PERMISSION_GRANTED) restrictedAccessState() else {
            restrictedAccessState().copy(
                state = "denied",
                backend = "shizuku",
                message = "Shizuku 权限已拒绝，可在 Shizuku 中重新授权 Androiddesktop",
            )
        }
        val callbacks = synchronized(pendingPermissionCallbacks) {
            pendingPermissionCallbacks.toList().also { pendingPermissionCallbacks.clear() }
        }
        callbacks.forEach { it(state) }
        notifyAccess(state)
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        mainHandler.removeCallbacks(bindTimeoutRunnable)
        restrictedService = null
        bindingRestrictedService = false
        failPendingRestricted("Shizuku 服务已停止，请重新启动后再试")
        notifyAccess(restrictedAccessState())
    }

    init {
        runCatching { Shizuku.addRequestPermissionResultListener(permissionListener) }
        runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
    }

    fun addAccessListener(listener: (AccessState) -> Unit) {
        accessListeners += listener
    }

    fun removeAccessListener(listener: (AccessState) -> Unit) {
        accessListeners -= listener
    }

    fun hasBroadStorageAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
            activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        else -> true
    }

    fun requestBroadStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val perApp = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${activity.packageName}"),
            )
            val launched = runCatching { activity.startActivity(perApp); true }.getOrDefault(false)
            if (!launched) runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            activity.requestPermissions(permissions, REQUEST_SHARED_STORAGE_PERMISSION)
        }
    }

    fun restrictedAccessState(): AccessState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && directRestrictedAccessAvailable()) {
            return AccessState("granted", "direct", null, "系统允许直接访问 Android 受限目录")
        }
        shellProvider()?.let { shell ->
            return if (shell.available) AccessState("granted", "shell", null, "已使用 ${shell.label} 文件通道")
            else AccessState("unavailable", "shell", null, "${shell.label} 通道未连接或未授权")
        }
        if (!shizukuBinderAlive()) {
            return AccessState(
                "unavailable",
                "none",
                null,
                "需要安装并启动 Shizuku；Android 11+ 可通过无线调试启动，无需 root",
            )
        }
        return try {
            when {
                Shizuku.isPreV11() -> AccessState("unavailable", "none", null, "当前 Shizuku API 版本过旧，请升级 Shizuku")
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> {
                    val uid = runCatching { Shizuku.getUid() }.getOrNull()
                    AccessState(
                        "granted",
                        if (uid == 0) "root" else "shizuku",
                        uid,
                        if (uid == 0) "已通过 Shizuku/Sui root 后端授权" else "已通过 Shizuku shell 后端授权",
                    )
                }
                Shizuku.shouldShowRequestPermissionRationale() -> AccessState(
                    "denied",
                    "shizuku",
                    null,
                    "Shizuku 权限已拒绝，请在 Shizuku 中重新授权 Androiddesktop",
                )
                else -> AccessState(
                    "permissionRequired",
                    "shizuku",
                    null,
                    "需要授予 Androiddesktop Shizuku 文件访问权限",
                )
            }
        } catch (error: RuntimeException) {
            AccessState("unavailable", "none", null, "无法连接 Shizuku：${error.javaClass.simpleName}")
        }
    }

    fun requestRestrictedAccess(callback: (AccessState) -> Unit) {
        val state = restrictedAccessState()
        if (state.granted || state.state == "unavailable" || state.state == "denied") {
            callback(state)
            notifyAccess(state)
            return
        }
        synchronized(pendingPermissionCallbacks) { pendingPermissionCallbacks += callback }
        runCatching { Shizuku.requestPermission(REQUEST_SHIZUKU_PERMISSION) }
            .onFailure {
                val failed = AccessState("unavailable", "none", null, "无法请求 Shizuku 权限：${it.javaClass.simpleName}")
                val callbacks = synchronized(pendingPermissionCallbacks) {
                    pendingPermissionCallbacks.toList().also { pendingPermissionCallbacks.clear() }
                }
                callbacks.forEach { item -> item(failed) }
                notifyAccess(failed)
            }
    }

    fun listDirectory(path: String, sort: SortState = SortState(), callback: (Result<DirectoryListing>) -> Unit) {
        if (isRestrictedPath(path) && !directRestrictedAccessAvailable()) {
            runRestricted(callback) { service -> parseListing(service.listDirectory(path), sort) }
            return
        }
        ioExecutor.execute {
            val result = runCatching { listDirect(path).withSort(sort) }
            mainHandler.post { callback(result) }
        }
    }

    /** Each new launcher query replaces the previous one, including an empty query. */
    fun searchEverywhere(query: String, callback: (Result<DirectoryListing>) -> Unit) {
        val signal = CancellationSignal()
        activeSearch.getAndSet(signal)?.cancel()
        val needle = query.trim().lowercase()
        searchExecutor.execute {
            if (signal.isCanceled) return@execute
            val result = runCatching {
                val matches = ArrayList<FileEntry>()
                if (needle.isNotEmpty()) {
                    if (documentsRoot.isDirectory) {
                        matches += searchDirect(documentsRoot.path, needle, signal).entries
                    }
                    signal.throwIfCanceled()
                    if (aswDriveRoot.isDirectory && aswDriveRoot.canRead()) {
                        matches += searchDirect(aswDriveRoot.path, needle, signal).entries
                    }
                    signal.throwIfCanceled()
                    val authorized = hasBroadStorageAccess()
                    fileIndex.checkPermission(authorized)
                    if (authorized && sharedRoot.isDirectory) {
                        matches += searchDirect(sharedRoot.path, needle, signal).entries
                    }
                }
                signal.throwIfCanceled()
                val ranked = matches.sortedWith(compareBy<FileEntry> {
                    val name = it.name.lowercase()
                    when {
                        name == needle -> 0
                        name.startsWith(needle) -> 1
                        else -> 2
                    }
                }.thenBy { it.name.length }.thenBy { it.path })
                DirectoryListing("", null, ranked.take(MAX_SEARCH_RESULTS))
            }
            mainHandler.post {
                if (activeSearch.compareAndSet(signal, null) && !disposed) {
                    callback(result)
                }
            }
        }
    }


    fun search(path: String, query: String, sort: SortState = SortState(), callback: (Result<DirectoryListing>) -> Unit) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            listDirectory(path, sort, callback)
            return
        }
        if (isRestrictedPath(path) && !directRestrictedAccessAvailable()) {
            runRestricted(callback) { service -> parseListing(service.searchDirectory(path, trimmed, MAX_SEARCH_RESULTS), sort) }
            return
        }
        ioExecutor.execute {
            val result = runCatching { searchDirect(path, trimmed).withSort(sort) }
            mainHandler.post { callback(result) }
        }
    }

    private fun writableDirectory(path: String): File {
        val dir = safeDirectFile(path)
        if (isInTrash(dir.path) || isRestrictedPath(dir.path)) throw IOException("请在普通可写目录中新建项目")
        if (isInsideSharedRoot(dir) && !hasBroadStorageAccess()) throw IOException("需要共享存储访问权限")
        if (dir == desktopRoot && !dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建桌面文件目录")
        if (!dir.isDirectory) throw IOException("目标目录不存在")
        return dir
    }

    internal fun createFile(parent: String, name: String, callback: (Result<File>) -> Unit) {
        ioExecutor.execute {
            val result = runCatching {
                val valid = validateChildName(name) ?: throw IOException("文件名无效")
                val file = File(writableDirectory(parent), valid)
                if (!file.createNewFile()) throw IOException("同名项目已存在")
                file
            }
            mainHandler.post { callback(result) }
        }
    }

    internal fun desktopArchiveSources(paths: List<String>, callback: (Result<List<FileEntry>>) -> Unit) {
        ioExecutor.execute {
            val result = runCatching {
                val directory = writableDirectory(desktopRoot.path)
                val sources = if (paths.isNotEmpty()) paths.distinct() else {
                    directory.listFiles()?.map { it.path }?.sorted() ?: throw IOException("无法读取桌面文件")
                }
                sources.map { path ->
                    val file = safeDirectFile(path)
                    if (!file.canRead() || isInTrash(file.path) || isRestrictedPath(file.path)) {
                        throw IOException("无法直接读取：${file.name}")
                    }
                    directEntry(file)
                }
            }
            mainHandler.post { callback(result) }
        }
    }

    fun createFolder(parentPath: String, name: String, checkSharedAccess: Boolean = false, callback: (Result<Unit>) -> Unit) {
        val safeName = validateChildName(name)
        if (safeName == null) {
            callback(Result.failure(IllegalArgumentException("文件夹名称无效")))
            return
        }
        val target = File(parentPath, safeName).absolutePath
        if (isRestrictedPath(parentPath) && !directRestrictedAccessAvailable()) {
            runRestricted(callback) { service -> service.createDirectory(target); Unit }
            return
        }
        ioExecutor.execute {
            val result = runCatching {
                val directory = safeDirectFile(target)
                if (checkSharedAccess && isInsideSharedRoot(directory) && !hasBroadStorageAccess() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    throw SecurityException("需要授予全部文件访问权限后才能写入共享存储")
                }
                if (directory.exists()) throw IOException("目标已存在")
                if (!directory.mkdir()) throw IOException("无法创建文件夹")
            }
            mainHandler.post { callback(result) }
        }
    }

    fun rename(entry: FileEntry, newName: String, callback: (Result<Unit>) -> Unit) {
        val safeName = validateChildName(newName)
        if (safeName == null) {
            callback(Result.failure(IllegalArgumentException("名称无效")))
            return
        }
        val parent = File(entry.path).parentFile ?: run {
            callback(Result.failure(IllegalArgumentException("缺少父目录")))
            return
        }
        val destination = File(parent, safeName).absolutePath
        if (isRestrictedPath(entry.path) && !directRestrictedAccessAvailable()) {
            runRestricted(callback) { service -> service.move(entry.path, destination); Unit }
            return
        }
        ioExecutor.execute {
            val result = runCatching {
                val source = safeDirectFile(entry.path)
                val target = safeDirectFile(destination)
                if (target.exists()) throw IOException("目标已存在")
                if (!source.renameTo(target)) throw IOException("重命名失败")
            }
            mainHandler.post { callback(result) }
        }
    }

    fun delete(entry: FileEntry, callback: (Result<Unit>) -> Unit) {
        if (isRestrictedPath(entry.path) && !directRestrictedAccessAvailable()) {
            // Android/data 与 obb 只能经 Shizuku 服务删除，无法移入普通回收站。
            runRestricted(callback) { service -> service.delete(entry.path); Unit }
            return
        }
        ioExecutor.execute {
            val result = runCatching { moveToTrash(safeDirectFile(entry.path)) }
            mainHandler.post { callback(result) }
        }
    }

    /** 是否位于回收站内；回收站内的删除才是永久删除。 */
    fun isInTrash(path: String): Boolean = runCatching {
        val root = trashRoot.canonicalPath
        val target = File(path).canonicalPath
        target == root || target.startsWith(root + File.separator)
    }.getOrDefault(false)

    /** Android 受限目录只能经 Shizuku 直接删除，无法移入普通回收站。 */
    fun deleteSkipsTrash(path: String): Boolean =
        isRestrictedPath(path) && !directRestrictedAccessAvailable()

    /**
     * 删除先移入回收站：同一存储卷优先 rename（瞬时、无拷贝），失败再回退复制后删除。
     * 回收站内部再次删除时直接落盘删除，避免无限递归搬家。
     */
    private fun moveToTrash(file: File) {
        if (!file.exists()) throw IOException("文件不存在")
        val root = trashRoot.canonicalFile
        // 回收站根目录本身不允许被删除，避免一次点击清空所有暂存内容。
        if (file.canonicalPath == root.path) throw IOException("回收站目录不能删除")
        // 回收站内（含子目录）的删除即永久删除，不再反复搬家。
        if (file.canonicalPath.startsWith(root.path + File.separator)) {
            dropTrashIndex(file)
            deleteDirect(file)
            return
        }
        if (!root.exists() && !root.mkdirs()) throw IOException("无法创建回收站目录")
        val target = uniqueTrashTarget(root, file)
        val origin = file.absolutePath
        if (!file.renameTo(target)) {
            val copied = if (file.isDirectory) file.copyRecursively(target, overwrite = false)
            else file.copyTo(target, overwrite = false).exists()
            if (!copied) throw IOException("移入回收站失败：${file.name}")
            deleteDirect(file)
        }
        putTrashIndex(target, origin)
    }

    /** 还原回收站条目到删除前的位置；同目录重名自动追加序号。 */
    fun restoreFromTrash(entry: FileEntry, callback: (Result<Unit>) -> Unit) {
        ioExecutor.execute {
            val result = runCatching {
                if (!isInTrash(entry.path)) throw IOException("该条目不在回收站内")
                val source = File(entry.path).canonicalFile
                if (!isInTrash(source.absolutePath)) throw SecurityException("回收站路径校验失败")
                if (!source.exists()) throw IOException("回收站条目已不存在")
                val origin = loadTrashIndex().optString(source.canonicalPath).takeIf { it.isNotBlank() }
                    ?: throw IOException("缺少原路径记录，请手动移回目标文件夹")
                val parent = normalizeRestoreParent(origin)
                val target = uniqueTrashTarget(parent, source, File(origin).name)
                if (!source.renameTo(target)) {
                    val copied = if (source.isDirectory) source.copyRecursively(target, overwrite = false)
                    else source.copyTo(target, overwrite = false).exists()
                    if (!copied) throw IOException("还原失败：${source.name}")
                    deleteDirect(source)
                }
                dropTrashIndex(source)
            }
            mainHandler.post { callback(result) }
        }
    }

    /** 还原目标必须落在本应用可直接访问的根目录内，避免索引被改写成越界路径。 */
    private fun normalizeRestoreParent(origin: String): File {
        val parent = File(origin).parentFile ?: throw IOException("原路径无效")
        if (!parent.isDirectory) throw IOException("原位置已不存在：${parent.absolutePath}")
        val canonical = parent.canonicalFile
        if (!isInsideDirectRoot(canonical)) throw SecurityException("拒绝还原到共享存储或应用文档范围外")
        return canonical
    }

    private fun loadTrashIndex(): JSONObject = runCatching {
        if (trashIndexFile.exists()) JSONObject(trashIndexFile.readText(Charsets.UTF_8)) else JSONObject()
    }.getOrDefault(JSONObject())

    private fun putTrashIndex(trashFile: File, origin: String) {
        runCatching {
            val index = loadTrashIndex().put(trashFile.canonicalPath, origin)
            trashIndexFile.writeText(index.toString(), Charsets.UTF_8)
        }
    }

    private fun dropTrashIndex(trashFile: File) {
        runCatching {
            val index = loadTrashIndex()
            index.remove(trashFile.canonicalPath)
            trashIndexFile.writeText(index.toString(), Charsets.UTF_8)
        }
    }

    /** 回收站重名追加序号；文件夹不按扩展名拆分，避免把 `name.ext` 改成 `name (1).ext`。 */
    private fun uniqueTrashTarget(root: File, source: File, desiredName: String = source.name): File {
        val name = desiredName.ifBlank { source.name }
        var candidate = File(root, name)
        if (!candidate.exists()) return candidate
        val base = if (source.isDirectory) name else name.substringBeforeLast('.', name)
        val extension = if (source.isDirectory) "" else name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var index = 1
        while (candidate.exists()) {
            candidate = File(root, "$base ($index)$extension")
            index++
        }
        return candidate
    }

    /** 复制到目标目录（同名时自动追加序号，不覆盖）。 */
    fun copy(sourcePath: String, destinationDirectory: String, callback: (Result<String>) -> Unit) =
        transfer(sourcePath, destinationDirectory, false, callback)

    /** API 只复制普通文件，采用与文件管理器相同的授权和唯一目标命名。 */
    fun copyFileForApi(sourcePath: String, destinationDirectory: String, callback: (Result<String>) -> Unit) =
        transfer(sourcePath, destinationDirectory, false, callback, apiFileOnly = true)

    /** 移动到目标目录；跨访问通道时完整复制后再删除源。 */
    fun move(sourcePath: String, destinationDirectory: String, callback: (Result<String>) -> Unit) =
        transfer(sourcePath, destinationDirectory, true, callback)

    private fun transfer(
        sourcePath: String, destinationDirectory: String, move: Boolean,
        callback: (Result<String>) -> Unit, apiFileOnly: Boolean = false,
    ) {
        val restrictedSource = isRestrictedPath(sourcePath) && !directRestrictedAccessAvailable()
        val restrictedTarget = isRestrictedPath(destinationDirectory) && !directRestrictedAccessAvailable()
        val action: (IRestrictedStorageService?) -> String = { service ->
            val source = if (restrictedSource) File(sourcePath).absoluteFile.normalize() else safeDirectFile(sourcePath)
            val directory = if (restrictedTarget) File(destinationDirectory).absoluteFile.normalize() else safeDirectFile(destinationDirectory)
            if (!apiFileOnly && !restrictedTarget && !directory.isDirectory) throw IOException("目标不是文件夹")
            val active = if (restrictedSource || restrictedTarget) service ?: throw IOException("受限文件服务未连接") else null
            if (apiFileOnly) {
                if (active is ShellRestrictedStorageService) throw IOException("复制暂不支持无线 ADB 或 Root 文件通道")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !hasBroadStorageAccess() &&
                    ((!restrictedSource && isInsideSharedRoot(source)) || (!restrictedTarget && isInsideSharedRoot(directory)))) {
                    throw SecurityException("需要授予全部文件访问权限后才能访问共享存储")
                }
            }
            if (apiFileOnly && !restrictedTarget && !directory.isDirectory) throw IOException("目标不是文件夹")
            val target = if (restrictedTarget) restrictedUniqueTarget(active!!, directory.path, source.name)
                else uniqueDestination(directory, source.name)
            val isDirectory = if (restrictedSource) restrictedEntryIsDirectory(active!!, source)
                else source.isDirectory.also { if (!source.exists()) throw IOException("源文件不存在") }
            if (apiFileOnly && (isDirectory || (!restrictedSource && !source.isFile))) {
                throw IllegalArgumentException("仅支持复制普通文件")
            }
            if (isDirectory && (target.path == source.path || target.path.startsWith(source.path + File.separator))) {
                throw IOException("不能将文件夹复制或移动到自身内部")
            }
            if (move && restrictedSource && restrictedTarget) {
                active!!.move(source.path, target.path)
            } else {
                copyTransferTree(active, source, target, restrictedSource, restrictedTarget, isDirectory)
                if (move) {
                    if (restrictedSource) active!!.delete(source.path) else deleteDirect(source)
                }
            }
            target.absolutePath
        }
        if (restrictedSource || restrictedTarget) runRestricted(callback) { service -> action(service) }
        else ioExecutor.execute {
            val result = runCatching { action(null) }
            mainHandler.post { callback(result) }
        }
    }

    private fun restrictedEntryIsDirectory(service: IRestrictedStorageService, source: File): Boolean {
        val restrictedRoots = listOf(File(sharedRoot, "Android/data"), File(sharedRoot, "Android/obb"))
        if (restrictedRoots.any { it.absoluteFile.normalize() == source }) {
            service.listDirectory(source.path)
            return true
        }
        val parent = source.parentFile ?: throw IOException("源路径无效")
        val entries = JSONObject(service.listDirectory(parent.path)).getJSONArray("entries")
        for (index in 0 until entries.length()) {
            val item = entries.getJSONObject(index)
            if (item.getString("name") == source.name) return item.getBoolean("isDirectory")
        }
        throw IOException("源文件不存在或当前通道不可见: ${source.path}")
    }

    private fun copyTransferTree(
        service: IRestrictedStorageService?, source: File, target: File,
        restrictedSource: Boolean, restrictedTarget: Boolean, directory: Boolean,
    ) {
        if (directory) {
            if (restrictedTarget) service!!.createDirectory(target.path)
            else if (!target.mkdir()) throw IOException("无法创建目标目录: ${target.path}")
            try {
                if (restrictedSource) {
                    val entries = JSONObject(service!!.listDirectory(source.path)).getJSONArray("entries")
                    for (index in 0 until entries.length()) {
                        val child = entries.getJSONObject(index)
                        val name = child.getString("name")
                        copyTransferTree(service, File(source, name), File(target, name), true, restrictedTarget, child.getBoolean("isDirectory"))
                    }
                } else {
                    val children = source.listFiles() ?: throw IOException("无法读取源目录: ${source.path}")
                    for (child in children) {
                        val safe = safeDirectFile(child.path)
                        if (safe != File(source.canonicalFile, child.name).absoluteFile) throw IOException("无法复制符号链接: ${child.path}")
                        copyTransferTree(service, safe, File(target, child.name), false, restrictedTarget, safe.isDirectory)
                    }
                }
            } catch (failure: Exception) {
                runCatching { if (restrictedTarget) service!!.delete(target.path) else deleteDirect(target) }
                throw failure
            }
            return
        }
        if (service is ShellRestrictedStorageService) {
            service.copyFile(source.path, target.path, restrictedSource, restrictedTarget)
        } else {
            var created = false
            try {
                val input = if (restrictedSource) ParcelFileDescriptor.AutoCloseInputStream(service!!.openRead(source.path))
                    else source.inputStream()
                input.use { stream ->
                    val output = if (restrictedTarget) ParcelFileDescriptor.AutoCloseOutputStream(service!!.openWrite(target.path))
                        else {
                            if (!target.createNewFile()) throw IOException("目标已存在")
                            created = true
                            target.outputStream()
                        }
                    created = true
                    output.use { stream.copyTo(it) }
                }
            } catch (failure: Exception) {
                if (created) runCatching { if (restrictedTarget) service!!.delete(target.path) else deleteDirect(target) }
                throw failure
            }
        }
    }

    private fun restrictedUniqueTarget(service: IRestrictedStorageService, directory: String, name: String): File {
        var candidate = File(directory, name)
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var index = 1
        while (service.canAccess(candidate.absolutePath)) {
            candidate = File(directory, "$base ($index)$extension")
            index++
        }
        return candidate
    }

    private fun uniqueDestination(directory: File, name: String): File {
        var candidate = File(directory, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var index = 1
        while (candidate.exists()) {
            candidate = File(directory, "$base ($index)$extension")
            index++
        }
        return candidate
    }

    fun prepareForOpen(entry: FileEntry, callback: (Result<File>) -> Unit) {
        if (entry.isDirectory) {
            callback(Result.failure(IllegalArgumentException("目录不能直接打开")))
            return
        }
        if (!isRestrictedPath(entry.path) || directRestrictedAccessAvailable()) {
            ioExecutor.execute {
                val result = runCatching {
                    val file = safeDirectFile(entry.path)
                    if (!file.isFile) throw IOException("文件不存在")
                    file
                }
                mainHandler.post { callback(result) }
            }
            return
        }
        runRestricted(callback) { service -> stageRestrictedFile(service, entry) }
    }

    /** Desktop references require a durable, directly readable source; cache staging cannot qualify. */
    fun resolveDesktopReference(path: String, callback: (Result<File>) -> Unit) {
        ioExecutor.execute {
            val result = runCatching {
                val file = safeDirectFile(path)
                if (!file.isFile || !file.canRead()) throw IOException("文件已移动或不可访问，无法建立或打开桌面引用")
                file
            }
            mainHandler.post { if (!disposed) callback(result) }
        }
    }

    fun resolveDroppedEntry(path: String, callback: (Result<FileEntry>) -> Unit) {
        ioExecutor.execute {
            val result = runCatching {
                val file = safeDirectFile(path)
                if (!file.exists() || !file.canRead()) throw IOException("文件已移动或不可访问")
                directEntry(file)
            }
            mainHandler.post { if (!disposed) callback(result) }
        }
    }

    fun refreshAccessState() {
        fileIndex.requestRefresh()
        notifyAccess(restrictedAccessState())
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        mainHandler.removeCallbacks(bindTimeoutRunnable)
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
        runCatching { restrictedService?.destroy() }
        restrictedService = null
        bindingRestrictedService = false
        failPendingRestricted("文件管理器已关闭")
        ioExecutor.shutdownNow()
        activeSearch.getAndSet(null)?.cancel()
        searchExecutor.shutdownNow()
        fileIndex.close()
    }

    private fun listDirect(path: String): DirectoryListing {
        val directory = if (path == desktopRoot.path) writableDirectory(path) else safeDirectFile(path)
        // 回收站目录按需创建，保证首次点开「回收站」不是一条「目录不存在」错误。
        val trashCanonical = trashRoot.canonicalPath
        if (directory.path == trashCanonical && !directory.exists() && hasBroadStorageAccess()) {
            if (!directory.mkdirs() && !directory.isDirectory) throw IOException("无法打开回收站目录")
        }
        if (isInsideSharedRoot(directory) && !hasBroadStorageAccess() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            throw SecurityException("需要授予全部文件访问权限后才能读取共享存储")
        }
        if (!directory.isDirectory) throw IOException(if (directory.exists()) "不是目录: ${directory.path}" else "目录不存在或无法访问: ${directory.path}")
        val trashPath = trashCanonical
        // 「此电脑」等目录里隐藏回收站实现目录，只在侧栏「回收站」入口可见。
        val entries = directory.listFiles()
            ?.filter { runCatching { it.canonicalPath }.getOrNull() != trashPath }
            ?.map(::directEntry)
            ?.sortedWith(entryComparator)
            ?: throw SecurityException("无法读取目录: ${directory.path}")
        val parent = directory.parentFile?.canonicalFile?.takeIf { isInsideDirectRoot(it) }?.absolutePath
        return DirectoryListing(directory.absolutePath, parent, entries, applicationDocuments = isInsideDocumentsRoot(directory))
    }

    private fun searchDirect(path: String, query: String, signal: CancellationSignal? = null): DirectoryListing {
        val root = safeDirectFile(path)
        if (isInsideSharedRoot(root) && !hasBroadStorageAccess() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            fileIndex.requestRefresh()
            throw SecurityException("需要授予全部文件访问权限后才能搜索共享存储")
        }
        if (!root.isDirectory) throw IOException(if (root.exists()) "不是目录: ${root.path}" else "目录不存在或无法访问: ${root.path}")
        if (!root.canRead()) throw SecurityException("无法读取搜索目录: ${root.path}")
        val started = if (io.github.androiddesktop.BuildConfig.DEBUG) android.os.SystemClock.elapsedRealtime() else 0L
        val indexed = try {
            fileIndex.search(root, query, MAX_SEARCH_RESULTS, signal)
        } catch (error: android.database.sqlite.SQLiteException) {
            android.util.Log.w("FileSearchIndex", "索引不可用，改用实时搜索，${error.javaClass.simpleName}")
            null
        }
        if (indexed != null) {
            reportSearch(started, indexed.size, true)
            val parent = root.parentFile?.canonicalFile?.takeIf { isInsideDirectRoot(it) }?.absolutePath
            return DirectoryListing(root.absolutePath, parent, indexed.map(::directEntry), applicationDocuments = isInsideDocumentsRoot(root))
        }
        val needle = query.lowercase()
        val queue = ArrayDeque<File>()
        val results = ArrayList<FileEntry>()
        val trashPath = trashRoot.canonicalPath
        queue.add(root)
        var scanned = 0
        while (queue.isNotEmpty() && results.size < MAX_SEARCH_RESULTS && scanned < MAX_SEARCH_NODES) {
            signal?.throwIfCanceled()
            val directory = queue.removeFirst()
            val children = directory.listFiles() ?: if (directory == root) {
                throw SecurityException("无法读取搜索目录: ${directory.path}")
            } else continue
            for (child in children) {
                signal?.throwIfCanceled()
                if (++scanned > MAX_SEARCH_NODES) break
                if (runCatching { child.canonicalPath }.getOrNull() == trashPath) continue
                val safe = runCatching { child.canonicalFile }.getOrNull() ?: continue
                if (!isInsideDirectRoot(safe)) continue
                if (child.name.lowercase().contains(needle)) results += directEntry(child)
                if (child.isDirectory && queue.size < MAX_SEARCH_QUEUE) queue.addLast(child)
                if (results.size >= MAX_SEARCH_RESULTS) break
            }
        }
        val parent = root.parentFile?.canonicalFile?.takeIf { isInsideDirectRoot(it) }?.absolutePath
        reportSearch(started, results.size, false)
        return DirectoryListing(root.absolutePath, parent, results.sortedWith(entryComparator), scanned,
            applicationDocuments = isInsideDocumentsRoot(root))
    }

    private fun reportSearch(started: Long, candidates: Int, indexed: Boolean) {
        if (io.github.androiddesktop.BuildConfig.DEBUG) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            android.util.Log.d("FileSearchIndex", "elapsedMs=$elapsed candidates=$candidates indexed=$indexed")
        }
    }

    private fun directEntry(file: File): FileEntry = FileEntry(
        path = file.absolutePath,
        name = file.name,
        isDirectory = file.isDirectory,
        size = if (file.isFile) file.length() else null,
        modifiedAt = file.lastModified().takeIf { it > 0L },
        hidden = file.name.startsWith('.'),
        readOnly = !file.canWrite(),
    )

    private fun parseListing(raw: String, sort: SortState = SortState()): DirectoryListing {
        val json = JSONObject(raw)
        val array = json.getJSONArray("entries")
        val entries = ArrayList<FileEntry>(array.length())
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            entries += FileEntry(
                path = item.getString("path"),
                name = item.getString("name"),
                isDirectory = item.optBoolean("isDirectory"),
                size = if (item.isNull("size")) null else item.optLong("size"),
                modifiedAt = if (item.isNull("modifiedAt")) null else item.optLong("modifiedAt"),
                hidden = item.optBoolean("hidden"),
                readOnly = item.optBoolean("readOnly"),
            )
        }
        return DirectoryListing(
            path = json.getString("path"),
            parentPath = if (json.isNull("parentPath")) null else json.optString("parentPath").takeIf { it.isNotBlank() },
            entries = sortEntries(entries, sort),
            searchedNodes = if (json.has("searchedNodes")) json.optInt("searchedNodes") else null,
            sortMode = sort,
        )
    }

    private fun DirectoryListing.withSort(sort: SortState): DirectoryListing =
        copy(entries = sortEntries(entries, sort), sortMode = sort)

    private fun stageRestrictedFile(service: IRestrictedStorageService, entry: FileEntry): File {
        val size = entry.size
        if (size != null && size > MAX_STAGE_BYTES) throw IOException("文件超过 ${MAX_STAGE_BYTES / (1024 * 1024)} MiB，无法临时打开")
        val cacheDirectory = File(activity.cacheDir, "file_manager_open")
        if (!cacheDirectory.isDirectory && !cacheDirectory.mkdirs()) throw IOException("无法创建文件预览缓存")
        val cleanName = entry.name.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "file" }
        val staging = File(cacheDirectory, UUID.randomUUID().toString())
        if (!staging.mkdir()) throw IOException("无法创建文件预览目录")
        val target = File(staging, cleanName)
        val temporary = File(staging, ".${target.name}.part")
        if (temporary.exists()) temporary.delete()
        service.openRead(entry.path).use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { rawInput ->
                BufferedInputStream(rawInput).use { input ->
                    BufferedOutputStream(FileOutputStream(temporary)).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_STAGE_BYTES) throw IOException("文件超过临时打开限制")
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
        }
        if (target.exists() && !target.delete()) throw IOException("无法替换文件预览缓存")
        if (!temporary.renameTo(target)) throw IOException("无法提交文件预览缓存")
        return target
    }

    private fun currentRestrictedService(): IRestrictedStorageService? {
        val shell = shellProvider() ?: return restrictedService
        return if (shell.available) ShellRestrictedStorageService(shell, sharedRoot, activity.externalCacheDir) else null
    }

    private fun <T> runRestricted(callback: (Result<T>) -> Unit, action: (IRestrictedStorageService) -> T) {
        val state = restrictedAccessState()
        if (!state.granted) {
            callback(Result.failure(SecurityException(state.message)))
            return
        }
        if (state.backend == "shell") {
            val service = currentRestrictedService()
            if (service == null) { callback(Result.failure(IOException("受限文件通道已断开"))); return }
            ioExecutor.execute {
                val result = runCatching { action(service) }
                mainHandler.post { if (!disposed) callback(result) }
            }
            return
        }
        if (state.backend == "direct") {
            callback(Result.failure(IllegalStateException("当前系统应走直接文件访问路径")))
            return
        }
                                val operation = PendingRestrictedOperation(
            execute = { service ->
                ioExecutor.execute {
                    val result = runCatching { action(service) }
                    mainHandler.post { callback(result) }
                }
            },
            fail = { message ->
                mainHandler.post {
                    callback(Result.failure(SecurityException(message)))
                }
            },
        )
        val service = restrictedService
        if (service != null) {
            operation.execute(service)
            return
        }
        synchronized(pendingRestrictedOperations) { pendingRestrictedOperations += operation }
        bindRestrictedServiceIfNeeded()
    }

    private fun bindRestrictedServiceIfNeeded() {
        if (restrictedService != null || bindingRestrictedService || disposed) return
        if (!shizukuBinderAlive()) {
            failPendingRestricted("Shizuku 服务未运行")
            return
        }
        try {
            bindingRestrictedService = true
            mainHandler.removeCallbacks(bindTimeoutRunnable)
            mainHandler.postDelayed(bindTimeoutRunnable, RESTRICTED_BIND_TIMEOUT_MS)
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (error: RuntimeException) {
            bindingRestrictedService = false
            failPendingRestricted("无法启动 Shizuku 文件服务：${error.javaClass.simpleName}")
        }
    }

    private fun drainPendingRestricted() {
        val service = restrictedService ?: return
        val operations = synchronized(pendingRestrictedOperations) {
            pendingRestrictedOperations.toList().also { pendingRestrictedOperations.clear() }
        }
                                operations.forEach { it.execute(service) }
    }

    private fun failPendingRestricted(message: String) {
        val operations = synchronized(pendingRestrictedOperations) {
            pendingRestrictedOperations.toList().also { pendingRestrictedOperations.clear() }
        }
        operations.forEach { it.fail(message) }
        if (operations.isNotEmpty()) notifyAccess(AccessState("unavailable", "none", null, message))
    }

    private fun notifyAccess(state: AccessState) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            accessListeners.forEach { it(state) }
        } else {
            mainHandler.post { accessListeners.forEach { it(state) } }
        }
    }

    private fun safeDirectFile(path: String): File {
        if (path.isBlank() || path.indexOf('\u0000') >= 0) throw IllegalArgumentException("文件路径无效")
        val file = File(path).canonicalFile
        if (!isInsideDirectRoot(file)) throw SecurityException("拒绝访问共享存储、应用文档和 ASW C 盘范围外的路径")
        return file
    }

    private fun isInsideSharedRoot(file: File): Boolean {
        val root = sharedRoot.canonicalFile
        return file == root || file.path.startsWith(root.path + File.separator)
    }

    private fun isInsideDocumentsRoot(file: File): Boolean {
        val root = documentsRoot.canonicalFile
        return file == root || file.path.startsWith(root.path + File.separator)
    }

    fun isAswDrivePath(path: String): Boolean {
        val root = aswDriveRoot.path
        val target = runCatching { File(path).canonicalPath }.getOrNull() ?: return false
        return target == root || target.startsWith(root + File.separator)
    }

    private val directRoots by lazy {
        listOf(sharedRoot.canonicalPath, documentsRoot.canonicalPath, aswDriveRoot.path).map { it to (it + File.separator) }
    }

    private fun isInsideDirectRoot(file: File): Boolean = directRoots.any { (path, prefix) ->
        file.path == path || file.path.startsWith(prefix)
    }

    private fun deleteDirect(file: File) {
        if (!file.exists()) throw IOException("文件不存在")
        if (file.isDirectory) {
            val children = file.listFiles() ?: throw IOException("无法读取目录")
            children.forEach { child ->
                val safeChild = child.canonicalFile
                if (!isInsideDirectRoot(safeChild)) throw SecurityException("拒绝越出共享存储、应用文档或 ASW C 盘")
                deleteDirect(safeChild)
            }
        }
        if (!file.delete()) throw IOException("删除失败: ${file.name}")
    }

    private fun validateChildName(name: String): String? {
        val value = name.trim()
        if (value.isEmpty() || value == "." || value == "..") return null
        if (value.length > 180 || value.any { it == '/' || it == '\\' || it == '\u0000' }) return null
        return value
    }

    private fun directRestrictedAccessAvailable(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return false
        return try {
            val root = File(sharedRoot, "Android/data")
            root.isDirectory && root.listFiles() != null
        } catch (_: RuntimeException) {
            false
        }
    }

    fun isRestrictedPath(source: String): Boolean {
        if (isAswDrivePath(source) || runCatching { isInsideDocumentsRoot(File(source).canonicalFile) }.getOrDefault(false)) return false
        val path = source.replace('\\', '/').trimEnd('/')
        return listOf("/Android/data", "/Android/obb").any { path.endsWith(it) || path.contains("$it/") }
    }

    private fun shizukuBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: RuntimeException) {
        false
    }

    @Suppress("DEPRECATION")
    private fun publicDirectory(type: String): String = Environment.getExternalStoragePublicDirectory(type).absolutePath

    private val entryComparator: Comparator<FileEntry> by lazy {
        val collator = Collator.getInstance()
        compareByDescending<FileEntry> { it.isDirectory }.thenComparator { left, right -> collator.compare(left.name, right.name) }
    }

    /** 文件夹始终在前，再按所选字段升降序排列。 */
    private fun sortEntries(entries: List<FileEntry>, sort: SortState): List<FileEntry> {
        val collator = Collator.getInstance()
        val fieldComparator: Comparator<FileEntry> = when (sort.field) {
            SortField.Name -> Comparator { a, b -> collator.compare(a.name, b.name) }
            SortField.Date -> compareBy<FileEntry> { it.modifiedAt ?: 0L }
            SortField.Size -> compareBy<FileEntry> { it.size ?: -1L }
            SortField.Type -> Comparator { a, b ->
                val ta = if (a.isDirectory) "" else FileFormatRegistry.extension(a.name)
                val tb = if (b.isDirectory) "" else FileFormatRegistry.extension(b.name)
                val byType = collator.compare(ta, tb)
                if (byType != 0) byType else collator.compare(a.name, b.name)
            }
        }
        val directional = if (sort.ascending) fieldComparator else fieldComparator.reversed()
        return entries.sortedWith(compareByDescending<FileEntry> { it.isDirectory }.then(directional))
    }

                private data class PendingRestrictedOperation(
        val execute: (IRestrictedStorageService) -> Unit,
        val fail: (String) -> Unit,
    )

    companion object {
        const val REQUEST_SHARED_STORAGE_PERMISSION = 0x46A1
        private const val REQUEST_SHIZUKU_PERMISSION = 0x4E53
        private const val RESTRICTED_BIND_TIMEOUT_MS = 10_000L
        private const val MAX_SEARCH_RESULTS = 240
        private const val MAX_SEARCH_NODES = 8_000
        private const val MAX_SEARCH_QUEUE = 2_000
        private const val MAX_STAGE_BYTES = 512L * 1024 * 1024
    }
}
