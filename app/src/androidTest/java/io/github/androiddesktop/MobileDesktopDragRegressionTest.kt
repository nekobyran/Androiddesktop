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
