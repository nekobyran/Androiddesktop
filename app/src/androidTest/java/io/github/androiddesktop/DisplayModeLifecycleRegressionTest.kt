package io.github.androiddesktop

import android.app.Dialog
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.RectF
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class DisplayModeLifecycleRegressionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun mobileDockPinsSurviveRecreationAndHomeRetainsTheApp() = withDesktop(DesktopDisplayMode.Android) {
        val store = DesktopCustomizationStore(context)
        store.save(store.load().copy(mobileDockEnabled = true, dockEnabled = false,
            pseudoWindowEnabled = true, navigationTakeoverEnabled = true,
            monochromeIcons = true, contentOnlyIcons = true,
            dockDirection = DesktopBarDirection.Left, dockMinimizeAnimationEnabled = false))
        val pins = context.getSharedPreferences("androiddesktop.dock", Context.MODE_PRIVATE)
        val original = pins.getString("pinned_identities_v2", null)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        try {
            assertTrue(pins.edit().putString("pinned_identities_v2", "").commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun tap(target: (MainActivity.DesktopHost) -> View) {
                    val point = IntArray(2)
                    scenario.onActivity { activity ->
                        val view = target(readField(activity, "desktopHost"))
                        assertTrue(view.isShown && view.width > 0 && view.height > 0)
                        view.getLocationOnScreen(point)
                        point[0] += view.width / 2
                        point[1] += view.height / 2
                    }
                    val start = SystemClock.uptimeMillis()
                    for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                        val event = android.view.MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                            point[0].toFloat(), point[1].toFloat(), 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        instrumentation.sendPointerSync(event)
                        event.recycle()
                    }
                    instrumentation.waitForIdleSync()
                }
                scenario.onActivity { activity ->
                    val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
                    assertTrue(host.dockHolder.isShown)
                    assertEquals(DesktopBarDirection.Left, host.customization.activeDockDirection)
                    assertEquals(host.customization.dockSizePercent / 100f, host.customization.dockScale, 0f)
                    assertFalse(host.customization.copy(pseudoWindowEnabled = false).takeOverNavigation)
                    assertFalse(host.customization.copy(navigationTakeoverEnabled = false).takeOverNavigation)
                    assertTrue(host.desktopWindowModeActive())
                    assertNull(host.dockHolder.findViewWithTag<View>("mobile-dock-back"))
                    val glyph = requireNotNull(host.dockLauncherIcon?.drawable)
                    val raster = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
                    val originalBounds = glyph.copyBounds()
                    glyph.setBounds(0, 0, 120, 120)
                    glyph.draw(android.graphics.Canvas(raster))
                    glyph.bounds = originalBounds
                    assertEquals(0, android.graphics.Color.alpha(raster.getPixel(44, 60)))
                    assertTrue(android.graphics.Color.alpha(raster.getPixel(60, 60)) > 0)
                    raster.recycle()
                    host.togglePinnedDockApp(host.settingsApp())
                }
                scenario.recreate()
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
                    assertTrue(MonochromeIconTint.contentOnlyEnabled)
                    val dock = requireNotNull(host.barsState.navigation).bar
                    assertEquals(host.rootLayer.height, dock.bottom)
                    assertEquals(3, (0 until dock.childCount).count { dock.getChildAt(it).visibility == View.VISIBLE })
                    val back = dock.findViewWithTag<View>("mobile-dock-back")
                    val home = dock.findViewWithTag<View>("mobile-dock-home")
                    val recent = dock.findViewWithTag<View>("mobile-dock-recents")
                    assertTrue(back.isShown && home.isShown && recent.isShown)
                    assertTrue(back.width > 0 && back.right <= home.left && home.right <= recent.left)
                    assertTrue(host.desktopItemLayer.paddingBottom >= host.navigationHeight())
                    val app = host.settingsApp()
                    val pin = host.pinnedDockViews.getValue(app.instanceKey)
                    assertTrue(pin.isShown)
                    val mandatory = androidx.core.view.ViewCompat.getRootWindowInsets(dock)!!
                        .getInsets(androidx.core.view.WindowInsetsCompat.Type.mandatorySystemGestures()).bottom
                    assertTrue(dock.paddingBottom >= mandatory)
                }
                tap { it.pinnedDockViews.getValue(it.settingsApp().instanceKey) }
                scenario.onActivity { activity ->
                    val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
                    assertTrue(host.windowApps.values.any { it.instanceKey == host.settingsApp().instanceKey })
                    val nav = requireNotNull(host.barsState.navigation).bar
                    assertTrue(nav.isShown)
                    assertTrue(nav.findViewWithTag<View>("mobile-nav-" + host.settingsApp().instanceKey).isShown)
                }
                tap { requireNotNull(it.barsState.navigation).bar.findViewWithTag<View>("mobile-dock-home") }
                scenario.onActivity { activity ->
                    val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
                    val id = host.windowApps.entries.first { it.value.instanceKey == host.settingsApp().instanceKey }.key
                    assertTrue(id in host.minimizedWindowIds)
                    val nav = requireNotNull(host.barsState.navigation).bar
                    assertNull(nav.findViewWithTag<View>("mobile-nav-" + host.settingsApp().instanceKey))
                }
                tap { it.pinnedDockViews.getValue(it.settingsApp().instanceKey) }
                scenario.onActivity { activity ->
                    val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
                    val id = host.windowApps.entries.first { it.value.instanceKey == host.settingsApp().instanceKey }.key
                    assertFalse(id in host.minimizedWindowIds)
                }
            }
        } finally {
            assertTrue(pins.edit().putString("pinned_identities_v2", original).commit())
        }
    }

    @Test
    fun mobileCoreShowsExternalTaskAboveEdgeBar() = withDesktop(DesktopDisplayMode.Android) {
        check(context.packageName.endsWith(".browserqa"))
        val store = DesktopCustomizationStore(context)
        store.save(store.load().copy(mobileDockEnabled = true, pseudoWindowEnabled = true,
            navigationTakeoverEnabled = true, dockMinimizeAnimationEnabled = false))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitAuthorizedCore()
            var id = -1
            scenario.onActivity { activity ->
                val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
                val app = DesktopApp("Android Settings", EXTERNAL_SETTINGS, "S", "Hosted app test")
                host.openAppFromChrome(app)
                id = host.windowApps.entries.single { it.value.packageName == EXTERNAL_SETTINGS }.key
                assertTrue(id in host.mobileHostedWasFullscreen)
                assertTrue(host.embeddedSessions.containsKey(id))
            }
            try {
                val window = awaitFocusedFrame(scenario, id, EXTERNAL_SETTINGS)
                assertTrue(window.displayId > 0)
                scenario.onActivity { activity ->
                    val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
                    val nav = requireNotNull(host.barsState.navigation).bar
                    val session = host.embeddedSessions.getValue(id)
                    val position = IntArray(2)
                    session.getLocationInWindow(position)
                    val end = position[1] + session.height
                    nav.getLocationInWindow(position)
                    assertTrue(session.isShown && session.height > 0 && end <= position[1])
                    assertTrue(nav.isShown && nav.bottom == host.rootLayer.height)
                    assertTrue(nav.findViewWithTag<View>("mobile-nav-" + host.windowApps.getValue(id).instanceKey).isShown)
                    nav.findViewWithTag<View>("mobile-dock-home").performClick()
                    assertTrue(id in host.minimizedWindowIds)
                }
            } finally {
                closeWindows(scenario, listOf(id))
            }
        }
    }

    @Test
    fun defaultHomeBackKeepsTheRootResumed() {
        org.junit.Assume.assumeTrue(HomeRoleController.status(context).isDefaultHome)
        for (mode in DesktopDisplayMode.entries) withDesktop(mode) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var paused = false
                lateinit var first: MainActivity
                scenario.onActivity { activity ->
                    first = activity
                    activity.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) paused = true
                    })
                }
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertSame(first, activity)
                    assertFalse(paused || activity.isFinishing)
                }
            }
        }
    }

    @Test
    fun standaloneDesktopWindowAndWebPrompt() = withDesktop(DesktopDisplayMode.Desktop) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(StageActivity::class.java).use { scenario ->
            var cancelled = 0
            var closed = 0
            lateinit var web: android.webkit.WebView
            val loaded = java.util.concurrent.CountDownLatch(1)
            val answer = java.util.concurrent.CountDownLatch(1)
            var value = ""
            scenario.onActivity { activity ->
                val context = android.view.ContextThemeWrapper(activity, R.style.AppTheme)
                val root = activity.findViewById<FrameLayout>(android.R.id.content)
                // An empty stage opens the picker during restoration. Establish the uncovered baseline.
                activity.controls.dismiss()
                val before = root.childCount
                activity.controls.picker()
                assertEquals(before + 1, root.childCount)
                assertTrue(root.getChildAt(before) is BorderlessDesktopWindow)
                assertTrue(activity.controls.dismiss())
                assertEquals(before, root.childCount)
                val body = View(context)
                val layer = activity.findViewById<FrameLayout>(android.R.id.content)
                val count = layer.childCount
                val prompt = AppWindowDialog(context, platform = true).setTitle("独立页面").setView(body)
                    .setOnCancelListener { cancelled++ }.setPositiveButton("保存", null)
                prompt.setOnDismissListener { closed++ }
                prompt.show()
                assertEquals(count + 1, layer.childCount)
                val frame = layer.getChildAt(count) as BorderlessDesktopWindow
                assertSame(activity.window.decorView, body.rootView)
                frame.descendants.first { it.contentDescription == activity.desktopText("最小化") }.performClick()
                assertEquals(View.GONE, frame.visibility)
                layer.descendants.first { it.contentDescription == "恢复窗口 独立页面" }.performClick()
                assertEquals(View.VISIBLE, frame.visibility)
                val button = prompt.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                button.isEnabled = false
                assertFalse(button.isEnabled)
                button.isEnabled = true
                button.setOnClickListener { button.isEnabled = false }
                button.performClick()
                assertSame(layer, frame.parent)
                prompt.cancel()
                assertEquals(count, layer.childCount)
                assertEquals(1, cancelled)
                assertEquals(1, closed)
                web = android.webkit.WebView(activity)
                activity.root.addView(web, FrameLayout.LayoutParams(240, 180))
                web.settings.javaScriptEnabled = true
                web.webChromeClient = AppWindowChromeClient()
                web.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: android.webkit.WebView, url: String) { loaded.countDown() }
                }
                web.loadDataWithBaseURL("https://example.invalid", "<p>test</p>", "text/html", "utf-8", null)
            }
            assertTrue(loaded.await(10, java.util.concurrent.TimeUnit.SECONDS))
            scenario.onActivity {
                web.evaluateJavascript("confirm('窗口确认')") { result -> value = result; answer.countDown() }
            }
            val end = SystemClock.uptimeMillis() + 5000
            while (answer.count != 0L && SystemClock.uptimeMillis() < end) {
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val layer = activity.findViewById<FrameLayout>(android.R.id.content)
                    val frame = layer.descendants.filterIsInstance<BorderlessDesktopWindow>().firstOrNull()
                    frame?.descendants?.filterIsInstance<android.widget.Button>()?.firstOrNull { it.text == "确定" }?.performClick()
                }
                SystemClock.sleep(30)
            }
            assertEquals("true", value)
            val script = context.assets.open("app-window.js").bufferedReader().use { it.readText() }
            val checked = java.util.concurrent.CountDownLatch(1)
            scenario.onActivity {
                web.evaluateJavascript(script + """
                    ;(() => {
                      const d = document.createElement("dialog")
                      document.body.append(d)
                      document.documentElement.dataset.displayMode = "Desktop"
                      showAppWindow(d)
                      if (!d.open || d.matches(":modal")) return false
                      d.querySelector("button").click()
                      if (d.style.visibility !== "hidden") return false
                      document.querySelector(".app-window-restore").click()
                      if (d.style.visibility !== "visible") return false
                      d.close()
                      const m = document.createElement("dialog")
                      document.body.append(m)
                      document.documentElement.dataset.displayMode = "Android"
                      showAppWindow(m)
                      const mobile = m.matches(":modal")
                      m.close()
                      return mobile
                    })()
                """.trimIndent()) { result -> value = result; checked.countDown() }
            }
            assertTrue(checked.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("true", value)
            scenario.onActivity { activity ->
                activity.root.removeView(web)
                web.destroy()
            }
        }
    }

    @Test
    fun desktopChoicesAndCompactPickersKeepWorkspaceVisible() = withDesktop {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var frame: BorderlessDesktopWindow
            lateinit var options: List<android.widget.RadioButton>
            lateinit var picker: DesktopMaterialDialogHandle
            var selected = -1
            scenario.onActivity { activity ->
                AppWindowDialog(activity).setTitle("更新通道")
                    .setDesktopHint("稳定通道只接收正式版。测试通道也会收到预发布版本。")
                    .setSingleChoiceItems(arrayOf("稳定", "测试（含 alpha、beta）"), 0) { dialog, index ->
                        selected = index
                        dialog.dismiss()
                    }.setNegativeButton("取消", null).show()
                frame = activity.widgetOwner.columnViews.values.filterIsInstance<BorderlessDesktopWindow>()
                    .single { it.descendants.any { child -> child is android.widget.RadioButton } }
                options = frame.descendants.filterIsInstance<android.widget.RadioButton>().toList()
                assertEquals(2, options.size)
                assertTrue(options.first().isChecked)
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(600)
            scenario.onActivity { activity ->
                val layer = activity.widgetOwner.windowLayer
                assertSame(layer, frame.parent)
                assertTrue(frame.width in 1 until layer.width && frame.height in 1 until layer.height)
                assertTrue(options.all { it.isShown && it.width > frame.width / 2 })
                assertNotEquals(options.first().currentTextColor, options.last().currentTextColor)
            }
            val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            context.openFileOutput("desktop-choices.png", Context.MODE_PRIVATE).use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            image.recycle()
            scenario.onActivity { activity ->
                options.last().performClick()
                assertEquals(1, selected)
                val layer = activity.widgetOwner.windowLayer
                val density = activity.resources.displayMetrics.density
                val w = minOf(layer.width, (580 * density).toInt())
                val h = minOf(layer.height, (420 * density).toInt())
                layer.layout(0, 0, w, h)
                val panel = FrameLayout(activity)
                picker = activity.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                    title = "选择文件", content = panel, preferredWidthDp = 1000, preferredHeightDp = 680,
                    compactFullscreen = true, contentFillsDialog = true,
                ))
                frame = generateSequence(panel as View?) { it.parent as? View }
                    .filterIsInstance<BorderlessDesktopWindow>().first()
                val bounds = frame.currentBounds()
                assertTrue("initial picker bounds $bounds, layer $w x $h", bounds.width() < w && bounds.height() < h)
                assertTrue(frame.clipToOutline)
                layer.layout(0, 0, (w * 0.8f).toInt(), (h * 0.8f).toInt())
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val layer = activity.widgetOwner.windowLayer
                val bounds = frame.currentBounds()
                assertTrue("resized picker bounds $bounds", bounds.width() < layer.width && bounds.height() < layer.height)
                picker.dismiss()
            }
        }
    }

    @Test
    fun promptsFollowTheActiveWindowMode() {
        for (mode in listOf(DesktopDisplayMode.Desktop, DesktopDisplayMode.Android)) withDesktop(mode) {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                var clicks = 0
                var closed = 0
                scenario.onActivity { activity ->
                    val body = View(activity)
                    val dialog = AppWindowDialog(android.view.ContextThemeWrapper(activity, R.style.AppTheme))
                        .setTitle("窗口模式")
                        .setView(body)
                        .setPositiveButton("完成") { _, _ -> clicks++ }
                    dialog.setOnDismissListener { closed++ }
                    dialog.show()
                    val desktop = mode == DesktopDisplayMode.Desktop
                    assertEquals(desktop, body.rootView === activity.window.decorView)
                    if (desktop) {
                        val frame = generateSequence(body as View?) { it.parent as? View }
                            .filterIsInstance<BorderlessDesktopWindow>().first()
                        assertTrue(frame.clipToOutline)
                        assertTrue(frame.visibleCornerRadius() > activity.resources.displayMetrics.density * 2)
                    }
                    assertEquals(desktop, generateSequence(body as View?) { it.parent as? View }
                        .any { it is BorderlessDesktopWindow })
                    dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
                }
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                val end = SystemClock.uptimeMillis() + 3000
                while (closed == 0 && SystemClock.uptimeMillis() < end) {
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(16)
                }
                assertEquals(1, clicks)
                assertEquals(1, closed)
            }
        }
    }

    @Test
    fun chromeRebuildKeepsAppliedModeUntilSelectionIsCommitted() = withDesktop(DesktopDisplayMode.Android) {
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val before = Configuration(activity.resources.configuration)
                activity.onboardingSelectDisplayMode(DesktopDisplayMode.Desktop)
                assertEquals(DesktopDisplayMode.Desktop, activity.onboardingSelectedMode)
                assertEquals("Selecting a draft must not persist it", DesktopDisplayMode.Android,
                    DesktopCustomizationStore(activity).displayMode())
                MainActivity::class.java.getDeclaredMethod("rebuildDesktopChrome")
                    .apply { isAccessible = true }.invoke(activity)
                val state = MainActivity::class.java.getDeclaredField("customization").apply { isAccessible = true }
                assertEquals("Refreshing chrome must not commit a pending mode selection",
                    DesktopDisplayMode.Android, (state.get(activity) as DesktopCustomization).displayMode)
                assertEquals(before.densityDpi, activity.resources.configuration.densityDpi)
                assertEquals(before.fontScale, activity.resources.configuration.fontScale, 0.001f)
                assertEquals(DesktopDisplayMode.Android, DesktopCustomizationStore(activity).displayMode())
                activity.onboardingMarkComplete()
                assertEquals("Finishing must persist the selected mode", DesktopDisplayMode.Desktop,
                    DesktopCustomizationStore(activity).displayMode())
            }
        }
    }

    @Test
    fun immediateReturnToMobileSupersedesPendingDesktopCapture() = withDesktop(DesktopDisplayMode.Android) {
        org.junit.Assume.assumeFalse("Scene capture requires enabled motion", AppMotion.reducedMotion(context))
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            var density = 0
            var font = 0f
            var deferredCapture = false
            lateinit var identity: MainActivity
            scenario.onActivity { activity ->
                assertTrue(activity.window.decorView.width > 0)
                density = activity.resources.configuration.densityDpi
                font = activity.resources.configuration.fontScale
                identity = activity
                val store = DesktopCustomizationStore(activity)
                val original = store.load()
                val apply = MainActivity::class.java.getDeclaredMethod(
                    "applyDesktopCustomization", DesktopCustomization::class.java,
                ).apply { isAccessible = true }
                // Both requests run before the main thread can receive PixelCopy's callback.
                val desktop = original.copy(displayMode = DesktopDisplayMode.Desktop)
                store.save(desktop)
                apply.invoke(activity, desktop)
                deferredCapture = activity.resources.configuration.densityDpi == density &&
                    activity.resources.configuration.fontScale == font
                val mobile = original.copy(displayMode = DesktopDisplayMode.Android)
                store.save(mobile)
                apply.invoke(activity, mobile)
            }
            org.junit.Assume.assumeTrue("Async capture requires a drawn window; locked-screen fallback is a separate test", deferredCapture)
            // Allow the real capture callback and following chrome/layout work to settle.
            Thread.sleep(1_000)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                assertSame("Switching back must retain the same Activity", identity, activity)
                assertEquals(DesktopDisplayMode.Android, DesktopCustomizationStore(activity).displayMode())
                val mode = MainActivity::class.java.getDeclaredField("customization").apply { isAccessible = true }
                assertEquals(DesktopDisplayMode.Android, (mode.get(activity) as DesktopCustomization).displayMode)
                assertEquals("An old capture must not reapply desktop density", density, activity.resources.configuration.densityDpi)
                assertEquals("An old capture must not reapply desktop font", font, activity.resources.configuration.fontScale, 0.001f)
            }
        }
    }

    @Test
    fun missingBackingSurfaceStillAppliesRequestedState() = withDesktop(DesktopDisplayMode.Android) {
        org.junit.Assume.assumeFalse("Capture failure requires enabled motion", AppMotion.reducedMotion(context))
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                // A never-shown Dialog has a Window but deliberately has no backing Surface.
                val dialog = Dialog(activity)
                val window = requireNotNull(dialog.window)
                window.decorView
                val root = FrameLayout(activity).apply { layout(0, 0, 100, 100) }
                val transition = DesktopModeTransition(window, root)
                var applied = 0
                try {
                    transition.change { applied++ }
                    assertEquals("A missing Surface must not prevent the requested state from applying", 1, applied)
                } finally {
                    transition.dispose()
                    dialog.dismiss()
                }
            }
        }
    }

    @Test
    fun completingModeSelectionActivatesTheDesktopItemsProfile() = withDesktop(DesktopDisplayMode.Android) {
        val items = DesktopItemStore(context, DesktopItemStore.PROFILE_DESKTOP)
        val label = "显示模式配置档回归"
        items.load().filter { it.kind == DesktopItemKind.Folder && it.title == label }
            .forEach { items.deleteFolder(it.id) }
        val folder = items.addFolder(label, 0, 0)
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    assertNull(find(activity.window.decorView, label))
                    activity.onboardingSelectDisplayMode(DesktopDisplayMode.Desktop)
                    activity.onboardingMarkComplete()
                }
                val deadline = SystemClock.uptimeMillis() + 5_000
                var activated = false
                while (!activated && SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity { activity ->
                        activated = find(activity.window.decorView, label) != null
                        assertEquals(DesktopDisplayMode.Desktop, DesktopCustomizationStore(activity).displayMode())
                    }
                    if (!activated) Thread.sleep(80)
                }
                assertTrue("Choosing Desktop must activate its independent items profile", activated)
            }
        } finally { items.deleteFolder(folder) }
    }

    @Test
    fun inheritedPhoneConfigurationKeepsDesktopProfileAndChrome() = withDesktop {
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            // Candidate reading of the first batch failure: screen geometry may legitimately differ
            // while lockLandscape rotation converges. This test therefore settles before injecting;
            // the first failure had no configuration diff log, so the cause stays unproven.
            val deadline = SystemClock.uptimeMillis() + 10_000L
            var settled = false
            var lastState = "not sampled"
            while (!settled && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity { activity ->
                    val platform = readField<Context>(activity, "platformContext")
                    val mode = readField<DesktopCustomization>(activity, "customization").displayMode
                    val effective = GlobalUiScale.configuration(platform, GlobalUiScale.profile(platform, mode))
                    val applied = readField<Configuration?>(activity, "appliedShellConfiguration")
                    val resourcesConfig = activity.resources.configuration
                    settled = applied != null && applied.diff(effective) == 0 &&
                        resourcesConfig.densityDpi == effective.densityDpi &&
                        Math.abs(resourcesConfig.fontScale - effective.fontScale) < 0.001f
                    lastState = "mode=$mode applied=${describe(applied)} resources=${describe(Configuration(resourcesConfig))} " +
                        "platform=${describe(Configuration(platform.resources.configuration))} effective=${describe(effective)} " +
                        "diff=${applied?.diff(effective)?.let { "0x%x".format(it) }}"
                }
                if (!settled) SystemClock.sleep(100)
            }
            assertTrue("Activity must apply the current physical profile before the injection: $lastState", settled)

            scenario.onActivity { activity ->
                val dock = requireNotNull(find(activity.window.decorView, "androiddesktop-dock-launcher"))
                val before = Configuration(activity.resources.configuration)
                val platform = readField<Context>(activity, "platformContext")
                val mode = readField<DesktopCustomization>(activity, "customization").displayMode
                val effective = GlobalUiScale.configuration(platform, GlobalUiScale.profile(platform, mode))
                emitEvidence(
                    "CONFIG_BEFORE before=${describe(before)} platform=${describe(Configuration(platform.resources.configuration))} " +
                        "effective=${describe(effective)} appliedDiff=0x%x".format(
                            readField<Configuration>(activity, "appliedShellConfiguration").diff(effective),
                        ),
                )
                // Only the phone density/font travel here. Physical geometry stays equal, so dp must
                // scale inversely with the density the way the platform would recompute it.
                val phoneDensity = 280
                val incoming = Configuration(before).apply {
                    densityDpi = phoneDensity
                    fontScale = 1.7f
                    screenWidthDp = (before.screenWidthDp * before.densityDpi.toDouble() / phoneDensity).roundToInt()
                    screenHeightDp = (before.screenHeightDp * before.densityDpi.toDouble() / phoneDensity).roundToInt()
                    smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                }
                @Suppress("DEPRECATION")
                activity.resources.updateConfiguration(incoming, activity.resources.displayMetrics)
                activity.onConfigurationChanged(incoming)
                assertEquals(before.densityDpi, activity.resources.configuration.densityDpi)
                assertEquals(before.fontScale, activity.resources.configuration.fontScale, 0.001f)
                assertEquals(DesktopDisplayMode.Desktop, DesktopCustomizationStore(activity).displayMode())
                val appliedAfter = Configuration(activity.resources.configuration)
                emitEvidence(
                    "CONFIG_AFTER injected=${describe(incoming)} applied=${describe(appliedAfter)} " +
                        "geometryRetained=${appliedAfter.screenWidthDp == before.screenWidthDp && appliedAfter.screenHeightDp == before.screenHeightDp}",
                )
                assertSame("Unrelated global configuration must retain desktop chrome", dock,
                    find(activity.window.decorView, "androiddesktop-dock-launcher"))
            }
        }
    }

    @Test
    fun hidingWindowsDoesNotReleaseVisibleWorkspaceFont() = withDesktop {
        fun trace(stage: String, response: String = "none") {
            val font = runCatching { phoneFont().toString() }.getOrElse { "error:${it.javaClass.simpleName}" }
            val lease = runCatching {
                val value = context.contentResolver.call(Settings.Secure.CONTENT_URI, "GET_secure", "androiddesktop_font_lease_v1", Bundle())
                    ?.getString("value")
                if (value == null || value == "null") "null" else {
                    val parts = value.split('|')
                    if (parts.size == 2 && parts.all { it.toFloatOrNull()?.isFinite() == true }) value else "malformed"
                }
            }.getOrElse { "error:${it.javaClass.simpleName}" }
            emitEvidence("FONT_LEASE stage=$stage uptime=${SystemClock.uptimeMillis()} pid=${android.os.Process.myPid()} " +
                "lifecycle=no-test-activity font=$font lease=$lease core=$response")
        }
        trace("before-core")
        run {
            val core = PrivilegedCoreClient(context)
            val deadline = SystemClock.uptimeMillis() + 20_000
            while (!core.ping(350).success && SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
            val ready = core.ping()
            trace("core-ready", ready.response)
            assertTrue("Authorized Shizuku core did not become ready", ready.success)
            val released = core.setWorkspaceVisible(false, 1.35f)
            trace("baseline-released", released.response)
            assertTrue(released.success)
            val originalPhoneFont = phoneFont()
            val displays = ArrayList<Int>()
            try {
                val shown = core.setWorkspaceVisible(true, 1.35f)
                trace("workspace-true", shown.response)
                assertTrue(shown.success)
                repeat(2) {
                    val created = core.createTrustedDisplay(640, 480, 160, 60)
                    trace("display-create-$it", created.response)
                    assertTrue(created.response, created.success)
                    val display = requireNotNull(created.info).displayId
                    displays.add(display)
                    val profile = core.setDisplayProfile(display, 160, 1.35f)
                    trace("display-profile-$it", profile.response)
                    assertTrue(profile.success)
                }
                for (display in displays) {
                    val hidden = core.setDisplayVisible(display, false)
                    trace("display-hidden-$display", hidden.response)
                    assertTrue(hidden.success)
                }
                assertEquals("A focus handoff or built-in window must not restore the phone font",
                    1.35f, phoneFont(), 0.001f)
                val visible = core.setDisplayVisible(displays[1], true)
                trace("display-visible-${displays[1]}", visible.response)
                assertTrue(visible.success)
                assertEquals(1.35f, phoneFont(), 0.001f)
                val hidden = core.setWorkspaceVisible(false, 1.35f)
                trace("workspace-false", hidden.response)
                assertTrue(hidden.success)
                assertEquals("Leaving the workspace must restore the phone font",
                    originalPhoneFont, phoneFont(), 0.001f)
            } catch (failure: AssertionError) {
                trace("assertion-failed")
                throw failure
            } finally {
                for (display in displays) core.releaseTrustedDisplay(display)
                core.setWorkspaceVisible(false, 1.35f)
            }
        }
    }

    /**
     * Real two-window regression: focus ping-pong between settings and the Shizuku manager while
     * sending system volume keys, after the Activity itself has started the privileged core.
     *
     * Every window is opened through MainActivity.addWindow, focused through focusColumn, and must
     * reach a real rendered frame before the switch loop. Each switch asserts the persisted and
     * applied desktop mode, the density/font profile, the host Activity identity, and every window's
     * display and task id. Background windows may pause rendering, so only the focused window is
     * required to report launched at a given moment.
     */
    @Test
    fun focusAndVolumeKeepDesktopModeProfileAndRealWindowTasks() = withDesktop(DesktopDisplayMode.Android) {
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            var host: MainActivity? = null
            scenario.onActivity { host = it }
            val identity = requireNotNull(host)
            // User-reported path: the Activity attaches with the phone context, then switches to desktop.
            var mobileDpi = 0
            var mobileFont = 0f
            scenario.onActivity { activity ->
                mobileDpi = activity.resources.configuration.densityDpi
                mobileFont = activity.resources.configuration.fontScale
                activity.onboardingSelectDisplayMode(DesktopDisplayMode.Desktop)
                activity.onboardingMarkComplete()
            }
            val switched = awaitDesktopCommit(scenario, identity)
            emitEvidence(
                "MODE_SWITCH mobileDpi=$mobileDpi mobileFont=$mobileFont " +
                    "desktopDpi=${switched.densityDpi} desktopFont=${switched.fontScale}",
            )
            // The launched Activity owns core start; probing before it runs can never recover a cold core.
            awaitAuthorizedCore()

            val pending = openRealWindows(scenario)
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val originalVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            var originalVolumeStream = AudioManager.USE_DEFAULT_STREAM_TYPE
            var windows = emptyList<RealWindow>()
            val opened = mutableListOf<Int>()
            var bodyFailure: Throwable? = null
            try {
                scenario.onActivity { activity ->
                    originalVolumeStream = activity.volumeControlStream
                    activity.volumeControlStream = AudioManager.STREAM_MUSIC
                }
                // Open both fixtures and give each one a real first frame while it owns focus.
                windows = pending.map { window ->
                    opened += window.windowId
                    focusWindow(scenario, window.windowId)
                    awaitFocusedWindow(scenario, window.windowId, "open ${window.packageName}")
                    awaitFocusedFrame(scenario, window.windowId, window.packageName)
                }
                val baseline = appliedProfile(scenario)
                val presses = VOLUME_ROUNDS * windows.size
                repeat((audio.getStreamVolume(AudioManager.STREAM_MUSIC) + presses - maxVolume).coerceAtLeast(0)) {
                    pressVolumeKey(KeyEvent.KEYCODE_VOLUME_DOWN)
                }
                val volumeBeforePresses = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                captureUiEvidence("mode-focus-volume-before.png")

                repeat(VOLUME_ROUNDS) { round ->
                    windows.forEach { window ->
                        val stage = "round${round + 1}-${window.packageName}"
                        focusWindow(scenario, window.windowId)
                        awaitFocusedWindow(scenario, window.windowId, stage)
                        val refreshed = awaitFocusedFrame(scenario, window.windowId, window.packageName)
                        assertEquals("$stage changed the embedded display", window.displayId, refreshed.displayId)
                        assertEquals("$stage replaced the task", window.taskId, refreshed.taskId)
                        assertAppliedProfile(scenario, identity, baseline, stage)
                        pressVolumeKey(KeyEvent.KEYCODE_VOLUME_UP)
                        assertAppliedProfile(scenario, identity, baseline, "$stage+volume")
                        assertWindowIdentities(scenario, identity, windows, stage)
                    }
                    captureUiEvidence("mode-focus-volume-round${round + 1}.png")
                }

                val volumeAfterPresses = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                assertTrue(
                    "Volume keys must reach STREAM_MUSIC: $volumeBeforePresses -> $volumeAfterPresses (max=$maxVolume)",
                    volumeAfterPresses > volumeBeforePresses,
                )
                assertAppliedProfile(scenario, identity, baseline, "after-volume")
                assertWindowIdentities(scenario, identity, windows, "after-volume")
                captureUiEvidence("mode-focus-volume-after.png")
                emitEvidence(
                    "FOCUS_VOLUME_OK rounds=$VOLUME_ROUNDS switches=${VOLUME_ROUNDS * windows.size} " +
                        "dpi=${baseline.densityDpi} font=${baseline.fontScale} " +
                        "volume=$volumeBeforePresses->$volumeAfterPresses " +
                        "windows=${describeWindows(windows)}",
                )
            } catch (error: Throwable) {
                bodyFailure = error
                throw error
            } finally {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, originalVolume, 0)
                scenario.onActivity { it.volumeControlStream = originalVolumeStream }
                closeWindows(scenario, opened)
                var restored = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val restoreDeadline = SystemClock.uptimeMillis() + 3_000L
                while (restored != originalVolume && SystemClock.uptimeMillis() < restoreDeadline) {
                    SystemClock.sleep(100)
                    restored = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
                if (restored != originalVolume) {
                    val message = "Media volume not restored: expected=$originalVolume actual=$restored"
                    if (bodyFailure == null) fail(message) else emitEvidence(message)
                } else {
                    emitEvidence("VOLUME_RESTORED stream=MUSIC value=$restored")
                }
            }
        }
    }

    private data class PendingWindow(val windowId: Int, val packageName: String)

    private data class RealWindow(val windowId: Int, val packageName: String, val displayId: Int, val taskId: String)

    private data class AppliedProfile(val densityDpi: Int, val fontScale: Float)

    /** Waits for the production onboarding switch to commit the desktop profile on the same Activity. */
    private fun awaitDesktopCommit(scenario: ActivityScenario<MainActivity>, identity: MainActivity): AppliedProfile {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        var mode: DesktopDisplayMode? = null
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { activity ->
                assertSame("Switching to desktop must keep the same host Activity", identity, activity)
                mode = readField<DesktopCustomization>(activity, "customization").displayMode
            }
            if (mode == DesktopDisplayMode.Desktop) return appliedProfile(scenario)
            SystemClock.sleep(100)
        }
        fail("Desktop mode never committed after the switch; current=$mode")
        error("unreachable")
    }

    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private fun emitEvidence(line: String) {
        Log.i("AndroiddesktopModeRegression", line)
        instrumentation.sendStatus(
            2,
            Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "$line\n")
                putString("evidence", line)
            },
        )
    }

    private fun captureUiEvidence(fileName: String) {
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "UiAutomation screenshot unavailable for $fileName"
        }
        val directory = File(requireNotNull(context.getExternalFilesDir(null)), "verification").apply { mkdirs() }
        val file = File(directory, fileName)
        file.outputStream().use { output ->
            assertTrue("Failed to encode $fileName", bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        bitmap.recycle()
        emitEvidence("VISUAL_FILE $fileName ${file.absolutePath} bytes=${file.length()}")
    }

    private fun awaitAuthorizedCore() {
        val core = PrivilegedCoreClient(context)
        val deadline = SystemClock.uptimeMillis() + 30_000L
        var last = "no ping"
        while (SystemClock.uptimeMillis() < deadline) {
            val ping = core.ping(500)
            last = ping.response
            if (ping.success) {
                emitEvidence("CORE_READY ${ping.response}")
                return
            }
            SystemClock.sleep(250)
        }
        fail("Activity-driven core start never became READY: $last")
    }

    private fun openRealWindows(scenario: ActivityScenario<MainActivity>): List<PendingWindow> {
        var pending = emptyList<PendingWindow>()
        scenario.onActivity { activity ->
            pending = listOf(EXTERNAL_SETTINGS, EXTERNAL_SHIZUKU).map { packageName ->
                try {
                    activity.packageManager.getApplicationInfo(packageName, 0)
                } catch (error: Exception) {
                    throw AssertionError("Required installed fixture $packageName is missing: ${error.message}")
                }
                addExternalWindow(activity, packageName)
            }
        }
        emitEvidence("REAL_WINDOWS_REQUESTED ${pending.joinToString { "${it.packageName}#${it.windowId}" }}")
        return pending
    }

    /** Runs inside a scenario action on the main thread and returns the allocated window id. */
    private fun addExternalWindow(activity: MainActivity, packageName: String): PendingWindow {
        val pm = activity.packageManager
        val label = pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()
            .ifBlank { packageName.substringAfterLast('.') }
        val app = DesktopApp(label, packageName, label.take(1), "Display mode regression")
        val addWindow = activity.javaClass.declaredMethods.first { method ->
            method.name == "addWindow" && method.parameterTypes.size >= 5 &&
                method.parameterTypes[0] == DesktopApp::class.java &&
                method.parameterTypes[1] == DisplayMode::class.java
        }.apply { isAccessible = true }
        val before = readField<Int>(activity, "windowSeq")
        val args = arrayOfNulls<Any?>(addWindow.parameterCount)
        args[0] = app
        args[1] = DisplayMode.PrivilegedVirtualDisplay
        args[2] = "Display mode regression"
        args[3] = true
        addWindow.invoke(activity, *args)
        val after = readField<Int>(activity, "windowSeq")
        assertTrue("addWindow did not allocate a window id for $packageName", after > before)
        return PendingWindow(after - 1, packageName)
    }

    /** Waits on the session's own state and the core IPC; the Activity map is only touched on main. */
    private fun awaitFocusedFrame(
        scenario: ActivityScenario<MainActivity>,
        windowId: Int,
        packageName: String,
    ): RealWindow {
        val deadline = SystemClock.uptimeMillis() + REAL_WINDOW_TIMEOUT_MS
        var session: EmbeddedAppSurfaceView? = null
        var lastState: EmbeddedAppSurfaceView.State? = null
        while (SystemClock.uptimeMillis() < deadline) {
            if (session == null) {
                scenario.onActivity { activity ->
                    session = readField<Map<Int, EmbeddedAppSurfaceView>>(activity, "embeddedSessions")[windowId]
                }
            }
            val state = session?.currentState
            lastState = state
            if (state != null && state.terminalFailure) {
                fail("$packageName failed before its first frame: ${state.message}")
            }
            val displayId = state?.displayId
            if (state != null && state.launched && displayId != null) {
                val core = PrivilegedCoreClient(context)
                val task = core.taskStatus(displayId, packageName)
                assertTrue("$packageName task missing after launch: ${task.response}", task.success)
                val match = Regex("taskId=(\\d+)").find(task.response)
                assertTrue("$packageName taskId missing: ${task.response}", match != null)
                val window = RealWindow(windowId, packageName, displayId, requireNotNull(match).groupValues[1])
                emitEvidence(
                    "REAL_FRAME package=$packageName windowId=$windowId " +
                        "displayId=$displayId taskId=${window.taskId} state=${state.message}",
                )
                return window
            }
            SystemClock.sleep(120)
        }
        fail("$packageName never reached a rendered first frame: $lastState")
        error("unreachable")
    }

    private fun appliedProfile(scenario: ActivityScenario<MainActivity>): AppliedProfile {
        var profile: AppliedProfile? = null
        scenario.onActivity { activity ->
            val metrics = readField<android.util.DisplayMetrics>(activity, "appliedUiMetrics")
            profile = AppliedProfile(activity.resources.configuration.densityDpi, activity.resources.configuration.fontScale)
            assertEquals("Applied density must match the Activity resources", profile!!.densityDpi, metrics.densityDpi)
            assertEquals(
                "Applied font must match the Activity resources",
                profile!!.fontScale,
                readField<Float>(activity, "appliedUiFontScale"),
                0.001f,
            )
        }
        return requireNotNull(profile)
    }

    private fun assertAppliedProfile(
        scenario: ActivityScenario<MainActivity>,
        identity: MainActivity,
        baseline: AppliedProfile,
        stage: String,
    ) {
        scenario.onActivity { activity ->
            assertSame("$stage must keep the same host Activity", identity, activity)
            assertEquals(
                "$stage must keep the applied desktop mode",
                DesktopDisplayMode.Desktop,
                readField<DesktopCustomization>(activity, "customization").displayMode,
            )
            assertEquals(
                "$stage must keep the persisted desktop mode",
                DesktopDisplayMode.Desktop,
                DesktopCustomizationStore(activity).displayMode(),
            )
            assertEquals("$stage changed the density", baseline.densityDpi, activity.resources.configuration.densityDpi)
            assertEquals(
                "$stage changed the font scale",
                baseline.fontScale,
                activity.resources.configuration.fontScale,
                0.001f,
            )
            assertEquals(
                "$stage changed the recorded applied density",
                baseline.densityDpi,
                readField<android.util.DisplayMetrics>(activity, "appliedUiMetrics").densityDpi,
            )
            assertEquals(
                "$stage changed the recorded applied font",
                baseline.fontScale,
                readField<Float>(activity, "appliedUiFontScale"),
                0.001f,
            )
        }
        emitEvidence("$stage profile=stable mode=Desktop dpi=${baseline.densityDpi} font=${baseline.fontScale}")
    }

    private fun assertWindowIdentities(
        scenario: ActivityScenario<MainActivity>,
        identity: MainActivity,
        windows: List<RealWindow>,
        stage: String,
    ) {
        scenario.onActivity { activity ->
            assertSame("$stage must keep the same host Activity", identity, activity)
            val sessions = readField<Map<Int, EmbeddedAppSurfaceView>>(activity, "embeddedSessions")
            val desktopWindows = readField<Map<Int, DesktopWindow>>(activity, "desktopWindows")
            windows.forEach { window ->
                val session = sessions[window.windowId]
                assertNotNull("$stage lost the session for ${window.packageName}", session)
                assertEquals(
                    "$stage changed the embedded display for ${window.packageName}",
                    window.displayId,
                    readField<PrivilegedCoreClient.TrustedDisplayInfo?>(requireNotNull(session), "sessionInfo")?.displayId,
                )
                assertEquals(
                    "$stage moved ${window.packageName} off the privileged display route",
                    DisplayMode.PrivilegedVirtualDisplay,
                    desktopWindows[window.windowId]?.displayMode,
                )
            }
        }
        val core = PrivilegedCoreClient(context)
        windows.forEach { window ->
            val status = core.taskStatus(window.displayId, window.packageName)
            assertTrue("$stage lost the task for ${window.packageName}: ${status.response}", status.success)
            assertEquals(
                "$stage replaced the task for ${window.packageName}: ${status.response}",
                window.taskId,
                Regex("taskId=(\\d+)").find(status.response)?.groupValues?.get(1),
            )
        }
        emitEvidence("$stage windows=stable ${describeWindows(windows)}")
    }

    private fun describeWindows(windows: List<RealWindow>): String = windows.joinToString(",") {
        "${it.packageName}#${it.windowId}@display${it.displayId}/task${it.taskId}"
    }

    private fun focusWindow(scenario: ActivityScenario<MainActivity>, windowId: Int) {
        scenario.onActivity { activity ->
            activity.javaClass
                .getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, RectF::class.java)
                .apply { isAccessible = true }
                .invoke(activity, windowId, null)
        }
    }

    private fun awaitFocusedWindow(scenario: ActivityScenario<MainActivity>, windowId: Int, stage: String) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        var focused: Int? = null
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { activity ->
                focused = readField<NiriStyleWindowManager>(activity, "niriManager").snapshot().focusedWindowId
                    .takeIf { it >= 0 }
            }
            if (focused == windowId) {
                emitEvidence("FOCUS_APPLIED stage=$stage windowId=$windowId")
                return
            }
            SystemClock.sleep(80)
        }
        fail("$stage never became the focused workspace window; focused=$focused")
    }

    private fun pressVolumeKey(keyCode: Int) {
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        SystemClock.sleep(450)
    }

    private fun closeWindows(scenario: ActivityScenario<MainActivity>, windowIds: List<Int>) {
        if (windowIds.isEmpty()) return
        scenario.onActivity { activity ->
            val removeColumn = activity.javaClass.declaredMethods
                .first { it.name == "removeColumn" && it.parameterTypes.size == 1 }
                .apply { isAccessible = true }
            windowIds.forEach { id -> removeColumn.invoke(activity, id) }
        }
        SystemClock.sleep(600)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(instance: Any, name: String): T {
        val field = instance.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(instance) as T
    }

    private companion object {
        const val EXTERNAL_SETTINGS = "com.android.settings"
        const val EXTERNAL_SHIZUKU = "moe.shizuku.privileged.api"
        const val REAL_WINDOW_TIMEOUT_MS = 60_000L
        const val VOLUME_ROUNDS = 2
    }

    private fun withDesktop(initialMode: DesktopDisplayMode = DesktopDisplayMode.Desktop, block: () -> Unit) {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val ui = context.getSharedPreferences("androiddesktop_ui", Context.MODE_PRIVATE)
        val oldFont = ui.getInt("desktop_font_percent", 100)
        val oldMobileFont = ui.getInt("mobile_font_percent", 100)
        val oldDesktopScale = ui.getInt("desktop_scale_percent", 100)
        val oldMobileScale = ui.getInt("mobile_scale_percent", 80)
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        store.save(original.copy(displayMode = initialMode,
            privilegeChannel = DesktopPrivilegeChannel.ShizukuSui))
        assertTrue(ui.edit().putInt("desktop_font_percent", 135).putInt("mobile_font_percent", 100)
            .putInt("desktop_scale_percent", 100).putInt("mobile_scale_percent", 80).commit())
        assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
        try { block() } finally {
            store.save(original)
            assertTrue(ui.edit().putInt("desktop_font_percent", oldFont).putInt("mobile_font_percent", oldMobileFont)
                .putInt("desktop_scale_percent", oldDesktopScale).putInt("mobile_scale_percent", oldMobileScale).commit())
            val edit = onboarding.edit()
            if (hadOnboarding) edit.putBoolean("onboarding_complete_v1", oldOnboarding)
            else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    private fun phoneFont(): Float = requireNotNull(context.contentResolver.call(
        Settings.System.CONTENT_URI, "GET_system", Settings.System.FONT_SCALE, Bundle()))
        .getString("value")?.toFloat() ?: 1f

    private fun find(view: View, description: String): View? {
        if (view.contentDescription?.toString() == description) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            find(view.getChildAt(index), description)?.let { return it }
        }
        return null
    }

    private fun describe(config: Configuration?): String = if (config == null) {
        "null"
    } else {
        "dpi=${config.densityDpi} font=${config.fontScale} ${config.screenWidthDp}x${config.screenHeightDp}dp " +
            "smallest=${config.smallestScreenWidthDp} orient=${config.orientation} uiMode=${config.uiMode and Configuration.UI_MODE_NIGHT_MASK}"
    }
}
