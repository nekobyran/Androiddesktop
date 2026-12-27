package io.github.androiddesktop

import android.app.Activity
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.androiddesktop.media.EditorSearchBar
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.MediaStartPanel
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BuiltinUiRenderingTest {
    private lateinit var activity: Activity
    private fun inWindow(block: () -> Unit) {
        withMigrationWindow { host ->
            host.onActivity {
                activity = it
                block()
            }
        }
    }

    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density).roundToInt()

    private fun render(view: View, width: Int, height: Int, file: String, background: Int) {
        // A detached root has no parent to resolve relative icons and padding.
        view.layoutDirection = view.resources.configuration.layoutDirection
        val w = dp(width)
        val h = dp(height)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        view.finishDetachedInputLayout()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(background)
        view.draw(Canvas(bitmap))
        val output = File(activity.filesDir, "$file.png")
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun terminalKeyboard() = inWindow {
        val taps = mutableListOf<String>()
        val modifiers = mutableListOf<Boolean>()
        val keyboard = TerminalExtraKeys(activity, { taps.add(it) }, { modifiers.add(it) })
        render(keyboard, 420, 75, "terminal", keyboard.surfaceColor)
        val expected = listOf("ESC / - HOME UP END PGUP", "TAB CTRL ALT LEFT DOWN RIGHT PGDN")
        assertEquals(expected.size, keyboard.childCount)
        for ((index, names) in expected.withIndex()) {
            val row = keyboard.getChildAt(index) as ViewGroup
            assertEquals(7, row.childCount)
            assertEquals(names, (0..6).joinToString(" ") { row.getChildAt(it).contentDescription.toString() })
            for (i in 0..6) {
                assertTrue(kotlin.math.abs(dp(60) - row.getChildAt(i).width) <= 1)
                assertTrue((row.getChildAt(i) as TextView).layout.lineCount == 1)
            }
        }
        val top = keyboard.getChildAt(0) as ViewGroup
        val bottom = keyboard.getChildAt(1) as ViewGroup
        top.getChildAt(2).performLongClick()
        bottom.getChildAt(3).performClick()
        assertEquals(listOf("|", "LEFT"), taps)
        bottom.getChildAt(1).performClick()
        bottom.getChildAt(2).performClick()
        assertArrayEquals(byteArrayOf(27, 3), keyboard.modified("c".toByteArray()))
        assertFalse(keyboard.hasModifier)
        assertFalse(modifiers.last())
        val panel = TerminalPanel(activity, ShellCommandBus(activity, null))
        panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
        activity.addContentView(panel, ViewGroup.LayoutParams(-1, -1))
        val row = ((panel.getChildAt(0) as ViewGroup).getChildAt(1) as TerminalExtraKeys)
        assertEquals(View.VISIBLE, row.visibility)
        val first = row.getChildAt(0) as ViewGroup
        first.getChildAt(1).performClick()
        first.getChildAt(2).performLongClick()
        val inputRow = (panel.getChildAt(0) as ViewGroup).getChildAt(2) as ViewGroup
        assertEquals("/|", (inputRow.getChildAt(1) as TextView).text.toString())
        val emulator = (panel.getChildAt(0) as ViewGroup).getChildAt(0) as TerminalEmulatorView
        val events = mutableListOf<ByteArray>()
        emulator.onInput = { events.add(row.modified(it)) }
        (row.getChildAt(1) as ViewGroup).getChildAt(1).performClick()
        assertTrue(emulator.hasFocus())
        emulator.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,
            android.view.KeyEvent.KEYCODE_C))
        assertArrayEquals(byteArrayOf(3), events.single())
        assertTrue(inputRow.getChildAt(1).hasFocus())
        panel.applyBuiltinMode(DesktopDisplayMode.Android)
        val children = panel.getChildAt(0) as ViewGroup
        assertSame(row, children.getChildAt(2))
        assertSame(inputRow, children.getChildAt(1))
        assertEquals(dp(96), row.layoutParams.height)
        render(row, 420, 96, "terminal-phone", row.surfaceColor)
        assertEquals(dp(48), row.getChildAt(0).height)
        assertEquals("/|", (inputRow.getChildAt(1) as TextView).text.toString())
        (row.getChildAt(1) as ViewGroup).getChildAt(1).performClick()
        assertTrue(panel.handleMobileBack())
        assertFalse(row.hasModifier)
        (panel.parent as ViewGroup).removeView(panel)
        assertArrayEquals("中文".toByteArray(), keyboard.modified("中文".toByteArray()))
    }

    @Test fun textSearchPanel() = inWindow {
        val actions = mutableListOf<EditorSearchBar.Action>()
        val panel = EditorSearchBar(activity) { actions.add(it) }
        panel.visibility = View.VISIBLE
        panel.query.setText("配色")
        panel.replacement.setText("主题")
        panel.showCount(2, 3)
        assertEquals(View.GONE, panel.replacement.visibility)
        panel.showReplace(true)
        render(panel, 600, 158, "text-search", Material3Tokens.Surface)
        assertEquals(dp(42), panel.query.height)
        assertEquals(dp(42), panel.replacement.height)
        val search = android.graphics.Rect()
        val replace = android.graphics.Rect()
        panel.offsetDescendantRectToMyCoords(panel.query, search)
        panel.offsetDescendantRectToMyCoords(panel.replacement, replace)
        assertEquals(search.left, replace.left)
        assertEquals(dp(64), replace.left)
        render(panel, 320, 158, "text-search-narrow", Material3Tokens.Surface)
        assertTrue(panel.query.width > 0)
        assertEquals("主题", panel.replacement.text.toString())
        panel.showReplace(false)
        assertEquals(View.GONE, panel.replacement.visibility)
        assertEquals("配色", panel.query.text.toString())
    }

    @Test fun mediaLauncherSizesAndPress() = inWindow {
        var opened = 0
        lateinit var formats: DesktopMaterialDialogSpec
        val dialogs = object : DesktopMaterialDialogHost {
            override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
                formats = spec
                return DesktopMaterialDialogHandle()
            }
        }
        val titles = listOf("音乐", "视频", "图片", "文本")
        for ((i, kind) in BuiltinMediaKind.entries.withIndex()) {
            val panel = MediaStartPanel(activity, kind, titles[i], dialogs) { opened++ }
            panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
            val large = kind == BuiltinMediaKind.Image
            val compact = kind == BuiltinMediaKind.Text
            val width = if (large) 720 else 360
            val height = when { large -> 540; compact -> 148; else -> 440 }
            render(panel, width, height, "source-${kind.name}", Material3Tokens.Surface)
            val card = panel.getChildAt(0) as ViewGroup
            assertEquals(dp(if (large) 420 else 300), card.width)
            if (large) assertTrue(card.height >= dp(250) - 1)
            assertTrue(card.top >= 0 && card.height <= panel.height)
            assertTrue(card.contentDescription.contains(titles[i]))
            val icon = (card.getChildAt(0) as ViewGroup).getChildAt(0)
            assertTrue(icon.height > 0)
            if (!compact) assertEquals(dp(if (large) 120 else 100), icon.height)
            card.isPressed = true
            card.isPressed = false
            val help = panel.getChildAt(1)
            assertTrue(help.visibility == View.VISIBLE && help.top >= card.bottom)
            assertTrue(help.performClick())
            assertTrue(formats.message.toString().contains(kind.extensions.first()))
            assertTrue(card.performClick())
            assertEquals(i + 1, opened)
            if (large) {
                panel.applyBuiltinMode(DesktopDisplayMode.Android)
                render(panel, width, height, "source-phone", Material3Tokens.Surface)
                val open = panel.getChildAt(2)
                assertTrue(open.visibility == View.VISIBLE && open.top >= card.bottom)
            }
            panel.dispose()
        }
    }

    @Test fun editorMatchesAndReplacement() {
        val text = "猫🐈 abc ABC abcd"
        fun matches(start: Int, end: Int, direction: Int) =
            DesktopCoreNative.editorSearch(text, "abc", true, 1, start, end, direction)
        assertArrayEquals(intArrayOf(2, 1, 4, 7), matches(0, 0, 1))
        assertArrayEquals(intArrayOf(2, 2, 8, 11), matches(4, 7, -1))
        assertArrayEquals(intArrayOf(2, 1, 4, 7), matches(8, 11, 1))
        assertEquals("猫🐈 ab! AB! ab!d", DesktopCoreNative.editorReplacement(
            text, "(ab)c", true, 2, 0, 0, "\$1!", true))
        assertEquals("\$1", DesktopCoreNative.editorReplacement(text, "abc", true, 0, 4, 7, "\$1", false))
        assertThrows(IllegalArgumentException::class.java) {
            DesktopCoreNative.editorSearch(text, "[", false, 2, 0, 0, 1)
        }
    }

    @Test fun sharedWindowsFilterAndOpen() = inWindow {
        var opened: String? = null
        val catalog = RemoteWindowCatalog(activity) { opened = it.id }
        val windows = listOf(
            RemoteHostWindows.Window("editor", "工作笔记", 1280, 720, null),
            RemoteHostWindows.Window("view", "预览", 1920, 1080, null),
            RemoteHostWindows.Window("slides", "演示文稿", 1024, 768, null),
        )
        catalog.applyBuiltinMode(DesktopDisplayMode.Desktop)
        catalog.submit(windows)
        render(catalog, 640, 390, "window-catalog", Material3Tokens.Surface)
        val list = catalog.getChildAt(3) as androidx.recyclerview.widget.RecyclerView
        assertEquals(3, list.childCount)
        catalog.applyBuiltinMode(DesktopDisplayMode.Android)
        render(catalog, 640, 390, "window-phone", Material3Tokens.Surface)
        assertEquals(1, (list.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)
        val search = catalog.getChildAt(1) as com.google.android.material.textfield.TextInputLayout
        search.editText!!.setText("笔记")
        render(catalog, 320, 310, "window-filter", Material3Tokens.Surface)
        assertEquals(1, list.adapter!!.itemCount)
        val row = requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView
        assertEquals("工作笔记", row.findViewById<TextView>(R.id.bookmark_text1).text.toString())
        assertEquals(dp(40), row.findViewById<View>(R.id.bookmark_icon1).width)
        assertEquals(dp(48), row.findViewById<View>(R.id.bookmark_icon2).width)
        row.performClick()
        assertEquals("editor", opened)
        assertTrue(catalog.handleMobileBack())
        assertEquals(3, list.adapter!!.itemCount)
        catalog.submit(emptyList())
        assertEquals(View.GONE, list.visibility)
    }

    @Test fun captureSelectorUsesEncoderSize() = inWindow {
        var toggles = 0
        val panel = CaptureDashboard(activity, {}, {}, { toggles++ })
        val target = View(activity).apply { layout(0, 0, 1920, 1080) }
        val window = DesktopCapturePanel.WindowTarget(7, "示例窗口", target)
        panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
        panel.updateTargets(listOf(window))
        assertSame(window, panel.selected)
        assertEquals(android.util.Size(1280, 720), CaptureOutput.size(target))
        render(panel, 420, 480, "capture", Material3Tokens.Surface)
        val record = (panel.getChildAt(1) as ViewGroup).getChildAt(2) as TextView
        val desktopWidth = record.width
        panel.applyBuiltinMode(DesktopDisplayMode.Android)
        render(panel, 420, 480, "capture-phone", Material3Tokens.Surface)
        assertTrue(record.width > desktopWidth)
        record.performClick()
        assertEquals(1, toggles)
        panel.recording(true)
        assertEquals(activity.getString(R.string.desktop_capture_stop), record.text)
        render(panel, 320, 200, "capture-active", Material3Tokens.Surface)
        assertTrue(record.width > 0 && record.height > 0)
        panel.recording(false)
        panel.updateTargets(emptyList())
        assertFalse(record.isEnabled)
    }

    @Test fun catalogOpensDetails() = inWindow {
        val panel = AppMarketPanel(activity)
        panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
        render(panel, 400, 600, "catalog", Material3Tokens.Surface)
        val apps = panel.descendants.filterIsInstance<MarketCatalogItem>().toList()
        val first = apps.first()
        assertTrue(first.header.height >= dp(80))
        assertEquals(dp(56), first.header.getChildAt(0).width)
        assertEquals(dp(12), first.header.getChildAt(0).left)
        assertEquals(View.GONE, first.details.visibility)
        first.header.performClick()
        assertEquals(View.VISIBLE, first.details.visibility)
        assertEquals(View.VISIBLE, apps[1].visibility)
        panel.applyBuiltinMode(DesktopDisplayMode.Android)
        render(panel, 400, 600, "catalog-phone-detail", Material3Tokens.Surface)
        assertEquals(View.VISIBLE, first.details.visibility)
        assertEquals(View.GONE, apps[1].visibility)
        assertTrue(panel.handleMobileBack())
        assertEquals(View.GONE, first.details.visibility)
        assertEquals(View.VISIBLE, apps[1].visibility)
        val search = panel.descendants.filterIsInstance<android.widget.EditText>().first()
        search.setText("Hello Web")
        val match = panel.descendants.filterIsInstance<MarketCatalogItem>().single()
        match.header.performClick()
        assertTrue(panel.handleMobileBack())
        assertEquals("Hello Web", search.text.toString())
        render(panel, 400, 600, "catalog-phone-list", Material3Tokens.Surface)
        assertTrue(panel.handleMobileBack())
        assertFalse(panel.handleMobileBack())
        panel.dispose()
    }

    @Test fun windowsAppSections() = inWindow {
        val sandbox = File(activity.cacheDir, "asw-ui-${System.nanoTime()}")
        check(sandbox.mkdir())
        try {
            val context = object : ContextThemeWrapper(activity, R.style.AppTheme) {
                override fun getFilesDir() = sandbox
                override fun getApplicationContext(): Context = this
            }
            val runtime = AswRuntime(context)
            val programs = File(runtime.prefixDir(), "drive_c/Program Files")
            check(programs.canonicalFile.startsWith(sandbox.canonicalFile))
            check(programs.mkdirs())
            for (program in listOf("Orbit Notes.exe", "Canvas Studio.exe")) {
                check(File(programs, program).createNewFile())
            }
            exerciseSections(AswPanel(context, runtime, {}, {}, {}))
        } finally {
            deleteUiTestSandbox(activity.cacheDir, sandbox, "asw-ui-")
        }
    }

    private fun exerciseSections(panel: AswPanel) {
        panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
        render(panel, 510, 360, "windows-shortcuts", Material3Tokens.Surface)
        assertEquals("Canvas Studio", panel.findViewById<TextView>(R.id.TVTitle).text.toString())
        assertEquals("Canvas Studio.exe", panel.findViewById<TextView>(R.id.TVSubtitle).text.toString())
        assertEquals(dp(36), panel.findViewById<View>(R.id.ImageView).width)
        assertEquals(dp(34), panel.findViewById<View>(R.id.BTMenu).width)
        assertTrue(panel.findViewById<View>(R.id.LLInnerArea).isClickable)
        val tabs = panel.getChildAt(1) as com.google.android.material.tabs.TabLayout
        assertEquals(3, tabs.tabCount)
        tabs.getTabAt(1)!!.select()
        render(panel, 320, 340, "windows-install", Material3Tokens.Surface)
        assertEquals(1, tabs.selectedTabPosition)
        tabs.getTabAt(2)!!.select()
        render(panel, 420, 300, "windows-runtime", Material3Tokens.Surface)
        assertEquals(2, tabs.selectedTabPosition)
        val body = (panel.getChildAt(2) as ViewGroup).getChildAt(0) as ViewGroup
        assertEquals(View.VISIBLE, body.getChildAt(2).visibility)
        assertEquals(View.GONE, body.getChildAt(1).visibility)
        panel.applyBuiltinMode(DesktopDisplayMode.Android)
        assertEquals(2, tabs.selectedTabPosition)
        assertTrue(panel.handleMobileBack())
        render(panel, 510, 360, "windows-phone", Material3Tokens.Surface)
        assertSame(tabs, panel.getChildAt(2))
        assertEquals(0, tabs.selectedTabPosition)
    }
}
