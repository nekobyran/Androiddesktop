package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.PixelCopy
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class WindowTitleEffectsClipTest {
    @Test
    fun titleEffectsDoNotCoverContentBelowIntegratedControls() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var frame: BorderlessDesktopWindow
        try {
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                val root = FrameLayout(activity)
                frame = BorderlessDesktopWindow(
                    context = activity,
                    windowId = 1,
                    onFocusRequested = {},
                    onMinimizeRequested = {},
                    onFullscreenRequested = {},
                    onCloseRequested = {},
                    onBoundsChanged = { _, _ -> },
                    onMoveFinished = { _, _ -> },
                    onResizeFinished = { _, _ -> },
                    integratedControls = true,
                    integratedControlsInset = true,
                )
                frame.setContent(View(activity).apply { setBackgroundColor(Color.RED) })
                root.addView(frame, FrameLayout.LayoutParams((240 * density).roundToInt(), (180 * density).roundToInt()))
                activity.setContentView(root)
            }
            for ((blur, reflection) in listOf(true to false, true to true, false to true)) {
                scenario.onActivity { frame.setTitleBarEffects(blur, 18, reflection) }
                awaitFrames(scenario)
                val bitmap = capture(scenario)
                try {
                    val point = IntArray(2)
                    var sampleY = 0
                    scenario.onActivity { activity ->
                        frame.getLocationInWindow(point)
                        sampleY = point[1] + frame.contentTopInsetPx() +
                            (4 * activity.resources.displayMetrics.density).roundToInt()
                    }
                    val sampleX = point[0] + frame.width / 4
                    assertTrue("Content sample must be inside the window", sampleX in 0 until bitmap.width && sampleY in 0 until bitmap.height)
                    val pixel = bitmap.getPixel(sampleX, sampleY)
                    assertTrue("Title effect covered content (blur=$blur, reflection=$reflection): $pixel",
                        Color.red(pixel) > 240 && Color.green(pixel) < 15 && Color.blue(pixel) < 15)
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            scenario.close()
        }
    }

    private fun awaitFrames(scenario: ActivityScenario<MainActivity>) {
        val done = CountDownLatch(1)
        scenario.onActivity {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { done.countDown() }
            }
        }
        assertTrue("Window did not draw", done.await(5, TimeUnit.SECONDS))
    }

    private fun capture(scenario: ActivityScenario<MainActivity>): Bitmap {
        val done = CountDownLatch(1)
        val status = AtomicInteger(-1)
        lateinit var bitmap: Bitmap
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, bitmap, {
                status.set(it)
                done.countDown()
            }, Handler(Looper.getMainLooper()))
        }
        assertTrue("PixelCopy timed out", done.await(5, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, status.get())
        return bitmap
    }
}
