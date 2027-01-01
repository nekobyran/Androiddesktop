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
    fun overviewPlacementAndWorkspaceGaps() {
        val store = DesktopCustomizationStore(context)
        val previous = store.load()
        val workspaces = context.getSharedPreferences("androiddesktop.workspaces", Context.MODE_PRIVATE)
        val named = workspaces.getString("named", null)
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(previous.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules,
                workspaceAboveFirst = false, followWorkspaceMove = true, columnLayout = NiriColumnLayout(),
                tiledDrag = NiriDragStyle(), tabStyle = NiriTabStyle()))
            assertTrue(workspaces.edit().remove("named").commit())
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = field(it, "desktopHost") as MainActivity.DesktopHost
                    host.openSettingsPage("Window", "工作区边缘触发高度")
                }
                val spaces = host.windowManagementState.spaces
                val manager = host.niriManager
                await("settings ready") { host.settingsPanels.isNotEmpty() && host.windowLayer.width > 0 &&
                    host.hostActivity.hasWindowFocus() }
                val first = main { host.settingsPanels.keys.first() }
                val second = 91003
                val start = spaces.current
                val destination = main {
                    val target = spaces.orderedIds().last()
                    val app = DesktopApp("Notebook", "test.notebook", "N", "Overview placement")
                    host.windowApps[second] = app
                    val frame = host.createManagedWindow(second, TextView(host.hostActivity).apply {
                        text = "Notebook"
                        gravity = android.view.Gravity.CENTER
                    })
                    host.attachManagedWindow(second, frame, Rect(0, 0, 850, 450))
                    val next = manager.addWindow(second, app, frame.currentBounds(), false, width = NiriColumnWidth.Half)
                    host.applyWorkspaceState(next, animateLayout = false)
                    host.switchSpace(target, moving = second, follow = false)
                    assertEquals(start, spaces.current)
                    assertEquals(target, spaces.space(second))
                    spaces.tabs[target to manager.snapshot().windows.single { it.windowId == second }.columnId] = second
                    target
                }
                lateinit var overview: NiriOverview
                fun open() {
                    main {
                        overview = host.createSpaceOverview()
                        overview.applyProgress(1f)
                    }
                    await("overview layout") { overview.isLaidOut && overview.height > 0 && host.hostActivity.hasWindowFocus() }
                }
                fun tile(id: Int): View {
                    val list = field(overview, "workspaces") as List<*>
                    return list.flatMap { (field(requireNotNull(it), "tiles") as List<*>).filterIsInstance<View>() }
                        .single { (field(it, "window") as NiriWindowState).windowId == id }
                }
                fun rect(view: View): Rect {
                    val loc = IntArray(2).also(view::getLocationOnScreen)
                    return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
                }
                var down = 0L
                fun send(action: Int, x: Int, y: Int) {
                    val now = SystemClock.uptimeMillis()
                    if (action == MotionEvent.ACTION_DOWN) down = now
                    val event = MotionEvent.obtain(down, now, action, x.toFloat(), y.toFloat(), 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                    finally { event.recycle() }
                }
                fun begin(id: Int) {
                    val source = main { rect(tile(id)) }
                    send(MotionEvent.ACTION_DOWN, source.centerX(), source.top + source.height() / 3)
                    SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + 300L)
                    send(MotionEvent.ACTION_MOVE, source.centerX(), source.centerY())
                    await("native drag started") { field(overview, "moving") != null }
                }
                fun placement() = field(overview, "placement") as? OverviewDrop
                open()
                val target = main { rect(tile(second)) }
                val nearTop = target.top + 12
                begin(first)
                send(MotionEvent.ACTION_MOVE, target.left + 12, target.centerY())
                await("left column preview") { placement() == OverviewDrop(destination, second, 0) }
                send(MotionEvent.ACTION_MOVE, target.centerX(), nearTop)
                await("insert above notebook") { placement() == OverviewDrop(destination, second, 2) }
                val ready = java.util.concurrent.CountDownLatch(1)
                main {
                    assertEquals(0f, tile(first).alpha, 0f)
                    assertTrue(field(overview, "hintVisible") as Boolean)
                    val subtitle = field(overview, "instructions") as TextView
                    assertEquals(overview.context.desktopText("工作区 %d · 插入 %s 上方").format(2, "Notebook"),
                        subtitle.text.toString())
                    overview.postOnAnimation { overview.postOnAnimation { ready.countDown() } }
                }
                assertTrue(ready.await(3, java.util.concurrent.TimeUnit.SECONDS))
                assertEquals(start, spaces.space(first))
                val capture = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                context.openFileOutput("overview183.png", Context.MODE_PRIVATE).use {
                    assertTrue(capture.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                send(MotionEvent.ACTION_UP, target.centerX(), nearTop)
                await("placed across workspaces") {
                    spaces.overview === overview && spaces.space(first) == destination &&
                        field(tile(first), "space") == destination && tile(first).isLaidOut
                }
                main {
                    val layout = manager.snapshot()
                    val column = layout.windows.single { it.windowId == second }.columnId
                    assertEquals(first, spaces.focus[destination])
                    assertEquals(first, spaces.tabs[destination to column])
                    assertTrue(second in spaces.hidden)
                    assertEquals(listOf(first, second), layout.columns.single { it.columnId == column }.windows.map { it.windowId })
                    assertEquals(start, spaces.current)
                }
                val gap = main {
                    val rows = field(overview, "rows") as android.view.ViewGroup
                    val index = spaces.orderedIds().indexOf(destination)
                    val top = rect(rows.getChildAt(index))
                    val bottom = rect(rows.getChildAt(index + 1))
                    top.centerX() to (top.bottom + bottom.top) / 2
                }
                begin(first)
                send(MotionEvent.ACTION_MOVE, gap.first, gap.second)
                await("insert between workspaces") { placement()?.relativeTo == destination }
                send(MotionEvent.ACTION_UP, gap.first, gap.second)
                await("new workspace") {
                    spaces.space(first) != destination && field(tile(first), "space") == spaces.space(first) &&
                        tile(first).isLaidOut
                }
                main {
                    assertEquals(start, spaces.current)
                    assertEquals(destination, spaces.space(second))
                    assertEquals(spaces.orderedIds().indexOf(destination) + 1, spaces.orderedIds().indexOf(spaces.space(first)))
                    val current = manager.snapshot().windows.single { it.windowId == second }
                    assertEquals(second, spaces.tabs[destination to current.columnId])
                    assertNotEquals(current.columnId, manager.snapshot().windows.single { it.windowId == first }.columnId)
                    assertTrue(spaces.orderedIds().last() !in spaces.assigned.values)
                    repeat(6) { assertTrue(spaces.rename(spaces.orderedIds().last(), "Extra $it")) }
                    overview.refreshRows(spaces.space(first))
                }
                await("overview ready for edge scroll") { tile(first).isLaidOut && tile(first).getGlobalVisibleRect(Rect()) }
                val scroll = field(overview, "scroll") as android.widget.ScrollView
                val edge = main { rect(scroll) }
                val originalY = main { scroll.scrollY }
                val originalSpace = spaces.space(first)
                begin(first)
                send(MotionEvent.ACTION_MOVE, edge.centerX(), edge.bottom - 2)
                await("drag edge scroll") { scroll.scrollY > originalY + 30 }
                send(MotionEvent.ACTION_CANCEL, edge.centerX(), edge.bottom - 2)
                await("cancel drag") { field(overview, "moving") == null }
                main {
                    assertEquals(originalSpace, spaces.space(first))
                    assertEquals(1f, tile(first).alpha, 0f)
                    assertFalse(field(overview, "hintVisible") as Boolean)
                    assertEquals(start, spaces.current)
                    assertNull(placement())
                    assertTrue(spaces.overview === overview)
                }
            }
        } finally {
            store.save(previous)
            assertTrue(workspaces.edit().putString("named", named).commit())
            val edit = onboarding.edit()
            if (old == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", old)
            assertTrue(edit.commit())
        }
    }

    @Test
    fun closeOverviewAndFollowEmptyDrop() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules,
                followWorkspaceMove = true, workspaceAboveFirst = false, tiledDrag = NiriDragStyle()))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = field(it, "desktopHost") as MainActivity.DesktopHost
                    host.openSettingsPage("Window", "松手后保留概览")
                }
                fun switch(): SettingsSwitch? {
                    val settings = host.settingsPanels.values.firstOrNull() ?: return null
                    val hits = ArrayList<View>()
                    settings.findViewsWithText(hits, settings.context.desktopText("松手后保留概览"),
                        View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    return hits.filterIsInstance<SettingsSwitch>().singleOrNull()
                }
                await("overview preference") { switch()?.getGlobalVisibleRect(Rect()) == true }
                val spaces = host.windowManagementState.spaces
                val window = main { host.settingsPanels.keys.first() }
                val destination = main { spaces.orderedIds().last() }
                val overview = main {
                    requireNotNull(switch()).performClick()
                    assertFalse(store.load().tiledDrag.keepOverview)
                    assertTrue(SettingsSearch.find(host.hostActivity, "dnd-edge-workspace-switch", DesktopDisplayMode.Desktop)
                        .any { it.anchor == "工作区边缘触发高度" })
                    host.createSpaceOverview().apply { applyProgress(1f) }
                }
                await("ready to move") { overview.isLaidOut }
                main {
                    @Suppress("UNCHECKED_CAST")
                    val drop = field(overview, "onDropWindow") as (Int, OverviewDrop) -> Unit
                    drop(window, OverviewDrop(destination))
                }
                await("overview closes and follows") { spaces.overview == null && spaces.current == destination }
                main {
                    assertTrue(host.niriManager.isFocused(window))
                    assertTrue(host.columnViews.getValue(window).isShown)
                    assertEquals(destination, spaces.space(window))
                    assertNotEquals(destination, spaces.orderedIds().last())
                }
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (old == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", old)
            assertTrue(edit.commit())
        }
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
                    val grab = requireNotNull(field(host.tileDrag, "grab"))
                    assertNotNull(field(grab, "destination"))
                    send(MotionEvent.ACTION_MOVE, x, layer.height / 2f)
                    assertNull("No insertion far from a gap", field(grab, "destination"))
                    send(MotionEvent.ACTION_UP, x, layer.height / 2f)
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
