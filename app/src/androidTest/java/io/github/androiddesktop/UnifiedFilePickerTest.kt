package io.github.androiddesktop

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.ImageView
import android.widget.TextView
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.DirectoryMessage
import io.github.androiddesktop.files.FileManagerPanel
import io.github.androiddesktop.files.TabbedFileManagerPanel
import io.github.androiddesktop.office.OfficeFilePicker
import io.github.androiddesktop.office.OfficeSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class UnifiedFilePickerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun documentsUiEmptyAndSearch() = withFixture { activity, controller, fixture ->
        val title = "DocumentsUI"
        onMain { OfficeFilePicker(activity, activity, controller).open(title, setOf("txt")) {} }
        val picker = awaitValue("file picker") { findPicker(activity, title) }
        val tabs = onMainValue { descendants(picker).filterIsInstance<TabbedFileManagerPanel>().single() }
        onMain { tabs.openLocation(fixture.path) }
        fun waitForLabel(expected: String) = awaitValue(expected) {
            descendants(tabs).filterIsInstance<DirectoryMessage>().firstOrNull {
                it.isShown && it.height > 0 && it.findViewById<TextView>(R.id.message).text == expected
            }
        }
        waitForLabel(activity.getString(R.string.directory_empty))
        onMain {
            val panel = descendants(tabs).filterIsInstance<FileManagerPanel>().first { it.isShown }
            descendants(panel).filterIsInstance<TextInputEditText>().first().setText("abc")
        }
        waitForLabel(activity.getString(R.string.directory_no_results, "abc"))
        onMain {
            val density = activity.resources.displayMetrics.density
            val w = (400 * density).toInt()
            fun render(view: View, height: Int): Bitmap {
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, w, height)
                return Bitmap.createBitmap(w, height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }
            for (query in listOf("", "abc")) {
                val actual = DirectoryMessage(activity, query)
                val expected = android.widget.FrameLayout(activity)
                val body = activity.layoutInflater.inflate(R.layout.item_doc_inflated_message_content, expected, false)
                (body.layoutParams as android.widget.FrameLayout.LayoutParams).gravity = android.view.Gravity.CENTER
                expected.addView(body)
                body.findViewById<ImageView>(R.id.artwork).setImageResource(
                    if (query.isEmpty()) R.drawable.empty_m3 else R.drawable.empty_search)
                body.findViewById<TextView>(R.id.message).text = if (query.isEmpty())
                    activity.getString(R.string.directory_empty) else activity.getString(R.string.directory_no_results, query)
                val height = (360 * density).toInt()
                val image = render(actual, height)
                assertTrue("DocumentsUI pixels", image.sameAs(render(expected, height)))
                val name = if (query.isEmpty()) "empty187.png" else "search187.png"
                activity.openFileOutput(name, 0).use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                render(actual, (72 * density).toInt())
                assertEquals(View.GONE, actual.findViewById<ImageView>(R.id.artwork).visibility)
                assertTrue(actual.findViewById<TextView>(R.id.message).height > 0)
                assertTrue(image.sameAs(render(actual, height)))
            }
            button(picker, activity.getString(R.string.app_file_picker_cancel)).performClick()
        }
    }

    @Test fun openUsesFileWindowAndWaitsForConfirm() = withFixture { activity, controller, fixture ->
        val result = AtomicReference<OfficeSource?>()
        val cancelled = AtomicInteger()
        val title = "选择测试文件"
        val file = File(fixture, "sample.txt").apply { writeText("sample") }
        File(fixture, "hidden.png").writeText("not a text file")
        onMain { OfficeFilePicker(activity, activity, controller).open(title, setOf("txt"), { cancelled.incrementAndGet() }) { result.set(it) } }
        val picker = awaitValue("file picker") { findPicker(activity, title) }
        val tabs = onMainValue { descendants(picker).filterIsInstance<TabbedFileManagerPanel>().single() }
        onMain { tabs.openLocation(fixture.path) }
        val row = awaitRow(tabs, file.name)
        onMain {
            val list = activeList(tabs)
            @Suppress("UNCHECKED_CAST")
            val adapter = list.adapter as ListAdapter<AndroidFileManagerController.FileEntry, *>
            assertFalse(adapter.currentList.any { it.name == "hidden.png" })
            assertTrue("the file list must have room for a row", list.height >= (48 * activity.resources.displayMetrics.density).toInt())
            row.performClick()
            row.performClick()
            assertNull("selecting or double-clicking must not return a file", result.get())
            assertTrue(button(picker, activity.getString(R.string.app_file_picker_select)).isEnabled)
            descendants(tabs).first { it.contentDescription == activity.getString(R.string.files_new_tab) }.performClick()
            descendants(tabs).filterIsInstance<TabLayout>().single().getTabAt(0)!!.select()
        }
        val restored = awaitRow(tabs, file.name)
        onMain {
            assertTrue("the selected file remains highlighted on return to its tab", restored.isSelected)
            button(picker, activity.getString(R.string.app_file_picker_select)).performClick()
        }
        await("open result") { result.get() != null }
        assertEquals(file.canonicalPath, File(requireNotNull(result.get()).uri.path!!).canonicalPath)
        assertEquals(0, cancelled.get())
        val cancelTitle = "取消选择测试"
        val cancelledResult = AtomicReference<OfficeSource?>()
        onMain { OfficeFilePicker(activity, activity, controller).open(cancelTitle, setOf("txt"), { cancelled.incrementAndGet() }) { cancelledResult.set(it) } }
        val cancelPicker = awaitValue("cancel picker") { findPicker(activity, cancelTitle) }
        onMain { button(cancelPicker, activity.getString(R.string.app_file_picker_cancel)).performClick() }
        await("cancel callback") { cancelled.get() == 1 }
        assertNull(cancelledResult.get())
    }

    @Test fun multiSelectionSurvivesDirectoryAndTabChanges() = withFixture { activity, controller, fixture ->
        val first = File(fixture, "one.txt").apply { writeText("one") }
        val child = File(fixture, "child").apply { mkdirs() }
        val second = File(child, "two.txt").apply { writeText("two") }
        val result = AtomicReference<List<OfficeSource>?>()
        val title = "多选测试文件"
        onMain { OfficeFilePicker(activity, activity, controller).openMultiple(title, setOf("txt")) { result.set(it) } }
        val picker = awaitValue("multi picker") { findPicker(activity, title) }
        val tabs = onMainValue { descendants(picker).filterIsInstance<TabbedFileManagerPanel>().single() }
        onMain { tabs.openLocation(fixture.path) }
        val firstRow = awaitRow(tabs, first.name)
        onMain {
            firstRow.performClick()
            descendants(tabs).first { it.contentDescription == activity.getString(R.string.files_new_tab) }.performClick()
            tabs.openLocation(child.path)
        }
        val secondRow = awaitRow(tabs, second.name)
        onMain {
            secondRow.performClick()
            assertNull(result.get())
            button(picker, activity.getString(R.string.app_file_picker_select)).performClick()
        }
        await("multiple result") { result.get() != null }
        assertEquals(setOf(first.canonicalPath, second.canonicalPath), requireNotNull(result.get()).map { File(it.uri.path!!).canonicalPath }.toSet())
    }

    @Test fun saveValidatesNameAndRequiresReplaceConfirmation() = withFixture { activity, controller, fixture ->
        val existing = File(fixture, "existing.docx").apply { writeText("unchanged") }
        val result = AtomicReference<Uri?>()
        val title = activity.getString(R.string.media_save_file_copy)
        onMain { OfficeFilePicker(activity, activity, controller).save("existing.docx", "docx", {}) { result.set(it) } }
        val picker = awaitValue("save picker") { findPicker(activity, title) }
        val tabs = onMainValue { descendants(picker).filterIsInstance<TabbedFileManagerPanel>().single() }
        onMain { tabs.openLocation(fixture.path) }
        awaitRow(tabs, existing.name)
        onMain {
            val input = descendants(picker).filterIsInstance<TextInputEditText>()
                .single { it.contentDescription == "androiddesktop-files-save-name" }
            input.setText("../outside.docx")
            button(picker, activity.getString(R.string.app_file_picker_save)).performClick()
            assertNotNull(descendants(picker).filterIsInstance<TextInputLayout>().first { it.editText === input }.error)
            assertNull(result.get())
            input.setText("wrong.txt")
            button(picker, activity.getString(R.string.app_file_picker_save)).performClick()
            assertNotNull(descendants(picker).filterIsInstance<TextInputLayout>().first { it.editText === input }.error)
            assertNull(result.get())
            input.setText(existing.name)
            button(picker, activity.getString(R.string.app_file_picker_save)).performClick()
        }
        val replace = awaitValue("replace confirmation") {
            descendants(activity.window.decorView).filterIsInstance<MaterialButton>()
                .firstOrNull { it.isShown && it.text.toString() == activity.getString(R.string.app_file_picker_replace) }
        }
        assertNull(result.get())
        onMain { replace.performClick() }
        await("save result") { result.get() != null }
        assertEquals(existing.canonicalPath, File(requireNotNull(result.get()).path!!).canonicalPath)
        assertEquals("unchanged", existing.readText())
    }

    private fun withFixture(block: (MainActivity, AndroidFileManagerController, File) -> Unit) {
        val context = instrumentation.targetContext
        // A singleTask main window can be resumed without satisfying startActivitySync.
        context.startActivity(Intent(Intent.ACTION_MAIN)
            .setClassName(context, MainActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val activity = awaitValue("resumed MainActivity") {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
                .lastOrNull { !it.isFinishing && !it.isDestroyed && it.window.decorView.width > 0 }
        }
        try {
            val controller = onMainValue {
                val field = MainActivity::class.java.getDeclaredField("fileManagerControllerDelegate").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (field.get(activity) as Lazy<AndroidFileManagerController>).value
            }
            val root = controller.documentsRoot.canonicalFile
            root.mkdirs()
            assertTrue(root.isDirectory)
            val fixture = File(root, "picker-check-${SystemClock.elapsedRealtime()}").canonicalFile
            assertEquals(root, fixture.parentFile)
            assertTrue(fixture.mkdir())
            try { block(activity, controller, fixture) } finally {
                val items = fixture.walkBottomUp().toList()
                assertTrue(items.all { it.canonicalFile == fixture || it.canonicalPath.startsWith(fixture.path + File.separator) })
                items.forEach { assertTrue("remove test fixture ${it.name}", it.delete()) }
            }
        } finally {
            onMain { activity.finishAndRemoveTask() }
            await("closed MainActivity") { onMainValue { activity.isDestroyed } }
        }
    }

    private fun findPicker(activity: Activity, title: String): View? = descendants(activity.window.decorView)
        .firstOrNull { it.isShown && it.contentDescription == title && descendants(it).any { child -> child is TabbedFileManagerPanel } }

    private fun activeList(tabs: TabbedFileManagerPanel): RecyclerView = descendants(tabs)
        .filterIsInstance<FileManagerPanel>().first { it.isShown }.let { panel ->
            descendants(panel).filterIsInstance<RecyclerView>().single()
        }

    private fun awaitRow(tabs: TabbedFileManagerPanel, name: String): View = awaitValue("file row $name") {
        val list = activeList(tabs)
        @Suppress("UNCHECKED_CAST")
        val adapter = list.adapter as ListAdapter<AndroidFileManagerController.FileEntry, *>
        val index = adapter.currentList.indexOfFirst { it.name == name }
        if (index < 0) null else {
            list.scrollToPosition(index)
            list.findViewHolderForAdapterPosition(index)?.itemView
        }
    }

    private fun button(root: View, text: String) = descendants(root).filterIsInstance<MaterialButton>().first { it.text.toString() == text }
    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync { block() }
    private fun <T> onMainValue(block: () -> T): T {
        var value: Any? = null
        onMain { value = block() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }
    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(40)
        }
        fail("Timed out waiting for $label")
    }
    private fun <T : Any> awaitValue(label: String, block: () -> T?): T {
        var value: T? = null
        await(label) {
            onMain { value = block() }
            value != null
        }
        return requireNotNull(value)
    }
}
