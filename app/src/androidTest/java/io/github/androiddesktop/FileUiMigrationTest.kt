package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.tabs.TabLayout
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.FileManagerPanel
import io.github.androiddesktop.files.FileManagerSelectionMode
import io.github.androiddesktop.files.FileTabTransfer
import io.github.androiddesktop.files.TabbedFileManagerPanel
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FileUiMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var controller: AndroidFileManagerController

    @Test fun documentsUiManagerAndPicker() = withFiles { folder ->
        manager(folder)
        picker(folder)
    }

    @Test fun documentsUiMobileModes() = withFiles { folder ->
        mobileManager(folder)
        picker(folder, mobile = true)
    }

    @Test fun desktopDirectoryTabsAndPhoneHandoff() = withFiles { folder ->
        val firstPage = main {
            FileManagerPanel(activity, controller, activity, {}, { _, _, _ -> }, folder.path)
        }
        val tabs = main {
            TabbedFileManagerPanel(activity, controller, activity, FileTabTransfer(firstPage), {}, {}, {}, { _, _, _ -> })
                .apply { applyBuiltinMode(DesktopDisplayMode.Desktop) }
        }
        val strip = main { find(tabs, "androiddesktop-files-tabs") as TabLayout }
        val firstList = main { descendants(firstPage).filterIsInstance<RecyclerView>().single() }
        fun ctrl(key: Int, shift: Boolean = false): Boolean {
            val modifiers = if (shift) KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON else KeyEvent.META_CTRL_ON
            return tabs.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, modifiers))
        }
        val child = File(folder, "参考资料")
        try {
            await("first directory ready") { firstList.adapter?.itemCount == 5 }
            main {
                layout(tabs, 1040, 620)
                val row = row(firstList, child.name)
                val time = SystemClock.uptimeMillis()
                val pointer = MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_MOUSE }
                val coords = MotionEvent.PointerCoords().apply { x = row.width / 2f; y = row.height / 2f }
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(time, time, action, 1, arrayOf(pointer), arrayOf(coords),
                        0, if (action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_TERTIARY else 0,
                        1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
                    row.dispatchTouchEvent(event)
                    event.recycle()
                }
                assertEquals(2, strip.tabCount)
                assertEquals(1, strip.selectedTabPosition)
                assertEquals(child.path, tabs.locationPath)
                assertEquals(folder.path, firstPage.locationPath)
                layout(tabs, 1040, 620)
                val first = requireNotNull(strip.getTabAt(0)?.customView)
                val second = requireNotNull(strip.getTabAt(1)?.customView)
                assertEquals(dp(240), first.width)
                assertEquals(first.width, second.width)
                assertEquals(dp(16), descendants(first).filterIsInstance<ImageView>().first().width)
                assertEquals(dp(32), find(first, activity.getString(R.string.files_close_tab)).width)
                val plus = find(tabs, activity.getString(R.string.files_new_tab))
                assertEquals(dp(30), plus.width)
                assertTrue(plus.left in strip.right..(strip.right + dp(12)))
                val close = find(first, activity.getString(R.string.files_close_tab))
                val area = android.graphics.Rect()
                close.getDrawingRect(area)
                (strip.parent as ViewGroup).offsetDescendantRectToMyCoords(close, area)
                assertTrue(abs((plus.top + plus.bottom) / 2 - area.centerY()) <= 1)
                assertTrue(plus.bottom <= strip.bottom)
                assertTrue(ctrl(KeyEvent.KEYCODE_TAB))
                assertEquals(folder.path, tabs.locationPath)
            }
            await("original directory visible") { firstPage.parent != null && firstPage.alpha == 1f }
            main {
                layout(tabs, 1040, 620)
                val back = find(tabs, "返回")
                val forward = find(tabs, activity.getString(R.string.files_nav_forward))
                assertEquals(dp(40), back.width)
                assertEquals(dp(48), forward.height)
                assertTrue(back.right == forward.left && forward.right == find(tabs, "上一级").left)
                capture(tabs, "files-ui-desktop-tabs.png")
                tabs.applyBuiltinMode(DesktopDisplayMode.Android)
                layout(tabs, 1040, 620)
                assertEquals(View.GONE, (strip.parent as View).visibility)
                assertEquals(folder.path, tabs.locationPath)
                assertTrue(find(tabs, activity.getString(R.string.files_ui_open_locations)).performClick())
                layout(tabs, 392, 760)
                val folderTabs = descendants(firstPage).filterIsInstance<TextView>().filter {
                    it.contentDescription == activity.getString(R.string.files_tab_title, it.text)
                }.toList()
                assertEquals(listOf(folder.name, child.name), folderTabs.map { it.text.toString() })
                assertTrue(folderTabs.first().isActivated)
                capture(tabs, "files-ui-mobile-tabs.png")
                assertTrue(folderTabs.last().performClick())
                assertEquals(child.path, tabs.locationPath)
                tabs.applyBuiltinMode(DesktopDisplayMode.Desktop)
                layout(tabs, 1040, 620)
                assertEquals(2, strip.tabCount)
                assertEquals(1, strip.selectedTabPosition)
                assertEquals(child.path, tabs.locationPath)
                assertTrue(ctrl(KeyEvent.KEYCODE_W))
                assertEquals(1, strip.tabCount)
                assertEquals(folder.path, tabs.locationPath)
                assertTrue(ctrl(KeyEvent.KEYCODE_T, shift = true))
                assertEquals(child.path, tabs.locationPath)
                assertTrue(ctrl(KeyEvent.KEYCODE_K, shift = true))
                assertEquals(3, strip.tabCount)
                assertEquals(child.path, tabs.locationPath)
                assertTrue(ctrl(KeyEvent.KEYCODE_1))
                assertEquals(folder.path, tabs.locationPath)
                val documentsRow = find(tabs, "androiddesktop-files-location-应用文档")
                val press = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 2f, 2f, KeyEvent.META_CTRL_ON)
                try {
                    assertTrue(documentsRow.dispatchTouchEvent(press))
                } finally {
                    press.recycle()
                }
                assertEquals(4, strip.tabCount)
                assertEquals(controller.documentsRoot.path, tabs.locationPath)
                assertTrue(ctrl(KeyEvent.KEYCODE_1))
                assertEquals(folder.path, tabs.locationPath)
            }
            await("restored tab ready for address entry") {
                firstPage.parent != null && firstPage.alpha == 1f && firstPage.translationY == 0f
            }
            main {
                layout(tabs, 1040, 620)
                assertTrue("Ctrl+L must reach a tab restored from phone mode", ctrl(KeyEvent.KEYCODE_L))
                layout(tabs, 1040, 620)
                val path = find(tabs, activity.getString(R.string.files_nav_address)) as android.widget.EditText
                assertEquals(folder.path, path.text.toString())
                assertEquals(0, path.selectionStart)
                assertEquals(folder.path.length, path.selectionEnd)
                assertTrue("address size ${path.width} x ${path.height}, visible=${path.visibility}, " +
                    "bar=${(path.parent as View).width} x ${(path.parent as View).height}",
                    path.visibility == View.VISIBLE && path.width > 0 && path.height > 0)
                capture(tabs, "files-ui-desktop-address.png")
                path.setText(controller.documentsRoot.path)
                path.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO)
                assertEquals(View.GONE, path.visibility)
                val documents = controller.locations.first { it.path == controller.documentsRoot.path }
                assertEquals(activity.getString(R.string.files_tab_title, documents.label),
                    strip.getTabAt(0)?.contentDescription)
            }
            await("desktop navigation history") { find(tabs, "返回").isEnabled }
            main {
                assertTrue(find(tabs, "返回").performClick())
                assertEquals(folder.path, tabs.locationPath)
            }
            await("forward available after going back") {
                find(tabs, activity.getString(R.string.files_nav_forward)).isEnabled
            }
            main {
                assertTrue(find(tabs, activity.getString(R.string.files_nav_forward)).performClick())
                assertEquals(controller.documentsRoot.path, tabs.locationPath)
                assertTrue(ctrl(KeyEvent.KEYCODE_2))
                assertEquals(child.path, tabs.locationPath)
            }
        } finally {
            main { tabs.dispose() }
        }
    }

    @Test fun fileWindowRestoresDesktopChromeAfterPhoneLaunch() {
        val context = instrumentation.targetContext
        check(context.packageName != "io.github.androiddesktop")
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", android.content.Context.MODE_PRIVATE)
        val key = "onboarding_complete_v1"
        val wasComplete = prefs.all[key] as Boolean?
        try {
            val phone = original.copy(displayMode = DesktopDisplayMode.Android)
            store.save(phone)
            assertTrue(prefs.edit().putBoolean(key, true).commit())
            withFiles { folder ->
                val host = main {
                    MainActivity::class.java.getDeclaredField("desktopHost").apply { isAccessible = true }
                        .get(activity) as MainActivity.DesktopHost
                }
                await("workspace") { host.isWindowLayerInitialized && host.windowLayer.width > 0 }
                val id = main {
                    val page = FileManagerPanel(activity, controller, activity, {}, { _, _, _ -> }, folder.path)
                    host.addWindow(host.fileManagerApp(), DisplayMode.PlaceholderSurface, "文件窗口形态",
                        allowDuplicate = true, fileInitialTab = FileTabTransfer(page))
                    host.fileManagerPanels.keys.last()
                }
                val panel = main { host.fileManagerPanels.getValue(id) }
                val frame = main { host.columnViews.getValue(id) as BorderlessDesktopWindow }
                val strip = main { find(panel, "androiddesktop-files-tabs") as TabLayout }
                val page = main { descendants(panel).filterIsInstance<FileManagerPanel>().single() }
                val list = main { descendants(page).filterIsInstance<RecyclerView>().single() }
                fun awaitWindow(mode: DesktopDisplayMode) {
                    await("hosted files in $mode") {
                        host.customization.displayMode == mode && (strip.parent as View).visibility ==
                            (if (mode == DesktopDisplayMode.Desktop) View.VISIBLE else View.GONE) &&
                            frame.isLaidOut && !frame.isLayoutRequested && list.adapter?.itemCount == 5 &&
                            list.childCount > 0 && frame.alpha == 1f
                    }
                    main {
                        assertSame(frame, host.columnViews[id])
                        assertSame(panel, host.fileManagerPanels[id])
                        assertSame(page, descendants(panel).filterIsInstance<FileManagerPanel>().single())
                        assertEquals(folder.path, panel.locationPath)
                        if (mode == DesktopDisplayMode.Android) {
                            assertEquals(0, frame.contentTopInsetPx())
                            assertTrue(frame.fullscreen)
                        } else {
                            val inset = (host.customization.windowTitleBarHeightDp.coerceIn(46, 72) *
                                frame.resources.displayMetrics.density).roundToInt()
                            assertEquals(inset, frame.contentTopInsetPx())
                            val top = android.graphics.Rect()
                            strip.getDrawingRect(top)
                            frame.offsetDescendantRectToMyCoords(strip, top)
                            assertTrue(top.top >= inset)
                        }
                    }
                }
                fun switchTo(mode: DesktopDisplayMode) {
                    val state = original.copy(displayMode = mode)
                    store.save(state)
                    main { host.applyDesktopCustomization(state, requestDesktopAuthorization = false) }
                    awaitWindow(mode)
                }
                fun checkFullscreen(name: String) {
                    await("full content to all four edges in $name") {
                        val location = IntArray(2).also(panel::getLocationInWindow)
                        val origin = IntArray(2).also(host.rootLayer::getLocationInWindow)
                        frame.fullscreen && !frame.isLayoutRequested && frame.contentTopInsetPx() == 0 &&
                            host.fullscreenFront && location.contentEquals(origin) &&
                            panel.width == host.rootLayer.width && panel.height == host.rootLayer.height
                    }
                    main {
                        assertEquals(0f, frame.visibleCornerRadius(), 0f)
                        capture(frame, name)
                    }
                }
                try {
                    awaitWindow(DesktopDisplayMode.Android)
                    checkFullscreen("files-ui-phone-window.png")
                    switchTo(DesktopDisplayMode.Desktop)
                    main {
                        capture(frame, "files-ui-desktop-window.png")
                        panel.findFocus()?.clearFocus()
                        val ctrl = KeyEvent.META_CTRL_ON
                        val copy = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_K, 0, ctrl or KeyEvent.META_SHIFT_ON)
                        assertTrue("focused window receives duplicate", activity.dispatchKeyEvent(copy))
                        assertEquals(2, strip.tabCount)
                        val close = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W, 0, ctrl)
                        assertTrue("focused window receives close", activity.dispatchKeyEvent(close))
                        assertEquals(1, strip.tabCount)
                        assertEquals(folder.path, panel.locationPath)
                    }
                    main { host.toggleFullscreenWindow(id) }
                    checkFullscreen("files-ui-desktop-full.png")
                    main {
                        val handle = frame.javaClass.getDeclaredField("handle").apply { isAccessible = true }.get(frame) as View
                        fun hover(yDp: Int) {
                            val now = android.os.SystemClock.uptimeMillis()
                            val event = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_HOVER_MOVE,
                                frame.width / 2f, dp(yDp).toFloat(), 0)
                            try {
                                event.source = android.view.InputDevice.SOURCE_MOUSE
                                frame.dispatchGenericMotionEvent(event)
                            } finally {
                                event.recycle()
                            }
                        }
                        hover(24)
                        assertTrue(handle.visibility != View.VISIBLE)
                        hover(4)
                        assertEquals(View.VISIBLE, handle.visibility)
                        hover(24)
                        assertEquals(View.VISIBLE, handle.visibility)
                        hover(90)
                        assertTrue(handle.visibility != View.VISIBLE)
                        host.toggleFullscreenWindow(id)
                    }
                    await("restore window chrome") { !frame.fullscreen && !host.fullscreenFront && frame.contentTopInsetPx() > 0 }
                    switchTo(DesktopDisplayMode.Android)
                } finally {
                    main { host.removeColumn(id) }
                }
            }
        } finally {
            store.save(original)
            val edit = prefs.edit()
            if (wasComplete == null) edit.remove(key) else edit.putBoolean(key, wasComplete)
            assertTrue(edit.commit())
        }
    }

    private fun desktop() = main {
        MainActivity::class.java.getDeclaredField("desktopHost").apply { isAccessible = true }
            .get(activity) as MainActivity.DesktopHost
    }

    private fun menuRow(label: String) = descendants(activity.window.decorView).lastOrNull {
        it.contentDescription?.toString() == label && it.isShown && it.isEnabled
    }

    private fun rightClick(view: View) {
        val down = SystemClock.uptimeMillis()
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val position = MotionEvent.PointerCoords().apply {
            x = view.width * 0.35f
            y = view.height * 0.5f
        }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(
                down, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer), arrayOf(position), 0,
                if (action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_SECONDARY else 0,
                1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
            )
            try {
                view.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
    }

    private fun captureMenu(label: String, filename: String) {
        await("菜单布局 $label") {
            (menuRow(label)?.parent as? View)?.let { it.width > 0 && it.height > 0 && it.alpha == 1f } == true
        }
        main { capture(requireNotNull(menuRow(label)).parent as View, filename) }
    }

    private fun clickMenu(label: String) {
        await("菜单 $label") { menuRow(label) != null }
        main { assertTrue(requireNotNull(menuRow(label)).performClick()) }
    }

    private fun submitName(title: String, name: String, checkedPath: String? = null) {
        if (title == "创建 ZIP") {
            fun panel() = descendants(activity.window.decorView)
                .filterIsInstance<io.github.androiddesktop.files.ArchivePanel>().lastOrNull { it.isShown }
            await("压缩工作区") { panel() != null }
            main {
                val view = requireNotNull(panel())
                descendants(view).filterIsInstance<android.widget.EditText>().first { it.isShown }.setText(name)
                descendants(view).filterIsInstance<android.widget.Button>().first { it.text.toString() == "创建" }.performClick()
            }
            if (checkedPath == null) {
                await("确认空包") { descendants(activity.window.decorView).any { it.contentDescription == "Material 3 弹窗：创建空压缩包？" } }
                main { descendants(activity.window.decorView).filterIsInstance<android.widget.Button>().last { it.text.toString() == "创建" }.performClick() }
            }
            return
        }
        fun dialog() = descendants(activity.window.decorView).lastOrNull {
            it.contentDescription == "Material 3 弹窗：$title" && it.isShown
        }
        await(title) {
            val view = dialog() ?: return@await false
            checkedPath == null || descendants(view).filterIsInstance<MaterialCheckBox>().any {
                it.contentDescription == "archive-select-$checkedPath" && it.isChecked
            }
        }
        main {
            val view = requireNotNull(dialog())
            descendants(view).filterIsInstance<android.widget.EditText>().single().setText(name)
            assertTrue(descendants(view).filterIsInstance<android.widget.Button>().single { it.text.toString() == "创建" }.performClick())
        }
        await("关闭 $title") { dialog() == null }
    }

    @Test fun desktopMenuCreatesAndRecoversFileThroughTrashTab() = withFiles {
        check(activity.packageName.endsWith(".builtinui"))
        val host = desktop()
        val config = DesktopCustomizationStore(activity)
        val original = config.load()
        try {
            val desktop = original.copy(displayMode = DesktopDisplayMode.Desktop, finderEnabled = false)
            config.save(desktop)
            main { host.applyDesktopCustomization(desktop, requestDesktopAuthorization = false) }
            await("隐藏顶栏时的桌面网格") {
                host.customization.displayMode == DesktopDisplayMode.Desktop &&
                    host.isDesktopItemHostInitialized && host.desktopItemHost.recycleBinAnchor()?.isLaidOut == true &&
                    host.isWindowLayerInitialized && host.windowLayer.width > 0
            }
            checkDesktopFileActions(host)
        } finally {
            config.save(original)
        }
    }

    private fun checkDesktopFileActions(host: MainActivity.DesktopHost) {
        val store = host.desktopItemStore
        val directory = host.fileManagerController.desktopRoot
        val name = "文件菜单-${SystemClock.elapsedRealtime()}"
        val file = File(directory, "$name.txt")
        val archive = File(directory, "$name.zip")
        val targets = listOf(file, archive)
        val originalPanels = main { host.fileManagerPanels.keys.toSet() }
        check(targets.none(File::exists))
        try {
            main {
                assertTrue(host.desktopLayer.performContextClick())
                assertTrue(menuRow("新建文件夹") != null && menuRow("创建压缩包…") != null)
                assertTrue(menuRow("领航工作台") == null && menuRow("外接显示器…") == null)
            }
            captureMenu("创建压缩包…", "ui092-desktop-menu.png")
            clickMenu("新建，子菜单")
            captureMenu("文本文档", "ui092-desktop-new.png")
            clickMenu("文本文档")
            submitName("新建文本文档", name)
            await("桌面文档快捷方式") { file.isFile && store.load().any { it.filePath == file.path } }
            val record = main { store.load().single { it.filePath == file.path } }
            await("文件图标布局") { host.desktopItemHost.selectionViews()[record.id]?.isLaidOut == true }
            main {
                val windows = host.columnViews.keys.toSet()
                rightClick(host.desktopItemHost.selectionViews().getValue(record.id))
                assertEquals("右键不能同时打开文件", windows, host.columnViews.keys)
            }
            clickMenu("压缩…")
            submitName("创建 ZIP", name, file.path)
            await("桌面压缩包") { archive.isFile && store.load().any { it.filePath == archive.path } }
            java.util.zip.ZipFile(archive).use { assertEquals(file.name, it.entries().nextElement().name) }
            main {
                host.desktopItemHost.moveToRecycleBin(listOf(record))
                assertTrue(requireNotNull(host.desktopItemHost.recycleBinAnchor()).performClick())
            }
            val trash = host.fileManagerController.trashRoot.path
            await("文件回收站") { host.fileManagerPanels.values.any { it.locationPath == trash } }
            val panel = main { host.fileManagerPanels.values.first { it.locationPath == trash } }
            fun shortcut() = descendants(panel).firstOrNull {
                it.contentDescription == "${file.name} · 桌面快捷方式" && it.isShown
            }
            await("桌面快捷方式进入回收站") { shortcut() != null }
            main {
                val strip = find(panel, "androiddesktop-files-tabs") as TabLayout
                val count = strip.tabCount
                assertTrue(requireNotNull(host.desktopItemHost.recycleBinAnchor()).performClick())
                assertEquals(count, strip.tabCount)
                assertEquals(1, host.fileManagerPanels.values.count { it.locationPath == trash })
            }
            await("重新选中回收站") { shortcut() != null }
            main {
                if (host.desktopItemHost.recycledItems().size == 1 && !host.fileManagerController.hasBroadStorageAccess()) {
                    capture(panel, "ui092-files-trash.png")
                } else {
                    capture(requireNotNull(shortcut()), "ui092-trash-shortcut.png")
                }
                assertTrue(requireNotNull(shortcut()).performContextClick())
            }
            fun restore() = descendants(activity.window.decorView).filterIsInstance<android.widget.Button>()
                .firstOrNull { it.text.toString() == "还原到桌面" && it.isShown }
            await("还原操作") { restore() != null }
            main { assertTrue(requireNotNull(restore()).performClick()) }
            await("还原快捷方式") { file.exists() && store.load().any { it.filePath == file.path } && shortcut() == null }
        } finally {
            main {
                KotlinDesignActionMenu.dismissActive()
                (host.fileManagerPanels.keys - originalPanels).forEach(host::removeColumnImmediate)
                val paths = targets.map { it.path }
                val trash = RecycleBinStore(activity)
                val ids = trash.load().filter { it.filePath in paths }.map { it.id }
                if (ids.isNotEmpty()) trash.removeEntries(ids)
                store.load().filter { it.filePath in paths }.forEach { store.removeItem(it.id) }
                host.desktopItemHost.refresh(animate = false)
            }
            val root = controller.documentsRoot.canonicalFile
            check(directory.canonicalFile == File(root, "桌面"))
            for (target in targets.filter(File::exists)) {
                check(target.name.isNotBlank() && target.isFile && target.canonicalFile.parentFile == directory)
                check(target.delete())
            }
        }
    }

    @Test fun trashShowsOneAccessActionInListAndPhoneGrid() = withFiles { folder ->
        check(activity.packageName.endsWith(".builtinui") && !controller.hasBroadStorageAccess())
        val file = File(folder, "行程安排.md")
        val entry = RecycleBinStore.Entry(
            "trash-display", file.name, DesktopItemKind.File, "", file.path, 0, file.lastModified(),
        )
        val tabs = main {
            controller.desktopTrash = io.github.androiddesktop.files.DesktopTrashSource(
                { listOf(entry) }, { error("查看列表时不应操作条目") }, { error("查看列表时不应清空回收站") },
            )
            TabbedFileManagerPanel(activity, controller, activity, FileTabTransfer(controller.trashRoot.path),
                {}, {}, {}, { _, _, _ -> }).apply { applyBuiltinMode(DesktopDisplayMode.Desktop) }
        }
        val list = main { descendants(tabs).filterIsInstance<RecyclerView>().single() }
        fun assertAccess() {
            val buttons = descendants(tabs).filterIsInstance<android.widget.Button>().filter {
                generateSequence<View>(it) { view -> view.parent as? View }.all { view -> view.visibility == View.VISIBLE }
            }.toList()
            assertEquals(1, buttons.count { it.text.contains("授权") })
            assertEquals(2, list.adapter?.itemCount)
            assertTrue(descendants(list).any { it.contentDescription == "${file.name} · 桌面快捷方式" })
        }
        val oldOrientation = main { activity.requestedOrientation }
        val fades = MaterialSurfaceControls::class.java.getDeclaredField("fadeAnimators")
            .apply { isAccessible = true }.get(MaterialSurfaceControls) as Map<*, *>
        try {
            main {
                layout(tabs, 620, 448)
                assertAccess()
                capture(tabs, "ui094-files-trash.png")
                tabs.applyBuiltinMode(DesktopDisplayMode.Android)
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                activity.addContentView(tabs, ViewGroup.LayoutParams(-1, -1))
            }
            await("手机竖屏文件窗口") {
                tabs.isAttachedToWindow && !tabs.isLayoutRequested && tabs.isShown && tabs.height > tabs.width
            }
            main { assertTrue(find(tabs, "切换为网格视图").performClick()) }
            await("回收站网格") {
                // 刚切换时淡出尚未走到第一帧，alpha 也是 1，必须等待两段动画都结束。
                list.layoutManager is GridLayoutManager && !fades.containsKey(list.parent) &&
                    !list.isLayoutRequested && list.alpha == 1f && list.translationY == 0f &&
                    list.findViewHolderForAdapterPosition(0)?.itemView?.findViewById<View>(R.id.icon_mime_lg) != null
            }
            main {
                assertAccess()
                val item = requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView
                val title = item.findViewById<TextView>(android.R.id.title)
                assertEquals(file.name, title.text.toString())
                for (text in listOf(title, item.findViewById<TextView>(R.id.details), item.findViewById<TextView>(R.id.date))) {
                    val line = requireNotNull(text.layout)
                    assertTrue(text.isShown && text.width > 0 && text.height > 0)
                    assertEquals("截断 ${text.text}", 0, line.getEllipsisCount(0))
                    assertTrue("左边界 ${text.text}", line.getLineLeft(0) - text.scrollX >= -1)
                    assertTrue("右边界 ${text.text}", line.getLineRight(0) - text.scrollX <= text.width + 1)
                }
                val grid = list.layoutManager as GridLayoutManager
                assertEquals(1, grid.spanSizeLookup.getSpanSize(0))
                assertEquals(grid.spanCount, grid.spanSizeLookup.getSpanSize(1))
                capture(tabs, "ui094-phone-trash.png", title)
            }
        } finally {
            main {
                (tabs.parent as? ViewGroup)?.removeView(tabs)
                tabs.dispose()
                activity.requestedOrientation = oldOrientation
            }
        }
    }

    @Test fun directoryAndItemMenusWriteActualFiles() = withFiles { sandbox ->
        check(activity.packageName.endsWith(".builtinui"))
        val host = desktop()
        val root = File(sandbox, "右键新建")
        check(root.mkdir())
        await("文件窗口就绪") { host.isWindowLayerInitialized && host.windowLayer.width > 0 }
        val (page, windowId) = main {
            val files = FileManagerPanel(activity, controller, activity, {}, { _, _, _ -> }, root.path)
            host.addWindow(host.fileManagerApp(), DisplayMode.PlaceholderSurface, "文件右键菜单",
                allowDuplicate = true, fileInitialTab = FileTabTransfer(files))
            files to host.fileManagerPanels.keys.last()
        }
        try {
            val list = main { descendants(page).filterIsInstance<RecyclerView>().single() }
            fun ready(count: Int) = list.adapter?.itemCount == count && list.width > 0 &&
                descendants(page).any { it.contentDescription == "新建文件夹" && it.isEnabled }
            await("可写空目录") { ready(0) }
            main { rightClick(list) }
            captureMenu("创建压缩包…", "ui092-directory-menu.png")
            clickMenu("创建压缩包…")
            submitName("创建 ZIP", "空包")
            await("空 ZIP 落盘") { ready(1) }
            java.util.zip.ZipFile(File(root, "空包.zip")).use { assertEquals(0, it.size()) }
            main { assertTrue(list.performContextClick()) }
            clickMenu("新建文件夹")
            submitName("新建文件夹", "资料")
            await("新文件夹") { ready(2) && File(root, "资料").isDirectory }
            main { assertTrue(list.performContextClick()) }
            clickMenu("新建，子菜单")
            clickMenu("Markdown 文档")
            submitName("新建 Markdown 文档", "记录")
            val file = File(root, "记录.md")
            await("新文档") { ready(3) && file.isFile }
            main { list.scrollToPosition(2) }
            await("文档列表项") {
                descendants(list).filterIsInstance<TextView>().any { it.id == android.R.id.title && it.text.toString() == file.name }
            }
            file.writeText("已保存")
            main { rightClick(row(list, file.name)) }
            captureMenu("压缩…", "ui092-file-menu.png")
            clickMenu("压缩…")
            submitName("创建 ZIP", "资料备份", file.path)
            await("压缩文档") { ready(4) }
            java.util.zip.ZipFile(File(root, "资料备份.zip")).use { zip ->
                assertEquals(1, zip.size())
                assertEquals("已保存", zip.getInputStream(zip.getEntry(file.name)).bufferedReader().use { it.readText() })
            }
            val result = java.util.concurrent.CompletableFuture<Boolean>()
            controller.createFile(root.path, file.name) { result.complete(it.isFailure) }
            assertTrue(result.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("已保存", file.readText())
            main { page.applyBuiltinMode(DesktopDisplayMode.Android) }
            await("手机工具栏") { find(page, "更多选项").isShown }
            main {
                assertTrue(find(page, "更多选项").performClick())
                assertTrue(menuRow("新建，子菜单") != null && menuRow("创建压缩包…") != null)
            }
            captureMenu("新建，子菜单", "ui092-phone-menu.png")
        } finally {
            main {
                KotlinDesignActionMenu.dismissActive()
                host.removeColumnImmediate(windowId)
            }
        }
    }

    private fun withFiles(checkPanel: (File) -> Unit) {
        val context = instrumentation.targetContext
        check(context.packageName != "io.github.androiddesktop") { "Requires an isolated test application ID" }
        withMigrationWindow { host ->
            host.onActivity {
                activity = it
                controller = AndroidFileManagerController(it)
            }
            val root = controller.documentsRoot.canonicalFile
            check(root.parentFile == context.filesDir.canonicalFile)
            root.mkdirs()
            val sandbox = File(root, "files-ui-${SystemClock.elapsedRealtime()}").canonicalFile
            check(sandbox.parentFile == root && sandbox.mkdir())
            val folder = File(sandbox, "旅行计划")
            try {
                check(folder.mkdir())
                check(File(folder, "参考资料").mkdir())
                File(folder, "出行清单.txt").writeText("车票、雨伞、水杯")
                File(folder, "行程安排.md").writeText("周六参观博物馆")
                File(folder, "费用.csv").writeText("交通,20")
                val image = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)
                for (y in 0 until image.height) {
                    for (x in 0 until image.width) {
                        image.setPixel(x, y, android.graphics.Color.rgb(40 + x / 2, 200 - y / 2, 208))
                    }
                }
                File(folder, "配色.png").outputStream().use {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                image.recycle()
                checkPanel(folder)
            } finally {
                main { controller.dispose() }
                val items = sandbox.walkBottomUp().toList()
                check(sandbox.name.isNotEmpty() && sandbox.canonicalFile.parentFile == root)
                check(items.all { it.absoluteFile.normalize() == it.canonicalFile &&
                    (it == sandbox || it.canonicalPath.startsWith(sandbox.path + File.separator)) })
                items.forEach { check(it.delete()) }
            }
        }
    }

    private fun swipeSelect(list: RecyclerView, file: View) {
        val start = SystemClock.uptimeMillis()
        val x = file.x + file.width / 3f
        val y = file.y + file.height / 2f
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).forEachIndexed { i, action ->
            val event = MotionEvent.obtain(start, start + 16L * i, action, if (i == 0) x else x + dp(24), y, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private fun manager(folder: File) {
        val tabs = main {
            val files = FileManagerPanel(activity, controller, activity, {}, { _, _, _ -> }, folder.path)
            TabbedFileManagerPanel(activity, controller, activity, FileTabTransfer(files), {}, {}, {}, { _, _, _ -> }).apply {
                applyBuiltinMode(DesktopDisplayMode.Desktop)
            }
        }
        try {
            val list = main { descendants(tabs).filterIsInstance<RecyclerView>().single() }
            await("manager listing") { list.adapter?.itemCount == 5 }
            main {
                layout(tabs, 1240, 680)
                val first = row(list, "配色.png")
                assertFalse(first.isFocusableInTouchMode)
                assertTrue(first.height >= dp(56) - 1)
                assertNear(dp(32), first.findViewById<ImageView>(R.id.icon_mime).width)
                assertTrue(first.performClick())
                layout(tabs, 1240, 680)
            }
            await("image preview") {
                val preview = descendants(tabs).filterIsInstance<ImageView>()
                    .firstOrNull { it.contentDescription == "图片预览 配色.png" }
                preview?.drawable != null && preview.alpha == 1f
            }
            main {
                layout(tabs, 1240, 680)
                val preview = find(tabs, "androiddesktop-files-preview")
                assertTrue(preview.width > 0 && preview.visibility == View.VISIBLE)
                assertTrue(descendants(preview).filterIsInstance<TextView>().any { it.text == "配色.png" })
                capture(tabs, "files-ui-preview.png")
                assertPreviewBackgrounds(preview)
                assertTrue(find(tabs, "切换为网格视图").performClick())
                layout(tabs, 1040, 640)
                val grid = list.layoutManager as GridLayoutManager
                assertTrue(grid.spanCount >= 2)
                assertTrue(grid.spanCount * dp(144) <= list.width + grid.spanCount)
                val file = row(list, "出行清单.txt")
                assertFalse(file.isFocusableInTouchMode)
                assertNear(dp(128), file.findViewById<View>(R.id.thumbnail).width)
                assertNear(dp(112), file.findViewById<View>(R.id.icon_wrapper).width)
                swipeSelect(list, file)
                layout(tabs, 1040, 640)
            }
            await("grid transition") { list.alpha == 1f && list.translationY == 0f }
            main {
                layout(tabs, 1040, 640)
                assertTrue(row(list, "出行清单.txt").isActivated)
                capture(tabs, "files-ui-grid.png")
                find(tabs, "取消多选").performClick()
                find(tabs, "切换为列表视图").performClick()
                layout(tabs, 320, 460)
            }
            await("list transition") { list.alpha == 1f && list.translationY == 0f }
            main {
                layout(tabs, 320, 460)
                val location = descendants(tabs).filterIsInstance<MaterialAutoCompleteTextView>().single()
                assertEquals("应用文档", location.text.toString())
                assertTrue(location.width > 0)
                assertEquals(View.GONE, find(tabs, "androiddesktop-files-preview").visibility)
                val first = row(list, "参考资料")
                val more = find(first, "文件操作 参考资料")
                assertTrue(more.left >= 0 && more.right <= first.width)
                capture(tabs, "files-ui-narrow.png")
                assertTrue(first.performClick())
            }
            await("folder opened") { tabs.locationPath == File(folder, "参考资料").path && list.adapter?.itemCount == 0 }
            main {
                layout(tabs, 320, 460)
                val crumb = descendants(tabs).filterIsInstance<TextView>().first { it.text == "旅行计划" && it.isClickable }
                crumb.performClick()
            }
            await("breadcrumb navigation") { list.adapter?.itemCount == 5 && tabs.locationPath == folder.path }
        } finally {
            main { tabs.dispose() }
        }
    }

    private fun assertPreviewBackgrounds(preview: View) {
        assertBackgroundPixels(preview, R.drawable.files_ui_get_info_item_single_m3)
        val labels = descendants(preview).filterIsInstance<TextView>()
            .filter { it.id == R.id.item_label }.toList()
        assertEquals(listOf("文件信息", "修改日期", "位置"), labels.map { it.text.toString() })
        assertBackgroundPixels(labels[0].parent as View, R.drawable.files_ui_get_info_item_top_m3)
        assertBackgroundPixels(labels[1].parent as View, R.drawable.files_ui_get_info_item_middle_m3)
        assertBackgroundPixels(labels[2].parent as View, R.drawable.files_ui_get_info_item_bottom_m3)
    }

    private fun assertBackgroundPixels(view: View, resource: Int) {
        val width = view.width
        val height = view.height
        val name = view.resources.getResourceEntryName(resource)
        val label = "$name ${width}×${height} px"
        assertTrue(label, width > 0 && height > 0)
        assertTrue(label, generateSequence(view) { it.parent as? View }.all { it.visibility == View.VISIBLE })
        val actual = requireNotNull(view.background) { "Missing background for $label" }
        assertSame(label, view, actual.callback)
        val reference = view.resources.getDrawable(resource, view.context.theme)

        // Draw the installed layer itself, excluding descendants and foreground content.
        fun render(drawable: Drawable): Bitmap {
            val bitmap = Bitmap.createBitmap(view.resources.displayMetrics, width, height, Bitmap.Config.ARGB_8888)
            val bounds = drawable.copyBounds()
            try {
                drawable.setBounds(0, 0, width, height)
                drawable.draw(Canvas(bitmap))
            } finally {
                drawable.bounds = bounds
            }
            return bitmap
        }

        val observed = render(actual)
        val expected = render(reference)
        try {
            assertTrue("DocumentsUI background mismatch for $label", observed.sameAs(expected))
        } finally {
            observed.recycle()
            expected.recycle()
        }
    }

    private fun mobileManager(folder: File) {
        val tabs = main {
            val files = FileManagerPanel(activity, controller, activity, {}, { _, _, _ -> }, folder.path)
            TabbedFileManagerPanel(activity, controller, activity, FileTabTransfer(files), {}, {}, {}, { _, _, _ -> })
                .apply { applyBuiltinMode(DesktopDisplayMode.Desktop) }
        }
        val list = main { descendants(tabs).filterIsInstance<RecyclerView>().single() }
        fun visible(view: View) = generateSequence(view) { it.parent as? View }.all { it.visibility == View.VISIBLE }
        try {
            await("mobile sample folder") { list.adapter?.itemCount == 5 }
            main {
                layout(tabs, 1240, 680)
                val desktopWidth = list.width
                val strip = find(tabs, "androiddesktop-files-tabs")
                val location = find(tabs, "androiddesktop-files-location-应用文档")
                val preview = find(tabs, "androiddesktop-files-preview")
                val dock = find(tabs, "androiddesktop-files-mobile-actions")
                assertTrue(visible(strip) && visible(location) && visible(preview))
                assertFalse(visible(dock))
                assertFalse(tabs.handleMobileBack())

                tabs.applyBuiltinMode(DesktopDisplayMode.Android)
                layout(tabs, 1240, 680)
                assertEquals(folder.path, tabs.locationPath)
                assertTrue(list.width > desktopWidth)
                assertFalse(visible(strip) || visible(location) || visible(preview))
                assertTrue(visible(dock))
                val file = row(list, "出行清单.txt")
                assertTrue(file.height >= dp(64) - 1)
                assertFalse(file.isFocusableInTouchMode)
                assertEquals(View.GONE, file.findViewById<View>(R.id.files_ui_detail_columns).visibility)
                capture(tabs, "files-ui-mobile-landscape.png")

                layout(tabs, 392, 760)
                assertTrue(find(tabs, activity.getString(R.string.files_ui_open_locations)).performClick())
                layout(tabs, 392, 760)
                assertTrue(visible(location))
                capture(tabs, "files-ui-mobile-drawer.png")
                assertTrue(tabs.handleMobileBack())
                layout(tabs, 392, 760)
                assertFalse(visible(location))
                assertEquals(folder.path, tabs.locationPath)
                capture(tabs, "files-ui-mobile.png")
                assertTrue(row(list, "配色.png").performClick())
                layout(tabs, 392, 760)
                assertTrue(visible(preview))
                assertFalse(visible(list))
            }
            await("single-page image") {
                val image = descendants(tabs).filterIsInstance<ImageView>()
                    .firstOrNull { it.contentDescription == "图片预览 配色.png" }
                image?.drawable != null && image.alpha == 1f
            }
            main {
                layout(tabs, 392, 760)
                capture(tabs, "files-ui-mobile-preview.png")
                assertTrue(tabs.handleMobileBack())
                layout(tabs, 392, 760)
                assertTrue(visible(list))
                assertEquals(folder.path, tabs.locationPath)
                swipeSelect(list, row(list, "出行清单.txt"))
                layout(tabs, 392, 760)
                val chosen = row(list, "出行清单.txt")
                assertTrue(chosen.isActivated && chosen.isSelected)
                assertFalse(descendants(chosen).any { it is android.widget.CheckBox })
                capture(tabs, "files-ui-mobile-selection.png")

                tabs.applyBuiltinMode(DesktopDisplayMode.Desktop)
                layout(tabs, 392, 760)
                assertTrue(visible(find(tabs, "androiddesktop-files-tabs")))
                assertTrue(visible(find(tabs, "androiddesktop-files-location-dropdown")))
                assertTrue(row(list, "出行清单.txt").isActivated)
                tabs.applyBuiltinMode(DesktopDisplayMode.Android)
                layout(tabs, 392, 760)
                assertTrue(row(list, "出行清单.txt").isActivated)
                assertTrue(tabs.handleMobileBack())
                layout(tabs, 392, 760)
                assertFalse(row(list, "出行清单.txt").isActivated)
                assertEquals(folder.path, tabs.locationPath)
                assertTrue(row(list, "参考资料").performClick())
            }
            await("mobile child folder") { tabs.locationPath == File(folder, "参考资料").path && list.adapter?.itemCount == 0 }
            main { assertTrue(tabs.handleMobileBack()) }
            await("mobile parent folder") { tabs.locationPath == folder.path && list.adapter?.itemCount == 5 }
        } finally {
            main { tabs.dispose() }
        }
    }

    private fun picker(folder: File, mobile: Boolean = false) {
        var selection = emptyList<String>()
        val panel = main {
            val mode = FileManagerSelectionMode(setOf("txt", "md"), true) { entries ->
                selection = entries.map { it.name }
            }
            FileManagerPanel(activity, controller, activity, {}, { _, _, _ -> }, folder.path, mode).apply {
                applyBuiltinMode(DesktopDisplayMode.Desktop)
            }
        }
        try {
            val list = main { descendants(panel).filterIsInstance<RecyclerView>().single() }
            await("filtered picker") { list.adapter?.itemCount == 3 }
            main {
                layout(panel, 360, 420)
                row(list, "出行清单.txt").performClick()
                row(list, "行程安排.md").performClick()
                layout(panel, 360, 420)
                assertEquals(listOf("出行清单.txt", "行程安排.md"), selection)
                assertTrue(row(list, "出行清单.txt").isActivated)
                assertFalse(row(list, "参考资料").isActivated)
                if (mobile) {
                    panel.applyBuiltinMode(DesktopDisplayMode.Android)
                    layout(panel, 360, 420)
                    assertEquals(listOf("出行清单.txt", "行程安排.md"), selection)
                    assertTrue(row(list, "行程安排.md").isActivated)
                    val location = find(panel, "androiddesktop-files-location-dropdown")
                    assertTrue(generateSequence(location) { it.parent as? View }.any { it.visibility == View.GONE })
                    capture(panel, "files-ui-mobile-picker.png")
                    return@main
                }
                capture(panel, "files-ui-picker.png")
                panel.setShortPickerLayout(true)
                panel.setUltraCompactPickerLayout(true)
                layout(panel, 280, 128)
                assertTrue(list.height >= dp(44))
                assertEquals(2, selection.size)
            }
        } finally {
            main { panel.dispose() }
        }
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
    private fun assertNear(expected: Int, actual: Int) =
        assertTrue("Expected $expected px, got $actual px", abs(expected - actual) <= 1)

    private fun layout(view: View, w: Int, h: Int) {
        view.layoutDirection = activity.resources.configuration.layoutDirection
        // These panels are deliberately detached, so there is no ViewRoot traversal
        // to flush a pending RecyclerView change when the outer size did not change.
        descendants(view).filterIsInstance<RecyclerView>().filter { it.hasPendingAdapterUpdates() }.forEach { list ->
            generateSequence<View>(list) { it.parent as? View }.forEach { it.forceLayout() }
        }
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(w), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(h), View.MeasureSpec.EXACTLY))
        view.layout(0, 0, dp(w), dp(h))
    }

    private fun capture(view: View, name: String, visibleTitle: TextView? = null) {
        view.finishDetachedInputLayout()
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        if (visibleTitle != null) {
            val bounds = android.graphics.Rect()
            visibleTitle.getDrawingRect(bounds)
            (view as ViewGroup).offsetDescendantRectToMyCoords(visibleTitle, bounds)
            assertTrue("文件名应完整落在截图中", android.graphics.Rect(0, 0, bitmap.width, bitmap.height).contains(bounds))
            val background = bitmap.getPixel(bounds.left, bounds.top)
            assertTrue("标题区域不能是空白", (bounds.top until bounds.bottom).any { y ->
                (bounds.left until bounds.right).any { x -> bitmap.getPixel(x, y) != background }
            })
        }
        activity.openFileOutput(name, 0).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }

    private fun row(list: RecyclerView, name: String): View =
        (0 until list.childCount).map { list.getChildAt(it) }.first {
            it.findViewById<TextView>(android.R.id.title).text.toString() == name
        }

    private fun find(view: View, description: String) =
        descendants(view).first { it.contentDescription?.toString() == description }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun await(label: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline) {
            if (main(ready)) return
            SystemClock.sleep(24)
        }
        error("Timed out waiting for $label")
    }

    private fun <T> main(block: () -> T): T {
        val task = java.util.concurrent.FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}
