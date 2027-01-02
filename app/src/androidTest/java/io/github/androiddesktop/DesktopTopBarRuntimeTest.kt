package io.github.androiddesktop

import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupMenu
import com.google.android.material.button.MaterialButton
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class DesktopTopBarRuntimeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val apps = listOf(
        DesktopApp("文件", "io.github.androiddesktop.internal.files", "", ""),
        DesktopApp("浏览器", "io.github.androiddesktop.internal.browser", "", ""),
        DesktopApp("设置", "io.github.androiddesktop.internal.settings", "", ""),
    )

    @Test
    fun hegimiSkinnedFirstFrame() {
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".nyxurirail"))
        val store = DesktopCustomizationStore(context)
        val previous = store.load()
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val completed = prefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)
        prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        store.save(DesktopCustomization.Default.copy(displayMode = DesktopDisplayMode.Desktop, lockLandscape = false))
        try {
            withMigrationWindow { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity { host = readField(it, "desktopHost") }
                await("workspace") { onMainValue { host.workspaceStarted && host.windowLayer.width > 0 } }
                onMain {
                    for (intro in listOf("壁纸支持", "窗口资源策略", "运行区规则", "材质说明")) {
                        check(SettingsSearch.find(context, intro, DesktopDisplayMode.Desktop).none { it.anchor == intro })
                    }
                    host.addWindow(host.agentApp(), DisplayMode.PlaceholderSurface, "")
                }
                val samples = mutableListOf<String>()
                var first = ""
                val deadline = SystemClock.uptimeMillis() + 20_000L
                while (first.isEmpty() && SystemClock.uptimeMillis() < deadline) {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    onMain {
                        val panel = host.agentPanels.values.firstOrNull()
                        if (panel == null) {
                            if (samples.isEmpty()) samples.add("waiting for panel")
                            latch.countDown()
                        } else {
                            val web = readField<android.webkit.WebView>(panel, "webView")
                            web.evaluateJavascript("""(function(){
                              const root=document.documentElement;
                              if (!document.querySelector('#input')) return 'loading';
                              return [getComputedStyle(document.body).opacity, root.dataset.prefTheme,
                                  root.dataset.windowBackdrop, root.dataset.displayMode,
                                  visualViewport.scale*devicePixelRatio, document.readyState,
                                  root.hasAttribute('data-opening'), innerWidth].join(',');
                            })()""") {
                                val sample = it.trim('"')
                                if (samples.lastOrNull() != sample) samples.add(sample)
                                if (sample.startsWith("1,")) first = sample
                                latch.countDown()
                            }
                        }
                    }
                    latch.await(1, java.util.concurrent.TimeUnit.SECONDS)
                    if (first.isEmpty()) SystemClock.sleep(16)
                }
                java.io.File(context.filesDir, "rail-hegimi.txt").writeText(samples.joinToString("\n"))
                check(first.isNotEmpty()) { samples.takeLast(4).joinToString() }
                val parts = first.split(',')
                check(parts[1].isNotEmpty() && parts[2] == "builtin" && parts[3] == "Desktop") { first }
                val profile = GlobalUiScale.profile(context.applicationContext, DesktopDisplayMode.Desktop)
                assertEquals(profile.densityDpi / 160.0, parts[4].toDouble(), 0.03)
            }
        } finally {
            store.save(previous)
            prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, completed).apply()
        }
    }

    @Test
    fun nyxuriBarVariants() {
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".nyxurirail"))
        val store = DesktopCustomizationStore(context)
        val previous = store.load()
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val completed = prefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)
        val base = DesktopCustomization.Default.copy(displayMode = DesktopDisplayMode.Desktop, lockLandscape = false)
        prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        store.save(base)
        try {
            withMigrationWindow { scenario ->
                lateinit var activity: MainActivity
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    activity = it
                    host = readField(it, "desktopHost")
                }
                fun bar() = readField<DesktopTopBarLayout>(activity, "finderBar")
                fun task(app: DesktopApp): View? = bar().findViewWithTag("topbar-running-${app.instanceKey}")
                fun capture(view: View, name: String, height: Int = view.height) {
                    val bitmap = android.graphics.Bitmap.createBitmap(view.width, height, android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bitmap)
                    canvas.drawColor(Material3Tokens.SurfaceContainerLowest)
                    view.draw(canvas)
                    java.io.File(context.filesDir, "rail-$name.png").outputStream().use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    bitmap.recycle()
                }
                await("desktop") { onMainValue { host.workspaceStarted && host.windowLayer.width > 0 } }
                val browser = host.browserApp()
                val settings = host.settingsApp()
                onMain {
                    host.addWindow(settings, DisplayMode.PlaceholderSurface, "")
                    host.addWindow(browser, DisplayMode.PlaceholderSurface, "")
                }
                await("two running apps") { onMainValue {
                    task(browser)?.isShown == true && task(settings)?.isShown == true && (task(browser)?.width ?: 0) > 0
                } }
                onMain { requireNotNull(task(settings)).performClick() }
                await("task switch") { onMainValue { focusedIdentity(activity) == settings.instanceKey } }
                onMain { requireNotNull(task(browser)).performClick() }
                await("browser focused") { onMainValue { focusedIdentity(activity) == browser.instanceKey && host.browserPanels.isNotEmpty() } }
                val profile = GlobalUiScale.profile(context.applicationContext, DesktopDisplayMode.Desktop)
                var measured = ""
                await("browser shell profile") {
                    val reply = java.util.concurrent.CountDownLatch(1)
                    onMain {
                        val shell = readField<WebAppShellHost>(host.browserPanels.values.first(), "shell")
                        shell.view.evaluateJavascript("""(function() {
                            const v=window.visualViewport, toolbar=document.querySelector('.browser-toolbar');
                            if (!toolbar || !window.androidDesktopDisplayProfile || !v) return '';
                            return [v.width, v.scale * devicePixelRatio, toolbar.offsetHeight, toolbar.scrollWidth, toolbar.clientWidth].join(',');
                        })()""") {
                            measured = it.trim('"')
                            reply.countDown()
                        }
                    }
                    reply.await(1, java.util.concurrent.TimeUnit.SECONDS) && measured.contains(',')
                }
                onMain {
                    val shell = readField<WebAppShellHost>(host.browserPanels.values.first(), "shell")
                    val metrics = measured.split(',').map(String::toDouble)
                    val expected = profile.densityDpi / 160.0
                    java.io.File(context.filesDir, "rail-profile.txt").writeText("viewport,density,height,scrollWidth,clientWidth\n$measured\nwidthPx=${shell.view.width},expected=$expected,textZoom=${shell.view.settings.textZoom}")
                    capture(shell.view, "browser", minOf(shell.view.height, (320 * expected).roundToInt()))
                    assertEquals(expected, metrics[1], 0.03)
                    assertEquals(shell.view.width.toDouble(), metrics[0] * expected, 3.0)
                    assertTrue(metrics[3] <= metrics[4] + 1)
                    assertEquals((profile.fontScale * 100).roundToInt(), shell.view.settings.textZoom)
                }
                for (style in listOf(DesktopTopBarLayoutStyle.TripleSection, DesktopTopBarLayoutStyle.FullWidth,
                        DesktopTopBarLayoutStyle.Floating, DesktopTopBarLayoutStyle.Framed)) {
                    if (style != DesktopTopBarLayoutStyle.TripleSection) {
                        val widgets = TopBarWidgets(
                            face = if (style == DesktopTopBarLayoutStyle.Floating) BarFace.Capsule else BarFace.Flat,
                            modes = mapOf(BarWidget.Network to BarReadout.Always, BarWidget.Bluetooth to BarReadout.Hidden,
                                BarWidget.Microphone to BarReadout.Icon))
                        val changed = base.copy(finderLayoutStyle = style, barWidgets = widgets, finderShowBattery = true)
                        store.save(changed)
                        assertEquals(widgets, store.load().barWidgets)
                        onMain { host.applyDesktopCustomization(changed) }
                    }
                    await("visible $style") { onMainValue {
                        val view = bar()
                        view.layoutStyle == style && view.isShown && view.translationY == 0f && !view.isLayoutRequested &&
                            task(browser)?.width?.let { it > 0 } == true
                    } }
                    onMain {
                        val view = bar()
                        val wifi = view.findViewWithTag<View>("topbar-Network")
                        val bluetooth = view.findViewWithTag<View>("topbar-Bluetooth")
                        val running = requireNotNull(task(browser))
                        capture(view, style.name)
                        assertTrue(running.isShown && wifi.isShown)
                        assertTrue(abs(view.center.left + view.center.right - view.width - view.paddingLeft + view.paddingRight) <= 2)
                        assertTrue(view.startPill.right + view.row.left <= view.center.left)
                        assertTrue(view.controlsPill.left + view.row.left >= view.center.right)
                        fun centerY(item: View): Int {
                            val pos = IntArray(2)
                            item.getLocationInWindow(pos)
                            return pos[1] + item.height / 2
                        }
                        assertTrue(abs(centerY(running) - centerY(wifi)) <= 1)
                        if (style == DesktopTopBarLayoutStyle.TripleSection) {
                            check(bluetooth.isShown)
                            check(view.findViewWithTag<View>("topbar-Performance") == null)
                            check(view.findViewWithTag<View>("topbar-ControlCenter").isShown)
                        } else {
                            check(bluetooth == null)
                            check(wifi.width > wifi.height)
                        }
                    }
                }
                onMain {
                    val view = bar()
                    val width = (400 * view.resources.displayMetrics.density).roundToInt()
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(view.height, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, view.measuredHeight)
                    capture(view, "narrow")
                    assertTrue(requireNotNull(task(browser)).isShown)
                    check(view.findViewWithTag<View>("topbar-status-overflow").isShown)
                    assertTrue(view.controlsPill.left + view.row.left >= view.center.right)
                }
            }
        } finally {
            store.save(previous)
            prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, completed).apply()
        }
    }

    private fun withIslandDesktop(
        configure: (DesktopCustomization) -> DesktopCustomization = { it },
        check: (MainActivity, DesktopCustomizationStore, DesktopSystemUiController) -> Unit,
    ) {
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".nyxuribar") || context.packageName.endsWith(".fitkeys"))
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val completed = prefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)
        prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        store.save(configure(original.copy(displayMode = DesktopDisplayMode.Desktop, finderEnabled = true,
            windowMode = DesktopWindowMode.Rules, lockLandscape = false)))
        try {
            withMigrationWindow { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                await("mounted bar") { onMainValue {
                    readField<View?>(activity, "finderBar")?.let { it.isShown && it.width > 0 } == true
                } }
                check(activity, store, readField(activity, "desktopSystemUi"))
            }
        } finally {
            store.save(original)
            prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, completed).apply()
        }
    }

    private fun DesktopLiveIsland.tapIsland(fraction: Float) {
        val island = this
        val xy = IntArray(2)
        onMain {
            island.view.getLocationOnScreen(xy)
            xy[0] += (island.view.width * fraction).roundToInt()
            xy[1] += island.view.height / 2
        }
        val start = SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                xy[0].toFloat(), xy[1].toFloat(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try {
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
    }

    @Test
    fun islandVolumeTap() = withIslandDesktop { activity, _, controller ->
        val island = readField<DesktopLiveIsland>(controller, "liveIsland")
        val bar = readField<View>(activity, "finderBar")
        await("island ready") { onMainValue {
            bar.translationY == 0f && island.view.width > 0 && activity.hasWindowFocus()
        } }
        onMain {
            val signals = readField<NyxuriIslandSignals>(island, "signals")
            signals.javaClass.getDeclaredField("lastVolume").apply { isAccessible = true }.setInt(signals, -1)
            island.refreshLevels()
        }
        await("volume") { onMainValue { readField<View?>(island, "levelValue")?.isShown == true } }
        island.tapIsland(0.5f)
        await("volume expanded") { onMainValue {
            readField<View?>(controller, "dateTimeDashView")?.isShown == true
        } }
        onMain { controller.dismissTopBarPanel() }
        await("closed") { onMainValue { readField<View?>(controller, "dateTimeDashView") == null } }
    }

    @Test
    fun islandNotificationTap() = withIslandDesktop { activity, _, controller ->
        val island = readField<DesktopLiveIsland>(controller, "liveIsland")
        val bar = readField<View>(activity, "finderBar")
        await("island ready") { onMainValue {
            bar.translationY == 0f && island.view.width > 0 && activity.hasWindowFocus()
        } }
        onMain {
            controller.setWorkspaceVisible(false)
            val now = System.currentTimeMillis()
            island.update(listOf(DesktopNotificationRepository.Entry("tap", activity.packageName,
                "Androiddesktop", "下载完成", "项目文件", now, now, now, null))) { true }
        }
        await("notice") { onMainValue {
            readField<View?>(island, "noticeClock")?.isShown == true && readField<View?>(island, "leaving") == null
        } }
        island.tapIsland(0.5f)
        await("notification expanded") { onMainValue {
            readField<View?>(controller, "dateTimeDashView")?.isShown == true
        } }
    }

    @Test
    fun mobileAppInsets() {
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".nyxuribar"))
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val mobile = store.load(DesktopDisplayMode.Android)
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val completed = prefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)
        prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        store.save(mobile.copy(displayMode = DesktopDisplayMode.Android, navigationTakeoverEnabled = false,
            lockLandscape = false, mobileDockEnabled = false))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity { host = it.widgetOwner }
                await("mobile workspace") { onMainValue { host.workspaceStarted && host.windowLayer.width > 0 } }
                lateinit var panel: DesktopSettingsPanel
                onMain {
                    host.addWindow(host.settingsApp(), DisplayMode.PlaceholderSurface, "系统栏", allowDuplicate = true)
                    panel = host.settingsPanels.values.last()
                }
                await("mobile window placed") { onMainValue {
                    panel.isShown && panel.height > 0 && host.fullscreenFront &&
                        (panel.parent as View).height == host.rootLayer.height
                } }
                onMain {
                    val surface = panel.parent as HostedAppSurface
                    val safe = host.desktopSafeInsets
                    assertTrue("system bar insets", safe.top + safe.bottom > 0)
                    assertEquals(host.rootLayer.width, surface.width)
                    assertEquals(safe.top, panel.top)
                    assertEquals(surface.height - safe.bottom, panel.bottom)
                    val image = android.graphics.Bitmap.createBitmap(surface.width, surface.height, android.graphics.Bitmap.Config.ARGB_8888)
                    surface.draw(android.graphics.Canvas(image))
                    val x = surface.width / 2
                    val color = (panel.background as android.graphics.drawable.ColorDrawable).color
                    fun matches(y: Int) {
                        val pixel = image.getPixel(x, y)
                        for (shift in listOf(0, 8, 16, 24)) {
                            assertTrue("background at y=$y", abs(((color ushr shift) and 255) - ((pixel ushr shift) and 255)) <= 1)
                        }
                    }
                    if (safe.top > 0) matches(safe.top / 2)
                    if (safe.bottom > 0) matches(surface.height - 1 - safe.bottom / 2)
                    image.recycle()
                }
            }
        } finally {
            store.save(mobile)
            store.save(original)
            prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, completed).apply()
        }
    }

    @Test
    fun detailedBackgrounds() = withIslandDesktop { activity, _, _ ->
        val host = activity.widgetOwner
        val store = WindowAppearanceStore(activity)
        val top = SurfaceArea.Top
        val old = store.region(top, host.customization)
        val custom = store.overrides(top.key)
        val dock = store.region(SurfaceArea.Dock, host.customization)
        lateinit var panel: DesktopSettingsPanel
        onMain {
            host.addWindow(host.settingsApp(), DisplayMode.PlaceholderSurface, "外观", allowDuplicate = true)
            panel = host.settingsPanels.values.last()
            panel.openPage("Appearance")
        }
        fun group(key: String) = panel.findViewWithTag<ViewGroup>("appearance-" + key)
        await("area list") { onMainValue { (group(top.key)?.width ?: 0) > 0 } }
        try {
            onMain {
                val keys = SurfaceArea.entries.map { it.key } + host.builtinDesktopApps().map { it.packageName } + listOf("", STAGE_PACKAGE)
                for (key in keys.distinct()) {
                    val controls = requireNotNull(group(key)) { key }.descendants.toList()
                    assertTrue(key, controls.any { it is android.widget.HorizontalScrollView })
                    assertTrue(key, controls.any { it is android.widget.CompoundButton })
                    assertTrue(key, controls.any { it is SettingsSlider })
                }
                val strip = group(top.key).descendants.filterIsInstance<android.widget.HorizontalScrollView>().first()
                (strip.getChildAt(0) as ViewGroup).getChildAt(1).performClick()
                group(top.key).descendants.filterIsInstance<android.widget.CompoundButton>().first().performClick()
            }
            await("independent settings") { onMainValue {
                val current = WindowAppearanceStore(activity).region(top, host.customization)
                current.image == BUILT_IN_WALLPAPER_ID && current.blur != old.blur &&
                    store.region(SurfaceArea.Dock, host.customization) == dock && group(top.key).height > 0 &&
                    !group(top.key).isLayoutRequested
            } }
            onMain {
                val view = group(top.key)
                val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(image)
                canvas.drawColor(Material3Tokens.Surface)
                view.draw(canvas)
                java.io.File(activity.filesDir, "appearance-top.png").outputStream().use {
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
                image.recycle()
            }
        } finally {
            if (custom) store.save(top.key, old) else store.reset(top.key)
        }
    }

    @Test
    fun liveInboxDelivery() = withIslandDesktop { activity, _, controller ->
        val bar = readField<DesktopTopBarLayout>(activity, "finderBar")
        onMain { bar.findViewWithTag<View>("topbar-Notifications").performClick() }
        await("listener connected") { onMainValue {
            DesktopNotificationAccess.state(activity) == DesktopNotificationAccess.State.Connected
        } }
        val inbox = readField<NotificationInbox>(controller, "inbox")
        val marker = "DesktopInbox" + SystemClock.uptimeMillis()
        fun message() = DesktopNotificationRepository.snapshot().singleOrNull {
            it.packageName == "com.android.shell" && it.title == marker && it.text == marker
        }
        val command = "cmd notification post -t $marker $marker $marker"
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).use { it.readBytes() }
        try {
            await("system test notification received") { message() != null }
            await("live notification card") { onMainValue {
                val card = inbox.findViewWithTag<View>("inbox-group-com.android.shell")
                card != null && card.isShown && card.width > 0
            } }
        } finally {
            onMain { message()?.let { DesktopNotificationRepository.dismissVisible(listOf(it)) } }
        }
        await("live notification removal") { message() == null }
    }

    @Test
    fun fullWidthCenterAndControlsShareConnectedSurface() = withIslandDesktop(configure = {
        it.copy(finderLayoutStyle = DesktopTopBarLayoutStyle.FullWidth, finderConnectedRadiusDp = 23,
            barWidgets = TopBarWidgets(), finderSurfaceStyle = DesktopSurfaceStyle.Gaussian)
    }) { activity, _, controller ->
        val bar = readField<DesktopTopBarLayout>(activity, "finderBar")
        val popup = readField<Lazy<DmsConnectedPopout>>(controller, "topBarPopout\$delegate")
        val control = bar.findViewWithTag<View>("topbar-ControlCenter")
        await("full-width control center") { onMainValue {
            bar.layoutStyle == DesktopTopBarLayoutStyle.FullWidth && control.isShown && control.width > 0 &&
                bar.center.width > 0 && activity.hasWindowFocus()
        } }
        fun surface() = readField<View?>(popup.value, "surfaceView")
        fun awaitPanel(title: String) = await(title) { onMainValue {
            readField<String?>(controller, "activePanelTitle") == activity.desktopText(title) &&
                readField<android.animation.ValueAnimator?>(popup.value, "bodyAnimator") == null
        } }
        fun verifyJoin(name: String) {
            val rect = Rect()
            onMain {
                val view = requireNotNull(surface()) as ViewGroup
                val box = readField<android.graphics.RectF>(popup.value, "body")
                val r = readField<Float>(view, "radius")
                check(abs(r - 23f * bar.resources.displayMetrics.density) < 1f)
                val layer = view.getChildAt(0)
                check(layer.left <= box.left - r && layer.right >= box.right + r)
                val mask = android.graphics.Bitmap.createBitmap(view.width, (box.top + r + 2).toInt(),
                    android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(mask)
                view.draw(canvas)
                for (sign in listOf(-1, 1)) {
                    val edge = if (sign < 0) box.left else box.right
                    val x = (edge + sign * r * .4f).toInt()
                    check(android.graphics.Color.alpha(mask.getPixel(x, (box.top + r * .10f).toInt())) > 0)
                    check(android.graphics.Color.alpha(mask.getPixel(x, (box.top + r * .40f).toInt())) == 0)
                }
                mask.recycle()
                val pos = IntArray(2)
                view.getLocationInWindow(pos)
                rect.set(pos[0], pos[1] + (box.top - bar.surface.height).toInt().coerceAtLeast(0),
                    pos[0] + view.width, pos[1] + (box.top + 2 * r).toInt())
            }
            val image = android.graphics.Bitmap.createBitmap(rect.width(), rect.height(), android.graphics.Bitmap.Config.ARGB_8888)
            val done = java.util.concurrent.CountDownLatch(1)
            var result = -1
            android.view.PixelCopy.request(activity.window, rect, image, {
                result = it
                done.countDown()
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            check(done.await(4, java.util.concurrent.TimeUnit.SECONDS) && result == android.view.PixelCopy.SUCCESS)
            java.io.File(activity.filesDir, "join-$name.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
            image.recycle()
        }
        onMain { check(control.performClick()) }
        awaitPanel("控制中心")
        verifyJoin("control")
        lateinit var shared: View
        onMain {
            shared = requireNotNull(surface())
            check(bar.center.performClick())
        }
        awaitPanel("日期与时间")
        verifyJoin("clock")
        onMain {
            check(bar.findViewWithTag<View>("topbar-Notifications").performClick())
        }
        awaitPanel("通知中心")
        verifyJoin("notifications")
        onMain {
            check(surface() === shared)
            check(!readField<Boolean>(popup.value, "segmented"))
            check(readField<IslandContour?>(popup.value, "contour") == null)
            val radius = readField<Float>(popup.value, "radiusPx")
            check(kotlin.math.abs(radius - 23f * bar.resources.displayMetrics.density) < 0.5f)
            check(control.performClick())
        }
        awaitPanel("控制中心")
        onMain { check(surface() === shared) }
    }

    @Test
    fun islandInboxAndControlCenter() = withIslandDesktop(configure = {
        it.copy(finderLayoutStyle = DesktopTopBarLayoutStyle.TripleSection, finderSurfaceStyle = DesktopSurfaceStyle.Gaussian,
            surfaces = it.surfaces.copy(blurEnabled = true))
    }) { activity, _, controller ->
        val bar = readField<DesktopTopBarLayout>(activity, "finderBar")
        val island = readField<DesktopLiveIsland>(controller, "liveIsland")
        val popup = readField<Lazy<DmsConnectedPopout>>(controller, "topBarPopout\$delegate")
        val target = readField<FrameLayout>(controller, "blurTarget")
        fun panel() = readField<ViewGroup?>(popup.value, "contentHost")
        fun contour() = readField<IslandContour?>(popup.value, "contour")
        fun resting() = readField<android.animation.ValueAnimator?>(popup.value, "bodyAnimator") == null
        fun blurred() = panel()?.findViewWithTag<View>("topbar-panel-blur")?.let {
            it.isShown && it.isHardwareAccelerated && it.width == panel()?.width && it.height == panel()?.height
        } == true
        await("bar mounted") { onMainValue {
            bar.translationY == 0f && bar.center.width > 0 && activity.hasWindowFocus()
        } }
        val control = bar.findViewWithTag<View>("topbar-ControlCenter")
        val bell = bar.findViewWithTag<View>("topbar-Notifications")
        val frames = mutableListOf("phase,time,left,top,width,height,surfaceScale")
        val start = SystemClock.uptimeMillis()
        var phase = "opening"
        var smallest = Int.MAX_VALUE
        var largest = 0
        val captures = mutableListOf<Pair<Long, android.graphics.Bitmap>>()
        var copying = false
        val track = android.view.ViewTreeObserver.OnPreDrawListener {
            contour()?.let { current ->
                val box = readField<Rect>(current, "bounds")
                frames.add("$phase,${SystemClock.uptimeMillis() - start},${box.left},${box.top},${box.width()},${box.height()},${panel()?.scaleX}")
                if (phase == "opening" && !copying && captures.size < 35) {
                    val elapsed = SystemClock.uptimeMillis() - start
                    val p = requireNotNull(panel())
                    val xy = IntArray(2).also(p::getLocationInWindow)
                    val crop = Rect(xy[0], xy[1], xy[0] + p.width, xy[1] + (94 * bar.resources.displayMetrics.density).toInt())
                    val image = android.graphics.Bitmap.createBitmap(720, 96, android.graphics.Bitmap.Config.ARGB_8888)
                    copying = true
                    android.view.PixelCopy.request(activity.window, crop, image, { result ->
                        if (result == android.view.PixelCopy.SUCCESS) captures.add(elapsed to image)
                        else image.recycle()
                        copying = false
                    }, android.os.Handler(android.os.Looper.getMainLooper()))
                }
                smallest = minOf(smallest, box.width())
                largest = maxOf(largest, box.width())
            }
            true
        }
        val pattern = object : View(activity) {
            val paint = android.graphics.Paint()
            override fun onDraw(canvas: android.graphics.Canvas) {
                for (x in 0 until width step 14) {
                    paint.color = if (x % 28 == 0) 0xff637be6.toInt() else 0xffffb88f.toInt()
                    canvas.drawRect(x.toFloat(), 0f, x + 14f, height.toFloat(), paint)
                }
            }
        }
        fun capture(name: String, view: View) {
            val bounds = Rect()
            onMain {
                val xy = IntArray(2)
                view.getLocationInWindow(xy)
                bounds.set(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
            }
            val bitmap = android.graphics.Bitmap.createBitmap(bounds.width(), bounds.height(), android.graphics.Bitmap.Config.ARGB_8888)
            val done = java.util.concurrent.CountDownLatch(1)
            var result = -1
            android.view.PixelCopy.request(activity.window, bounds, bitmap, {
                result = it
                done.countDown()
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            check(done.await(4, java.util.concurrent.TimeUnit.SECONDS) && result == android.view.PixelCopy.SUCCESS)
            java.io.File(activity.filesDir, "inbox-$name.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
            bitmap.recycle()
        }
        try {
            onMain {
                check(bell.isShown && control.isShown)
                check(listOf(bar.surfaceStart, bar.surfaceCenter, bar.surfaceEnd).all { it is eightbitlab.com.blurview.CroppedBlurView })
                check(bar.controlsPill.background == null)
                controller.setWorkspaceVisible(false)
                target.addView(pattern, FrameLayout.LayoutParams(-1, -1))
                bar.viewTreeObserver.addOnPreDrawListener(track)
            }
            island.tapIsland(0.5f)
            await("expanded from capsule") { onMainValue { contour() != null && resting() && blurred() } }
            onMain {
                val box = readField<Rect>(requireNotNull(contour()), "bounds")
                check(box.width() == panel()?.width && box.height() == panel()?.height)
                check(smallest < largest && largest > bar.center.width)
                assertEquals(0f, bar.center.alpha, 0.001f)
                phase = "closing"
                controller.dismissTopBarPanel()
            }
            await("reverse capsule") { onMainValue {
                val shape = contour() ?: return@onMainValue false
                val before = Rect(readField<Rect>(shape, "bounds"))
                if (before.width() !in (bar.center.width + 2) until (largest - 4)) return@onMainValue false
                phase = "reopening"
                bar.center.performClick()
                assertSame(shape, contour())
                assertEquals(before, readField<Rect>(shape, "bounds"))
                true
            } }
            await("resumed") { onMainValue { resting() && blurred() && contour() != null } }
            island.tapIsland(0.5f)
            await("capsule restored") { onMainValue { panel() == null && bar.center.alpha == 1f } }
            onMain { control.performClick() }
            await("control center visible with blur") { onMainValue { resting() && blurred() && contour() == null } }
            onMain { bell.performClick() }
            await("inbox opened") { onMainValue { resting() && blurred() && readField<NotificationInbox?>(controller, "inbox") != null } }
            val inbox = readField<NotificationInbox>(controller, "inbox")
            val now = System.currentTimeMillis()
            val data = listOf("设计评审", "周会纪要", "项目资料", "下载完成", "日程提醒").mapIndexed { i, title ->
                val app = if (i < 3) activity.packageName else if (i == 3) "com.android.settings" else "android"
                val label = if (i < 3) "Androiddesktop" else if (i == 3) "文件" else "日历"
                val detail = listOf("新版桌面已准备好预览", "周五上午十点", "共享文件已更新", "春日摄影集.zip", "半小时后开始")[i]
                DesktopNotificationRepository.Entry("mock$i", app, label, title, detail,
                    now - i * 180000L, now, (10 - i).toLong(), null)
            }
            onMain { inbox.render(data, DesktopNotificationAccess.State.Connected, false) }
            fun inboxSettled() = onMainValue {
                val card = requireNotNull(panel())
                !AppMotion.isRunning(card) && !card.isLayoutRequested && inbox.height == card.height
            }
            instrumentation.waitForIdleSync()
            await("collapsed group height") { inboxSettled() }
            val foldedHeight = inbox.height
            capture("groups", inbox)
            onMain {
                val list = readField<android.widget.LinearLayout>(inbox, "list")
                assertEquals(3, list.childCount)
                check(list.getChildAt(0).findViewWithTag<View>("inbox-expand").performClick())
                check(list.getChildAt(0).isSelected)
            }
            await("expanded height") { inboxSettled() && inbox.height > foldedHeight }
            instrumentation.waitForIdleSync()
            capture("expanded", inbox)
            onMain { inbox.render(emptyList(), DesktopNotificationAccess.State.Connected, false) }
            instrumentation.waitForIdleSync()
            await("empty height") { inboxSettled() && inbox.height == (292 * inbox.resources.displayMetrics.density).roundToInt() }
            instrumentation.waitForIdleSync()
            capture("empty", inbox)
            onMain { controller.dismissTopBarPanel() }
            await("clean dismissal") { onMainValue { panel() == null } }
        } finally {
            onMain {
                bar.viewTreeObserver.removeOnPreDrawListener(track)
                target.removeView(pattern)
                controller.setWorkspaceVisible(true)
            }
            java.io.File(activity.filesDir, "inbox-contour.csv").writeText(frames.joinToString("\n"))
            java.util.zip.ZipOutputStream(java.io.File(activity.filesDir, "inbox-motion.zip").outputStream()).use { zip ->
                captures.forEachIndexed { i, (time, bitmap) ->
                    zip.putNextEntry(java.util.zip.ZipEntry("$i-$time.png"))
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, zip))
                    zip.closeEntry()
                    bitmap.recycle()
                }
            }
        }
    }

    @Test
    fun segmentedCardMotion() = withIslandDesktop { activity, _, controller ->
        val bar = readField<DesktopTopBarLayout>(activity, "finderBar")
        await("segmented layout") { onMainValue {
            bar.layoutStyle == DesktopTopBarLayoutStyle.TripleSection && bar.translationY == 0f &&
                bar.width > 0 && activity.hasWindowFocus()
        } }
        val button = bar.findViewWithTag<View>("topbar-Volume")
        val popup = readField<Lazy<DmsConnectedPopout>>(controller, "topBarPopout\$delegate")
        fun card() = readField<View?>(popup.value, "contentHost")
        fun overlay() = readField<View?>(popup.value, "overlay")
        fun y(view: View) = IntArray(2).also(view::getLocationInWindow)[1]
        fun x(view: View) = IntArray(2).also(view::getLocationInWindow)[0]
        fun settled() = controller.hasOpenTopBarPanel() && card()?.scaleX == 1f &&
            readField<android.animation.ValueAnimator?>(popup.value, "bodyAnimator") == null
        val density = bar.resources.displayMetrics.density
        val samples = mutableListOf<Pair<Long, android.graphics.Bitmap>>()
        val rows = mutableListOf("phase,ms,width,scale,alpha,offsetY,gap")
        var phase = "open"
        var peak = 0f
        var moved = false
        val start = SystemClock.uptimeMillis()
        val listener = android.view.ViewTreeObserver.OnPreDrawListener {
            val root = overlay()
            val panel = card()
            if (root != null && panel != null && panel.width > 0 && samples.size < 90) {
                val elapsed = SystemClock.uptimeMillis() - start
                val surface = bar.surfaceForAnchor(button)
                val gap = y(root) + panel.top - y(surface) - surface.height
                rows.add("$phase,$elapsed,${panel.width},${panel.scaleX},${panel.alpha},${panel.translationY},$gap")
                if (phase == "open") peak = maxOf(peak, panel.scaleX)
                if (phase != "switch" && (panel.translationY != 0f || gap < 7 * density ||
                    !bar.currentSectionEdges().contentEquals(bar.restingSectionEdges()))) moved = true
                if (phase != "switch" && (samples.lastOrNull()?.first ?: -10L) + 10 <= elapsed) {
                    val width = (410 * density).roundToInt()
                    val image = android.graphics.Bitmap.createBitmap(width, (286 * density).roundToInt(), android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(image)
                    canvas.drawColor(Material3Tokens.SurfaceContainerLowest)
                    canvas.translate(width - root.width.toFloat(), (y(root) - y(bar)).toFloat())
                    canvas.save()
                    canvas.translate((x(bar) - x(root)).toFloat(), (y(bar) - y(root)).toFloat())
                    bar.draw(canvas)
                    canvas.restore()
                    root.draw(canvas)
                    samples.add(elapsed to image)
                }
            }
            true
        }
        onMain {
            check(button.isShown && !AppMotion.reducedMotion(activity))
            button.performClick()
            check(requireNotNull(card()).scaleX < 1f)
            bar.viewTreeObserver.addOnPreDrawListener(listener)
        }
        try {
            await("spring settled") { onMainValue { settled() } }
            onMain {
                val panel = requireNotNull(card())
                check(readField<View?>(popup.value, "surfaceView") == null)
                check(panel.clipToOutline && panel.pivotY == 0f)
                val body = requireNotNull(panel.findViewWithTag<View>("topbar-panel-body"))
                check(body.isShown && body.width > 0 && body.height > 0)
                check(x(panel) >= x(bar) && x(panel) + panel.width <= x(bar) + bar.width)
                check(abs(x(panel) + panel.pivotX - x(button) - button.width / 2f) <= 2f)
                phase = "close"
                controller.dismissTopBarPanel()
            }
            await("reverse closing card") { onMainValue {
                val panel = card() ?: return@onMainValue false
                val scale = panel.scaleX
                if (scale !in 0.76f..0.99f) return@onMainValue false
                phase = "resume"
                button.performClick()
                assertSame(panel, card())
                assertEquals(scale, panel.scaleX, 0.001f)
                true
            } }
            await("reopened") { onMainValue { settled() } }
            onMain {
                phase = "switch"
                bar.center.performClick()
                check(readField<IslandContour?>(popup.value, "contour") != null)
            }
            await("island panel") { onMainValue { settled() } }
            onMain {
                check(readField<View?>(controller, "dateTimeDashView")?.isShown == true)
                controller.dismissTopBarPanel()
            }
            await("removed") { onMainValue { overlay() == null } }
        } finally {
            onMain { bar.viewTreeObserver.removeOnPreDrawListener(listener) }
            java.io.File(activity.filesDir, "nyxuri-cards.csv").writeText(rows.joinToString("\n"))
            java.util.zip.ZipOutputStream(java.io.File(activity.filesDir, "nyxuri-cards.zip").outputStream()).use { zip ->
                samples.forEachIndexed { i, (elapsed, image) ->
                    zip.putNextEntry(java.util.zip.ZipEntry("$i-$elapsed.png"))
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, zip))
                    zip.closeEntry()
                    image.recycle()
                }
            }
        }
        assertFalse("bar moved or gap collapsed", moved)
        assertTrue("missing spring overshoot $peak", peak > 1.001f)
    }

    @Test
    fun expandedIslandNavigation() = withIslandDesktop { activity, _, controller ->
        val island = readField<DesktopLiveIsland>(controller, "liveIsland")
        val bar = readField<View>(activity, "finderBar")
        await("island ready") { onMainValue {
            bar.translationY == 0f && island.view.width > 0 && activity.hasWindowFocus()
        } }
        var previous: View? = null
        for (edge in listOf(0.015f, 0.985f)) {
            island.tapIsland(edge)
            await("expanded from $edge") { onMainValue {
                val current = readField<View?>(controller, "dateTimeDashView")
                current !== previous && current?.isShown == true && controller.hasOpenTopBarPanel()
            } }
            onMain {
                previous = readField(controller, "dateTimeDashView")
                controller.dismissTopBarPanel()
            }
            await("island closed") { onMainValue { !controller.hasOpenTopBarPanel() } }
        }
        onMain {
            island.showBrightness(120)
            island.showBrightness(130)
        }
        await("brightness visible") { onMainValue { readField<View?>(island, "levelValue")?.isShown == true } }
        island.tapIsland(0.5f)
        await("expanded island") { onMainValue {
            readField<View?>(controller, "dateTimeDashView")?.let {
                it !== previous && it.isShown && it.width > 0 && controller.hasOpenTopBarPanel()
            } == true
        } }
        val dash = readField<ViewGroup>(controller, "dateTimeDashView")
        val tabs = readField<ViewGroup>(dash, "tabBar")
        val host = readField<ViewGroup>(dash, "pageHost")
        val frames = mutableListOf<Pair<Long, android.graphics.Bitmap>>()
        val start = SystemClock.uptimeMillis()
        var target = 0
        var direction = 0
        var bounced = false
        var staggered = false
        val listener = android.view.ViewTreeObserver.OnPreDrawListener {
            val page = host.getChildAt(target) as ViewGroup
            val indicator = readField<Float>(tabs, "indicatorPosition")
            if (direction * page.translationX < -1f && direction * (indicator - target) > 0f) bounced = true
            if (target == 0 && page.getChildAt(0).translationY < page.getChildAt(1).translationY) staggered = true
            val elapsed = SystemClock.uptimeMillis() - start
            if (frames.size < 90 && elapsed - (frames.lastOrNull()?.first ?: -40L) >= 32) {
                val scale = 400f / dash.width
                val bitmap = android.graphics.Bitmap.createBitmap(400, (dash.height * scale).roundToInt(),
                    android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(Material3Tokens.SurfaceContainerLowest)
                canvas.scale(scale, scale)
                dash.draw(canvas)
                frames.add(elapsed to bitmap)
            }
            true
        }
        onMain { dash.viewTreeObserver.addOnPreDrawListener(listener) }
        try {
            await("initial overview") { onMainValue { !AppMotion.isRunning(host) } }
            for (index in listOf(1, 2, 0)) {
                onMain {
                    direction = index.compareTo(target)
                    target = index
                    bounced = false
                    staggered = false
                    check(tabs.getChildAt(index).performClick())
                    check(direction * host.getChildAt(index).translationX > 0f)
                }
                await("tab $index settled") { onMainValue { !AppMotion.isRunning(host) } }
                onMain {
                    check(bounced && (index != 0 || staggered)) { "tab=$index rebound=$bounced stagger=$staggered" }
                    check((0..2).filter { host.getChildAt(it).isShown } == listOf(index))
                    check(host.getChildAt(index).translationX == 0f)
                }
            }
        } finally {
            onMain { dash.viewTreeObserver.removeOnPreDrawListener(listener) }
            val file = java.io.File(activity.filesDir, "expanded-island.zip")
            java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                frames.forEachIndexed { i, (elapsed, bitmap) ->
                    zip.putNextEntry(java.util.zip.ZipEntry("$i-$elapsed.png"))
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, zip))
                    zip.closeEntry()
                    bitmap.recycle()
                }
            }
        }
    }

    @Test
    fun islandPageTurns() = withIslandDesktop { activity, _, controller ->
        val context = instrumentation.targetContext
        val bar = readField<DesktopTopBarLayout>(activity, "finderBar")
        val island = readField<DesktopLiveIsland>(controller, "liveIsland")
        val pages = readField<FrameLayout>(island, "pageHost")
        val touch = readField<View>(island, "touchHost")
        val next = readField<View>(island, "nextPageButton")
        val now = System.currentTimeMillis()
        val entries = listOf("文档已保存", "下载完成").mapIndexed { i, title ->
            DesktopNotificationRepository.Entry("turn-$i", activity.packageName, "Androiddesktop",
                title, "项目文件", now, now, i + 1L, null)
        }
        val captures = mutableListOf<Pair<Long, android.graphics.Bitmap>>()
        val rows = mutableListOf("phase,ms,width,alpha,x,oldAlpha,oldX")
        var phase = "clock"
        var sawRebound = false
        var sawStagger = false
        val start = SystemClock.uptimeMillis()
        fun leaving() = readField<View?>(island, "leaving")
        val frames = android.view.ViewTreeObserver.OnPreDrawListener {
            val page = pages.getChildAt(0)
            val center = bar.center
            val t = SystemClock.uptimeMillis() - start
            val old = leaving()
            if (phase == "next" && page is android.widget.LinearLayout) {
                if (page.translationX < -1f) sawRebound = true
                if (page.getChildAt(0).alpha > page.getChildAt(1).alpha &&
                    page.getChildAt(1).translationY > 0f) sawStagger = true
            }
            if (captures.size < 180 && (captures.lastOrNull()?.first ?: -10) + 8 <= t) {
                rows.add("$phase,$t,${center.width},${page.alpha},${page.translationX},${old?.alpha},${old?.translationX}")
                val width = (268 * bar.resources.displayMetrics.density).roundToInt()
                val bitmap = android.graphics.Bitmap.createBitmap(width, bar.height, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(Material3Tokens.SurfaceContainerLowest)
                canvas.translate((width - center.left - center.right) / 2f, 0f)
                bar.draw(canvas)
                captures.add(t to bitmap)
            }
            true
        }
        fun settled() = leaving() == null && pages.childCount == 1 &&
            pages.getChildAt(0).alpha == 1f && pages.getChildAt(0).translationX == 0f &&
            readField<android.animation.ValueAnimator?>(bar, "widthMotion")?.isRunning != true
        fun swipe(direction: Int) {
            val time = SystemClock.uptimeMillis()
            val x = touch.width * 0.4f
            val y = touch.height * 0.5f
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE, android.view.MotionEvent.ACTION_UP)) {
                val offset = if (action == android.view.MotionEvent.ACTION_DOWN) 0f else direction * touch.width * 0.24f
                val event = android.view.MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x - offset, y, 0)
                try {
                    check(touch.dispatchTouchEvent(event))
                    if (action == android.view.MotionEvent.ACTION_MOVE) {
                        check(abs(pages.getChildAt(0).translationX + offset) < 1f)
                    }
                } finally {
                    event.recycle()
                }
            }
        }
        fun back() {
            val code = android.view.KeyEvent.KEYCODE_DPAD_LEFT
            check(touch.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code)))
        }
        onMain {
            controller.setWorkspaceVisible(false)
            bar.viewTreeObserver.addOnPreDrawListener(frames)
            bar.invalidate()
        }
        try {
            await("clock") { onMainValue { captures.isNotEmpty() && settled() } }
            onMain {
                phase = "open"
                island.update(entries) { true }
            }
            await("notices") { onMainValue { next.isShown && settled() } }
            onMain {
                phase = "next"
                swipe(1)
                check(pages.getChildAt(0).translationX > pages.width / 2f)
            }
            await("forward fade") { onMainValue { settled() } }
            onMain {
                check(sawRebound && sawStagger) { "rebound=$sawRebound stagger=$sawStagger" }
                phase = "previous"
                swipe(-1)
                check(pages.getChildAt(0).translationX < -pages.width / 2f)
            }
            await("backward fade") { onMainValue { settled() } }
            onMain {
                val current = pages.getChildAt(0)
                island.update(entries) { true }
                check(current === pages.getChildAt(0) && settled())
                phase = "interrupt"
                check(touch.requestFocusFromTouch())
                next.performClick()
            }
            await("reverse during crossfade") { onMainValue {
                val old = leaving() ?: return@onMainValue false
                if (old.alpha !in 0.02f..0.98f) return@onMainValue false
                val alpha = old.alpha
                val x = old.translationX
                phase = "reverse"
                back()
                check(abs(pages.getChildAt(0).alpha - alpha) < 0.001f)
                check(abs(pages.getChildAt(0).translationX - x) < 0.01f)
                true
            } }
            await("only one active page") { onMainValue { settled() } }
            onMain {
                phase = "return"
                island.update(emptyList()) { true }
            }
            await("clock restored") { onMainValue {
                settled() && readField<View>(island, "idleFace").isShown
            } }
        } finally {
            onMain { bar.viewTreeObserver.removeOnPreDrawListener(frames) }
            java.io.File(context.filesDir, "nyxuri-turns.csv").writeText(rows.joinToString("\n"))
            java.util.zip.ZipOutputStream(java.io.File(context.filesDir, "nyxuri-turns.zip").outputStream()).use { zip ->
                captures.forEachIndexed { i, (elapsed, image) ->
                    zip.putNextEntry(java.util.zip.ZipEntry("$i-$elapsed.png"))
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, zip))
                    zip.closeEntry()
                    image.recycle()
                }
            }
        }
    }

    @Test
    fun freeformEntry() = withIslandDesktop { activity, store, controller ->
        val context = instrumentation.targetContext
        val host = readField<MainActivity.DesktopHost>(activity, "desktopHost")
        val title = activity.desktopText("窗口管理方式")
        fun field(): DesktopDropdownField? {
            val views = arrayListOf<View>()
            host.settingsPanels.values.firstOrNull()?.findViewsWithText(views, title, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            return views.filterIsInstance<DesktopDropdownField>().firstOrNull { it.isShown && it.width > 0 }
        }
        onMain {
            controller.setWorkspaceVisible(true)
            val hit = SettingsSearch.find(activity, "自由窗口", DesktopDisplayMode.Desktop).first()
            assertEquals("窗口管理方式", hit.anchor)
            host.openSettingsPage(hit.page.name, hit.anchor)
        }
        await("mode at top") { onMainValue { field() != null } }
        onMain {
            var row: View = requireNotNull(field())
            while (row.parent !is PreferenceList) row = row.parent as View
            assertSame(row, (row.parent as PreferenceList).getChildAt(0))
            requireNotNull(field()).onItemSelected(1)
        }
        await("freeform saved") { onMainValue {
            store.load().windowMode == DesktopWindowMode.Freeform &&
                field()?.let { readField<android.widget.TextView>(it, "valueView").text.toString() == activity.desktopText("自由窗口") } == true
        } }
        onMain {
            var list: View = requireNotNull(field())
            while (list !is PreferenceList) list = list.parent as View
            val image = android.graphics.Bitmap.createBitmap(list.width, minOf(list.height, (200 * list.resources.displayMetrics.density).toInt()), android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(image)
            canvas.drawColor(Material3Tokens.SurfaceContainerLowest)
            list.draw(canvas)
            java.io.File(context.filesDir, "nyxuri-window.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
            image.recycle()
            requireNotNull(field()).onItemSelected(0)
        }
        await("tiling saved") { store.load().windowMode == DesktopWindowMode.Rules }
    }

    @Test
    fun nyxuriBarAndIslandMotion() {
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".nyxuribar"))
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val wasComplete = onboarding.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)
        onboarding.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, finderEnabled = true,
            finderShowDate = false, finderShowSeconds = false, lockLandscape = false,
            finderSurfaceStyle = DesktopSurfaceStyle.Solid, finderLayoutStyle = DesktopTopBarLayoutStyle.TripleSection))
        try {
            withMigrationWindow { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                await("real desktop bar mounted") { onMainValue {
                    val bar = readField<View?>(activity, "finderBar")
                    bar != null && bar.isShown && bar.width > 0 && bar.translationY == 0f && !bar.isLayoutRequested
                } }
                val bar = readField<DesktopTopBarLayout>(activity, "finderBar")
                val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                val island = readField<DesktopLiveIsland>(controller, "liveIsland")
                val clock = readField<NyxuriBarClock>(controller, "clockView")
                val center = bar.center
                val density = bar.resources.displayMetrics.density
                val lanePadding = (8 * density).toInt()
                val idle = (144 * density).toInt() + lanePadding
                val full = (220 * density).toInt() + lanePadding
                val current = System.currentTimeMillis()
                val notification = DesktopNotificationRepository.Entry("bar-motion", activity.packageName,
                    "Androiddesktop", "文件已保存", "会议记录.md", current, current, 1L, null)
                val phase = mutableListOf<String>()
                val samples = mutableListOf<Pair<Long, android.graphics.Bitmap>>()
                var previousWidth = -1
                var previousFace = ""
                var label = "idle"
                val start = SystemClock.uptimeMillis()
                val frames = android.view.ViewTreeObserver.OnPreDrawListener {
                    val elapsed = SystemClock.uptimeMillis() - start
                    phase.add("$label,$elapsed,${center.left},${center.width},${bar.translationY},${bar.alpha}")
                    if (label != "narrow" && (center.width != previousWidth || label != previousFace)) {
                        val cropWidth = (268 * density).roundToInt()
                        val image = android.graphics.Bitmap.createBitmap(cropWidth, bar.height, android.graphics.Bitmap.Config.ARGB_8888)
                        val canvas = android.graphics.Canvas(image)
                        canvas.drawColor(Material3Tokens.SurfaceContainerLowest)
                        canvas.translate((cropWidth - center.left - center.right) / 2f, 0f)
                        bar.draw(canvas)
                        samples.add(elapsed to image)
                        previousWidth = center.width
                        previousFace = label
                    }
                    true
                }
                fun record(name: String) {
                    val image = android.graphics.Bitmap.createBitmap(bar.width, bar.height, android.graphics.Bitmap.Config.ARGB_8888)
                    onMain { bar.draw(android.graphics.Canvas(image)) }
                    java.io.File(context.filesDir, "nyxuri-$name.png").outputStream().use {
                        check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    image.recycle()
                }
                fun settled(width: Int) = abs(center.width - width) <= 1 &&
                    readField<android.animation.ValueAnimator?>(bar, "widthMotion")?.isRunning != true && !bar.isLayoutRequested
                onMain {
                    controller.setWorkspaceVisible(false)
                    check(!AppMotion.reducedMotion(activity))
                    bar.viewTreeObserver.addOnPreDrawListener(frames)
                    bar.invalidate()
                }
                try {
                    await("idle width $idle, got ${center.width}") { onMainValue { settled(idle) } }
                    record("clock")
                    val strip = clock.findViewWithTag<FrameLayout>("topbar-digit-m1").getChildAt(0)
                    val initial = strip.translationY
                    onMain { clock.tick(current + 60000L) }
                    await("minute digit leaves starting position") { onMainValue { strip.translationY != initial } }
                    val intermediate = strip.translationY
                    await("minute digit continues scrolling") { onMainValue { strip.translationY != intermediate } }
                    onMain {
                        label = "notice"
                        island.update(listOf(notification)) { true }
                    }
                    await("width between clock and notification") { onMainValue { center.width in (idle + 1) until full } }
                    await("notification width $full, got ${center.width}") { onMainValue { settled(full) && !clock.isShown } }
                    record("notice")
                    onMain {
                        label = "closing"
                        island.update(emptyList()) { true }
                    }
                    await("reverse from a visible intermediate width") { onMainValue {
                        val width = center.width
                        if (width !in (idle + 1) until full) return@onMainValue false
                        label = "reverse"
                        island.update(listOf(notification.copy(revision = 2L))) { true }
                        assertEquals(width, center.width)
                        true
                    } }
                    await("reopened without an old hide callback") { onMainValue { settled(full) && !clock.isShown } }
                    onMain {
                        label = "level"
                        island.showBrightness(139)
                        assertFalse(clock.isShown)
                        island.update(emptyList()) { true }
                    }
                    await("brightness after notification") { onMainValue { settled((132 * density).toInt() + lanePadding) && !clock.isShown } }
                    record("level")
                    await("temporary face expired") { onMainValue { settled(idle) && clock.isShown } }
                    var stopped = false
                    onMain {
                        label = "recording"
                        controller.updateRecording(DesktopCapturePanel.RecordingStatus(1, SystemClock.elapsedRealtime() - 12000L) {
                            stopped = true
                            controller.updateRecording(null)
                        })
                    }
                    await("recording controls") { onMainValue { settled((176 * density).toInt() + lanePadding) && !clock.isShown } }
                    record("recording")
                    onMain {
                        val stop = requireNotNull(findByDescription(center, activity.getString(R.string.desktop_capture_stop)))
                        assertTrue(stop.performClick())
                        assertTrue(stopped)
                    }
                    await("clock after recording") { onMainValue { settled(idle) && clock.isShown } }
                    val volume = readField<View>(controller, "soundView")
                    val compactWidth = volume.width
                    fun hover(action: Int) {
                        val time = SystemClock.uptimeMillis()
                        val event = android.view.MotionEvent.obtain(time, time, action, 1f, 1f, 0)
                        event.source = android.view.InputDevice.SOURCE_MOUSE
                        try {
                            volume.dispatchGenericMotionEvent(event)
                        } finally {
                            event.recycle()
                        }
                    }
                    onMain {
                        label = "hover"
                        assertTrue(volume.isShown && compactWidth > 0)
                        hover(android.view.MotionEvent.ACTION_HOVER_ENTER)
                    }
                    await("volume status fully revealed") { onMainValue {
                        val clip = (volume as FrameLayout).getChildAt(1) as FrameLayout
                        clip.width > 0 && clip.width == clip.getChildAt(0).width && clip.alpha == 1f
                    } }
                    record("hover")
                    onMain { hover(android.view.MotionEvent.ACTION_HOVER_EXIT) }
                    await("volume status collapses") { onMainValue { volume.width == compactWidth } }
                    val originalTop = bar.top
                    onMain {
                        label = "hide"
                        bar.setChromeShown(false)
                    }
                    await("slide up before reversal") { onMainValue {
                        val y = bar.translationY
                        if (y >= 0f || y <= -bar.height) return@onMainValue false
                        label = "show"
                        bar.setChromeShown(true)
                        assertEquals(y, bar.translationY, 0.01f)
                        true
                    } }
                    await("chrome restored") { onMainValue { bar.isShown && bar.translationY == 0f } }
                    onMain {
                        assertEquals(originalTop, bar.top)
                        assertEquals(1f, bar.alpha, 0f)
                        val centers = phase.map { it.split(',') }.map { it[2].toInt() * 2 + it[3].toInt() }
                        assertTrue("stationary center", centers.max() - centers.min() <= 1)
                        label = "narrow"
                        bar.layoutParams = bar.layoutParams.apply { width = (360 * density).toInt() }
                    }
                    await("narrow layout") { onMainValue { bar.width == (360 * density).toInt() && !bar.isLayoutRequested } }
                    onMain {
                        island.update(listOf(notification.copy(revision = 3L))) { true }
                    }
                    await("narrow popup") { onMainValue {
                        !clock.isShown && !bar.isLayoutRequested && readField<android.animation.ValueAnimator?>(bar, "widthMotion")?.isRunning != true
                    } }
                    onMain {
                        val bounds = bar.restingSectionEdges()
                        assertTrue("no side overlap", bounds[1] <= bounds[2] && bounds[3] <= bounds[4] && center.width > 0)
                    }
                    record("narrow")
                } finally {
                    onMain {
                        bar.viewTreeObserver.removeOnPreDrawListener(frames)
                        controller.setWorkspaceVisible(true)
                    }
                    java.io.File(context.filesDir, "nyxuri-frames.csv").writeText(
                        "phase,ms,left,width,translationY,alpha\n" + phase.joinToString("\n"))
                    val capture = java.io.File(context.filesDir, "nyxuri-motion.zip")
                    java.util.zip.ZipOutputStream(capture.outputStream().buffered()).use { zip ->
                        zip.setLevel(0)
                        samples.forEachIndexed { index, (elapsed, image) ->
                            zip.putNextEntry(java.util.zip.ZipEntry("$index-$elapsed.png"))
                            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, zip))
                            zip.closeEntry()
                            image.recycle()
                        }
                    }
                }
            }
        } finally {
            onboarding.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, wasComplete).apply()
            store.save(original)
        }
    }

    @Test
    fun openingFromDesktopExtendsOneHorizontalStrip() {
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".nyxuribar"))
        val store = DesktopCustomizationStore(context)
        val previous = store.load()
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val completed = prefs.getBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, false)
        prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).apply()
        store.save(DesktopCustomization.Default.copy(displayMode = DesktopDisplayMode.Desktop, lockLandscape = false))
        try {
            withMigrationWindow { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity { host = readField(it, "desktopHost") }
                await("desktop workspace") { onMainValue { host.windowLayer.width > 0 && host.workspaceStarted } }
                val log = StringBuilder("stage,focus,scroll,viewport,columns,rows,worldLeft,width\n")
                fun checkStrip(stage: String, count: Int): NiriWorkspaceState {
                    val state = host.niriManager.snapshot()
                    val columns = state.columns
                    assertEquals(count, columns.size)
                    assertTrue(columns.all { it.windows.size == 1 && it.windows.single().rowIndex == 0 })
                    assertTrue(columns.zipWithNext().all { (first, second) ->
                        first.bounds.right + state.gap == second.bounds.left &&
                            first.bounds.top == second.bounds.top && first.bounds.bottom == second.bounds.bottom
                    })
                    val focus = requireNotNull(state.focusedWindow)
                    assertTrue(focus.bounds.left >= 0 && focus.bounds.right <= state.viewportWidth)
                    val worldLeft = columns.map { it.bounds.left + state.scrollX }
                    log.appendLine("$stage,${focus.windowId},${state.scrollX},${state.viewportWidth},$count,1," +
                        "${worldLeft.joinToString(" ")},${columns.joinToString(" ") { it.bounds.width().toString() }}")
                    return state
                }
                val ids = mutableListOf<Int>()
                onMain {
                    val app = DesktopApp("截图与录屏", host.capturePackage, "", "")
                    var initialWidth = 0
                    repeat(5) { i ->
                        host.addWindow(app, DisplayMode.PlaceholderSurface, "", allowDuplicate = true)
                        val state = checkStrip("open", i + 1)
                        ids.add(state.focusedWindowId)
                        if (i == 0) initialWidth = state.columns.first().bounds.width()
                        assertTrue(state.columns.all { it.bounds.width() == initialWidth })
                        if (i >= 2) assertTrue("overflow must scroll", state.scrollX > 0)
                    }
                    host.focusColumn(ids.first())
                    val first = checkStrip("back", 5)
                    assertEquals(ids.first(), first.focusedWindowId)
                    assertTrue(first.scrollX <= first.gap)
                    host.focusColumn(ids.last())
                    assertEquals(ids.last(), checkStrip("forward", 5).focusedWindowId)
                    host.focusColumn(ids[3])
                    val stacked = host.niriManager.consumeWindow()
                    assertTrue("manual stacking", stacked.columns.any { it.windows.size == 2 })
                    host.applyWorkspaceState(stacked)
                    host.addWindow(app, DisplayMode.PlaceholderSurface, "", allowDuplicate = true)
                    val final = host.niriManager.snapshot()
                    assertEquals(5, final.columns.size)
                    assertEquals(1, final.columns.count { it.windows.size == 2 })
                    assertEquals(0, final.focusedWindow?.rowIndex)
                    log.appendLine("manual,${final.focusedWindowId},${final.scrollX},${final.viewportWidth},5,2,,")
                }
                java.io.File(context.filesDir, "nyxuri-columns.csv").writeText(log.toString())
            }
        } finally {
            prefs.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, completed).apply()
            store.save(previous)
        }
    }

    @Test
    fun chromeSuppressionReversesFromCurrentFrameWithoutMovingWorkspace() = withDesktop { scenario ->
        lateinit var activity: MainActivity
        scenario.onActivity { activity = it }
        fun setAnimationScale(value: String?) {
            val command = if (value == null) "settings delete global animator_duration_scale"
                else "settings put global animator_duration_scale $value"
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
        }
        val originalScale = android.provider.Settings.Global.getString(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE)
        try {
        setAnimationScale("1")
        await("system animations enabled") { !AppMotion.reducedMotion(activity) }
        lateinit var bar: View
        lateinit var workspace: View
        await("top bar settled") { onMainValue {
            bar = readField(activity, "finderBar")
            workspace = readField(activity, "windowLayer")
            bar.isShown && bar.alpha == 1f && bar.translationY == 0f && !workspace.isLayoutRequested
        } }
        val before = Rect()
        onMain { before.set(workspace.left, workspace.top, workspace.right, workspace.bottom) }
        val suppress = MainActivity::class.java.getDeclaredMethod("setDesktopChromeSuppressed", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        onMain { suppress.invoke(activity, true) }
        await("top bar intermediate hide frame") { onMainValue {
            bar.alpha == 1f && bar.translationY < 0f && bar.translationY > -bar.height
        } }
        onMain {
            val alpha = bar.alpha
            val translation = bar.translationY
            assertTrue("top bar must move through the upper edge", translation < 0f)
            suppress.invoke(activity, false)
            assertEquals(alpha, bar.alpha, 0.001f)
            assertEquals(translation, bar.translationY, 0.001f)
        }
        await("top bar restored") { onMainValue {
            bar.isShown && bar.alpha == 1f && bar.translationY == 0f
        } }
        onMain {
            assertEquals(before, Rect(workspace.left, workspace.top, workspace.right, workspace.bottom))
            val visible = Rect()
            assertTrue(globalVisibleRectOnScreen(bar, visible))
            val root = rootLayer(activity)
            val rootPosition = IntArray(2).also(root::getLocationOnScreen)
            assertTrue(Rect(rootPosition[0], rootPosition[1], rootPosition[0] + root.width, rootPosition[1] + root.height).contains(visible))
        }
            setAnimationScale("0")
            await("system animations disabled") { AppMotion.reducedMotion(activity) }
            onMain {
                suppress.invoke(activity, true)
                assertEquals(View.INVISIBLE, bar.visibility)
                suppress.invoke(activity, false)
                assertEquals(View.VISIBLE, bar.visibility)
                assertEquals(1f, bar.alpha, 0f)
                assertEquals(0f, bar.translationY, 0f)
                assertEquals(before, Rect(workspace.left, workspace.top, workspace.right, workspace.bottom))
            }
        } finally {
            setAnimationScale(originalScale)
            await("system animation scale restored") {
                android.provider.Settings.Global.getString(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE) == originalScale
            }
        }
    }

    @Test
    fun launcherExitRevealsAnchoredWindowAndReopenCancelsWithoutGhost() = withDesktop { scenario ->
        lateinit var activity: MainActivity
        scenario.onActivity { activity = it }
        val originalScale = android.provider.Settings.Global.getString(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE)
        fun setScale(value: String?) {
            val command = if (value == null) "settings delete global animator_duration_scale"
                else "settings put global animator_duration_scale $value"
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
        }
        try {
        setScale("1")
        await("anchored animations enabled") { !AppMotion.reducedMotion(activity) }
        onMain {
            val current = readField<DesktopCustomization>(activity, "customization")
            MainActivity::class.java.getDeclaredMethod("applyDesktopCustomization", DesktopCustomization::class.java)
                .apply { isAccessible = true }.invoke(activity, current.copy(launcherLayoutMode = DesktopLauncherLayoutMode.PagedGrid, doubleClickOpen = false))
        }
        val toggle = activity.javaClass.declaredMethods.first { it.name == "toggleLauncher" && it.parameterTypes.size == 1 }
            .apply { isAccessible = true }
        fun launch(packageName: String): View {
            onMain { toggle.invoke(activity, true) }
            lateinit var tile: View
            await("launcher item $packageName") { onMainValue {
                val launcher = readField<View>(activity, "launcherPanel")
                val available = readField<List<DesktopApp>?>(activity, "launchableAppsCache") ?: return@onMainValue false
                val app = available.firstOrNull { it.packageName == packageName } ?: return@onMainValue false
                val search = readField<android.widget.EditText>(activity, "launcherSearchInput")
                if (search.text.toString() != app.label) search.setText(app.label)
                tile = findByDescription(launcher, "启动 ${app.label} · androiddesktop-launch-app-${app.packageName}") ?: return@onMainValue false
                tile.isShown && tile.width > 0 && launcher.alpha > 0.99f
            } }
            val point = IntArray(2)
            onMain { tile.getLocationOnScreen(point) }
            val x = point[0] + tile.width / 2f
            val y = point[1] + tile.height / 2f
            val repeats = if (readField<DesktopCustomization>(activity, "customization").doubleClickOpen) 2 else 1
            repeat(repeats) {
                val downTime = SystemClock.uptimeMillis()
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                    val event = android.view.MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                    if (action == android.view.MotionEvent.ACTION_DOWN) SystemClock.sleep(80)
                }
            }
            lateinit var frame: View
            await("launched window $packageName") { onMainValue {
                val entries = readField<Map<Int, DesktopApp>>(activity, "windowApps")
                val id = entries.entries.firstOrNull { it.value.packageName == packageName }?.key ?: return@onMainValue false
                frame = readField<Map<Int, View>>(activity, "columnViews")[id] ?: return@onMainValue false
                true
            } }
            return frame
        }
        val first = launch("io.github.androiddesktop.internal.files")
        await("anchored window visible after launcher exit") { onMainValue {
            val launcher = readField<View>(activity, "launcherPanel")
            first.alpha > 0f && first.scaleX < 0.9f &&
                (abs(first.translationX) > 1f || abs(first.translationY) > 1f) && launcher.visibility != View.VISIBLE
        } }
        await("first window settled") { onMainValue { first.alpha == 1f && first.scaleX == 1f } }
        val second = launch("io.github.androiddesktop.internal.settings")
        onMain { toggle.invoke(activity, true) }
        await("interrupted window has no transparent ghost") { onMainValue {
            second.isShown && second.alpha == 1f && second.scaleX == 1f &&
                readField<View>(activity, "launcherPanel").visibility == View.VISIBLE
        } }
        } finally {
            setScale(originalScale)
            await("anchored animation scale restored") {
                android.provider.Settings.Global.getString(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE) == originalScale
            }
        }
    }

    @Test
    fun focusChangesReuseEntriesAndMoveTheIndicatorFromItsCurrentFrame() {
        withDesktop { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity {
                activity = it
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            await("landscape top bar") {
                onMainValue {
                    val root = rootLayer(activity)
                    activity.resources.configuration.screenWidthDp >= 600 &&
                        root.width > root.height
                }
            }
            assumeTrue(
                "This focus-row check needs at least 600dp of width",
                onMainValue { activity.resources.configuration.screenWidthDp >= 600 },
            )

            onMain {
                open(activity, apps[0])
                open(activity, apps[1])
                open(activity, apps[2])
            }
            val firstTag = "topbar-running-${apps[0].instanceKey}"
            val secondTag = "topbar-running-${apps[1].instanceKey}"
            val thirdTag = "topbar-running-${apps[2].instanceKey}"
            lateinit var first: View
            lateinit var second: View
            lateinit var third: View
            try {
            await("all top-bar entries fully visible") {
                onMainValue {
                    first = rootLayer(activity).findViewWithTag(firstTag) ?: return@onMainValue false
                    second = rootLayer(activity).findViewWithTag(secondTag) ?: return@onMainValue false
                    third = rootLayer(activity).findViewWithTag(thirdTag) ?: return@onMainValue false
                    first.parent as? ViewGroup ?: return@onMainValue false
                    listOf(first, second, third).all {
                        val visible = Rect()
                        val location = IntArray(2)
                        it.getLocationOnScreen(location)
                        it.isShown && it.width > 0 && it.height > 0 && !it.isLayoutRequested &&
                            it.getGlobalVisibleRect(visible) &&
                            visible == Rect(location[0], location[1], location[0] + it.width, location[1] + it.height)
                    }
                }
            }
            } catch (failure: AssertionError) {
                var diagnostics = ""
                onMain {
                    diagnostics = listOf(firstTag, secondTag, thirdTag).joinToString(" | ") { tag ->
                        rootLayer(activity).findViewWithTag<View>(tag)?.let(::describeAncestors) ?: "$tag missing"
                    }
                }
                throw AssertionError("Top-bar entries did not become fully visible: $diagnostics", failure)
            }
            onMain {
                assertRunningIconFits(first)
                assertRunningIconFits(second)
                assertRunningIconFits(third)
            }

            onMain { assertPairingRationaleAbsent(activity); assertTrue(first.performClick()) }
            await("first entry focused") { onMainValue { focusedIdentity(activity) == apps[0].instanceKey } }
            await("indicator settled on the first entry") {
                onMainValue { focusIndicatorTargetMatches(activity, first) }
            }
            lateinit var indicator: View
            var idleTranslation = 0f
            onMain {
                indicator = rootLayer(activity).findViewWithTag("topbar-focus-indicator")
                    ?: error("focus indicator missing")
                idleTranslation = indicator.translationX
                assertSame(first, rootLayer(activity).findViewWithTag(firstTag))
                assertSame(second, rootLayer(activity).findViewWithTag(secondTag))
                val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                val clock = readField<NyxuriBarClock>(controller, "clockView")
                assertTrue(clock.isShown && clock.width <= (clock.parent as View).width)
            }

            saveTopBarScreenshot("focus-wide", activity)

            SystemClock.sleep(1_200)
            onMain {
                assertSame("an unchanged ticker must reuse the first entry", first, rootLayer(activity).findViewWithTag(firstTag))
                assertSame("an unchanged ticker must reuse the second entry", second, rootLayer(activity).findViewWithTag(secondTag))
                assertEquals(idleTranslation, indicator.translationX, 0.5f)
            }

            var before = 0f
            onMain { before = indicator.translationX }
            var secondTarget = 0f
            onMain { secondTarget = indicatorTargetX(second) }
            onMain { assertPairingRationaleAbsent(activity); assertTrue(second.performClick()) }
            await("second entry focused") { onMainValue { focusedIdentity(activity) == apps[1].instanceKey } }
            val reducedMotion = onMainValue { AppMotion.reducedMotion(activity) }
            if (reducedMotion) {
                await("indicator settles directly on the second entry") {
                    onMainValue { focusIndicatorTargetMatches(activity, second) }
                }
                onMain {
                    assertEquals(secondTarget, indicator.translationX, 0.5f)
                }
            } else {
                var midpoint = 0f
                var beforeReverse = 0f
                var reverseFirstFrame = 0f
                await("strict intermediate focus frame and reversal") {
                    onMainValue {
                        val x = indicator.translationX
                        val isIntermediate = x > minOf(before, secondTarget) + 2f &&
                            x < maxOf(before, secondTarget) - 2f
                        if (isIntermediate) {
                            midpoint = x
                            beforeReverse = indicator.translationX
                            assertPairingRationaleAbsent(activity)
                            assertTrue(first.performClick())
                            reverseFirstFrame = indicator.translationX
                        }
                        isIntermediate
                    }
                }

                assertEquals(midpoint, beforeReverse, 0.001f)
                assertTrue(
                    "Reversing focus reset the indicator instead of continuing from its current frame",
                    abs(reverseFirstFrame - beforeReverse) < 1f,
                )
                assertTrue(
                    "The first reversed frame jumped to an endpoint",
                    reverseFirstFrame > minOf(before, secondTarget) + 2f &&
                        reverseFirstFrame < maxOf(before, secondTarget) - 2f,
                )
                await("indicator returns from the interrupted frame") {
                    onMainValue { focusIndicatorTargetMatches(activity, first) }
                }
            }
            onMain {
                assertSame("focus changes must not recreate the first entry", first, rootLayer(activity).findViewWithTag(firstTag))
                assertSame("focus changes must not recreate the second entry", second, rootLayer(activity).findViewWithTag(secondTag))
                if (reducedMotion) {
                    assertEquals("切换到 文件", first.contentDescription.toString())
                    assertEquals("浏览器，当前焦点", second.contentDescription.toString())
                } else {
                    assertEquals("文件，当前焦点", first.contentDescription.toString())
                    assertEquals("切换到 浏览器", second.contentDescription.toString())
                }
            }
            lateinit var bar: View
            var originalDirection = View.LAYOUT_DIRECTION_LTR
            onMain {
                bar = readField(activity, "finderBar")
                originalDirection = bar.layoutDirection
                bar.layoutDirection = View.LAYOUT_DIRECTION_RTL
            }
            try {
                val target = if (reducedMotion) first else second
                val targetIdentity = if (reducedMotion) apps[0].instanceKey else apps[1].instanceKey
                await("RTL running row layout") { onMainValue {
                    target.layoutDirection == View.LAYOUT_DIRECTION_RTL && !bar.isLayoutRequested &&
                        !target.isLayoutRequested && target.isShown
                } }
                onMain { assertPairingRationaleAbsent(activity); assertTrue(target.performClick()) }
                await("RTL focus indicator matches target") { onMainValue {
                    focusedIdentity(activity) == targetIdentity && focusIndicatorTargetMatches(activity, target) &&
                        indicator.translationX == indicatorTargetX(target)
                } }
                onMain {
                    val rail = rootLayer(activity).findViewWithTag<View>("topbar-running-region")
                        ?: error("running rail missing")
                    val indicatorPos = IntArray(2).also(indicator::getLocationOnScreen)
                    val targetPos = IntArray(2).also(target::getLocationOnScreen)
                    val railPos = IntArray(2).also(rail::getLocationOnScreen)
                    assertTrue("RTL indicator must follow the physical target", abs(indicatorPos[0] - targetPos[0]) <= 1)
                    assertTrue("RTL indicator must remain inside its rail",
                        indicatorPos[0] >= railPos[0] && indicatorPos[0] + indicator.width <= railPos[0] + rail.width)
                    val visible = Rect()
                    assertTrue("RTL indicator must be fully visible", indicator.getGlobalVisibleRect(visible))
                    assertEquals(Rect(indicatorPos[0], indicatorPos[1], indicatorPos[0] + indicator.width,
                        indicatorPos[1] + indicator.height), visible)
                }
                saveTopBarScreenshot("focus-wide-rtl", activity)
            } finally {
                onMain { bar.layoutDirection = originalDirection }
            }
        }
    }

    @Test
    fun compactOverflowListsAndFocusesEveryHiddenRunningApp() {
        withNarrowDisplay { withDesktop { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity {
                activity = it
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            var compactStatus = "not observed"
            try {
            await("compact top bar") {
                onMainValue {
                    val root = rootLayer(activity)
                    val config = activity.resources.configuration
                    val metrics = activity.resources.displayMetrics
                    val bounds = activity.windowManager.currentWindowMetrics.bounds
                    val profile = GlobalUiScale.profile(activity, DesktopDisplayMode.Desktop)
                    compactStatus = "root=${root.width}x${root.height} dp=${config.screenWidthDp}x${config.screenHeightDp} " +
                        "dpi=${config.densityDpi} pixels=${metrics.widthPixels}x${metrics.heightPixels} " +
                        "window=$bounds profile=$profile"
                    root.width > 0 && root.height > 0 && !root.isLayoutRequested &&
                        activity.resources.configuration.screenWidthDp < 600
                }
            }
            } catch (failure: AssertionError) {
                throw AssertionError("Compact viewport did not settle: $compactStatus", failure)
            }
            assertTrue("Compact fixture must be below 600dp", onMainValue {
                activity.resources.configuration.screenWidthDp < 600
            })

            onMain {
                val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                val handler = readField<android.os.Handler>(controller, "handler")
                handler.removeCallbacks(readField<Runnable>(controller, "ticker"))
                apps.forEach { open(activity, it) }
            }
            lateinit var overflow: View
            var merged = false
            var master = false
            var readiness = "not observed"
            try {
                await("compact running overflow synchronized with window model") {
                    onMainValue {
                        val root = rootLayer(activity)
                        val bar = readField<View>(activity, "finderBar")
                        val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                        val host = readField<View>(controller, "runningAppsHost")
                        val currentApps = runningApps(activity)
                        val normal = root.findViewWithTag<View>("topbar-running-overflow")
                        val systemMenu = findByDescription(root, "应用启动器与系统菜单")
                        val combined = systemMenu ?: findByDescription(root, "应用启动器与运行应用")
                        val isMerged = normal?.isShown != true && combined?.isShown == true
                        val candidate = (if (isMerged) combined else normal) ?: return@onMainValue false
                        val hiddenApps = currentApps.filter { app ->
                            root.findViewWithTag<View>("topbar-running-${app.instanceKey}")?.isShown != true
                        }
                        val description = candidate.contentDescription?.toString().orEmpty()
                        readiness = "model=${currentApps.map { it.label }} hidden=${hiddenApps.map { it.label }} " +
                            "merged=$isMerged description=$description barLayout=${bar.isLayoutRequested} hostLayout=${host.isLayoutRequested}"
                        val modelReady = apps.all { expected -> currentApps.any { it.instanceKey == expected.instanceKey } }
                        val descriptionReady = isMerged ||
                            (hiddenApps.all { description.contains(it.label) } && description.contains("打开应用选择"))
                        val ready = modelReady && hiddenApps.isNotEmpty() && descriptionReady && candidate.isShown && candidate.width > 0 &&
                            candidate.height > 0 && !candidate.isLayoutRequested && !bar.isLayoutRequested && !host.isLayoutRequested
                        if (ready) {
                            merged = isMerged
                            master = merged && systemMenu != null
                            overflow = candidate
                        }
                        ready
                    }
                }
            } catch (failure: AssertionError) {
                throw AssertionError("Compact running row did not synchronize: $readiness", failure)
            }
            lateinit var hidden: List<DesktopApp>
            onMain {
                assertGloballyUsable(overflow)
                val root = rootLayer(activity)
                hidden = runningApps(activity).filter { app ->
                    root.findViewWithTag<View>("topbar-running-${app.instanceKey}")?.isShown != true
                }
                assertTrue("there must be hidden running apps", hidden.isNotEmpty())
                runningApps(activity).filterNot { it in hidden }.forEach { app ->
                    assertRunningIconFits(root.findViewWithTag("topbar-running-${app.instanceKey}"))
                }
            }

            lateinit var popup: PopupMenu
            onMain {
                val description = overflow.contentDescription.toString()
                if (!merged) {
                    hidden.forEach { assertTrue("overflow must describe ${it.label}: $description", description.contains(it.label)) }
                    assertTrue("overflow must state its action: $description", description.contains("打开应用选择"))
                }
                assertPairingRationaleAbsent(activity)
                assertTrue(overflow.performClick())
                val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                popup = readField(controller, "runningAppsMenu")
                assertEquals("all hidden running apps must be listed", hidden.size + if (master) 3 else if (merged) 1 else 0, popup.menu.size())
                (0 until popup.menu.size()).forEach { index ->
                    val item = popup.menu.getItem(index)
                    assertNotNull("menu item must be reachable", item.title)
                    if (!merged && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        assertEquals("切换到 ${item.title}", item.contentDescription.toString())
                    }
                }
            }

            val selected = hidden.first()
            val browserItem = popup.menu.findItemIndexByTitle(selected.label)
            onMain {
                assertTrue(
                    "the hidden running app must be actionable",
                    popup.menu.performIdentifierAction(browserItem, 0),
                )
            }
            await("hidden app selected from overflow") {
                onMainValue { focusedIdentity(activity) == selected.instanceKey }
            }
            onMain { popup.dismiss() }
            hidden.drop(1).forEach { app ->
                onMain {
                    assertPairingRationaleAbsent(activity)
                    assertTrue(overflow.performClick())
                    val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                    popup = readField(controller, "runningAppsMenu")
                    assertTrue(popup.menu.performIdentifierAction(popup.menu.findItemIndexByTitle(app.label), 0))
                }
                await("hidden app ${app.label} selected from overflow") {
                    onMainValue { focusedIdentity(activity) == app.instanceKey }
                }
                onMain { popup.dismiss() }
            }
            if (!merged) await("compact focus indicator reaches the overflow") {
                onMainValue { focusIndicatorTargetMatches(activity, overflow) }
            }
        } }
    }

    @Test
    fun safeNarrowBarKeepsClockAndControlsReachableAtLargeDesktopFont() {
        val context = instrumentation.targetContext
        val originalFont = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        val store = DesktopCustomizationStore(context)
        val originalCustomization = store.load()
        store.save(originalCustomization.copy(dockDirection = DesktopBarDirection.Top))
        GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 200)
        try {
            withDesktop(seconds = true) { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                onMain { apps.forEach { open(activity, it) } }
                await("initial top bar") {
                    onMainValue {
                        val root = rootLayer(activity)
                        val center = root.findViewWithTag<View>("topbar-center-pill")
                        center?.isShown == true && center.width > 0 &&
                            (findByDescription(root, "控制中心")?.isShown == true ||
                                findByDescription(root, "应用启动器与系统菜单")?.isShown == true)
                    }
                }
                var initialHeight = 0
                lateinit var originalInsets: Rect
                var originalDirection = View.LAYOUT_DIRECTION_LTR
                onMain {
                    val bar = readField<View>(activity, "finderBar")
                    initialHeight = bar.minimumHeight
                    originalDirection = bar.layoutDirection
                    originalInsets = Rect(readField<Rect>(activity, "desktopSafeInsets"))
                }
                try {
                    for (widthDp in listOf(320, 360)) {
                        var targetWidth = 0
                        onMain {
                            val bar = readField<View>(activity, "finderBar")
                            targetWidth = (widthDp * activity.resources.displayMetrics.density).roundToInt()
                            bar.layoutParams = bar.layoutParams.apply { width = targetWidth }
                            val topInset = (19 * activity.resources.displayMetrics.density).roundToInt()
                            val rightInset = (31 * activity.resources.displayMetrics.density).roundToInt()
                            readField<Rect>(activity, "desktopSafeInsets").set(127, topInset, rightInset, originalInsets.bottom)
                            bar.layoutDirection = View.LAYOUT_DIRECTION_RTL
                            applyDesktopInsets(activity)
                        }
                        assertTopBarAnimationFramesDoNotOverlap(activity, targetWidth)
                        await("safe bar $widthDp dp") {
                            onMainValue {
                                val bar = readField<View>(activity, "finderBar")
                                val center = rootLayer(activity).findViewWithTag<View>("topbar-center-pill")
                                bar.width == targetWidth && !bar.isLayoutRequested && center != null &&
                                    center.width > 0 && !center.isLayoutRequested
                            }
                        }
                        onMain {
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            val now = System.currentTimeMillis()
                            val entry = DesktopNotificationRepository.Entry("test-island", activity.packageName,
                                "测试", "通知", "内容", now, now, now, null)
                            readField<DesktopLiveIsland>(controller, "liveIsland").update(listOf(entry)) { true }
                        }
                        assertTopBarAnimationFramesDoNotOverlap(activity, targetWidth)
                        saveTopBarScreenshot("safe-${widthDp}-island", activity)
                        onMain {
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            readField<DesktopLiveIsland>(controller, "liveIsland").update(emptyList()) { true }
                        }
                        assertTopBarAnimationFramesDoNotOverlap(activity, targetWidth)
                        await("clock restored after island") { onMainValue {
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            readField<View>(controller, "clockView").isShown
                        } }
                        saveTopBarScreenshot("safe-${widthDp}-clock", activity)
                        var masterMenu = false
                        var downTime = 0L
                        var touchX = 0f
                        var touchY = 0f
                        onMain {
                            val bar = readField<View>(activity, "finderBar")
                            val root = rootLayer(activity)
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            val clock = readField<NyxuriBarClock>(controller, "clockView")
                            assertEquals(200, GlobalUiScale.font(context, DesktopDisplayMode.Desktop))
                            assertEquals(GlobalUiScale.profile(context, DesktopDisplayMode.Desktop).fontScale,
                                activity.resources.configuration.fontScale, 0.001f)
                            val digits = listOf("h0", "h1", "m0", "m1")
                            digits.forEach { id ->
                                val lane = clock.findViewWithTag<View>("topbar-digit-$id")
                                assertTrue("$id must fit its height", lane.height in 1..clock.height)
                                assertTrue("$id must fit its width", lane.left >= 0 && lane.right <= clock.width)
                            }
                            val center = root.findViewWithTag<View>("topbar-center-pill") ?: error("clock missing")
                            val launcher = findByDescription(root, "应用启动器与系统菜单")
                                ?: findByDescription(root, "应用启动器与运行应用")
                                ?: findByDescription(root, "应用启动器") ?: error("launcher missing")
                            val control = findByDescription(root, "控制中心")?.takeIf { it.isShown }
                            masterMenu = control == null
                            val location = IntArray(2).also(bar::getLocationOnScreen)
                            val safe = Rect(location[0] + bar.paddingLeft, location[1] + bar.paddingTop,
                                location[0] + bar.width - bar.paddingRight, location[1] + bar.height)
                            val rects = listOfNotNull(launcher, center, control).map { view ->
                                val rect = Rect()
                                assertTrue("${view.contentDescription} must be visible", view.getGlobalVisibleRect(rect))
                                val viewLocation = IntArray(2).also(view::getLocationOnScreen)
                                assertEquals("${view.contentDescription} must be fully visible",
                                    Rect(viewLocation[0], viewLocation[1], viewLocation[0] + view.width, viewLocation[1] + view.height), rect)
                                assertTrue("$rect must be inside safe bar $safe", safe.contains(rect))
                                rect
                            }
                            val minTouch = (48 * activity.resources.displayMetrics.density).roundToInt()
                            assertTrue("launcher touch target must be at least 48dp", launcher.width >= minTouch && launcher.height >= minTouch)
                            if (rects[1].top >= rects[0].bottom) {
                                assertTrue("second-row clock must be centered in safe content",
                                    abs(rects[1].centerX() - safe.centerX()) <= 1)
                            }
                            val overflow = root.findViewWithTag<View>("topbar-running-overflow")
                            if (overflow?.isShown == true) {
                                val visible = Rect()
                                val pos = IntArray(2).also(overflow::getLocationOnScreen)
                                assertTrue("running overflow must be visible", overflow.getGlobalVisibleRect(visible))
                                assertEquals(Rect(pos[0], pos[1], pos[0] + overflow.width, pos[1] + overflow.height), visible)
                                assertTrue("running overflow must be in safe bar", safe.contains(visible))
                                assertFalse("running overflow overlaps clock", Rect.intersects(visible, rects[1]))
                            }
                            for (i in rects.indices) for (j in i + 1 until rects.size) {
                                assertFalse("top bar sections overlap: ${rects[i]} / ${rects[j]}", Rect.intersects(rects[i], rects[j]))
                            }
                            val rootLocation = IntArray(2).also(root::getLocationOnScreen)
                            val actionRect = if (control == null) rects[0] else rects[2]
                            touchX = actionRect.centerX().toFloat() - rootLocation[0]
                            touchY = actionRect.centerY().toFloat() - rootLocation[1]
                            downTime = SystemClock.uptimeMillis()
                            val down = android.view.MotionEvent.obtain(downTime, downTime, android.view.MotionEvent.ACTION_DOWN, touchX, touchY, 0)
                            try {
                                assertTrue("control center DOWN must reach its view", root.dispatchTouchEvent(down))
                        } finally {
                            down.recycle()
                        }
                    }
                    SystemClock.sleep(80)
                    onMain {
                        val up = android.view.MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), android.view.MotionEvent.ACTION_UP, touchX, touchY, 0)
                        try {
                            assertTrue("control center UP must reach its view", rootLayer(activity).dispatchTouchEvent(up))
                        } finally {
                            up.recycle()
                        }
                    }
                    if (masterMenu) {
                        await("system menu shown after touch") {
                            onMainValue {
                                val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                                readField<PopupMenu?>(controller, "runningAppsMenu") != null
                            }
                        }
                        onMain {
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            val menu = readField<PopupMenu>(controller, "runningAppsMenu")
                            assertNotNull(menu.menu.findItem(menu.menu.findItemIndexByTitle("通知中心")))
                            assertTrue(menu.menu.performIdentifierAction(menu.menu.findItemIndexByTitle("控制中心"), 0))
                            menu.dismiss()
                        }
                    }
                    await("control center shown after touch") {
                        onMainValue {
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            readField<android.widget.PopupWindow?>(controller, "activePanelPopup")?.isShowing == true
                        }
                    }
                    onMain {
                        val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                        val popup = readField<android.widget.PopupWindow>(controller, "activePanelPopup")
                        assertTrue(popup.isShowing)
                        popup.dismiss()
                    }
                }
                } finally {
                    onMain {
                        val bar = readField<View>(activity, "finderBar")
                        bar.layoutParams = bar.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
                        readField<Rect>(activity, "desktopSafeInsets").set(originalInsets)
                        bar.layoutDirection = originalDirection
                        applyDesktopInsets(activity)
                    }
                }
                await("top bar height restored") {
                    onMainValue { readField<View>(activity, "finderBar").minimumHeight == initialHeight }
                }
                lateinit var oldBar: View
                onMain {
                    oldBar = readField(activity, "finderBar")
                    val current = readField<DesktopCustomization>(activity, "customization")
                    MainActivity::class.java.getDeclaredMethod("applyDesktopCustomization", DesktopCustomization::class.java)
                        .apply { isAccessible = true }.invoke(activity, current.copy(autoHideDock = true))
                }
                await("auto-hide top dock releases workspace") { onMainValue {
                    val current = readField<DesktopCustomization>(activity, "customization")
                    val bar = readField<View>(activity, "finderBar")
                    val workspace = readField<View>(activity, "windowLayer")
                    val barPos = IntArray(2).also(bar::getLocationOnScreen)
                    val workspacePos = IntArray(2).also(workspace::getLocationOnScreen)
                    val rounding = (2 * activity.resources.displayMetrics.density).roundToInt()
                    current.autoHideDock && bar !== oldBar && bar.height > 0 && workspace.height > 0 &&
                        !bar.isLayoutRequested && !workspace.isLayoutRequested &&
                        abs(workspacePos[1] - (barPos[1] + bar.height)) <= rounding
                } }
            }
        } finally {
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, originalFont)
            store.save(originalCustomization)
        }
    }

    @Test
    fun smallWindowPanelsStayVisibleScrollAndAnimateFromAnchor() {
        val context = instrumentation.targetContext
        val originalFont = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 200)
        try {
            withDesktop { scenario ->
                lateinit var activity: MainActivity
                var originalWidth = 0
                var originalHeight = 0
                scenario.onActivity {
                    activity = it
                    originalWidth = it.window.attributes.width
                    originalHeight = it.window.attributes.height
                    val density = it.resources.displayMetrics.density
                    it.window.setLayout((360 * density).roundToInt(), (260 * density).roundToInt())
                }
                try {
                    await("small activity window") { onMainValue {
                        val decor = activity.window.decorView
                        val density = activity.resources.displayMetrics.density
                        decor.width in 1..(360 * density).roundToInt() && decor.height in 1..(260 * density).roundToInt()
                    } }
                    for ((method, title) in listOf("showControlCenter" to "控制中心", "showDateTimePanel" to "日期与时间", "showNotificationCenter" to "通知中心")) {
                        lateinit var panel: ViewGroup
                        var sawIntermediate = false
                        onMain {
                            assertPairingRationaleAbsent(activity)
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            val clock = readField<View>(controller, "clockView")
                            DesktopSystemUiController::class.java.getDeclaredMethod(method, View::class.java)
                                .apply { isAccessible = true }.invoke(controller, clock)
                            panel = readField(controller, "activePanelContainer")
                            panel.viewTreeObserver.addOnDrawListener {
                                if (panel.alpha > 0f && panel.alpha < 1f && panel.scaleX < 1f) sawIntermediate = true
                            }
                        }
                        await("$title panel laid out") { onMainValue { panel.isShown && panel.width > 0 && panel.height > 0 && panel.alpha == 1f } }
                        saveTopBarScreenshot("panel-$method", activity)
                        onMain {
                            val decor = activity.window.decorView
                            val decorPos = IntArray(2).also(decor::getLocationOnScreen)
                            val bounds = Rect(decorPos[0], decorPos[1], decorPos[0] + decor.width, decorPos[1] + decor.height)
                            val visibleFrame = Rect().also(decor::getWindowVisibleDisplayFrame)
                            assertTrue("activity visible frame must intersect its decor", bounds.intersect(visibleFrame))
                            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(decor)?.getInsets(
                                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                                    androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
                            )
                            if (insets != null) assertTrue(bounds.intersect(decorPos[0] + insets.left,
                                decorPos[1] + insets.top, decorPos[0] + decor.width - insets.right,
                                decorPos[1] + decor.height - insets.bottom))
                            val rect = Rect()
                            val pos = IntArray(2).also(panel::getLocationOnScreen)
                            assertTrue(globalVisibleRectOnScreen(panel, rect))
                            assertEquals(Rect(pos[0], pos[1], pos[0] + panel.width, pos[1] + panel.height), rect)
                            assertTrue("panel outside actual activity window: $rect / $bounds", bounds.contains(rect))
                            val close = findByDescription(panel, "关闭$title") ?: error("missing close for $title")
                            val closeRect = Rect()
                            assertTrue(globalVisibleRectOnScreen(close, closeRect))
                            val closePosOnScreen = IntArray(2).also(close::getLocationOnScreen)
                            assertEquals(Rect(closePosOnScreen[0], closePosOnScreen[1],
                                closePosOnScreen[0] + close.width, closePosOnScreen[1] + close.height), closeRect)
                            assertTrue("close must have a 48dp target", close.width >= (48 * activity.resources.displayMetrics.density).roundToInt())
                            assertTrue(rect.contains(closeRect))
                            val scroll = panel.findViewWithTag<android.widget.ScrollView>("topbar-panel-body")
                            if (method == "showControlCenter") {
                                assertTrue("control panel body should scroll", scroll.canScrollVertically(1))
                                scroll.scrollTo(0, scroll.getChildAt(0).height)
                                assertTrue("control panel scroll must move", scroll.scrollY > 0)
                            }
                            assertTrue("panel must render a motion frame", sawIntermediate || AppMotion.reducedMotion(activity))
                            val location = IntArray(2).also(panel::getLocationOnScreen)
                            val closePos = IntArray(2).also(close::getLocationOnScreen)
                            val x = closePos[0] - location[0] + close.width / 2f
                            val y = closePos[1] - location[1] + close.height / 2f
                            val now = SystemClock.uptimeMillis()
                            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                                val event = android.view.MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0)
                                try { assertTrue(panel.dispatchTouchEvent(event)) } finally { event.recycle() }
                            }
                        }
                        await("$title panel closed by touch") { onMainValue {
                            val controller = readField<DesktopSystemUiController>(activity, "desktopSystemUi")
                            readField<android.widget.PopupWindow?>(controller, "activePanelPopup") == null
                        } }
                    }
                } finally {
                    onMain { activity.window.setLayout(originalWidth, originalHeight) }
                }
            }
        } finally {
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, originalFont)
        }
    }

    private fun saveTopBarScreenshot(name: String, activity: MainActivity, ensureUnobscured: Boolean = true) {
        if (ensureUnobscured) dismissPairingRationale(activity)
        val directory = instrumentation.targetContext.getExternalFilesDir("topbar46")
            ?: error("Top-bar screenshot directory is unavailable")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create screenshot directory: $directory" }
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
            ?: error("Screenshot capture failed: $name")
        try {
            val file = java.io.File(directory, "$name.png")
            file.outputStream().use { output ->
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) {
                    "Screenshot encoding failed: $file"
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun withNarrowDisplay(block: () -> Unit) {
        fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText() }
        val originalSize = shell("wm size")
        val originalDensity = shell("wm density")
        val overrideSize = Regex("Override size:\\s*(\\d+x\\d+)").find(originalSize)?.groupValues?.get(1)
        try {
            val commandOutput = shell("wm size 400x400")
            val actualSize = shell("wm size")
            assertTrue("Narrow size command failed: output=$commandOutput size=$actualSize density=$originalDensity",
                Regex("Override size:\\s*400x400").containsMatchIn(actualSize))
            block()
        } finally {
            shell(if (overrideSize == null) "wm size reset" else "wm size $overrideSize")
            assertEquals("Original display size must be restored", originalSize.trim(), shell("wm size").trim())
            assertEquals("Display density must remain unchanged", originalDensity.trim(), shell("wm density").trim())
        }
    }

    private fun withDesktop(seconds: Boolean? = null, block: (ActivityScenario<MainActivity>) -> Unit) {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        store.save(
            original.copy(
                displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules,
                autoHideDock = false,
                finderEnabled = true,
                finderShowSeconds = seconds ?: original.finderShowSeconds,
                lockLandscape = false,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                instrumentation.waitForIdleSync()
                dismissPairingRationale(activity)
                block(scenario)
            }
        } finally {
            store.save(original)
        }
    }

    private fun applyDesktopInsets(activity: MainActivity) {
        MainActivity::class.java.getDeclaredMethod("applyDesktopSafeInsets")
            .apply { isAccessible = true }.invoke(activity)
    }

    private fun globalVisibleRectOnScreen(view: View, result: Rect): Boolean {
        if (!view.getGlobalVisibleRect(result)) return false
        val rootLocation = IntArray(2).also(view.rootView::getLocationOnScreen)
        result.offset(rootLocation[0], rootLocation[1])
        return true
    }

    private fun findVisibleButton(view: View, text: String): View? {
        if (view is android.widget.TextView && view.text.toString() == text && view.isShown && view.isClickable) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findVisibleButton(view.getChildAt(index), text)?.let { return it }
        }
        return null
    }

    private fun assertPairingRationaleAbsent(activity: MainActivity) {
        assertTrue("notification rationale must not cover test interactions",
            readField<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") == null &&
                findVisibleButton(rootLayer(activity), "暂不允许") == null)
    }

    private fun dismissPairingRationale(activity: MainActivity) {
        instrumentation.waitForIdleSync()
        if (!onMainValue { readField<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") != null }) return
        lateinit var button: View
        await("visible notification rationale negative action") { onMainValue {
            val candidate = findVisibleButton(rootLayer(activity), "暂不允许") ?: return@onMainValue false
            val visible = Rect()
            val pos = IntArray(2).also(candidate::getLocationOnScreen)
            if (!globalVisibleRectOnScreen(candidate, visible) ||
                visible != Rect(pos[0], pos[1], pos[0] + candidate.width, pos[1] + candidate.height)) return@onMainValue false
            val snackbar = readField<java.lang.ref.WeakReference<com.google.android.material.snackbar.Snackbar>?>(
                DesktopFeedback, "snackbarRef",
            )?.get()?.view
            if (snackbar != null && snackbar.isShown && snackbar.rootView === candidate.rootView) {
                val snackbarRect = Rect()
                if (globalVisibleRectOnScreen(snackbar, snackbarRect) &&
                    snackbarRect.contains(pos[0] + candidate.width / 2, pos[1] + candidate.height / 2)) return@onMainValue false
            }
            button = candidate
            true
        } }
        val position = IntArray(2)
        onMain { button.getLocationOnScreen(position) }
        val x = position[0] + button.width / 2f
        val y = position[1] + button.height / 2f
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            if (action == android.view.MotionEvent.ACTION_DOWN) SystemClock.sleep(80)
        }
        await("notification rationale dismissed by touch") { onMainValue {
            readField<DesktopMaterialDialogHandle?>(activity, "pairingPermissionDialog") == null &&
                findVisibleButton(rootLayer(activity), "暂不允许") == null
        } }
    }

    private fun focusIndicatorTargetMatches(activity: MainActivity, target: View): Boolean {
        val root = rootLayer(activity)
        val indicator = root.findViewWithTag<View>("topbar-focus-indicator") ?: return false
        return indicator.visibility == View.VISIBLE &&
            indicator.alpha == 1f &&
            abs(indicator.translationX - indicatorTargetX(target)) < 1f
    }

    private fun indicatorTargetX(target: View): Float {
        val host = target.parent as? ViewGroup ?: error("focus target has no host")
        return (host.left + target.left).toFloat()
    }

    private fun assertGloballyUsable(view: View) {
        val visible = Rect()
        assertTrue("overflow is absent from the visible window: ${describeAncestors(view)}", view.getGlobalVisibleRect(visible))
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val centerX = location[0] + view.width / 2
        val centerY = location[1] + view.height / 2
        assertTrue("overflow center is clipped out of the window", visible.contains(centerX, centerY))
        val minimumVisiblePx = (20f * view.resources.displayMetrics.density).roundToInt()
        assertTrue(
            "overflow is only ${visible.width()}x${visible.height()}px visible",
            visible.width() >= minimumVisiblePx && visible.height() >= minimumVisiblePx,
        )
    }

    private fun assertRunningIconFits(view: View) {
        val button = view as MaterialButton
        val visible = Rect()
        assertTrue("running entry is not globally visible: ${describeAncestors(button)}", button.getGlobalVisibleRect(visible))
        val location = IntArray(2)
        button.getLocationOnScreen(location)
        val full = Rect(location[0], location[1], location[0] + button.width, location[1] + button.height)
        assertEquals("running entry must not be clipped: ${describeAncestors(button)}", full, visible)

        val drawable = button.compoundDrawablesRelative[0] ?: error("running icon missing")
        val bounds = drawable.bounds
        assertTrue("running icon bounds must be nonempty: $bounds", bounds.width() > 0 && bounds.height() > 0)
        val originX = if (button.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            button.width - button.paddingRight - bounds.width()
        } else {
            button.paddingLeft
        }
        val left = originX + bounds.left
        val right = left + bounds.width()
        val top = button.paddingTop + (button.height - button.paddingTop - button.paddingBottom - bounds.height()) / 2 + bounds.top
        val bottom = top + bounds.height()
        assertTrue("running icon must fit inside entry: [$left,$top,$right,$bottom] / ${button.width}x${button.height}",
            left >= 0 && right <= button.width && top >= 0 && bottom <= button.height)
        assertTrue("running icon must be horizontally centered: [$left,$right] / ${button.width}",
            abs((left + right) / 2f - button.width / 2f) <= 1f)
    }

    private fun describeAncestors(view: View): String {
        val entries = mutableListOf<String>()
        var current: View? = view
        while (current != null) {
            val rect = Rect()
            val location = IntArray(2)
            current.getLocationOnScreen(location)
            val visible = current.getGlobalVisibleRect(rect)
            entries += "${current.javaClass.simpleName}(tag=${current.tag},pos=${location[0]},${location[1]}," +
                "size=${current.width}x${current.height},visible=$visible:$rect,alpha=${current.alpha}," +
                "translation=${current.translationX},${current.translationY},layoutPending=${current.isLayoutRequested})"
            current = current.parent as? View
        }
        return entries.joinToString(" -> ")
    }

    private fun focusedIdentity(activity: MainActivity): String? {
        val manager = readField<NiriStyleWindowManager>(activity, "niriManager")
        val focusedId = manager.snapshot().focusedWindowId.takeIf { it >= 0 } ?: return null
        return readField<Map<Int, DesktopApp>>(activity, "windowApps")[focusedId]?.instanceKey
    }

    private fun runningApps(activity: MainActivity): List<DesktopApp> =
        readField<Map<Int, DesktopApp>>(activity, "windowApps").values
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.instanceKey }

    private fun open(activity: MainActivity, app: DesktopApp) {
        assertPairingRationaleAbsent(activity)
        MainActivity::class.java.getDeclaredMethod(
            "openAppFromChrome",
            DesktopApp::class.java,
            View::class.java,
        ).apply { isAccessible = true }.invoke(activity, app, null)
    }

    private fun rootLayer(activity: MainActivity): ViewGroup =
        readField<FrameLayout>(activity, "rootLayer")

    private fun findByDescription(view: View, description: String): View? {
        if (view.contentDescription?.toString() == description) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findByDescription(view.getChildAt(index), description)?.let { return it }
        }
        return null
    }

    private fun assertTopBarAnimationFramesDoNotOverlap(activity: MainActivity, targetWidth: Int) {
        val done = java.util.concurrent.CountDownLatch(1)
        val failures = mutableListOf<String>()
        var sampled = 0
        var geometry = ""
        lateinit var listener: android.view.ViewTreeObserver.OnDrawListener
        onMain {
            val root = rootLayer(activity)
            var remaining = 12
            listener = android.view.ViewTreeObserver.OnDrawListener {
                val bar = readField<View>(activity, "finderBar")
                if (bar.width == targetWidth && bar.paddingLeft == 127) {
                    val center = root.findViewWithTag<View>("topbar-center-pill")
                    val master = findByDescription(root, "应用启动器与系统菜单")
                    val launcher = master ?: findByDescription(root, "应用启动器与运行应用") ?: findByDescription(root, "应用启动器")
                    val control = findByDescription(root, "控制中心")?.takeIf { it.isShown }
                    val rects = listOfNotNull(launcher, center, control).map { view ->
                        Rect().also { view.getGlobalVisibleRect(it) }
                    }
                    if (rects.size == (if (master != null) 2 else 3) && rects.all { !it.isEmpty }) sampled++
                    else failures += "top bar section not visible during frame: $rects"
                    if (rects.size >= 2 && (Rect.intersects(rects[0], rects[1]) || (rects.size == 3 && Rect.intersects(rects[1], rects[2])))) {
                        failures += "overlap during frame: $rects"
                    }
                    val safe = Rect().also { rect ->
                        val pos = IntArray(2).also(bar::getLocationOnScreen)
                        rect.set(pos[0] + bar.paddingLeft, pos[1] + bar.paddingTop,
                            pos[0] + bar.width - bar.paddingRight, pos[1] + bar.height - bar.paddingBottom)
                    }
                    listOfNotNull(launcher, center, control).forEach { view ->
                        val pos = IntArray(2).also(view::getLocationOnScreen)
                        val full = Rect(pos[0], pos[1], pos[0] + view.width, pos[1] + view.height)
                        val visible = Rect()
                        if (!view.getGlobalVisibleRect(visible) || visible != full || !safe.contains(full)) {
                            failures += "incomplete section on draw: $full / $visible / $safe"
                        }
                    }
                    val workspace = readField<View>(activity, "windowLayer")
                    val workspacePos = IntArray(2).also(workspace::getLocationOnScreen)
                    if (center != null) {
                        val pos = IntArray(2).also(center::getLocationOnScreen)
                        if (pos[1] + center.height > workspacePos[1]) failures += "center overlaps workspace on draw"
                        val dock = readField<View>(activity, "dockGlass")
                        val dockPos = IntArray(2).also(dock::getLocationOnScreen)
                        if (dockPos[1] < pos[1] + center.height) failures += "top dock overlaps center on draw"
                        if (!dock.isShown || dockPos[1] + dock.height > workspacePos[1]) {
                            failures += "visible top dock bottom=${dockPos[1] + dock.height} exceeds workspace top=${workspacePos[1]} on draw"
                        }
                    }
                    if (failures.isNotEmpty() && geometry.isEmpty()) {
                        val barPos = IntArray(2).also(bar::getLocationOnScreen)
                        val rootPos = IntArray(2).also(root::getLocationOnScreen)
                        val shell = readField<View>(activity, "shellContent")
                        val shellPos = IntArray(2).also(shell::getLocationOnScreen)
                        val centerPos = center?.let { IntArray(2).also(it::getLocationOnScreen) }
                        val margins = workspace.layoutParams as? ViewGroup.MarginLayoutParams
                        geometry = "bar=(${barPos[0]},${barPos[1]},${bar.width},${bar.height}) minHeight=${bar.minimumHeight} " +
                            "center=(${centerPos?.get(0)},${centerPos?.get(1)} - ${centerPos?.get(0)?.plus(center?.width ?: 0)},${centerPos?.get(1)?.plus(center?.height ?: 0)}) workspaceTop=${workspacePos[1]} " +
                            "workspaceMargins=${margins?.leftMargin},${margins?.topMargin},${margins?.rightMargin},${margins?.bottomMargin} " +
                            "shellPos=${shellPos[0]},${shellPos[1]} shellPadding=${shell.paddingLeft},${shell.paddingTop},${shell.paddingRight},${shell.paddingBottom} rootPos=${rootPos[0]},${rootPos[1]}"
                    }
                    if (--remaining == 0) done.countDown()
                }
                if (remaining > 0) root.postInvalidateOnAnimation()
            }
            root.viewTreeObserver.addOnDrawListener(listener)
            root.postInvalidateOnAnimation()
        }
        val completed: Boolean
        try {
            completed = done.await(3, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            onMain {
                val observer = rootLayer(activity).viewTreeObserver
                if (observer.isAlive) observer.removeOnDrawListener(listener)
            }
        }
        if (!completed || sampled == 0 || failures.isNotEmpty()) {
            saveTopBarScreenshot("narrow-${targetWidth}-failure", activity, ensureUnobscured = false)
        }
        assertTrue("top bar frame sampling timed out", completed)
        assertTrue("top bar sections were not sampled", sampled > 0)
        assertTrue("$geometry ${failures.joinToString()}", failures.isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(instance: Any, name: String): T =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance) as T

    private fun onMainValue(block: () -> Boolean): Boolean {
        var result = false
        instrumentation.runOnMainSync { result = block() }
        return result
    }

    private fun onMain(block: () -> Unit) {
        instrumentation.runOnMainSync(block)
    }

    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(5)
        }
        throw AssertionError("Timed out: $stage")
    }

    private fun android.view.Menu.findItemIndexByTitle(title: String): Int =
        (0 until size()).firstOrNull { getItem(it).title.toString() == title }
            ?: error("menu item missing: $title")
}
