package io.github.androiddesktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eightbitlab.com.blurview.BlurTarget
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class DesktopSelectionAndDropTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun mobileGridReservesEveryCellOfLargeFolder() {
        val folder = MobilePlacement("folder", 1, 1, FolderSpan(4, 4))
        val icon = MobilePlacement("icon", 0, 0, FolderSpan())
        val packed = requireNotNull(packMobileGrid(5, 5, listOf(icon, folder)))
        assertEquals(setOf(icon, folder), packed.toSet())
        val expected = (1..4).flatMap { row -> (1..4).map { col -> col to row } }
        val cells = packed.single { it.id == folder.id }.cells().toList()
        assertEquals(16, cells.size)
        assertEquals(expected.toSet(), cells.toSet())
    }

    @Test fun mobileGridGivesMovedIconPriorityWithoutDisplacingUnrelatedIcons() {
        val displaced = MobilePlacement("displaced", 0, 0, FolderSpan())
        val stationary = MobilePlacement("stationary", 1, 0, FolderSpan())
        val moved = MobilePlacement("moved", 0, 0, FolderSpan())
        val packed = requireNotNull(packMobileGrid(3, 1, listOf(displaced, stationary, moved), moved.id))
        assertEquals(moved, packed.single { it.id == moved.id })
        assertEquals(stationary, packed.single { it.id == stationary.id })
        assertEquals(displaced.copy(col = 2), packed.single { it.id == displaced.id })
    }

    @Test fun mobileGridPrioritizesExpandedFolderOverRecycleBinAndIcon() {
        val folder = MobilePlacement("folder", 0, 0, FolderSpan())
        val bin = MobilePlacement(RecycleBinStore.ICON_ID, 1, 0, FolderSpan())
        val icon = MobilePlacement("icon", 2, 0, FolderSpan())
        val stationary = MobilePlacement("stationary", 5, 5, FolderSpan())
        val expanded = folder.copy(span = FolderSpan(4, 4))
        val items = listOf(bin, icon, stationary, expanded)
        val packed = requireNotNull(packMobileGrid(6, 6, items, priority = folder.id))
        assertEquals(expanded, packed.single { it.id == folder.id })
        assertEquals(stationary, packed.single { it.id == stationary.id })
        for (original in listOf(bin, icon)) {
            val moved = packed.single { it.id == original.id }
            assertEquals(original.span, moved.span)
            assertTrue(moved.col in 0..5 && moved.row in 0..5)
            assertTrue(moved.col >= 4 || moved.row >= 4)
        }
        assertEquals(19, packed.flatMap { it.cells().toList() }.toSet().size)
    }

    @Test fun mobileGridAcceptsExactFitAndRejectsOneExtraIcon() {
        val folder = MobilePlacement("folder", 0, 0, FolderSpan(2, 2))
        val icons = List(2) { row -> MobilePlacement("icon$row", 2, row, FolderSpan()) }
        val full = icons + folder
        val packed = requireNotNull(packMobileGrid(3, 2, full))
        assertEquals(full.toSet(), packed.toSet())
        assertEquals(6, packed.flatMap { it.cells().toList() }.toSet().size)
        val extra = MobilePlacement("extra", 0, 0, FolderSpan())
        assertNull(packMobileGrid(3, 2, full + extra, extra.id))
    }

    @Test fun mobileGridRejectsRectanglesThatCannotFitDespiteEnoughArea() {
        val folder = MobilePlacement("folder", 0, 0, FolderSpan(2, 2))
        val other = MobilePlacement("other", 1, 1, FolderSpan(2, 2))
        assertNull(packMobileGrid(3, 3, listOf(folder, other)))
        assertNull(packMobileGrid(3, 3, listOf(folder.copy(span = FolderSpan(4, 1)))))
    }

    @Test fun folderDragDestinationsAndMobileResize() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val prefix = "folder-" + UUID.randomUUID()
                val isolated = object : ContextWrapper(activity.applicationContext) {
                    override fun getApplicationContext(): Context = this
                    override fun getSharedPreferences(name: String, mode: Int) =
                        super.getSharedPreferences(prefix + name, mode)
                }
                val layer = FrameLayout(activity)
                val overlay = FrameLayout(activity)
                fun layout(view: View) {
                    val spec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
                    view.measure(spec, spec)
                    view.layout(0, 0, 1080, 1080)
                }
                layout(layer)
                layout(overlay)
                val store = DesktopItemStore(isolated, DesktopItemStore.PROFILE_DESKTOP)
                val app = DesktopApp("目标", "fixture.target", "A", "")
                var opened = ""
                val host = DesktopItemHost(activity, layer, overlay, BlurTarget(activity), BlurTarget(activity), store,
                    { listOf(app) }, { app }, { ColorDrawable(Color.BLUE) }, { _, _ -> }, { _, _, _ -> }, activity,
                    launchFileWithApp = { path, _, pkg -> opened = "$pkg/$path" },
                    mobileDrag = { store.profile == DesktopItemStore.PROFILE_MOBILE })
                val folder = store.addFolder("分类", 0, 0)
                val child = store.addApp(app, folder, 0, 0)
                val other = store.addApp(DesktopApp("其他", "fixture.second", "B", ""), null, 200, 0)
                val file = store.addFile(File(activity.filesDir, "a.txt").apply { writeText("test") }.absolutePath, "a.txt", null, 400, 0)
                val file2 = store.addFile(File(activity.filesDir, "b.txt").apply { writeText("test") }.absolutePath, "b.txt", null, 600, 0)
                val file3 = store.addFile("/test/c.txt", "c.txt", null, 800, 0)
                val file4 = store.addFile("/test/d.txt", "d.txt", null, 0, 200)
                host.arrange()
                host.refresh(false)
                layout(layer)
                fun onto(from: String, to: String) {
                    val v = host.selectionViews().getValue(to)
                    assertTrue(host.dropShortcut(from, v.x + v.width / 2f, v.y + v.height / 2f))
                    layout(layer)
                }
                onto(file, other)
                assertEquals("fixture.second/${activity.filesDir}/a.txt", opened)
                fun savedDesktop() = DesktopItemStore(isolated, DesktopItemStore.PROFILE_DESKTOP).load()
                fun assertMerged(first: String, second: String) {
                    val records = savedDesktop()
                    val parent = records.single { it.id == first }.parentFolderId
                    assertNotNull(parent)
                    assertNotEquals(folder, parent)
                    assertTrue(records.any { it.id == parent && it.kind == DesktopItemKind.Folder && it.parentFolderId == null })
                    assertEquals(setOf(first, second), records.filter { it.parentFolderId == parent }.map { it.id }.toSet())
                }
                assertTrue(host.dropShortcut(file, 0f, 0f, folder))
                assertEquals(folder, savedDesktop().single { it.id == file }.parentFolderId)
                onto(child, other)
                assertMerged(child, other)
                onto(file, file2)
                assertMerged(file, file2)
                onto(file3, file4)
                assertMerged(file3, file4)
                assertTrue(host.switchProfile(DesktopItemStore.PROFILE_MOBILE))
                val big = store.addFolder("大文件夹", 0, 0)
                store.resizeFolder(big, FolderSpan(4, 4))
                val one = store.addFile(File(activity.filesDir, "1.txt").apply { writeText("test") }.absolutePath, "一", big, 0, 0)
                val two = store.addFile(File(activity.filesDir, "2.txt").apply { writeText("test") }.absolutePath, "二", big, 0, 0)
                store.reorderChild(two, one)
                assertEquals(listOf(two, one), store.load().filter { it.parentFolderId == big }.map { it.id })
                host.refresh(false)
                layout(layer)
                val view = host.selectionViews().getValue(big)
                assertTrue(view.width > 540 && view.height > 540)
                val rect = android.graphics.Rect(view.left, view.top, view.right, view.bottom)
                for (item in host.selectionViews().values) if (item !== view) {
                    assertFalse(rect.intersects(item.left, item.top, item.right, item.bottom))
                }
                assertTrue(host.beginMobileSelection())
                layout(overlay)
                for (label in listOf("卡片", "布局", "壁纸与个性化", "桌面设置")) assertTrue(label, findText(overlay, label))
                assertTrue(host.endMobileSelection())
            }
        }
    }

    @Test fun emptyDesktopLongDragSelectsAndPreservesContextAndClick() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var desktop: FrameLayout
            var selected: Set<String> = emptySet()
            var contextClicks = 0
            var clicks = 0
            scenario.onActivity { activity ->
                desktop = FrameLayout(activity).apply {
                    setOnContextClickListener { contextClicks++; true }
                    setOnClickListener { clicks++ }
                    addView(View(activity), FrameLayout.LayoutParams(100, 100).apply { leftMargin = 100; topMargin = 100 })
                    addView(View(activity), FrameLayout.LayoutParams(80, 80).apply { leftMargin = 225; topMargin = 225 })
                }
                activity.addContentView(desktop, ViewGroup.LayoutParams(500, 500))
                val item = desktop.getChildAt(0)
                DesktopSelectionController(desktop, { mapOf("one" to item, "two" to desktop.getChildAt(1)) }, { true }) { selected = it }.apply {
                    onEmptyLongPress = { _, _ -> contextClicks++ }
                    install(); install()
                }
            }
            instrumentation.waitForIdleSync()
            val down = SystemClock.uptimeMillis()
            scenario.onActivity { send(it = desktop, down = down, action = MotionEvent.ACTION_DOWN, x = 20f, y = 20f) }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
            scenario.onActivity {
                send(desktop, down, MotionEvent.ACTION_MOVE, 240f, 240f)
                send(desktop, down, MotionEvent.ACTION_UP, 240f, 240f)
                assertEquals(setOf("one", "two"), selected)
                assertEquals(0, contextClicks)
                assertTrue(desktop.performContextClick())
                assertEquals(1, contextClicks)
                val tap = SystemClock.uptimeMillis()
                send(desktop, tap, MotionEvent.ACTION_DOWN, 20f, 20f)
                send(desktop, tap, MotionEvent.ACTION_UP, 20f, 20f)
                assertTrue(selected.isEmpty())
                assertEquals(1, clicks)
                (desktop.parent as ViewGroup).removeView(desktop)
            }
        }
    }

    @Test fun desktopMovesOpensAndFilesWithoutMerging() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var isolated: Context
            lateinit var host: DesktopItemHost
            lateinit var store: DesktopItemStore
            lateinit var layer: FrameLayout
            lateinit var first: String
            lateinit var second: String
            lateinit var file: String
            lateinit var folder: String
            var opened: Pair<String, String>? = null
            val prefix = "drop-" + UUID.randomUUID()
            val prefs = mutableSetOf<String>()
            scenario.onActivity { activity ->
                isolated = object : ContextWrapper(activity.applicationContext) {
                    override fun getApplicationContext(): Context = this
                    override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                        prefs += prefix + name
                        return super.getSharedPreferences(prefix + name, mode)
                    }
                }
                store = DesktopItemStore(isolated)
                val apps = listOf(DesktopApp("A", "test.first", "A", ""), DesktopApp("B", "test.second", "B", ""))
                layer = FrameLayout(activity)
                activity.addContentView(layer, ViewGroup.LayoutParams(900, 600))
                host = DesktopItemHost(activity, layer, layer, BlurTarget(activity), BlurTarget(activity), store,
                    { apps }, { id -> apps.find { it.instanceKey == id } }, { ColorDrawable(Color.BLUE) },
                    { _, _ -> }, { _, _, _ -> }, activity, gridColumns = { 4 }, gridRows = { 4 },
                    launchFileWithApp = { path, _, pkg -> opened = path to pkg })
                host.switchProfile(DesktopItemStore.PROFILE_DESKTOP)
                first = store.addApp(apps[0], null, 0, 0)
                second = store.addApp(apps[1], null, 0, 0)
                file = store.addFile("/test/sample.txt", "sample.txt", null, 0, 0)
                folder = store.addFolder("Folder", 0, 0)
                host.refresh(animate = false)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { host.arrange() }
            SystemClock.sleep(400)
            fun record(id: String) = store.load().first { it.id == id }
            fun drag(id: String, to: String, offsetX: Float = 0f) {
                val source = host.selectionViews().getValue(id)
                val target = host.selectionViews().getValue(to)
                val down = SystemClock.uptimeMillis()
                val dx = target.x - source.x + offsetX
                val dy = target.y - source.y
                send(source, down, MotionEvent.ACTION_DOWN, 0f, 0f)
                send(source, down, MotionEvent.ACTION_MOVE, dx, dy)
                assertFalse(host.javaClass.getDeclaredField("dragBlur").apply { isAccessible = true }.getBoolean(host))
                send(source, down, MotionEvent.ACTION_UP, dx, dy)
            }
            scenario.onActivity {
                val source = record(first)
                val target = record(second)
                val view = host.selectionViews().getValue(second)
                assertTrue(view.width > view.height)
                // 落点在目标格内、中心正方形外，向桌面内侧偏移以避免边界裁剪。
                val offset = (view.width + view.height) / 4f
                drag(first, second, if (view.x + view.width / 2f < layer.width / 2f) offset else -offset)
                assertEquals(source.x to source.y, record(first).let { it.x to it.y })
                assertEquals(target.x to target.y, record(second).let { it.x to it.y })
            }
            SystemClock.sleep(350)
            scenario.onActivity {
                val original = record(first)
                val before = record(second)
                drag(first, second)
                assertEquals(before.x to before.y, record(first).let { it.x to it.y })
                assertEquals(original.x to original.y, record(second).let { it.x to it.y })
                assertEquals(1, store.load().count { it.kind == DesktopItemKind.Folder })
            }
            SystemClock.sleep(350)
            scenario.onActivity {
                val app = host.selectionViews().getValue(second)
                assertTrue(host.dropShortcut(file, app.x + app.width / 2f, app.y + app.height / 2f))
                assertEquals("/test/sample.txt" to "test.second", opened)
                assertNull(record(file).parentFolderId)
                drag(first, folder)
            }
            SystemClock.sleep(400)
            scenario.onActivity { activity ->
                assertEquals(folder, record(first).parentFolderId)
                val view = host.selectionViews().getValue(folder)
                assertTrue(host.dropShortcut(file, view.x + view.width / 2f, view.y + view.height / 2f))
                assertEquals(folder, record(file).parentFolderId)
                val saved = DesktopItemStore(isolated, DesktopItemStore.PROFILE_DESKTOP).load()
                assertEquals(folder, saved.single { it.id == file }.parentFolderId)
                assertEquals(1, saved.count { it.kind == DesktopItemKind.File })
                (layer.parent as ViewGroup).removeView(layer)
                prefs.forEach { activity.deleteSharedPreferences(it) }
            }
        }
    }

    @Test fun desktopProfileStartsEmptyAndMobileLongPressShowsActions() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: DesktopItemHost
            lateinit var layer: FrameLayout
            lateinit var store: DesktopItemStore
            lateinit var app: DesktopApp
            val prefix = "test-${UUID.randomUUID()}-"
            val names = mutableSetOf<String>()
            scenario.onActivity { activity ->
                val isolated = object : ContextWrapper(activity.applicationContext) {
                    override fun getApplicationContext(): Context = this
                    override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                        names += prefix + name
                        return super.getSharedPreferences(prefix + name, mode)
                    }
                }
                store = DesktopItemStore(isolated)
                app = DesktopApp("测试应用", activity.packageName, "T", "")
                store.addApp(app, null, 12, 12)
                layer = FrameLayout(activity)
                activity.addContentView(layer, ViewGroup.LayoutParams(600, 600))
                host = DesktopItemHost(activity, layer, layer, BlurTarget(activity), BlurTarget(activity), store,
                    { listOf(app) }, { app }, { ColorDrawable(Color.BLUE) }, { _, _ -> }, { _, _, _ -> }, activity)
                assertTrue(host.switchProfile(DesktopItemStore.PROFILE_DESKTOP))
                assertTrue(store.load().isEmpty())
                store.addFile(File(activity.filesDir, "test-file").path, "test-file", null, 12, 12)
                assertTrue(host.switchProfile(DesktopItemStore.PROFILE_MOBILE))
                assertEquals(app.packageName, store.load().single().packageName)
                assertTrue(host.switchProfile(DesktopItemStore.PROFILE_DESKTOP))
                assertEquals("test-file", store.load().single().title)
                assertTrue(host.switchProfile(DesktopItemStore.PROFILE_MOBILE))
            }
            instrumentation.waitForIdleSync()
            val down = SystemClock.uptimeMillis()
            scenario.onActivity { send(layer.getChildAt(0), down, MotionEvent.ACTION_DOWN, 20f, 20f) }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
            scenario.onActivity { activity ->
                send(layer.getChildAt(0), down, MotionEvent.ACTION_UP, 20f, 20f)
                val root = activity.window.decorView as ViewGroup
                assertTrue(findText(root, "应用信息"))
                assertTrue(findText(root, "卸载"))
                assertTrue(findText(root, activity.getString(R.string.desktop_item_remove)))
                (layer.parent as ViewGroup).removeView(layer)
                names.forEach { activity.deleteSharedPreferences(it) }
            }
        }
    }

    @Test fun fileDropReachesControlledPackageOnCoreDisplayAndReadsGrant() {
        val context = instrumentation.targetContext
        val core = PrivilegedCoreClient(context)
        val created = core.createTrustedDisplay(800, 600, 160, 60)
        assertTrue(created.response, created.success)
        val displayId = requireNotNull(created.info).displayId
        val testPackage = instrumentation.context.packageName
        val received = CountDownLatch(1)
        val secondReceived = CountDownLatch(1)
        val receiveCount = AtomicInteger()
        val result = AtomicReference<Intent>()
        val secondDelivery = AtomicReference<Intent>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (receiveCount.getAndIncrement() == 0) {
                    result.set(intent); received.countDown()
                } else {
                    secondDelivery.set(intent); secondReceived.countDown()
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver,
            IntentFilter(DropReceiveFixtureActivity.ACTION_RESULT), ContextCompat.RECEIVER_EXPORTED)
        val directory = File(context.cacheDir, "file_manager_open/${UUID.randomUUID()}").apply { mkdirs() }
        val file = File(directory, "test.txt").apply { writeText("controlled drop payload") }
        try {
            RemoteDesktopTestActivity.launch().use { scenario ->
                lateinit var controller: DesktopFileDropController
                scenario.onActivity { controller = DesktopFileDropController(it) }
                try {
                    val currentUserId = android.os.Process.myUid() / 100_000
                    val deniedLatch = CountDownLatch(1)
                    val deniedResult = AtomicReference<Result<android.net.Uri>>()
                    scenario.onActivity {
                        controller.openInPackage(1, file, file.name, testPackage, displayId, currentUserId + 1) {
                            deniedResult.set(it); deniedLatch.countDown()
                        }
                    }
                    assertTrue(deniedLatch.await(15, TimeUnit.SECONDS))
                    assertEquals("该分身窗口尚不能接收文件", deniedResult.get().exceptionOrNull()?.message)
                    assertEquals(1L, received.count)
                    val source = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val request = DesktopDocumentRequest(source, file.name, "application/x-neko-document-test", testPackage,
                        android.content.ComponentName(testPackage, "io.github.androiddesktop.ControlledDocumentViewer"))
                    val issued = mutableListOf<android.net.Uri>()
                    controller.grantObserver = { issued.add(it) }
                    val launch = controller.launchDocument(1, request, displayId, currentUserId)
                    assertTrue(launch.response, launch.success)
                    val uri = issued.single()
                    assertTrue("Test receiver did not receive the file on the core display", received.await(15, TimeUnit.SECONDS))
                    val delivered = requireNotNull(result.get())
                    assertEquals(Intent.ACTION_VIEW, delivered.getStringExtra("action"))
                    assertNull(delivered.getStringExtra("error"))
                    assertEquals(displayId, delivered.getIntExtra("displayId", -1))
                    assertEquals("content", delivered.getStringExtra("scheme"))
                    assertEquals("controlled drop payload", delivered.getStringExtra("content"))
                    assertEquals("controlled drop payload", file.readText())
                    assertTrue(controller.launchDocument(1, request, displayId, currentUserId).success)
                    assertEquals(listOf(uri), issued)
                    val uid = context.packageManager.getPackageUid(testPackage, 0)
                    assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                        context.checkUriPermission(uri, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    val secondDone = CountDownLatch(1)
                    val secondResult = AtomicReference<Result<android.net.Uri>>()
                    scenario.onMain {
                        controller.openInPackage(3, request.copy(mimeType = "text/plain", component = null), displayId, currentUserId) {
                            secondResult.set(it); secondDone.countDown()
                        }
                    }
                    assertTrue(secondDone.await(15, TimeUnit.SECONDS))
                    val secondUri = secondResult.get().getOrThrow()
                    assertTrue(secondReceived.await(15, TimeUnit.SECONDS))
                    assertNull(secondDelivery.get().getStringExtra("error"))
                    assertEquals(Intent.ACTION_SEND, secondDelivery.get().getStringExtra("action"))
                    assertEquals(displayId, secondDelivery.get().getIntExtra("displayId", -1))
                    assertEquals("controlled drop payload", secondDelivery.get().getStringExtra("content"))
                    assertNotEquals(uri, secondUri)
                    file.writeText("updated source")
                    assertEquals("updated source", context.contentResolver.openInputStream(secondUri)!!.bufferedReader().use { it.readText() })
                    scenario.onMain { controller.releaseWindow(1) }
                    assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
                        context.checkUriPermission(uri, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    assertTrue(runCatching { context.contentResolver.openInputStream(uri) }.isFailure)
                    assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                        context.checkUriPermission(secondUri, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                        context.checkUriPermission(source, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    scenario.onMain { controller.releaseWindow(3) }
                    assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
                        context.checkUriPermission(secondUri, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
                        context.checkUriPermission(source, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    val failed = CountDownLatch(1)
                    val failure = AtomicReference<Result<android.net.Uri>>()
                    val failedUri = AtomicReference<android.net.Uri>()
                    scenario.onMain {
                        controller.grantObserver = { failedUri.set(it) }
                        controller.openInPackage(2, file, file.name, testPackage, Int.MAX_VALUE, currentUserId) {
                            failure.set(it); failed.countDown()
                        }
                    }
                    assertTrue(failed.await(15, TimeUnit.SECONDS))
                    assertTrue(failure.get().isFailure)
                    assertNotNull(failedUri.get())
                    assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
                        context.checkUriPermission(failedUri.get(), -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } finally {
                    controller.dispose()
                }
            }
        } finally {
            context.unregisterReceiver(receiver)
            file.delete()
            directory.delete()
            val released = core.releaseTrustedDisplay(displayId)
            assertTrue(released.response, released.success)
        }
    }

    private fun send(it: View, down: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        it.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun findText(view: View, text: String): Boolean {
        if (view is TextView && view.text.toString() == text) return true
        return view is ViewGroup && (0 until view.childCount).any { findText(view.getChildAt(it), text) }
    }
}
