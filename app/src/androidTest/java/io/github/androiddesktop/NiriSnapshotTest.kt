package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NiriSnapshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun clearBefore() {
        instrumentation.runOnMainSync { NiriWindowMotion.clearPreviews(cancelAnimations = true) }
    }

    @After
    fun clearAfter() {
        instrumentation.runOnMainSync { NiriWindowMotion.clearPreviews(cancelAnimations = true) }
    }

    @Test
    fun minimizeThenRestoreOnSameMainTurnIgnoresLateSurfacePixelCopy() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        assumeTrue("API 36 uses TextureView rather than SurfaceHolder", Build.VERSION.SDK_INT < 36)
        assumeTrue("PixelCopy reversal requires enabled motion", !AppMotion.reducedMotion(instrumentation.targetContext))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var root: FrameLayout
            lateinit var window: FrameLayout
            lateinit var embedded: EmbeddedAppSurfaceView
            lateinit var surface: SurfaceView
            val surfaceReady = CountDownLatch(1)
            val minimizedCallbacks = AtomicInteger()

            scenario.onActivity { activity ->
                root = FrameLayout(activity)
                window = FrameLayout(activity).apply { setBackgroundColor(Color.WHITE) }
                embedded = EmbeddedAppSurfaceView(activity, activity.packageName, onState = {})
                surface = embedded.getChildAt(0) as SurfaceView
                val output = EmbeddedAppSurfaceView::class.java.getDeclaredField("output")
                    .apply { isAccessible = true }.get(embedded)
                surface.holder.removeCallback(output as SurfaceHolder.Callback)
                embedded.getChildAt(1).visibility = View.GONE
                surface.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) { surfaceReady.countDown() }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                })
                window.addView(embedded, FrameLayout.LayoutParams(500, 320))
                root.addView(window, FrameLayout.LayoutParams(500, 320))
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    root, FrameLayout.LayoutParams(600, 400),
                )
            }
            assertTrue("SurfaceView must be ready for a real PixelCopy", surfaceReady.await(10, TimeUnit.SECONDS))

            scenario.onActivity {
                val canvas = surface.holder.lockCanvas()
                canvas.drawColor(Color.RED)
                surface.holder.unlockCanvasAndPost(canvas)
            }

            val probe = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val copied = CountDownLatch(1)
            val copyStatus = AtomicInteger(-1)
            scenario.onActivity {
                PixelCopy.request(surface.holder.surface, probe, { result ->
                    copyStatus.set(result)
                    copied.countDown()
                }, Handler(Looper.getMainLooper()))
            }
            assertTrue("PixelCopy probe timed out", copied.await(10, TimeUnit.SECONDS))
            assertEquals(PixelCopy.SUCCESS, copyStatus.get())
            probe.recycle()

            scenario.onActivity {
                NiriWindowMotion.minimizeToDock(
                    window, dockAnchor = null, root = root, durationMs = 250,
                ) { minimizedCallbacks.incrementAndGet() }
                NiriWindowMotion.restoreFromDock(
                    window, sourceRect = RectF(280f, 350f, 320f, 390f), root = root,
                    style = DesktopWindowRestoreStyle.Genie,
                )
                assertEquals(View.VISIBLE, window.visibility)
            }

            Thread.sleep(800)
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(View.VISIBLE, window.visibility)
                assertEquals("The stale minimize completion must never run", 0, minimizedCallbacks.get())
                NiriWindowMotion.discardSnapshot(window)
                embedded.releaseSession()
                (root.parent as ViewGroup).removeView(root)
            }
        }
    }

    @Test
    fun coveredTextureWindowKeepsRealVideoPixelsAndItsOwnChrome() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var root: FrameLayout
            lateinit var window: FrameLayout
            lateinit var texture: TextureView
            val ready = CountDownLatch(1)
            val updated = CountDownLatch(1)
            scenario.onActivity { activity ->
                root = FrameLayout(activity)
                window = FrameLayout(activity).apply { setBackgroundColor(Color.WHITE) }
                texture = TextureView(activity).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) { ready.countDown() }
                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture) = true
                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) { updated.countDown() }
                    }
                }
                window.addView(texture, FrameLayout.LayoutParams(320, 180).apply { leftMargin = 60; topMargin = 80 })
                root.addView(window, FrameLayout.LayoutParams(500, 360))
                root.addView(View(activity).apply { setBackgroundColor(Color.GREEN) }, FrameLayout.LayoutParams(500, 360))
                activity.setContentView(root)
            }
            assertTrue("Texture surface was not created", ready.await(10, TimeUnit.SECONDS))
            scenario.onActivity {
                val canvas = requireNotNull(texture.lockCanvas())
                canvas.drawColor(Color.RED)
                texture.unlockCanvasAndPost(canvas)
            }
            assertTrue("Real texture frame was not presented", updated.await(10, TimeUnit.SECONDS))
            scenario.onActivity { activity ->
                val hover = ImageView(activity)
                var unavailable = false
                NiriWindowMotion.captureHoverPreview(window, hover, { true }) { unavailable = true }
                assertFalse(unavailable)
                val frame = (hover.drawable as BitmapDrawable).bitmap
                assertTrue(maxOf(frame.width, frame.height) <= 640)
                assertEquals("Covered texture must stay red", Color.RED, frame.getPixel(250, 180))
                assertEquals("Window chrome must stay white", Color.WHITE, frame.getPixel(250, 40))
                val dock = ImageView(activity)
                assertTrue(NiriWindowMotion.bindWindowPreview(window, dock))
                assertEquals(Color.RED, (dock.drawable as BitmapDrawable).bitmap.getPixel(250, 180))
                NiriWindowMotion.unbindPreview(hover)
                NiriWindowMotion.unbindPreview(dock)
            }
        }
    }

    @Test
    fun disabledMotionMinimizesAndRestoresOnceWithoutAnOverlay() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val originalScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        try {
            assertTrue(Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f))
            instrumentation.runOnMainSync {
                val root = FrameLayout(context).apply { layout(0, 0, 600, 400) }
                val window = View(context).apply { layout(0, 0, 400, 300) }
                root.addView(window)
                var minimized = 0
                var restored = 0
                NiriWindowMotion.minimizeToDock(window, null, root) { minimized++ }
                assertEquals(View.INVISIBLE, window.visibility)
                NiriWindowMotion.restoreFromDock(window, null, root, DesktopWindowRestoreStyle.Genie) { restored++ }
                assertEquals(View.VISIBLE, window.visibility)
                assertEquals(1f, window.alpha, 0f)
                assertEquals(1, minimized)
                assertEquals(1, restored)
                assertEquals("Reduced motion must not allocate a Genie overlay", 1, root.childCount)
            }
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale)
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    @Test
    fun coveredBackgroundWindowKeepsItsOwnRedHoverPixels() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var root: FrameLayout
            lateinit var redWindow: View
            lateinit var target: ImageView

            scenario.onActivity { activity ->
                root = FrameLayout(activity)
                redWindow = View(activity).apply { setBackgroundColor(Color.RED) }
                val coveringWindow = View(activity).apply { setBackgroundColor(Color.GREEN) }
                target = ImageView(activity)
                root.addView(redWindow, FrameLayout.LayoutParams(480, 320))
                root.addView(coveringWindow, FrameLayout.LayoutParams(480, 320))
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    root, FrameLayout.LayoutParams(480, 320),
                )
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                var unavailable = false
                NiriWindowMotion.captureHoverPreview(redWindow, target, { true }) {
                    unavailable = true
                }
                assertFalse(unavailable)
                val frame = (target.drawable as BitmapDrawable).bitmap
                assertEquals(Color.RED, frame.getPixel(frame.width / 2, frame.height / 2))
                NiriWindowMotion.unbindPreview(target)
                (root.parent as ViewGroup).removeView(root)
            }
        }
    }

    @Test
    fun previewBudgetEvictsOldestAndClearsBoundImage() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        instrumentation.runOnMainSync {
            val windows = ArrayList<View>()
            val boundImage = ImageView(context)

            fun addWindow(): View {
                val window = View(context).apply {
                    setBackgroundColor(Color.RED)
                    layout(0, 0, 640, 640)
                }
                windows.add(window)
                assertTrue(NiriWindowMotion.bindWindowPreview(window, ImageView(context)))
                return window
            }

            val first = addWindow()
            assertTrue(NiriWindowMotion.bindMinimizedPreview(first, boundImage))
            assertNotNull(boundImage.drawable)
            repeat(6) { addWindow() }

            assertNull("Evicted published pixels must be removed from old ImageViews", boundImage.drawable)
            assertFalse(NiriWindowMotion.bindMinimizedPreview(first, boundImage))
            assertNull(boundImage.drawable)
        }
    }
}
