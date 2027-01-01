package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Environment
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.FileManagerPanel
import io.github.androiddesktop.files.TabbedFileManagerPanel
import io.github.androiddesktop.media.BuiltinMediaPanel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real InputDispatcher drags across managed windows into the production desktop drop listener. */
@RunWith(AndroidJUnit4::class)
class DesktopFileDragIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val evidence get() = File(context.filesDir, "desktop-file-verification").apply { mkdirs() }

    @Test fun rectangleGroupDragsToDesktopAndOtherPane() = preservingDesktop {
        val docs = File(context.filesDir, "documents").canonicalFile
        val source = File(docs, "group-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val dest = File(docs, "destination-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val files = listOf("01.txt", "02.txt").map { name -> File(source, name).apply { writeText(name) } }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var panel: TabbedFileManagerPanel
            lateinit var frame: BorderlessDesktopWindow
            lateinit var left: FileManagerPanel
            lateinit var right: FileManagerPanel
            scenario.onActivity {
                activity = it
                val owner = it.widgetOwner
                owner.addWindow(owner.fileManagerApp(), DisplayMode.PlaceholderSurface, "双栏验收",
                    allowDuplicate = true, fileInitialTab = io.github.androiddesktop.files.FileTabTransfer(source.path))
                panel = owner.fileManagerPanels.values.last()
                frame = owner.columnViews.getValue(owner.fileManagerPanels.keys.last()) as BorderlessDesktopWindow
                left = descendants(panel).filterIsInstance<FileManagerPanel>().single()
            }
            await("group source rows") { onMain { files.all { row(left, it.name)?.isShown == true } && frame.alpha == 1f } }
            instrumentation.waitForIdleSync()
            onMainAction {
                val workspace = activity.widgetOwner.windowLayer
                frame.applyWindowBounds(Rect(workspace.width / 4, 0, workspace.width, workspace.height))
                val strip = descendants(panel).filterIsInstance<com.google.android.material.tabs.TabLayout>().single()
                requireNotNull(strip.getTabAt(0)?.customView).performContextClick()
            }
            clickAction(activity, "移到右栏")
            await("split") { onMain {
                panel.splitVisible && descendants(panel).filterIsInstance<FileManagerPanel>().count { it.isShown } == 2
            } }
            onMainAction {
                val pages = descendants(panel).filterIsInstance<FileManagerPanel>().toList()
                left = pages.first()
                right = pages.last()
                right.openLocation(dest.path)
            }
            await("left rows") { onMain { files.all { row(left, it.name)?.isShown == true } && left.width > 0 } }
            fun filePoint(index: Int) = center(onMainValue { requireNotNull(row(left, files[index].name)) })
            fun swipe(start: Pair<Float, Float>, end: Pair<Float, Float>, hold: Boolean) {
                val down = SystemClock.uptimeMillis()
                inject(down, MotionEvent.ACTION_DOWN, start)
                if (hold) SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
                for (step in 1..14) {
                    val k = step / 14f
                    inject(down, MotionEvent.ACTION_MOVE, (start.first + (end.first - start.first) * k) to
                        (start.second + (end.second - start.second) * k))
                    SystemClock.sleep(22)
                }
                inject(down, MotionEvent.ACTION_UP, end)
            }
            swipe(filePoint(0), filePoint(1), true)
            await("two selected") { onMain { files.all { row(left, it.name)?.isActivated == true } } }
            awaitFrame(panel)
            screenshot("dual-files.png")
            val desktopPoint = onMainValue {
                val layer = activity.widgetOwner.desktopItemLayer
                val origin = IntArray(2).also(layer::getLocationOnScreen)
                (origin[0] + layer.width * .12f) to (origin[1] + layer.height * .6f)
            }
            swipe(filePoint(0), desktopPoint, false)
            await("two desktop links") { files.all { file -> desktopStore().load().any { it.filePath == file.path } } }
            swipe(filePoint(0), center(right), false)
            await("copy group dialog") { onMain {
                descendants(activity.window.decorView).filterIsInstance<android.widget.Button>()
                    .firstOrNull { it.text.toString() == "复制到此处" && it.isShown }?.performClick() == true
            } }
            await("both copied") { files.all { File(dest, it.name).isFile } }
            files.forEach { assertEquals(it.readText(), File(dest, it.name).readText()) }
        }
    }

    @Test fun globalBackgroundControlsAndLaunchOverride() = preservingDesktop {
        val labels = listOf("全局背景与模糊", "全局窗口模糊", "启动动画背景", "窗口模糊半径", "终端背景不透明度", "弹窗背景模糊")
        for (mode in listOf(DesktopDisplayMode.Android, DesktopDisplayMode.Desktop)) {
            for (label in labels) {
                assertTrue(label, SettingsSearch.find(context, label, mode).any {
                    it.page == DesktopSettingsPanel.Category.Appearance && it.anchor == label
                })
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: DesktopSettingsPanel
            scenario.onActivity { activity ->
                val host = activity.widgetOwner
                host.addWindow(host.settingsApp(), DisplayMode.PlaceholderSurface, "外观验收", allowDuplicate = true)
                panel = host.settingsPanels.values.last()
                panel.openPage("Appearance")
                val saved = host.customization
                val enabled = saved.surfaces.copy(blurEnabled = true, globalBlurAll = true)
                try {
                    host.customization = saved.copy(launchBackgroundBlur = true, surfaces = enabled)
                    assertEquals(2, host.createLaunchOverlay(host.fileManagerApp()).childCount)
                    host.customization = host.customization.copy(surfaces = enabled.copy(globalBlurAll = false))
                    assertEquals(1, host.createLaunchOverlay(host.fileManagerApp()).childCount)
                } finally {
                    host.customization = saved
                }
            }
            await("appearance controls") { onMain {
                val rows = descendants(panel).filterIsInstance<android.widget.TextView>().map { it.text.toString() }.toSet()
                labels.all { it in rows }
            } }
            awaitFrame(panel)
            screenshot("global-background.png")
        }
    }

    @Test fun windowCornersLaunchBlurAndWidgetPreviewGrid() = preservingDesktop {
        val store = DesktopCustomizationStore(context)
        val settings = store.load()
        assertTrue(DesktopCustomization.Default.launchBackgroundBlur)
        assertTrue(DesktopCustomization.Default.windowRadiusDp > 0)
        store.save(settings.copy(windowRadiusDp = 16, launchBackgroundBlur = true))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: MainActivity.DesktopHost
            lateinit var frame: BorderlessDesktopWindow
            lateinit var overlay: FrameLayout
            scenario.onActivity { activity ->
                host = activity.widgetOwner
                host.addWindow(host.archiveApp(), DisplayMode.PlaceholderSurface, "窗口外观验收", allowDuplicate = true)
                frame = host.columnViews.getValue(host.archivePanels.keys.last()) as BorderlessDesktopWindow
            }
            await("archive frame visible") { onMain { frame.isShown && frame.width > 0 && frame.alpha == 1f } }
            instrumentation.waitForIdleSync()
            onMainAction {
                assertEquals((16 * frame.resources.displayMetrics.density).toInt().toFloat(), frame.visibleCornerRadius(), 1f)
                frame.setWindowCorners(0)
                assertEquals(0f, frame.visibleCornerRadius(), 0f)
                frame.setWindowCorners(16)
                overlay = host.createLaunchOverlay(host.fileManagerApp())
                host.rootLayer.addView(overlay, FrameLayout.LayoutParams(-1, -1))
                overlay.alpha = 1f
            }
            await("blur with clear icon") { onMain {
                overlay.width > 0 && overlay.getChildAt(0) is eightbitlab.com.blurview.CroppedBlurView &&
                    overlay.getChildAt(1) is android.widget.ImageView
            } }
            instrumentation.waitForIdleSync()
            await("startup backdrop drawn") { onMain { overlay.isLaidOut && overlay.isShown && overlay.alpha == 1f } }
            awaitFrame(overlay)
            screenshot("launch-blur.png")
            onMainAction {
                host.rootLayer.removeView(overlay)
                host.customization = host.customization.copy(launchBackgroundBlur = false)
                assertEquals(1, host.createLaunchOverlay(host.fileManagerApp()).childCount)
                host.showMobileWidgetPicker()
            }
            await("widget preview tiles") { onMain {
                descendants(host.rootLayer).filterIsInstance<DesktopAppWidgetPicker>().any { picker ->
                    val tiles = descendants(picker).filterIsInstance<com.google.android.material.card.MaterialCardView>()
                        .filter { it.width > 0 }.toList()
                    tiles.size >= 3 && tiles[0].parent === tiles[1].parent
                }
            } }
            instrumentation.waitForIdleSync()
            awaitFrame(host.rootLayer)
            screenshot("widget-grid.png")
        }
    }

    @Test fun fileTabWindowFollowsAndReturnsWithoutReopening() = preservingDesktop {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var owner: MainActivity.DesktopHost
            lateinit var source: TabbedFileManagerPanel
            lateinit var frame: BorderlessDesktopWindow
            scenario.onActivity {
                owner = it.widgetOwner
                owner.addWindow(owner.fileManagerApp(), DisplayMode.PlaceholderSurface, "验收文件标签", allowDuplicate = true)
                source = owner.fileManagerPanels.values.last()
                frame = owner.columnViews.getValue(owner.fileManagerPanels.keys.last()) as BorderlessDesktopWindow
            }
            await("file frame") { onMain { frame.width > 0 && frame.alpha == 1f && source.isShown } }
            instrumentation.waitForIdleSync()
            val chip = onMainValue { descendants(source).first {
                it.contentDescription?.startsWith("androiddesktop-files-tab-") == true
            } }
            val original = onMainValue { descendants(source).filterIsInstance<FileManagerPanel>().first() }
            val layer = owner.windowLayer
            val demo = File(owner.fileManagerController.documentsRoot, "文件界面验收").apply { mkdirs() }
            File(demo, "示例资料").mkdirs()
            File(demo, "项目笔记.txt").writeText("文件视图")
            onMainAction {
                source.applyBackdrop(owner.customization.surfaces.copy(blurEnabled = true))
                original.openLocation(demo.absolutePath)
            }
            await("blurred file window") { onMain {
                descendants(frame).any { it is eightbitlab.com.blurview.CroppedBlurView } &&
                    descendants(original).any { it.contentDescription == "文件 项目笔记.txt" }
            } }
            instrumentation.waitForIdleSync()
            awaitFrame(frame)
            screenshot("files-blur.png")
            onMainAction {
                source.applyBackdrop(owner.customization.surfaces.copy(blurEnabled = false))
                assertFalse(descendants(frame).any { it is eightbitlab.com.blurview.CroppedBlurView })
                source.applyBackdrop(owner.customization.surfaces.copy(blurEnabled = true))
            }
            val density = chip.resources.displayMetrics.density
            val screen = onMainValue { IntArray(2).also(chip::getLocationOnScreen) }
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, x: Int, y: Int) = onMainAction {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    screen[0] + 20f + x * density, screen[1] + 20f + y * density, 0)
                event.offsetLocation(-screen[0].toFloat(), -screen[1].toFloat())
                event.source = InputDevice.SOURCE_MOUSE
                chip.dispatchTouchEvent(event)
                event.recycle()
            }
            fun floating() = descendants(layer).firstOrNull { it.contentDescription == "正在拖动标签窗口" }
            send(MotionEvent.ACTION_DOWN, 0, 0)
            send(MotionEvent.ACTION_MOVE, 0, 32)
            assertTrue(onMain { floating() == null && chip.translationY == 0f })
            send(MotionEvent.ACTION_MOVE, 0, 86)
            val first = onMainValue { requireNotNull(floating()).translationX }
            send(MotionEvent.ACTION_MOVE, 42, 90)
            assertTrue(onMain { requireNotNull(floating()).translationX > first })
            send(MotionEvent.ACTION_MOVE, 0, 0)
            assertTrue(onMain { floating() == null && descendants(source).any { it === original } })
            send(MotionEvent.ACTION_MOVE, 0, 82)
            send(MotionEvent.ACTION_UP, 0, 82)
            await("file tab committed") { onMain {
                val receiver = owner.fileManagerPanels.values.last()
                receiver !== source && descendants(receiver).any { it === original }
            } }
        }
    }

    @Test fun desktopFileIntoFolderAndAppOutToPeer() {
        check(context.packageName.endsWith(".chromeqa"))
        context.getSharedPreferences(DesktopOnboardingOverlay.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).commit()
        preservingDesktop {
            val store = desktopStore()
            val folder = store.load().single()
            val first = store.addApp(DesktopApp("设置", "io.github.androiddesktop.internal.settings", "", ""), folder.id, 0, 0)
            val second = store.addApp(DesktopApp("文件", "io.github.androiddesktop.internal.files", "", ""), null, 0, 0)
            val file = store.addFile(File(evidence, "sample.txt").apply { writeText("drag") }.absolutePath, "sample.txt", null, 0, 200)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var host: DesktopItemHost
                lateinit var frame: BorderlessDesktopWindow
                lateinit var panel: TabbedFileManagerPanel
                scenario.onActivity {
                    activity = it
                    host = field(it, "desktopItemHost")
                    host.arrange()
                    host.refresh(false)
                    host.openFolderChild(folder.id, host.selectionViews().getValue(folder.id))
                    val panels = field<Map<Int, TabbedFileManagerPanel>>(it, "fileManagerPanels")
                    panel = panels.values.single { page -> page.activeDesktopFolderId == folder.id }
                    frame = field<Map<Int, View>>(it, "columnViews").getValue(panels.keys.last()) as BorderlessDesktopWindow
                }
                await("folder visible") { onMain { frame.isShown && frame.width > 0 && frame.alpha == 1f } }
                SystemClock.sleep(850)
                onMainAction {
                    val workspace = field<FrameLayout>(activity, "windowLayer")
                    frame.applyWindowBounds(Rect(workspace.width / 2, 0, workspace.width, workspace.height))
                }
                instrumentation.waitForIdleSync()
                drag(onMainValue { host.selectionViews().getValue(file) }, center(panel), mouse = true)
                await("file now inside virtual folder") { store.load().single { it.id == file }.parentFolderId == folder.id }
                val row = onMainValue { descendants(panel).first { it.contentDescription == "应用快捷方式 设置" } }
                drag(row, center(onMainValue { host.selectionViews().getValue(second) }), mouse = false)
                await("two app shortcuts in a new folder") {
                    val records = store.load()
                    val parent = records.single { it.id == first }.parentFolderId
                    parent != null && parent != folder.id && parent == records.single { it.id == second }.parentFolderId
                }
            }
        }
    }

    @Test fun confirmDesktopMoveIntoRealDirectory() {
        check(context.packageName.endsWith(".chromeqa"))
        context.getSharedPreferences(DesktopOnboardingOverlay.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).commit()
        preservingDesktop {
            val store = desktopStore()
            val directory = File(context.filesDir, "documents/drop-${UUID.randomUUID()}").apply { mkdirs() }
            val source = File(directory, "真实文档.txt").apply { writeText("test 123") }
            val destination = File(directory, "目标").apply { mkdirs() }
            val id = store.addFile(source.absolutePath, source.name, null, 0, 0)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                lateinit var frame: BorderlessDesktopWindow
                lateinit var panel: TabbedFileManagerPanel
                scenario.onActivity {
                    host = field(it, "desktopHost")
                    host.desktopItemHost.arrange()
                    host.desktopItemHost.refresh(false)
                    host.addWindow(host.fileManagerApp(), DisplayMode.PlaceholderSurface, "应用文档", allowDuplicate = true,
                        fileInitialTab = io.github.androiddesktop.files.FileTabTransfer(destination.absolutePath))
                    panel = host.fileManagerPanels.values.last()
                    frame = host.columnViews.getValue(host.fileManagerPanels.keys.last()) as BorderlessDesktopWindow
                }
                await("directory ready") { onMain { panel.locationPath == destination.absolutePath && frame.isShown } }
                SystemClock.sleep(850)
                onMainAction {
                    val workspace = host.windowLayer
                    frame.applyWindowBounds(Rect(workspace.width / 2, 0, workspace.width, workspace.height))
                }
                instrumentation.waitForIdleSync()
                drag(onMainValue { host.desktopItemHost.selectionViews().getValue(id) }, center(panel), mouse = true)
                var action: View? = null
                await("copy or move dialog") {
                    onMain {
                        action = descendants(host.rootLayer).filterIsInstance<android.widget.TextView>()
                            .firstOrNull { it.text.toString() == "移动到此处" && it.isShown }
                        action != null
                    }
                }
                onMainAction { requireNotNull(action).performClick() }
                val moved = File(destination, source.name)
                await("move updates shortcut") {
                    val target = store.load().single { it.id == id }.filePath ?: return@await false
                    File(target).canonicalFile == moved.canonicalFile
                }
                assertFalse(source.exists())
                assertEquals("test 123", moved.readText())
            }
        }
    }

    @Test fun mobileFolderPreviewEditResizeAndOpen() {
        check(context.packageName.endsWith(".chromeqa"))
        context.getSharedPreferences(DesktopOnboardingOverlay.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).commit()
        val settings = DesktopCustomizationStore(context)
        settings.save(settings.load().copy(displayMode = DesktopDisplayMode.Android, desktopColumns = 6, desktopRows = 6, desktopCardsEnabled = false))
        val store = DesktopItemStore(context)
        val folder = store.load().firstOrNull { it.title == "常用工具" && it.kind == DesktopItemKind.Folder }?.id
            ?: store.addFolder("常用工具", 0, 0)
        val apps = listOf("settings", "files", "browser", "nekoagent", "market", "terminal", "ide", "capture")
        val labels = listOf("设置", "文件", "浏览器", "hegimi", "商店", "终端", "代码", "截图")
        apps.forEachIndexed { i, pkg ->
            val name = "io.github.androiddesktop.internal.$pkg"
            if (store.load().none { it.parentFolderId == folder && it.packageName == name }) {
                store.addApp(DesktopApp(labels[i], name, "", ""), folder, 0, 0)
            }
        }
        for (i in 1..14) {
            val sample = File(evidence, "笔记$i.txt")
            if (store.load().none { it.filePath == sample.absolutePath }) {
                sample.writeText(i.toString())
                store.addFile(sample.absolutePath, sample.name, folder, 0, 0)
            }
        }
        store.resizeFolder(folder, FolderSpan())
        val neighborPackage = "io.github.androiddesktop.internal.settings"
        if (store.load().none { it.parentFolderId == null && it.packageName == neighborPackage }) {
            store.addApp(DesktopApp("设置", neighborPackage, "", ""), null, 1, 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: DesktopItemHost
            lateinit var root: ViewGroup
            scenario.onActivity {
                host = field(it, "desktopItemHost")
                root = field(it, "rootLayer")
                host.arrange()
                host.refresh(false)
            }
            await("mobile desktop") { onMain { host.selectionViews()[folder]?.isShown == true } }
            SystemClock.sleep(700)
            fun holdUntil(point: Pair<Float, Float>, stage: String, ready: () -> Boolean) {
                val down = SystemClock.uptimeMillis()
                inject(down, MotionEvent.ACTION_DOWN, point)
                try {
                    await(stage) { onMain(ready) }
                } finally {
                    inject(down, MotionEvent.ACTION_UP, point)
                }
            }
            val blank = onMainValue {
                val home = descendants(root).filterIsInstance<MobileHomeGestureLayout>().single { it.isShown }
                val area = Rect()
                check(home.getGlobalVisibleRect(area))
                val occupied = host.selectionViews().values.mapNotNull { view ->
                    Rect().takeIf { view.isShown && view.getGlobalVisibleRect(it) }
                }
                val points = (2..8).flatMap { row ->
                    (2..8).map { col ->
                        area.left + area.width() * col / 10 to area.top + area.height() * row / 10
                    }
                }
                val (x, y) = points.first { (x, y) -> occupied.none { it.contains(x, y) } }
                x.toFloat() to y.toFloat()
            }
            holdUntil(blank, "blank long press enters desktop editing") { host.isMobileSelectionActive() }
            SystemClock.sleep(550)
            for (label in listOf("卡片", "壁纸与个性化", "布局", "桌面设置")) {
                assertTrue("不可点击的桌面工具 $label", onMain {
                    descendants(root).any { button ->
                        button.contentDescription == label && button.isShown && button.alpha > 0f &&
                            button.isEnabled && button.isClickable && button.hasOnClickListeners() &&
                            button.getGlobalVisibleRect(Rect())
                    }
                })
            }
            screenshot("edit-actions.png")
            onMainAction { assertTrue(host.endMobileSelection()) }
            SystemClock.sleep(400)
            fun openEditor(): View {
                val folderTile = onMainValue { host.selectionViews().getValue(folder) }
                holdUntil(center(folderTile), "folder editor visible before finger up") {
                    descendants(root).any { it is MobileFolderEditor && it.isShown && it.width > 0 }
                }
                SystemClock.sleep(400)
                return onMainValue { descendants(root).first { it.contentDescription?.startsWith("拖动调整文件夹大小") == true } }
            }
            val grip = openEditor()
            screenshot("folder-resize.png")
            val start = center(grip)
            val end = onMainValue { start.first + root.width * 0.53f to start.second + root.height * 0.52f }
            val neighbors = onMainValue {
                host.selectionViews().filterKeys { it != folder && it != RecycleBinStore.ICON_ID }
                    .mapValues { (_, view) -> view.x to view.y }
            }
            fun displaced() = neighbors.any { (id, position) ->
                val view = host.selectionViews()[id] ?: return@any false
                kotlin.math.abs(view.x - position.first) > 1f || kotlin.math.abs(view.y - position.second) > 1f
            }
            val down = SystemClock.uptimeMillis()
            inject(down, MotionEvent.ACTION_DOWN, start)
            try {
                inject(down, MotionEvent.ACTION_MOVE, end)
                await("neighbor moves during resize") { onMain { displaced() } }
            } finally {
                inject(down, MotionEvent.ACTION_CANCEL, end)
            }
            await("cancel restores neighbors") { onMain {
                descendants(root).none { it is MobileFolderEditor } &&
                    neighbors.keys.all { it in host.selectionViews() } && !displaced()
            } }
            assertEquals(FolderSpan(), store.folderSpan(folder))
            drag(openEditor(), end, mouse = false)
            await("folder larger than 3x3") { store.folderSpan(folder).let { it.width > 3 && it.height > 3 } }
            SystemClock.sleep(450)
            val size = store.folderSpan(folder)
            assertEquals(size, DesktopItemStore(context).folderSpan(folder))
            screenshot("folder-large.png")
            fun captureMotion(name: String) {
                await("moving folder icons in $name") { onMain {
                    val overlay = descendants(root).filterIsInstance<MobileFolderOverlay>().firstOrNull { it.isShown }
                    overlay != null && descendants(overlay).any { icon ->
                        icon.tag is String && icon.alpha in 0.1f..0.9f &&
                            (kotlin.math.abs(icon.translationX) > 1f || kotlin.math.abs(icon.translationY) > 1f)
                    }
                } }
                val frame = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                val scale = 640f / maxOf(frame.width, frame.height)
                val small = Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
                try {
                    File(evidence, name).outputStream().use { assertTrue(small.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    if (small !== frame) small.recycle()
                    frame.recycle()
                }
            }
            onMainAction { host.openFolderChild(folder, host.selectionViews().getValue(folder)) }
            captureMotion("folder-opening-mid.png")
            SystemClock.sleep(950)
            assertTrue(onMain { descendants(root).any { it is MobileFolderOverlay && it.isShown } })
            screenshot("folder-open.png")
            onMainAction { assertTrue(host.endMobileSelection()) }
            captureMotion("folder-closing-mid.png")
            await("folder closed") { onMain { descendants(root).none { it is MobileFolderOverlay } } }
        }
    }

    @Test fun touchAndMouseDragsPersistOpenAndRemoveReferencesWithoutMovingSources() = preservingDesktop {
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "androiddesktop-drag-${UUID.randomUUID()}").apply { assertTrue(mkdirs()) }
        val touchFile = File(folder, "触摸拖放 Ω.txt").apply { writeText("真实桌面引用：中文 Ω 🐱", Charsets.UTF_8) }
        val mouseFile = File(folder, "mouse-reference.txt").apply { writeText("mouse original", Charsets.UTF_8) }
        try {
            var referenceId = ""
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var panel: TabbedFileManagerPanel
                lateinit var frame: BorderlessDesktopWindow
                scenario.onActivity {
                    activity = it
                    val app = it.javaClass.getDeclaredMethod("fileManagerApp").apply { isAccessible = true }.invoke(it)
                    val add = it.javaClass.declaredMethods.single { method -> method.name == "addWindow" }.apply { isAccessible = true }
                    val args = arrayOfNulls<Any?>(add.parameterCount)
                    args[0] = app; args[1] = DisplayMode.PlaceholderSurface; args[2] = "Desktop native drag verification"; args[3] = true
                    add.invoke(it, *args)
                    val panels = field<Map<Int, TabbedFileManagerPanel>>(it, "fileManagerPanels")
                    panel = panels.values.last()
                    frame = field<Map<Int, View>>(it, "columnViews").getValue(panels.keys.last()) as BorderlessDesktopWindow
                    val workspace = field<FrameLayout>(it, "windowLayer")
                    frame.applyWindowBounds(Rect(0, 0, workspace.width, workspace.height))
                    descendants(panel).filterIsInstance<FileManagerPanel>().single().openLocation(folder.path)
                }
                await("real file row") { onMain { row(panel, touchFile.name) != null && frame.alpha == 1f } }
                val desktop = onMainValue { field<FrameLayout>(activity, "desktopItemLayer") }
                val destination = onMainValue {
                    val origin = IntArray(2).also(desktop::getLocationOnScreen)
                    origin[0] + desktop.paddingLeft + 48f to origin[1] + desktop.paddingTop + 160f
                }
                drag(onMainValue { requireNotNull(row(panel, touchFile.name)) }, destination, mouse = false)
                await("touch reference reaches Rust store") { onMain {
                    desktopStore().load().any { it.filePath == touchFile.canonicalPath }
                } }
                onMainAction {
                    val record = desktopStore().load().single { it.filePath == touchFile.canonicalPath }
                    referenceId = record.id
                    assertEquals(DesktopItemKind.File, record.kind)
                    assertNull(record.parentFolderId)
                    assertTrue(record.x >= 0 && record.y >= 0)
                    desktopStore().rename(record.id, "生产报告")
                }
                await("desktop alias ext-less rename persisted") { onMain {
                    desktopStore().load().single { it.id == referenceId }.title == "生产报告"
                } }
                val mouseDestination = destination.first to destination.second + 180f
                drag(onMainValue { requireNotNull(row(panel, mouseFile.name)) }, mouseDestination, mouse = true)
                await("mouse reference reaches Rust store") { onMain {
                    desktopStore().load().any { it.filePath == mouseFile.canonicalPath }
                } }
                assertEquals("真实桌面引用：中文 Ω 🐱", touchFile.readText(Charsets.UTF_8))
                assertEquals("mouse original", mouseFile.readText(Charsets.UTF_8))
                onMainAction { descendants(frame).first { it.contentDescription == "最小化" }.performClick() }
                await("source minimized after drop") { onMain { frame.visibility != View.VISIBLE } }
                screenshot("native-file-drop.png")
                scenario.recreate()
                scenario.onActivity { activity = it }
                await("reference restored by normal desktop profile") { onMain {
                    val layer = field<FrameLayout>(activity, "desktopItemLayer")
                    val restored = layer.findViewWithTag<View>(referenceId)
                    restored != null && restored.isLaidOut && !layer.isLayoutRequested &&
                        kotlin.math.abs(restored.translationX) < 0.1f && kotlin.math.abs(restored.translationY) < 0.1f &&
                        kotlin.math.abs(restored.scaleX - 1f) < 0.01f
                } }
                screenshot("desktop-file-after-recreate.png")
                val tile = onMainValue { field<FrameLayout>(activity, "desktopItemLayer").findViewWithTag<View>(referenceId) }
                tap(center(tile))
                await("desktop reference opens actual builtin text") { onMain {
                    field<Map<Int, BuiltinMediaPanel>>(activity, "mediaPanels").values.any { editor ->
                        descendants(editor).filterIsInstance<TextInputEditText>().any { it.text.toString().contains("真实桌面引用") }
                    }
                } }
                screenshot("desktop-file-text-open.png")
                onMainAction {
                    val windows = field<Map<Int, View>>(activity, "columnViews")
                    windows.values.forEach { window ->
                        descendants(window).firstOrNull { it.contentDescription == "最小化" }?.performClick()
                    }
                }
                await("editors minimized") { onMain {
                    field<Map<Int, View>>(activity, "columnViews").values.none { it.visibility == View.VISIBLE }
                } }
                onMainAction { assertTrue(tile.performContextClick()) }
                clickAction(activity, "移除桌面引用")
                await("only reference removed") { onMain {
                    desktopStore().load().none { it.id == referenceId }
                } }
                assertEquals("真实桌面引用：中文 Ω 🐱", touchFile.readText(Charsets.UTF_8))
                assertTrue(mouseFile.isFile)
                android.util.Log.i("AndroiddesktopDesktopFilesTest", "DESKTOP_NATIVE_DRAG_OK touch=true mouse=true maximizedSourceRevealed=true originalPaths=true restarted=true builtinText=true removeKeepsSource=true")
            }
        } finally {
            folder.deleteRecursively() // Only this test-created UUID directory is removed.
        }
    }

    @Test fun desktopReferenceResolverUsesDurableRootsAndRejectsCacheAndMissingFiles() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var controller: AndroidFileManagerController
            scenario.onActivity { controller = field<Lazy<AndroidFileManagerController>>(it, "fileManagerControllerDelegate").value }
            val document = File(context.filesDir, "documents/desktop-reference-${UUID.randomUUID()}.txt").apply {
                parentFile!!.mkdirs(); writeText("durable")
            }
            val staged = File(context.cacheDir, "desktop-staged-${UUID.randomUUID()}.txt").apply { writeText("temporary") }
            try {
                assertEquals(document.canonicalPath, resolve(controller, document.path).getOrThrow().path)
                assertTrue(resolve(controller, staged.path).isFailure)
                assertTrue(resolve(controller, File(document.parentFile, "missing-${UUID.randomUUID()}.txt").path).isFailure)
                assertTrue(resolve(controller, document.parentFile!!.path).isFailure)
                android.util.Log.i("AndroiddesktopDesktopFilesTest", "DESKTOP_DURABLE_REFERENCE_OK documents=true cacheRejected=true missingRejected=true directoryRejected=true")
            } finally { document.delete(); staged.delete() }
        }
    }

    @Test fun startupWallpaperAndUpdateEntry() = preservingDesktop {
        val store = DesktopCustomizationStore(context)
        val image = File(context.cacheDir, "start-wallpaper.png")
        val pixels = android.graphics.Bitmap.createBitmap(2560, 2560, android.graphics.Bitmap.Config.ARGB_8888)
        pixels.eraseColor(android.graphics.Color.MAGENTA)
        image.outputStream().use { assertTrue(pixels.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        pixels.recycle()
        val uri = android.net.Uri.fromFile(image).toString()
        store.save(store.load().copy(wallpaperMode = DesktopWallpaperMode.Local, wallpaperActiveUri = uri,
            wallpaperUris = listOf(uri), wallpaperRotationEnabled = false, wallpaperDayNightEnabled = false,
            colorSource = DesktopColorSource.System))
        val started = SystemClock.uptimeMillis()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: MainActivity.DesktopHost
            scenario.onActivity { host = field(it, "desktopHost") }
            await("startup wallpaper") { onMain {
                val view = host.wallpaperHost.getChildAt(0) as android.widget.ImageView
                val wallpaper = view.drawable as? android.graphics.drawable.BitmapDrawable
                wallpaper?.bitmap?.getPixel(0, 0) == android.graphics.Color.MAGENTA && view.alpha == 1f
            } }
            android.util.Log.i("StartupAcceptance", "Wallpaper observed after " + (SystemClock.uptimeMillis() - started) + " ms")
            lateinit var panel: DesktopSettingsPanel
            scenario.onActivity { activity ->
                panel = DesktopSettingsPanel(activity, store, {}, {}, onAddDesktopWidget = {},
                    onShowAppWidgetPicker = {}, shortcutStore = DesktopShortcutStore(activity),
                    onShortcutsChanged = {}, dialogHost = activity, onManageFileApplications = {})
                activity.addContentView(panel, android.widget.FrameLayout.LayoutParams(-1, -1))
                panel.openPage("Updates")
            }
            fun updateRow() = descendants(panel).filterIsInstance<PreferenceRow>().firstOrNull {
                it.contentDescription?.startsWith(panel.context.desktopText("软件更新")) == true
            }
            await("update preference") { onMain { updateRow() != null } }
            onMainAction { assertTrue(requireNotNull(updateRow()).performClick()) }
            await("update options") { onMain {
                descendants(host.hostActivity.window.decorView).any { it is SoftwareUpdateView && it.isShown }
            } }
        }
    }

    @Test fun fileRectangleAndSelectedMenu() = preservingDesktop {
        val root = File(context.filesDir, "documents").canonicalFile
        val directory = File(root, "band-${UUID.randomUUID()}")
        assertTrue(directory.mkdirs())
        val first = File(directory, "01-band.txt")
        val second = File(directory, "02-band.txt")
        try {
            first.writeText("fixture one")
            second.writeText("fixture two")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var panel: FileManagerPanel
                scenario.onActivity {
                    activity = it
                    panel = FileManagerPanel(it, it.widgetOwner.fileManagerController, it, {},
                        { _, _, _ -> fail("框选不应打开文件") }, initialPath = directory.path)
                    it.setContentView(panel)
                }
                fun fileRow(file: File) = onMainValue { requireNotNull(row(panel, file.name)) }
                fun menuVisible(label: String) = descendants(activity.window.decorView).any {
                    it.contentDescription == label && it.isClickable && it.isShown && it.getGlobalVisibleRect(Rect())
                }
                try {
                    await("two file rows") { onMain {
                        listOf(first, second).all { row(panel, it.name)?.getGlobalVisibleRect(Rect()) == true }
                    } }
                    val start = center(fileRow(first))
                    val end = center(fileRow(second))
                    val down = SystemClock.uptimeMillis()
                    inject(down, MotionEvent.ACTION_DOWN, start)
                    for (step in 1..8) {
                        val t = step / 8f
                        inject(down, MotionEvent.ACTION_MOVE, start.first + (end.first - start.first) * t to
                            start.second + (end.second - start.second) * t)
                        SystemClock.sleep(20)
                    }
                    inject(down, MotionEvent.ACTION_UP, end)
                    await("both files selected by rectangle") { onMain {
                        row(panel, first.name)?.isActivated == true && row(panel, second.name)?.isActivated == true
                    } }
                    instrumentation.waitForIdleSync()
                    onMainAction {
                        assertFalse(descendants(panel).any { it is android.widget.CheckBox || it.contentDescription == "复制选中项" })
                    }
                    val selected = center(fileRow(first))
                    val hold = SystemClock.uptimeMillis()
                    inject(hold, MotionEvent.ACTION_DOWN, selected)
                    try {
                        await("selected file group menu") { onMain { KotlinDesignActionMenu.isOpen && menuVisible("发送到，子菜单") } }
                    } finally {
                        inject(hold, MotionEvent.ACTION_UP, selected)
                    }
                    clickAction(activity, "发送到，子菜单", "file-band-menu.png")
                    await("send targets") { onMain {
                        listOf("QQ", "微信", "其他应用…").all(::menuVisible)
                    } }
                } finally {
                    onMainAction {
                        KotlinDesignActionMenu.dismissActive()
                        panel.dispose()
                    }
                }
            }
        } finally {
            check(directory.canonicalFile.parentFile == root)
            for (file in listOf(first, second, directory)) {
                if (file.exists()) {
                    check(file.canonicalFile == file.absoluteFile && file.toPath().startsWith(root.toPath()))
                    check(file.delete())
                }
            }
        }
    }

    @Test fun filePanelRetainsSearchAndOpenActionsWhenResizedBetweenNarrowAndWide() = preservingDesktop {
        val directory = File(context.filesDir, "documents/file-width-${UUID.randomUUID()}").apply { mkdirs() }
        val chosen = File(directory, "报告-中文-Ω.txt").apply { writeText("narrow file action") }
        File(directory, "报告-second.txt").writeText("second")
        File(directory, "other.txt").writeText("other")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var host: FrameLayout
                lateinit var panel: FileManagerPanel
                var opened: File? = null
                scenario.onActivity {
                    activity = it
                    val controller = field<Lazy<AndroidFileManagerController>>(it, "fileManagerControllerDelegate").value
                    host = FrameLayout(it)
                    panel = FileManagerPanel(it, controller, it, {}, { file, _, _ -> opened = file }, initialPath = directory.path)
                    host.addView(panel, FrameLayout.LayoutParams(340, -1))
                    it.setContentView(host)
                }
                fun list() = descendants(panel).filterIsInstance<RecyclerView>().single()
                await("narrow file directory") { onMain { list().adapter!!.itemCount == 3 } }
                val search = onMainValue { descendants(panel).filterIsInstance<TextInputEditText>().single() }
                onMainAction { search.setText("报告") }
                await("narrow search") { onMain { list().adapter!!.itemCount == 2 } }
                onMainAction {
                    val location = descendants(panel).filterIsInstance<MaterialAutoCompleteTextView>().single()
                    assertTrue(location.isShown)
                    assertEquals("应用文档", location.text.toString())
                    val origin = IntArray(2).also(panel::getLocationOnScreen)
                    val searchOrigin = IntArray(2).also(search::getLocationOnScreen)
                    assertTrue(searchOrigin[0] >= origin[0])
                    assertTrue(searchOrigin[0] + search.width <= origin[0] + panel.width)
                    val button = descendants(panel).first { it.contentDescription == "文件操作 ${chosen.name}" }
                    val buttonOrigin = IntArray(2).also(button::getLocationOnScreen)
                    assertTrue(buttonOrigin[0] + button.width <= origin[0] + panel.width)
                    (panel.layoutParams as FrameLayout.LayoutParams).also { it.width = 900; panel.layoutParams = it }
                }
                await("wide file panel") { onMain { panel.width == 900 && descendants(panel).filterIsInstance<MaterialAutoCompleteTextView>().none { it.isShown } } }
                onMainAction {
                    assertEquals("报告", search.text.toString())
                    assertEquals(directory.path, panel.locationPath)
                    assertEquals(2, list().adapter!!.itemCount)
                    (panel.layoutParams as FrameLayout.LayoutParams).also { it.width = 340; panel.layoutParams = it }
                }
                await("narrow panel restored") { onMain { panel.width == 340 && descendants(panel).filterIsInstance<MaterialAutoCompleteTextView>().any { it.isShown } } }
                screenshot("files-narrow.png")
                onMainAction { descendants(panel).first { it.contentDescription == "文件操作 ${chosen.name}" }.performClick() }
                clickAction(activity, "打开", screenshotName = "files-narrow-menu.png")
                await("narrow file action opens actual source") { onMain { opened?.canonicalPath == chosen.canonicalPath } }
                onMainAction { panel.dispose() }
                android.util.Log.i("AndroiddesktopDesktopFilesTest", "DESKTOP_FILE_WIDTH_OK narrow340=true wide900=true searchRetained=true pathRetained=true actionsWithinBounds=true sourceOpened=true")
            }
        } finally { directory.deleteRecursively() }
    }

    private fun resolve(controller: AndroidFileManagerController, path: String): Result<File> {
        val latch = CountDownLatch(1)
        var result: Result<File>? = null
        onMainAction { controller.resolveDesktopReference(path) { result = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return requireNotNull(result)
    }

    @Test fun photoSlideshowAndAppearanceAcrossDesktopModes() = preservingDesktop {
        val prefs = context.getSharedPreferences("desktop-photo-widgets", 0)
        val original = prefs.getString("widgets", null)
        val settings = DesktopCustomizationStore(context)
        val saved = settings.load()
        val images = listOf(android.graphics.Color.RED, android.graphics.Color.BLUE).map { color ->
            val file = File(context.cacheDir, "widget-test-$color.png")
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            android.net.Uri.fromFile(file)
        }
        try {
            prefs.edit().putString("widgets", "[]").apply()
            assertEquals(AppIconShape.Circle, DesktopCustomization.Default.appIconShape)
            assertEquals(8, DesktopCustomization.Default.menuRadiusDp)
            val areas = AppIconShape.entries.map { shape ->
                settings.save(saved.copy(appIconShape = shape, menuRadiusDp = 12))
                val current = settings.load()
                assertEquals(shape, current.appIconShape)
                assertEquals(12, current.menuRadiusDp)
                DesktopAppearance.apply(current)
                val icon = DesktopAppearance.icon(android.graphics.drawable.ColorDrawable(android.graphics.Color.RED))
                val pixels = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
                icon.setBounds(0, 0, 100, 100)
                icon.draw(android.graphics.Canvas(pixels))
                val area = (0 until 10000).count { (pixels.getPixel(it % 100, it / 100) ushr 24) > 0 }
                pixels.recycle()
                area
            }
            assertTrue(areas.zipWithNext().all { it.first < it.second })
            for (mode in listOf(DesktopDisplayMode.Desktop, DesktopDisplayMode.Android)) {
                settings.save(saved.copy(displayMode = mode, desktopCardsEnabled = true))
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    lateinit var layer: FrameLayout
                    scenario.onActivity {
                        layer = it.widgetOwner.desktopWidgetLayer
                        if (mode == DesktopDisplayMode.Desktop) it.widgetOwner.photoWidgets.add(images)
                    }
                    fun photo() = descendants(layer).firstOrNull { it.contentDescription?.startsWith("图片组件") == true }
                    await("restored photo in $mode") { onMain {
                        layer.isShown && photo()?.let { card ->
                            descendants(card).filterIsInstance<android.widget.ImageView>().firstOrNull()?.drawable != null
                        } == true
                    } }
                    onMainAction {
                        val card = requireNotNull(photo())
                        val before = card.contentDescription
                        card.performClick()
                        assertNotEquals(before, card.contentDescription)
                        card.performLongClick()
                    }
                    await("photo actions") { onMain { KotlinDesignActionMenu.isOpen } }
                    onMainAction { KotlinDesignActionMenu.dismissActive() }
                }
            }
        } finally {
            prefs.edit().putString("widgets", original).apply()
            DesktopAppearance.apply(saved)
        }
    }

    private fun desktopStore() = DesktopItemStore(context, DesktopItemStore.PROFILE_DESKTOP)

    private fun preservingDesktop(action: () -> Unit) {
        val settings = DesktopCustomizationStore(context)
        val previous = settings.load()
        val scale = GlobalUiScale.scale(context, DesktopDisplayMode.Desktop)
        val font = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        val prefs = context.getSharedPreferences("${DesktopItemStore.PREFS_NAME}.${DesktopItemStore.PROFILE_DESKTOP}", Context.MODE_PRIVATE)
        val items = prefs.getString(DesktopItemStore.KEY_ITEMS, null)
        val adopted = prefs.contains(DesktopItemStore.KEY_ADOPTED) to prefs.getBoolean(DesktopItemStore.KEY_ADOPTED, false)
        val defaults = File(context.filesDir, "default-file-apps.json")
        val oldDefaults = defaults.takeIf { it.exists() }?.readBytes()
        prefs.edit().putString(DesktopItemStore.KEY_ITEMS, "[]").putBoolean(DesktopItemStore.KEY_ADOPTED, true).commit()
        DesktopItemStore(context, DesktopItemStore.PROFILE_DESKTOP).addFolder("验证文件夹", 800, 400)
        defaults.writeText("{}")
        settings.save(previous.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Freeform,
            windowChromeStyle = DesktopWindowChromeStyle.TitleBar))
        GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
        GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
        try { action() } finally {
            prefs.edit().apply {
                if (items == null) remove(DesktopItemStore.KEY_ITEMS) else putString(DesktopItemStore.KEY_ITEMS, items)
                if (adopted.first) putBoolean(DesktopItemStore.KEY_ADOPTED, adopted.second) else remove(DesktopItemStore.KEY_ADOPTED)
            }.commit()
            if (oldDefaults == null) defaults.delete() else defaults.writeBytes(oldDefaults)
            settings.save(previous)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, scale)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, font)
        }
    }

    private fun drag(source: View, destination: Pair<Float, Float>, mouse: Boolean) {
        val start = center(source)
        val down = SystemClock.uptimeMillis()
        inject(down, MotionEvent.ACTION_DOWN, start, mouse)
        if (!mouse) SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
        for (step in 1..16) {
            val fraction = step / 16f
            inject(down, MotionEvent.ACTION_MOVE,
                start.first + (destination.first - start.first) * fraction to start.second + (destination.second - start.second) * fraction, mouse)
            if (step == 10) screenshot(if (mouse) "mouse-drag-middle.png" else "touch-drag-middle.png")
            SystemClock.sleep(20)
        }
        inject(down, MotionEvent.ACTION_UP, destination, mouse)
        instrumentation.waitForIdleSync()
    }
    private fun inject(down: Long, action: Int, point: Pair<Float, Float>, mouse: Boolean = false) {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER }
        val coordinates = MotionEvent.PointerCoords().apply { x = point.first; y = point.second; pressure = 1f; size = 1f }
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(properties), arrayOf(coordinates), 0,
            if (mouse && action != MotionEvent.ACTION_UP) MotionEvent.BUTTON_PRIMARY else 0,
            1f, 1f, 0, 0, if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }
    private fun tap(point: Pair<Float, Float>) {
        val down = SystemClock.uptimeMillis()
        inject(down, MotionEvent.ACTION_DOWN, point); inject(down, MotionEvent.ACTION_UP, point)
    }
    private fun center(view: View): Pair<Float, Float> = onMainValue {
        val bounds = Rect(); assertTrue(view.getGlobalVisibleRect(bounds))
        bounds.exactCenterX() to bounds.exactCenterY()
    }
    private fun clickAction(activity: MainActivity, text: String, screenshotName: String? = null) {
        var bounds: Rect? = null
        await("visible menu action $text") {
            onMain {
                val view = descendants(activity.window.decorView).firstOrNull { it.contentDescription == text && it.isClickable && it.isShown }
                val visible = Rect()
                var ancestor: View? = view
                var opaque = true
                while (ancestor != null) { if (ancestor.alpha < 0.99f) opaque = false; ancestor = ancestor.parent as? View }
                bounds = view?.takeIf { opaque && it.getGlobalVisibleRect(visible) && visible.height() >= it.height }?.let { visible }
                bounds != null
            }
        }
        if (screenshotName != null) screenshot(screenshotName)
        tap(requireNotNull(bounds).let { it.exactCenterX() to it.exactCenterY() })
    }
    private fun awaitFrame(view: View) {
        val ready = java.util.concurrent.CountDownLatch(1)
        onMainAction {
            if (android.os.Build.VERSION.SDK_INT >= 29 && view.isHardwareAccelerated) {
                view.viewTreeObserver.registerFrameCommitCallback { ready.countDown() }
                view.invalidate()
            } else view.postOnAnimation { view.postOnAnimation { ready.countDown() } }
        }
        assertTrue(ready.await(3, java.util.concurrent.TimeUnit.SECONDS))
    }

    private fun screenshot(name: String) {
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { File(evidence, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { bitmap.recycle() }
    }
    private fun row(panel: View, name: String) = descendants(panel).firstOrNull { it.contentDescription == "文件 $name" }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun await(stage: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) { if (predicate()) return; SystemClock.sleep(40) }
        fail("Timed out: $stage")
    }
    private fun onMainAction(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun onMain(action: () -> Boolean) = onMainValue(action)
    private fun <T> onMainValue(action: () -> T): T {
        var result: T? = null; instrumentation.runOnMainSync { result = action() }; @Suppress("UNCHECKED_CAST") return result as T
    }
    @Suppress("UNCHECKED_CAST") private fun <T> field(owner: Any, name: String): T = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T
}
