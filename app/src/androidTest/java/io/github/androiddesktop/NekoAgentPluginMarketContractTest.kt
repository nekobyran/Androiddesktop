package io.github.androiddesktop

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NekoAgentPluginMarketContractTest {
    @Test fun githubPluginArchive() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val source = PluginSource.parse("https://github.com/example/demo.git")
        assertEquals("https://api.github.com/repos/example/demo/zipball", source.url)
        assertTrue(source.repository)
        assertTrue(!PluginSource.parse("https://example.org/plugin.json").repository)
        assertTrue(runCatching { PluginSource.parse("http://example.org/plugin.json") }.isFailure)
        fun prepare(extra: String) = java.io.ByteArrayOutputStream().let { bytes ->
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                fun part(path: String, content: String) {
                    zip.putNextEntry(java.util.zip.ZipEntry(path))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
                part("owner-name-revision/manifest.json", """{"id":"test-archive","version":"1"}""")
                part(extra, "<p>Sample</p>")
            }
            NekoAgentPluginStore(app).prepare(bytes.toByteArray().inputStream(), repositoryArchive = true)
        }
        assertEquals("<p>Sample</p>", prepare("owner-name-revision/panel.html").plugin.html)
        assertTrue(runCatching { prepare("other/panel.html") }.isFailure)
        assertTrue(runCatching { prepare("owner-name-revision/nested/panel.html") }.isFailure)
    }

    @Test fun sharedToggleVisibility() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val isolated = File(app.cacheDir, "settings-plugin-${UUID.randomUUID()}")
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = isolated
        }
        val store = NekoAgentPluginStore(context)
        val id = "settings-fixture"
        val candidate = """{"id":"$id","name":"Fixture","version":"1","html":"<p>fixture</p>"}"""
            .byteInputStream().use { store.prepare(it) }
        store.commit(candidate)
        assertEquals(1, NekoSharedPlugins.list(context).length())
        NekoSharedPlugins.setEnabled(store, id, false)
        assertEquals(0, NekoSharedPlugins.list(context).length())
        assertEquals(id, store.committedList().single().id)
        NekoSharedPlugins.setEnabled(store, id, true)
        assertEquals(id, NekoSharedPlugins.list(context).getJSONObject(0).getString("id"))
    }

    @Test fun staleUninstallDoesNotRemoveReplacement() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val isolated = File(app.cacheDir, "uninstall-fixture-${UUID.randomUUID()}")
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = isolated
        }
        val store = NekoAgentPluginStore(context)
        fun install(version: String) = """{"id":"temporary","version":"$version","html":"<p>sample</p>"}"""
            .byteInputStream().use { store.commit(store.prepare(it)) }
        val previous = install("1")
        val current = install("2")
        val result = runCatching { NekoSharedPlugins.mutate { store.remove(previous.id, previous) } }
        assertEquals("插件已更改", result.exceptionOrNull()?.message)
        assertEquals("2", store.committedList().single().version)
        assertTrue(store.hasSnapshot(current.id))
        NekoSharedPlugins.mutate { store.remove(current.id, current) }
        assertTrue(store.committedList().isEmpty())
        assertTrue(!store.hasSnapshot(current.id))
    }

    @Test fun marketIdentityIsCheckedBeforeReplacingInstalledPlugin() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val cache = app.cacheDir.canonicalFile
        val isolated = File(cache, "neko-market-contract-${UUID.randomUUID()}")
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = isolated
        }
        val store = NekoAgentPluginStore(context)
        fun packageBytes(id: String, version: String) =
            """{"id":"$id","version":"$version","html":"<p>fixture</p>"}""".byteInputStream()
        fun reject(id: String, version: String, expected: Pair<String, String>) {
            try {
                packageBytes(id, version).use { store.prepare(it, expected) }
                fail("A market identity mismatch must be rejected")
            } catch (error: IllegalArgumentException) {
                assertTrue(error.message.orEmpty().contains("市场条目不一致"))
            }
        }
        try {
            packageBytes("contract-plugin", "1.0.0").use { store.commit(store.prepare(it)) }
            reject("different-plugin", "2.0.0", "contract-plugin" to "2.0.0")
            reject("contract-plugin", "2.1.0", "contract-plugin" to "2.0.0")
            assertEquals("1.0.0", store.committedList().single().version)
            val candidate = packageBytes("contract-plugin", "2.0.0").use {
                store.prepare(it, "contract-plugin" to "2.0.0")
            }
            assertEquals("2.0.0", candidate.plugin.version)
            assertEquals("1.0.0", store.committedList().single().version)
        } finally {
            if (isolated.exists()) {
                val actual = isolated.canonicalFile
                check(isolated.absoluteFile.parentFile == cache && actual.parentFile == cache &&
                    actual.name.startsWith("neko-market-contract-") && actual.listFiles()?.isNotEmpty() == true)
                check(actual.deleteRecursively())
            }
        }
    }
}
