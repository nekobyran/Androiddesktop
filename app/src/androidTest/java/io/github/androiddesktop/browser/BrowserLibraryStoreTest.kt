package io.github.androiddesktop.browser

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Exercises the real browser library through its Android persistence layer.
 *
 * Every URL here is a fixture. The test reads the existing document first and restores it afterwards,
 * so a device that already holds bookmarks or history keeps them.
 */
@RunWith(AndroidJUnit4::class)
class BrowserLibraryStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val index = File(context.filesDir, "browser-library.json")

    private fun <T> await(call: ((Result<T>) -> Unit) -> Unit): T {
        val latch = CountDownLatch(1)
        var outcome: Result<T>? = null
        call { result -> outcome = result; latch.countDown() }
        assertTrue("callback timed out", latch.await(10, TimeUnit.SECONDS))
        return outcome!!.getOrThrow()
    }

    @Test
    fun bookmarksAndHistoryPersistIndependentlyAcrossAReload() {
        val hadIndex = index.exists()
        val original = if (hadIndex) index.readBytes() else null
        try {
            if (hadIndex) index.delete()

            await<Unit> { BrowserLibraryStore.clearBookmarks(context, it) }
            await<Unit> { BrowserLibraryStore.clearHistory(context, it) }
            await<Unit> {
                BrowserLibraryStore.addBookmark(context, "https://fixture.example/saved?q=1", "已保存", 11L, it)
            }
            await<Unit> {
                BrowserLibraryStore.visitHistory(context, "https://fixture.example/seen", "访问过", 12L, it)
            }

            assertEquals(
                listOf("已保存"),
                await { BrowserLibraryStore.bookmarks(context, it) }.map { entry -> entry.title },
            )
            assertEquals(
                listOf("访问过"),
                await { BrowserLibraryStore.history(context, it) }.map { entry -> entry.title },
            )

            val page = await {
                BrowserLibraryStore.search(context, BrowserLibraryStore.COLLECTION_BOOKMARKS, "已", 0, 10, it)
            }
            assertEquals(1, page.total)
            assertEquals("https://fixture.example/saved?q=1", page.entries.single().url)

            await<Unit> { BrowserLibraryStore.clearBookmarks(context, it) }
            assertEquals(0, await { BrowserLibraryStore.bookmarks(context, it) }.size)
            assertEquals(1, await { BrowserLibraryStore.history(context, it) }.size)

            android.util.Log.i(
                "AndroiddesktopBrowserLibraryTest",
                "BROWSER_LIBRARY_STORE_OK persisted=true independent=true searchTotal=${page.total}",
            )
        } finally {
            if (hadIndex && original != null) index.writeBytes(original) else index.delete()
        }
    }
}
