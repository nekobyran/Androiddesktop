package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.O)
class PinnedShortcutStore(context: Context) {
    private val launcher = context.getSystemService(LauncherApps::class.java)!!
    private val users = context.getSystemService(UserManager::class.java)!!
    private val density = context.resources.displayMetrics.densityDpi

    companion object {
        private const val PREFIX = "shortcut:"

        fun isShortcut(packageName: String): Boolean = packageName.startsWith(PREFIX)
    }

    fun hasPermission(): Boolean = launcher.hasShortcutHostPermission()

    fun pending(intent: Intent): LauncherApps.PinItemRequest {
        require(intent.action == LauncherApps.ACTION_CONFIRM_PIN_SHORTCUT)
        val request = requireNotNull(launcher.getPinItemRequest(intent))
        validate(request)
        return request
    }

    private fun validate(request: LauncherApps.PinItemRequest): ShortcutInfo {
        if (!hasPermission()) throw SecurityException("Shortcut host permission required")
        require(request.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT)
        check(request.isValid) { "Pin request expired" }
        val info = requireNotNull(request.shortcutInfo)
        check(info.userHandle in launcher.profiles) { "Shortcut profile unavailable" }
        check(users.isUserUnlocked(info.userHandle)) { "Shortcut profile locked" }
        return info
    }

    fun existing(request: LauncherApps.PinItemRequest, items: DesktopItemStore): DesktopApp? =
        existingApp(validate(request).asApp(), items)

    private fun existingApp(app: DesktopApp, items: DesktopItemStore): DesktopApp? {
        val record = items.load().firstOrNull {
            it.kind == DesktopItemKind.App && it.packageName == app.packageName && it.userId == app.userId
        } ?: return null
        return app.copy(label = record.title, glyph = record.title.take(1))
    }

    /** 仅在用户确认后调用。重复固定保留已有位置和自定义标题。 */
    fun acceptConfirmed(
        request: LauncherApps.PinItemRequest,
        items: DesktopItemStore,
        x: Int,
        y: Int,
    ): DesktopApp {
        val app = validate(request).asApp()
        check(request.accept()) { "System rejected pin request" }
        existingApp(app, items)?.let { return it }
        items.addApp(app, null, x, y)
        return app
    }

    /** 只读取本启动器已固定的条目，不向其他桌面配置档自动添加图标。 */
    fun pinnedApps(): List<DesktopApp> {
        if (!hasPermission()) throw SecurityException("Shortcut host permission required")
        return launcher.profiles.filter { users.isUserUnlocked(it) }.flatMap { user ->
            val query = LauncherApps.ShortcutQuery()
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            checkNotNull(launcher.getShortcuts(query, user)).map { it.asApp() }
        }
    }

    private fun ShortcutInfo.asApp(): DesktopApp {
        val label = shortLabel?.toString().orEmpty().ifBlank { `package` }
        val uid = launcher.getApplicationInfo(`package`, 0, userHandle).uid
        return DesktopApp(
            label = label,
            packageName = "$PREFIX${`package`}:${Uri.encode(id)}",
            glyph = label.take(1),
            description = longLabel?.toString() ?: `package`,
            userId = uid / 100_000,
        )
    }

    /** 查询失败交由调用方提示，不能把权限丢失或资料锁定当作已取消固定。 */
    private fun resolve(app: DesktopApp): ShortcutInfo {
        require(isShortcut(app.packageName))
        if (!hasPermission()) throw SecurityException("Shortcut host permission required")
        val user = UserHandle.getUserHandleForUid(app.userId * 100_000)
        check(users.isUserUnlocked(user)) { "Shortcut profile locked" }
        val key = app.packageName.removePrefix(PREFIX)
        val query = LauncherApps.ShortcutQuery()
            .setPackage(key.substringBefore(':'))
            .setShortcutIds(listOf(Uri.decode(key.substringAfter(':'))))
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        return checkNotNull(launcher.getShortcuts(query, user)).singleOrNull()
            ?: throw NoSuchElementException("Shortcut no longer pinned")
    }

    fun icon(app: DesktopApp): Drawable? =
        launcher.getShortcutBadgedIconDrawable(resolve(app), density)

    fun launch(app: DesktopApp, options: Bundle? = null) {
        val info = resolve(app)
        check(info.isEnabled) { info.disabledMessage?.toString() ?: "Shortcut disabled" }
        launcher.startShortcut(info, null, options)
    }
}
