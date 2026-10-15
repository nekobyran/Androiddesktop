package io.github.androiddesktop

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eightbitlab.com.blurview.BlurTarget
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DesktopFileItemsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun persistedFileIdentitiesAndProfilesObserveExternalStoreChanges() {
        val profile = "files-test-${UUID.randomUUID()}"
        val otherProfile = "$profile-other"
        val source = File(context.filesDir, "documents/$profile/note#v2?.txt").apply { parentFile!!.mkdirs(); writeText("source untouched Ω") }
        try {
            val store = DesktopItemStore(context, profile)
            val id = store.addFile(source.canonicalPath, "文件引用", null, 20, 30)
            val first = store.load().single()
            assertEquals(DesktopItemKind.File, first.kind)
            assertEquals(source.canonicalPath, first.filePath)
            val second = DesktopItemStore(context, profile)
            second.rename(id, "外部存储实例改名")
            assertEquals("外部存储实例改名", store.load().single().title)
            assertEquals(20, store.load().single().x)
            store.useProfile(otherProfile)
            assertTrue(store.load().isEmpty())
            store.useProfile(profile)
            assertEquals(id, store.load().single().id)
            val app = DesktopApp("测试应用", "io.github.androiddesktop.test.application", "T", "")
            store.addApp(app, null, 120, 30)
            val appId = store.load().single { it.kind == DesktopItemKind.App }.id
            val folder = store.mergeItems(id, appId, "混合文件夹")
            assertEquals(2, DesktopItemStore(context, profile).load().count { it.parentFolderId == folder })
            store.moveToFolder(id, null)
            store.removeItem(id)
            assertTrue(store.load().none { it.id == id })
            assertEquals("source untouched Ω", source.readText())
            assertEquals(R.drawable.ic_desktop_file_description_24, DesktopFileIcons.iconRes(source.path))
            android.util.Log.i("AndroiddesktopDesktopFilesTest", "DESKTOP_FILE_STORE_OK persisted=true externalChanges=true profiles=true mixedFolder=true sourceUntouched=true filenameSymbols=true")
        } finally {
            source.parentFile!!.deleteRecursively()
            clear(profile); clear(otherProfile)
        }
    }

    @Test fun hostOpensFilesInFoldersRenamesLabelsAndKeepsFullGridOnscreen() {
        val profile = "files-host-${UUID.randomUUID()}"
        val directory = File(context.filesDir, "documents/$profile").apply { mkdirs() }
        val source = File(directory, "report.txt").apply { writeText("physical content stays") }
        val store = DesktopItemStore(context, profile)
        val folderId = store.addFolder("文件与应用", 12, 12)
        val app = DesktopApp("测试应用", "io.github.androiddesktop.test.application", "T", "")
        store.addApp(app, folderId, 0, 0)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: DesktopItemHost
                lateinit var layer: FrameLayout
                lateinit var activity: MainActivity
                val opened = mutableListOf<Triple<String, String, Boolean>>()
                scenario.onActivity {
                    activity = it
                    val overlay = FrameLayout(it)
                    val desktop = BlurTarget(it)
                    val wallpaper = BlurTarget(it)
                    layer = FrameLayout(it).apply { setPadding(12, 50, 12, 40) }
                    desktop.addView(wallpaper, FrameLayout.LayoutParams(-1, -1))
                    desktop.addView(layer, FrameLayout.LayoutParams(720, 480))
                    overlay.addView(desktop, FrameLayout.LayoutParams(-1, -1))
                    it.setContentView(overlay)
                    host = DesktopItemHost(it, layer, overlay, desktop, wallpaper, store, { listOf(app) },
                        { key -> app.takeIf { it.instanceKey == key } }, { DefaultAppIconDrawable(it.label, "T", it.packageName) },
                        { _, _ -> }, { path, title, choose -> opened += Triple(path, title, choose) }, it,
                        gridColumns = { 3 }, gridRows = { 3 })
                }
                await("fixture layout") { onMain { layer.width == 720 && layer.height == 480 } }
                onMainAction { host.refresh(animate = false) }
                await("folder layout") { onMain { layer.findViewWithTag<View>(folderId)?.width?.let { it > 0 } == true } }
                onMainAction {
                    val tile = layer.findViewWithTag<View>(folderId)
                    host.acceptFileDrop(source.canonicalPath, "生产报告", tile.x + tile.width / 2f, tile.y + tile.height / 2f)
                }
                val fileId = store.load().single { it.kind == DesktopItemKind.File }.id
                assertEquals(folderId, store.load().single { it.id == fileId }.parentFolderId)
                onMainAction { click(layer.findViewWithTag(folderId)) }
                await("file child visible") { onMain {
                    descendants(activity.window.decorView).any { it.isClickable && it.contentDescription == "生产报告" }
                } }
                onMainAction {
                    descendants(activity.window.decorView).first { it.isClickable && it.contentDescription == "生产报告" }.performClick()
                }
                await("folder file opened") { onMain { opened == listOf(Triple(source.canonicalPath, "生产报告", false)) } }
                onMainAction {
                    // Closing a folder must retain root preview registrations and release detached children.
                    repeat(12) { host.refresh(animate = false) }
                    val icons = host.javaClass.getDeclaredField("folderIconViews").apply { isAccessible = true }.get(host) as Map<*, *>
                    assertEquals(1, icons.size)
                    store.moveToFolder(fileId, null); store.move(fileId, 236, 12)
                    host.refresh(animate = false)
                    DesktopItemStore(context, profile).rename(fileId, "修改后的桌面引用")
                    host.refresh(animate = false)
                    val tile = layer.findViewWithTag<ViewGroup>(fileId)
                    assertEquals("修改后的桌面引用", tile.contentDescription)
                    assertTrue(descendants(tile).filterIsInstance<TextView>().any { it.text.toString() == "修改后的桌面引用" })
                }
                onMainAction {
                    repeat(7) { index ->
                        val file = File(directory, "capacity-$index.txt").apply { writeText("$index") }
                        host.acceptFileDrop(file.path, file.name, layer.paddingLeft + 1f, layer.paddingTop + 1f)
                    }
                    val roots = store.load().filter { it.parentFolderId == null }
                    assertEquals(9, roots.size)
                    val extra = File(directory, "cannot-fit.txt").apply { writeText("retained") }
                    host.acceptFileDrop(extra.path, extra.name, layer.paddingLeft + 1f, layer.paddingTop + 1f)
                    assertEquals(9, store.load().count { it.parentFolderId == null })
                    assertTrue(extra.isFile)
                    store.load().filter { it.parentFolderId == null }.forEach { record ->
                        val tile = layer.findViewWithTag<View>(record.id)
                        val parameters = tile.layoutParams as FrameLayout.LayoutParams
                        assertTrue(record.x >= 0 && record.y >= 0)
                        assertTrue(layer.paddingLeft + record.x + parameters.width <= layer.width - layer.paddingRight)
                        assertTrue(layer.paddingTop + record.y + parameters.height <= layer.height - layer.paddingBottom)
                    }
                }
                await("all grid tiles settle inside the visible desktop") { onMain {
                    store.load().filter { it.parentFolderId == null }.all { record ->
                        val tile = layer.findViewWithTag<View>(record.id)
                        tile.isLaidOut && kotlin.math.abs(tile.translationX) < 0.1f && kotlin.math.abs(tile.translationY) < 0.1f &&
                            tile.x >= layer.paddingLeft && tile.y >= layer.paddingTop &&
                            tile.x + tile.width <= layer.width - layer.paddingRight &&
                            tile.y + tile.height <= layer.height - layer.paddingBottom
                    }
                } }
                assertEquals("physical content stays", source.readText())
                android.util.Log.i("AndroiddesktopDesktopFilesTest", "DESKTOP_FILE_HOST_OK folderFile=true renamedLabel=true previewRegistrationsBounded=true fullGrid=true allVisible=true sourceUntouched=true")
            }
        } finally { directory.deleteRecursively(); clear(profile) }
    }

    private fun clear(profile: String) {
        context.getSharedPreferences("${DesktopItemStore.PREFS_NAME}.$profile", Context.MODE_PRIVATE).edit().clear().commit()
    }
    private fun click(view: View) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, view.width / 2f, view.height / 2f, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun onMainAction(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun onMain(action: () -> Boolean): Boolean {
        var result = false; onMainAction { result = action() }; return result
    }
    private fun await(stage: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) { if (predicate()) return; SystemClock.sleep(40) }
        fail("Timed out: $stage")
    }
}
