package io.github.androiddesktop

import android.content.Context
import java.io.File
import java.io.IOException

/** Resolve legacy desktop file shortcuts through their owning Web app or project. */
object WebAppShortcutResolver {
    data class Shortcut(val name: String, val entry: String)

    /** Returns null for ordinary desktop files, or a result for a managed Web shortcut. */
    fun resolve(context: Context, path: String): Result<Shortcut>? {
        if (path.isBlank() || '\u0000' in path || !File(path).isAbsolute) return null
        val files = context.applicationContext.filesDir
        val requested = File(path).absoluteFile.normalize()
        val apps = File(files, "appmarket/apps").absoluteFile.normalize()
        val appRelative = relativePath(apps, requested)
        if (appRelative != null) return resolveInstalled(context, apps, appRelative)

        val projects = File(files, "asw/ide-workspace").absoluteFile.normalize()
        val projectRelative = relativePath(projects, requested)
        if (projectRelative != null && requested.name.equals("index.html", true)) {
            return runCatching {
                val entry = requested.canonicalFile
                val root = checkedRoot(files, projects, "asw/ide-workspace")
                if (!entry.path.startsWith(root.path + File.separator) || !entry.isFile || !entry.canRead()) {
                    throw IOException("Web 工程已移除或入口文件不存在")
                }
                val parent = entry.parentFile
                val project = if (parent?.name == "web" && parent.parentFile?.name == "build") parent.parentFile?.parentFile else parent
                Shortcut(project?.name ?: "Web 工程", requested.path)
            }
        }

        val packs = File(files, "datapacks/versions").absoluteFile.normalize()
        val packRelative = relativePath(packs, requested)?.split(File.separatorChar)
        if (packRelative != null && packRelative.size == 3 && packRelative[1] == "web" &&
            packRelative[2].lowercase() in setOf("index.html", "index.htm")
        ) {
            return runCatching {
                val entry = DataPackRuntimeConsumer(context).dataPackWebEntry()
                    ?: throw IOException("当前数据包没有 Web 入口，请在设置中检查数据包")
                val root = checkedRoot(files, packs, "datapacks/versions")
                if (!entry.canonicalPath.startsWith(root.path + File.separator) || !entry.canRead()) {
                    throw IOException("当前数据包 Web 入口不可访问")
                }
                Shortcut("数据包 · ${entry.name}", entry.absolutePath)
            }
        }
        return null
    }

    private fun relativePath(root: File, requested: File): String? {
        val rootPrefix = root.path + File.separator
        return requested.path.takeIf { it.startsWith(rootPrefix) }?.removePrefix(rootPrefix)
    }

    private fun checkedRoot(files: File, root: File, relative: String): File {
        val expected = File(files.canonicalFile, relative).absoluteFile.normalize()
        val actual = root.canonicalFile
        if (actual != expected) throw IOException("Web 应用目录不可访问")
        return actual
    }

    private fun resolveInstalled(context: Context, root: File, relative: String): Result<Shortcut> {
        val id = relative.substringBefore(File.separatorChar)
        if (id.isEmpty() || !relative.contains(File.separatorChar)) {
            return Result.failure(IOException("Web 应用快捷方式无效"))
        }
        return runCatching {
            val app = AppMarketRepository(context).installedWebApps().firstOrNull { it.id == id }
                ?: throw IOException("Web 应用已移除或入口文件不存在，请从应用市场重新打开或安装")
            val canonicalRoot = checkedRoot(context.applicationContext.filesDir, root, "appmarket/apps")
            val appRoot = File(root, id).canonicalFile
            val entry = File(app.entry).canonicalFile
            if (!appRoot.path.startsWith(canonicalRoot.path + File.separator) ||
                !entry.path.startsWith(appRoot.path + File.separator) || !entry.isFile || !entry.canRead()
            ) {
                throw IOException("Web 应用入口不可访问，请从应用市场重新打开或安装")
            }
            Shortcut(app.name, app.entry)
        }
    }
}
