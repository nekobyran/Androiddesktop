package io.github.androiddesktop

import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.Display
import android.view.TextureView
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class RemoteDesktopRotationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun mirrorReceivesNewFramesAfterMainDisplayRotation() {
        val client = PrivilegedCoreClient(instrumentation.targetContext)
        val ping = RemoteDesktopTestActivity.awaitCore(client)
        assertTrue(ping.response, ping.success)

        var probe: RotationProbeView? = null
        var preview: TextureView? = null
        var decoderSurface: Surface? = null
        var decoder: TrustedDisplayDecoder? = null
        var display: PrivilegedCoreClient.TrustedDisplayInfo? = null

        try {
            RemoteDesktopTestActivity.launch().use { scenario ->
                scenario.onActivity { activity ->
                    val candidate = RotationProbeView(activity)
                    probe = candidate
                    (activity.window.decorView as FrameLayout).addView(
                        candidate,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    candidate.invalidate()

                    val texturePreview = TextureView(activity)
                    preview = texturePreview
                    (activity.window.decorView as FrameLayout).addView(
                        texturePreview,
                        FrameLayout.LayoutParams(320, 180),
                    )
                }
                val activeProbe = requireNotNull(probe)
                assertTrue("rotation probe must paint", activeProbe.awaitPainted(5_000L))

                val created = client.createMirrorDisplay(1280, 720, fps = 30)
                assertTrue(created.response, created.success)
                val mirror = requireNotNull(created.info) { created.response }
                display = mirror
                assertEquals(1280, mirror.width)
                assertEquals(720, mirror.height)

                val activePreview = requireNotNull(preview)
                awaitCondition("mirror TextureView surface") {
                    var available = false
                    instrumentation.runOnMainSync { available = activePreview.isAvailable }
                    available
                }
                instrumentation.runOnMainSync {
                    val texture = requireNotNull(activePreview.surfaceTexture)
                    texture.setDefaultBufferSize(mirror.width, mirror.height)
                    decoderSurface = Surface(texture)
                }

                val decoderError = AtomicReference<String?>()
                val codecOwnership = Any()
                val activeDecoder = TrustedDisplayDecoder(
                    streamName = mirror.streamName,
                    connectStream = { client.openDisplayStream(mirror.streamName, 0) },
                    width = mirror.width,
                    height = mirror.height,
                    fps = mirror.fps,
                    surface = requireNotNull(decoderSurface),
                    codecOwnership = codecOwnership,
                    onConnected = {},
                    onOutputAvailable = {},
                    onFrameRendered = {},
                    onError = { decoderError.set(it) },
                )
                decoder = activeDecoder
                activeDecoder.start()
                awaitDecodedColor(activePreview, decoderError, Color.MAGENTA)

                val arguments = InstrumentationRegistry.getArguments()
                val externalWait = arguments.getString("rotationExternalWaitMs")?.toLong() ?: 0L
                if (externalWait > 0L) {
                    Log.i("AndroiddesktopRotationTest", "ROTATION_EXTERNAL_READY ${arguments.getString("rotationRunId")}")
                    SystemClock.sleep(externalWait)
                }

                val initialRotation = mainDisplayRotation()
                var activityOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                scenario.onActivity { activity ->
                    activityOrientation = activity.requestedOrientation
                    activity.requestedOrientation = if (
                        activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    ) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                try {
                    awaitCondition("main display rotation must change from $initialRotation") {
                        mainDisplayRotation() != initialRotation
                    }

                    setProbeColor(probe, Color.GREEN)
                    awaitDecodedColor(activePreview, decoderError, Color.GREEN)
                    val hold = arguments.getString("rotationExternalHoldMs")?.toLong() ?: 0L
                    if (hold > 0L) SystemClock.sleep(hold)
                } finally {
                    scenario.onActivity { activity ->
                        activity.requestedOrientation = activityOrientation
                    }
                }

                awaitCondition("main display rotation must return to $initialRotation") {
                    mainDisplayRotation() == initialRotation
                }
                activeDecoder.stop()
                synchronized(codecOwnership) {}
                val hidden = client.setDisplayVisible(mirror.displayId, false, releaseDelayMs = 0)
                assertTrue(hidden.response, hidden.success)
                awaitCondition("hidden mirror encoder must be released") {
                    client.displayStats(mirror.displayId).response.contains("encoderLive=false")
                }

                scenario.onActivity { activity ->
                    activityOrientation = activity.requestedOrientation
                    activity.requestedOrientation = if (
                        activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    ) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                try {
                    awaitCondition("hidden main display rotation must change from $initialRotation") {
                        mainDisplayRotation() != initialRotation
                    }
                    setProbeColor(probe, Color.MAGENTA)
                    val resumed = client.setDisplayVisible(mirror.displayId, true)
                    assertTrue(resumed.response, resumed.success)
                    decoderError.set(null)
                    activeDecoder.start()
                    awaitDecodedColor(activePreview, decoderError, Color.MAGENTA)
                } finally {
                    scenario.onActivity { activity ->
                        activity.requestedOrientation = activityOrientation
                    }
                }
            }
        } finally {
            decoder?.stop()
            decoderSurface?.release()
            display?.let { runCatching { client.releaseTrustedDisplay(it.displayId) } }
            instrumentation.runOnMainSync {
                probe?.let { view -> (view.parent as? FrameLayout)?.removeView(view) }
                preview?.let { view -> (view.parent as? FrameLayout)?.removeView(view) }
            }
        }
    }

    private fun setProbeColor(probe: RotationProbeView?, color: Int) {
        instrumentation.runOnMainSync {
            probe?.apply {
                (parent as? FrameLayout)?.bringChildToFront(this)
                paintColor = color
                invalidate()
            }
        }
    }

    private fun awaitDecodedColor(
        preview: TextureView,
        decoderError: AtomicReference<String?>,
        expected: Int,
    ) {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var center = Color.TRANSPARENT
        while (SystemClock.uptimeMillis() < deadline) {
            decoderError.get()?.let { throw AssertionError("mirror decoder failed: $it") }
            instrumentation.runOnMainSync {
                preview.bitmap?.let { bitmap ->
                    center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                    bitmap.recycle()
                }
            }
            if (colorsClose(center, expected)) return
            SystemClock.sleep(50L)
        }
        throw AssertionError(
            "Timed out waiting for decoded color ${colorText(expected)}; center=${colorText(center)}",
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
            SystemClock.sleep(50L)
        }
        throw AssertionError("Timed out: $stage")
    }

    private fun mainDisplayRotation(): Int {
        val manager = instrumentation.targetContext.getSystemService(DisplayManager::class.java)
        return requireNotNull(manager.getDisplay(Display.DEFAULT_DISPLAY)).rotation
    }

    private fun colorsClose(left: Int, right: Int): Boolean =
        abs(Color.red(left) - Color.red(right)) <= 12 &&
            abs(Color.green(left) - Color.green(right)) <= 12 &&
            abs(Color.blue(left) - Color.blue(right)) <= 12

    private fun colorText(color: Int): String =
        "rgba(${Color.red(color)},${Color.green(color)},${Color.blue(color)},${Color.alpha(color)})"

    private class RotationProbeView(context: android.content.Context) : android.view.View(context) {
        private val latch = CountDownLatch(1)
        private val paint = Paint().apply { color = Color.MAGENTA }

        var paintColor: Int
            get() = paint.color
            set(value) {
                paint.color = value
            }

        fun awaitPainted(timeoutMs: Long): Boolean = latch.await(timeoutMs, TimeUnit.MILLISECONDS)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(paint.color)
            latch.countDown()
        }
    }
}
