package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WallpaperCompatibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    /** Test-only silent 60 fps H.264 clip, delivered into the isolated app files directory. */
    @Test
    fun nativeVideoRateDoesNotDiscardEveryOtherFrame() {
        check(context.packageName.endsWith(".browserqa"))
        val file = context.getFileStreamPath("wallpaper-60.mp4")
        check(file.isFile)
        val source = android.net.Uri.fromFile(file)
        val first = CountDownLatch(1)
        lateinit var view: DesktopVideoWallpaperView
        val manual = DesktopCustomization.Default.copy(wallpaperVideoNativeRate = false, wallpaperTargetFps = 30)
        val automatic = DesktopCustomization.Default
        assertTrue(automatic.wallpaperVideoNativeRate)
        withMigrationWindow { scenario ->
            scenario.onActivity { activity ->
                view = DesktopVideoWallpaperView(activity)
                activity.setContentView(view)
                view.firstFrame = { first.countDown() }
                view.setSource(source, manual.wallpaperRenderSettings())
                view.play()
            }
            fun measure(config: DesktopCustomization): Double {
                val done = CountDownLatch(1)
                var fps = 0.0
                scenario.onActivity {
                    view.setRenderSettings(config.wallpaperRenderSettings())
                    val texture = view.getChildAt(0) as android.view.TextureView
                    val start = SystemClock.elapsedRealtime() + 600L
                    var last = Long.MIN_VALUE
                    var count = 0
                    val sample = object : Runnable {
                        override fun run() {
                            val elapsed = SystemClock.elapsedRealtime() - start
                            val stamp = texture.surfaceTexture?.timestamp
                            if (elapsed >= 0 && stamp != null && stamp != last) {
                                count++
                                last = stamp
                            }
                            if (elapsed < 3200) view.postOnAnimation(this)
                            else {
                                fps = count * 1000.0 / elapsed
                                done.countDown()
                            }
                        }
                    }
                    view.postOnAnimation(sample)
                }
                assertTrue(done.await(10, TimeUnit.SECONDS))
                return fps
            }
            try {
                assertTrue(first.await(15, TimeUnit.SECONDS))
                val limited = measure(manual)
                val native = measure(automatic)
                val report = "60fps source, TextureView fps limited=$limited native=$native"
                instrumentation.sendStatus(2, android.os.Bundle().apply { putString("evidence", report) })
                assertTrue(report, limited > 0 && limited <= 32 && native > limited * 1.2)
            } finally {
                scenario.onActivity { view.dispose() }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
    fun sevenEffectsOnPrivateDisplay() {
        check(context.packageName != "io.github.androiddesktop") { "Requires an isolated test application ID" }
        assumeFalse(AppMotion.reducedMotion(context))

        val width = 64
        val height = 40
        val duration = 1000
        val effects = PaperEffect.pool
        val geometry = WallpaperGeometry(37.0, .375f, .625f, 1f, 11)
        assertEquals(7, effects.size)

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pattern = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until height) for (x in 0 until width) {
                val green = (x / 8 + y / 5) % 2
                pattern.setPixel(x, y, Color.rgb(0, green * 255, 255))
            }
            val expected = IntArray(width * height).also {
                pattern.getPixels(it, 0, width, 0, 0, width, height)
            }

            withMigrationWindow { scenario ->
                lateinit var activity: MainActivity
                lateinit var surface: FrameLayout
                lateinit var incoming: WallpaperImageView
                lateinit var outgoing: WallpaperImageView
                var motion: ValueAnimator? = null

                try {
                    scenario.onActivity {
                        activity = it
                        outgoing = WallpaperImageView(activity).apply {
                            setImageDrawable(ColorDrawable(Color.RED))
                        }
                        incoming = WallpaperImageView(activity).apply {
                            setImageBitmap(pattern)
                        }
                        surface = FrameLayout(activity).apply {
                            addView(outgoing, FrameLayout.LayoutParams(width, height))
                            addView(incoming, FrameLayout.LayoutParams(width, height))
                        }
                        activity.setContentView(surface, ViewGroup.LayoutParams(width, height))
                    }
                    await("wallpaper compatibility surface ready") {
                        runOnMain {
                            surface.width == width && surface.height == height &&
                                incoming.width == width && incoming.height == height &&
                                outgoing.width == width && outgoing.height == height &&
                                incoming.isHardwareAccelerated && surface.isAttachedToWindow
                        }
                    }

                    context.openFileOutput("wallpaper-compat.rgba", Context.MODE_PRIVATE).buffered().use { stream ->
                        val bytes = ByteArray(width * height * 4)
                        for (effect in effects) {
                            runOnMain {
                                incoming.alpha = 0f
                                outgoing.alpha = 1f
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    incoming.setRenderEffect(null)
                                    outgoing.setRenderEffect(null)
                                }
                                motion = wallpaperBlend(
                                    incoming,
                                    outgoing,
                                    WallpaperTransitions(effect, PaperEasing.Linear),
                                    effect,
                                    duration,
                                    WallpaperRenderSettings.Default,
                                    geometry,
                                ).also {
                                    it.start()
                                    it.pause()
                                }
                            }
                            try {
                                for (i in 0..60) {
                                    val pixels = captureWallpaperFrame(
                                        activity,
                                        surface,
                                        output,
                                        { requireNotNull(motion) },
                                        (i * duration + 30) / 60,
                                    )
                                    assertTrue("$effect frame $i is empty", pixels.isNotEmpty() && pixels.any { it != 0 })
                                    if (i == 0) {
                                        assertTrue("$effect first endpoint", pixels.all { it == Color.RED })
                                    }
                                    if (i == 60) {
                                        assertTrue("$effect last endpoint", pixels.contentEquals(expected))
                                    }
                                    for ((j, color) in pixels.withIndex()) {
                                        bytes[j * 4] = (color ushr 16).toByte()
                                        bytes[j * 4 + 1] = (color ushr 8).toByte()
                                        bytes[j * 4 + 2] = color.toByte()
                                        bytes[j * 4 + 3] = (color ushr 24).toByte()
                                    }
                                    stream.write(bytes)
                                }
                            } finally {
                                runOnMain {
                                    motion?.cancel()
                                    motion = null
                                }
                            }
                        }
                    }
                } finally {
                    runOnMain {
                        motion?.cancel()
                        motion = null
                    }
                }
            }

            val record = File(context.filesDir, "wallpaper-compat.rgba")
            val expectedBytes = effects.size.toLong() * 61 * width * height * 4
            assertTrue("wallpaper record missing or empty", record.isFile && record.length() > 0)
            assertEquals("wallpaper record size", expectedBytes, record.length())
        } finally {
            output.recycle()
            pattern.recycle()
        }
    }

    private fun captureWallpaperFrame(
        activity: MainActivity,
        surface: View,
        output: Bitmap,
        animation: () -> ValueAnimator,
        ms: Int,
    ): IntArray {
        val width = output.width
        val height = output.height
        val committed = CountDownLatch(1)
        runOnMain {
            animation().currentPlayTime = ms.toLong()
            surface.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
            surface.invalidate()
        }
        assertTrue("frame commit timed out at ${ms}ms", committed.await(5, TimeUnit.SECONDS))

        val copied = CountDownLatch(1)
        val status = AtomicInteger(-1)
        runOnMain {
            val location = IntArray(2)
            surface.getLocationInWindow(location)
            PixelCopy.request(
                activity.window,
                Rect(location[0], location[1], location[0] + width, location[1] + height),
                output,
                {
                    status.set(it)
                    copied.countDown()
                },
                Handler(Looper.getMainLooper()),
            )
        }
        assertTrue("PixelCopy timed out at ${ms}ms", copied.await(5, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, status.get())
        return IntArray(width * height).also {
            output.getPixels(it, 0, width, 0, 0, width, height)
        }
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
