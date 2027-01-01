package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NiriWorkspaceIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test
    fun edgeButtonTapReachesChildAndNormalDragResizes() {
        val downs = AtomicInteger()
        val ups = AtomicInteger()
        val cancels = AtomicInteger()
        val clicks = AtomicInteger()
        val finishes = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: MainActivity
            lateinit var frame: BorderlessDesktopWindow
            lateinit var probe: View
            scenario.onActivity { host = it }
            dismissPairingPermissionDialog(host)
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                fun dp(value: Int) = (value * density).toInt()
                val layer = FrameLayout(activity)
                activity.addContentView(layer, ViewGroup.LayoutParams(-1, -1))
                frame = BorderlessDesktopWindow(activity, 99999, { frame.setFullscreenState(false) }, {}, {}, {}, { _, _ -> }, { _, _ -> }, { _, _ -> finishes.incrementAndGet() })
                val frameWidth = minOf(dp(360), activity.resources.displayMetrics.widthPixels - dp(60))
                layer.addView(frame, FrameLayout.LayoutParams(frameWidth, dp(260)).apply {
                    leftMargin = dp(60)
                    topMargin = dp(60)
                })
                probe = View(activity).apply {
                    isClickable = true
                    setOnTouchListener { view, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> { downs.incrementAndGet(); view.parent.requestDisallowInterceptTouchEvent(true) }
                            MotionEvent.ACTION_UP -> ups.incrementAndGet()
                            MotionEvent.ACTION_CANCEL -> cancels.incrementAndGet()
                        }
                        false
                    }
                    setOnClickListener { clicks.incrementAndGet() }
                }
                readField<FrameLayout>(frame, "contentHost").addView(probe, FrameLayout.LayoutParams(dp(36), dp(48)).apply { topMargin = dp(80) })
            }
            await("edge probe visible") { runOnMain { probe.isShown && probe.width > 0 && frame.width > 0 } }
            val point = runOnMain {
                val location = IntArray(2).also(probe::getLocationOnScreen)
                Pair(location[0] + 10f * probe.resources.displayMetrics.density, location[1] + probe.height / 2f)
            }
            val before = runOnMain { frame.currentBounds() }
            tapScreen(point)
            assertEquals(1, downs.get())
            assertEquals(1, ups.get())
            assertEquals(1, clicks.get())
            assertEquals(before, runOnMain { frame.currentBounds() })

            val downTime = SystemClock.uptimeMillis()
            val endX = point.first - 35f * context.resources.displayMetrics.density
            for ((action, x) in listOf(MotionEvent.ACTION_DOWN to point.first, MotionEvent.ACTION_MOVE to endX, MotionEvent.ACTION_UP to endX)) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, point.second, 0)
                try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(80)
                if (action == MotionEvent.ACTION_MOVE) {
                    await("resize applied before pointer up") { runOnMain { frame.currentBounds().left < before.left } }
                }
            }
            instrumentation.waitForIdleSync()
            val after = runOnMain { frame.currentBounds() }
            assertEquals(2, downs.get())
            assertEquals(1, ups.get())
            assertEquals(1, cancels.get())
            assertEquals(1, clicks.get())
            assertEquals(1, finishes.get())
            assertTrue(
                "left edge must follow the drag: before=$before after=$after",
                after.left < before.left && after.right == before.right,
            )
            val pointAfter = runOnMain {
                val location = IntArray(2).also(probe::getLocationOnScreen)
                Pair(location[0] + 10f * probe.resources.displayMetrics.density, location[1] + probe.height / 2f)
            }
            tapScreen(pointAfter)
            assertEquals(3, downs.get())
            assertEquals(2, ups.get())
            assertEquals(2, clicks.get())
            assertEquals(1, finishes.get())
        }
    }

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

    internal fun withTabbedWorkspace(
        afterMove: (() -> Unit)? = null,
        defaultTabs: Boolean = false,
        check: (MainActivity.DesktopHost, DesktopSpaces, NiriStyleWindowManager) -> Unit,
    ) {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules,
                columnLayout = NiriColumnLayout(tabbed = defaultTabs),
                tabStyle = NiriTabStyle(hideSingle = defaultTabs), followWorkspaceMove = true))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity { host = readField(it, "desktopHost") }
                await("window layer measured") { runOnMain { host.windowLayer.width > 0 } }
                val spaces = host.windowManagementState.spaces
                val manager = host.niriManager
                scenario.onActivity { activity ->
                    fun insert(id: Int, column: Int): NiriWorkspaceState {
                        val app = app("row$id")
                        val frame = BorderlessDesktopWindow(activity, id, {}, {}, {}, {}, { _, _ -> },
                            { _, _ -> }, { _, _ -> })
                        frame.setContent(TextView(activity).apply {
                            text = app.label
                            gravity = android.view.Gravity.CENTER
                        })
                        host.columnViews[id] = frame
                        host.windowApps[id] = app
                        spaces.assigned[id] = spaces.current
                        host.windowLayer.addView(frame, FrameLayout.LayoutParams(200,200))
                        return manager.addWindow(id, app, Rect(0,0,200,200), false, columnId = column)
                    }
                    val column = insert(31, -1).columns.single().columnId
                    insert(32, column)
                    insert(33, column)
                    insert(40, -1)
                    host.applyWorkspaceState(manager.focusWindow(32), animateLayout = false)
                    if (!defaultTabs) assertTrue(host.executeDesktopAction(DesktopShortcutAction.ToggleTabs, 32))
                }
                await("tab indicator tracks the selected frame") { runOnMain {
                    val frame = host.columnViews.getValue(32)
                    val bar = spaces.indicators.values.singleOrNull()
                    bar != null && bar.childCount == 3 && bar.height == frame.height &&
                        bar.getChildAt(0).height > frame.height / 7
                } }
                scenario.onActivity { check(host, spaces, manager) }
                afterMove?.invoke()
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (old == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", old)
            assertTrue(edit.commit())
        }
    }

    @Test
    fun wallpaperTransitionOutput() = checkWallpaperOutput(false)

    @Test
    fun editedWallpaperTransitionOutput() = checkWallpaperOutput(true)

    @Test
    fun overviewTransitionOutput() = checkWallpaperOutput(false, overview = true)

    private fun captureWallpaperFrame(
        desktop: MainActivity.DesktopHost, surface: View, output: android.graphics.Bitmap,
        animation: () -> android.animation.ValueAnimator, ms: Int,
    ): IntArray {
        val width = output.width
        val height = output.height
        val committed = java.util.concurrent.CountDownLatch(1)
        runOnMain {
            animation().currentPlayTime = ms.toLong()
            surface.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
            surface.invalidate()
        }
        assertTrue(committed.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val done = java.util.concurrent.CountDownLatch(1)
        val status = AtomicInteger(-1)
        runOnMain {
            val xy = IntArray(2)
            surface.getLocationInWindow(xy)
            android.view.PixelCopy.request(desktop.hostActivity.window,
                Rect(xy[0], xy[1], xy[0]+width, xy[1]+height), output, {
                    status.set(it)
                    done.countDown()
                }, android.os.Handler(android.os.Looper.getMainLooper()))
        }
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(android.view.PixelCopy.SUCCESS, status.get())
        return IntArray(width*height).also { output.getPixels(it,0,width,0,0,width,height) }
    }

    @Test
    fun wallpaperFrameSequence() = captureSequence(PaperEffect.pool, "wallpaper175.rgba")

    @Test
    fun wallpaperEdgeFrames() = captureSequence(listOf(PaperEffect.Fade, PaperEffect.Pixelate), "edges175.rgba")

    private fun captureSequence(effects: List<PaperEffect>, filename: String) {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 33)
        assumeFalse(AppMotion.reducedMotion(context))
        val width = 64
        val height = 40
        val output = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val pattern = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until height) for (x in 0 until width) {
            val green = (x / 8 + y / 5) % 2
            pattern.setPixel(x, y, android.graphics.Color.rgb(0, green * 255, 255))
        }
        lateinit var desktop: MainActivity.DesktopHost
        lateinit var surface: FrameLayout
        lateinit var incoming: WallpaperImageView
        lateinit var outgoing: WallpaperImageView
        lateinit var motion: android.animation.ValueAnimator
        val geometry = WallpaperGeometry(37.0, .375f, .625f, 1f, 11)
        withTabbedWorkspace(afterMove = {
            try {
                await("transition layers ready") { runOnMain { incoming.width == width && incoming.isHardwareAccelerated } }
                await("transition window focused") { runOnMain { surface.hasWindowFocus() } }
                context.openFileOutput(filename, Context.MODE_PRIVATE).buffered().use { stream ->
                    val bytes = ByteArray(width * height * 4)
                    for (effect in effects) {
                        runOnMain {
                            incoming.setRenderEffect(null)
                            outgoing.setRenderEffect(null)
                            incoming.alpha = 0f
                            motion = wallpaperBlend(incoming, outgoing, WallpaperTransitions(effect, PaperEasing.Linear),
                                effect, 1000, WallpaperRenderSettings.Default, geometry)
                            motion.start()
                            motion.pause()
                        }
                        for (i in 0..60) {
                            val pixels = captureWallpaperFrame(desktop, surface, output, { motion }, (i * 1000 + 30) / 60)
                            for ((j, color) in pixels.withIndex()) {
                                bytes[j * 4] = (color ushr 16).toByte()
                                bytes[j * 4 + 1] = (color ushr 8).toByte()
                                bytes[j * 4 + 2] = color.toByte()
                                bytes[j * 4 + 3] = (color ushr 24).toByte()
                            }
                            stream.write(bytes)
                        }
                        runOnMain { motion.cancel() }
                    }
                }
            } finally {
                runOnMain { desktop.rootLayer.removeView(surface) }
            }
        }) { host, _, _ ->
            desktop = host
            outgoing = WallpaperImageView(host.hostActivity).apply {
                setImageDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.RED))
            }
            incoming = WallpaperImageView(host.hostActivity).apply { setImageBitmap(pattern) }
            surface = FrameLayout(host.hostActivity).apply {
                elevation = host.dp(80).toFloat()
                addView(outgoing, FrameLayout.LayoutParams(-1, -1))
                addView(incoming, FrameLayout.LayoutParams(-1, -1))
            }
            host.rootLayer.addView(surface, FrameLayout.LayoutParams(width, height, android.view.Gravity.CENTER))
        }
    }

    private fun checkWallpaperOutput(custom: Boolean, overview: Boolean = false) {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 33)
        assumeFalse(AppMotion.reducedMotion(context))
        lateinit var desktop: MainActivity.DesktopHost
        lateinit var surface: FrameLayout
        lateinit var controller: DesktopWallpaperController
        val show = DesktopWallpaperController::class.java.getDeclaredMethod("showDrawable",
            android.graphics.drawable.Drawable::class.java, Int::class.javaPrimitiveType).apply { isAccessible = true }
        val motion = DesktopWallpaperController::class.java.getDeclaredField("motion").apply { isAccessible = true }
        var backdrop: OverviewWallpaper? = null
        fun display(color: Int, duration: Int) {
            show.invoke(controller, android.graphics.drawable.ColorDrawable(color), duration)
        }
        fun animation(): android.animation.ValueAnimator = if (overview) readField(requireNotNull(backdrop), "motion")
            else motion.get(controller) as android.animation.ValueAnimator
        val width = 128
        val height = 80
        val output = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        fun frame(ms: Int) = captureWallpaperFrame(desktop, surface, output, ::animation, ms)
        withTabbedWorkspace(afterMove = {
            try {
                await("wallpaper output ready") { runOnMain { surface.width == width && surface.isHardwareAccelerated } }
                val red = android.graphics.Color.RED
                val blue = android.graphics.Color.BLUE
                for (effect in if (custom) listOf(PaperEffect.Fade) else PaperEffect.pool) {
                    runOnMain {
                        val config = desktop.customization.copy(wallpaperCrossfadeMs = 1000,
                            wallpaperTransitions = if (custom) WallpaperTransitions(
                                effect, PaperEasing.Bezier, curve = WallpaperBezier(.25,.1,.25,1.0)
                            ) else WallpaperTransitions(effect, PaperEasing.Sine))
                        backdrop?.let { surface.removeView(it) }
                        controller.updateTransitions(if (overview) config.copy(
                            wallpaperTransitions = config.wallpaperTransitions.copy(effect = PaperEffect.None)
                        ) else config)
                        display(red, 0)
                        if (overview) {
                            backdrop = OverviewWallpaper(desktop.hostActivity, config.copy(
                                wallpaperTransitions = config.wallpaperTransitions.copy(effect = PaperEffect.None),
                                overviewPaper = OverviewPaper(enabled = true, effect = effect),
                            ), null, controller)
                            surface.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
                        }
                        display(blue, 1000)
                        if (overview) assertTrue(motion.get(controller) == null)
                        animation().pause()
                    }
                    val mid = frame(500)
                    val min = mid.minOf { android.graphics.Color.blue(it) }
                    val max = mid.maxOf { android.graphics.Color.blue(it) }
                    if (custom) {
                        assertTrue("custom midpoint $min..$max", min >= 202 && max <= 207)
                    } else if (effect == PaperEffect.Fade || effect == PaperEffect.Pixelate) {
                        assertTrue("$effect midpoint $min..$max", min >= 125 && max <= 130)
                    } else assertTrue("$effect spatial mask $min..$max", min < 20 && max > 180)
                    assertTrue("$effect background leak", mid.all {
                        android.graphics.Color.red(it) + android.graphics.Color.blue(it) >=
                            if (effect == PaperEffect.Stripes) 175 else 250
                    })
                    runOnMain { animation().end() }
                }
                if (overview) runOnMain {
                    display(red, 1000)
                    val first = animation()
                    first.pause()
                    display(blue, 1000)
                    display(android.graphics.Color.GREEN, 1000)
                    first.end()
                    animation().end()
                    val active = requireNotNull(backdrop)
                    assertEquals(android.graphics.Color.GREEN,
                        (active.image.drawable as android.graphics.drawable.ColorDrawable).color)
                    display(red, 1000)
                    val last = animation()
                    surface.removeView(active)
                    assertFalse(last.isRunning)
                    assertTrue(controller.overviewChanged == null)
                } else if (!custom) runOnMain {
                    controller.updateTransitions(desktop.customization.copy(wallpaperTransitions = WallpaperTransitions()))
                    display(red, 1000)
                    val first = animation()
                    first.pause()
                    first.currentPlayTime = 350
                    display(blue, 1000)
                    display(android.graphics.Color.GREEN, 1000)
                    assertTrue(first === animation())
                    first.end()
                    animation().end()
                    val current = surface.getChildAt(surface.childCount-1) as android.widget.ImageView
                    assertEquals(android.graphics.Color.GREEN, (current.drawable as android.graphics.drawable.ColorDrawable).color)
                    display(red, 0)
                    assertTrue(motion.get(controller) == null)
                }
            } finally {
                runOnMain { controller.dispose(); desktop.rootLayer.removeView(surface) }
            }
        }) { host, _, _ ->
            desktop = host
            surface = FrameLayout(host.hostActivity).apply { elevation = host.dp(80).toFloat() }
            host.rootLayer.addView(surface, FrameLayout.LayoutParams(width,height,android.view.Gravity.CENTER))
            controller = DesktopWallpaperController(host.hostActivity, surface) {}
        }
    }

    @Test
    fun videoWallpaperFillModes() {
        val name = "wallpaper165.mp4"
        context.openFileOutput(name, Context.MODE_PRIVATE).use { output ->
            instrumentation.context.assets.open("builtin-media/overview.mp4").use { it.copyTo(output) }
        }
        lateinit var host: MainActivity.DesktopHost
        lateinit var video: DesktopVideoWallpaperView
        fun settings(mode: WallpaperScaleMode) = WallpaperRenderSettings(scaleMode = mode)
        val strip = android.graphics.Bitmap.createBitmap(360,1,android.graphics.Bitmap.Config.ARGB_8888)
        fun verify(mode: WallpaperScaleMode) {
            runOnMain { video.setRenderSettings(settings(mode)) }
            await("video mode $mode") {
                val done = java.util.concurrent.CountDownLatch(1)
                val status = AtomicInteger(-1)
                runOnMain {
                    val pos = IntArray(2)
                    video.getLocationInWindow(pos)
                    val y = pos[1] + video.height / 2
                    android.view.PixelCopy.request(host.hostActivity.window, Rect(pos[0], y, pos[0]+360, y+1),
                        strip, { status.set(it); done.countDown() }, android.os.Handler(android.os.Looper.getMainLooper()))
                }
                assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
                val center = android.graphics.Color.green(strip.getPixel(180,0))
                val edge = android.graphics.Color.green(strip.getPixel(4,0))
                status.get() == android.view.PixelCopy.SUCCESS && center > 180 &&
                    (if (mode == WallpaperScaleMode.Pad) edge < 30 else edge > 180)
            }
        }
        withTabbedWorkspace(afterMove = {
            try {
                await("video layout") { runOnMain { video.width == 360 } }
                verify(WallpaperScaleMode.Pad)
                verify(WallpaperScaleMode.Tile)
            } finally {
                runOnMain { video.dispose(); host.rootLayer.removeView(video) }
            }
        }) { desktop, _, _ ->
            host = desktop
            video = DesktopVideoWallpaperView(host.hostActivity)
            video.elevation = host.dp(80).toFloat()
            host.rootLayer.addView(video, FrameLayout.LayoutParams(360,240,android.view.Gravity.CENTER))
            video.setSource(android.net.Uri.fromFile(context.getFileStreamPath(name)), settings(WallpaperScaleMode.Pad))
            video.play()
        }
    }

    @Test
    fun liveOverviewWallpaper() {
        lateinit var host: MainActivity.DesktopHost
        lateinit var overview: NiriOverview
        val video = "overview163.mp4"
        val html = "overview163.html"
        val still = "overview163.png"
        context.openFileOutput(video, Context.MODE_PRIVATE).use { output ->
            instrumentation.context.assets.open("builtin-media/overview.mp4").use { it.copyTo(output) }
        }
        context.openFileOutput(html, Context.MODE_PRIVATE).bufferedWriter().use {
            it.write("""<html><body style="background:cyan"><script>
                setInterval(function() {
                    document.body.style.background = document.body.style.background == 'cyan' ? 'yellow' : 'cyan'
                }, 800)
                </script></body></html>""")
        }
        context.openFileOutput(still, Context.MODE_PRIVATE).use { output ->
            val pixels = android.graphics.Bitmap.createBitmap(64, 36, android.graphics.Bitmap.Config.ARGB_8888)
            pixels.eraseColor(android.graphics.Color.MAGENTA)
            assertTrue(pixels.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
        }
        fun change(name: String) {
            val uri = android.net.Uri.fromFile(context.getFileStreamPath(name)).toString()
            host.wallpaperController.apply(host.customization.copy(
                wallpaperMode = DesktopWallpaperMode.Local, wallpaperActiveUri = uri,
                wallpaperUris = listOf(uri), wallpaperRotationEnabled = false, wallpaperDayNightEnabled = false,
            ))
        }
        val sample = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        fun pixel(): Int {
            val done = java.util.concurrent.CountDownLatch(1)
            val result = AtomicInteger(-1)
            runOnMain {
                val position = IntArray(2)
                overview.getLocationInWindow(position)
                val x = position[0] + host.dp(6)
                val y = position[1] + overview.height / 2
                android.view.PixelCopy.request(host.hostActivity.window, Rect(x,y,x+1,y+1), sample, {
                    result.set(it)
                    done.countDown()
                }, android.os.Handler(android.os.Looper.getMainLooper()))
            }
            assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(android.view.PixelCopy.SUCCESS, result.get())
            return sample.getPixel(0,0)
        }
        fun verifyMoving(source: String) {
            var cyan = false
            var yellow = false
            var color = 0
            val deadline = SystemClock.uptimeMillis() + 16000
            while ((!cyan || !yellow) && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(130)
                color = pixel()
                if (android.graphics.Color.green(color) > 190) {
                    cyan = cyan || android.graphics.Color.red(color) < 50 && android.graphics.Color.blue(color) > 190
                    yellow = yellow || android.graphics.Color.blue(color) < 50 && android.graphics.Color.red(color) > 190
                }
            }
            assertTrue("$source cyan=$cyan yellow=$yellow last=${color.toUInt().toString(16)}", cyan && yellow)
        }
        withTabbedWorkspace(afterMove = {
            await("overview ready") { runOnMain { overview.width > 0 && overview.isShown } }
            verifyMoving(video)
            runOnMain { change(still) }
            await("still image replaces video") { pixel() == android.graphics.Color.MAGENTA }
            runOnMain { change(html) }
            verifyMoving(html)
            runOnMain {
                overview.applyProgress(0f)
                overview.settle(false)
                assertTrue(host.wallpaperController.overviewChanged == null)
            }
        }) { desktop, _, _ ->
            host = desktop
            host.customization = host.customization.copy(overviewPaper = OverviewPaper(enabled = true))
            change(video)
            overview = host.createSpaceOverview()
            overview.applyProgress(1f)
        }
    }

    @Test
    fun independentOverviewImage() {
        val bitmap = android.graphics.Bitmap.createBitmap(24, 16, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.CYAN)
        context.openFileOutput("overview162.png", Context.MODE_PRIVATE).use {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        val uri = android.net.Uri.fromFile(context.getFileStreamPath("overview162.png")).toString()
        lateinit var backdrop: OverviewWallpaper
        withTabbedWorkspace(afterMove = {
            await("independent overview wallpaper loaded") { runOnMain {
                val image = backdrop.image.drawable as? android.graphics.drawable.BitmapDrawable
                image?.bitmap?.getPixel(0, 0) == android.graphics.Color.CYAN
            } }
        }) { host, _, _ ->
            host.customization = host.customization.copy(
                wallpaperUris = listOf(uri),
                overviewPaper = OverviewPaper(enabled = true, follow = false, source = uri),
            )
            val overview = host.createSpaceOverview()
            overview.applyProgress(1f)
            backdrop = overview.getChildAt(0) as OverviewWallpaper
        }
    }

    @Test
    fun stationaryOverviewWallpaper() = withTabbedWorkspace { host, spaces, _ ->
        host.customization = host.customization.copy(overviewPaper = OverviewPaper())
        val plain = host.createSpaceOverview()
        assertFalse(plain.getChildAt(0) is OverviewWallpaper)
        plain.settle(false)
        assertTrue(spaces.overview == null)
        host.customization = host.customization.copy(overviewPaper = OverviewPaper(enabled = true))
        val overview = host.createSpaceOverview()
        val paper = overview.getChildAt(0) as OverviewWallpaper
        val w = host.windowLayer.width
        val h = host.windowLayer.height
        overview.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        overview.layout(0, 0, w, h)
        assertEquals(w, paper.width)
        assertEquals(h, paper.height)
        for (index in 0..60) {
            val p = index / 60f
            overview.applyProgress(p)
            assertEquals(p, overview.alpha, 0.00001f)
            assertEquals(1f, overview.scaleX * paper.scaleX, 0.00001f)
            assertEquals(1f, overview.scaleY * paper.scaleY, 0.00001f)
        }
        overview.applyProgress(0f)
        overview.settle(false)
        assertTrue(spaces.overview == null)
        assertFalse(paper.isAttachedToWindow)
    }

    @Test
    fun swapActiveTabsAndFocusAcrossWorkspaceEdges() = withTabbedWorkspace { host, spaces, manager ->
        val bindings = DesktopShortcutStore(context).load()
        fun press(action: DesktopShortcutAction) {
            val key = bindings.getValue(action)
            assertEquals(1, bindings.values.count { it == key })
            val event = shortcutEvent(key)
            assertTrue(host.hostActivity.dispatchKeyEvent(event))
            assertTrue(host.hostActivity.dispatchKeyEvent(KeyEvent.changeAction(event, KeyEvent.ACTION_UP)))
        }
        fun menu(id: Int, action: DesktopShortcutAction) =
            host.buildWindowActionItems(id).first { it.id == 30_002 }.children
                .single { it.id == 10_000 + action.ordinal }
        val original = spaces.current
        fun rows() = manager.snapshot().columns.map { column -> column.windows.map { it.windowId } }
        assertFalse(menu(32, DesktopShortcutAction.SwapWindowLeft).enabled)
        assertTrue(menu(32, DesktopShortcutAction.SwapWindowRight).enabled)
        press(DesktopShortcutAction.SwapWindowRight)
        assertEquals(listOf(listOf(31,40,33), listOf(32)), rows())
        assertEquals(32, manager.snapshot().focusedWindowId)
        assertEquals(40, spaces.tabs.values.single())
        assertEquals(setOf(31,33), spaces.hidden)
        menu(32, DesktopShortcutAction.SwapLeftStay).onInvoke()
        assertEquals(listOf(listOf(31,32,33), listOf(40)), rows())
        assertEquals(40, manager.snapshot().focusedWindowId)
        assertEquals(32, spaces.tabs.values.single())
        press(DesktopShortcutAction.SwapWindowLeft)
        assertEquals(40, spaces.tabs.values.single())
        press(DesktopShortcutAction.SwapRightStay)
        assertEquals(32, manager.snapshot().focusedWindowId)
        assertEquals(32, spaces.tabs.values.single())
        press(DesktopShortcutAction.FocusWindowOrWorkspaceDown)
        assertEquals(33, manager.snapshot().focusedWindowId)
        assertEquals(original, spaces.current)
        press(DesktopShortcutAction.FocusWindowOrWorkspaceDown)
        assertTrue(spaces.current != original)
        press(DesktopShortcutAction.FocusWindowOrWorkspaceUp)
        assertEquals(original, spaces.current)
        assertEquals(33, manager.snapshot().focusedWindowId)
        press(DesktopShortcutAction.FocusWindowOrWorkspaceUp)
        assertEquals(32, manager.snapshot().focusedWindowId)
        assertEquals(setOf(31,33), spaces.hidden)
    }

    @Test
    fun swappedWindowFrameContinuity() {
        assumeFalse(AppMotion.reducedMotion(context))
        val settled = java.util.concurrent.CountDownLatch(1)
        val samples = mutableListOf<FloatArray>()
        withTabbedWorkspace(afterMove = {
            assertTrue("Window exchange did not settle", settled.await(6, java.util.concurrent.TimeUnit.SECONDS))
            context.openFileOutput("swap158.csv", Context.MODE_PRIVATE).bufferedWriter().use { output ->
                output.write("startA,startB,xA,xB\n")
                for (frame in samples) output.write(frame.joinToString(",") + "\n")
            }
            assertTrue(samples.any { (a,b,x,_) -> x > a + 1 && x < b - 1 })
            for ((a,b,x,y) in samples) assertEquals("Exchange desynchronized", a + b, x + y, 1f)
        }) { host, _, manager ->
            host.applyWorkspaceState(manager.snapshot(), animateLayout = false)
            val left = host.columnViews.getValue(32) as BorderlessDesktopWindow
            val right = host.columnViews.getValue(40) as BorderlessDesktopWindow
            val a = left.currentBounds().left.toFloat()
            val b = right.currentBounds().left.toFloat()
            assertTrue(a < b)
            assertTrue(host.executeDesktopAction(DesktopShortcutAction.SwapRightStay, 32))
            val layer = host.windowLayer
            layer.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val x = left.x + left.pivotX * (1f - left.scaleX)
                    val y = right.x + right.pivotX * (1f - right.scaleX)
                    samples.add(floatArrayOf(a,b,x,y))
                    if (x == b && y == a) {
                        layer.viewTreeObserver.removeOnPreDrawListener(this)
                        settled.countDown()
                    }
                    return true
                }
            })
        }
    }

    @Test
    fun defaultTabsRespectManualOverride() = withTabbedWorkspace(defaultTabs = true) { host, spaces, manager ->
        assertEquals(setOf(31, 33), spaces.hidden)
        assertEquals(2, spaces.tabs.size)
        assertEquals(host.dp(16), manager.snapshot().gap)
        assertTrue(host.executeDesktopAction(DesktopShortcutAction.ToggleTabs, 32))
        host.applyWorkspaceState(manager.focusWindow(31), animateLayout = false)
        assertTrue(spaces.hidden.isEmpty())
        assertEquals(listOf(40), spaces.tabs.values.toList())
    }

    @Test
    fun tabbedColumnsAndIndexedActions() = withTabbedWorkspace { host, spaces, manager ->
        val bar = spaces.indicators.values.single()
        assertEquals(setOf(31,33), spaces.hidden)
        assertTrue(bar.getChildAt(1).isSelected)
        assertEquals(host.dp(4), bar.width)
        assertTrue(bar.getChildAt(2).performClick())
        assertEquals(33, manager.snapshot().focusedWindowId)
        assertTrue(bar === spaces.indicators.values.single())
        host.executeDesktopAction(DesktopShortcutAction.MoveUp, 33)
        assertEquals(listOf(31,33,32), manager.snapshot().columns.first().windows.map { it.windowId })
        host.columnMenu(33, ColumnRequest.Row).children.first().onInvoke()
        assertEquals(31, manager.snapshot().focusedWindowId)
        assertEquals(setOf(32,33), spaces.hidden)
        host.columnMenu(31, ColumnRequest.Move).children.last().onInvoke()
        assertEquals(40, manager.snapshot().columns.first().windows.single().windowId)
        host.columnMenu(31, ColumnRequest.Focus).children.first().onInvoke()
        assertEquals(40, manager.snapshot().focusedWindowId)
        host.columnMenu(40, ColumnRequest.Focus).children.last().onInvoke()
        assertEquals(31, manager.snapshot().focusedWindowId)
        host.executeDesktopAction(DesktopShortcutAction.ExpelWindow, 31)
        assertEquals(3, manager.snapshot().columns.size)
        assertEquals(2, spaces.indicators.values.single().childCount)
        assertEquals(1, spaces.hidden.size)
    }

    @Test
    fun workspaceTransferFrameContinuity() {
        assumeFalse(AppMotion.reducedMotion(context))
        val finished = java.util.concurrent.CountDownLatch(1)
        val frames = mutableListOf<FloatArray>()
        withTabbedWorkspace(afterMove = {
            assertTrue("No settled workspace frame", finished.await(6, java.util.concurrent.TimeUnit.SECONDS))
            val rows = frames.joinToString("\n") { it.joinToString(",") }
            context.openFileOutput("transfer154.csv", Context.MODE_PRIVATE).bufferedWriter().use {
                it.write("remaining,expectedX,expectedY,actualX,actualY\n")
                it.write(rows)
            }
            assertTrue("No intermediate frames", frames.any { it[0] > 0f && it[0] < 1f })
            for ((remaining, x, y, actualX, actualY) in frames) {
                assertEquals("x at $remaining", x, actualX, 1f)
                assertEquals("y at $remaining", y, actualY, 1f)
            }
        }) { host, _, manager ->
            host.applyWorkspaceState(manager.snapshot(), animateLayout = false)
            val tile = host.columnViews.getValue(32) as BorderlessDesktopWindow
            val layer = host.windowLayer
            val start = tile.currentBounds()
            host.switchSpace(NEW_SPACE_BELOW, moving = 32)
            val end = tile.currentBounds()
            val stride = layer.translationY
            assertTrue(stride > 0f)
            layer.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val remaining = layer.translationY / stride
                    val x = end.left + (start.left - end.left) * remaining
                    val y = end.top + (start.top - end.top) * remaining
                    frames.add(floatArrayOf(remaining, x, y,
                        tile.x + tile.pivotX * (1f - tile.scaleX),
                        tile.y + tile.pivotY * (1f - tile.scaleY) + layer.translationY))
                    if (remaining == 0f) {
                        layer.viewTreeObserver.removeOnPreDrawListener(this)
                        finished.countDown()
                    }
                    return true
                }
            })
        }
    }

    @Test
    fun transferTabsAcrossWorkspaces() = withTabbedWorkspace { host, spaces, manager ->
        val source = spaces.current
        val column = manager.snapshot().focusedWindow!!.columnId
        val original = manager.snapshot().windows.single { it.windowId == 31 }
        val start = (host.columnViews.getValue(32) as BorderlessDesktopWindow).currentBounds()
        val menu = host.workspaceMoveMenu(32, wholeColumn = false, enabled = true)
        menu.children.single { it.label == "在上方新建工作区" }.onInvoke()
        val above = spaces.current
        assertEquals(listOf(above, source), spaces.orderedIds().take(2))
        assertEquals(32, manager.snapshot().focusedWindowId)
        assertTrue(manager.snapshot().focusedWindow!!.columnId != column)
        assertEquals(source, spaces.previous)
        if (!AppMotion.reducedMotion(host.hostActivity)) {
            val tile = host.columnViews.getValue(32) as BorderlessDesktopWindow
            val pos = tile.currentBounds().top + tile.translationY + tile.pivotY * (1f - tile.scaleY)
            assertEquals(start.top.toFloat(), host.windowLayer.translationY + pos, 1f)
        }
        manager.setColumnWidth(NiriColumnWidth.Third)
        val retained = manager.snapshot().windows.single { it.windowId == 31 }
        assertEquals(original.widthNumerator, retained.widthNumerator)
        assertEquals(original.widthDenominator, retained.widthDenominator)
        assertEquals(3, manager.snapshot().focusedWindow!!.widthDenominator)
        host.switchSpace(-3)
        assertEquals(source, spaces.current)
        assertEquals(33, manager.snapshot().focusedWindowId)
        assertEquals(listOf(31, 33), spaces.tabOrder[source to column])
        host.customization = host.customization.copy(followWorkspaceMove = false)
        host.workspaceMoveMenu(33, wholeColumn = true, enabled = true)
            .children.single { it.label == "在下方新建工作区" }.onInvoke()
        val below = spaces.space(33)
        assertEquals(listOf(above, source, below), spaces.orderedIds().take(3))
        assertEquals(source, spaces.current)
        assertEquals(above, spaces.previous)
        assertEquals(40, manager.snapshot().focusedWindowId)
        assertEquals(below, spaces.space(31))
        assertEquals(listOf(31, 33), spaces.tabOrder[below to column])
        host.switchSpace(below)
        assertEquals(33, manager.snapshot().focusedWindowId)
        assertEquals(2, spaces.indicators.values.single().childCount)
        host.switchSpace(NEW_SPACE_BELOW, moving = 32, follow = false)
        assertEquals(below, spaces.current)
        assertEquals(33, manager.snapshot().focusedWindowId)
        val order = spaces.orderedIds()
        assertTrue(above !in order)
        assertEquals(spaces.space(32), order[order.indexOf(source) - 1])
        host.switchSpace(below, moving = 32, follow = true)
        assertEquals(32, manager.snapshot().focusedWindowId)
        assertEquals(2, manager.snapshot().windows.filter { spaces.space(it.windowId) == below }
            .map { it.columnId }.distinct().size)
        assertEquals(setOf(31, 40), spaces.hidden)
    }

    @Test
    fun tabIndicatorViewportEdges() {
        val style = NiriTabStyle()
        val viewport = Rect(0, 0, 540, 740)
        for (edge in TabEdge.entries) {
            val row = style.copy(edge = edge)
            val inset = row.copy(within = true).content(viewport, 2f, 540, 740)
            assertEquals(inset, row.content(viewport, 2f, 540, 740))
            assertEquals(inset, row.content(inset, 2f, 540, 740))
        }
        assertEquals(Rect(18, 0, 540, 740), style.content(Rect(6, 0, 540, 740), 2f, 540, 740))
        val scrolling = Rect(-31, 0, 509, 740)
        assertEquals(scrolling, style.content(scrolling, 2f, 540, 740))
    }

    @Test
    fun tabIndicatorFrames() {
        val spring = NiriDesktopSpring(800.0)
        val defaults = NiriTabStyle()
        assertTrue(defaults.visible(1))
        assertFalse(defaults.copy(hideSingle = true).visible(1))
        assertFalse(defaults.copy(enabled = false).visible(3))
        java.io.DataOutputStream(context.openFileOutput("tabs150.bin", Context.MODE_PRIVATE)).use { bytes ->
            for (density in 1..3) for (hz in listOf(60,90,120)) for (count in listOf(1,2,3,7)) {
                for (index in 0..(spring.durationMs.toInt()*hz + 999)/1000) {
                    val t = (1000*index + hz/2)/hz
                    for (spacing in listOf(0,3)) {
                        TabSegments.layout(641*density, count, defaults.copy(spacing=spacing), density.toFloat(),
                            spring.progressAtMillis(t)) { _, start, end ->
                            bytes.writeInt(start)
                            bytes.writeInt(end)
                        }
                    }
                }
            }
            for (edge in TabEdge.entries) {
                val bounds = defaults.copy(edge=edge, within=true).content(Rect(20,20,520,720), 2f, 540, 740)
                assertEquals(if (edge.vertical) 482 else 500, bounds.width())
                assertEquals(if (edge.vertical) 700 else 682, bounds.height())
            }
        }
    }

    @Test
    fun cursorSearchAndWindowEdges() {
        val mode = DesktopDisplayMode.Desktop
        val theme = SettingsSearch.find(context, "theme", mode).first()
        assertEquals(DesktopSettingsPanel.Category.Appearance, theme.page)
        assertEquals(null, theme.anchor)
        assertEquals("光标主题", SettingsSearch.find(context, "cursor theme", mode).first().anchor)
        assertEquals("闲置后隐藏光标", SettingsSearch.find(context, "cursor timeout", mode).first().anchor)
        instrumentation.runOnMainSync {
            val themed = androidx.appcompat.view.ContextThemeWrapper(context, R.style.AppTheme)
            val frame = BorderlessDesktopWindow(themed, 99, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, { _, _ -> })
            frame.setFreeformEnabled(true)
            frame.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, 900, 700)
            fun resolve(x: Int, y: Int): android.view.PointerIcon? {
                val p = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
                val pos = MotionEvent.PointerCoords().apply { this.x = x.toFloat(); this.y = y.toFloat() }
                val event = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_HOVER_MOVE, 1, arrayOf(p), arrayOf(pos),
                    0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0)
                return try { frame.onResolvePointerIcon(event, 0) } finally { event.recycle() }
            }
            fun icon(type: Int) = android.view.PointerIcon.getSystemIcon(themed, type)
            assertEquals(icon(android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW), resolve(1, 360))
            assertEquals(icon(android.view.PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW), resolve(450, 699))
            assertEquals(icon(android.view.PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW), resolve(1, 1))
            assertEquals(icon(android.view.PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW), resolve(899, 1))
            frame.setFreeformEnabled(false)
            assertFalse(resolve(1, 360) == icon(android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW))
        }
    }

    @Test
    fun cursorSettingsAndInput() {
        val store = DesktopCustomizationStore(context)
        val before = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val had = onboarding.contains("onboarding_complete_v1")
        val old = onboarding.getBoolean("onboarding_complete_v1", false)
        val config = DesktopCursor(CursorStyle.Accent, 48, true, 0)
        try {
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            store.save(before.copy(displayMode = DesktopDisplayMode.Desktop, cursor = config))
            assertEquals(config, store.load().cursor)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var root: DesktopPointerRoot
                val hidden = android.view.PointerIcon.getSystemIcon(context, android.view.PointerIcon.TYPE_NULL)
                fun pointer(action: Int, mouse: Boolean = true): MotionEvent {
                    val now = SystemClock.uptimeMillis()
                    val type = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_STYLUS
                    val props = MotionEvent.PointerProperties().apply { id = 0; toolType = type }
                    val coords = MotionEvent.PointerCoords().apply { x = root.width / 2f; y = root.height / 2f }
                    val source = if (mouse) android.view.InputDevice.SOURCE_MOUSE else android.view.InputDevice.SOURCE_STYLUS
                    return MotionEvent.obtain(now, now, action, 1, arrayOf(props), arrayOf(coords),
                        0, 0, 1f, 1f, 0, 0, source, 0)
                }
                fun resolve(mouse: Boolean = true): android.view.PointerIcon? {
                    val event = pointer(MotionEvent.ACTION_HOVER_MOVE, mouse)
                    return try { root.onResolvePointerIcon(event, 0) } finally { event.recycle() }
                }
                val timer = java.util.concurrent.CountDownLatch(1)
                scenario.onActivity { activity ->
                    root = MainActivity::class.java.getDeclaredField("rootLayer").apply {
                        isAccessible = true
                    }.get(activity) as DesktopPointerRoot
                    fun dispatch(action: Int) {
                        val event = pointer(action)
                        try { activity.dispatchGenericMotionEvent(event) } finally { event.recycle() }
                    }
                    fun shift(action: Int) {
                        val key = KeyEvent(action, KeyEvent.KEYCODE_SHIFT_LEFT)
                        key.source = android.view.InputDevice.SOURCE_KEYBOARD
                        activity.dispatchKeyEvent(key)
                    }
                    dispatch(MotionEvent.ACTION_HOVER_MOVE)
                    val visible = resolve()
                    assertTrue(visible != null && visible != hidden)
                    val stylus = resolve(false)
                    shift(KeyEvent.ACTION_DOWN)
                    shift(KeyEvent.ACTION_UP)
                    assertEquals(hidden, resolve())
                    assertEquals(stylus, resolve(false))
                    dispatch(MotionEvent.ACTION_SCROLL)
                    assertEquals(visible, resolve())
                    for (size in listOf(12, 24, 128)) {
                        val image = CursorArtwork.bitmap(CursorStyle.Dark, size)
                        assertEquals(size, image.width)
                        assertEquals(size, image.height)
                        image.recycle()
                    }
                    root.configure(config.copy(hideAfterMs = 100))
                    root.postDelayed({ timer.countDown() }, 160)
                }
                assertTrue(timer.await(5, java.util.concurrent.TimeUnit.SECONDS))
                scenario.onActivity {
                    assertEquals(hidden, resolve())
                    val event = pointer(MotionEvent.ACTION_HOVER_MOVE)
                    root.motion(event)
                    event.recycle()
                    assertTrue(resolve() != hidden)
                    root.configure(DesktopCursor())
                    java.io.DataOutputStream(context.openFileOutput("cursor148.bin", Context.MODE_PRIVATE)).use { output ->
                        val base = DesktopCursor()
                        output.writeInt(base.size)
                        output.writeBoolean(base.hideWhenTyping)
                        output.writeInt(base.hideAfterMs)
                        for (scale in 1..3) for (y in listOf(18, 162, 260, 425, 480)) {
                            val rect = CursorThemeField.bounds(Rect(0, 0, 960*scale, 540*scale),
                                Rect(706*scale, y*scale, 946*scale, (y+40)*scale), 4, scale.toFloat())
                            listOf(rect.left, rect.top, rect.width(), rect.height()).forEach { output.writeInt(it) }
                        }
                        val curves = SettingsCurves.load(context)
                        for (curve in listOf(curves.standardDecel, curves.fastEffects, curves.spatial)) {
                            for (ms in 0..curve.duration) output.writeDouble(curve.sample(ms.toFloat() / curve.duration))
                        }
                    }
                }
            }
        } finally {
            store.save(before)
            val edit = onboarding.edit()
            if (had) edit.putBoolean("onboarding_complete_v1", old) else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    @Test
    fun themeBackgroundLayers() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 31)
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val had = onboarding.contains("onboarding_complete_v1")
        val old = onboarding.getBoolean("onboarding_complete_v1", false)
        val style = PanelAppearance(backgroundOpacity = 37, wallpaperOnly = false)
        try {
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, surfaces = style))
            assertEquals(style, store.load().surfaces)
            context.openFileOutput("opacity146.bin", Context.MODE_PRIVATE).use { out ->
                for (i in 0..100) out.write(style.copy(backgroundOpacity = i).alpha())
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var backdrop: SettingsBackdrop
                lateinit var surface: FrameLayout
                lateinit var top: BorderlessDesktopWindow
                val visited = AtomicInteger()
                scenario.onActivity { activity ->
                    val scene = FrameLayout(activity)
                    val wallpaper = eightbitlab.com.blurview.BlurTarget(activity)
                    fun split(color: Int) = object : View(activity) {
                        private val paint = android.graphics.Paint().apply { this.color = color }
                        override fun onDraw(canvas: android.graphics.Canvas) {
                            canvas.drawColor(android.graphics.Color.BLACK)
                            canvas.drawRect(0f, 0f, (width / 2).toFloat(), height.toFloat(), paint)
                        }
                    }
                    wallpaper.addView(split(android.graphics.Color.BLUE))
                    scene.addView(wallpaper)
                    val icons = eightbitlab.com.blurview.BlurTarget(activity)
                    scene.addView(icons)
                    val workspace = FrameLayout(activity)
                    scene.addView(workspace)
                    fun frame(id: Int, content: View) = BorderlessDesktopWindow(activity, id,
                        {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, { _, _ -> }).apply {
                        background.alpha = 0
                        setContent(content)
                        workspace.addView(this, FrameLayout.LayoutParams(-1, -1))
                    }
                    val lower = frame(10, split(android.graphics.Color.RED))
                    SettingsBackdrop(lower, wallpaper, icons, workspace, 10).apply(null, true, 10, false)
                    surface = FrameLayout(activity)
                    top = frame(11, surface)
                    backdrop = SettingsBackdrop(surface, wallpaper, icons, workspace, 11) {
                        if (it == 10) visited.incrementAndGet()
                        it == 11
                    }
                    activity.addContentView(scene, ViewGroup.LayoutParams(-1, -1))
                }
                fun sample(name: String, effects: PanelAppearance): Int {
                    val committed = java.util.concurrent.CountDownLatch(1)
                    scenario.onActivity {
                        backdrop.apply(null, effects.backgroundOpacity < 100 && effects.blurEnabled,
                            (22f / surface.resources.displayMetrics.density).toInt(), effects.wallpaperOnly)
                        top.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                        top.invalidate()
                    }
                    assertTrue("No committed frame for $name", committed.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    instrumentation.waitForIdleSync()
                    scenario.onActivity {
                        assertTrue("Missing surface", surface.isShown && surface.width > 0 && surface.height > 0)
                        if (effects.blurEnabled) {
                            val view = surface.getChildAt(0)
                            assertTrue("Blur layer is not visible", view.isShown && view.width == surface.width)
                        }
                    }
                    val copied = java.util.concurrent.CountDownLatch(1)
                    val result = AtomicInteger(-1)
                    val bitmap = android.graphics.Bitmap.createBitmap(193, 1, android.graphics.Bitmap.Config.ARGB_8888)
                    scenario.onActivity { host ->
                        val pointInWindow = IntArray(2)
                        surface.getLocationInWindow(pointInWindow)
                        val x = pointInWindow[0] + surface.width / 2
                        val y = pointInWindow[1] + surface.height / 2
                        android.view.PixelCopy.request(host.window, Rect(x-96,y,x+97,y+1), bitmap, {
                            result.set(it)
                            copied.countDown()
                        }, android.os.Handler(android.os.Looper.getMainLooper()))
                    }
                    assertTrue(copied.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    assertEquals(android.view.PixelCopy.SUCCESS, result.get())
                    val value = bitmap.getPixel(0, 0)
                    val edge = bitmap.getPixel(96, 0)
                    assertEquals(android.graphics.Color.BLACK, bitmap.getPixel(192, 0))
                    if (effects.blurEnabled) {
                        val channel = if (effects.wallpaperOnly) android.graphics.Color.blue(edge)
                            else android.graphics.Color.red(edge)
                        assertTrue("$name edge channel $channel", channel in 1..254)
                    } else {
                        assertEquals(android.graphics.Color.RED, bitmap.getPixel(95, 0))
                        assertEquals(android.graphics.Color.BLACK, edge)
                    }
                    bitmap.recycle()
                    return value
                }
                val wallpaperColor = sample("wallpaper", style.copy(wallpaperOnly = true))
                assertEquals(0, visited.get())
                val windowColor = sample("window", style)
                assertTrue("No lower window sampled", visited.get() > 0)
                val offColor = sample("off", style.copy(blurEnabled = false))
                assertEquals(android.graphics.Color.BLUE, wallpaperColor)
                assertEquals(android.graphics.Color.RED, windowColor)
                assertEquals(android.graphics.Color.RED, offColor)
                assertEquals(0, surface.childCount)
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (had) edit.putBoolean("onboarding_complete_v1", old) else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    @Test
    fun physicalCornerEntryOpensAssignedPanels() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.getBoolean("onboarding_complete_v1", false)
        val had = onboarding.contains("onboarding_complete_v1")
        try {
            val corners = original.corners + mapOf(
                DesktopCorner.TopLeft to CornerAction.Idle, DesktopCorner.TopRight to CornerAction.Night,
                DesktopCorner.BottomLeft to CornerAction.Weather, DesktopCorner.BottomRight to CornerAction.Disabled,
            )
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, corners = corners))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                instrumentation.waitForIdleSync()
                fun enter(right: Boolean, bottom: Boolean) {
                    scenario.onActivity { activity ->
                        val root = activity.window.decorView
                        val x = if (right) root.width - 2f else 2f
                        val y = if (bottom) root.height - 2f else 2f
                        val now = SystemClock.uptimeMillis()
                        val e = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, x, y, 0)
                        e.source = android.view.InputDevice.SOURCE_MOUSE
                        activity.dispatchGenericMotionEvent(e)
                        e.recycle()
                    }
                }
                fun visible(label: String) = instrumentation.uiAutomation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByText(label)?.isNotEmpty() == true
                enter(false, false)
                await("idle corner") { visible("保持屏幕常亮") }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
                await("idle closed") { !visible("保持屏幕常亮") }
                enter(false, false)
                instrumentation.waitForIdleSync()
                assertFalse(visible("保持屏幕常亮"))
                enter(true, false)
                await("night corner") { visible("夜间护眼") }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
                await("night closed") { !visible("夜间护眼") }
                enter(false, true)
                await("weather corner") { visible("关闭天气") }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
                await("weather closed") { !visible("关闭天气") }
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (had) edit.putBoolean("onboarding_complete_v1", old) else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    @Test
    fun niriExpandAndEdgeMaximize() {
        val shortcuts = DesktopShortcutStore(context)
        assertEquals(67, DesktopShortcutAction.Scratchpad.ordinal)
        assertEquals(DesktopShortcut(KeyEvent.KEYCODE_F, ctrl = true, meta = true),
            shortcuts.defaultFor(DesktopShortcutAction.ExpandColumn))
        assertEquals(DesktopShortcut(KeyEvent.KEYCODE_M, meta = true),
            shortcuts.defaultFor(DesktopShortcutAction.MaximizeEdges))
        val manager = NiriStyleWindowManager(12)
        val floating = Rect(43, 87, 484, 427)
        val ids = intArrayOf(10, 20)
        manager.layout(intArrayOf(), 900, 600)
        manager.addWindow(10, app("left"), floating, false, width = NiriColumnWidth.Third)
        manager.addWindow(20, app("right"), floating, false, width = NiriColumnWidth.Third)
        val before = manager.layout(ids, 900, 600)
        fun NiriWorkspaceState.rect(id: Int) = windows.single { it.windowId == id }.bounds
        manager.focusWindow(20)
        val expanded = manager.expandColumn()
        assertEquals(before.rect(10), expanded.rect(10))
        assertEquals(888, expanded.rect(20).right)
        assertEquals(12, expanded.rect(20).left - expanded.rect(10).right)
        assertEquals(expanded.rect(20), manager.expandColumn().rect(20))
        assertEquals(Rect(0, 0, 900, 600), manager.toggleMaximizeToEdges().rect(20))
        assertEquals(Rect(0, 0, 720, 450), manager.layout(ids, 720, 450).rect(20))
        manager.layout(ids, 900, 600)
        assertEquals(expanded.rect(20).width(), manager.toggleMaximizeToEdges().rect(20).width())
        manager.addWindow(30, app("float"), floating, true)
        manager.layout(intArrayOf(10, 20, 30), 900, 600)
        manager.focusWindow(30)
        val edge = manager.toggleMaximizeToEdges()
        assertEquals(Rect(0, 0, 900, 600), edge.rect(30))
        assertFalse(edge.windows.single { it.windowId == 30 }.floating)
        val restored = manager.toggleMaximizeToEdges()
        assertTrue(restored.windows.single { it.windowId == 30 }.floating)
        assertEquals(floating, restored.rect(30))

        val rows = NiriStyleWindowManager(12)
        rows.layout(intArrayOf(), 900, 600)
        val column = rows.addWindow(1, app("one"), floating, false).columns.single().columnId
        rows.addWindow(2, app("two"), floating, false, columnId = column)
        rows.layout(intArrayOf(1, 2), 900, 600)
        rows.focusWindow(2)
        val wide = rows.toggleMaximizeColumn()
        assertEquals(2, wide.columns.single().windows.size)
        assertEquals(876, wide.rect(1).width())
        assertEquals(12, wide.rect(2).top - wide.rect(1).bottom)
        rows.toggleMaximizeColumn()
        rows.layout(intArrayOf(2), 900, 600)
        val tabbed = rows.toggleMaximizeToEdges(tabbed = true)
        assertEquals(Rect(0, 0, 900, 600), tabbed.rect(2))
        assertEquals(column, tabbed.windows.single { it.windowId == 2 }.columnId)
        rows.toggleMaximizeToEdges(tabbed = true)
        rows.layout(intArrayOf(1, 2), 900, 600)
        val detached = rows.toggleMaximizeToEdges()
        assertEquals(2, detached.columns.size)
        assertEquals(Rect(0, 0, 900, 600), detached.rect(2))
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
        assertEquals("move right must keep window 10 in its column", remainingEleven.columnId, movedTen.columnId)
        assertTrue("move right must place the focused column after its neighbor", movedTwenty.columnSeq < movedTen.columnSeq)
        assertTrue("move right must preserve row order inside the column", movedTen.rowIndex < remainingEleven.rowIndex)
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
            val expected = (960 - 8) * width.numerator / width.denominator - 8
            assertEquals("width=$width", expected, target.bounds.width())
            val ordered = resized.tiledWindows.sortedBy { it.columnSeq }
            assertTrue("columns keep their gap for $width", ordered.zipWithNext().all { (left, right) ->
                right.bounds.left - left.bounds.right == 8
            })
        }
    }

    @Test
    fun touchingOverlappingWindowsRaisesFocusedWindowAndDeliversFirstTouch() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules))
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
                scenario.onActivity { host = it }
                dismissPairingPermissionDialog(host)
                scenario.onActivity { activity ->
                    openBuiltIn(activity, settingsApp())
                    openBuiltIn(activity, filesApp())
                    val apps = windowApps(activity)
                    settingsId = apps.entries.first { it.value.packageName == settingsApp().packageName }.key
                    filesId = apps.entries.first { it.value.packageName == filesApp().packageName }.key
                    settings = columnViews(activity).getValue(settingsId) as BorderlessDesktopWindow
                    files = columnViews(activity).getValue(filesId) as BorderlessDesktopWindow
                }
                await("Niri windows measured") {
                    runOnMain {
                        val layer = readField<FrameLayout>(host, "windowLayer")
                        layer.width > 0 && layer.height > 0 && settings.width > 0 && files.width > 0
                    }
                }
                scenario.onActivity { activity ->
                    val manager = niriManager(activity)
                    manager.toggleFloating(filesId)
                    manager.focusWindow(settingsId)
                    applyWorkspaceState(activity, manager.setColumnWidth(NiriColumnWidth.Half))
                }
                try {
                    await("tiled window settled at half width before overlap") {
                        runOnMain {
                            val rect = Rect()
                            val target = niriManager(host).snapshot().windows
                                .first { it.windowId == settingsId }.bounds
                            settings.isShown && settings.getGlobalVisibleRect(rect) &&
                                settings.currentBounds() == target &&
                                rect.width() >= target.width() - 2 && rect.height() >= target.height() - 2 &&
                                kotlin.math.abs(settings.scaleX - 1f) < 0.01f && kotlin.math.abs(settings.scaleY - 1f) < 0.01f
                        }
                    }
                } catch (error: AssertionError) {
                    val details = runOnMain {
                        val layer = readField<FrameLayout>(host, "windowLayer")
                        val rect = Rect()
                        val visible = settings.getGlobalVisibleRect(rect)
                        "current=${settings.currentBounds()} layout=${settings.width}x${settings.height} " +
                            "pos=${settings.x},${settings.y} shown=${settings.isShown} visible=$visible:$rect " +
                            "scale=${settings.scaleX},${settings.scaleY} translation=${settings.translationX},${settings.translationY} " +
                            "layer=${layer.width}x${layer.height} ${workspaceTrace(host)} " +
                            "bounds=${niriManager(host).snapshot().windows.joinToString { "${it.windowId}:${it.bounds}" }}"
                    }
                    throw AssertionError("${error.message}; $details", error)
                }
                scenario.onActivity { activity ->
                    val manager = niriManager(activity)
                    val layer = readField<FrameLayout>(activity, "windowLayer")
                    val tiled = settings.currentBounds()
                    val width = tiled.width()
                    val left = if (tiled.right + width / 2 <= layer.width) tiled.left + width / 2
                        else tiled.left - width / 2
                    assertTrue(
                        "fixture needs room for partially overlapping windows: " +
                            "layer=${layer.width}x${layer.height} tiled=$tiled width=$width left=$left",
                        left >= 0 && left + width <= layer.width,
                    )
                    manager.updateBounds(filesId, Rect(left, tiled.top, left + width, tiled.bottom))
                    applyWorkspaceState(activity, manager.snapshot())
                    tiledProbe = touchProbe(tiledTouches, tiledDown, tiledUp)
                    floatingProbe = touchProbe(floatingTouches, floatingDown, floatingUp)
                    readField<FrameLayout>(settings, "contentHost").addView(tiledProbe, FrameLayout.LayoutParams(-1, -1))
                    readField<FrameLayout>(files, "contentHost").addView(floatingProbe, FrameLayout.LayoutParams(-1, -1))
                }
                await("overlap and both exposed probe areas settle") {
                    runOnMain {
                        val a = visibleScreenBounds(tiledProbe)
                        val b = visibleScreenBounds(floatingProbe)
                        listOf(settings, files).all {
                            it.isShown && kotlin.math.abs(it.scaleX - 1f) < 0.01f &&
                                kotlin.math.abs(it.scaleY - 1f) < 0.01f &&
                                kotlin.math.abs(it.translationX) < 1f && kotlin.math.abs(it.translationY) < 1f
                        } && a != null && b != null && Rect(a).intersect(b) &&
                            exposedPoint(a, b) != null && exposedPoint(b, a) != null
                    }
                }
                val originalBounds = runOnMain { Pair(settings.currentBounds(), files.currentBounds()) }
                fun point(first: View, second: View, overlap: Boolean): Pair<Float, Float> = runOnMain {
                    val a = requireNotNull(visibleScreenBounds(first))
                    val b = requireNotNull(visibleScreenBounds(second))
                    if (overlap) {
                        val common = Rect(a)
                        assertTrue(common.intersect(b))
                        Pair(common.exactCenterX(), common.exactCenterY())
                    } else requireNotNull(exposedPoint(a, b))
                }
                fun expectBounds() = runOnMain {
                    assertEquals("tiled bounds remain stable", originalBounds.first, settings.currentBounds())
                    assertEquals("floating bounds remain stable", originalBounds.second, files.currentBounds())
                }
                fun expectTop(id: Int, top: View, other: View) = runOnMain {
                    val layer = readField<FrameLayout>(host, "windowLayer")
                    val state = niriManager(host).snapshot()
                    val type = if (state.windows.first { it.windowId == id }.floating) "floating" else "tiled"
                    val detail = "target=$id type=$type focused=${state.focusedWindowId} " +
                        "childTop=${layer.indexOfChild(top)} childOther=${layer.indexOfChild(other)} " +
                        "elevationTop=${top.elevation} elevationOther=${other.elevation} " +
                        "tiledDown=${tiledDown.get()} tiledUp=${tiledUp.get()} " +
                        "floatingDown=${floatingDown.get()} floatingUp=${floatingUp.get()}"
                    assertEquals("touch must focus requested window: $detail", id, state.focusedWindowId)
                    assertTrue("focused window must be later in child order: $detail", layer.indexOfChild(top) > layer.indexOfChild(other))
                    assertTrue("focused window elevation must be higher: $detail", top.elevation > other.elevation)
                }

                val firstPoint = point(floatingProbe, tiledProbe, false)
                tapScreen(firstPoint)
                try {
                    await("floating window focused") { runOnMain { niriManager(host).isFocused(filesId) } }
                } catch (error: AssertionError) {
                    val details = runCatching {
                        runOnMain {
                            val layer = readField<FrameLayout>(host, "windowLayer")
                            fun probeState(view: View): String {
                                val location = IntArray(2).also(view::getLocationOnScreen)
                                val root = IntArray(2).also(view.rootView::getLocationOnScreen)
                                val visible = Rect()
                                val hasVisible = view.getGlobalVisibleRect(visible)
                                return "location=${location.toList()} globalVisible=$hasVisible:$visible rootOffset=${root.toList()}"
                            }
                            val windows = niriManager(host).snapshot().windows.map { window ->
                                val view = columnViews(host)[window.windowId]
                                "id=${window.windowId} package=${window.app.packageName} floating=${window.floating} " +
                                    "focused=${window.focused} childIndex=${view?.let(layer::indexOfChild)} " +
                                    "elevation=${view?.elevation} visible=${view?.visibility} shown=${view?.isShown} bounds=${window.bounds}"
                            }
                            "point=$firstPoint tiled=[${probeState(tiledProbe)}] floating=[${probeState(floatingProbe)}] " +
                                "tiledDown=${tiledDown.get()} tiledUp=${tiledUp.get()} " +
                                "floatingDown=${floatingDown.get()} floatingUp=${floatingUp.get()} windows=$windows"
                        }
                    }.getOrElse { "diagnostic unavailable: ${it.javaClass.simpleName}" }
                    val screenshot = runCatching { captureNiriEvidence(files, "first-focus-timeout.png") }
                        .fold({ "niri50/first-focus-timeout.png" }, { "unavailable:${it.javaClass.simpleName}" })
                    throw AssertionError("${error.message}; $details screenshot=$screenshot", error)
                }
                assertEquals(1, floatingDown.get()); assertEquals(1, floatingUp.get()); assertEquals(1, floatingTouches.get())
                assertEquals(0, tiledDown.get()); assertEquals(0, tiledUp.get())
                expectTop(filesId, files, settings)
                expectBounds()

                tapScreen(point(tiledProbe, floatingProbe, false))
                await("tiled window focused") { runOnMain { niriManager(host).isFocused(settingsId) } }
                assertEquals("first tiled down must reach content", 1, tiledDown.get())
                assertEquals("first tiled up must reach content", 1, tiledUp.get())
                assertEquals(1, tiledTouches.get())
                expectTop(settingsId, settings, files)
                expectBounds()
                captureNiriEvidence(settings, "tiled-top.png")

                tapScreen(point(tiledProbe, floatingProbe, true))
                assertEquals("overlap goes to raised tiled content", 2, tiledDown.get())
                assertEquals(2, tiledUp.get()); assertEquals(2, tiledTouches.get())
                assertEquals(1, floatingDown.get()); assertEquals(1, floatingUp.get())
                expectTop(settingsId, settings, files)
                expectBounds()

                tapScreen(point(floatingProbe, tiledProbe, false))
                await("floating window focused again") { runOnMain { niriManager(host).isFocused(filesId) } }
                expectTop(filesId, files, settings)
                tapScreen(point(floatingProbe, tiledProbe, true))
                assertEquals(3, floatingDown.get()); assertEquals(3, floatingUp.get()); assertEquals(3, floatingTouches.get())
                assertEquals(2, tiledDown.get()); assertEquals(2, tiledUp.get())
                expectTop(filesId, files, settings)
                expectBounds()
                captureNiriEvidence(files, "floating-top.png")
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
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules))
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
                    focusColumn(activity, settingsId)
                    val repeat = shortcutEvent(shortcuts.defaultFor(DesktopShortcutAction.FocusNext))
                    assertTrue(activity.dispatchKeyEvent(KeyEvent.changeTimeRepeat(repeat, repeat.eventTime + 1, 1)))
                    assertEquals("Holding a directional shortcut must keep moving focus", filesId, manager.snapshot().focusedWindowId)
                    assertTrue(activity.dispatchKeyEvent(KeyEvent.changeAction(repeat, KeyEvent.ACTION_UP)))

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
    fun rightHalfWindowUsesPhysicalWorkspaceCoordinatesAfterRestoreInLtrAndRtl() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules,
                dockMinimizeToDock = true, dockMinimizeFrameWait = 1))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity
                lateinit var right: BorderlessDesktopWindow
                lateinit var probe: View
                var rightId = -1
                val clicks = AtomicInteger()
                val downs = AtomicInteger()
                val ups = AtomicInteger()
                scenario.onActivity { host = it }
                dismissPairingPermissionDialog(host)
                scenario.onActivity { activity ->
                    openBuiltIn(activity, settingsApp())
                    openBuiltIn(activity, filesApp())
                    rightId = windowApps(activity).entries.first { it.value.packageName == filesApp().packageName }.key
                    right = columnViews(activity).getValue(rightId) as BorderlessDesktopWindow
                    probe = touchProbe(clicks, downs, ups)
                    readField<FrameLayout>(right, "contentHost").addView(probe, FrameLayout.LayoutParams(-1, -1))
                }
                await("right half fixture measured") {
                    runOnMain {
                        val layer = readField<FrameLayout>(host, "windowLayer")
                        layer.width > 0 && layer.height > 0 && right.width > 0 && right.height > 0
                    }
                }
                scenario.onActivity { activity ->
                    val manager = niriManager(activity)
                    focusColumn(activity, rightId)
                    applyWorkspaceState(activity, manager.setColumnWidth(NiriColumnWidth.Half))
                }
                fun awaitSettled() {
                    await("right half settled") {
                        runOnMain {
                            val model = niriManager(host).snapshot().windows.first { it.windowId == rightId }.bounds
                            right.isShown && right.width > 0 && right.height > 0 &&
                                right.alpha == 1f && right.currentBounds() == model &&
                                right.width == model.width() && right.height == model.height() &&
                                kotlin.math.abs(right.scaleX - 1f) < 0.001f && kotlin.math.abs(right.scaleY - 1f) < 0.001f &&
                                kotlin.math.abs(right.translationX) < 0.001f && kotlin.math.abs(right.translationY) < 0.001f &&
                                rightId !in readField<Set<Int>>(host, "minimizedWindowIds")
                        }
                    }
                    instrumentation.waitForIdleSync()
                }
                fun assertPhysicalBounds(direction: Int) = runOnMain {
                    val layer = readField<FrameLayout>(host, "windowLayer")
                    val state = niriManager(host).snapshot()
                    val window = state.windows.first { it.windowId == rightId }
                    val model = window.bounds
                    val actual = right.currentBounds()
                    val layerOrigin = IntArray(2).also(layer::getLocationOnScreen)
                    val frameOrigin = IntArray(2).also(right::getLocationOnScreen)
                    val visible = Rect()
                    val expected = Rect(layerOrigin[0] + model.left, layerOrigin[1] + model.top,
                        layerOrigin[0] + model.right, layerOrigin[1] + model.bottom)
                    val rootOrigin = IntArray(2).also(right.rootView::getLocationOnScreen)
                    assertFalse("right window is tiled", window.floating)
                    assertTrue("right window follows another column", state.tiledWindows.any { it.columnSeq < window.columnSeq })
                    assertEquals("right window uses half width", window.widthDenominator, window.widthNumerator * 2)
                    assertEquals("model and frame bounds direction=$direction", model, actual)
                    assertEquals("physical x origin direction=$direction", expected.left, frameOrigin[0])
                    assertEquals("physical y origin direction=$direction", expected.top, frameOrigin[1])
                    assertEquals("frame width direction=$direction", model.width(), right.width)
                    assertEquals("frame height direction=$direction", model.height(), right.height)
                    assertTrue("frame is visible direction=$direction", right.getGlobalVisibleRect(visible))
                    visible.offset(rootOrigin[0], rootOrigin[1])
                    assertEquals("whole frame visible direction=$direction", expected, visible)
                }
                for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                    scenario.onActivity { activity ->
                        readField<FrameLayout>(activity, "windowLayer").layoutDirection = direction
                    }
                    awaitSettled()
                    assertPhysicalBounds(direction)
                    repeat(2) { cycle ->
                        scenario.onActivity { minimizeWindow(it, rightId) }
                        await("window minimized $direction/$cycle") {
                            runOnMain { rightId in readField<Set<Int>>(host, "minimizedWindowIds") && !right.isShown }
                        }
                        scenario.onActivity { focusColumn(it, rightId) }
                        awaitSettled()
                        assertPhysicalBounds(direction)
                        val point = runOnMain {
                            val bounds = requireNotNull(visibleScreenBounds(probe))
                            Pair(bounds.exactCenterX(), bounds.exactCenterY())
                        }
                        val before = clicks.get()
                        tapScreen(point)
                        assertEquals("first touch down $direction/$cycle", before + 1, downs.get())
                        assertEquals("first touch up $direction/$cycle", before + 1, ups.get())
                        assertEquals("first touch click $direction/$cycle", before + 1, clicks.get())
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
                    applyWorkspaceState(activity, manager.consume(NiriDirection.Left))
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
    fun resizeFramesRetargetAndMix() {
        assumeFalse(AppMotion.reducedMotion(context))
        val frames = android.graphics.Bitmap.createBitmap(320, 192 * 68, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(frames)
        canvas.drawColor(0xfff5f1f8.toInt())
        val samples = StringBuilder("phase,ms,x,y,width,height,rgb\n")
        instrumentation.runOnMainSync {
            val window = View(context)
            val start = Rect(20, 16, 140, 96)
            val target = Rect(48, 36, 288, 180)
            val reverse = Rect(4, 8, 94, 72)
            val active = NiriWindowMotion.javaClass.getDeclaredField("activeBounds").run {
                isAccessible = true
                get(NiriWindowMotion) as Map<*, *>
            }
            fun animator(): android.animation.ValueAnimator {
                val motion = requireNotNull(active[window])
                return motion.javaClass.getDeclaredField("animator").run {
                    isAccessible = true
                    get(motion) as android.animation.ValueAnimator
                }
            }
            fun layout(bounds: Rect) {
                window.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
                window.setBackgroundColor(when (bounds.width()) {
                    start.width() -> 0xff385884.toInt()
                    target.width() -> 0xffda9844.toInt()
                    else -> 0xff428864.toInt()
                })
            }
            fun begin() {
                layout(start)
                NiriWindowMotion.animateBounds(window, start, target, apply = ::layout)
                animator().pause()
            }
            var index = 0
            fun record(phase: Int) {
                val animation = animator()
                assertEquals(326L, animation.duration)
                for (ms in (0..320 step 10).toList() + 326) {
                    animation.currentPlayTime = ms.toLong()
                    val x = window.left + window.translationX
                    val y = window.top + window.translationY
                    canvas.save()
                    canvas.translate(x, index * 192f + y)
                    canvas.scale(window.scaleX, window.scaleY)
                    window.draw(canvas)
                    canvas.restore()
                    val rgb = frames.getPixel(70, index * 192 + 50)
                    samples.append("$phase,$ms,$x,$y,${window.width * window.scaleX},${window.height * window.scaleY},$rgb\n")
                    if (phase == 0 && ms == 0) assertEquals(0xff385884.toInt(), rgb)
                    if (phase == 0 && ms == 326) assertEquals(0xffda9844.toInt(), rgb)
                    index++
                }
                animation.end()
                assertTrue(active[window] == null)
                val snapshot = android.graphics.Bitmap.createBitmap(window.width, window.height, android.graphics.Bitmap.Config.ARGB_8888)
                window.draw(android.graphics.Canvas(snapshot))
                assertEquals(if (phase == 0) 0xffda9844.toInt() else 0xff428864.toInt(), snapshot.getPixel(15, 15))
                assertEquals(1f, window.scaleX, 0f)
            }
            begin()
            record(0)
            begin()
            val first = animator()
            first.currentPlayTime = 60L
            NiriWindowMotion.animateBounds(window, target, target, apply = ::layout)
            assertTrue(first === animator())
            val width = window.width * window.scaleX
            NiriWindowMotion.animateBounds(window, target, reverse, apply = ::layout)
            animator().pause()
            assertEquals(width, window.width * window.scaleX, 0.001f)
            record(1)
            val small = Rect(reverse).apply { right += (10 * context.resources.displayMetrics.density).toInt() }
            NiriWindowMotion.animateBounds(window, reverse, small, apply = ::layout)
            assertTrue(active[window] == null)
            assertEquals(small.width(), window.width)
        }
        context.openFileOutput("resize.csv", Context.MODE_PRIVATE).use { it.write(samples.toString().toByteArray()) }
        context.openFileOutput("resize.png", Context.MODE_PRIVATE).use {
            assertTrue(frames.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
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

    @Test
    fun settingsPluginInstallLifecycle() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        val id = "fixture-" + java.util.UUID.randomUUID().toString().take(8)
        // The Android storage monitor may evict cache files while the picker is open.
        val packageFile = java.io.File(context.filesDir, "$id.json")
        val plugins = NekoAgentPluginStore(context)
        fun write(version: String) {
            packageFile.writeText("""{"id":"$id","name":"$id","version":"$version","theme":{"accent":"#b388ff"}}""")
        }
        try {
            write("1")
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                lateinit var panel: DesktopSettingsPanel
                scenario.onActivity { activity ->
                    host = readField(activity, "desktopHost")
                    panel = DesktopSettingsPanel(activity, store, {}, {}, onAddDesktopWidget = {},
                        onShowAppWidgetPicker = {}, shortcutStore = DesktopShortcutStore(activity),
                        onShortcutsChanged = {}, dialogHost = activity, onManageFileApplications = {},
                        onSelectPlugin = { it(android.net.Uri.fromFile(packageFile), packageFile.name) },
                        onPluginHost = {
                            host.withWebAgent { }.map { host.agentPanels.values.first() }
                        })
                    activity.addContentView(panel, FrameLayout.LayoutParams(-1, -1))
                    panel.openPage("Plugins")
                }
                fun matches(name: String, flags: Int): List<View> = ArrayList<View>().also {
                    panel.findViewsWithText(it, panel.context.desktopText(name), flags)
                }
                fun control(name: String) = matches(name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                fun header() = control("安装插件").filterIsInstance<PreferenceRow>().single()
                fun button(name: String) = matches(name, View.FIND_VIEWS_WITH_TEXT)
                    .filterIsInstance<com.google.android.material.button.MaterialButton>().single()
                fun choose() {
                    header().performClick()
                    control("选择插件包").single().performClick()
                    assertTrue(button("安装").isEnabled)
                }
                await("install form") { runOnMain { control("安装插件").any { it is PreferenceRow } } }
                runOnMain {
                    header().performClick()
                    val input = control("插件来源").filterIsInstance<android.widget.EditText>().single()
                    input.setText("https://github.com/example/demo")
                    assertTrue(button("安装").isEnabled)
                    control("清除输入").single().performClick()
                    assertTrue(input.text.isNullOrEmpty())
                    assertFalse(button("安装").isEnabled)
                    button("取消").performClick()
                    choose()
                    control("安装后启用").filterIsInstance<SettingsSwitch>().single().performClick()
                }
                await("install form layout") { runOnMain { button("安装").width > 0 } }
                runOnMain {
                    val input = control("插件来源").filterIsInstance<android.widget.EditText>().single()
                    val density = input.resources.displayMetrics.density
                    assertTrue(input.width <= 250f * density + 1f)
                    assertEquals(34f * density, input.height.toFloat(), 1f)
                    val content = readField<android.widget.ScrollView>(panel, "renderedPage").getChildAt(0)
                    val image = android.graphics.Bitmap.createBitmap(content.width, content.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(image)
                    canvas.drawColor(Material3Tokens.Surface)
                    content.draw(canvas)
                    context.openFileOutput("install173.png", Context.MODE_PRIVATE).use {
                        assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    button("安装").performClick()
                }
                await("disabled install") { runOnMain { control(id).any { it is SettingsSwitch } } }
                assertFalse(plugins.committedList().single { it.id == id }.enabled)
                assertTrue(runOnMain { host.agentPanels.isEmpty() })
                write("2")
                runOnMain {
                    choose()
                    control("安装后启用").filterIsInstance<SettingsSwitch>().single().performClick()
                    button("安装").performClick()
                }
                await("confirm replacement") { runOnMain {
                    matches("确认替换", View.FIND_VIEWS_WITH_TEXT).isNotEmpty()
                } }
                assertEquals("1", plugins.committedList().single { it.id == id }.version)
                runOnMain { button("确认替换").performClick() }
                fun active() = runOnMain {
                    host.agentPanels.values.firstOrNull()?.let {
                        readField<Map<String, NekoAgentPlugin>>(it, "runtimePlugins")[id]?.enabled
                    } == true
                }
                await("activated by live host") { active() }
                await("enabled row") { runOnMain { control(id).filterIsInstance<SettingsSwitch>().singleOrNull()?.isChecked == true } }
                assertEquals("2", plugins.committedList().single { it.id == id }.version)
                runOnMain { control(id).filterIsInstance<SettingsSwitch>().single().performClick() }
                await("host dropped disabled plugin") { !active() && plugins.committedList().none { it.id == id && it.enabled } }
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (old == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", old)
            assertTrue(edit.commit())
            plugins.committedList().firstOrNull { it.id == id }?.let { fixture ->
                NekoSharedPlugins.mutate { plugins.remove(id, fixture) }
                NekoSharedPlugins.notifyChanged()
            }
            if (packageFile.exists()) {
                check(packageFile.canonicalFile == java.io.File(context.filesDir.canonicalFile, "$id.json"))
                check(packageFile.delete())
            }
        }
    }

    @Test
    fun pluginControlsAndReset() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                dockEnabled = true, desktopCardsEnabled = true, dockIconSizeDp = 52, finderHeightDp = 64,
                dockDirection = DesktopBarDirection.Top, autoHideDock = false))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = readField(it, "desktopHost")
                    host.openSettingsPage("Plugins")
                }
                await("plugins page") { runOnMain {
                    host.settingsPanels.values.firstOrNull()?.let {
                        val hits = ArrayList<View>()
                        it.findViewsWithText(hits, it.context.desktopText("尚未安装第三方插件"), View.FIND_VIEWS_WITH_TEXT)
                        hits.isNotEmpty() && hits.first().width > 0
                    } == true
                } }
                val panel = runOnMain { host.settingsPanels.values.first() }
                fun toggle(label: String): SettingsSwitch {
                    val hits = ArrayList<View>()
                    panel.findViewsWithText(hits, panel.context.desktopText(label), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    return hits.filterIsInstance<SettingsSwitch>().single()
                }
                fun inset() = (host.windowLayer.layoutParams as FrameLayout.LayoutParams).topMargin
                await("top Dock measured") { runOnMain { inset() > host.dp(64) } }
                val withDock = runOnMain { inset() }
                runOnMain {
                    assertTrue(SettingsSearch.find(context, "plugins", DesktopDisplayMode.Desktop).any {
                        it.page == DesktopSettingsPanel.Category.Plugins
                    })
                    val dock = toggle("Dock")
                    assertTrue(dock.isChecked)
                    assertTrue(host.dockHolder.isAttachedToWindow)
                    dock.performClick()
                    assertFalse(dock.isChecked)
                    assertFalse(store.load().dockEnabled)
                }
                await("disabled Dock releases top inset") { runOnMain {
                    !host.dockHolder.isAttachedToWindow && inset() < withDock && inset() <= host.dp(64)
                } }
                runOnMain {
                    val dock = toggle("Dock")
                    toggle("桌面卡片").performClick()
                    assertEquals(View.GONE, host.desktopWidgetLayer.visibility)
                    val content = readField<android.widget.ScrollView>(panel, "renderedPage").getChildAt(0) as ViewGroup
                    val row = dock.parent as View
                    val reset = content.getChildAt(content.indexOfChild(row) + 1)
                    assertTrue(reset.performClick())
                    assertEquals(52, store.load().dockIconSizeDp)
                    assertTrue(reset.contentDescription.startsWith(panel.context.desktopText("确认恢复默认配置？")))
                    assertTrue(reset.performClick())
                    assertEquals(DesktopCustomization.Default.dockIconSizeDp, store.load().dockIconSizeDp)
                    assertEquals(64, store.load().finderHeightDp)
                    assertFalse(store.load().desktopCardsEnabled)
                }
                await("plugins refreshed") { runOnMain {
                    val content = readField<android.widget.ScrollView>(panel, "renderedPage").getChildAt(0)
                    content.isLaidOut && !content.isLayoutRequested && toggle("Dock").isChecked && host.dockHolder.isAttachedToWindow
                } }
                runOnMain {
                    val content = readField<android.widget.ScrollView>(panel, "renderedPage").getChildAt(0)
                    val image = android.graphics.Bitmap.createBitmap(content.width, content.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(image)
                    canvas.drawColor(Material3Tokens.Surface)
                    content.draw(canvas)
                    context.openFileOutput("plugins172.png", Context.MODE_PRIVATE).use {
                        assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    toggle("桌面卡片").performClick()
                    assertEquals(View.VISIBLE, host.desktopWidgetLayer.visibility)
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
    fun diagnosticsSamplingAndExport() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        val dir = java.io.File(context.cacheDir, "diagnostics")
        val before = dir.listFiles().orEmpty().toSet()
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, resourceSampling = false,
                wallpaperUrl = "https://private.invalid/not-for-export"))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = readField(it, "desktopHost")
                    host.openSettingsPage("Diagnostics")
                }
                fun history(view: View): SessionHistory? {
                    if (view is SessionHistory) return view
                    if (view is android.view.ViewGroup) {
                        for (i in 0 until view.childCount) history(view.getChildAt(i))?.let { return it }
                    }
                    return null
                }
                await("diagnostics visible") { runOnMain {
                    host.settingsPanels.values.firstOrNull()?.let { history(it)?.isShown } == true
                } }
                val panel = runOnMain { host.settingsPanels.values.first() }
                val log = runOnMain { requireNotNull(history(panel)) }
                fun controls(name: String): List<View> = ArrayList<View>().also {
                    panel.findViewsWithText(it, panel.context.desktopText(name), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                }
                runOnMain {
                    assertTrue(SettingsSearch.find(context, "RSS", DesktopDisplayMode.Desktop).any {
                        it.anchor == "显示资源占用"
                    })
                    assertEquals(ShellUsage(), log.usage)
                    assertTrue(log.text.isNotBlank())
                    controls("显示资源占用").filterIsInstance<SettingsSwitch>().single().performClick()
                }
                await("first sample") { runOnMain { log.usage.time > 0L } }
                val first = runOnMain { log.usage }
                assertTrue(store.load().resourceSampling)
                assertTrue(first.rssKb > 0)
                assertEquals(-1.0, first.cpu, 0.0)
                await("second sample") { runOnMain { log.usage.time > first.time } }
                val second = runOnMain { log.usage }
                assertTrue(second.cpu >= 0)
                assertTrue(second.time - first.time >= 4950L)
                runOnMain {
                    val page = readField<android.widget.ScrollView>(panel, "renderedPage")
                    val content = page.getChildAt(0)
                    val image = android.graphics.Bitmap.createBitmap(content.width, content.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(image)
                    canvas.drawColor(Material3Tokens.Surface)
                    content.draw(canvas)
                    context.openFileOutput("diagnostics171.png", Context.MODE_PRIVATE).use {
                        assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    controls("导出脱敏诊断").single { it is PreferenceRow }.performClick()
                }
                await("diagnostics ready to copy") { runOnMain {
                    controls("复制诊断内容").singleOrNull { it is PreferenceRow }?.isShown == true
                } }
                val file = dir.listFiles().orEmpty().single { it !in before && it.extension == "json" }
                val text = file.readText()
                assertFalse(text.contains("private.invalid") || text.contains(context.dataDir.path))
                val report = org.json.JSONObject(text)
                assertEquals(text, report.toString(2))
                assertFalse(text.contains("shared_prefs/androiddesktop.customization.v1.xml"))
                assertFalse(text.contains("androiddesktop.workspaces.xml"))
                assertEquals(setOf("schemaVersion", "generatedAtMs", "shell", "compositor", "modules",
                    "dependencies", "errors", "sampling", "paths"), report.keys().asSequence().toSet())
                assertEquals(second.rssKb, report.getJSONObject("sampling").getLong("rssKb"))
                runOnMain { panel.openPage("Updates") }
                await("sampling cleared on detach") { runOnMain { !log.isAttachedToWindow && log.usage == ShellUsage() } }
                runOnMain { panel.openPage("Diagnostics") }
                await("sampling resumed") { runOnMain { (history(panel)?.usage?.time ?: 0L) > second.time } }
                runOnMain {
                    val current = requireNotNull(history(panel))
                    assertEquals(-1.0, current.usage.cpu, 0.0)
                    controls("显示资源占用").filterIsInstance<SettingsSwitch>().single().performClick()
                    assertEquals(ShellUsage(), current.usage)
                    assertFalse(store.load().resourceSampling)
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
    fun searchResolvesRowAndScrolls() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Rules))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = readField(it, "desktopHost")
                    openBuiltIn(it, settingsApp())
                }
                await("settings navigation") { runOnMain {
                    host.settingsPanels.values.firstOrNull()?.let {
                        readField<SettingsSearchField>(it, "searchField").isShown && it.width > 0
                    } == true
                } }
                val panel = runOnMain { host.settingsPanels.values.first() }
                val field = runOnMain { readField<SettingsSearchField>(panel, "searchField") }
                runOnMain {
                    assertTrue(field.input.requestFocus())
                    field.input.setText("Dock")
                }
                await("clear button visible") { runOnMain { field.clear.alpha == 1f && field.clear.width > 0 } }
                runOnMain {
                    val box = Rect()
                    field.clear.getDrawingRect(box)
                    panel.offsetDescendantRectToMyCoords(field.clear, box)
                    val t = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val e = MotionEvent.obtain(t, t, action, box.exactCenterX(), box.exactCenterY(), 0)
                        assertTrue(panel.dispatchTouchEvent(e))
                        e.recycle()
                    }
                }
                await("clear keeps focus") { runOnMain { field.input.hasFocus() && field.input.text.isNullOrEmpty() } }
                runOnMain {
                    field.input.setText("Dock 预览圆角")
                    field.input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
                    assertTrue(field.input.text.isNullOrEmpty())
                }
                await("selected row visible after page presentation") { runOnMain {
                    val scroll = readField<android.widget.ScrollView>(panel, "renderedPage")
                    val targets = ArrayList<View>()
                    scroll.findViewsWithText(targets, panel.context.desktopText("预览圆角"), View.FIND_VIEWS_WITH_TEXT)
                    !field.input.hasFocus() && scroll.scrollY > 0 && targets.any {
                        val bounds = Rect()
                        it.getDrawingRect(bounds)
                        scroll.offsetDescendantRectToMyCoords(it, bounds)
                        bounds.top >= scroll.scrollY && bounds.bottom <= scroll.scrollY + scroll.height
                    }
                } }
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (old == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", old)
            assertTrue(edit.commit())
        }
    }

    private fun dispatchWorkspaceSwipe(
        host: MainActivity.DesktopHost, count: Int, distanceDp: Float, cancel: Boolean = false,
    ) = runOnMain {
        val activity = host.hostActivity
        val states = host.windowManagementState.spaces
        val density = activity.resources.displayMetrics.density
        val down = SystemClock.uptimeMillis()
        fun dispatch(n: Int, action: Int, dy: Float, elapsed: Long) {
            val props = Array(n) { id -> MotionEvent.PointerProperties().apply {
                this.id = id
                toolType = MotionEvent.TOOL_TYPE_FINGER
            } }
            val points = Array(n) { i -> MotionEvent.PointerCoords().apply {
                x = activity.window.decorView.width / 2f + i * 24f * density
                y = activity.window.decorView.height / 2f - dy * density
                pressure = 1f
                size = 1f
            } }
            val event = MotionEvent.obtain(down, down + elapsed, action, n, props, points,
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            activity.dispatchTouchEvent(event)
            event.recycle()
        }
        withWorkspaceSwipeMapping(activity, count, distanceDp) {
            val overviewStart = states.overview?.progress ?: 0f
            dispatch(1, MotionEvent.ACTION_DOWN, 0f, 0L)
            for (n in 2..count) dispatch(n, MotionEvent.ACTION_POINTER_DOWN or ((n - 1) shl 8), 0f, n.toLong())
            dispatch(count, MotionEvent.ACTION_MOVE, distanceDp, 100L)
            if (count == 4 && !AppMotion.reducedMotion(activity)) {
                val progress = overviewStart + distanceDp / 300f
                val overview = requireNotNull(states.overview)
                assertEquals("interactive overview", progress, overview.progress, 0.0001f)
                assertEquals("desktop zoom", 1f - progress * 0.5f, host.windowLayer.scaleX, 0.0001f)
                assertEquals("overview zoom", 2f - progress, overview.scaleY, 0.0001f)
            }
            if (count == 3 && !AppMotion.reducedMotion(activity)) {
                val height = host.windowLayer.height
                val expected = -distanceDp / 300f * (height + Math.round(height * 0.1f))
                assertEquals(expected, host.windowLayer.translationY, 1f)
            }
            if (cancel) dispatch(count, MotionEvent.ACTION_CANCEL, distanceDp, 120L)
            else {
                for (n in count downTo 2) dispatch(n, MotionEvent.ACTION_POINTER_UP or ((n - 1) shl 8), distanceDp, 270L)
                dispatch(1, MotionEvent.ACTION_UP, distanceDp, 280L)
            }
        }
    }

    @Test
    fun pointerFocusScrollContract() {
        val manager = NiriStyleWindowManager(0)
        manager.layout(intArrayOf(), 1000, 600)
        val ids = intArrayOf(1, 2, 3)
        for (id in ids) manager.addWindow(id, app("column-$id"), Rect(), false, width = NiriColumnWidth.Half)
        manager.layout(ids, 1000, 600)
        val initial = manager.focusWindow(1)
        assertEquals(0, initial.scrollX)
        val before = readField<IntArray>(manager, "packedState").clone()
        assertEquals(null, manager.focusFromPointer(3, 49))
        assertTrue(before.contentEquals(readField(manager, "packedState")))
        assertEquals(0, requireNotNull(manager.focusFromPointer(2, 0)).scrollX)
        assertEquals(500, requireNotNull(manager.focusFromPointer(3, 50)).scrollX)
        assertEquals(0, requireNotNull(manager.focusFromPointer(1, null)).scrollX)
        manager.configure(NiriColumnLayout(gap = 0, center = ColumnCenter.Always), 0)
        val centered = manager.focusWindow(1)
        assertEquals(-250, centered.scrollX)
        assertEquals(null, manager.focusFromPointer(2, 49))
        assertEquals(centered, manager.snapshot())
        assertEquals(250, requireNotNull(manager.focusFromPointer(2, 50)).scrollX)
        manager.layout(intArrayOf(1, 2), 1000, 600)
        assertEquals(null, manager.focusFromPointer(3, null))
        assertTrue(SettingsSearch.find(context, "focus-follows-mouse", DesktopDisplayMode.Desktop)
            .any { it.anchor == "焦点跟随鼠标" })
        assertTrue(SettingsSearch.find(context, "max-scroll-amount", DesktopDisplayMode.Desktop)
            .any { it.anchor == "最大滚动距离" })
    }

    @Test
    fun pointerFocusWindowEntry() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, windowMode = DesktopWindowMode.Freeform,
                pointerFocus = PointerFocusOptions()))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = readField(it, "desktopHost")
                    host.openSettingsPage("Window", "焦点跟随鼠标")
                }
                fun toggle(name: String): SettingsSwitch? {
                    val hits = ArrayList<View>()
                    host.settingsPanels.values.firstOrNull()?.let {
                        it.findViewsWithText(hits, it.context.desktopText(name), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    }
                    return hits.filterIsInstance<SettingsSwitch>().singleOrNull()
                }
                await("pointer settings") { runOnMain { toggle("焦点跟随鼠标")?.isShown == true } }
                val first = runOnMain {
                    requireNotNull(toggle("焦点跟随鼠标")).performClick()
                    requireNotNull(toggle("限制自动滚动")).performClick()
                    assertEquals(PointerFocusOptions(true, true, 0), store.load().pointerFocus)
                    host.settingsPanels.keys.first()
                }
                await("toggle animation") { runOnMain {
                    val toggle = requireNotNull(toggle("焦点跟随鼠标"))
                    toggle.getGlobalVisibleRect(Rect()) && host.hostActivity.hasWindowFocus()
                } }
                runOnMain {
                    val row = requireNotNull(toggle("焦点跟随鼠标")).parent as View
                    val group = row.parent as ViewGroup
                    val index = group.indexOfChild(row)
                    val top = group.getChildAt(index - 1).top
                    val bottom = group.getChildAt(index + 2).bottom
                    val image = android.graphics.Bitmap.createBitmap(group.width, bottom - top, android.graphics.Bitmap.Config.ARGB_8888)
                    group.draw(android.graphics.Canvas(image).apply { translate(0f, -top.toFloat()) })
                    context.openFileOutput("pointer180.png", Context.MODE_PRIVATE).use {
                        assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    openBuiltIn(host.hostActivity, filesApp())
                }
                await("second floating window") { runOnMain {
                    host.niriManager.snapshot().focusedWindowId != first && host.columnViews.size >= 2
                } }
                val second = runOnMain { host.niriManager.snapshot().focusedWindowId }
                val layer = host.windowLayer
                val width = layer.width
                val height = layer.height
                val left = Rect(0, 0, width * 2 / 3, height)
                val right = Rect(width / 3, 0, width, height)
                runOnMain {
                    val manager = host.niriManager
                    for ((id, rect) in listOf(first to left, second to right)) {
                        val frame = host.columnViews.getValue(id) as BorderlessDesktopWindow
                        NiriWindowMotion.cancelWindowMotion(frame)
                        frame.visibility = View.VISIBLE
                        frame.alpha = 1f
                        manager.setFloating(id, true)
                        manager.updateBounds(id, rect)
                    }
                    host.applyWorkspaceState(manager.focusWindow(second), animateLayout = false)
                }
                await("floating geometry") { runOnMain {
                    val a = host.columnViews.getValue(first)
                    val b = host.columnViews.getValue(second)
                    a.isShown && b.isShown && a.width > 0 && a.x < b.x && host.hostActivity.hasWindowFocus()
                } }
                runOnMain {
                    val origin = IntArray(2).also(layer::getLocationOnScreen)
                    fun hover(x: Int, source: Int = android.view.InputDevice.SOURCE_MOUSE, buttons: Int = 0) {
                        val time = SystemClock.uptimeMillis()
                        val props = MotionEvent.PointerProperties().apply {
                            id = 0
                            toolType = if (source == android.view.InputDevice.SOURCE_MOUSE)
                                MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
                        }
                        val coords = MotionEvent.PointerCoords().apply {
                            this.x = (origin[0] + x).toFloat()
                            y = (origin[1] + height / 2).toFloat()
                        }
                        val event = MotionEvent.obtain(time, time, MotionEvent.ACTION_HOVER_MOVE, 1,
                            arrayOf(props), arrayOf(coords), 0, buttons, 1f, 1f, 1, 0, source, 0)
                        try { host.hostActivity.dispatchGenericMotionEvent(event) } finally { event.recycle() }
                    }
                    val a = host.columnViews.getValue(first)
                    val b = host.columnViews.getValue(second)
                    assertTrue(layer.indexOfChild(a) < layer.indexOfChild(b))
                    hover(width * 5 / 6)
                    hover(width / 6, android.view.InputDevice.SOURCE_TOUCHSCREEN)
                    hover(width / 6, buttons = MotionEvent.BUTTON_PRIMARY)
                    assertTrue(host.niriManager.isFocused(second))
                    hover(width / 6)
                    assertTrue("mouse entry activates rear window", host.niriManager.isFocused(first))
                    assertTrue("hover must not raise", layer.indexOfChild(a) < layer.indexOfChild(b))
                    host.focusColumn(first)
                    assertTrue("explicit activation raises", layer.indexOfChild(b) < layer.indexOfChild(a))
                    hover(width * 5 / 6)
                    assertTrue("return hover, layer ${layer.width}x${layer.height}, a=${visibleScreenBounds(a)}, b=${visibleScreenBounds(b)}",
                        host.niriManager.isFocused(second))
                    host.focusColumn(first)
                    hover(width * 5 / 6 + 1)
                    assertTrue("motion within one window must not steal focus", host.niriManager.isFocused(first))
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
    fun dynamicWorkspaceEdgesAndReturn() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val workspaces = context.getSharedPreferences("androiddesktop.workspaces", Context.MODE_PRIVATE)
        val saved = workspaces.getString("named", null)
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            assertTrue(workspaces.edit().remove("named").commit())
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, workspaceGestures = true,
                workspaceAboveFirst = false, workspaceAutoReturn = false))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    host = readField(it, "desktopHost")
                    host.openSettingsPage("Window")
                }
                val spaces = host.windowManagementState.spaces
                fun toggle(name: String): SettingsSwitch? {
                    val hits = ArrayList<View>()
                    host.settingsPanels.values.firstOrNull()?.let {
                        it.findViewsWithText(hits, it.context.desktopText(name), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    }
                    return hits.filterIsInstance<SettingsSwitch>().singleOrNull()
                }
                await("workspace settings") { runOnMain { toggle("顶部保留空工作区")?.isShown == true } }
                val window = runOnMain { host.niriManager.snapshot().focusedWindowId }
                val home = runOnMain { spaces.current }
                val top = runOnMain {
                    assertEquals(2, spaces.orderedIds().size)
                    requireNotNull(toggle("顶部保留空工作区")).performClick()
                    requireNotNull(toggle("再按编号返回上次工作区")).performClick()
                    val options = store.load()
                    assertTrue(options.workspaceAboveFirst && options.workspaceAutoReturn)
                    val ids = spaces.orderedIds()
                    assertEquals(3, ids.size)
                    assertEquals(home, ids[1])
                    assertFalse(spaces.reorder(home, 0))
                    assertFalse(spaces.reorder(ids.last(), 1))
                    assertEquals(ids, spaces.orderedIds())
                    ids.first()
                }
                fun settled(id: Int) = await("settle at workspace $id") {
                    runOnMain { spaces.current == id && host.windowLayer.translationY == 0f }
                }
                dispatchWorkspaceSwipe(host, 3, -175f)
                settled(top)
                runOnMain {
                    assertTrue(window in spaces.hidden)
                    assertTrue(host.runNumberedWorkspace(DesktopShortcutAction.FocusSpace1, null))
                }
                settled(home)
                runOnMain {
                    assertTrue(host.niriManager.isFocused(window))
                    assertTrue(host.runNumberedWorkspace(DesktopShortcutAction.SendColumn2, window))
                    assertEquals(home, spaces.current)
                    assertEquals(home, spaces.space(window))
                    assertTrue(spaces.rename(top, "Study"))
                    val ids = spaces.orderedIds()
                    assertEquals(4, ids.size)
                    assertEquals(top, ids[1])
                    assertEquals(home, ids[2])
                    val restored = DesktopSpaces().apply { restore(context, store.load().workspaceAboveFirst) }
                    assertEquals(listOf("", "Study", ""), restored.orderedIds().map(restored::name))
                    assertTrue(spaces.rename(top, ""))
                    assertEquals(3, spaces.orderedIds().size)
                    val overview = host.createSpaceOverview()
                    overview.applyProgress(1f)
                }
                await("three overview rows") { runOnMain {
                    val overview = spaces.overview ?: return@runOnMain false
                    val labels = ArrayList<View>()
                    overview.findViewsWithText(labels, overview.context.desktopText("顶部空工作区"), View.FIND_VIEWS_WITH_TEXT)
                    labels.size == 1 && labels.first().width > 0
                } }
                runOnMain {
                    val overview = requireNotNull(spaces.overview)
                    val rows = readField<android.widget.LinearLayout>(overview, "rows")
                    assertEquals(3, rows.childCount)
                    val moves = ArrayList<View>()
                    rows.findViewsWithText(moves, overview.context.desktopText("移动到工作区，%s")
                        .format(host.windowApps.getValue(window).label), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    val footer = moves.single().parent as ViewGroup
                    val tile = footer.parent as ViewGroup
                    val preview = (tile.getChildAt(0) as ViewGroup).getChildAt(0) as android.widget.ImageView
                    assertEquals(android.widget.ImageView.ScaleType.FIT_CENTER, preview.scaleType)
                    assertTrue(footer.top >= tile.getChildAt(0).bottom)
                    val source = host.columnViews.getValue(window)
                    assertEquals(source.width.toFloat() / source.height, preview.width.toFloat() / preview.height, .02f)
                    val image = android.graphics.Bitmap.createBitmap(rows.width, rows.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(image)
                    canvas.drawColor(Material3Tokens.Surface)
                    rows.draw(canvas)
                    context.openFileOutput("workspaces176.png", Context.MODE_PRIVATE).use {
                        assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    overview.dismiss()
                    requireNotNull(toggle("顶部保留空工作区")).performClick()
                    assertEquals(2, spaces.orderedIds().size)
                    assertEquals(home, spaces.orderedIds().first())
                }
            }
        } finally {
            store.save(original)
            assertTrue(workspaces.edit().putString("named", saved).commit())
            val edit = onboarding.edit()
            if (old == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", old)
            assertTrue(edit.commit())
        }
    }

    @Test
    fun nyxuriSwipeAndFrameContract() {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val workspaces = context.getSharedPreferences("androiddesktop.workspaces", Context.MODE_PRIVATE)
        val savedNames = workspaces.getString("named", null)
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val old = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            assertTrue(workspaces.edit().remove("named").commit())
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, workspaceGestures = true,
                workspaceAboveFirst = false, workspaceAutoReturn = false))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var host: MainActivity.DesktopHost
                scenario.onActivity {
                    activity = it
                    host = readField(it, "desktopHost")
                    openBuiltIn(it, settingsApp())
                }
                await("settings window ready") { runOnMain { host.windowLayer.width > 0 && host.settingsPanels.isNotEmpty() } }
                val settings = runOnMain { host.settingsPanels.values.first() }
                await("account layout") { runOnMain {
                    settings.width > 0 && readField<View>(settings, "navigationSide").isLaidOut
                } }
                runOnMain {
                    val density = settings.resources.displayMetrics.density
                    val rail = readField<View>(settings, "navigationSide")
                    val full = settings.width >= (600 * density).toInt()
                    if (full) {
                        assertEquals(minOf((480 * density).toInt(), (settings.width + 2) / 4) +
                            (32 * density).toInt(), rail.width)
                        assertEquals((16 * density).toInt(), rail.paddingTop)
                        val banner = readField<View>(settings, "profileBanner")
                        val cover = Math.round(banner.width * 0.23f)
                            .coerceIn(Math.round(150 * density), Math.round(220 * density))
                        assertEquals(cover, banner.height)
                    }
                    assertEquals("Account", readField<Any>(settings, "selectedCategory").toString())
                }
                val states = host.windowManagementState.spaces
                val initial = runOnMain { niriManager(activity).snapshot().focusedWindowId }
                fun swipe(count: Int, distanceDp: Float, cancel: Boolean = false) =
                    dispatchWorkspaceSwipe(host, count, distanceDp, cancel)
                swipe(3, 90f, cancel = true)
                await("cancel drag") { runOnMain { host.windowLayer.translationY == 0f && states.current == 0 } }
                swipe(3, 175f)
                runOnMain {
                    assertEquals("workspace after release", 1, states.current)
                    assertTrue("outgoing window in hidden set", initial in states.hidden)
                }
                await("settle on empty workspace") { runOnMain { host.windowLayer.translationY == 0f } }
                runOnMain {
                    assertEquals("workspace after settling", 1, states.current)
                    assertFalse("outgoing window still visible", host.columnViews.getValue(initial).isShown)
                }
                swipe(3, -175f)
                await("restore focus") { runOnMain {
                    states.current == 0 && host.windowLayer.translationY == 0f && niriManager(activity).isFocused(initial)
                } }
                swipe(4, 120f, cancel = true)
                await("cancel overview") { runOnMain { states.overview == null && host.windowLayer.scaleY == 1f } }
                swipe(4, 180f)
                await("overview opens") { runOnMain { states.overview?.progress == 1f && states.overview?.isShown == true } }
                swipe(4, -105f, cancel = true)
                await("restore overview") { runOnMain { states.overview?.progress == 1f } }
                swipe(4, -180f)
                await("overview closes") { runOnMain { states.overview == null && host.windowLayer.scaleX == 1f } }
                runOnMain {
                    assertTrue(states.rename(0, "  Work  "))
                    assertEquals("Work", states.name(0))
                    assertFalse(states.rename(1, "WORK"))
                    assertTrue(states.rename(1, "阅读"))
                    assertEquals(listOf(0, 1, 2), states.orderedIds())
                    states.reorder(1, 0)
                    assertEquals(listOf(1, 0, 2), states.orderedIds())
                    assertEquals(0, states.current)
                    assertEquals(0, states.space(initial))
                    assertTrue(niriManager(activity).isFocused(initial))
                    val restored = DesktopSpaces().apply { restore(context) }
                    assertEquals(listOf("阅读", "Work", ""), restored.orderedIds().map(restored::name))
                    assertTrue(host.runNumberedWorkspace(DesktopShortcutAction.FocusSpace1, null))
                    assertEquals(1, states.current)
                    assertEquals(0, states.previous)
                }
                await("named workspace settles") { runOnMain { host.windowLayer.translationY == 0f } }
                runOnMain {
                    host.switchSpace(-3)
                    assertEquals(0, states.current)
                    assertTrue(niriManager(activity).isFocused(initial))
                    assertTrue(states.rename(1, ""))
                    assertEquals(listOf(0, 2), states.orderedIds())
                    assertEquals(0, states.plan(-3)[0])
                }
                for (duration in listOf(80, 140)) {
                    for (hz in listOf(60, 90, 120)) {
                        val frames = kotlin.math.ceil(duration * hz / 1000.0).toInt()
                        for (i in 0..frames) {
                            val unit = (1000f * i / (duration * hz)).coerceAtMost(1f)
                            val rest = 1.0 - unit
                            val qt = 1.0 - rest * rest * rest
                            val android = MaterialSurfaceControls.pageEase.getInterpolation(unit)
                            assertEquals("OutCubic hz=$hz frame=$i", qt, android.toDouble(), 0.0000002)
                            assertEquals(Math.round(28.0 * (1.0 - qt)), Math.round(28.0 * (1.0 - android)))
                        }
                    }
                }
                for (k in listOf(800.0, 1000.0)) {
                    val spring = NiriDesktopSpring(k)
                    val seconds = -kotlin.math.ln(0.0001) / kotlin.math.sqrt(k)
                    assertEquals(kotlin.math.ceil(seconds * 1000).toLong(), spring.durationMs)
                    for (hz in listOf(60, 90, 120)) {
                        val frames = kotlin.math.ceil(seconds * hz).toInt()
                        for (frame in 0..frames) {
                            val t = (frame / (hz * seconds)).toFloat().coerceAtMost(1f)
                            val x = t * seconds * kotlin.math.sqrt(k)
                            val expected = if (t == 1f) 1f else (1 - (1 + x) * kotlin.math.exp(-x)).toFloat()
                            assertEquals("k=$k hz=$hz frame=$frame", expected.toRawBits(), spring.getInterpolation(t).toRawBits())
                        }
                    }
                }
            }
        } finally {
            assertTrue(workspaces.edit().putString("named", savedNames).commit())
            store.save(original)
            val editor = onboarding.edit()
            if (old == null) editor.remove("onboarding_complete_v1") else editor.putBoolean("onboarding_complete_v1", old)
            assertTrue(editor.commit())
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

    private fun visibleScreenBounds(view: View): Rect? {
        val bounds = Rect()
        if (!view.getGlobalVisibleRect(bounds)) return null
        val root = IntArray(2).also(view.rootView::getLocationOnScreen)
        return bounds.apply { offset(root[0], root[1]) }
    }

    private fun findVisibleButton(view: View, label: String): View? {
        if (view is TextView && view.isShown && view.isClickable && view.text.toString() == label) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findVisibleButton(view.getChildAt(index), label)?.let { return it }
            }
        }
        return null
    }

    private fun dismissPairingPermissionDialog(host: MainActivity) {
        instrumentation.waitForIdleSync()
        if (runOnMain { readField<DesktopMaterialDialogHandle?>(host, "pairingPermissionDialog") == null }) return
        lateinit var dismiss: View
        await("notification rationale button") {
            runOnMain {
                dismiss = findVisibleButton(readField(host, "rootLayer"), "暂不允许") ?: return@runOnMain false
                dismiss.isShown
            }
        }
        val position = runOnMain { requireNotNull(visibleScreenBounds(dismiss)) }
        tapScreen(Pair(position.exactCenterX(), position.exactCenterY()))
        await("notification rationale dismissed") {
            runOnMain {
                readField<DesktopMaterialDialogHandle?>(host, "pairingPermissionDialog") == null &&
                    findVisibleButton(readField(host, "rootLayer"), "暂不允许") == null
            }
        }
    }

    private fun exposedPoint(target: Rect, other: Rect): Pair<Float, Float>? {
        val minSize = (24 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val strips = listOf(
            Rect(target.left, target.top, minOf(target.right, other.left), target.bottom),
            Rect(maxOf(target.left, other.right), target.top, target.right, target.bottom),
            Rect(target.left, target.top, target.right, minOf(target.bottom, other.top)),
            Rect(target.left, maxOf(target.top, other.bottom), target.right, target.bottom),
        )
        return strips.firstOrNull { it.width() >= minSize && it.height() >= minSize }
            ?.let { Pair(it.exactCenterX(), it.exactCenterY()) }
    }

    private fun tapScreen(point: Pair<Float, Float>) {
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(80)
        }
        instrumentation.waitForIdleSync()
    }

    private fun captureNiriEvidence(view: View, name: String) {
        val ready = AtomicInteger()
        runOnMain { view.postOnAnimation { view.postOnAnimation { ready.incrementAndGet() } } }
        await("two frames before $name") { ready.get() == 1 }
        val directory = java.io.File(requireNotNull(context.getExternalFilesDir(null)), "niri50")
        assertTrue("create niri evidence directory", directory.isDirectory || directory.mkdirs())
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            java.io.File(directory, name).outputStream().use {
                assertTrue("write $name", bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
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
