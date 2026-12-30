package io.github.androiddesktop

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eightbitlab.com.blurview.BlurTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MobileDesktopDragRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun labelsAndMovableBinShareGrid() {
        check(instrumentation.targetContext.packageName.endsWith(".builtinui"))
        withMigrationWindow { scenario ->
            val prefs = mutableSetOf<String>()
            lateinit var finishPhoneDrag: () -> Unit
            try {
                scenario.onActivity { activity ->
                    val prefix = "grid-check-" + UUID.randomUUID()
                    val isolated = object : ContextWrapper(activity.applicationContext) {
                        override fun getApplicationContext(): Context = this
                        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                            prefs.add(prefix + name)
                            return super.getSharedPreferences(prefix + name, mode)
                        }
                    }
                    val layer = FrameLayout(activity)
                    val store = DesktopItemStore(isolated)
                    val app = DesktopApp("文件管理器", "fixture.desktop.files", "File", "")
                    val id = store.addApp(app, null, 0, 0)
                    var mobile = true
                    val host = DesktopItemHost(
                        activity, layer, layer, BlurTarget(activity), BlurTarget(activity), store,
                        { listOf(app) }, { app }, { ColorDrawable(Color.BLUE) },
                        { _, _ -> }, { _, _, _ -> }, activity,
                        gridColumns = { 6 }, gridRows = { 6 }, mobileDrag = { mobile },
                    )
                    val density = activity.resources.displayMetrics.density
                    fun layout(w: Int, h: Int) {
                        val width = (w * density).toInt()
                        val height = (h * density).toInt()
                        layer.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                        layer.layout(0, 0, width, height)
                    }
                    for ((w, h) in listOf(390 to 468, 760 to 320, 800 to 500)) {
                        mobile = w != 800
                        layout(w, h)
                        host.arrange()
                        host.refresh(animate = false)
                        layout(w, h)
                        val bin = requireNotNull(host.recycleBinAnchor()) as ViewGroup
                        val tile = requireNotNull(host.selectionViews()[id]) as ViewGroup
                        assertEquals(tile.width, bin.width)
                        assertEquals(tile.height, bin.height)
                        assertEquals(tile.getChildAt(0).width, bin.getChildAt(0).width)
                        for (item in listOf(bin, tile)) {
                            val label = item.getChildAt(1) as android.widget.TextView
                            assertTrue(label.bottom <= item.height)
                            assertTrue(label.layout.getLineBottom(label.lineCount - 1) <= label.height)
                            if (w == 390) assertEquals(0, label.layout.getEllipsisCount(label.lineCount - 1))
                        }
                        val down = SystemClock.uptimeMillis()
                        assertTrue(host.selectionViews()[RecycleBinStore.ICON_ID] === bin)
                        val before = store.gridItems().single { it.id == RecycleBinStore.ICON_ID }
                        val pitch = (layer.width - 2 * tile.left) / 6
                        val stride = (layer.height - 2 * tile.top) / 6
                        val dx = 1.22f * pitch
                        val dy = 1.33f * stride
                        send(bin, down, MotionEvent.ACTION_DOWN, 0f, 0f)
                        send(bin, down, MotionEvent.ACTION_MOVE, dx, dy)
                        send(bin, down, MotionEvent.ACTION_UP, dx, dy)
                        val after = DesktopItemStore(isolated).gridItems().single { it.id == before.id }
                        if (mobile) {
                            assertEquals("手机短划不应拖动图标", before, after)
                        } else {
                            assertEquals(before.x + pitch, after.x)
                            assertEquals(before.y + stride, after.y)
                            layout(688, 420)
                            host.onLayerSizeChanged(layer.width, layer.height)
                            host.refresh(animate = false)
                            layout(688, 420)
                            val updated = requireNotNull(host.recycleBinAnchor())
                            val pad = requireNotNull(host.selectionViews()[id]).left
                            assertEquals(pad + 2 * ((layer.width - 2 * pad) / 6), updated.left)
                            assertEquals(pad + (layer.height - 2 * pad) / 6, updated.top)
                        }
                        assertEquals(1, store.load().size)
                    }
                    mobile = true
                    layout(390, 468)
                    host.arrange()
                    host.refresh(animate = false)
                    layout(390, 468)
                    val phoneBin = requireNotNull(host.recycleBinAnchor())
                    val start = store.gridItems().single { it.id == RecycleBinStore.ICON_ID }
                    val stride = (layer.height - 2 * start.y) / 6
                    val down = SystemClock.uptimeMillis()
                    send(phoneBin, down, MotionEvent.ACTION_DOWN, 0f, 0f)
                    finishPhoneDrag = {
                        send(phoneBin, down, MotionEvent.ACTION_MOVE, 0f, stride * 1.3f)
                        send(phoneBin, down, MotionEvent.ACTION_UP, 0f, stride * 1.3f)
                        val moved = DesktopItemStore(isolated).gridItems().single { it.id == start.id }
                        assertEquals(start.x, moved.x)
                        assertEquals(start.y + stride, moved.y)
                    }
                }
                waitForLongPress()
                scenario.onActivity { finishPhoneDrag() }
            } finally {
                prefs.forEach { name ->
                    check(name.startsWith("grid-check-"))
                    instrumentation.targetContext.deleteSharedPreferences(name)
                }
            }
        }
    }

    @Test fun interruptedLandingCancelAndMergePreserveCommittedDesktopState() {
        assumeFalse("This case needs an in-flight landing animation", AppMotion.reducedMotion(instrumentation.targetContext))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var layer: FrameLayout
            var cleanupLayer: FrameLayout? = null
            lateinit var host: DesktopItemHost
            lateinit var store: DesktopItemStore
            lateinit var firstId: String
            lateinit var secondId: String
            val preferenceNames = mutableSetOf<String>()
            val prefix = "mobile-drag-${UUID.randomUUID()}-"
            try {
                scenario.onActivity { activity ->
                    val isolated = object : ContextWrapper(activity.applicationContext) {
                        override fun getApplicationContext(): Context = this
                        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                            val isolatedName = prefix + name
                            preferenceNames += isolatedName
                            return super.getSharedPreferences(isolatedName, mode)
                        }
                    }
                    store = DesktopItemStore(isolated)
                    val apps = listOf(
                        DesktopApp("A", "mobile.drag.fixture.a", "A", ""),
                        DesktopApp("B", "mobile.drag.fixture.b", "B", ""),
                    )
                    firstId = store.addApp(apps[0], null, 0, 0)
                    secondId = store.addApp(apps[1], null, 0, 0)
                    layer = FrameLayout(activity).apply { setPadding(13, 21, 7, 9) }
                    cleanupLayer = layer
                    activity.addContentView(layer, ViewGroup.LayoutParams(600, 600))
                    host = DesktopItemHost(
                        activity, layer, layer, BlurTarget(activity), BlurTarget(activity), store,
                        { apps }, { id -> apps.firstOrNull { it.instanceKey == id } },
                        { ColorDrawable(Color.BLUE) }, { _, _ -> }, { _, _, _ -> }, activity,
                        gridColumns = { 4 }, gridRows = { 4 }, mobileDrag = { true },
                    )
                    host.refresh(animate = false)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { host.arrange() }
                SystemClock.sleep(350)

                lateinit var source: View
                var originalY = 0
                var pitchY = 0f
                scenario.onActivity {
                    source = requireNotNull(host.selectionViews()[firstId])
                    originalY = store.load().first { it.id == firstId }.y
                    val gridPadding = (12 * it.resources.displayMetrics.density).toInt()
                    pitchY = ((layer.height - layer.paddingTop - layer.paddingBottom - gridPadding * 2) / 4).toFloat()
                }

                // A canceled drag must leave the saved cell untouched, including with layer padding.
                val canceled = SystemClock.uptimeMillis()
                scenario.onActivity { send(source, canceled, MotionEvent.ACTION_DOWN, 0f, 0f) }
                waitForLongPress()
                scenario.onActivity {
                    send(source, canceled, MotionEvent.ACTION_MOVE, 0f, pitchY * 1.6f)
                    send(source, canceled, MotionEvent.ACTION_CANCEL, 0f, pitchY * 1.6f)
                    assertEquals(originalY, store.load().first { it.id == firstId }.y)
                }
                SystemClock.sleep(550)
                scenario.onActivity {
                    assertEquals((originalY + layer.paddingTop).toFloat(), source.y, 1f)
                }

                // Grab the first landing before it advances a frame. It must stay under the finger
                // while the next long press is pending, then return to that saved cell on cancel.
                val firstDrop = SystemClock.uptimeMillis()
                scenario.onActivity { send(source, firstDrop, MotionEvent.ACTION_DOWN, 0f, 0f) }
                waitForLongPress()
                var landedY = 0
                var grabbedY = 0f
                var secondDown = 0L
                scenario.onActivity {
                    send(source, firstDrop, MotionEvent.ACTION_MOVE, 0f, pitchY * 1.6f)
                    send(source, firstDrop, MotionEvent.ACTION_UP, 0f, pitchY * 1.6f)
                    landedY = store.load().first { it.id == firstId }.y
                    assertNotEquals(originalY, landedY)
                    grabbedY = source.y
                    assertTrue(kotlin.math.abs(grabbedY - (landedY + layer.paddingTop)) > 4f)
                    secondDown = SystemClock.uptimeMillis()
                    send(source, secondDown, MotionEvent.ACTION_DOWN, 0f, 0f)
                    assertEquals(grabbedY, source.y, 1f)
                }
                waitForLongPress()
                scenario.onActivity {
                    assertEquals(grabbedY, source.y, 1f)
                    send(source, secondDown, MotionEvent.ACTION_MOVE, pitchY, 0f)
                    send(source, secondDown, MotionEvent.ACTION_CANCEL, pitchY, 0f)
                    assertEquals(landedY, store.load().first { it.id == firstId }.y)
                }
                SystemClock.sleep(550)
                scenario.onActivity { assertEquals((landedY + layer.paddingTop).toFloat(), source.y, 1f) }

                // An accepted merge is already durable when UP returns; a new gesture cannot
                // cancel it or let an older animation commit into a later desktop state.
                val mergeDown = SystemClock.uptimeMillis()
                scenario.onActivity { send(source, mergeDown, MotionEvent.ACTION_DOWN, 0f, 0f) }
                waitForLongPress()
                scenario.onActivity {
                    val target = requireNotNull(host.selectionViews()[secondId])
                    val dx = target.x - source.x
                    val dy = target.y - source.y
                    send(source, mergeDown, MotionEvent.ACTION_MOVE, dx, dy)
                    send(source, mergeDown, MotionEvent.ACTION_UP, dx, dy)
                    val records = store.load()
                    val folder = records.single { it.kind == DesktopItemKind.Folder }
                    assertEquals(folder.id, records.first { it.id == firstId }.parentFolderId)
                    assertEquals(folder.id, records.first { it.id == secondId }.parentFolderId)
                    val folderView = requireNotNull(host.selectionViews()[folder.id])
                    val nextDown = SystemClock.uptimeMillis()
                    send(folderView, nextDown, MotionEvent.ACTION_DOWN, 0f, 0f)
                    send(folderView, nextDown, MotionEvent.ACTION_CANCEL, 0f, 0f)
                }
                SystemClock.sleep(300)
                scenario.onActivity {
                    val records = store.load()
                    val folder = records.single { it.kind == DesktopItemKind.Folder }
                    assertEquals(setOf(firstId, secondId), records.filter { it.parentFolderId == folder.id }.map { it.id }.toSet())
                }
            } finally {
                scenario.onActivity { activity ->
                    cleanupLayer?.let { (it.parent as? ViewGroup)?.removeView(it) }
                    preferenceNames.forEach { activity.deleteSharedPreferences(it) }
                }
            }
        }
    }

    private fun waitForLongPress() = SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)

    private fun send(view: View, down: Long, action: Int, dx: Float, dy: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 20f + dx, 20f + dy, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }
}
