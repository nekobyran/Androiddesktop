package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NiriTileDragTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return requireNotNull(result).getOrThrow()
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12000
        while (SystemClock.uptimeMillis() < deadline) {
            if (main(condition)) return
            SystemClock.sleep(30)
        }
        fail(label)
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).run {
        isAccessible = true
        get(owner)
    }

    @Test
    fun handleDragAndDrop() {
        val store = DesktopCustomizationStore(context)
        val previous = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(previous.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules,
                windowChromeStyle = DesktopWindowChromeStyle.Handle, columnLayout = NiriColumnLayout(),
                tiledDrag = NiriDragStyle(), tabStyle = NiriTabStyle()))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = field(it, "desktopHost") as MainActivity.DesktopHost
                    host.openSettingsPage("Window", "插入提示")
                }
                await("settings controls") {
                    val settings = host.settingsPanels.values.firstOrNull() ?: return@await false
                    val hits = ArrayList<View>()
                    settings.findViewsWithText(hits, settings.context.desktopText("插入提示"), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    hits.filterIsInstance<SettingsSwitch>().singleOrNull()?.getGlobalVisibleRect(Rect()) == true
                }
                val source = 91002
                val first = main { host.niriManager.snapshot().focusedWindowId }
                val manager = host.niriManager
                val layer = host.windowLayer
                val spaces = host.windowManagementState.spaces
                val frame = main {
                    val settings = host.settingsPanels.getValue(first)
                    val hits = ArrayList<View>()
                    settings.findViewsWithText(hits, settings.context.desktopText("插入提示"), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    val toggle = hits.filterIsInstance<SettingsSwitch>().single()
                    toggle.performClick()
                    assertFalse(store.load().tiledDrag.hint)
                    toggle.performClick()
                    assertEquals(NiriDragStyle(), store.load().tiledDrag)
                    manager.setColumnWidth(NiriColumnWidth.Half)
                    val app = DesktopApp("Notes", "test.notes", "N", "Drag test")
                    host.windowApps[source] = app
                    val view = host.createManagedWindow(source, TextView(host.hostActivity).apply {
                        text = "Notes"
                        gravity = android.view.Gravity.CENTER
                        textSize = 22f
                        setTextColor(Material3Tokens.OnSurface)
                        setBackgroundColor(Material3Tokens.SurfaceContainer)
                    })
                    host.attachManagedWindow(source, view, Rect(200, 0, 900, 500))
                    val state = manager.addWindow(source, app, view.currentBounds(), false, width = NiriColumnWidth.Half)
                    host.applyWorkspaceState(state, animateLayout = false)
                    view
                }
                val handle = main {
                    val hits = ArrayList<View>()
                    frame.findViewsWithText(hits, frame.context.desktopText("窗口标题与操作菜单"),
                        View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    hits.firstOrNull() ?: field(frame, "handle") as View
                }
                val origin = IntArray(2)
                var down = 0L
                var startX = 0f
                var startY = 0f
                fun send(action: Int, x: Float, y: Float) {
                    val at = IntArray(2).also(handle::getLocationOnScreen)
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        x + origin[0], y + origin[1], 0)
                    event.offsetLocation(-at[0].toFloat(), -at[1].toFloat())
                    try { assertTrue(handle.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                fun press() {
                    layer.getLocationOnScreen(origin)
                    val at = IntArray(2).also(handle::getLocationOnScreen)
                    down = SystemClock.uptimeMillis()
                    startX = at[0] - origin[0] + handle.width / 2f
                    startY = at[1] - origin[1] + handle.height / 2f
                    send(MotionEvent.ACTION_DOWN, startX, startY)
                }
                await("two tiled columns") { handle.isShown && handle.width > 0 && frame.x > layer.width / 3 }
                val original = main { manager.snapshot() }
                val density = frame.resources.displayMetrics.density
                val x = layer.width / 4f
                val y = original.gap + 5f
                main {
                    press()
                    send(MotionEvent.ACTION_MOVE, startX - 128f * density, startY)
                    assertEquals(-128f * density / 6f, frame.translationX, 0.05f)
                    assertEquals(original, manager.snapshot())
                    send(MotionEvent.ACTION_MOVE, x, y)
                }
                await("drag and hint") { frame.alpha == 0.75f && host.tileDrag.active }
                val snap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                context.openFileOutput("drag182.png", Context.MODE_PRIVATE).use {
                    assertTrue(snap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                main {
                    assertEquals(original, manager.snapshot())
                    send(MotionEvent.ACTION_CANCEL, x, y)
                    assertFalse(host.tileDrag.active)
                    assertEquals(original, manager.snapshot())
                    assertEquals(1f, frame.alpha, 0f)
                }
                await("returned to original column") { frame.translationX == 0f && frame.x > layer.width / 3 }
                main {
                    press()
                    send(MotionEvent.ACTION_MOVE, 1f, y)
                }
                await("edge scroll after delay") {
                    val grab = field(host.tileDrag, "grab") ?: return@await false
                    (field(grab, "offset") as Float) < 0f
                }
                main {
                    host.hostActivity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
                    assertFalse(host.tileDrag.active)
                    assertEquals(original, manager.snapshot())
                }
                await("escape restores frame") { frame.translationX == 0f && frame.x > layer.width / 3 }
                main {
                    val target = original.windows.single { it.windowId == first }
                    spaces.tabs[spaces.current to target.columnId] = first
                    host.applyWorkspaceState(manager.snapshot(), animateLayout = false)
                    press()
                    send(MotionEvent.ACTION_MOVE, x, y)
                }
                await("hold at tab target") { host.tileDrag.active && frame.alpha == 0.75f }
                main {
                    val target = original.windows.single { it.windowId == first }
                    send(MotionEvent.ACTION_UP, x, y)
                    assertEquals(0.75f, frame.alpha, 0.001f)
                    val joined = manager.snapshot()
                    assertEquals(target.columnId, joined.focusedWindow?.columnId)
                    assertEquals(source, joined.focusedWindowId)
                    assertTrue(first in spaces.hidden)
                    assertEquals(source, spaces.tabs[spaces.current to target.columnId])
                    assertFalse(KotlinDesignActionMenu.isOpen)
                }
                await("active tab settles") {
                    frame.translationX == 0f && frame.scaleX == 1f && frame.alpha == 1f && frame.x < layer.width / 3
                }
                main {
                    press()
                    val end = layer.width - 1f
                    send(MotionEvent.ACTION_MOVE, end, layer.height / 2f)
                    send(MotionEvent.ACTION_UP, end, layer.height / 2f)
                    assertEquals(2, manager.snapshot().columns.size)
                    assertFalse(first in spaces.hidden)
                    assertTrue(host.columnViews.getValue(first).isShown)
                    assertEquals(source, manager.snapshot().focusedWindowId)
                    assertEquals(listOf(first, source), manager.snapshot().columns.map { it.windows.single().windowId })
                }
            }
        } finally {
            store.save(previous)
            val edit = onboarding.edit()
            if (old == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", old)
            assertTrue(edit.commit())
        }
    }
}
