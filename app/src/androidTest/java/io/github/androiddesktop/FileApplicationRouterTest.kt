package io.github.androiddesktop

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.accessibilityservice.AccessibilityServiceInfo
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.ListAdapter
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import io.github.androiddesktop.files.FileApplicationRouter
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.FileManagerPanel
import io.github.androiddesktop.files.FileShareTargets
import io.github.androiddesktop.media.BuiltinMediaPanel
import io.github.androiddesktop.office.OfficeFilePicker
import io.github.androiddesktop.office.SelfOfficeDocument
import io.github.androiddesktop.office.SelfOfficeWindowPanel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Verifies persisted suffix choices through attached Material controls and real managed windows. */
@RunWith(AndroidJUnit4::class)
class FileApplicationRouterTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val folder get() = File(context.filesDir, "file-apps-verification").apply { mkdirs() }
    private val defaultsFile get() = File(context.filesDir, "default-file-apps.json")

    @Suppress("DEPRECATION")
    @Test fun weChatSingleAndQqMultipleShareIntentsExposeOnlyReadGrants() {
        val directory = File(context.cacheDir, "file_manager_open").canonicalFile.apply { mkdirs() }
        val files = mutableListOf<File>()
        try {
            repeat(2) { index ->
                val file = File.createTempFile("share-test-", ".txt", directory)
                files.add(file)
                file.writeText("分享测试 $index")
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                fun verify(target: String, action: String, selected: List<File>) {
                    val intent = FileShareTargets.build(activity, selected.map { it.absolutePath }, target)
                    assertEquals(action, intent.action)
                    assertEquals(target, intent.`package`)
                    assertEquals("text/plain", intent.type)
                    assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
                    val streams = if (action == Intent.ACTION_SEND) {
                        listOf(requireNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)))
                    } else {
                        requireNotNull(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
                    }
                    val clip = requireNotNull(intent.clipData)
                    assertEquals(selected.size, streams.size)
                    assertEquals(selected.size, clip.itemCount)
                    streams.forEachIndexed { index, uri ->
                        assertEquals("content", uri.scheme)
                        assertEquals("${context.packageName}.fileprovider", uri.authority)
                        assertEquals(uri, clip.getItemAt(index).uri)
                        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                        assertArrayEquals(selected[index].readBytes(), bytes)
                    }
                }
                verify("com.tencent.mm", Intent.ACTION_SEND, files.take(1))
                verify("com.tencent.mobileqq", Intent.ACTION_SEND_MULTIPLE, files)
            }
        } finally {
            files.forEach { file ->
                check(file.canonicalFile.parentFile == directory && file.name.startsWith("share-test-"))
                check(file.delete())
            }
        }
    }

    @Test fun applicationDocumentsLocationBrowsesDurableWordAndOpensIt() = preservingPreferences {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var controller: AndroidFileManagerController
            scenario.onActivity {
                activity = it
                controller = field<Lazy<AndroidFileManagerController>>(it, "fileManagerControllerDelegate").value
            }
            val created = File(context.filesDir, "documents").apply { mkdirs() }
                .resolve("文件路由-${SystemClock.uptimeMillis()}.docx")
            writeTextDocument(created, "应用文档路由")
            assertEquals(File(context.filesDir, "documents").path, controller.locations.single { it.label == "应用文档" }.path)
            scenario.onActivity {
                OfficeFilePicker(it, it, controller).open("打开文档", setOf("docx")) { selected ->
                    it.openOfficeDocument(selected.uri, selected.title)
                }
            }
            val manager = onMainValue { windows(activity).values.asSequence().flatMap(::descendants)
                .filterIsInstance<FileManagerPanel>().first { it.isShown } }
            onMainAction { manager.openLocation(controller.documentsRoot.absolutePath) }
            @Suppress("UNCHECKED_CAST")
            fun entries() = windows(activity).values.asSequence().flatMap(::descendants).filterIsInstance<RecyclerView>()
                .first().adapter as ListAdapter<AndroidFileManagerController.FileEntry, *>
            await("durable Word listed in document location") {
                onMain { entries().currentList.any { it.name == created.name } }
            }
            onMainAction {
                val list = windows(activity).values.asSequence().flatMap(::descendants).filterIsInstance<RecyclerView>().first()
                list.scrollToPosition(entries().currentList.indexOfFirst { it.name == created.name })
            }
            await("durable Word appears in the document location") {
                onMain { windows(activity).values.asSequence().flatMap(::descendants).filterIsInstance<RecyclerView>()
                    .first().findViewHolderForAdapterPosition(entries().currentList.indexOfFirst { it.name == created.name }) != null }
            }
            screenshot("application-documents.png")
            onMainAction {
                val list = windows(activity).values.asSequence().flatMap(::descendants).filterIsInstance<RecyclerView>().first()
                val row = requireNotNull(list.findViewHolderForAdapterPosition(entries().currentList.indexOfFirst { it.name == created.name }))
                row.itemView.performClick()
                assertTrue("selection must wait for confirmation", office(activity).isEmpty())
                click(activity, activity.getString(R.string.app_file_picker_select))
            }
            await("picked Word opens a managed native editor") { onMain { office(activity).size == 1 } }
            val panel = onMainValue { office(activity).values.single() }
            await("picked native Word document ready") {
                js(panel.webView, "document.querySelector('#loading').hidden === true && document.querySelector('#paper-wrap').hidden === false") == "true"
            }
            android.util.Log.i("AndroiddesktopFileAppsTest", "FILE_DOCUMENTS_LOCATION_OK durable=true correctRoot=true pickedSelfOffice=true")
        }
    }

    @Test fun nativeSuffixHandlersOpenRealTextAndWordWindows() = preservingPreferences {
        val text = File(folder, "独立文本.TXT").apply { writeText("默认应用真实打开 中文 Ω 🐱", Charsets.UTF_8) }
        val word = File(folder, "独立文档.DOCX").also { writeTextDocument(it, "默认应用真实打开 Word") }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it; it.openFileDocument(text) }
            await("TXT routed into managed editor") {
                onMain { media(activity).values.singleOrNull()?.let { panel ->
                    descendants(panel).filterIsInstance<TextInputEditText>().any { it.text.toString().contains("默认应用真实打开") }
                } == true }
            }
            onMainAction {
                assertTrue(media(activity).keys.all { windows(activity).containsKey(it) })
                activity.openFileDocument(word)
            }
            await("DOCX routed into managed Office editor") { onMain { office(activity).size == 1 } }
            val panel = onMainValue { office(activity).values.single() }
            await("self Office document rendered") {
                js(panel.webView, "document.querySelector('#loading').hidden === true && document.querySelector('#paper-wrap').hidden === false && document.querySelectorAll('[data-paragraph]').length > 0") == "true"
            }
            onMainAction { assertTrue(office(activity).keys.all { windows(activity).containsKey(it) }) }
            android.util.Log.i("AndroiddesktopFileAppsTest", "FILE_NATIVE_ROUTE_OK txt=true docx=true managed=true")
        }
    }

    @Test fun sameSourceReusesOfficeWindowAndUnsupportedFormatsStayClosed() = preservingPreferences {
        val word = File(folder, "同源文档.docx").also { writeTextDocument(it, "同源文档") }
        val pdf = File(folder, "暂不支持.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            onMainAction {
                activity.openOfficeDocument(Uri.fromFile(word), word.name)
                activity.openOfficeDocument(Uri.fromFile(word), word.name)
                assertEquals(1, office(activity).size)
                activity.openOfficeDocument(Uri.fromFile(pdf), pdf.name)
                assertEquals(1, office(activity).size)
            }
            await("single source keeps one self Office window") {
                onMain { office(activity).size == 1 }
            }
            assertEquals(3, pdf.readBytes().size)
            android.util.Log.i("AndroiddesktopFileAppsTest", "FILE_OFFICE_SOURCE_OK reused=true unsupportedClosed=true untouched=true")
        }
    }

    @Test fun inlineAssociationsPersistAskAndBuiltinAfterRestart() = preservingPreferences {
        val input = File(folder, "persisted.txt").apply { writeText("持久默认应用 🐱", Charsets.UTF_8) }
        fun select(label: String, expected: String) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var settings: DesktopSettingsPanel
                scenario.onActivity {
                    activity = it
                    val host = field<MainActivity.DesktopHost>(it, "desktopHost")
                    host.openSettingsPage("FileApplications")
                    settings = host.settingsPanels.values.last()
                }
                await("inline TXT row") { onMain {
                    descendants(settings).any { it.contentDescription == "打开方式 .txt" && it.isShown }
                } }
                val before = onMainValue { windows(activity).size }
                onMainAction { descendants(settings).first { it.contentDescription == "打开方式 .txt" }.performClick() }
                await("inline handlers") { onMain {
                    descendants(settings).any { it.contentDescription == ".txt · $label" && it.isShown }
                } }
                onMainAction {
                    assertEquals(before, windows(activity).size)
                    descendants(settings).first { it.contentDescription == ".txt · $label" }.performClick()
                }
                await("association saved") { defaults().optString("txt") == expected }
            }
        }
        select("每次询问", "ask")
        select("Androiddesktop 文本", "builtin:text")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it; it.openFileDocument(input) }
            await("builtin default survives restart without asking") { onMain { media(activity).size == 1 } }
            onMainAction {
                assertFalse(windows(activity).values.any { findAppCard(it, "Androiddesktop 文本") != null })
                activity.openFileDocument(input, input.name, choose = true)
            }
            await("explicit Open With overrides saved default") {
                onMain { windows(activity).values.any { findAppCard(it, "Androiddesktop 文本")?.let(::settled) == true } }
            }
            screenshot("open-with-managed.png")
            android.util.Log.i("AndroiddesktopFileAppsTest", "FILE_DEFAULTS_OK inlineList=true ask=true persistedBuiltin=true restart=true explicitOpenWith=true")
        }
    }

    private fun preservingPreferences(action: () -> Unit) {
        val previous = defaultsFile.takeIf { it.exists() }?.readBytes()
        val store = DesktopCustomizationStore(context)
        val customization = store.load()
        val scale = GlobalUiScale.scale(context, DesktopDisplayMode.Desktop)
        val font = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        defaultsFile.writeText("{}", Charsets.UTF_8)
        store.save(customization.copy(displayMode = DesktopDisplayMode.Desktop))
        GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
        GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
        try { action() } finally {
            if (previous == null) defaultsFile.delete() else defaultsFile.writeBytes(previous)
            store.save(customization)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, scale)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, font)
        }
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(160, 5000)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { File(folder, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }
    private fun defaults() = JSONObject(defaultsFile.readText(Charsets.UTF_8))
    private fun writeTextDocument(file: File, text: String) {
        file.parentFile?.mkdirs()
        SelfOfficeDocument.createText("docx").use { document ->
            document.execute(
                JSONObject()
                    .put("action", "replace_run_text")
                    .put("paragraph", 0)
                    .put("run", 0)
                    .put("text", text),
            )
            document.execute(
                JSONObject()
                    .put("action", "snapshot_to")
                    .put("path", file.absolutePath),
            )
        }
    }
    @Suppress("UNCHECKED_CAST") private fun <T> field(owner: Any, name: String): T = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T
    private fun media(activity: MainActivity) = field<Map<Int, BuiltinMediaPanel>>(activity, "mediaPanels")
    private fun office(activity: MainActivity) = field<Map<Int, SelfOfficeWindowPanel>>(activity, "officePanels")
    private fun windows(activity: MainActivity) = field<Map<Int, View>>(activity, "columnViews")
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun findAppCard(view: View, label: String) =
        descendants(view).filterIsInstance<com.google.android.material.card.MaterialCardView>()
            .firstOrNull { it.contentDescription == label && it.isShown && it.isClickable }

    private fun findButton(view: View, label: String) = descendants(view).filterIsInstance<MaterialButton>().firstOrNull { it.text.toString() == label }
    private fun click(activity: MainActivity, label: String) {
        // Managed dialogs share one Activity window, so a screen-coordinate tap can hit a sibling
        // window. Resolve the live Material control only after proving its window is topmost.
        val activeWindows = windows(activity)
        val button = requireNotNull(
            activeWindows.values.asSequence()
                .flatMap(::descendants)
                .filterIsInstance<MaterialButton>()
                .filter { it.text.toString() == label }
                .maxByOrNull(::windowOrder),
        )
        val buttonWindow = frame(button)
        val visible = android.graphics.Rect()
        assertTrue("visible Material action $label", button.isShown && button.getGlobalVisibleRect(visible))
        assertTrue("enabled Material action $label", button.isEnabled)
        val pointX = visible.centerX()
        val pointY = visible.centerY()
        val covering = activeWindows.values.filter { window ->
            val bounds = android.graphics.Rect()
            window.isShown && window.getGlobalVisibleRect(bounds) && bounds.contains(pointX, pointY)
        }.maxByOrNull(::windowOrder)
        assertSame("Material action $label must belong to the top window", buttonWindow, covering)
        assertTrue("Material action $label did not accept the click", button.performClick())
    }
    private fun windowOrder(view: View): Int {
        val window = frame(view)
        return (window.parent as? ViewGroup)?.indexOfChild(window) ?: -1
    }
    private fun frame(view: View): View {
        var current = view
        while (current !is BorderlessDesktopWindow) current = current.parent as View
        return current
    }
    private fun settled(view: View): Boolean {
        val frame = frame(view)
        return frame.isShown && frame.alpha >= 0.99f && frame.scaleX == 1f && frame.scaleY == 1f && frame.clipBounds == null
    }
    private fun onMainAction(action: () -> Unit) = instrumentation.runOnMainSync { action() }
    private fun <T> onMainValue(action: () -> T): T {
        var result: T? = null
        onMainAction { result = action() }
        return requireNotNull(result)
    }
    private fun onMain(check: () -> Boolean) = onMainValue(check)
    private fun js(view: WebView, code: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        onMainAction { view.evaluateJavascript(code) { result = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return result
    }
    private fun await(stage: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) { if (check()) return; SystemClock.sleep(50) }
        screenshot("failure.png")
        val roots = instrumentation.uiAutomation.windows.joinToString("\n") { window -> "${window.type}: ${window.root}" }
        File(folder, "failure-windows.txt").writeText("$stage\n$roots", Charsets.UTF_8)
        fail("Timed out: $stage")
    }
}
