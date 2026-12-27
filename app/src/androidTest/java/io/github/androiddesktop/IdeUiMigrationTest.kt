package io.github.androiddesktop

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.system.Os
import android.system.OsConstants
import android.view.LayoutInflater
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.tabs.TabLayout
import io.github.androiddesktop.ide.IdePanel
import io.github.androiddesktop.ide.IdeWorkspace
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 只接受本用例创建的缓存子目录。整棵树通过检查后才从叶子开始删除。 */
internal fun deleteUiTestSandbox(cacheDir: File, sandbox: File, prefix: String) {
    require(prefix == "ide-ui-" || prefix == "asw-ui-")
    require(cacheDir.isAbsolute && cacheDir.path.isNotBlank() && cacheDir == cacheDir.normalize())
    require(sandbox.parentFile == cacheDir && sandbox.name.startsWith(prefix))
    require(sandbox.name.removePrefix(prefix).isNotBlank())
    check(OsConstants.S_ISDIR(Os.lstat(cacheDir.path).st_mode))
    val realCache = cacheDir.canonicalFile
    val pending = mutableListOf<File>()

    fun collect(file: File) {
        check(file.name.isNotBlank() && file.isAbsolute && file == file.normalize())
        check(file.startsWith(sandbox))
        val mode = Os.lstat(file.path).st_mode
        check(!OsConstants.S_ISLNK(mode)) { "测试目录包含符号链接，已停止清理" }
        check(file.canonicalFile == File(realCache, file.relativeTo(cacheDir).path))
        if (OsConstants.S_ISDIR(mode)) {
            checkNotNull(file.listFiles()) { "无法列出测试目录" }.forEach(::collect)
        } else {
            check(file != sandbox && OsConstants.S_ISREG(mode))
        }
        pending.add(file)
    }

    collect(sandbox)
    for (file in pending) check(file.delete()) { "无法删除测试文件 ${file.name}" }
}

