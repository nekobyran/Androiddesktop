package io.github.androiddesktop

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.util.AtomicFile
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.office.OfficeDocuments
import io.github.androiddesktop.office.OfficeSource
import io.github.androiddesktop.office.SelfOfficeDocument
import io.github.androiddesktop.office.SelfOfficeWindowPanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MainSpreadsheetRuntimeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var failureDiagnostic: (() -> String)? = null

    @Test
    fun spreadsheetViewportReturnsToBaselineAfterWindowResize() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val scale = GlobalUiScale.scale(context, DesktopDisplayMode.Desktop)
        val font = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        try {
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Freeform, dockDirection = DesktopBarDirection.Bottom,
                autoHideDock = true, lockLandscape = false))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                dismissRationale(activity)
                val previous = onMainValue { panels(activity).keys.toSet() }
                onMain {
                    val app = MainActivity::class.java.getDeclaredMethod("spreadsheetApp").apply { isAccessible = true }.invoke(activity)
                    MainActivity::class.java.getDeclaredMethod("openAppInDesktopWindow", DesktopApp::class.java,
                        View::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                        .invoke(activity, app, null, true)
                }
                var id = -1
                lateinit var panel: SelfOfficeWindowPanel
                lateinit var frame: BorderlessDesktopWindow
                await("resize spreadsheet window") {
                    onMainValue {
                        val entry = panels(activity).entries.firstOrNull { it.key !in previous } ?: return@onMainValue false
                        id = entry.key; panel = entry.value
                        frame = field<Map<Int, View>>(activity, "columnViews")[id] as? BorderlessDesktopWindow ?: return@onMainValue false
                        panel.isShown && panel.webView.width > 0 && frame.width > 0
                    }
                }
                await("resize workbook creation available") { js(panel.webView, "!!document.querySelector('#create')&&!document.querySelector('#create').disabled") == "true" }
                tapWeb(panel.webView, "#create")
                await("resize workbook ready") { js(panel.webView, "!document.querySelector('#formula').readOnly") == "true" }
                val inset = onMainValue { frame.width - panel.webView.width }
                val height = onMainValue { frame.height }
                fun resize(width: Int) {
                    onMain { frame.applyWindowBounds(Rect(0, 0, width + inset, height)) }
                    await("native WebView width $width") { onMainValue { panel.webView.width == width && frame.height == height } }
                }
                resize(1120)
                tapWeb(panel.webView, "#formula")
                val input = inputConnection(panel.webView)
                onInputThread(input) { commitText("RESIZE", 1) }
                await("resize formula input") { js(panel.webView, "document.querySelector('#formula').value") == JSONObject.quote("RESIZE") }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                await("resize input committed and selection advanced") {
                    js(panel.webView, "document.querySelector('#active-cell').textContent.startsWith('A2 ')&&document.querySelector('#commit-edit').disabled") == "true"
                }
                awaitCell(panel.webView, "A1", "RESIZE")
                selectCell(panel.webView, "A2")
                await("resize grid focused without active edit") {
                    js(panel.webView, "document.activeElement===document.querySelector('#cell-editor')&&document.querySelector('#commit-edit').disabled") == "true"
                }
                val wide = stableViewport(panel.webView, "wide")
                resize(675)
                val narrow = stableViewport(panel.webView, "narrow")
                resize(1120)
                val restored = stableViewport(panel.webView, "restored")
                assertEquals(1120, wide.getInt("nativeWidth"))
                assertEquals(675, narrow.getInt("nativeWidth"))
                assertEquals(1120, restored.getInt("nativeWidth"))
                assertEquals("visual viewport scale must return to baseline", wide.getDouble("scale"), restored.getDouble("scale"), 0.02)
                assertEquals("logical viewport must return to baseline", wide.getDouble("innerWidth"), restored.getDouble("innerWidth"), 2.0)
                assertEquals("visual viewport width must return to baseline", wide.getDouble("visualWidth"), restored.getDouble("visualWidth"), 2.0)
                assertEquals("DPR must remain stable", wide.getDouble("dpr"), restored.getDouble("dpr"), 0.02)
                assertEquals("canvas width must return to baseline", wide.getDouble("canvasWidth"), restored.getDouble("canvasWidth"), 2.0)
                assertEquals("viewport configuration must return to baseline", wide.getString("meta"), restored.getString("meta"))
                for (edge in listOf("saveLeft", "saveTop", "saveRight", "saveBottom")) {
                    assertEquals("save button $edge must return to baseline", wide.getDouble(edge), restored.getDouble(edge), 2.0)
                }
                assertTrue("save button must be visible at baseline", wide.getBoolean("saveVisible"))
                assertTrue("save button must be visible after restore", restored.getBoolean("saveVisible"))
            }
        } finally {
            store.save(original)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, scale)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, font)
        }
    }

    @Test
    fun workbookClipboardHistoryCompositionSaveAndReopen() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val previousRecent = OfficeDocuments.recent(context)
        val target = File(context.filesDir, "documents/sheet-${UUID.randomUUID()}.xlsx")
        val uri = Uri.fromFile(target)
        val marker = "组合输入猫咪"
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, dockDirection = DesktopBarDirection.Bottom,
                autoHideDock = true, lockLandscape = false))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                dismissRationale(activity)
                val initial = onMainValue { panels(activity).keys.toSet() }
                onMain {
                    val app = MainActivity::class.java.getDeclaredMethod("spreadsheetApp").apply { isAccessible = true }.invoke(activity)
                    MainActivity::class.java.getDeclaredMethod("openAppInDesktopWindow", DesktopApp::class.java,
                        View::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                        .invoke(activity, app, null, true)
                }
                var id = -1
                lateinit var panel: SelfOfficeWindowPanel
                await("spreadsheet window") {
                    onMainValue {
                        val entry = panels(activity).entries.firstOrNull { it.key !in initial } ?: return@onMainValue false
                        id = entry.key; panel = entry.value
                        panel.isShown && panel.webView.width > 0 && panel.webView.height > 0
                    }
                }
                failureDiagnostic = { saveDiagnostic(activity, panel, target, id) }
                await("new workbook button") { js(panel.webView, "!!document.querySelector('#create')&&!document.querySelector('#create').disabled") == "true" }
                tapWeb(panel.webView, "#create")
                await("workbook ready") { js(panel.webView, "!document.querySelector('#formula').readOnly&&!document.querySelector('#paste').disabled") == "true" }
                assertEquals("true", js(panel.webView, "(()=>{const s=document.querySelector('#stage').getBoundingClientRect();const f=document.querySelector('#formula').getBoundingClientRect();return s.width>0&&s.height>0&&f.left>=0&&f.right<=innerWidth})()"))
                onMain { (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("spreadsheet test", "2\t3\n猫咪\t=A1+B1")) }
                tapWeb(panel.webView, "#paste")
                awaitCell(panel.webView, "A1", "2")
                awaitCell(panel.webView, "B2", "5")
                tapWeb(panel.webView, "#undo")
                awaitCell(panel.webView, "B2", "空白")
                tapWeb(panel.webView, "#redo")
                awaitCell(panel.webView, "B2", "5")
                tapWeb(panel.webView, "#save-as")
                lateinit var dropdown: MaterialAutoCompleteTextView
                await("save picker") {
                    onMainValue {
                        dropdown = descendants(field<View>(activity, "rootLayer"))
                            .filterIsInstance<MaterialAutoCompleteTextView>().firstOrNull { it.contentDescription == "文档位置" }
                            ?: return@onMainValue false
                        dropdown.isShown
                    }
                }
                chooseDropdown(dropdown, "应用文档")
                lateinit var dialog: View
                onMain {
                    dialog = requireNotNull(findDescription(field(activity, "rootLayer"), "Material 3 弹窗：保存文件副本"))
                    val layout = descendants(dialog).filterIsInstance<TextInputLayout>()
                        .single { it.isShown && it.hint?.toString() == "文件名" }
                    val name = requireNotNull(layout.editText as? TextInputEditText)
                    name.setText(target.name)
                    assertEquals(target.name, name.text.toString())
                }
                lateinit var save: View
                await("save action") { onMainValue { save = findText(dialog, "保存") ?: return@onMainValue false; save.isShown && save.isEnabled } }
                tap(save)
                await("target file created in app documents") { target.isFile }
                await("saved workbook is clean") { !onMainValue { panel.hasUnsavedChanges } }
                await("save dialog removed") {
                    onMainValue { findDescription(field(activity, "rootLayer"), "Material 3 弹窗：保存文件副本") == null }
                }
                await("spreadsheet owner focus restored") {
                    onMainValue {
                        field<NiriStyleWindowManager>(activity, "niriManager").isFocused(id) && field<Boolean>(panel, "foreground")
                    }
                }
                onMain {
                    assertTrue("spreadsheet window must regain focus", field<NiriStyleWindowManager>(activity, "niriManager").isFocused(id))
                    assertTrue("spreadsheet panel must return to foreground", field<Boolean>(panel, "foreground"))
                }
                selectCell(panel.webView, "C1")
                tapWeb(panel.webView, "#formula")
                val connection = inputConnection(panel.webView)
                onInputThread(connection) { setComposingText(marker, 1) }
                await("composing draft") { js(panel.webView, "document.querySelector('#formula').value") == JSONObject.quote(marker) }
                lateinit var close: View
                await("close control") { onMainValue { close = findDescription(field<Map<Int, View>>(activity, "columnViews")[id] ?: return@onMainValue false, "关闭") ?: return@onMainValue false; close.isShown } }
                tap(close)
                lateinit var saveClose: View
                await("close flush and confirmation") { onMainValue { saveClose = findText(field(activity, "rootLayer"), "保存并继续") ?: return@onMainValue false; saveClose.isShown } }
                tap(saveClose)
                await("window closed") { onMainValue { id !in panels(activity) } }
                val beforeOpen = onMainValue { panels(activity).keys.toSet() }
                onMain { activity.openOfficeDocument(uri, target.name) }
                var reopenedId = -1
                lateinit var reopened: SelfOfficeWindowPanel
                await("saved workbook reopened") {
                    onMainValue {
                        val entry = panels(activity).entries.firstOrNull { it.key !in beforeOpen } ?: return@onMainValue false
                        reopenedId = entry.key; reopened = entry.value
                        failureDiagnostic = { saveDiagnostic(activity, reopened, target, reopenedId) }
                        reopened.isShown && reopened.webView.width > 0
                    }
                }
                failureDiagnostic = { saveDiagnostic(activity, reopened, target, reopenedId) }
                await("reopened workbook ready") { js(reopened.webView, "!document.querySelector('#address').disabled") == "true" }
                awaitCell(reopened.webView, "B2", "5")
                awaitCell(reopened.webView, "A2", "猫咪")
                awaitCell(reopened.webView, "C1", marker)
                selectCell(reopened.webView, "B2")
                await("formula retained") { js(reopened.webView, "document.querySelector('#formula').value") == JSONObject.quote("=A1+B1") }
                val count = onMainValue { panels(activity).size }
                onMain { activity.openOfficeDocument(uri, target.name) }
                instrumentation.waitForIdleSync()
                assertEquals("same URI must reuse the managed window", count, onMainValue { panels(activity).size })
                assertTrue(onMainValue { reopenedId in panels(activity) })
            }
        } finally {
            failureDiagnostic = null
            store.save(original)
            val current = OfficeDocuments.recent(context).filterNot { it.uri == uri }
            val merged = current + previousRecent.filter { old -> current.none { it.uri == old.uri } }
            val atomic = AtomicFile(File(context.filesDir, "office-recent.json"))
            val output = atomic.startWrite()
            try {
                val json = JSONArray().apply { merged.forEach { put(JSONObject().put("uri", it.uri.toString()).put("title", it.title)) } }
                output.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output)
            } catch (error: Exception) { atomic.failWrite(output); throw error }
            target.delete()
        }
    }

    @Test
    fun authoredRangeFormattingSurvivesHistoryAndReopen() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val previousRecent = OfficeDocuments.recent(context)
        val target = File(context.cacheDir, "format-author-${UUID.randomUUID()}.xlsx")
        val uri = Uri.fromFile(target)
        try {
            instrumentation.context.assets.open("g3-styles-types.xlsx").use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, dockDirection = DesktopBarDirection.Bottom,
                autoHideDock = true, lockLandscape = false))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                dismissRationale(activity)
                var previous = onMainValue { panels(activity).keys.toSet() }
                fun open(): Pair<Int, SelfOfficeWindowPanel> {
                    onMain { activity.openOfficeDocument(uri, target.name) }
                    var id = -1
                    lateinit var panel: SelfOfficeWindowPanel
                    await("format workbook window") {
                        onMainValue {
                            val entry = panels(activity).entries.firstOrNull { it.key !in previous } ?: return@onMainValue false
                            id = entry.key; panel = entry.value
                            panel.isShown && panel.webView.width > 0 && panel.webView.height > 0
                        }
                    }
                    failureDiagnostic = { saveDiagnostic(activity, panel, target, id) }
                    await("format workbook ready") { js(panel.webView, "!document.querySelector('#address').disabled") == "true" }
                    return id to panel
                }
                fun close(id: Int) {
                    lateinit var button: View
                    await("format workbook close") {
                        onMainValue {
                            val frame = field<Map<Int, View>>(activity, "columnViews")[id] ?: return@onMainValue false
                            button = findDescription(frame, "关闭") ?: return@onMainValue false
                            button.isShown
                        }
                    }
                    tap(button)
                    await("format workbook closed") { onMainValue { id !in panels(activity) } }
                }
                fun cell(panel: SelfOfficeWindowPanel, address: String): JSONObject {
                    val engine = field<Any>(panel, "engine")
                    return field<ExecutorService>(engine, "executor").submit<JSONObject> {
                        field<SelfOfficeDocument>(engine, "document").query(JSONObject().put("query", "computed_cells")
                            .put("sheet", "xl/worksheets/sheet1.xml").put("start", address).put("end", address))
                            .getJSONArray("cells").getJSONObject(0)
                    }.get(10, TimeUnit.SECONDS)
                }
                fun change(web: WebView, selector: String, value: String) {
                    await("format control ready $selector") {
                        js(web, "(()=>{const e=document.querySelector(${JSONObject.quote(selector)});return !!e&&!e.disabled})()") == "true"
                    }
                    assertEquals("true", js(web, "(()=>{const e=document.querySelector(${JSONObject.quote(selector)});if(!e||e.disabled)return false;e.value=${JSONObject.quote(value)};e.dispatchEvent(new Event('change',{bubbles:true}));return true})()"))
                }
                fun verify(panel: SelfOfficeWindowPanel, outsideStyle: String) {
                    for (address in listOf("A2", "B2")) {
                        val style = cell(panel, address).getJSONObject("style")
                        assertEquals(16.0, style.getDouble("fontSizePt"), 0.01)
                        assertEquals("#123456", style.getString("color").uppercase())
                        assertEquals("#FF0000", style.getString("fill").uppercase())
                        assertEquals("0.00%", style.getString("numberFormat"))
                        assertTrue(style.getBoolean("bold"))
                    }
                    assertEquals(outsideStyle, cell(panel, "C2").getJSONObject("style").toString())
                    awaitCell(panel.webView, "A2", "12.50%")
                    await("format controls reflect selected cell") {
                        js(panel.webView, "document.querySelector('#font-size').value==='16'&&document.querySelector('#text-color').value.toLowerCase()==='#123456'&&document.querySelector('#fill-color').value.toLowerCase()==='#ff0000'&&document.querySelector('#number-format').value==='percent'&&document.querySelector('#bold').getAttribute('aria-pressed')==='true'") == "true"
                    }
                    selectCell(panel.webView, "C2")
                    await("authored fill drawn on canvas") {
                        js(panel.webView, """(()=>{const c=document.querySelector('#grid'),r=c.getBoundingClientRect(),s=getComputedStyle(document.documentElement),x=parseFloat(s.getPropertyValue('--header-width'))+6,y=2*parseFloat(s.getPropertyValue('--header-height'))+5;return Array.from(c.getContext('2d').getImageData(Math.floor(x*c.width/r.width),Math.floor(y*c.height/r.height),1,1).data).join(',')})()""") == JSONObject.quote("255,0,0,255")
                    }
                }

                val (firstId, first) = open()
                val web = first.webView
                for ((address, value) in listOf("A2" to "0.125", "B2" to "0.5", "C2" to "0.25")) {
                    selectCell(web, address)
                    tapWeb(web, "#formula")
                    onInputThread(inputConnection(web)) { commitText(value, 1) }
                    await("input $address") { js(web, "document.querySelector('#formula').value") == JSONObject.quote(value) }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                    awaitCell(web, address, value)
                }
                val outsideStyle = cell(first, "C2").getJSONObject("style").toString()
                tapWeb(web, "#address")
                assertEquals("true", js(web, "(()=>{const e=document.querySelector('#address');if(document.activeElement!==e||e.disabled)return false;Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,'A2:B2');e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',bubbles:true,cancelable:true}));return true})()"))
                await("range selected") { js(web, "document.querySelector('#position').textContent.includes('A2:B2')") == "true" }
                await("format controls enabled") { js(web, "[...document.querySelectorAll('[data-cap=format]')].every(e=>!e.disabled)") == "true" }
                assertTrue("fixture A2 starts bold", cell(first, "A2").getJSONObject("style").getBoolean("bold"))
                assertTrue("fixture B2 starts bold", cell(first, "B2").getJSONObject("style").getBoolean("bold"))
                tapWeb(web, "#bold")
                await("fixture bold cleared across range") {
                    !cell(first, "A2").getJSONObject("style").optBoolean("bold") &&
                        !cell(first, "B2").getJSONObject("style").optBoolean("bold")
                }
                change(web, "#font-size", "16")
                await("font size applied") { cell(first, "A2").getJSONObject("style").optDouble("fontSizePt") == 16.0 }
                change(web, "#text-color", "#123456")
                await("text color applied") { cell(first, "A2").getJSONObject("style").optString("color").equals("#123456", true) }
                change(web, "#fill-color", "#ff0000")
                await("fill applied") { cell(first, "A2").getJSONObject("style").optString("fill").equals("#ff0000", true) }
                change(web, "#number-format", "percent")
                await("percent applied") { cell(first, "A2").getJSONObject("style").optString("numberFormat") == "0.00%" }
                tapWeb(web, "#bold")
                await("bold applied") { cell(first, "A2").getJSONObject("style").optBoolean("bold") }
                tapWeb(web, "#undo")
                await("bold undone") { !cell(first, "A2").getJSONObject("style").optBoolean("bold") }
                tapWeb(web, "#redo")
                await("bold redone") { cell(first, "A2").getJSONObject("style").optBoolean("bold") }
                verify(first, outsideStyle)
                selectCell(web, "A2")
                android.util.Log.i("SpreadsheetFormatQA", "before-save ${saveDiagnostic(activity, first, target, firstId)}")
                tapWeb(web, "#save")
                await("authored format saved") { !onMainValue { first.hasUnsavedChanges } }
                close(firstId)
                previous = onMainValue { panels(activity).keys.toSet() }
                val (secondId, second) = open()
                verify(second, outsideStyle)
                selectCell(second.webView, "A2")
                android.util.Log.i("SpreadsheetFormatQA", "after-reopen ${saveDiagnostic(activity, second, target, secondId)}")
                close(secondId)
            }
        } finally {
            failureDiagnostic = null
            store.save(original)
            val current = OfficeDocuments.recent(context).filterNot { it.uri == uri }
            val merged = current + previousRecent.filter { old -> current.none { it.uri == old.uri } }
            val atomic = AtomicFile(File(context.filesDir, "office-recent.json"))
            val output = atomic.startWrite()
            try {
                val json = JSONArray().apply { merged.forEach { put(JSONObject().put("uri", it.uri.toString()).put("title", it.title)) } }
                output.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output)
            } catch (error: Exception) { atomic.failWrite(output); throw error }
            target.delete()
        }
    }

    @Test
    fun sheetDimensionsEditHitHistoryAndSaveReopen() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val previousRecent = OfficeDocuments.recent(context)
        val target = File(context.cacheDir, "dimensions-${UUID.randomUUID()}.xlsx")
        val uri = Uri.fromFile(target)
        try {
            java.util.zip.ZipInputStream(instrumentation.context.assets.open("g3-styles-types.xlsx")).use { input ->
                java.util.zip.ZipOutputStream(target.outputStream()).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        output.putNextEntry(java.util.zip.ZipEntry(entry.name))
                        if (entry.name == "xl/worksheets/sheet1.xml") {
                            val xml = input.readBytes().toString(Charsets.UTF_8)
                                .replace("<sheetData>", "<sheetFormatPr defaultRowHeight=\"15\"/><cols><col min=\"2\" max=\"2\" width=\"14\" customWidth=\"1\"/><col min=\"3\" max=\"3\" hidden=\"1\"/></cols><sheetData>")
                                .replace("</sheetData>", "<row r=\"2\" ht=\"30\" customHeight=\"1\"><c r=\"A2\" t=\"inlineStr\"><is><t>Large text</t></is></c><c r=\"B2\" t=\"inlineStr\"><is><t>Before</t></is></c></row><row r=\"3\" hidden=\"1\"><c r=\"A3\" t=\"inlineStr\"><is><t>Hidden row</t></is></c></row></sheetData>")
                            output.write(xml.toByteArray(Charsets.UTF_8))
                        } else input.copyTo(output)
                        output.closeEntry()
                        input.closeEntry()
                    }
                }
            }
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, dockDirection = DesktopBarDirection.Bottom,
                autoHideDock = true, lockLandscape = false))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                dismissRationale(activity)
                var previous = onMainValue { panels(activity).keys.toSet() }
                fun open(): Pair<Int, SelfOfficeWindowPanel> {
                    onMain { activity.openOfficeDocument(uri, target.name) }
                    var id = -1
                    lateinit var panel: SelfOfficeWindowPanel
                    await("dimension workbook window") {
                        onMainValue {
                            val entry = panels(activity).entries.firstOrNull { it.key !in previous } ?: return@onMainValue false
                            id = entry.key; panel = entry.value
                            panel.isShown && panel.webView.width > 0 && panel.webView.height > 0
                        }
                    }
                    failureDiagnostic = { saveDiagnostic(activity, panel, target, id) }
                    await("dimension controls ready") { js(panel.webView, "!document.querySelector('#dimensions').disabled") == "true" }
                    return id to panel
                }
                fun close(id: Int) {
                    lateinit var button: View
                    await("dimension workbook close") {
                        onMainValue {
                            val frame = field<Map<Int, View>>(activity, "columnViews")[id] ?: return@onMainValue false
                            button = findDescription(frame, "关闭") ?: return@onMainValue false
                            button.isShown
                        }
                    }
                    tap(button)
                    await("dimension workbook closed") { onMainValue { id !in panels(activity) } }
                }
                fun dimensions(panel: SelfOfficeWindowPanel): JSONObject {
                    val engine = field<Any>(panel, "engine")
                    return field<ExecutorService>(engine, "executor").submit<JSONObject> {
                        field<SelfOfficeDocument>(engine, "document").query(JSONObject().put("query", "sheet_dimensions")
                            .put("sheet", "xl/worksheets/sheet1.xml"))
                    }.get(10, TimeUnit.SECONDS)
                }
                fun span(panel: SelfOfficeWindowPanel, axis: String, index: Int): JSONObject {
                    val data = dimensions(panel)
                    val spans = data.getJSONArray(axis)
                    val found = (0 until spans.length()).map { spans.getJSONObject(it) }
                        .firstOrNull { index in it.getInt("start")..it.getInt("end") }
                    val defaults = data.getJSONObject("defaults")
                    val row = axis == "rows"
                    val size = if (row) "heightPt" else "width"
                    val defaultSize = if (row) "rowHeightPt" else "columnWidth"
                    return JSONObject().put("hidden", found?.optBoolean("hidden") ?: (row && defaults.optBoolean("rowHidden")))
                        .put(size, if (found != null && !found.isNull(size)) found.get(size) else defaults.opt(defaultSize))
                }
                fun setControl(web: WebView, selector: String, value: String) {
                    assertEquals("true", js(web, "(()=>{const e=document.querySelector(${JSONObject.quote(selector)});if(!e||e.disabled)return false;e.value=${JSONObject.quote(value)};e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return true})()"))
                }
                fun dialog(web: WebView, axis: String, index: Int, end: Int = index) {
                    tapWeb(web, "#dimensions")
                    await("dimension dialog open") { js(web, "document.querySelector('#dimensions-dialog').open") == "true" }
                    setControl(web, "#dimension-axis", axis)
                    setControl(web, "#dimension-start", index.toString())
                    setControl(web, "#dimension-end", end.toString())
                }
                fun apply(web: WebView) {
                    tapWeb(web, "#dimension-apply")
                    await("dimension dialog closed") { js(web, "!document.querySelector('#dimensions-dialog').open") == "true" }
                }
                fun editorRect(web: WebView): JSONObject {
                    tapWeb(web, "#edit")
                    var previousGeometry = ""
                    var stable = 0
                    await("cell editor focus and stable geometry") {
                        val geometry = js(web, "(()=>{const e=document.querySelector('#cell-editor'),r=e.getBoundingClientRect();return !e.hidden&&document.activeElement===e&&!document.querySelector('#commit-edit').disabled&&r.width>0&&r.height>0?JSON.stringify([r.left,r.top,r.width,r.height]):''})()")
                        stable = if (geometry != "\"\"" && geometry == previousGeometry) stable + 1 else 0
                        previousGeometry = geometry
                        stable >= 1
                    }
                    val result = JSONObject(JSONObject("{\"v\":${js(web, "(()=>{const e=document.querySelector('#cell-editor'),r=e.getBoundingClientRect(),c=document.querySelector('#grid').getContext('2d');c.save();c.font=getComputedStyle(e).font;const m=c.measureText(e.value||' '),textHeight=(m.actualBoundingBoxAscent||0)+(m.actualBoundingBoxDescent||0);c.restore();return JSON.stringify({x:r.left+r.width/2,y:r.top+r.height/2,width:r.width,height:r.height,textHeight,w:innerWidth,h:innerHeight})})()")}}").getString("v"))
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
                    await("cell editor closed and focus restored") {
                        js(web, "(()=>{const e=document.querySelector('#cell-editor');return document.querySelector('#commit-edit').disabled&&getComputedStyle(e).opacity==='0'&&(document.activeElement===e||document.activeElement===document.querySelector('#stage'))})()") == "true"
                    }
                    return result
                }

                val (firstId, first) = open()
                val web = first.webView
                assertEquals(30.0, span(first, "rows", 2).getDouble("heightPt"), 0.01)
                assertEquals(14.0, span(first, "columns", 2).getDouble("width"), 0.01)
                assertTrue(span(first, "rows", 3).getBoolean("hidden"))
                assertTrue(span(first, "columns", 3).getBoolean("hidden"))
                awaitCell(web, "A2", "Large text")
                setControl(web, "#font-size", "36")
                await("large font applied") { js(web, "document.querySelector('#font-size').value==='36'") == "true" && onMainValue { first.hasUnsavedChanges } }
                dialog(web, "row", 2)
                setControl(web, "#dimension-size", "72")
                apply(web)
                await("manual row height") { span(first, "rows", 2).optDouble("heightPt") == 72.0 }
                val manual = editorRect(web)
                assertTrue("36pt text has sufficient manual row height", manual.getDouble("height") >= 96.0)
                dialog(web, "row", 2)
                tapWeb(web, "#dimension-autofit")
                await("autofit complete") {
                    js(web, "!document.querySelector('#dimensions-dialog').open&&document.querySelector('#stage').getAttribute('aria-busy')==='false'&&!document.querySelector('#dimensions').disabled") == "true" &&
                        span(first, "rows", 2).optDouble("heightPt") != 72.0
                }
                val fitted = editorRect(web)
                assertTrue("autofit accommodates actual text bounds", fitted.getDouble("height") >= fitted.getDouble("textHeight") + 8.0)
                awaitCell(web, "B2", "Before")
                val before = editorRect(web)
                dialog(web, "column", 2)
                setControl(web, "#dimension-size", "24")
                apply(web)
                await("column width applied") { span(first, "columns", 2).optDouble("width") == 24.0 }
                val after = editorRect(web)
                assertTrue("editor follows wider column", after.getDouble("width") > before.getDouble("width"))
                val point = onMainValue {
                    val location = IntArray(2).also(web::getLocationOnScreen)
                    Pair(location[0] + (after.getDouble("x") * web.width / after.getDouble("w")).toFloat(),
                        location[1] + (after.getDouble("y") * web.height / after.getDouble("h")).toFloat())
                }
                selectCell(web, "A1")
                tapPoint(point.first, point.second)
                await("wider B2 hit") { js(web, "document.querySelector('#active-cell').textContent.startsWith('B2 ')") == "true" }
                tapWeb(web, "#edit")
                onInputThread(inputConnection(web)) { commitText(" updated", 1) }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                selectCell(web, "B2")
                await("B2 IME edit") { js(web, "document.querySelector('#active-cell').textContent.includes('updated')") == "true" }
                val toolbarSize = js(web, "getComputedStyle(document.querySelector('#dimensions')).fontSize")
                setControl(web, "#zoom", "1.5")
                await("sheet zoom applied") { js(web, "document.querySelector('#zoom').value==='1.5'") == "true" }
                val zoomed = editorRect(web)
                assertTrue("document zoom enlarges cells", zoomed.getDouble("width") > after.getDouble("width") * 1.4)
                assertEquals("document zoom leaves UI font size", toolbarSize, js(web, "getComputedStyle(document.querySelector('#dimensions')).fontSize"))
                setControl(web, "#zoom", "1")
                dialog(web, "row", 3)
                setControl(web, "#dimension-visibility", "visible")
                apply(web)
                await("hidden row shown") { !span(first, "rows", 3).getBoolean("hidden") }
                dialog(web, "column", 3)
                setControl(web, "#dimension-visibility", "visible")
                apply(web)
                await("hidden column shown") { !span(first, "columns", 3).getBoolean("hidden") }
                tapWeb(web, "#undo")
                await("column visibility undone") { span(first, "columns", 3).getBoolean("hidden") }
                tapWeb(web, "#redo")
                await("column visibility redone") { !span(first, "columns", 3).getBoolean("hidden") }
                dialog(web, "row", 1, 1048576)
                setControl(web, "#dimension-visibility", "hidden")
                apply(web)
                await("whole row axis hidden") {
                    dimensions(first).getJSONObject("defaults").getBoolean("rowHidden") && span(first, "rows", 2).getBoolean("hidden")
                }
                dialog(web, "row", 2)
                setControl(web, "#dimension-visibility", "visible")
                apply(web)
                await("row restored by editable index") {
                    dimensions(first).getJSONObject("defaults").getBoolean("rowHidden") && !span(first, "rows", 2).getBoolean("hidden")
                }
                selectCell(web, "A2")
                assertTrue("restored row can open editor", editorRect(web).getDouble("height") > 0.0)
                dialog(web, "row", 1, 1048576)
                setControl(web, "#dimension-visibility", "visible")
                apply(web)
                await("whole row axis restored") { !dimensions(first).getJSONObject("defaults").getBoolean("rowHidden") }
                tapWeb(web, "#save")
                await("dimensions saved") { !onMainValue { first.hasUnsavedChanges } }
                close(firstId)
                previous = onMainValue { panels(activity).keys.toSet() }
                val (secondId, second) = open()
                assertEquals(24.0, span(second, "columns", 2).getDouble("width"), 0.01)
                assertTrue(span(second, "rows", 2).getDouble("heightPt") >= 36.0)
                assertTrue(!span(second, "rows", 3).getBoolean("hidden"))
                assertTrue(!span(second, "columns", 3).getBoolean("hidden"))
                selectCell(second.webView, "B2")
                await("IME edit reopened") { js(second.webView, "document.querySelector('#active-cell').textContent.includes('updated')") == "true" }
                close(secondId)
            }
        } finally {
            failureDiagnostic = null
            store.save(original)
            val current = OfficeDocuments.recent(context).filterNot { it.uri == uri }
            val merged = current + previousRecent.filter { old -> current.none { it.uri == old.uri } }
            val atomic = AtomicFile(File(context.filesDir, "office-recent.json"))
            val output = atomic.startWrite()
            try {
                val json = JSONArray().apply { merged.forEach { put(JSONObject().put("uri", it.uri.toString()).put("title", it.title)) } }
                output.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output)
            } catch (error: Exception) { atomic.failWrite(output); throw error }
            target.delete()
        }
    }

    @Test
    fun sheetAuthoringFlushesImeRewritesReferencesAndSurvivesHistoryAndReopen() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val previousRecent = OfficeDocuments.recent(context)
        val target = File(context.cacheDir, "sheet-author-${UUID.randomUUID()}.xlsx")
        val uri = Uri.fromFile(target)
        val renamed = "业绩 O'Brien"
        val draft = "草稿猫咪"
        try {
            instrumentation.context.assets.open("g3-styles-types.xlsx").use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, dockDirection = DesktopBarDirection.Bottom,
                autoHideDock = true, lockLandscape = false))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                dismissRationale(activity)
                var previous = onMainValue { panels(activity).keys.toSet() }
                fun open(): Pair<Int, SelfOfficeWindowPanel> {
                    onMain { activity.openOfficeDocument(uri, target.name) }
                    var id = -1
                    lateinit var panel: SelfOfficeWindowPanel
                    await("sheet authoring window") {
                        onMainValue {
                            val entry = panels(activity).entries.firstOrNull { it.key !in previous } ?: return@onMainValue false
                            id = entry.key; panel = entry.value
                            panel.isShown && panel.webView.width > 0 && panel.webView.height > 0
                        }
                    }
                    failureDiagnostic = { saveDiagnostic(activity, panel, target, id) }
                    await("sheet authoring ready") {
                        js(panel.webView, "!document.querySelector('#add-sheet').disabled&&!document.querySelector('#rename-sheet').disabled") == "true"
                    }
                    return id to panel
                }
                fun close(id: Int) {
                    lateinit var button: View
                    await("sheet authoring close") {
                        onMainValue {
                            val frame = field<Map<Int, View>>(activity, "columnViews")[id] ?: return@onMainValue false
                            button = findDescription(frame, "关闭") ?: return@onMainValue false
                            button.isShown
                        }
                    }
                    tap(button)
                    await("sheet authoring closed") { onMainValue { id !in panels(activity) } }
                }
                fun activeTab(web: WebView, name: String) {
                    await("active sheet $name") {
                        js(web, "document.querySelector('#tabs [aria-selected=true]')?.textContent===${JSONObject.quote(name)}&&document.querySelector('#stage').getAttribute('aria-busy')==='false'") == "true"
                    }
                }
                fun nameDialog(web: WebView, button: String, name: String) {
                    tapWeb(web, button)
                    await("sheet name dialog") { js(web, "document.querySelector('#sheet-dialog').open&&document.activeElement===document.querySelector('#sheet-name')") == "true" }
                    onInputThread(inputConnection(web)) {
                        setComposingText(name, 1)
                        finishComposingText()
                    }
                    await("sheet name entered") { js(web, "document.querySelector('#sheet-name').value") == JSONObject.quote(name) }
                    tapWeb(web, "#sheet-form button.primary")
                    await("sheet name dialog closed") { js(web, "!document.querySelector('#sheet-dialog').open") == "true" }
                }
                fun enter(web: WebView, address: String, value: String) {
                    selectCell(web, address)
                    tapWeb(web, "#formula")
                    onInputThread(inputConnection(web)) { commitText(value, 1) }
                    await("cell draft $address") { js(web, "document.querySelector('#formula').value") == JSONObject.quote(value) }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                }
                fun verifyReference(web: WebView) {
                    activeTab(web, "Sheet1")
                    awaitCell(web, "A2", draft)
                    awaitCell(web, "B2", "8")
                    await("renamed cross-sheet formula retained") {
                        js(web, "document.querySelector('#formula').value") == JSONObject.quote("='业绩 O''Brien'!A1+1")
                    }
                }

                val (firstId, first) = open()
                val web = first.webView
                selectCell(web, "A2")
                tapWeb(web, "#formula")
                onInputThread(inputConnection(web)) { setComposingText(draft, 1) }
                await("uncommitted IME draft") { js(web, "document.querySelector('#formula').value") == JSONObject.quote(draft) }
                nameDialog(web, "#add-sheet", "数据")
                activeTab(web, "数据")
                enter(web, "A1", "=Sheet1!B1+5")
                awaitCell(web, "A1", "7")
                tapWeb(web, "#tabs button:nth-child(1)")
                activeTab(web, "Sheet1")
                awaitCell(web, "A2", draft)
                enter(web, "B2", "='数据'!A1+1")
                awaitCell(web, "B2", "8")
                tapWeb(web, "#tabs button:nth-child(2)")
                activeTab(web, "数据")
                nameDialog(web, "#rename-sheet", renamed)
                activeTab(web, renamed)
                tapWeb(web, "#tabs button:nth-child(1)")
                verifyReference(web)

                tapWeb(web, "#undo")
                await("rename undone") { js(web, "[...document.querySelectorAll('#tabs button')].some(e=>e.textContent==='数据')") == "true" }
                tapWeb(web, "#undo")
                awaitCell(web, "B2", "空白")
                tapWeb(web, "#tabs button:nth-child(2)")
                activeTab(web, "数据")
                tapWeb(web, "#undo")
                awaitCell(web, "A1", "空白")
                tapWeb(web, "#undo")
                await("add undone and surviving tab active") {
                    js(web, "document.querySelectorAll('#tabs button').length===1&&document.querySelector('#tabs [aria-selected=true]')?.textContent==='Sheet1'") == "true"
                }
                tapWeb(web, "#redo")
                activeTab(web, "数据")
                tapWeb(web, "#redo")
                awaitCell(web, "A1", "7")
                tapWeb(web, "#redo")
                tapWeb(web, "#redo")
                await("rename redone") { js(web, "[...document.querySelectorAll('#tabs button')].some(e=>e.textContent===${JSONObject.quote(renamed)})") == "true" }
                tapWeb(web, "#tabs button:nth-child(1)")
                verifyReference(web)
                tapWeb(web, "#save")
                await("sheet authoring saved") { !onMainValue { first.hasUnsavedChanges } }
                close(firstId)
                previous = onMainValue { panels(activity).keys.toSet() }
                val (secondId, second) = open()
                verifyReference(second.webView)
                assertEquals("true", js(second.webView, "[...document.querySelectorAll('#tabs button')].some(e=>e.textContent===${JSONObject.quote(renamed)})"))
                close(secondId)
            }
        } finally {
            failureDiagnostic = null
            store.save(original)
            val current = OfficeDocuments.recent(context).filterNot { it.uri == uri }
            val merged = current + previousRecent.filter { old -> current.none { it.uri == old.uri } }
            val atomic = AtomicFile(File(context.filesDir, "office-recent.json"))
            val output = atomic.startWrite()
            try {
                val json = JSONArray().apply { merged.forEach { put(JSONObject().put("uri", it.uri.toString()).put("title", it.title)) } }
                output.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output)
            } catch (error: Exception) { atomic.failWrite(output); throw error }
            target.delete()
        }
    }

    @Test
    fun externalStyledWorkbookKeepsTypesAndFillAfterEditAndReopen() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val previousRecent = OfficeDocuments.recent(context)
        val target = File(context.cacheDir, "g3-style-${UUID.randomUUID()}.xlsx")
        val uri = Uri.fromFile(target)
        try {
            instrumentation.context.assets.open("g3-styles-types.xlsx").use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, dockDirection = DesktopBarDirection.Bottom,
                autoHideDock = true, lockLandscape = false))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                dismissRationale(activity)
                var previous = onMainValue { panels(activity).keys.toSet() }
                fun openFixture(): Pair<Int, SelfOfficeWindowPanel> {
                    onMain { activity.openOfficeDocument(uri, target.name) }
                    var id = -1
                    lateinit var panel: SelfOfficeWindowPanel
                    await("external G3 workbook window") {
                        onMainValue {
                            val entry = panels(activity).entries.firstOrNull { it.key !in previous } ?: return@onMainValue false
                            id = entry.key
                            panel = entry.value
                            panel.isShown && panel.webView.width > 0 && panel.webView.height > 0
                        }
                    }
                    failureDiagnostic = { saveDiagnostic(activity, panel, target, id) }
                    await("external G3 workbook ready") { js(panel.webView, "!document.querySelector('#address').disabled") == "true" }
                    return id to panel
                }
                fun verify(panel: SelfOfficeWindowPanel, screenshotName: String) {
                    try {
                        val web = panel.webView
                        awaitCell(web, "A1", "Styled")
                        awaitCell(web, "B1", "1900-01-02")
                        assertEquals(JSONObject.quote("2"), js(web, "document.querySelector('#formula').value"))
                        awaitCell(web, "C1", "2024-02-29")
                        awaitCell(web, "D1", "#DIV/0!")
                        awaitCell(web, "E1", "#DIV/0!")
                        assertEquals(JSONObject.quote("=D1"), js(web, "document.querySelector('#formula').value"))
                        awaitCell(web, "F1", "12.5%")
                        assertEquals(JSONObject.quote("0.125"), js(web, "document.querySelector('#formula').value"))
                        awaitCell(web, "G1", "Theme")
                        val engine = field<Any>(panel, "engine")
                        val worker = field<ExecutorService>(engine, "executor")
                        val payload = worker.submit<JSONObject> {
                            val document = field<SelfOfficeDocument>(engine, "document")
                            JSONObject().put("computed", document.query(JSONObject().put("query", "computed_cells")
                                .put("sheet", "xl/worksheets/sheet1.xml").put("start", "A1").put("end", "G1")))
                                .put("typed", document.query(JSONObject().put("query", "cells")
                                    .put("sheet", "Sheet1").put("start", "C1").put("end", "D1")))
                                .put("clipboard", document.query(JSONObject().put("query", "clipboard_range")
                                    .put("sheet", "xl/worksheets/sheet1.xml").put("start", "B1").put("end", "F1")))
                        }.get(10, TimeUnit.SECONDS)
                        val cells = payload.getJSONObject("computed").getJSONArray("cells")
                        val style = cells.getJSONObject(0).getJSONObject("style")
                        assertEquals("Arial", style.getString("fontFamily"))
                        assertEquals(14.0, style.getDouble("fontSizePt"), 0.01)
                        assertTrue(style.getBoolean("bold") && style.getBoolean("italic") && style.getBoolean("underline"))
                        assertEquals("center", style.getString("align"))
                        assertEquals("#112233", style.getString("color").uppercase())
                        assertEquals("#FF0000", style.getString("fill").uppercase())
                        assertEquals("General", style.getString("numberFormat"))
                        assertEquals("#808080", cells.getJSONObject(6).getJSONObject("style").getString("color").uppercase())
                        val typed = payload.getJSONObject("typed").getJSONArray("cells")
                        assertEquals("date", typed.getJSONObject(0).getJSONObject("value").getString("kind"))
                        assertEquals("2024-02-29", typed.getJSONObject(0).getJSONObject("value").getString("value"))
                        assertEquals("error", typed.getJSONObject(1).getJSONObject("value").getString("kind"))
                        assertEquals("#DIV/0!", typed.getJSONObject(1).getJSONObject("value").getString("value"))
                        assertEquals("1900-01-02\t2024-02-29\t#DIV/0!\t#DIV/0!\t12.5%", payload.getJSONObject("clipboard").getString("text"))
                        selectCell(web, "A1") // Restore the first column into view after inspecting G1.
                        selectCell(web, "B1") // A1 must not carry the selection overlay when sampling its fill.
                        await("A1 red fill drawn on canvas") {
                            js(web, """(()=>{const c=document.querySelector('#grid'),r=c.getBoundingClientRect(),s=getComputedStyle(document.documentElement),x=parseFloat(s.getPropertyValue('--header-width'))+6,y=parseFloat(s.getPropertyValue('--header-height'))+5;return Array.from(c.getContext('2d').getImageData(Math.floor(x*c.width/r.width),Math.floor(y*c.height/r.height),1,1).data).join(',')})()""") == JSONObject.quote("255,0,0,255")
                        }
                        val frames = CountDownLatch(1)
                        onMain { web.postOnAnimation { web.postOnAnimation { frames.countDown() } } }
                        assertTrue("G3 canvas frames must be presented", frames.await(10, TimeUnit.SECONDS))
                        val directory = requireNotNull(context.getExternalFilesDir("g3"))
                        check(directory.isDirectory || directory.mkdirs())
                        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        try {
                            File(directory, screenshotName).outputStream().use {
                                assertTrue("G3 screenshot must be saved", screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                            }
                        } finally { screenshot.recycle() }
                    } catch (error: AssertionError) {
                        val diagnostic = failureDiagnostic?.invoke() ?: "diagnostic unavailable"
                        throw AssertionError("${error.message}; $diagnostic", error)
                    }
                }
                fun close(id: Int) {
                    lateinit var button: View
                    await("G3 workbook close control") {
                        onMainValue {
                            val frame = field<Map<Int, View>>(activity, "columnViews")[id] ?: return@onMainValue false
                            button = findDescription(frame, "关闭") ?: return@onMainValue false
                            button.isShown
                        }
                    }
                    tap(button)
                    await("G3 workbook closed") { onMainValue { id !in panels(activity) } }
                }

                val (firstId, first) = openFixture()
                verify(first, "g3-style-open.png")
                selectCell(first.webView, "A2")
                tapWeb(first.webView, "#formula")
                onInputThread(inputConnection(first.webView)) { commitText("G3 edit", 1) }
                await("G3 native input") { js(first.webView, "document.querySelector('#formula').value") == JSONObject.quote("G3 edit") }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                awaitCell(first.webView, "A2", "G3 edit")
                tapWeb(first.webView, "#save")
                await("G3 workbook saved") { !onMainValue { first.hasUnsavedChanges } }
                close(firstId)
                previous = onMainValue { panels(activity).keys.toSet() }
                val (secondId, second) = openFixture()
                verify(second, "g3-style-reopen.png")
                awaitCell(second.webView, "A2", "G3 edit")
                close(secondId)
            }
        } finally {
            failureDiagnostic = null
            store.save(original)
            val current = OfficeDocuments.recent(context).filterNot { it.uri == uri }
            val merged = current + previousRecent.filter { old -> current.none { it.uri == old.uri } }
            val atomic = AtomicFile(File(context.filesDir, "office-recent.json"))
            val output = atomic.startWrite()
            try {
                val json = JSONArray().apply { merged.forEach { put(JSONObject().put("uri", it.uri.toString()).put("title", it.title)) } }
                output.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output)
            } catch (error: Exception) { atomic.failWrite(output); throw error }
            target.delete()
        }
    }

    private fun panels(activity: MainActivity) = field<Map<Int, SelfOfficeWindowPanel>>(activity, "officePanels")
    private fun stableViewport(web: WebView, stage: String): JSONObject {
        var previous: JSONObject? = null
        var result = JSONObject()
        var stable = 0
        await("two-frame stable viewport $stage") {
            val frames = CountDownLatch(1)
            onMain { web.postOnAnimation { web.postOnAnimation { frames.countDown() } } }
            assertTrue("two frames for $stage", frames.await(10, TimeUnit.SECONDS))
            val value = js(web, "(()=>{const v=visualViewport,b=document.querySelector('#save').getBoundingClientRect(),c=document.querySelector('#grid');return JSON.stringify({innerWidth, dpr:devicePixelRatio, scale:v.scale, visualWidth:v.width, meta:document.querySelector('meta[name=viewport]')?.content||'', canvasWidth:c.clientWidth, saveLeft:b.left, saveTop:b.top, saveRight:b.right, saveBottom:b.bottom, saveVisible:b.width>0&&b.height>0&&b.left>=v.offsetLeft&&b.top>=v.offsetTop&&b.right<=v.offsetLeft+v.width&&b.bottom<=v.offsetTop+v.height})})()")
            val current = JSONObject(JSONObject("{\"v\":$value}").getString("v"))
                .put("nativeWidth", onMainValue { web.width })
            val old = previous
            val same = old != null && old.getInt("nativeWidth") == current.getInt("nativeWidth") &&
                old.getString("meta") == current.getString("meta") && old.getBoolean("saveVisible") == current.getBoolean("saveVisible") &&
                listOf("innerWidth", "dpr", "scale", "visualWidth", "canvasWidth", "saveLeft", "saveTop", "saveRight", "saveBottom")
                    .all { kotlin.math.abs(old.getDouble(it) - current.getDouble(it)) < 0.1 }
            stable = if (same) stable + 1 else 1
            previous = current
            result = current
            stable >= 2
        }
        android.util.Log.i("SpreadsheetResizeTest", "$stage $result")
        return result
    }
    private fun saveDiagnostic(activity: MainActivity, panel: SelfOfficeWindowPanel, target: File, windowId: Int): String {
        val web = runCatching {
            js(panel.webView, "(()=>JSON.stringify({...Object.fromEntries(['error-text','status','title','save-state','position','active-cell'].map(id=>[id,(document.getElementById(id)?.textContent||'').slice(0,160)])),address:(document.getElementById('address')?.value||'').slice(0,80),activeElement:document.activeElement?.id||''}))()")
        }.getOrElse { "unavailable:${it.javaClass.simpleName}" }
        val native = runCatching {
            onMainValue {
                val root = field<View>(activity, "rootLayer")
                val dialogs = descendants(root).filter { it.isShown && it.contentDescription?.toString()?.startsWith("Material 3 弹窗：") == true }
                    .map { it.contentDescription.toString() }.take(5).toList()
                val inputs = descendants(root).filterIsInstance<TextInputLayout>().filter { it.isShown }.map {
                    val text = it.editText?.text?.toString().orEmpty()
                    "hint=${it.hint};length=${text.length};testName=${text == target.name};error=${it.error != null}"
                }.take(5).toList()
                val engine = field<Any>(panel, "engine")
                val source = field<OfficeSource?>(engine, "source")?.uri
                val sourceState = when (source) {
                    null -> "none"
                    Uri.fromFile(target) -> source.toString()
                    else -> "other-uri-redacted"
                }
                val manager = field<NiriStyleWindowManager>(activity, "niriManager")
                val frame = field<Map<Int, View>>(activity, "columnViews")[windowId]
                val frameState = frame?.let { "shown=${it.isShown},visibility=${it.visibility},alpha=${it.alpha},scale=${it.scaleX}/${it.scaleY}" } ?: "missing"
                val closing = field<Set<Int>>(activity, "closingWindowIds")
                "dialogs=$dialogs inputs=$inputs source=$sourceState dirty=${panel.hasUnsavedChanges} " +
                    "targetWindow=$windowId focusedWindow=${manager.snapshot().focusedWindowId} targetFocused=${manager.isFocused(windowId)} " +
                    "foreground=${field<Boolean>(panel, "foreground")} webShown=${panel.webView.isShown} " +
                    "webHasFocus=${panel.webView.hasFocus()} webIsFocused=${panel.webView.isFocused} frame=[$frameState] closing=$closing"
            }
        }.getOrElse { "unavailable:${it.javaClass.simpleName}" }
        val screenshot = runCatching {
            val file = File(instrumentation.targetContext.cacheDir, "spreadsheet-diagnostic-${UUID.randomUUID()}.png")
            val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try { file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
            finally { bitmap.recycle() }
            file.absolutePath
        }.getOrElse { "unavailable:${it.javaClass.simpleName}" }
        return "targetExists=${target.exists()} targetLength=${target.length()} web=$web native=$native screenshot=$screenshot"
    }
    private fun selectCell(web: WebView, address: String) {
        // Navigation uses the public address control and its DOM events; native IME composition is exercised separately below.
        tapWeb(web, "#address")
        await("address control focused") { js(web, "document.activeElement===document.querySelector('#address')") == "true" }
        assertEquals("true", js(web, "(()=>{const e=document.querySelector('#address');if(document.activeElement!==e||e.disabled)return false;Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,${JSONObject.quote(address)});e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',bubbles:true,cancelable:true}));return true})()"))
        await("selection $address") { js(web, "document.querySelector('#active-cell').textContent.startsWith(${JSONObject.quote(address + " ")})") == "true" }
    }
    private fun awaitCell(web: WebView, address: String, text: String) {
        selectCell(web, address)
        await("cell $address = $text") {
            JSONArray("[${js(web, "document.querySelector('#active-cell').textContent")}]").getString(0) == "$address $text"
        }
    }
    private fun inputConnection(web: WebView): InputConnection {
        var connection: InputConnection? = null
        await("WebView input connection") { onMain { web.requestFocus(); connection = web.onCreateInputConnection(EditorInfo()) }; connection != null }
        return requireNotNull(connection)
    }
    private fun onInputThread(connection: InputConnection, block: InputConnection.() -> Unit) {
        val done = CountDownLatch(1); val failure = AtomicReference<Throwable>()
        val handler: Handler = requireNotNull(connection.handler)
        handler.post { try { connection.block() } catch (error: Throwable) { failure.set(error) } finally { done.countDown() } }
        assertTrue(done.await(10, TimeUnit.SECONDS)); failure.get()?.let { throw AssertionError(it) }
    }
    private fun tapWeb(web: WebView, selector: String) {
        var previous: Rect? = null
        var stable = 0
        var bounds = Rect()
        await("enabled and stable WebView target $selector") {
            val value = js(web, "(()=>{const e=document.querySelector(${JSONObject.quote(selector)});if(!e||e.disabled)return null;e.scrollIntoView({block:'nearest',inline:'nearest'});const r=e.getBoundingClientRect(),x=(r.left+r.right)/2,y=(r.top+r.bottom)/2,t=document.elementFromPoint(x,y);if(r.width<=0||r.height<=0||r.left<0||r.top<0||r.right>innerWidth||r.bottom>innerHeight||!t||!(t===e||e.contains(t)))return null;return JSON.stringify({left:r.left,top:r.top,right:r.right,bottom:r.bottom,w:innerWidth,h:innerHeight})})()")
            if (value == "null") { previous = null; stable = 0; return@await false }
            val data = JSONObject(JSONObject("{\"v\":$value}").getString("v"))
            val current = onMainValue {
                if (!web.isShown || web.width <= 0 || web.height <= 0) return@onMainValue null
                val point = IntArray(2).also(web::getLocationOnScreen)
                Rect(point[0] + (data.getDouble("left") * web.width / data.getDouble("w")).toInt(),
                    point[1] + (data.getDouble("top") * web.height / data.getDouble("h")).toInt(),
                    point[0] + (data.getDouble("right") * web.width / data.getDouble("w")).toInt(),
                    point[1] + (data.getDouble("bottom") * web.height / data.getDouble("h")).toInt())
            }
            if (current == null || current.isEmpty) { previous = null; stable = 0; return@await false }
            stable = if (current == previous) stable + 1 else 1
            previous = current
            bounds = current
            stable >= 2
        }
        assertTrue("enabled and stable $selector", stable >= 2 && !bounds.isEmpty)
        tapPoint(bounds.exactCenterX(), bounds.exactCenterY())
    }
    private fun tap(view: View) {
        var previous: Rect? = null
        var stable = 0
        var bounds = Rect()
        await("enabled and stable native target") {
            val current = onMainValue {
                if (!view.isShown || !view.isEnabled || view.width <= 0 || view.height <= 0 || view.isLayoutRequested) return@onMainValue null
                val point = IntArray(2).also(view::getLocationOnScreen)
                Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
            }
            if (current == null) { previous = null; stable = 0; return@await false }
            stable = if (current == previous) stable + 1 else 1
            previous = current
            bounds = current
            stable >= 2
        }
        assertTrue("enabled and stable native target", stable >= 2 && !bounds.isEmpty)
        tapPoint(bounds.exactCenterX(), bounds.exactCenterY())
    }
    private fun tapPoint(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(80)
        }
    }
    private fun chooseDropdown(view: MaterialAutoCompleteTextView, label: String) {
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        onMain { view.showDropDown() }
        var bounds = Rect()
        await("location option") {
            val option = instrumentation.uiAutomation.windows.asSequence().mapNotNull { it.root }
                .flatMap { it.findAccessibilityNodeInfosByText(label).asSequence() }.firstOrNull { it.text?.toString() == label && it.isVisibleToUser }
                ?: return@await false
            bounds = Rect().also(option::getBoundsInScreen); true
        }
        tapPoint(bounds.exactCenterX(), bounds.exactCenterY())
        await("location selected") { onMainValue { view.text.toString() == label && !view.isPopupShowing } }
    }
    private fun dismissRationale(activity: MainActivity) {
        if (onMainValue { field<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") == null }) return
        lateinit var button: View
        await("notification rationale") { onMainValue { button = findText(field(activity, "rootLayer"), "暂不允许") ?: return@onMainValue false; button.isShown } }
        tap(button)
        await("rationale dismissed") { onMainValue { field<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") == null } }
    }
    private fun descendants(view: View): Sequence<View> = sequence { yield(view); if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i))) }
    private fun findText(root: View, text: String) = descendants(root).filterIsInstance<TextView>().firstOrNull { it.isShown && it.isClickable && it.text.toString() == text }
    private fun findDescription(root: View, text: String) = descendants(root).firstOrNull { it.isShown && it.contentDescription?.toString() == text }
    private fun js(web: WebView, script: String): String { val done=CountDownLatch(1); val result=AtomicReference(""); onMain { web.evaluateJavascript(script) { result.set(it); done.countDown() } }; assertTrue(done.await(10, TimeUnit.SECONDS)); return result.get() }
    @Suppress("UNCHECKED_CAST") private fun <T> field(instance: Any, name: String): T = instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance) as T
    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun <T> onMainValue(block: () -> T): T { val result=AtomicReference<T>(); onMain { result.set(block()) }; return result.get() }
    private fun await(stage: String, condition: () -> Boolean) { val end=SystemClock.uptimeMillis()+15_000; while (SystemClock.uptimeMillis()<end) { if (condition()) return; SystemClock.sleep(20) }; val diagnostic = failureDiagnostic?.let { runCatching(it).getOrElse { error -> "diagnostic unavailable:${error.javaClass.simpleName}" } }; throw AssertionError("Timed out: $stage${diagnostic?.let { "; $it" } ?: ""}") }
}
