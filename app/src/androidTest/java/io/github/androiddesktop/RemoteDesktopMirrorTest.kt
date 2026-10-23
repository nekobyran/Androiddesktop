package io.github.androiddesktop

import android.app.Activity
import android.app.ActivityManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.Window
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class RemoteDesktopMirrorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun mainDisplayMirrorDecodesColorRoutesDragAndRetainsTask() {
        val client = PrivilegedCoreClient(instrumentation.targetContext)
        val ping = client.ping()
        assertTrue(ping.response, ping.success)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val motionEvents = CopyOnWriteArrayList<MotionEvent>()
            val keyEvents = CopyOnWriteArrayList<KeyEvent>()
            val activityRef = AtomicReference<MainActivity?>()
            val probeRef = AtomicReference<MirrorProbeView?>()
            val codecOwnership = Any()
            var callback: CapturingWindowCallback? = null
            var mirrorInfo: PrivilegedCoreClient.TrustedDisplayInfo? = null
            var decoder: TrustedDisplayDecoder? = null
            val previewRef = AtomicReference<TextureView?>()
            var decoderSurface: Surface? = null
            var released = false
            var taskId = -1
            var deviceWidth = 0
            var deviceHeight = 0

            try {
                scenario.onActivity { activity ->
                    activityRef.set(activity)
                    taskId = activity.taskId
                    @Suppress("DEPRECATION")
                    val activityDisplayId = activity.windowManager.defaultDisplay.displayId
                    assertEquals("MainActivity must start on display 0", 0, activityDisplayId)

                    @Suppress("DEPRECATION")
                    val size = Point().also(activity.windowManager.defaultDisplay::getRealSize)
                    deviceWidth = size.x
                    deviceHeight = size.y

                    val probe = MirrorProbeView(activity)
                    probeRef.set(probe)
                    (activity.window.decorView as FrameLayout).addView(
                        probe,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    probe.invalidate()
                    val preview = TextureView(activity)
                    previewRef.set(preview)
                    (activity.window.decorView as FrameLayout).addView(
                        preview,
                        FrameLayout.LayoutParams(160, 120),
                    )

                    val delegate = activity.window.callback
                    val wrapper = CapturingWindowCallback(delegate, motionEvents, keyEvents)
                    callback = wrapper
                    activity.window.setCallback(wrapper)
                }

                val probe = requireNotNull(probeRef.get()) { "mirror probe view missing" }
                assertTrue("mirror probe must paint on the main display", probe.awaitPainted(5_000L))

                val captureWidth = if (deviceHeight > deviceWidth) 800 else 600
                val captureHeight = if (deviceHeight > deviceWidth) 600 else 800
                val created = client.createMirrorDisplay(captureWidth, captureHeight, fps = 30)
                assertTrue(created.response, created.success)
                val display = requireNotNull(created.info) { created.response }
                mirrorInfo = display
                assertTrue(created.response, display.mirror)
                assertFalse(created.response, display.trusted)
                assertEquals(created.response, 0, display.inputSourceDisplayId)
                assertNotEquals("mirror capture id must not be display 0", 0, display.displayId)
                assertEquals(created.response, captureWidth, display.width)
                assertEquals(created.response, captureHeight, display.height)

                val preview = requireNotNull(previewRef.get())
                awaitCondition("mirror TextureView surface") {
                    var available = false
                    instrumentation.runOnMainSync { available = preview.isAvailable }
                    available
                }
                instrumentation.runOnMainSync {
                    val texture = requireNotNull(preview.surfaceTexture)
                    texture.setDefaultBufferSize(display.width, display.height)
                    decoderSurface = Surface(texture)
                }

                val decoderError = AtomicReference<String?>()
                val activeDecoder = TrustedDisplayDecoder(
                    streamName = display.streamName,
                    connectStream = { client.openDisplayStream(display.streamName, 0) },
                    width = display.width,
                    height = display.height,
                    fps = display.fps,
                    surface = requireNotNull(decoderSurface),
                    codecOwnership = codecOwnership,
                    onConnected = {},
                    onOutputAvailable = {},
                    onFrameRendered = {},
                    onError = { decoderError.set(it) },
                )
                decoder = activeDecoder
                activeDecoder.start()
                val centerColor = awaitFrame(preview, decoderError, 20_000L)
                assertTrue(
                    "decoded center=${colorText(centerColor)} must contain the main-display magenta probe",
                    isProbeColor(centerColor),
                )

                val content = containRect(display)
                val blackBar = blackBarPoint(display, content)
                val rejectedDown = client.pointer(
                    display.displayId,
                    "DOWN",
                    blackBar.x,
                    blackBar.y,
                    MotionEvent.BUTTON_PRIMARY,
                    MotionEvent.BUTTON_PRIMARY,
                )
                assertFalse("first DOWN in the inner black bar must be rejected", rejectedDown.success)
                assertTrue(rejectedDown.response, rejectedDown.response.contains("outside mirrored content"))

                val rejectedScroll = client.scroll(
                    display.displayId,
                    blackBar.x,
                    blackBar.y,
                    0f,
                    1f,
                    0,
                )
                assertFalse("scroll in the inner black bar must be rejected", rejectedScroll.success)
                assertTrue(rejectedScroll.response, rejectedScroll.response.contains("outside mirrored content"))

                val sourceDownX = (display.sourceWidth * 0.85f).roundToInt()
                    .coerceIn(0, display.sourceWidth - 1)
                val sourceDownY = (display.sourceHeight * 0.50f).roundToInt()
                    .coerceIn(0, display.sourceHeight - 1)
                val downPoint = toVideoPoint(display, content, sourceDownX, sourceDownY)
                pointer(client, display.displayId, "HOVER_ENTER", downPoint.x, downPoint.y, 0, 0)
                pointer(
                    client,
                    display.displayId,
                    "DOWN",
                    downPoint.x,
                    downPoint.y,
                    MotionEvent.BUTTON_PRIMARY,
                    MotionEvent.BUTTON_PRIMARY,
                )
                pointer(
                    client,
                    display.displayId,
                    "MOVE",
                    blackBar.x,
                    blackBar.y,
                    MotionEvent.BUTTON_PRIMARY,
                    0,
                )
                pointer(
                    client,
                    display.displayId,
                    "UP",
                    blackBar.x,
                    blackBar.y,
                    0,
                    MotionEvent.BUTTON_PRIMARY,
                )

                val expectedEdgeX = when {
                    blackBar.x < content.left -> 0
                    blackBar.x > content.right -> display.sourceWidth - 1
                    else -> display.sourceWidth / 2
                }
                val expectedEdgeY = when {
                    blackBar.y < content.top -> 0
                    blackBar.y > content.bottom -> display.sourceHeight - 1
                    else -> display.sourceHeight / 2
                }
                val decorLocation = IntArray(2)
                val probeLocation = IntArray(2)
                scenario.onActivity { activity ->
                    activity.window.decorView.getLocationOnScreen(decorLocation)
                    probe.getLocationOnScreen(probeLocation)
                }
                assertEquals("probe x must start at the decor origin", decorLocation[0], probeLocation[0])
                assertEquals("probe y must start at the decor origin", decorLocation[1], probeLocation[1])
                val expectedDecorX = expectedEdgeX - decorLocation[0]
                val expectedDecorY = expectedEdgeY - decorLocation[1]
                awaitCondition("main-display Activity receives clamped drag UP") {
                    motionEvents.any { event ->
                        event.source == android.view.InputDevice.SOURCE_MOUSE &&
                            event.actionMasked == MotionEvent.ACTION_UP &&
                            event.buttonState == 0 &&
                            abs(event.x - expectedDecorX) <= 2f &&
                            abs(event.y - expectedDecorY) <= 2f
                    }
                }

                val keyDown = client.keyboard(
                    display.displayId,
                    KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_A,
                )
                assertTrue(keyDown.response, keyDown.success)
                val keyUp = client.keyboard(
                    display.displayId,
                    KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_A,
                )
                assertTrue(keyUp.response, keyUp.success)
                awaitCondition("main-display Activity receives injected key down/up") {
                    keyEvents.any { it.keyCode == KeyEvent.KEYCODE_A && it.action == KeyEvent.ACTION_DOWN } &&
                        keyEvents.any { it.keyCode == KeyEvent.KEYCODE_A && it.action == KeyEvent.ACTION_UP }
                }
                val keyA = keyEvents.filter { it.keyCode == KeyEvent.KEYCODE_A }

                val releasedInput = client.releaseInput(display.displayId)
                assertTrue(releasedInput.response, releasedInput.success)
                assertTrue(releasedInput.response, releasedInput.response.contains("buttons=0"))
                assertTrue(releasedInput.response, releasedInput.response.contains("keys=0"))

                val release = client.releaseTrustedDisplay(display.displayId)
                assertTrue(release.response, release.success)
                assertTrue(release.response, release.response.contains("tasksRemoved=0"))
                assertTrue(release.response, release.response.contains("mirror=true"))
                released = true

                scenario.onActivity { activity ->
                    assertSame("MainActivity identity must survive mirror release", activityRef.get(), activity)
                    assertFalse(activity.isDestroyed)
                    assertEquals("main task id must survive mirror release", taskId, activity.taskId)
                    @Suppress("DEPRECATION")
                    val displayId = activity.windowManager.defaultDisplay.displayId
                    assertEquals("main task must remain on display 0", 0, displayId)
                }
                val activityManager = instrumentation.targetContext.getSystemService(ActivityManager::class.java)
                awaitCondition("main task remains in ActivityManager") {
                    activityManager.appTasks.any { it.taskInfo.id == taskId }
                }
                Log.i(
                    "AndroiddesktopMirrorTest",
                    "REMOTE_MIRROR_OK capture=${display.displayId} source=${display.sourceWidth}x${display.sourceHeight} " +
                        "video=${display.width}x${display.height} blackBar=(${blackBar.x},${blackBar.y}) " +
                        "edge=($expectedEdgeX,$expectedEdgeY) task=$taskId display=0 " +
                        "keys=${keyA.joinToString { it.action.toString() }} release=${release.response}",
                )
            } finally {
                val activeDisplay = mirrorInfo
                if (activeDisplay != null) {
                    runCatching { client.releaseInput(activeDisplay.displayId) }
                }
                decoder?.stop()
                synchronized(codecOwnership) {}
                decoderSurface?.release()
                runCatching {
                    scenario.onActivity { activity ->
                        callback?.let { wrapper ->
                            if (activity.window.callback === wrapper) activity.window.setCallback(wrapper.delegate)
                        }
                        probeRef.get()?.let { probe ->
                            (probe.parent as? FrameLayout)?.removeView(probe)
                        }
                        previewRef.get()?.let { preview ->
                            (preview.parent as? FrameLayout)?.removeView(preview)
                        }
                    }
                }
                if (activeDisplay != null && !released) {
                    runCatching { client.releaseTrustedDisplay(activeDisplay.displayId) }
                }
                motionEvents.forEach { it.recycle() }
                motionEvents.clear()
            }
        }
    }

    private fun pointer(
        client: PrivilegedCoreClient,
        displayId: Int,
        action: String,
        x: Int,
        y: Int,
        buttons: Int,
        actionButton: Int,
    ) {
        val result = client.pointer(displayId, action, x, y, buttons, actionButton)
        assertTrue(result.response, result.success)
    }

    private fun awaitFrame(
        preview: TextureView,
        decoderError: AtomicReference<String?>,
        timeoutMs: Long,
    ): Int {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var centerColor = Color.TRANSPARENT
        while (SystemClock.uptimeMillis() < deadline) {
            decoderError.get()?.let { throw AssertionError("mirror decoder failed: $it") }
            instrumentation.runOnMainSync {
                preview.bitmap?.let { bitmap ->
                    centerColor = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                    bitmap.recycle()
                }
            }
            if (isProbeColor(centerColor)) return centerColor
            SystemClock.sleep(40L)
        }
        throw AssertionError(
            "Timed out waiting for decoded mirror frame; decoder=${decoderError.get()} center=${colorText(centerColor)}",
        )
    }

    private fun awaitCondition(
        stage: String,
        timeoutMs: Long = 10_000L,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(30L)
        }
        throw AssertionError("Timed out: $stage")
    }

    private fun containRect(display: PrivilegedCoreClient.TrustedDisplayInfo): ContainRect {
        val scale = min(
            display.width.toFloat() / display.sourceWidth,
            display.height.toFloat() / display.sourceHeight,
        )
        val contentWidth = display.sourceWidth * scale
        val contentHeight = display.sourceHeight * scale
        val left = (display.width - contentWidth) / 2f
        val top = (display.height - contentHeight) / 2f
        return ContainRect(left, top, left + contentWidth, top + contentHeight)
    }

    private fun blackBarPoint(
        display: PrivilegedCoreClient.TrustedDisplayInfo,
        content: ContainRect,
    ): Point {
        if (content.left >= 8f) return Point((content.left / 2f).roundToInt(), display.height / 2)
        if (content.right <= display.width - 8f) {
            return Point(((content.right + display.width) / 2f).roundToInt(), display.height / 2)
        }
        if (content.top >= 8f) return Point(display.width / 2, (content.top / 2f).roundToInt())
        if (content.bottom <= display.height - 8f) {
            return Point(display.width / 2, ((content.bottom + display.height) / 2f).roundToInt())
        }
        throw AssertionError(
            "No inner black bar exists for source=${display.sourceWidth}x${display.sourceHeight} " +
                "video=${display.width}x${display.height}",
        )
    }

    private fun toVideoPoint(
        display: PrivilegedCoreClient.TrustedDisplayInfo,
        content: ContainRect,
        sourceX: Int,
        sourceY: Int,
    ): Point {
        val scale = min(
            display.width.toFloat() / display.sourceWidth,
            display.height.toFloat() / display.sourceHeight,
        )
        return Point(
            (content.left + sourceX * scale).roundToInt().coerceIn(0, display.width - 1),
            (content.top + sourceY * scale).roundToInt().coerceIn(0, display.height - 1),
        )
    }

    private fun isProbeColor(color: Int): Boolean =
        Color.red(color) >= 180 && Color.blue(color) >= 180 && Color.green(color) <= 100

    private fun colorText(color: Int): String =
        "rgba(${Color.red(color)},${Color.green(color)},${Color.blue(color)},${Color.alpha(color)})"

    private data class ContainRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )

    private class MirrorProbeView(context: android.content.Context) : android.view.View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.MAGENTA }
        private val painted = CountDownLatch(1)

        init {
            setWillNotDraw(false)
            setBackgroundColor(Color.TRANSPARENT)
        }

        fun awaitPainted(timeoutMs: Long): Boolean = painted.await(timeoutMs, TimeUnit.MILLISECONDS)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(
                width * 0.28f,
                height * 0.28f,
                width * 0.72f,
                height * 0.72f,
                paint,
            )
            painted.countDown()
        }
    }

    private class CapturingWindowCallback(
        val delegate: Window.Callback,
        private val motionEvents: MutableList<MotionEvent>,
        private val keyEvents: MutableList<KeyEvent>,
    ) : Window.Callback by delegate {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            keyEvents.add(KeyEvent(event))
            return true
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            motionEvents.add(MotionEvent.obtain(event))
            if (event.source == android.view.InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchTouchEvent(event)
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            motionEvents.add(MotionEvent.obtain(event))
            if (event.source == android.view.InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchGenericMotionEvent(event)
        }
    }
}
