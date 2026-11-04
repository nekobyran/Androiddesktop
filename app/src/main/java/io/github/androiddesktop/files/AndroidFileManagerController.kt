package io.github.androiddesktop.files

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.json.JSONObject

class AndroidFileManagerController(private val activity: Activity) {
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
    )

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
    val documentsRoot = File(activity.filesDir, "documents")

    init {
        ioExecutor.execute { documentsRoot.mkdirs() }
    }

    val locations: List<Location>
        get() = listOf(
            Location("此电脑", "▣", sharedRoot.absolutePath),
            Location("下载", "↓", publicDirectory(Environment.DIRECTORY_DOWNLOADS)),
            Location("文档", "▤", publicDirectory(Environment.DIRECTORY_DOCUMENTS)),
            Location("应用文档", "▤", documentsRoot.absolutePath),
            Location("图片", "▧", publicDirectory(Environment.DIRECTORY_PICTURES)),
            Location("视频", "▶", publicDirectory(Environment.DIRECTORY_MOVIES)),
            Location("音乐", "♫", publicDirectory(Environment.DIRECTORY_MUSIC)),
            Location("Android/data", "◆", File(sharedRoot, "Android/data").absolutePath, restricted = true),
            Location("Android/obb", "◇", File(sharedRoot, "Android/obb").absolutePath, restricted = true),
        )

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

    fun listDirectory(path: String, callback: (Result<DirectoryListing>) -> Unit) {
        if (isRestrictedPath(path) && !directRestrictedAccessAvailable()) {
            runRestricted(callback) { service -> parseListing(service.listDirectory(path)) }
            return
        }
        ioExecutor.execute {
            val result = runCatching { listDirect(path) }
            mainHandler.post { callback(result) }
        }
    }

    fun search(path: String, query: String, callback: (Result<DirectoryListing>) -> Unit) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            listDirectory(path, callback)
            return
        }
        if (isRestrictedPath(path) && !directRestrictedAccessAvailable()) {
            runRestricted(callback) { service -> parseListing(service.searchDirectory(path, trimmed, MAX_SEARCH_RESULTS)) }
            return
        }
        ioExecutor.execute {
            val result = runCatching { searchDirect(path, trimmed) }
            mainHandler.post { callback(result) }
        }
    }

    fun createFolder(parentPath: String, name: String, callback: (Result<Unit>) -> Unit) {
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
            runRestricted(callback) { service -> service.delete(entry.path); Unit }
            return
        }
        ioExecutor.execute {
            val result = runCatching { deleteDirect(safeDirectFile(entry.path)) }
            mainHandler.post { callback(result) }
        }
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
    }

    private fun listDirect(path: String): DirectoryListing {
        val directory = safeDirectFile(path)
        if (isInsideSharedRoot(directory) && !hasBroadStorageAccess() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            throw SecurityException("需要授予全部文件访问权限后才能读取共享存储")
        }
        if (!directory.isDirectory) throw IOException("目录不存在: ${directory.path}")
        val entries = directory.listFiles()?.map(::directEntry)
            ?.sortedWith(entryComparator)
            ?: throw SecurityException("无法读取目录: ${directory.path}")
        val parent = directory.parentFile?.canonicalFile?.takeIf { isInsideDirectRoot(it) }?.absolutePath
        return DirectoryListing(directory.absolutePath, parent, entries, applicationDocuments = !isInsideSharedRoot(directory))
    }

    private fun searchDirect(path: String, query: String): DirectoryListing {
        val root = safeDirectFile(path)
        if (isInsideSharedRoot(root) && !hasBroadStorageAccess() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            throw SecurityException("需要授予全部文件访问权限后才能搜索共享存储")
        }
        if (!root.isDirectory) throw IOException("目录不存在: ${root.path}")
        val needle = query.lowercase()
        val queue = ArrayDeque<File>()
        val results = ArrayList<FileEntry>()
        queue.add(root)
        var scanned = 0
        while (queue.isNotEmpty() && results.size < MAX_SEARCH_RESULTS && scanned < MAX_SEARCH_NODES) {
            val directory = queue.removeFirst()
            val children = directory.listFiles() ?: continue
            for (child in children) {
                if (++scanned > MAX_SEARCH_NODES) break
                val safe = runCatching { child.canonicalFile }.getOrNull() ?: continue
                if (!isInsideDirectRoot(safe)) continue
                if (child.name.lowercase().contains(needle)) results += directEntry(child)
                if (child.isDirectory && queue.size < MAX_SEARCH_QUEUE) queue.addLast(child)
                if (results.size >= MAX_SEARCH_RESULTS) break
            }
        }
        val parent = root.parentFile?.canonicalFile?.takeIf { isInsideDirectRoot(it) }?.absolutePath
        return DirectoryListing(root.absolutePath, parent, results.sortedWith(entryComparator), scanned,
            applicationDocuments = !isInsideSharedRoot(root))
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

    private fun parseListing(raw: String): DirectoryListing {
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
            entries = entries,
            searchedNodes = if (json.has("searchedNodes")) json.optInt("searchedNodes") else null,
        )
    }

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

    private fun <T> runRestricted(callback: (Result<T>) -> Unit, action: (IRestrictedStorageService) -> T) {
        val state = restrictedAccessState()
        if (!state.granted) {
            callback(Result.failure(SecurityException(state.message)))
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
        if (!isInsideDirectRoot(file)) throw SecurityException("拒绝访问共享存储和应用文档范围外的路径")
        return file
    }

    private fun isInsideSharedRoot(file: File): Boolean {
        val root = sharedRoot.canonicalFile
        return file == root || file.path.startsWith(root.path + File.separator)
    }

    private val directRoots by lazy {
        listOf(sharedRoot.canonicalPath, documentsRoot.canonicalPath).map { it to (it + File.separator) }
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
                if (!isInsideDirectRoot(safeChild)) throw SecurityException("拒绝越出共享存储或应用文档")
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

    private fun isRestrictedPath(source: String): Boolean {
        val path = source.replace('\\', '/')
        return path.contains("/Android/data") || path.contains("/Android/obb")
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
