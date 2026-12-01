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
