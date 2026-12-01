package io.github.androiddesktop

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import io.github.androiddesktop.files.FileApplicationRouter
import java.io.File
import java.util.concurrent.Executors

data class DesktopDocumentRequest(
    val source: Uri,
    val title: String,
    val mimeType: String,
    val packageName: String,
    val component: ComponentName? = null,
    val appLabel: String = packageName,
)

/** Owns the exact URI grants associated with each desktop window. */
class DesktopFileDropController(
    private val activity: Activity,
    private val onOpenDesktopDocument: ((DesktopDocumentRequest) -> Boolean)? = null,
) {
    private data class SourceGrant(val packageName: String, val uri: Uri)
    private class SourceUsage(val grantedHere: Boolean, var windows: Int = 1)
    private data class Grant(val packageName: String, val uri: Uri, val intent: Intent, val source: SourceGrant?)
    private class InitialDocument(val request: DesktopDocumentRequest, val grant: Grant) {
        var launchedOn: Int? = null
    }
    internal var grantObserver: ((Uri) -> Unit)? = null
    private val lock = Any()
    private val grants = mutableMapOf<Int, MutableList<Grant>>()
    private val sourceUsers = mutableMapOf<SourceGrant, SourceUsage>()
    private val initialDocuments = mutableMapOf<Int, InitialDocument>()
    private val closedWindows = mutableSetOf<Int>()
    private var disposed = false
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val core by lazy { PrivilegedCoreClient(activity.applicationContext) }

    private fun createIntent(uri: Uri, request: DesktopDocumentRequest): Intent {
        val mime = request.mimeType
        val send = Intent(Intent.ACTION_SEND).apply { type = mime; putExtra(Intent.EXTRA_STREAM, uri) }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        val candidates = if (request.component == null) sequenceOf(view, send) else sequenceOf(view)
        val intent = candidates.mapNotNull { candidate ->
            candidate.setPackage(request.packageName)
            val handler = activity.packageManager.queryIntentActivities(candidate, 0).firstOrNull {
                val info = it.activityInfo
                info.exported && info.packageName == request.packageName &&
                    (request.component == null || request.component == ComponentName(info.packageName, info.name)) &&
                    (info.permission == null || activity.checkSelfPermission(info.permission) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED)
            }
                ?: return@mapNotNull null
            candidate.component = ComponentName(handler.activityInfo.packageName, handler.activityInfo.name)
            candidate
        }.firstOrNull() ?: error("目标应用不支持接收此文件")
        intent.clipData = ClipData.newRawUri(request.title, uri)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    /** Report the dispatched action only after the target launch succeeds. */
    private fun reportRoute(intent: Intent, packageName: String) {
        val sharing = intent.action == Intent.ACTION_SEND
        Log.i("DesktopFileDrop", "dispatched package=$packageName action=${intent.action}")
        if (sharing) main.post {
            if (!activity.isFinishing && !activity.isDestroyed) {
                Toast.makeText(activity, "目标应用仅支持分享，已请求通过分享处理文件", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 需求 06：「更多方式打开」——系统 ACTION_VIEW chooser。用户可以不指定目标应用，
     * 交由 Android 弹出应用选择器；带 grant 让被选中的应用能读取该 URI。
     */
    fun openWithChooser(file: File, title: String) {
        val mime = FileApplicationRouter.mimeType(title)
        val uri = DesktopFileDropProvider.register(activity, file, title, mime)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            clipData = ClipData.newUri(activity.contentResolver, title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(view, "用其他应用打开 · $title").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { activity.startActivity(chooser) }
            .onFailure { DesktopFileDropProvider.unregister(uri) }
    }

    /** 直接以外部应用打开（拖到某个已安装应用图标上时，按包名启动 ACTION_VIEW）。 */
    fun openWithPackage(file: File, title: String, packageName: String): Result<Uri> = runCatching {
        val mime = FileApplicationRouter.mimeType(title)
        val request = DesktopDocumentRequest(Uri.fromFile(file), title, mime, packageName)
        if (onOpenDesktopDocument?.invoke(request) == true) return@runCatching request.source
        val uri = DesktopFileDropProvider.register(activity, file, title, mime)
        try {
            val intent = createIntent(uri, request)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
            reportRoute(intent, packageName)
            uri
        } catch (error: Throwable) {
            DesktopFileDropProvider.unregister(uri)
            throw error
        }
    }

    private fun checkWindow(windowId: Int) {
        check(!disposed && windowId !in closedWindows) { "目标窗口已关闭" }
    }

    // Let Android check that the desktop can delegate this particular source to this receiver.
    // Independent window URIs use the source grant until the last window for this receiver closes.
    private fun retainSource(source: SourceGrant) {
        sourceUsers[source]?.let { it.windows++; return }
        val uid = activity.packageManager.getPackageUid(source.packageName, 0)
        val grantedHere = activity.checkUriPermission(source.uri, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (grantedHere) activity.grantUriPermission(source.packageName, source.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        sourceUsers[source] = SourceUsage(grantedHere)
    }

    private fun releaseSource(source: SourceGrant) {
        val use = requireNotNull(sourceUsers[source])
        if (--use.windows == 0) {
            sourceUsers.remove(source)
            if (use.grantedHere && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activity.revokeUriPermission(source.packageName, source.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun grant(windowId: Int, request: DesktopDocumentRequest): Grant {
        val original = DesktopFileDropProvider.originalSource(activity, request.source)
        val uri = DesktopFileDropProvider.register(activity, original, request.title, request.mimeType)
        try {
            val source = original.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }?.let { SourceGrant(request.packageName, it) }
            val lease = Grant(request.packageName, uri, createIntent(uri, request), source)
            synchronized(lock) {
                checkWindow(windowId)
                source?.let(::retainSource)
                try {
                    activity.grantUriPermission(lease.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (error: Exception) {
                    source?.let(::releaseSource)
                    throw error
                }
                grants.getOrPut(windowId) { mutableListOf() }.add(lease)
                grantObserver?.invoke(uri)
            }
            return lease
        } catch (error: Throwable) {
            DesktopFileDropProvider.unregister(uri)
            throw error
        }
    }

    private fun initialDocument(windowId: Int, request: DesktopDocumentRequest): InitialDocument {
        synchronized(lock) {
            checkWindow(windowId)
            initialDocuments[windowId]?.let { check(it.request == request); return it }
        }
        val lease = grant(windowId, request)
        return synchronized(lock) {
            checkWindow(windowId)
            val existing = initialDocuments[windowId]
            if (existing != null) {
                releaseGrant(windowId, lease)
                check(existing.request == request)
                existing
            } else {
                InitialDocument(request, lease).also { initialDocuments[windowId] = it }
            }
        }
    }

    /** Called on the display worker after this window owns a display, also on session recovery. */
    fun launchDocument(windowId: Int, request: DesktopDocumentRequest, displayId: Int, targetUserId: Int): PrivilegedCoreClient.Result {
        return try {
            require(targetUserId == android.os.Process.myUid() / 100_000) { "该资料夹窗口尚不能接收文件" }
            require(displayId > 0) { "目标窗口没有可用的显示器" }
            val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
            } else {
                return PrivilegedCoreClient.Result(false, "当前 Android 版本不支持文档窗口")
            }
            val document = initialDocument(windowId, request)
            synchronized(document) {
                try {
                    synchronized(lock) { checkWindow(windowId) }
                    if (document.launchedOn == displayId && core.taskStatus(displayId, request.packageName, targetUserId).success) {
                        return PrivilegedCoreClient.Result(true, "文档已在目标窗口打开")
                    }
                    val intent = Intent(document.grant.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    if (Build.VERSION.SDK_INT >= 29) {
                        val manager = activity.getSystemService(Activity.ACTIVITY_SERVICE) as ActivityManager
                        check(manager.isActivityStartAllowedOnDisplay(activity, displayId, intent)) { "系统禁止在此显示器打开该文件处理器" }
                    }
                    synchronized(lock) {
                        checkWindow(windowId)
                        activity.startActivity(intent, options)
                    }
                    document.launchedOn = displayId
                    reportRoute(intent, request.packageName)
                } catch (error: Exception) {
                    synchronized(lock) {
                        if (initialDocuments.remove(windowId, document)) releaseGrant(windowId, document.grant)
                    }
                    throw error
                }
            }
            PrivilegedCoreClient.Result(true, "已在目标显示器提交文档")
        } catch (error: Exception) {
            PrivilegedCoreClient.Result(false, error.message ?: "目标窗口无法打开文档")
        }
    }

    fun openInPackage(windowId: Int, file: File, title: String, packageName: String, displayId: Int,
                      targetUserId: Int, callback: (Result<Uri>) -> Unit) {
        openInPackage(windowId, DesktopDocumentRequest(Uri.fromFile(file), title, FileApplicationRouter.mimeType(title), packageName),
            displayId, targetUserId, callback)
    }

    internal fun openInPackage(windowId: Int, request: DesktopDocumentRequest, displayId: Int,
                               targetUserId: Int, callback: (Result<Uri>) -> Unit) {
        executor.execute {
            var acquired: Grant? = null
            val result = runCatching {
                require(targetUserId == android.os.Process.myUid() / 100_000) { "该分身窗口尚不能接收文件" }
                require(displayId > 0) { "目标窗口没有可用的显示器" }
                check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { "当前 Android 版本不支持向目标窗口投放文件" }
                val lease = grant(windowId, request)
                acquired = lease
                val launched = core.launchFileOnDisplay(displayId, request.packageName, targetUserId, lease.intent)
                check(launched.success) { "目标窗口无法接收此文件" }
                synchronized(lock) { check(!disposed && windowId !in closedWindows) { "目标窗口已关闭" } }
                reportRoute(lease.intent, request.packageName)
                lease.uri
            }
            if (result.isFailure) {
                acquired?.let { releaseGrant(windowId, it) }
            }
            main.post { if (!activity.isFinishing && !activity.isDestroyed) callback(result) }
        }
    }

    private fun revoke(grant: Grant) {
        try {
            // This UUID belongs only to this delivery. Revoke both explicit and activity-intent grants.
            activity.revokeUriPermission(grant.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } finally {
            DesktopFileDropProvider.unregister(grant.uri)
            grant.source?.let(::releaseSource)
        }
    }

    private fun releaseGrant(windowId: Int, grant: Grant) {
        synchronized(lock) { if (grants[windowId]?.remove(grant) == true) revoke(grant) }
    }

    fun releaseWindow(windowId: Int) {
        synchronized(lock) {
            closedWindows.add(windowId)
            initialDocuments.remove(windowId)
            grants.remove(windowId)?.forEach(::revoke)
        }
    }

    fun dispose() {
        synchronized(lock) {
            disposed = true
            initialDocuments.clear()
            grants.values.flatten().forEach(::revoke)
            grants.clear()
        }
        executor.shutdown()
    }
}