@RunWith(AndroidJUnit4::class)
class IdeUiMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    private fun exercise(night: Boolean, scale: Float, block: (IdePanel, File) -> Unit) {
        check(target.packageName.startsWith("io.github.androiddesktop.")) { "仅在独立测试包运行 IDE 验收" }
        val sandbox = File(target.cacheDir, "ide-ui-${System.nanoTime()}")
        check(sandbox.mkdir())
        try {
            runInSandbox(sandbox, night, scale, block)
        } finally {
            deleteUiTestSandbox(target.cacheDir, sandbox, "ide-ui-")
        }
    }

    private fun runInSandbox(sandbox: File, night: Boolean, scale: Float, block: (IdePanel, File) -> Unit) {
        val config = Configuration(target.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            fontScale = scale
        }
        val context = object : ContextThemeWrapper(target.createConfigurationContext(config), R.style.AppTheme) {
            override fun getFilesDir() = sandbox
            override fun getApplicationContext(): Context = this
        }
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching {
                val home = AgentTerminal.homeDir
                Material3Tokens.bind(context)
                try {
                    val bus = ShellCommandBus(context, null)
                    val workspace = IdeWorkspace(context, bus)
                    check(workspace.root == File(sandbox, "asw/ide-workspace").canonicalFile)
                    workspace.createProject("TrailMap", "web")
                    workspace.createProject("Atlas", "java")
                    val project = workspace.createProject("OrbitNotes", "kotlin", "dev.sample.orbit")
                    val src = File(project, "src")
                    check(src.mkdir())
                    File(src, "Message.kt").writeText("package dev.sample.orbit\n\nval message = \"Orbit\"\n")
                    File(project, "Main.kt").writeText(
                        "package dev.sample.orbit\n\nfun main() {\n    println(message)\n}\n"
                    )
                    val panel = IdePanel(context, bus, { _, _ -> error("不应启动外部应用") })
                    try {
                        block(panel, project)
                    } finally {
                        panel.dispose()
                    }
                } finally {
                    AgentTerminal.homeDir = home
                    Material3Tokens.bind(ContextThemeWrapper(target, R.style.AppTheme))
                }
            }
        }
        checkNotNull(result).getOrThrow()
    }

    private fun View.walk(): Sequence<View> = sequence {
        if (visibility != View.VISIBLE) return@sequence
        yield(this@walk)
        if (this@walk is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).walk())
        }
    }

    private fun IdePanel.label(value: String) = walk().filterIsInstance<TextView>().first { it.text.toString() == value }

    private fun IdePanel.button(value: String) = walk().first { it.contentDescription?.toString() == value && it.isClickable }

    private fun View.clickRow() {
        val row = generateSequence(this) { it.parent as? View }.first { it.isClickable }
        assertTrue(row.performClick())
    }

    private fun View.dp(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

    private fun IdePanel.shortcut(code: Int) {
        assertTrue(dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, code, 0, KeyEvent.META_CTRL_ON)))
    }

    private fun IdePanel.assertDesktopTab(file: String, modified: Boolean, dark: Boolean = false) {
        val chip = walk().filterIsInstance<Chip>().single { it.isChecked }
        assertEquals(if (modified) "•  $file" else file, chip.text.toString())
        assertEquals(dp(35), chip.chipMinHeight.roundToInt())
        val tab = chip.parent as FrameLayout
        val edge = tab.getChildAt(1)
        assertEquals(View.VISIBLE, edge.visibility)
        assertEquals(chip.width, edge.width)
        assertEquals(dp(if (modified) 2 else 1), edge.height)
        assertEquals(Color.parseColor(if (dark) "#0078D4" else "#005FB8"), (edge.background as ColorDrawable).color)
        assertEquals(Color.parseColor(if (dark) "#FFFFFF" else "#3B3B3B"), chip.currentTextColor)
    }

    private fun Chip.staticBitmap(): Bitmap {
        jumpDrawablesToCurrentState()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
    }

    private fun ChipGroup.assertChoice(label: String, checked: Boolean) {
        val actual = walk().filterIsInstance<Chip>().single { it.text.toString() == label }
        assertEquals(label, checked, actual.isChecked)
        val reference = LayoutInflater.from(context).inflate(R.layout.material_ui_filter_chip, null, false) as Chip
        reference.layoutDirection = resources.configuration.layoutDirection
        reference.text = label
        reference.isChecked = checked
        val natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        reference.measure(natural, natural)
        reference.layout(0, 0, reference.measuredWidth, reference.measuredHeight)
        assertEquals("$label 宽度", reference.width, actual.width)
        assertEquals("$label 高度", reference.height, actual.height)
        val expected = reference.staticBitmap()
        val rendered = actual.staticBitmap()
        try {
            assertTrue("$label 筛选控件像素不一致", expected.sameAs(rendered))
        } finally {
            expected.recycle()
            rendered.recycle()
        }
    }

    private fun IdePanel.frame(w: Int, h: Int, png: String? = null) {
        layoutDirection = resources.configuration.layoutDirection
        measure(View.MeasureSpec.makeMeasureSpec(dp(w), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(h), View.MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
        if (png == null) return
        finishDetachedInputLayout()
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(image))
        File(target.filesDir, png).outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }

    @Test
    fun projectsAndEditor() = exercise(night = false, scale = 1f) { panel, project ->
        with(panel) {
            applyBuiltinMode(DesktopDisplayMode.Desktop)
            frame(960, 620, "ide-projects.png")
            assertEquals(3, walk().filterIsInstance<MaterialCardView>().count { it.id == R.id.cat_searchbar_recycler_card })
            label("新建项目").clickRow()
            frame(960, 800, "ide-templates.png")
            assertFalse("模板页未完整显示", walk().filterIsInstance<ScrollView>().single().canScrollVertically(1))
            val filters = walk().filterIsInstance<ChipGroup>().single()
            filters.assertChoice("全部", true)
            filters.assertChoice("其他", false)
            label("其他").clickRow()
            frame(960, 620)
            assertEquals(label("其他").id, filters.checkedChipId)
            val choices = (filters.parent as ViewGroup).walk().filterIsInstance<TextView>().filterNot { it is Chip }
            assertFalse(choices.any { it.text.toString() == "Flutter" })
            assertTrue(label("空工程").width > 0)
            button("返回").clickRow()
            frame(960, 620)
            val search = walk().filterIsInstance<EditText>().single()
            search.setText("orbit")
            frame(960, 620)
            assertFalse(walk().filterIsInstance<TextView>().any { it.text.toString() == "Atlas" })
            label("OrbitNotes").clickRow()
            frame(960, 620)
            val editor = walk().filterIsInstance<EditText>().single()
            assertTrue(editor.text.contains("println(message)"))
            assertTrue(editor.width > dp(500))
            assertEquals(dp(12), (button("更多操作").parent as View).paddingEnd)
            button("展开 src").clickRow()
            frame(960, 620)
            button("Message.kt").clickRow()
            frame(960, 620)
            assertEquals(2, walk().filterIsInstance<Chip>().count())
            val caret = editor.text.length
            editor.append("// UI\n")
            editor.setSelection(caret)
            assertTrue(walk().filterIsInstance<Chip>().single { it.isChecked }.text.contains("•"))
            button("保存").clickRow()
            assertTrue(File(project, "src/Message.kt").readText().endsWith("// UI\n"))
            shortcut(KeyEvent.KEYCODE_PAGE_UP)
            frame(960, 620)
            assertDesktopTab("Main.kt", modified = false)
            shortcut(KeyEvent.KEYCODE_PAGE_DOWN)
            frame(960, 620)
            assertDesktopTab("Message.kt", modified = false)
            walk().filterIsInstance<Chip>().first { it.text.toString() == "Main.kt" }.performClick()
            frame(960, 620)
            val tabs = walk().filterIsInstance<TabLayout>().single()
            tabs.getTabAt(0)!!.select()
            frame(960, 620, "ide-editor.png")
            assertTrue(label("Kotlin").isClickable)
            assertTrue(editor.height > dp(120))
            button("展开或收起构建面板").clickRow()
            walk().filterIsInstance<Chip>().first { it.text.toString() == "Message.kt" }.performClick()
            frame(960, 620)
            assertEquals(caret, editor.selectionStart)
            assertTrue(walk().filterIsInstance<Chip>().single { it.isChecked }.performCloseIconClick())
            frame(960, 620)
            assertEquals(1, walk().filterIsInstance<Chip>().count())
            assertTrue(editor.text.contains("println(message)"))
            button("返回项目").clickRow()
            frame(960, 620)
            assertTrue(label("你的项目").width > 0)
        }
    }

    @Test
    fun compactTreeAndOutput() = exercise(night = true, scale = 1.35f) { panel, _ ->
        with(panel) {
            applyBuiltinMode(DesktopDisplayMode.Desktop)
            frame(300, 440, "ide-compact-projects.png")
            assertTrue(label("新建项目").width <= width)
            label("OrbitNotes").clickRow()
            frame(300, 310, "ide-compact-editor.png")
            assertDesktopTab("Main.kt", modified = false, dark = true)
            val editor = walk().filterIsInstance<EditText>().single()
            assertTrue(editor.width > dp(220) && editor.height > dp(64))
            button("工程面板").clickRow()
            frame(300, 310, "ide-tree.png")
            assertTrue(button("Main.kt").isSelected)
            button("Main.kt").clickRow()
            frame(300, 310)
            assertFalse(walk().any { it.contentDescription == "关闭工程面板" })
            val tabs = walk().filterIsInstance<TabLayout>().single()
            tabs.getTabAt(1)!!.select()
            frame(300, 310, "ide-output.png")
            assertFalse(walk().any { it === editor })
            assertTrue(walk().any { it.contentDescription == "命令输出" && it.width > 0 })
            button("展开或收起构建面板").clickRow()
            frame(840, 520)
            assertTrue(button("Main.kt").isSelected)
            assertTrue(editor.width > dp(420))
            assertTrue(editor.text.contains("println(message)"))
        }
    }

    private fun IdePanel.openPhonePage(title: String) {
        val nav = walk().filterIsInstance<BottomNavigationView>().single()
        val item = (0 until nav.menu.size()).map { nav.menu.getItem(it) }.single { it.title.toString() == title }
        assertTrue(nav.findViewById<View>(item.itemId).performClick())
    }

    @Test
    fun mobileWorkspaceRetainsDraft() = exercise(night = false, scale = 1f) { panel, project ->
        with(panel) {
            applyBuiltinMode(DesktopDisplayMode.Desktop)
            frame(840, 440)
            assertTrue(label("Android IDE").width > 0)
            applyBuiltinMode(DesktopDisplayMode.Android)
            frame(840, 440)
            assertFalse(walk().filterIsInstance<TextView>().any { it.text.toString() == "Android IDE" })
            frame(360, 720, "ide-phone-projects.png")
            label("新建项目").clickRow()
            frame(360, 720)
            assertTrue(handleMobileBack())
            frame(360, 720)
            label("OrbitNotes").clickRow()
            frame(840, 440)
            openPhonePage("文件")
            frame(840, 440)
            button("展开 src").clickRow()
            frame(840, 440)
            button("Message.kt").clickRow()
            frame(840, 440)
            walk().filterIsInstance<Chip>().single { it.text.toString() == "Main.kt" }.performClick()
            frame(840, 440)
            val source = File(project, "Main.kt")
            val original = source.readText()
            val editor = walk().filterIsInstance<EditText>().single()
            editor.append("// local draft\n")
            editor.setSelection(original.length)
            val draft = editor.text.toString()
            frame(840, 440, "ide-phone-editor.png")
            val phoneWidth = editor.width
            val phoneTabs = walk().filterIsInstance<Chip>().toList()
            assertEquals(2, phoneTabs.size)
            assertTrue(phoneTabs.single { it.isChecked }.parent is LinearLayout)
            assertTrue(walk().any { it is BottomNavigationView && it.height >= dp(60) })
            assertFalse(walk().any { it.contentDescription == "关闭工程面板" })
            applyBuiltinMode(DesktopDisplayMode.Desktop)
            frame(840, 440, "ide-desktop-same-width.png")
            assertDesktopTab("Main.kt", modified = true)
            assertEquals(2, walk().filterIsInstance<Chip>().count())
            assertEquals(dp(48), button("资源管理器").width)
            assertEquals(Color.parseColor("#3B3B3B"), editor.currentTextColor)
            assertEquals(draft, editor.text.toString())
            assertEquals(original.length, editor.selectionStart)
            assertTrue(button("Main.kt").isSelected)
            assertFalse(walk().any { it is BottomNavigationView })
            assertTrue(editor.width < phoneWidth)
            assertFalse(handleMobileBack())
            shortcut(KeyEvent.KEYCODE_B)
            frame(840, 440)
            assertFalse(walk().any { it.contentDescription == "关闭工程面板" })
            shortcut(KeyEvent.KEYCODE_B)
            frame(840, 440)
            shortcut(KeyEvent.KEYCODE_P)
            frame(840, 440, "ide-desktop-quick-open.png")
            assertTrue(label("已打开的编辑器").width > 0)
            assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)))
            applyBuiltinMode(DesktopDisplayMode.Android)
            frame(840, 440)
            assertEquals(phoneWidth, editor.width)
            val restored = walk().filterIsInstance<Chip>().toList()
            assertEquals(phoneTabs.map { it.text.toString() }, restored.map { it.text.toString() })
            assertTrue(restored.single { it.isChecked }.parent is LinearLayout)
            assertEquals(draft, editor.text.toString())
            assertEquals(original.length, editor.selectionStart)
            assertEquals(original, source.readText())
            applyBuiltinMode(DesktopDisplayMode.Desktop)
            frame(300, 380)
            assertTrue(button("工程面板").width >= dp(48))
            assertTrue(walk().any { it is TabLayout })
            applyBuiltinMode(DesktopDisplayMode.Android)
            frame(360, 640)
            openPhonePage("文件")
            frame(360, 640, "ide-phone-tree.png")
            assertTrue(button("Main.kt").height >= dp(56))
            assertFalse(walk().any { it === editor })
            assertTrue(handleMobileBack())
            frame(360, 640)
            openPhonePage("构建")
            frame(360, 640)
            assertTrue(label("Kotlin").width > dp(260))
            openPhonePage("输出")
            frame(360, 640, "ide-phone-output.png")
            assertTrue(walk().any { it.contentDescription == "命令输出" })
            assertFalse(walk().any { it === editor })
            assertTrue(handleMobileBack())
            frame(360, 640)
            assertTrue(walk().any { it === editor })
            assertEquals(draft, editor.text.toString())
            assertEquals(original.length, editor.selectionStart)
            frame(840, 440)
            assertTrue(handleMobileBack())
            frame(840, 440)
            frame(360, 640, "ide-phone-exit.png")
            assertTrue(label("继续编辑").isClickable && label("继续编辑").width >= dp(260))
            assertTrue(handleMobileBack())
            frame(360, 640)
            assertEquals(original, source.readText())
            assertEquals(draft, editor.text.toString())
            assertTrue(handleMobileBack())
            frame(360, 640)
            label("保存并返回").clickRow()
            frame(360, 640)
            assertEquals(draft, source.readText())
            assertTrue(label("你的项目").width > 0)
            assertFalse(handleMobileBack())
        }
    }
}
