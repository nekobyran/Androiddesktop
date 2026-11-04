package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Uses the test APK's real launcher Activity on CORE virtual displays. */
@RunWith(AndroidJUnit4::class)
class EmbeddedPreviewIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun samePackageSessionsKeepTheirOwnBackgroundPixelsAcrossResize() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var first: EmbeddedAppSurfaceView
            lateinit var second: EmbeddedAppSurfaceView
            lateinit var parent: FrameLayout
            val target = instrumentation.context.packageName
            scenario.onActivity { activity ->
                parent = activity.findViewById(android.R.id.content)
                first = EmbeddedAppSurfaceView(activity, target, privilegeChannel = DesktopPrivilegeChannel.ShizukuSui, onState = {})
                second = EmbeddedAppSurfaceView(activity, target, privilegeChannel = DesktopPrivilegeChannel.ShizukuSui, onState = {})
                parent.addView(first, FrameLayout.LayoutParams(640, 480))
                parent.addView(second, FrameLayout.LayoutParams(640, 480))
            }
            try {
                await("both real fixture displays launched") { onMain(scenario) { first.currentState.launched && second.currentState.launched } }
                val idA = requireNotNull(onMainValue(scenario) { first.currentState.displayId })
                val idB = requireNotNull(onMainValue(scenario) { second.currentState.displayId })
                assertNotEquals(idA, idB)
                val expectedA = DropReceiveFixtureActivity.colorForDisplay(idA)
                val expectedB = DropReceiveFixtureActivity.colorForDisplay(idB)
                assertNotEquals(expectedA, expectedB)
                val core = PrivilegedCoreClient(instrumentation.targetContext)
                val taskA = core.taskStatus(idA, target)
                val taskB = core.taskStatus(idB, target)
                assertTrue("first fixture task must remain on display $idA: ${taskA.response}", taskA.success)
                assertTrue("second fixture task must remain on display $idB: ${taskB.response}", taskB.success)
                awaitSurfaceColor(scenario, first, expectedA, "first fixture Surface")
                awaitSurfaceColor(scenario, second, expectedB, "second fixture Surface")
                scenario.onActivity { first.setForeground(false, immediate = true) }
                awaitSnapshot(scenario, first, expectedA, "first session background snapshot")
                scenario.onActivity { second.setForeground(false, immediate = true) }
                awaitSnapshot(scenario, second, expectedB, "second session background snapshot")
                assertTrue("another session must not replace the first placeholder", onMain(scenario) { matchesSnapshot(first, expectedA) })

                scenario.onActivity { first.layoutParams = FrameLayout.LayoutParams(800, 400); first.setForeground(true) }
                await("resized session rendered") { onMain(scenario) {
                    val info = EmbeddedAppSurfaceView::class.java.getDeclaredField("sessionInfo").apply { isAccessible = true }
                        .get(first) as? PrivilegedCoreClient.TrustedDisplayInfo
                    first.currentState.launched && info?.width == 800 && info?.height == 400
                } }
                scenario.onActivity { first.setForeground(false, immediate = true) }
                await("resized background snapshot") {
                    onMain(scenario) {
                        val frame = snapshot(first)
                        frame != null && frame.width == 640 && frame.height == 320 && matchesColor(frame.getPixel(frame.width / 2, frame.height / 2), expectedA)
                    }
                }
                assertTrue("resizing first session must not replace second placeholder", onMain(scenario) { matchesSnapshot(second, expectedB) })
            } finally {
                scenario.onActivity { first.releaseSession(); second.releaseSession(); parent.removeView(first); parent.removeView(second) }
            }
        }
    }

    @Test fun firstMinimizeShowsRealSurfacePixelsWithAndWithoutAnimation() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        try {
            for (animated in listOf(false, true)) {
                store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, privilegeChannel = DesktopPrivilegeChannel.ShizukuSui,
                    dockMinimizeToDock = true, dockMinimizeToAppIcon = false, dockMinimizeAnimationEnabled = animated))
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    var id = -1
                    lateinit var embedded: EmbeddedAppSurfaceView
                    scenario.onActivity { activity ->
                        val app = DesktopApp("Preview fixture", instrumentation.context.packageName, "", "")
                        MainActivity::class.java.getDeclaredMethod("openAppFromChrome", DesktopApp::class.java, View::class.java)
                            .apply { isAccessible = true }.invoke(activity, app, null)
                        id = map<Int, DesktopApp>(activity, "windowApps").entries.last { it.value.packageName == app.packageName }.key
                        embedded = map<Int, EmbeddedAppSurfaceView>(activity, "embeddedSessions").getValue(id)
                    }
                    await("fixture window rendered") { onMain(scenario) { embedded.currentState.launched } }
                    val expected = DropReceiveFixtureActivity.colorForDisplay(requireNotNull(onMainValue(scenario) { embedded.currentState.displayId }))
                    val nextCapture = CountDownLatch(1)
                    scenario.onActivity { activity ->
                        val frame = map<Int, View>(activity, "columnViews").getValue(id)
                        MainActivity::class.java.getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType)
                            .apply { isAccessible = true }.invoke(activity, id)
                        MainActivity::class.java.getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, android.graphics.RectF::class.java)
                            .apply { isAccessible = true }.invoke(activity, id, null)
                        assertEquals("A window still visible during capture must not restart transparent", View.VISIBLE, frame.visibility)
                        assertEquals(1f, frame.alpha, 0f)
                        embedded.capturePreviewPixels(96, 72) { pixels ->
                            if (pixels?.callerOwned == true) pixels.bitmap.recycle()
                            nextCapture.countDown()
                        }
                    }
                    assertTrue("Following real Surface capture timed out", nextCapture.await(10, TimeUnit.SECONDS))
                    instrumentation.waitForIdleSync()
                    assertTrue("A late minimize capture must not hide the restored window", onMain(scenario) { activity ->
                        val frame = map<Int, View>(activity, "columnViews").getValue(id)
                        frame.visibility == View.VISIBLE && frame.alpha == 1f
                    })
                    awaitSurfaceColor(scenario, embedded, expected, "fixture Surface before screenshot minimize")
                    scenario.onActivity { activity ->
                        MainActivity::class.java.getDeclaredMethod("minimizeWindow", Int::class.javaPrimitiveType)
                            .apply { isAccessible = true }.invoke(activity, id)
                    }
                    awaitDockPreview(scenario, id, embedded, expected, animated)
                }
            }
        } finally { store.save(original) }
    }

    private fun snapshot(view: EmbeddedAppSurfaceView): Bitmap? {
        val image = EmbeddedAppSurfaceView::class.java.getDeclaredField("snapshotView").apply { isAccessible = true }.get(view) as ImageView
        return (image.drawable as? BitmapDrawable)?.bitmap
    }
    private fun matchesSnapshot(view: EmbeddedAppSurfaceView, expected: Int): Boolean = snapshot(view)?.let {
        matchesColor(it.getPixel(it.width / 2, it.height / 2), expected)
    } == true
    private fun matchesColor(actual: Int, expected: Int): Boolean =
        kotlin.math.abs(Color.red(actual) - Color.red(expected)) < 35 &&
            kotlin.math.abs(Color.green(actual) - Color.green(expected)) < 35 &&
            kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) < 35

    private fun awaitSurfaceColor(scenario: ActivityScenario<MainActivity>, view: EmbeddedAppSurfaceView, expected: Int, label: String) {
        var lastStatus = PixelCopy.ERROR_UNKNOWN
        var lastColor = Color.TRANSPARENT
        val deadline = SystemClock.uptimeMillis() + 25_000
        while (SystemClock.uptimeMillis() < deadline) {
            val done = CountDownLatch(1)
            val status = AtomicInteger(PixelCopy.ERROR_UNKNOWN)
            val color = AtomicInteger(Color.TRANSPARENT)
            scenario.onActivity {
                val surface = (view.getChildAt(0) as SurfaceView).holder.surface
                if (!surface.isValid) { done.countDown(); return@onActivity }
                val frame = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                PixelCopy.request(surface, frame, { result ->
                    status.set(result)
                    if (result == PixelCopy.SUCCESS) color.set(frame.getPixel(16, 16))
                    frame.recycle()
                    done.countDown()
                }, Handler(Looper.getMainLooper()))
            }
            assertTrue("$label PixelCopy callback timed out", done.await(5, TimeUnit.SECONDS))
            lastStatus = status.get()
            lastColor = color.get()
            if (lastStatus == PixelCopy.SUCCESS && matchesColor(lastColor, expected)) return
            Thread.sleep(30)
        }
        fail("$label did not match fixture: PixelCopy=$lastStatus actual=${Integer.toHexString(lastColor)} expected=${Integer.toHexString(expected)} state=${view.currentState}")
    }

    private fun awaitSnapshot(scenario: ActivityScenario<MainActivity>, view: EmbeddedAppSurfaceView, expected: Int, label: String) {
        var detail = "unobserved"
        var matched = false
        val deadline = SystemClock.uptimeMillis() + 25_000
        while (SystemClock.uptimeMillis() < deadline && !matched) {
            scenario.onActivity {
                val image = EmbeddedAppSurfaceView::class.java.getDeclaredField("snapshotView").apply { isAccessible = true }.get(view) as ImageView
                val placeholder = EmbeddedAppSurfaceView::class.java.getDeclaredField("launchPlaceholder").apply { isAccessible = true }.get(view) as View
                val frame = (image.drawable as? BitmapDrawable)?.bitmap
                val color = frame?.getPixel(frame.width / 2, frame.height / 2)
                matched = color != null && matchesColor(color, expected)
                detail = "display=${view.currentState.displayId} launched=${view.currentState.launched} placeholder=${placeholder.visibility}/${placeholder.alpha} " +
                    "image=${image.visibility} size=${frame?.width}x${frame?.height} actual=${color?.let(Integer::toHexString)} expected=${Integer.toHexString(expected)}"
            }
            if (!matched) Thread.sleep(30)
        }
        assertTrue("$label: $detail", matched)
    }

    private fun awaitDockPreview(scenario: ActivityScenario<MainActivity>, id: Int, embedded: EmbeddedAppSurfaceView, expected: Int, animated: Boolean) {
        var detail = "unobserved"
        var matched = false
        val deadline = SystemClock.uptimeMillis() + 25_000
        while (SystemClock.uptimeMillis() < deadline && !matched) {
            scenario.onActivity { activity ->
                val window = map<Int, View>(activity, "columnViews")[id]
                val thumb = map<Int, ImageView>(activity, "dockMinimizedThumbs")[id]
                val bitmap = (thumb?.drawable as? BitmapDrawable)?.bitmap
                val color = bitmap?.getPixel(bitmap.width / 2, bitmap.height / 2)
                val minimized = MainActivity::class.java.getDeclaredField("minimizedWindowIds")
                    .apply { isAccessible = true }.get(activity) as Set<*>
                val motionClass = NiriWindowMotion::class.java
                val operation = (motionClass.getDeclaredField("operationGeneration").apply { isAccessible = true }
                    .get(NiriWindowMotion) as Map<*, *>)[window]
                val storedFrame = (motionClass.getDeclaredField("minimizedSnapshots").apply { isAccessible = true }
                    .get(NiriWindowMotion) as Map<*, *>)[window]
                val surface = embedded.getChildAt(0) as SurfaceView
                matched = color != null && matchesColor(color, expected)
                detail = "animated=$animated id=$id minimized=${minimized.any { it == id }} operation=$operation storedFrame=$storedFrame " +
                    "window=${window?.visibility}/${window?.alpha} thumb=${thumb != null} drawable=${thumb?.drawable?.javaClass?.simpleName} " +
                    "size=${bitmap?.width}x${bitmap?.height} actual=${color?.let(Integer::toHexString)} expected=${Integer.toHexString(expected)} " +
                    "surface=${surface.width}x${surface.height}/${surface.holder.surface.isValid} state=${embedded.currentState}"
            }
            if (!matched) Thread.sleep(30)
        }
        assertTrue("Dock preview contains real fixture pixels: $detail", matched)
    }

    private fun <T> onMainValue(scenario: ActivityScenario<MainActivity>, block: (MainActivity) -> T): T {
        var result: Any? = null
        scenario.onActivity { result = block(it) }
        @Suppress("UNCHECKED_CAST") return result as T
    }
    private fun onMain(scenario: ActivityScenario<MainActivity>, block: (MainActivity) -> Boolean): Boolean = onMainValue(scenario, block)
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 25_000
        while (!condition() && SystemClock.uptimeMillis() < deadline) Thread.sleep(30)
        assertTrue(message, condition())
    }
    @Suppress("UNCHECKED_CAST")
    private fun <K, V> map(activity: MainActivity, field: String): Map<K, V> =
        MainActivity::class.java.getDeclaredField(field).apply { isAccessible = true }.get(activity) as Map<K, V>
}
