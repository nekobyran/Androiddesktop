package io.github.androiddesktop

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Android provisioning/IPC adapter. Catalog identities and mutations are owned by Rust. */
class AppCloneController(context: Context, private val repository: LauncherAppRepository) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    fun refresh(onResult: (Result<Unit>) -> Unit) {
        CoreIoDispatcher.execute {
            val result = runCatching {
                val catalog = PrivilegedCoreClient(appContext).cloneCatalog()
                check(catalog.success) { catalog.response }
                repository.reconcileCloneCatalog(catalog.response.removePrefix("OK clones "))
                Unit
            }
            main.post { onResult(result) }
        }
    }

    fun create(app: DesktopApp, label: String, onResult: (Result<DesktopApp>) -> Unit) {
        CoreIoDispatcher.execute {
            val result = runCatching {
                val core = PrivilegedCoreClient(appContext)
                val ping = core.ping()
                check(ping.success) { ping.response }
                val created = core.createClone(app.packageName, label)
                val userId = created.userId ?: error(created.response)
                val catalog = core.cloneCatalog()
                check(catalog.success) { catalog.response }
                repository.reconcileCloneCatalog(catalog.response.removePrefix("OK clones "))
                repository.cloneApps().first { it.packageName == app.packageName && it.userId == userId }
            }
            main.post { onResult(result) }
        }
    }

    fun rename(app: DesktopApp, label: String, onResult: (Result<Unit>) -> Unit) {
        CoreIoDispatcher.execute {
            val result = runCatching {
                val renamed = PrivilegedCoreClient(appContext).renameClone(app.packageName, app.userId, label)
                check(renamed.success) { renamed.response }
                repository.saveClone(app.packageName, app.userId, label)
                Unit
            }
            main.post { onResult(result) }
        }
    }
}
