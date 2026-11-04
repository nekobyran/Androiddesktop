package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NiriWorkspaceIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test
    fun tiledRuleBoundsStayExactBelowTheFreeformMinimum() {
        lateinit var window: BorderlessDesktopWindow
        instrumentation.runOnMainSync {
            window = testWindow(1)
            window.applyRuleBounds(Rect(24, 18, 184, 98))
        }

        val params = window.layoutParams as FrameLayout.LayoutParams
        assertEquals(24, params.leftMargin)
        assertEquals(18, params.topMargin)
        assertEquals(160, params.width)
        assertEquals(80, params.height)
    }

    @Test
    fun legacyOvershootMigratesToNiriOnceWithoutOverridingLaterChoice() {
        val prefs = context.getSharedPreferences("androiddesktop.customization.v1", Context.MODE_PRIVATE)
        val openKey = "window_open_animation"
        val closeKey = "window_close_animation"
        val migratedKey = "window_transition_niri_default_migrated"
        val oldOpen = prefs.getString(openKey, null)
        val oldClose = prefs.getString(closeKey, null)
        val hadMigrated = prefs.contains(migratedKey)
        val oldMigrated = prefs.getBoolean(migratedKey, false)
        try {
            assertTrue(
                prefs.edit()
                    .putString(openKey, DesktopWindowTransitionStyle.OvershootScale.name)
                    .putString(closeKey, DesktopWindowTransitionStyle.CenterReveal.name)
                    .putBoolean(migratedKey, false)
                    .commit(),
            )
            val migrated = DesktopCustomizationStore(context).load()
            assertEquals(DesktopWindowTransitionStyle.Niri, migrated.windowOpenAnimation)
            assertEquals(DesktopWindowTransitionStyle.CenterReveal, migrated.windowCloseAnimation)
            assertTrue(prefs.getBoolean(migratedKey, false))

            assertTrue(
                prefs.edit()
                    .putString(openKey, DesktopWindowTransitionStyle.OvershootScale.name)
                    .commit(),
            )
            assertEquals(
                DesktopWindowTransitionStyle.OvershootScale,
                DesktopCustomizationStore(context).load().windowOpenAnimation,
            )
        } finally {
            prefs.edit()
                .apply {
                    if (oldOpen == null) remove(openKey) else putString(openKey, oldOpen)
                    if (oldClose == null) remove(closeKey) else putString(closeKey, oldClose)
                    if (hadMigrated) putBoolean(migratedKey, oldMigrated) else remove(migratedKey)
                }
                .commit()
        }
    }

    @Test
    fun frozenShortcutOrdinalsAndNewDefaultsStayAlignedWithRust() {
        assertEquals(11, DesktopShortcutAction.FocusUp.ordinal)
        assertEquals(12, DesktopShortcutAction.FocusDown.ordinal)
        assertEquals(13, DesktopShortcutAction.MoveUp.ordinal)
        assertEquals(14, DesktopShortcutAction.MoveDown.ordinal)
        assertEquals(15, DesktopShortcutAction.ColumnThird.ordinal)
        assertEquals(16, DesktopShortcutAction.ColumnHalf.ordinal)
        assertEquals(17, DesktopShortcutAction.ColumnTwoThirds.ordinal)
        assertEquals(18, DesktopShortcutAction.ColumnFull.ordinal)
        assertEquals(19, DesktopShortcutAction.HeightThird.ordinal)
        assertEquals(20, DesktopShortcutAction.HeightHalf.ordinal)
        assertEquals(21, DesktopShortcutAction.HeightTwoThirds.ordinal)
        assertEquals(22, DesktopShortcutAction.HeightFull.ordinal)

        val store = DesktopShortcutStore(context)
        assertEquals(DesktopShortcut(KeyEvent.KEYCODE_DPAD_UP, meta = true), store.defaultFor(DesktopShortcutAction.FocusUp))
        assertEquals(
            DesktopShortcut(KeyEvent.KEYCODE_DPAD_UP, ctrl = true, meta = true),
            store.defaultFor(DesktopShortcutAction.MoveUp),
        )
        assertEquals(
            DesktopShortcut(KeyEvent.KEYCODE_DPAD_DOWN, ctrl = true, meta = true),
            store.defaultFor(DesktopShortcutAction.MoveDown),
        )
        assertEquals(
            DesktopShortcut(KeyEvent.KEYCODE_1, shift = true, meta = true),
            store.defaultFor(DesktopShortcutAction.HeightThird),
        )
    }

    @Test
    fun rustHeightPresetsRemainViewportFractionsForTwoToFourRows() {
        val viewportWidth = 960
        val viewportHeight = 540
        val gap = 8
        for (count in 2..4) {
            for (preset in NiriWindowHeight.entries) {
                val manager = NiriStyleWindowManager(gap)
                val ids = addRows(manager, count, viewportWidth, viewportHeight)
                val targetId = ids[count / 2]
                manager.focusWindow(targetId)

                val state = manager.setWindowHeight(preset)
                val target = state.windows.first { it.windowId == targetId }
                val usable = viewportHeight - gap * 2 - gap * (count - 1)
                val expected = when (preset) {
                    NiriWindowHeight.Third -> usable / 3
                    NiriWindowHeight.Half -> usable / 2
                    NiriWindowHeight.TwoThirds -> usable * 2 / 3
                    NiriWindowHeight.Full -> viewportHeight - gap * 2
                }
                assertTrue(
                    "rows=$count preset=$preset expected=$expected actual=${target.bounds.height()}",
                    kotlin.math.abs(target.bounds.height() - expected) <= 1,
                )
            }
        }
    }

    @Test
    fun rustDirectionalActionsAndColumnFractionsUseThePackedWorkspace() {
        val manager = NiriStyleWindowManager(gapPx = 8)
        var state = manager.addWindow(10, app("ten"), Rect(0, 0, 300, 240), openFloating = false)
        val firstColumn = state.columns.single().columnId
        manager.addWindow(11, app("eleven"), Rect(0, 0, 300, 240), openFloating = false, columnId = firstColumn)
        manager.addWindow(20, app("twenty"), Rect(0, 0, 300, 240), openFloating = false)
        state = manager.layout(intArrayOf(10, 11, 20), 960, 540)
        manager.focusWindow(10)

        assertEquals(11, manager.focus(NiriDirection.Down).focusedWindowId)
        assertEquals(10, manager.focus(NiriDirection.Up).focusedWindowId)
        assertEquals(20, manager.focus(NiriDirection.Right).focusedWindowId)
        assertEquals(10, manager.focus(NiriDirection.Left).focusedWindowId)

        state = manager.move(NiriDirection.Right)
        val movedTen = state.windows.first { it.windowId == 10 }
        val movedTwenty = state.windows.first { it.windowId == 20 }
        val remainingEleven = state.windows.first { it.windowId == 11 }
        assertEquals("move right must join the adjacent column", movedTwenty.columnId, movedTen.columnId)
        assertTrue("window 10 must leave window 11 in the previous column", remainingEleven.columnSeq < movedTen.columnSeq)
        assertTrue("window 10 must be inserted before the adjacent row", movedTen.rowIndex < movedTwenty.rowIndex)
        assertEquals(10, state.focusedWindowId)
        state = manager.move(NiriDirection.Left)
        val returnedTen = state.windows.first { it.windowId == 10 }
        val returnedEleven = state.windows.first { it.windowId == 11 }
        val returnedTwenty = state.windows.first { it.windowId == 20 }
        assertEquals(returnedEleven.columnId, returnedTen.columnId)
        assertTrue(returnedTen.rowIndex < returnedEleven.rowIndex)
        assertTrue(returnedTen.columnSeq < returnedTwenty.columnSeq)
        assertEquals(10, state.focusedWindowId)

        for (width in NiriColumnWidth.entries) {
            val widths = NiriStyleWindowManager(gapPx = 8)
            widths.addWindow(10, app("a"), Rect(0, 0, 300, 240), openFloating = false)
            widths.addWindow(20, app("b"), Rect(0, 0, 300, 240), openFloating = false)
            widths.addWindow(30, app("c"), Rect(0, 0, 300, 240), openFloating = false)
            widths.layout(intArrayOf(10, 20, 30), 960, 540)
            widths.focusWindow(20)
            val resized = widths.setColumnWidth(width)
            val target = resized.windows.first { it.windowId == 20 }
            val usable = 960 - 16
            val expected = usable * width.numerator / width.denominator
            assertTrue(
                "width=$width expected=$expected actual=${target.bounds.width()}",
                kotlin.math.abs(target.bounds.width() - expected) <= 1,
            )
        }
    }

    @Test
    fun floatingWindowIsAboveOverlappingTiledWindowAndReceivesTouch() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        try {
            store.save(original.copy(windowMode = DesktopWindowMode.Rules))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity
                lateinit var settings: BorderlessDesktopWindow
                lateinit var files: BorderlessDesktopWindow
                lateinit var tiledProbe: View
                lateinit var floatingProbe: View
                var settingsId = -1
                var filesId = -1
                val tiledTouches = AtomicInteger()
                val floatingTouches = AtomicInteger()
                val tiledDown = AtomicInteger()
                val tiledUp = AtomicInteger()
                val floatingDown = AtomicInteger()
                val floatingUp = AtomicInteger()
                scenario.onActivity { launched ->
                    host = launched
                    openBuiltIn(launched, settingsApp())
                    openBuiltIn(launched, filesApp())
                    val apps = windowApps(launched)
                    settingsId = apps.entries.first { it.value.packageName == settingsApp().packageName }.key
                    filesId = apps.entries.first { it.value.packageName == filesApp().packageName }.key
                    settings = columnViews(launched).getValue(settingsId) as BorderlessDesktopWindow
                    files = columnViews(launched).getValue(filesId) as BorderlessDesktopWindow
                }
                await("Niri windows did not measure") {
                    runOnMain {
                        val layer = readField<FrameLayout>(host, "windowLayer")
                        layer.width > 0 && layer.height > 0 && settings.width > 0 && files.width > 0
                    }
                }
                scenario.onActivity { activity ->
                    val manager = niriManager(activity)
                    val windowLayer = readField<FrameLayout>(activity, "windowLayer")

                    manager.focusWindow(settingsId)
                    manager.toggleFloating(filesId)
                    applyWorkspaceState(activity, manager.snapshot())
                    manager.updateBounds(filesId, settings.currentBounds())
                    applyWorkspaceState(activity, manager.snapshot())
                    applyWorkspaceState(activity, manager.focusWindow(settingsId))
                    assertEquals(settingsId, manager.snapshot().focusedWindowId)

                    assertTrue(settings.currentBounds().intersect(files.currentBounds()))
                    assertTrue(
                        "Floating window must be later in child order",
                        windowLayer.indexOfChild(files) > windowLayer.indexOfChild(settings),
                    )
                    assertTrue(
                        "Floating elevation ${files.elevation} must exceed tiled elevation ${settings.elevation}",
                        files.elevation > settings.elevation,
                    )

                    tiledProbe = touchProbe(tiledTouches, tiledDown, tiledUp)
                    floatingProbe = touchProbe(floatingTouches, floatingDown, floatingUp)
                    readField<FrameLayout>(settings, "contentHost").addView(
                        tiledProbe,
                        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
                    )
                    readField<FrameLayout>(files, "contentHost").addView(
                        floatingProbe,
                        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
                    )
                }
                await("Floating Z touch probes did not settle into visible overlap") {
                    runOnMain {
                        val overlap = visibleOverlap(tiledProbe, floatingProbe)
                        val inset = (40 * host.resources.displayMetrics.density).toInt()
                        listOf(settings, files).all {
                            it.isShown && kotlin.math.abs(it.scaleX - 1f) < 0.01f &&
                                kotlin.math.abs(it.scaleY - 1f) < 0.01f &&
                                kotlin.math.abs(it.translationX) < 1f &&
                                kotlin.math.abs(it.translationY) < 1f
                        } && overlap != null && overlap.width() > inset * 2 && overlap.height() > inset * 2
                    }
                }
                scenario.onActivity { activity ->
                    val windowLayer = readField<FrameLayout>(activity, "windowLayer")
                    val bounds = requireNotNull(visibleOverlap(tiledProbe, floatingProbe))
                    val layerLocation = IntArray(2)
                    windowLayer.getLocationInWindow(layerLocation)
                    val downTime = SystemClock.uptimeMillis()
                    val x = bounds.centerX().toFloat() - layerLocation[0]
                    val y = bounds.centerY().toFloat() - layerLocation[1]
                    MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).also {
                        assertTrue("Window layer must accept the overlapping touch down", windowLayer.dispatchTouchEvent(it))
                        it.recycle()
                    }
                    MotionEvent.obtain(downTime, downTime + 32, MotionEvent.ACTION_UP, x, y, 0).also {
                        assertTrue("Window layer must accept the overlapping touch up", windowLayer.dispatchTouchEvent(it))
                        it.recycle()
                    }
                }
                await("Touching the floating window must focus it") {
                    runOnMain { niriManager(host).snapshot().focusedWindowId == filesId }
                }
                instrumentation.waitForIdleSync()
                assertEquals("Tiled content must not receive down", 0, tiledDown.get())
                assertEquals("Tiled content must not receive up", 0, tiledUp.get())
                assertEquals("Floating content must receive down", 1, floatingDown.get())
                assertEquals("Floating content must receive up", 1, floatingUp.get())
                assertEquals("Tiled content must not be clicked", 0, tiledTouches.get())
                assertEquals("Floating content must be clicked", 1, floatingTouches.get())
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (hadOnboarding) edit.putBoolean("onboarding_complete_v1", oldOnboarding)
            else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    @Test
    fun keyboardAndWindowMenuUseTheSameDirectionalDispatcher() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val shortcuts = DesktopShortcutStore(context)
        val originalShortcuts = shortcuts.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        try {
            store.save(original.copy(windowMode = DesktopWindowMode.Rules))
            shortcuts.resetAll()
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity
                scenario.onActivity { activity ->
                    host = activity
                    openBuiltIn(activity, settingsApp())
                    openBuiltIn(activity, filesApp())
                }
                await("Keyboard/menu windows did not measure") {
                    runOnMain {
                        val layer = readField<FrameLayout>(host, "windowLayer")
                        layer.width > 0 && layer.height > 0
                    }
                }
                scenario.onActivity { activity ->
                    val apps = windowApps(activity)
                    val settingsId = apps.entries.first { it.value.packageName == settingsApp().packageName }.key
                    val filesId = apps.entries.first { it.value.packageName == filesApp().packageName }.key
                    val manager = niriManager(activity)
                    focusColumn(activity, settingsId)
                    assertEquals(settingsId, manager.snapshot().focusedWindowId)

                    assertTrue(activity.dispatchKeyEvent(shortcutEvent(shortcuts.defaultFor(DesktopShortcutAction.FocusNext))))
                    assertEquals(filesId, manager.snapshot().focusedWindowId)

                    val focusMenu = windowActionItems(activity, filesId)
                        .first { it.id == 30_001 }
                    val focusLeft = focusMenu.children
                        .first { it.id == 10_000 + DesktopShortcutAction.FocusPrevious.ordinal }
                    assertEquals(shortcuts.defaultFor(DesktopShortcutAction.FocusPrevious).displayLabel(), focusLeft.shortcut)
                    focusLeft.onInvoke()
                    assertEquals(settingsId, manager.snapshot().focusedWindowId)

                    manager.toggleFloating(settingsId)
                    manager.toggleFloating(filesId)
                    manager.updateBounds(settingsId, Rect(10, 10, 110, 110))
                    manager.updateBounds(filesId, Rect(200, 10, 300, 110))
                    applyWorkspaceState(activity, manager.focusWindow(settingsId))
                    assertTrue(activity.dispatchKeyEvent(shortcutEvent(shortcuts.defaultFor(DesktopShortcutAction.FocusNext))))
                    assertEquals(filesId, manager.snapshot().focusedWindowId)
                    windowActionItems(activity, filesId)
                        .first { it.id == 30_001 }.children
                        .first { it.id == 10_000 + DesktopShortcutAction.FocusPrevious.ordinal }
                        .onInvoke()
                    assertEquals(settingsId, manager.snapshot().focusedWindowId)
                }
            }
        } finally {
            store.save(original)
            shortcuts.resetAll()
            originalShortcuts.forEach { (action, shortcut) -> shortcuts.save(action, shortcut) }
            val edit = onboarding.edit()
            if (hadOnboarding) edit.putBoolean("onboarding_complete_v1", oldOnboarding)
            else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    @Test
    fun minimizeThenRestoreAndCloseRemovesInvisibleFocusWithoutStaleRestore() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        try {
            store.save(
                original.copy(
                    windowMode = DesktopWindowMode.Rules,
                    dockMinimizeToDock = true,
                    dockMinimizeAnimationEnabled = true,
                    dockMinimizeFrameWait = 1,
                ),
            )
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity
                var settingsId = -1
                var filesId = -1
                scenario.onActivity { activity ->
                    host = activity
                    openBuiltIn(activity, settingsApp())
                    openBuiltIn(activity, filesApp())
                    val apps = windowApps(activity)
                    settingsId = apps.entries.first { it.value.packageName == settingsApp().packageName }.key
                    filesId = apps.entries.first { it.value.packageName == filesApp().packageName }.key
                }
                await("Minimize transition windows did not measure") {
                    runOnMain {
                        val layer = readField<FrameLayout>(host, "windowLayer")
                        layer.width > 0 && layer.height > 0 &&
                            niriManager(host).snapshot().viewportWidth > 0 &&
                            windowApps(host).keys.all { (columnViews(host)[it]?.width ?: 0) > 0 }
                    }
                }
                scenario.onActivity { activity ->
                    val manager = niriManager(activity)
                    focusColumn(activity, filesId)
                    val initial = manager.snapshot()
                    val settings = initial.windows.first { it.windowId == settingsId }
                    val files = initial.windows.first { it.windowId == filesId }
                    assertFalse("fixture windows must be tiled: ${workspaceTrace(activity)}", settings.floating || files.floating)
                    assertEquals("files must open beside settings: ${workspaceTrace(activity)}", settings.columnSeq + 1, files.columnSeq)
                    applyWorkspaceState(activity, manager.move(NiriDirection.Left))
                    val grouped = manager.snapshot()
                    val settingsColumn = grouped.windows.first { it.windowId == settingsId }.columnId
                    val group = grouped.windows.filter { !it.floating && it.columnId == settingsColumn }
                    assertEquals("fixture column must contain only settings and files: ${workspaceTrace(activity)}", setOf(settingsId, filesId), group.map { it.windowId }.toSet())
                    assertEquals("fixture windows must be adjacent rows: ${workspaceTrace(activity)}", 1, kotlin.math.abs(group[0].rowIndex - group[1].rowIndex))
                    focusColumn(activity, settingsId)
                    assertEquals("settings must own focus before minimize", settingsId, manager.snapshot().focusedWindowId)
                    val beforeMinimize = workspaceTrace(activity)
                    minimizeWindow(activity, settingsId)
                    assertEquals(
                        "Rust must reselect a visible focus before the dock animation completes",
                        filesId,
                        niriManager(activity).snapshot().focusedWindowId,
                    )

                    focusColumn(activity, settingsId)
                    val restored = workspaceTrace(activity)
                    closeColumnConfirmed(activity, settingsId)
                    val afterClose = workspaceTrace(activity)
                    assertEquals(
                        "settings=$settingsId files=$filesId before=$beforeMinimize restored=$restored closed=$afterClose",
                        filesId,
                        niriManager(activity).snapshot().focusedWindowId,
                    )
                }
                await("Closing window retained a stale restore/closing entry") {
                    runOnMain {
                        settingsId !in columnViews(host) &&
                            readField<Set<Int>>(host, "closingWindowIds").isEmpty() &&
                            readField<Set<Int>>(host, "minimizedWindowIds").isEmpty()
                    }
                }
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (hadOnboarding) edit.putBoolean("onboarding_complete_v1", oldOnboarding)
            else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    @Test
    fun boundsRetargetKeepsLiveSizeTransformAndStaleOpenStaysClosed() {
        assumeFalse(AppMotion.reducedMotion(context))
        instrumentation.runOnMainSync {
            val view = View(context)
            view.layout(0, 0, 100, 100)
            NiriWindowMotion.animateBounds(view, Rect(0, 0, 100, 100), Rect(0, 0, 300, 200)) { bounds ->
                view.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
            assertEquals(300, view.width)
            assertEquals(200, view.height)
            val liveWidth = view.width * view.scaleX

            NiriWindowMotion.animateBounds(view, Rect(0, 0, 300, 200), Rect(0, 0, 500, 300)) { bounds ->
                view.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
            assertEquals(500, view.width)
            assertEquals(300, view.height)
            assertEquals(liveWidth, view.width * view.scaleX, 2f)
            NiriWindowMotion.cancelBounds(view)
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var zeroSized: View
            val closes = AtomicInteger()
            scenario.onActivity { activity ->
                val root = FrameLayout(activity)
                zeroSized = View(activity)
                root.addView(zeroSized, FrameLayout.LayoutParams(0, 0))
                activity.findViewById<FrameLayout>(android.R.id.content).addView(root)
                NiriWindowMotion.openWindow(zeroSized, DesktopWindowTransitionStyle.Niri)
                NiriWindowMotion.closeWindow(zeroSized, DesktopWindowTransitionStyle.Niri) {
                    closes.incrementAndGet()
                    zeroSized.visibility = View.INVISIBLE
                }
            }
            Thread.sleep(100)
            scenario.onActivity {
                assertEquals(1, closes.get())
                assertEquals(View.INVISIBLE, zeroSized.visibility)
            }
        }
    }

    private fun addRows(
        manager: NiriStyleWindowManager,
        count: Int,
        viewportWidth: Int,
        viewportHeight: Int,
    ): List<Int> {
        val ids = (100 until 100 + count).toList()
        val first = manager.addWindow(ids.first(), app("row-${ids.first()}"), Rect(), openFloating = false)
        val columnId = first.columns.single().columnId
        for (id in ids.drop(1)) {
            manager.addWindow(id, app("row-$id"), Rect(), openFloating = false, columnId = columnId)
        }
        manager.layout(ids.toIntArray(), viewportWidth, viewportHeight)
        return ids
    }

    private fun app(id: String): DesktopApp = DesktopApp(id, "test.$id", "T", "Niri integration test")

    private fun workspaceTrace(activity: MainActivity): String {
        val state = niriManager(activity).snapshot()
        val minimized = readField<Set<Int>>(activity, "minimizedWindowIds")
        val closing = readField<Set<Int>>(activity, "closingWindowIds")
        return "focus=${state.focusedWindowId} minimized=$minimized closing=$closing windows=" +
            state.windows.joinToString(prefix = "[", postfix = "]") { window ->
                "${window.windowId}:${window.app.packageName}:c${window.columnSeq}:r${window.rowIndex}:" +
                    "floating=${window.floating}:visibility=${columnViews(activity)[window.windowId]?.visibility}"
            }
    }

    private fun settingsApp() = DesktopApp(
        "Settings",
        "io.github.androiddesktop.internal.settings",
        "S",
        "Niri integration test",
    )

    private fun filesApp() = DesktopApp(
        "Files",
        "io.github.androiddesktop.internal.files",
        "F",
        "Niri integration test",
    )

    private fun testWindow(id: Int) = BorderlessDesktopWindow(
        context = context,
        windowId = id,
        onFocusRequested = {},
        onMinimizeRequested = {},
        onFullscreenRequested = {},
        onCloseRequested = {},
        onBoundsChanged = { _, _ -> },
        onMoveFinished = { _, _ -> },
        onResizeFinished = { _, _ -> },
    )

    private fun touchProbe(clicks: AtomicInteger, downs: AtomicInteger, ups: AtomicInteger): View = View(context).apply {
        isClickable = true
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downs.incrementAndGet()
                MotionEvent.ACTION_UP -> ups.incrementAndGet()
            }
            false
        }
        setOnClickListener { clicks.incrementAndGet() }
    }

    private fun visibleOverlap(first: View, second: View): Rect? {
        val firstBounds = Rect()
        val secondBounds = Rect()
        if (!first.getGlobalVisibleRect(firstBounds) || !second.getGlobalVisibleRect(secondBounds)) return null
        return firstBounds.takeIf { it.intersect(secondBounds) }
    }

    private fun shortcutEvent(shortcut: DesktopShortcut): KeyEvent {
        var meta = 0
        if (shortcut.ctrl) meta = meta or KeyEvent.META_CTRL_ON
        if (shortcut.alt) meta = meta or KeyEvent.META_ALT_ON
        if (shortcut.shift) meta = meta or KeyEvent.META_SHIFT_ON
        if (shortcut.meta) meta = meta or KeyEvent.META_META_ON
        val now = SystemClock.uptimeMillis()
        return KeyEvent(now, now, KeyEvent.ACTION_DOWN, shortcut.keyCode, 0, meta)
    }

    private fun openBuiltIn(activity: MainActivity, app: DesktopApp) {
        MainActivity::class.java
            .getDeclaredMethod(
                "openAppInDesktopWindow",
                DesktopApp::class.java,
                View::class.java,
                Boolean::class.javaPrimitiveType,
            )
            .apply { isAccessible = true }
            .invoke(activity, app, null, true)
    }

    private fun focusColumn(activity: MainActivity, windowId: Int) {
        MainActivity::class.java
            .getDeclaredMethod(
                "focusColumn",
                Int::class.javaPrimitiveType,
                android.graphics.RectF::class.java,
            )
            .apply { isAccessible = true }
            .invoke(activity, windowId, null)
    }

    private fun minimizeWindow(activity: MainActivity, windowId: Int) {
        MainActivity::class.java
            .getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(activity, windowId)
    }

    private fun closeColumnConfirmed(activity: MainActivity, windowId: Int) {
        MainActivity::class.java
            .getDeclaredMethod("closeColumnConfirmed", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(activity, windowId)
    }

    private fun applyWorkspaceState(activity: MainActivity, state: NiriWorkspaceState) {
        MainActivity::class.java
            .getDeclaredMethod(
                "applyWorkspaceState",
                NiriWorkspaceState::class.java,
                Integer::class.java,
            )
            .apply { isAccessible = true }
            .invoke(activity, state, null)
    }

    @Suppress("UNCHECKED_CAST")
    private fun windowActionItems(
        activity: MainActivity,
        windowId: Int,
    ): List<KotlinDesignActionMenu.Item> = MainActivity::class.java
        .getDeclaredMethod("buildWindowActionItems", Int::class.javaPrimitiveType)
        .apply { isAccessible = true }
        .invoke(activity, windowId) as List<KotlinDesignActionMenu.Item>

    private fun niriManager(activity: MainActivity): NiriStyleWindowManager =
        readField(activity, "niriManager")

    @Suppress("UNCHECKED_CAST")
    private fun windowApps(activity: MainActivity): Map<Int, DesktopApp> =
        readField(activity, "windowApps")

    @Suppress("UNCHECKED_CAST")
    private fun columnViews(activity: MainActivity): Map<Int, View> =
        readField(activity, "columnViews")

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(instance: Any, name: String): T {
        val field = instance.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(instance) as T
    }

    private fun <T> runOnMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(30)
        }
        assertTrue("Timed out: $stage", condition())
    }
}
