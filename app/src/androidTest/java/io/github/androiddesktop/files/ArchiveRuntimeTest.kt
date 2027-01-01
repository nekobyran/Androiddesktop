package io.github.androiddesktop.files

import android.graphics.Rect
import android.os.Environment
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import io.github.androiddesktop.DisplayMode
import io.github.androiddesktop.DesktopCoreNative
import io.github.androiddesktop.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class ArchiveRuntimeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun workspaceCreatesAndExtractsFormats() {
        val context = instrumentation.targetContext
        val root = File(context.filesDir, "documents/archive-${UUID.randomUUID()}").apply { mkdirs() }
        val input = File(root, "示例.txt").apply { writeText("归档内容") }
        val progress = object : DesktopCoreNative.ArchiveProgress {
            override fun onProgress(done: Long, total: Long) = true
        }
        fun run(request: JSONObject) = JSONObject(DesktopCoreNative.archiveCommand(request.toString(), progress))
        for (format in listOf("zip", "7z", "tar", "tar.gz", "tar.xz", "tar.bz2")) {
            val archive = File(root, "test.$format")
            val output = File(root, format).apply { mkdirs() }
            run(JSONObject().put("action", "create").put("sources", JSONArray().put(input.path))
                .put("destination", archive.path).put("level", 1))
            val listing = run(JSONObject().put("action", "list").put("archive", archive.path))
            assertEquals(input.name, listing.getJSONArray("entries").getJSONObject(0).getString("name"))
            run(JSONObject().put("action", "extract").put("archive", archive.path).put("destination", output.path))
            assertEquals(input.readText(), File(output, input.name).readText())
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: ArchivePanel
            scenario.onActivity { activity ->
                activity.openCompression(ArchiveLaunch(root.path, listOf(input.path)))
                panel = descendants(activity.window.decorView).filterIsInstance<ArchivePanel>().last()
            }
            await("workspace checked input") { onMain {
                descendants(panel).filterIsInstance<MaterialCheckBox>().any { it.isChecked }
            } }
            onMain {
                descendants(panel).filterIsInstance<MaterialButton>().first { it.text == "创建" }.performClick()
            }
            await("new archive") { File(root, "压缩文件.zip").exists() }
            await("integrated browser") { onMain { descendants(panel).any { it.contentDescription == "archive-browser-list" } } }
        }
    }

    @Test
    fun encryptedArchivesRejectWrongPasswordAndRestoreContents() {
        val root = File(instrumentation.targetContext.cacheDir, "archive-password-${UUID.randomUUID()}")
        assertTrue(root.mkdir())
        val source = File(root, "加密.txt").apply { writeText("归档密码验收") }
        val progress = object : DesktopCoreNative.ArchiveProgress {
            override fun onProgress(done: Long, total: Long) = true
        }
        val password = UUID.randomUUID().toString()
        for (format in listOf("zip", "7z")) {
            val archive = File(root, "protected.$format")
            val create = JSONObject().put("action", "create").put("sources", JSONArray().put(source.path))
                .put("destination", archive.path).put("password", password).put("level", 1)
            DesktopCoreNative.archiveCommand(create.toString(), progress)
            fun extract(key: String, destination: File) {
                assertTrue(destination.mkdir())
                val request = JSONObject().put("action", "extract").put("archive", archive.path)
                    .put("destination", destination.path).put("password", key)
                DesktopCoreNative.archiveCommand(request.toString(), progress)
            }
            val rejected = File(root, "rejected-$format")
            assertThrows(IllegalArgumentException::class.java) { extract("wrong", rejected) }
            assertTrue(!File(rejected, source.name).exists())
            val restored = File(root, "restored-$format")
            extract(password, restored)
            assertEquals(source.readText(), File(restored, source.name).readText())
        }
    }

    @Test
    fun batchPacksExtractsEncryptsAndDecryptsEachFile() {
        val root = File(instrumentation.targetContext.cacheDir, "archive-batch-${UUID.randomUUID()}")
        assertTrue(root.mkdir())
        val inputs = listOf("甲.txt", "乙.txt").map { name ->
            File(root, name).apply { writeText("内容-$name") }
        }
        val progress = object : DesktopCoreNative.ArchiveProgress {
            override fun onProgress(done: Long, total: Long) = true
        }
        fun batch(mode: String, sources: List<File>, password: String = ""): List<File> {
            val destination = File(root, mode)
            assertTrue(destination.mkdir())
            val request = JSONObject().put("action", "batch").put("mode", mode)
                .put("sources", JSONArray(sources.map { it.path })).put("destination", destination.path)
                .put("password", password).put("format", "tar.xz").put("level", 1)
            ArchiveBatch.run(request, progress)
            val outputs = destination.walkTopDown().filter { it.isFile }.toList()
            assertEquals(mode, inputs.size, outputs.size)
            return outputs
        }
        val expected = inputs.associate { it.name to it.readText() }
        val archives = batch("packEach", inputs)
        assertTrue(archives.all { it.name.endsWith(".tar.xz") })
        val extracted = batch("extractEach", archives)
        assertEquals(expected, extracted.associate { it.name to it.readText() })
        val password = UUID.randomUUID().toString()
        val encrypted = batch("encrypt", inputs, password)
        for (file in encrypted) {
            val header = ByteArray(8)
            java.io.DataInputStream(file.inputStream()).use { it.readFully(header) }
            assertEquals("Salted__", header.toString(Charsets.US_ASCII))
        }
        val decrypted = batch("decrypt", encrypted, password)
        assertEquals(expected, decrypted.associate { it.name to it.readText() })
    }

    @Test fun openSslEncCompatibility() {
        val progress = object : DesktopCoreNative.ArchiveProgress {
            override fun onProgress(done: Long, total: Long) = true
        }
        val dir = File(instrumentation.targetContext.filesDir, "enc-test").apply { mkdirs() }
        val original = File(dir, "openssl.enc")
        // openssl enc -aes-256-cbc -pbkdf2 -iter 10000 -md sha256 -saltlen 8
        original.writeBytes(android.util.Base64.decode("U2FsdGVkX19vc8qSLTE8gAf0nH9IMzubSqAgV6h1RLAy3Mylwyz8g7qRaxa1Xzfc", android.util.Base64.DEFAULT))
        val plain = File(dir, UUID.randomUUID().toString())
        OpenSslEnc.convert(original, plain, "interoperability-fixture", false, progress)
        assertEquals("androiddesktop-openssl", plain.readText())
        val output = File(dir, plain.name + ".enc")
        OpenSslEnc.convert(plain, output, "interoperability-fixture", true, progress)
        File(dir, "latest").writeText(output.name)
    }

    @Test
    fun sharedStorageNativeZipRoundTripRejectsOverwriteAndCancels() {
        @Suppress("DEPRECATION")
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "androiddesktop-zip-jni-${UUID.randomUUID()}")
        assertTrue("Cannot create test directory in shared storage", root.mkdir())
        try {
            val source = File(root, "inputs")
            assertTrue(source.mkdir())
            File(source, "a.txt").writeText("1111")
            File(source, "b.txt").writeText("2222")
            val archive = File(root, "result.zip")
            val accept = object : DesktopCoreNative.ArchiveProgress {
                override fun onProgress(done: Long, total: Long) = true
            }
            fun request(value: JSONObject, progress: DesktopCoreNative.ArchiveProgress = accept): JSONObject =
                JSONObject(DesktopCoreNative.archiveCommand(value.toString(), progress))
            request(JSONObject().put("action", "create").put("sources", JSONArray(listOf(source.absolutePath)))
                .put("destination", archive.absolutePath))
            val existingZip = File(root, "existing.zip")
            existingZip.writeText("keep existing archive")
            assertThrows(IllegalArgumentException::class.java) {
                request(JSONObject().put("action", "create").put("sources", JSONArray(listOf(source.absolutePath)))
                    .put("destination", existingZip.absolutePath))
            }
            assertEquals("keep existing archive", existingZip.readText())
            val entries = request(JSONObject().put("action", "list").put("archive", archive.absolutePath)).getJSONArray("entries")
            val names = (0 until entries.length()).map { entries.getJSONObject(it).getString("name") }.toSet()
            assertTrue(names.containsAll(setOf("inputs/a.txt", "inputs/b.txt")))

            val output = File(root, "output")
            assertTrue(output.mkdir())
            val extract = JSONObject().put("action", "extract").put("archive", archive.absolutePath)
                .put("destination", output.absolutePath)
            request(extract)
            assertEquals("1111", File(output, "inputs/a.txt").readText())
            assertEquals("2222", File(output, "inputs/b.txt").readText())
            val existing = File(output, "inputs/a.txt")
            existing.writeText("keep")
            assertThrows(IllegalArgumentException::class.java) { request(extract) }
            assertEquals("keep", existing.readText())

            val cancelledOutput = File(root, "cancelled")
            assertTrue(cancelledOutput.mkdir())
            val cancelAfterFirst = object : DesktopCoreNative.ArchiveProgress {
                override fun onProgress(done: Long, total: Long) = total == 0L || done <= 4L
            }
            assertThrows(IllegalArgumentException::class.java) {
                request(JSONObject().put("action", "extract").put("archive", archive.absolutePath)
                    .put("destination", cancelledOutput.absolutePath), cancelAfterFirst)
            }
            assertEquals("1111", File(cancelledOutput, "inputs/a.txt").readText())
            assertTrue(!File(cancelledOutput, "inputs/b.txt").exists())
            assertEquals(setOf("a.txt"), File(cancelledOutput, "inputs").listFiles()!!.map { it.name }.toSet())
            val cancelledZip = File(root, "cancelled.zip")
            val cancelImmediately = object : DesktopCoreNative.ArchiveProgress {
                override fun onProgress(done: Long, total: Long) = false
            }
            assertThrows(IllegalArgumentException::class.java) {
                request(JSONObject().put("action", "create").put("sources", JSONArray(listOf(source.absolutePath)))
                    .put("destination", cancelledZip.absolutePath), cancelImmediately)
            }
            assertTrue(!cancelledZip.exists())
            val partialZip = File(root, "cancelled-after-write.zip")
            val namesBeforeCancel = root.listFiles()!!.map { it.name }.toSet()
            val cancelAfterWrite = object : DesktopCoreNative.ArchiveProgress {
                override fun onProgress(done: Long, total: Long) = total == 0L || done == 0L
            }
            assertThrows(IllegalArgumentException::class.java) {
                request(JSONObject().put("action", "create").put("sources", JSONArray(listOf(source.absolutePath)))
                    .put("destination", partialZip.absolutePath), cancelAfterWrite)
            }
            assertTrue(!partialZip.exists())
            assertEquals(namesBeforeCancel, root.listFiles()!!.map { it.name }.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun largeSelectionRetainsCheckedRowsAndCreatesOnlySelectedEntries() {
        @Suppress("DEPRECATION")
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "androiddesktop-zip-ui-${UUID.randomUUID()}")
        assertTrue("Cannot create test directory in shared storage", root.mkdir())
        try {
            repeat(300) { File(root, "item-%04d.txt".format(it)).writeText("item $it") }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var panel: FileManagerPanel
                scenario.onActivity {
                    activity = it
                    val app = it.javaClass.getDeclaredMethod("fileManagerApp").apply { isAccessible = true }.invoke(it)
                    val add = it.javaClass.declaredMethods.single { method -> method.name == "addWindow" }.apply { isAccessible = true }
                    val args = arrayOfNulls<Any?>(add.parameterCount)
                    args[0] = app; args[1] = DisplayMode.PlaceholderSurface; args[2] = "Archive selection test"; args[3] = true
                    add.invoke(it, *args)
                    val panels = field<Map<Int, TabbedFileManagerPanel>>(it, "fileManagerPanels")
                    val tabs = panels.values.last()
                    val frame = field<Map<Int, View>>(it, "columnViews").getValue(panels.keys.last()) as io.github.androiddesktop.BorderlessDesktopWindow
                    val workspace = field<FrameLayout>(it, "windowLayer")
                    frame.applyWindowBounds(Rect(0, 0, workspace.width, workspace.height))
                    panel = descendants(tabs).filterIsInstance<FileManagerPanel>().single()
                    panel.openLocation(root.absolutePath)
                }
                await("file listing") { onMain {
                    descendants(panel).filterIsInstance<RecyclerView>().single().adapter?.itemCount == 300 &&
                        descendants(panel).any { it.contentDescription == "androiddesktop-files-创建压缩包" && it.isEnabled }
                } }
                onMain { descendants(panel).first { it.contentDescription == "androiddesktop-files-创建压缩包" }.performClick() }
                fun selectionList() = descendants(activity.window.decorView).filterIsInstance<RecyclerView>()
                    .firstOrNull { it.contentDescription == "archive-create-list" && it.isShown }
                await("archive selection") { onMain {
                    selectionList()?.adapter?.itemCount == 300 && selectionList()?.findViewHolderForAdapterPosition(0) != null
                } }
                onMain {
                    val list = requireNotNull(selectionList())
                    assertTrue("All selection rows were inflated", list.childCount < 50)
                    val first = list.findViewHolderForAdapterPosition(0)?.itemView as? MaterialCheckBox
                    assertNotNull(first)
                    first!!.performClick()
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(299, 0)
                }
                await("last row") { onMain { selectionList()?.findViewHolderForAdapterPosition(299) != null } }
                onMain {
                    val list = requireNotNull(selectionList())
                    val last = list.findViewHolderForAdapterPosition(299)!!.itemView as MaterialCheckBox
                    assertTrue("Recycled row inherited selection", !last.isChecked)
                    last.performClick()
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
                }
                await("first selection restored") { onMain {
                    (selectionList()?.findViewHolderForAdapterPosition(0)?.itemView as? MaterialCheckBox)?.isChecked == true
                } }
                onMain { (requireNotNull(selectionList()).layoutManager as LinearLayoutManager).scrollToPositionWithOffset(299, 0) }
                await("last selection restored") { onMain {
                    (selectionList()?.findViewHolderForAdapterPosition(299)?.itemView as? MaterialCheckBox)?.isChecked == true
                } }
                onMain {
                    descendants(activity.window.decorView).filterIsInstance<MaterialButton>()
                        .first { it.isShown && it.text.toString() == "创建" }.performClick()
                }
                val archive = File(root, "压缩文件.zip")
                await("ZIP created") { archive.isFile }
                ZipFile(archive).use { zip ->
                    val names = zip.entries().asSequence().map { it.name }.toSet()
                    assertEquals(setOf("item-0000.txt", "item-0299.txt"), names)
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(50)
        }
        fail("Timed out: $label")
    }

    private fun <T> onMain(action: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = action() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T
}
