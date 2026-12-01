package io.github.androiddesktop

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebAppShortcutResolverTest {
    @Test
    fun resolvesInstalledAndOldVersionShortcutsWithoutGrantingOtherFiles() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val id = UUID.randomUUID().toString()
        val sandbox = File(base.cacheDir, "web-shortcut-$id")
        check(sandbox.mkdirs())
        val prefsName = "web-shortcut-$id.androiddesktop.appmarket.installed"
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = sandbox
            override fun getSharedPreferences(name: String, mode: Int) =
                base.getSharedPreferences("web-shortcut-$id.$name", mode)
        }
        try {
            val app = AppMarketRepository(context).createUserWebApp("测试 Web")
            val root = File(sandbox, "appmarket/apps")
            val oldEntry = File(root, "${app.id}/0.9.0/index.html")
            assertEquals(app.entry, WebAppShortcutResolver.resolve(context, app.entry)!!.getOrThrow().entry)
            assertEquals(app.entry, WebAppShortcutResolver.resolve(context, oldEntry.path)!!.getOrThrow().entry)
            assertNull(WebAppShortcutResolver.resolve(context, File(sandbox, "documents/index.html").path))
            assertNull(WebAppShortcutResolver.resolve(context, File(root, "${app.id}/../../documents/index.html").path))

            val outside = File(sandbox, "documents/outside.html")
            check(outside.parentFile!!.mkdirs())
            outside.writeText("outside")
            val projectEntry = File(sandbox, "asw/ide-workspace/project/index.html")
            check(projectEntry.parentFile!!.mkdirs())
            projectEntry.writeText("project")
            assertEquals(projectEntry.path, WebAppShortcutResolver.resolve(context, projectEntry.path)!!.getOrThrow().entry)
            assertTrue(projectEntry.canonicalPath.startsWith(sandbox.canonicalPath + File.separator))
            assertTrue(projectEntry.delete())
            assertTrue(WebAppShortcutResolver.resolve(context, projectEntry.path)!!.isFailure)
            android.system.Os.symlink(outside.path, projectEntry.path)
            assertTrue(WebAppShortcutResolver.resolve(context, projectEntry.path)!!.isFailure)
            val builtProjectEntry = File(sandbox, "asw/ide-workspace/project/build/web/index.html")
            check(builtProjectEntry.parentFile!!.mkdirs())
            builtProjectEntry.writeText("built")
            assertEquals("project", WebAppShortcutResolver.resolve(context, builtProjectEntry.path)!!.getOrThrow().name)
            val divertedFiles = File(sandbox, "alternate-files")
            val divertedAsw = File(divertedFiles, "asw")
            check(divertedAsw.mkdirs())
            val divertedTarget = File(sandbox, "documents/project/index.html")
            check(divertedTarget.parentFile!!.mkdirs())
            divertedTarget.writeText("outside workspace")
            android.system.Os.symlink(File(sandbox, "documents").path, File(divertedAsw, "ide-workspace").path)
            val diverted = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = divertedFiles
            }
            assertTrue(WebAppShortcutResolver.resolve(diverted,
                File(divertedAsw, "ide-workspace/project/index.html").path)!!.isFailure)

            val packEntry = File(sandbox, "datapacks/versions/new/web/index.html")
            check(packEntry.parentFile!!.mkdirs())
            packEntry.writeText("pack")
            File(sandbox, "datapacks/active.json").writeText("{\"current\":\"new\"}")
            val oldPackEntry = File(sandbox, "datapacks/versions/old/web/index.html")
            assertEquals(packEntry.path, WebAppShortcutResolver.resolve(context, oldPackEntry.path)!!.getOrThrow().entry)
            assertTrue(packEntry.canonicalPath.startsWith(sandbox.canonicalPath + File.separator))
            assertTrue(packEntry.delete())
            assertTrue(WebAppShortcutResolver.resolve(context, oldPackEntry.path)!!.isFailure)

            val entry = File(app.entry)
            assertTrue(entry.canonicalPath.startsWith(sandbox.canonicalPath + File.separator))
            assertTrue(entry.delete())
            assertTrue(WebAppShortcutResolver.resolve(context, app.entry)!!.isFailure)

            base.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
                .putString("${app.id}.entry", outside.path).commit()
            assertTrue(WebAppShortcutResolver.resolve(context, app.entry)!!.isFailure)
            base.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
                .remove("${app.id}.version").remove("${app.id}.entry").commit()
            assertTrue(WebAppShortcutResolver.resolve(context, app.entry)!!.isFailure)
        } finally {
            val cache = base.cacheDir
            assertFalse(sandbox.path.isBlank())
            assertTrue(sandbox.absoluteFile.normalize().path.startsWith(cache.absoluteFile.normalize().path + File.separator))
            assertTrue(sandbox.canonicalPath.startsWith(cache.canonicalPath + File.separator))
            assertTrue(sandbox.deleteRecursively())
            base.deleteSharedPreferences(prefsName)
            base.deleteSharedPreferences("web-shortcut-$id.androiddesktop.appmarket")
        }
    }
}
