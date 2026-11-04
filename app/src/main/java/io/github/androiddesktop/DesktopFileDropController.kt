package io.github.androiddesktop

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.androiddesktop.files.FileApplicationRouter
import java.io.File
import java.util.concurrent.Executors

/** Owns the exact URI grants associated with each desktop window. */
class DesktopFileDropController(private val activity: Activity) {
    private data class Grant(val packageName: String, val uri: Uri)
    internal var grantObserver: ((Uri) -> Unit)? = null
    private val lock = Any()
    private val grants = mutableMapOf<Int, MutableList<Grant>>()
    private val closedWindows = mutableSetOf<Int>()
    private var disposed = false
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    internal fun createIntent(uri: Uri, title: String, packageName: String): Intent {
        val mime = FileApplicationRouter.mimeType(title)
        val send = Intent(Intent.ACTION_SEND).apply { type = mime; putExtra(Intent.EXTRA_STREAM, uri) }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        val intent = sequenceOf(send, view).mapNotNull { candidate ->
            candidate.setPackage(packageName)
            val handler = activity.packageManager.queryIntentActivities(candidate, 0).firstOrNull()
                ?: return@mapNotNull null
            candidate.component = ComponentName(handler.activityInfo.packageName, handler.activityInfo.name)
            candidate
        }.firstOrNull() ?: error("目标应用不支持接收此文件")
        intent.clipData = ClipData.newUri(activity.contentResolver, title, uri)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    fun openInPackage(windowId: Int, file: File, title: String, packageName: String, displayId: Int,
                      targetUserId: Int, callback: (Result<Uri>) -> Unit) {
        executor.execute {
            var grant: Grant? = null
            var registered: Uri? = null
            val result = runCatching {
                require(targetUserId == android.os.Process.myUid() / 100_000) { "该分身窗口尚不能接收文件" }
                require(displayId > 0) { "目标窗口没有可用的显示器" }
                check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { "当前 Android 版本不支持向目标窗口投放文件" }
                val uri = DesktopFileDropProvider.register(activity, file, title, FileApplicationRouter.mimeType(title))
                registered = uri
                val intent = createIntent(uri, title, packageName)
                val lease = Grant(packageName, uri)
                synchronized(lock) {
                    check(!disposed && windowId !in closedWindows) { "目标窗口已关闭" }
                    activity.grantUriPermission(packageName, lease.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    grants.getOrPut(windowId) { mutableListOf() }.add(lease)
                    grant = lease
                    grantObserver?.invoke(lease.uri)
                }
                val launched = PrivilegedCoreClient(activity.applicationContext)
                    .launchFileOnDisplay(displayId, packageName, targetUserId, intent)
                check(launched.success) { "目标窗口无法接收此文件" }
                synchronized(lock) { check(!disposed && windowId !in closedWindows) { "目标窗口已关闭" } }
                lease.uri
            }
            if (result.isFailure) {
                grant?.let { releaseGrant(windowId, it) } ?: registered?.let(DesktopFileDropProvider::unregister)
            }
            main.post { if (!activity.isFinishing && !activity.isDestroyed) callback(result) }
        }
    }

    private fun revoke(grant: Grant) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activity.revokeUriPermission(grant.packageName, grant.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        DesktopFileDropProvider.unregister(grant.uri)
    }

    private fun releaseGrant(windowId: Int, grant: Grant) {
        synchronized(lock) { if (grants[windowId]?.remove(grant) == true) revoke(grant) }
    }

    fun releaseWindow(windowId: Int) {
        synchronized(lock) {
            closedWindows.add(windowId)
            grants.remove(windowId)?.forEach(::revoke)
        }
    }

    fun dispose() {
        synchronized(lock) {
            disposed = true
            grants.values.flatten().forEach(::revoke)
            grants.clear()
        }
        executor.shutdown()
    }
}
