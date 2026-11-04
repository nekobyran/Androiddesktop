package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmbeddedResizeRenderingTest {
    @Test
    fun resizingUpdatesEncodedContentAndRetainsTheDisplayAndTaskAcrossSuspend() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        val states = CopyOnWriteArrayList<EmbeddedAppSurfaceView.State>()
        val displays = context.getSystemService(DisplayManager::class.java)
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                privilegeChannel = DesktopPrivilegeChannel.ShizukuSui))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var view: EmbeddedAppSurfaceView
                lateinit var parent: FrameLayout
                scenario.onActivity { activity ->
                    parent = activity.findViewById(android.R.id.content)
                    view = EmbeddedAppSurfaceView(activity, "com.android.settings",
                        privilegeChannel = DesktopPrivilegeChannel.ShizukuSui, onState = states::add)
                    parent.addView(view, FrameLayout.LayoutParams(800, 600))
                }
                try {
                    await("Settings did not produce its initial real frame", 25_000) {
                        states.lastOrNull()?.launched == true
                    }
                    val displayId = requireNotNull(states.last().displayId)
                    val core = PrivilegedCoreClient(context)
                    val taskId = taskId(core, displayId)
                    assertSize(displayStats(context, displayId), 800, 600)

                    // A 3% drag scales the SurfaceView without reconfiguring Android or AVC.
                    states.clear()
                    scenario.onActivity { view.layoutParams = FrameLayout.LayoutParams(824, 618) }
                    awaitViewSize(scenario, view, 824, 618)
                    Thread.sleep(450)
                    assertSize(displayStats(context, displayId), 800, 600)
                    assertTrue("A small drag must preserve the running decoder", states.none { !it.launched })
                    assertEquals(taskId, taskId(core, displayId))

                    states.clear()
                    val lostFocusAt = AtomicLong()
                    scenario.onActivity {
                        val holder = (view.getChildAt(0) as SurfaceView).holder
                        // Registered after the host callback: its 160 ms resize is now pending.
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) = Unit
                            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                if (width != 1100 || height != 800) return
                                holder.removeCallback(this)
                                lostFocusAt.set(SystemClock.uptimeMillis())
                                view.setForeground(false)
                            }
                        })
                        view.layoutParams = FrameLayout.LayoutParams(1100, 800)
                    }
                    awaitViewSize(scenario, view, 1100, 800)
                    await("Resize did not lose focus during its debounce", 2_000) { lostFocusAt.get() > 0L }
                    Thread.sleep(250) // Expire resize debounce, retaining the 750 ms focus grace.
                    assertEquals("The brief background interval must retain its live display",
                        Display.STATE_ON, displays.getDisplay(displayId)?.state)
                    assertSize(displayStats(context, displayId), 800, 600)
                    assertTrue("Background debounce must not reconnect the decoder", states.none { !it.launched })
                    scenario.onActivity {
                        assertTrue("Restore must precede the 750 ms background suspension",
                            SystemClock.uptimeMillis() - lostFocusAt.get() < 750L)
                        view.setForeground(true)
                    }
                    await("Large resize did not render the new encoder dimensions", 15_000) {
                        sizeMatches(displayStats(context, displayId), 1100, 800) &&
                            states.any { !it.launched } && states.lastOrNull()?.launched == true
                    }
                    assertEquals(displayId, view.currentState.displayId)
                    assertEquals(taskId, taskId(core, displayId))

                    scenario.onActivity { view.setForeground(false, immediate = true) }
                    await("Background window did not suspend", 4_000) {
                        displays.getDisplay(displayId)?.state == Display.STATE_OFF
                    }
                    scenario.onActivity { view.layoutParams = FrameLayout.LayoutParams(960, 700) }
                    awaitViewSize(scenario, view, 960, 700)
                    Thread.sleep(250)
                    assertSize(displayStats(context, displayId), 1100, 800)
                    states.clear()
                    scenario.onActivity { view.setForeground(true) }
                    await("Suspended resize did not resume at the new encoded dimensions", 15_000) {
                        sizeMatches(displayStats(context, displayId), 960, 700) &&
                            states.lastOrNull()?.launched == true &&
                            displays.getDisplay(displayId)?.state == Display.STATE_ON
                    }
                    assertEquals(displayId, view.currentState.displayId)
                    assertEquals(taskId, taskId(core, displayId))

                    // Hold CORE's single display queue until resize and two profile requests
                    // have captured the same old session; then observe their real callbacks.
                    val queueEntered = CountDownLatch(1)
                    val releaseQueue = CountDownLatch(1)
                    val callbacksDrained = CountDownLatch(1)
                    val resizeInFlightField = EmbeddedAppSurfaceView::class.java
                        .getDeclaredField("resizeInFlight").apply { isAccessible = true }
                    val decoderField = EmbeddedAppSurfaceView::class.java
                        .getDeclaredField("decoder").apply { isAccessible = true }
                    val decoderGenerationField = EmbeddedAppSurfaceView::class.java
                        .getDeclaredField("decoderGeneration").apply { isAccessible = true }
                    val sessionInfoField = EmbeddedAppSurfaceView::class.java
                        .getDeclaredField("sessionInfo").apply { isAccessible = true }
                    CoreIoDispatcher.executeDisplay {
                        queueEntered.countDown()
                        releaseQueue.await(30, TimeUnit.SECONDS)
                    }
                    try {
                        assertTrue("Display queue barrier was not entered", queueEntered.await(5, TimeUnit.SECONDS))
                        states.clear()
                        var decoderGenerationBefore = 0L
                        scenario.onActivity {
                            assertNotNull("Initial decoder must be active", decoderField.get(view))
                            decoderGenerationBefore = decoderGenerationField.getLong(view)
                            view.layoutParams = FrameLayout.LayoutParams(1100, 800)
                        }
                        awaitViewSize(scenario, view, 1100, 800)
                        var resizeStatus = "not observed"
                        try {
                            await("Resize did not enter the blocked display queue", 5_000) {
                                var queued = false
                                scenario.onActivity {
                                    val inFlight = resizeInFlightField.getBoolean(view)
                                    val decoderGeneration = decoderGenerationField.getLong(view)
                                    queued = inFlight && decoderGeneration > decoderGenerationBefore
                                    resizeStatus = "inFlight=$inFlight decoderGeneration=$decoderGeneration " +
                                        "before=$decoderGenerationBefore decoderPresent=${decoderField.get(view) != null} " +
                                        "surfaceValid=${(view.getChildAt(0) as SurfaceView).holder.surface.isValid} " +
                                        "session=${sessionInfoField.get(view)} state=${view.currentState}"
                                }
                                queued
                            }
                        } catch (failure: AssertionError) {
                            throw AssertionError("Resize queue observation failed: $resizeStatus", failure)
                        }
                        val targetDensity = 240
                        val targetFontScale = 1.25f
                        scenario.onActivity {
                            view.updateDisplayProfile(79, targetFontScale)
                            view.updateDisplayProfile(targetDensity, targetFontScale)
                        }
                        CoreIoDispatcher.executeDisplay { view.post { callbacksDrained.countDown() } }
                        releaseQueue.countDown()
                        assertTrue("Resize/profile callbacks did not drain", callbacksDrained.await(20, TimeUnit.SECONDS))
                        var cached: PrivilegedCoreClient.TrustedDisplayInfo? = null
                        scenario.onActivity {
                            cached = sessionInfoField.get(view) as? PrivilegedCoreClient.TrustedDisplayInfo
                        }
                        val finalInfo = requireNotNull(cached)
                        assertEquals(displayId, finalInfo.displayId)
                        assertEquals(1100, finalInfo.width)
                        assertEquals(800, finalInfo.height)
                        assertEquals(targetDensity, finalInfo.densityDpi)
                        assertTrue("A superseded profile error was published", states.none {
                            it.message.contains("显示配置更新失败")
                        })
                        assertSize(displayStats(context, displayId), 1100, 800)
                        await("The retained task did not receive the final display profile", 8_000) {
                            val config = core.taskConfiguration(
                                displayId, "com.android.settings", android.os.Process.myUid() / 100_000,
                            )
                            config.success && Regex("(?:^| )density=$targetDensity(?: |$)").containsMatchIn(config.response) &&
                                Regex("(?:^| )fontScale=1\\.25(?: |$)").containsMatchIn(config.response)
                        }
                        assertEquals(taskId, taskId(core, displayId))
                        assertEquals(displayId, view.currentState.displayId)
                    } finally {
                        releaseQueue.countDown()
                    }
                } finally {
                    scenario.onActivity { view.releaseSession(); parent.removeView(view) }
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
    fun smallRowKeepsRealEncodedHeightAndLetterboxesWithoutChangingTheTask() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        val states = CopyOnWriteArrayList<EmbeddedAppSurfaceView.State>()
        try {
            store.save(
                original.copy(
                    displayMode = DesktopDisplayMode.Desktop,
                    privilegeChannel = DesktopPrivilegeChannel.ShizukuSui,
                ),
            )
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var view: EmbeddedAppSurfaceView
                lateinit var surface: SurfaceView
                lateinit var parent: FrameLayout
                scenario.onActivity { activity ->
                    parent = activity.findViewById(android.R.id.content)
                    view = EmbeddedAppSurfaceView(
                        activity,
                        "com.android.settings",
                        privilegeChannel = DesktopPrivilegeChannel.ShizukuSui,
                        onState = states::add,
                    )
                    parent.addView(view, FrameLayout.LayoutParams(600, 180))
                    surface = view.getChildAt(0) as SurfaceView
                }
                try {
                    await("Settings did not produce a short-row real frame", 25_000) {
                        states.lastOrNull()?.launched == true
                    }
                    val displayId = requireNotNull(states.last().displayId)
                    val core = PrivilegedCoreClient(context)
                    val taskId = taskId(core, displayId)
                    assertSize(displayStats(context, displayId), 600, 180)
                    await("Initial Surface did not preserve the encoded aspect", 2_000) {
                        surface.width == 600 && surface.height == 180
                    }

                    scenario.onActivity { view.layoutParams = FrameLayout.LayoutParams(600, 120) }
                    awaitViewSize(scenario, view, 600, 120)
                    await("Sub-minimum row did not use a real 160px encoded height", 15_000) {
                        sizeMatches(displayStats(context, displayId), 600, 160) &&
                            states.lastOrNull()?.launched == true
                    }
                    await("Short row Surface was stretched instead of letterboxed", 2_000) {
                        val ratioError = kotlin.math.abs(
                            surface.width.toFloat() / surface.height - 600f / 160f,
                        )
                        surface.width < 600 && surface.height == 120 && ratioError < 0.02f
                    }
                    val previewResult = AtomicReference<EmbeddedAppSurfaceView.PreviewPixels?>()
                    val previewReady = CountDownLatch(1)
                    scenario.onActivity {
                        view.capturePreviewPixels(600, 120) { pixels ->
                            previewResult.set(pixels)
                            previewReady.countDown()
                        }
                    }
                    assertTrue("FIT preview capture timed out", previewReady.await(10, TimeUnit.SECONDS))
                    val preview = requireNotNull(previewResult.get())
                    try {
                        assertEquals(600, preview.bitmap.width)
                        assertEquals(120, preview.bitmap.height)
                        assertEquals("The left letterbox must be black", Color.BLACK, preview.bitmap.getPixel(0, 60))
                        assertEquals("The right letterbox must be black", Color.BLACK, preview.bitmap.getPixel(599, 60))
                    } finally {
                        if (preview.callerOwned) preview.bitmap.recycle()
                    }
                    scenario.onActivity {
                        val centerX = surface.left + surface.width / 2f
                        val centerY = surface.top + surface.height / 2f
                        val downTime = SystemClock.uptimeMillis()
                        android.view.MotionEvent.obtain(downTime, downTime, android.view.MotionEvent.ACTION_DOWN, centerX, centerY, 0)
                            .also { event ->
                                view.dispatchTouchEvent(event)
                                event.recycle()
                            }
                        android.view.MotionEvent.obtain(downTime, downTime + 40, android.view.MotionEvent.ACTION_UP, centerX, centerY, 0)
                            .also { event ->
                                view.dispatchTouchEvent(event)
                                event.recycle()
                            }
                    }
                    assertEquals(taskId, taskId(core, displayId))
                    assertEquals(displayId, view.currentState.displayId)
                    assertSize(displayStats(context, displayId), 600, 160)
                } finally {
                    scenario.onActivity {
                        view.releaseSession()
                        parent.removeView(view)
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

    private fun awaitViewSize(
        scenario: ActivityScenario<MainActivity>, view: EmbeddedAppSurfaceView, width: Int, height: Int,
    ) = await("Host view did not become ${width}x$height", 2_000) {
        var matches = false
        scenario.onActivity { matches = view.width == width && view.height == height }
        matches
    }

    private fun taskId(core: PrivilegedCoreClient, displayId: Int): String {
        val task = core.taskStatus(displayId, "com.android.settings")
        assertTrue(task.response, task.success)
        return requireNotNull(Regex("taskId=(\\d+)").find(task.response)?.groupValues?.get(1))
    }

    private fun sizeMatches(stats: String, width: Int, height: Int): Boolean =
        mapOf("logicalWidth" to width, "logicalHeight" to height,
            "codedWidth" to width, "codedHeight" to height).all { (key, value) ->
            Regex("(?:^| )$key=$value(?: |$)").containsMatchIn(stats)
        }

    private fun assertSize(stats: String, width: Int, height: Int) {
        assertTrue("Expected logical and coded size ${width}x$height: $stats", sizeMatches(stats, width, height))
    }

    private fun await(message: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!condition() && SystemClock.uptimeMillis() < deadline) Thread.sleep(30)
        assertTrue(message, condition())
    }

    private fun displayStats(context: Context, displayId: Int): String =
        CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, 2_000).use { connection ->
            val writer = OutputStreamWriter(connection.outputStream, Charsets.UTF_8)
            writer.write(CoreAuthTokenStore(context).ensureToken())
            writer.write("|display-stats|$displayId\n")
            writer.flush()
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).readLine().orEmpty()
        }
}
