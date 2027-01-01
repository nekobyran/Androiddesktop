package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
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
    fun titleBarResizeStripDragAreaAndButtonsDoNotOverlap() {
        val actions = mutableListOf<String>()
        lateinit var frame: BorderlessDesktopWindow
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                frame = BorderlessDesktopWindow(
                    context = activity,
                    windowId = 1,
                    onFocusRequested = {},
                    onMinimizeRequested = { actions.add("minimize") },
                    onFullscreenRequested = { actions.add("fullscreen") },
                    onCloseRequested = { actions.add("close") },
                    onBoundsChanged = { _, _ -> },
                    onMoveFinished = { _, _ -> actions.add("move") },
                    onResizeFinished = { _, _ -> actions.add("resize") },
                    chromeStyle = DesktopWindowChromeStyle.TitleBar,
                    titleBarHeightDp = 32,
                )
                activity.setContentView(FrameLayout(activity).apply {
                    addView(frame, FrameLayout.LayoutParams((280 * density).roundToInt(), (220 * density).roundToInt()))
                })
            }
            awaitFrames(scenario)
            scenario.onActivity { activity ->
                val bar = (0 until frame.childCount).map(frame::getChildAt)
                    .single { it.contentDescription == "androiddesktop-window-titlebar" } as ViewGroup
                val strip = (4 * frame.resources.displayMetrics.density).roundToInt()
                val distance = ViewConfiguration.get(activity).scaledTouchSlop + 1f
                fun drag(child: View, y: Int) {
                    val x = bar.left + child.left + child.width / 2f
                    val down = SystemClock.uptimeMillis()
                    fun send(action: Int, dy: Float) {
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, bar.top + y + dy, 0)
                        try {
                            assertTrue(frame.dispatchTouchEvent(event))
                        } finally {
                            event.recycle()
                        }
                    }
                    send(MotionEvent.ACTION_DOWN, 0f)
                    send(MotionEvent.ACTION_MOVE, distance)
                    send(MotionEvent.ACTION_UP, distance)
                }
                val title = bar.getChildAt(0)
                drag(title, strip - 1)
                drag(title, strip)
                // At minimum bar height the buttons extend into the top strip.
                for (index in 1 until bar.childCount) drag(bar.getChildAt(index), strip - 1)
            }
            awaitFrames(scenario)
            assertEquals(listOf("resize", "move", "minimize", "fullscreen", "close"), actions)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun titleEffectsDoNotCoverContentBelowTitleBar() {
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
                    chromeStyle = DesktopWindowChromeStyle.TitleBar,
                )
                frame.setContent(object : View(activity) {
                    private val marker = android.graphics.Paint().apply { color = Color.BLUE }

                    override fun onDraw(canvas: android.graphics.Canvas) {
                        canvas.drawRect(width * .46f, 0f, width * .54f, density * 2f, marker)
                    }
                }.apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.RED)
                        cornerRadius = density * DesktopShape.RADIUS_DP
                    }
                    clipToOutline = true
                })
                root.addView(frame, FrameLayout.LayoutParams((240 * density).roundToInt(), (180 * density).roundToInt()))
                activity.setContentView(root)
            }
            val issues = mutableListOf<String>()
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
                    if (reflection) {
                        val seam = point[1] + frame.contentTopInsetPx() - 1
                        val samples = listOf(0, 1, 3, 6, frame.width / 4, frame.width / 2, frame.width - 2)
                        val trace = listOf(-12, -3, 0, 1, 5).joinToString(" ") { y ->
                            "$y=" + samples.joinToString(",") { x ->
                                Integer.toHexString(bitmap.getPixel(point[0] + x, seam + y))
                            }
                        }
                        android.util.Log.i("TitlePixelSample", "blur=$blur $trace")
                        if (!blur) {
                            val center = point[0] + frame.width / 2
                            val blend = bitmap.getPixel(center, seam)
                            assertTrue("Seam must mix the blue stripe with the red interior: $blend",
                                Color.blue(blend) in 1..254 && Color.red(blend) in 1..254)
                            assertTrue(Color.blue(bitmap.getPixel(center, seam + 1)) > 240)
                        }
                        for (x in listOf(point[0] + 1, sampleX, point[0] + frame.width - 2)) {
                            val reflected = bitmap.getPixel(x, seam)
                            if (Color.red(reflected) <= 240 || Color.green(reflected) >= 15 || Color.blue(reflected) >= 15) {
                                issues += "Unexpected tint or mirrored corner at $x ($blur): $reflected"
                            }
                        }
                    }
                    val pixel = bitmap.getPixel(sampleX, sampleY)
                    assertTrue("Title effect covered content (blur=$blur, reflection=$reflection): $pixel",
                        Color.red(pixel) > 240 && Color.green(pixel) < 15 && Color.blue(pixel) < 15)
                } finally {
                    bitmap.recycle()
                }
            }
            assertTrue(issues.joinToString(), issues.isEmpty())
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
