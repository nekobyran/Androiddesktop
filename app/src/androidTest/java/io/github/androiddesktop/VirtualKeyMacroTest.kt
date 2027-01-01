package io.github.androiddesktop

import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_UP
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VirtualKeyMacroTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    @get:Rule
    val folder = TemporaryFolder(target.cacheDir)

    private val context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = folder.root
    }

    private data class Touch(val id: Int, val action: Int, val x: Int, val y: Int)
    private data class Sample(val touch: Touch, val time: Long)

    private val events = LinkedBlockingQueue<Sample>()
    private val engine = KeymapMacroEngine { id, action, x, y ->
        events.add(Sample(Touch(id, action, x, y), SystemClock.uptimeMillis()))
    }

    private val commands = """
        tap 0 0
        down 4 5
        wait 40
        move 6 7
        up
        swipe 10 20 99 79 48
    """.trimIndent()
    private val macro = KeymapControl("macro", KeymapControl.TYPE_MACRO, commands = commands)

    @Before
    fun checkTarget() {
        assertTrue(target.packageName, target.packageName.endsWith(".fitkeys"))
    }

    @After
    fun stopStreams() = main { cancelAll() }

    private fun main(block: KeymapMacroEngine.() -> Unit) {
        instrumentation.runOnMainSync { engine.block() }
    }

    private fun next(): Sample = events.poll(3, TimeUnit.SECONDS) ?: error("等待触摸回调超时")

    private fun expect(id: Int, action: Int, x: Int, y: Int): Long {
        val sample = next()
        assertEquals(Touch(id, action, x, y), sample.touch)
        return sample.time
    }

    private fun expectStopped() {
        val checkpoint = CountDownLatch(1)
        Handler(Looper.getMainLooper()).postDelayed({ checkpoint.countDown() }, 120)
        assertTrue(checkpoint.await(3, TimeUnit.SECONDS))
        assertNull(events.poll())
    }

    @Test
    fun rustCompilesPixelCommandsAndRejectsInvalidSequences() {
        assertArrayEquals(
            intArrayOf(
                ACTION_DOWN, 0, 0, ACTION_UP,
                ACTION_DOWN, 4, 5, 3, 40, ACTION_MOVE, 6, 7, ACTION_UP,
                ACTION_DOWN, 10, 20, 4, 99, 79, 48, ACTION_UP,
            ),
            DesktopCoreNative.keymapCompile(commands, 100, 80),
        )
        assertNull(KeymapMacroEngine.validate(commands, 100, 80))
        for (bad in listOf("tap 100 0", "tap 0 80", "up", "move 1 1", "down 1 1", "wait -1")) {
            assertNotNull(bad, KeymapMacroEngine.validate(bad, 100, 80))
        }
    }

    @Test
    fun releasedMacroFinishesWaitAndSwipeInOrder() {
        main {
            press(1, macro, 50, 60)
            release(1)
        }
        expect(1, ACTION_DOWN, 0, 0)
        expect(1, ACTION_UP, 0, 0)
        val down = expect(1, ACTION_DOWN, 4, 5)
        assertTrue(expect(1, ACTION_MOVE, 6, 7) - down >= 40)
        expect(1, ACTION_UP, 6, 7)
        val start = expect(1, ACTION_DOWN, 10, 20)
        var x = 10
        var y = 20
        do {
            val sample = next()
            val move = sample.touch
            assertEquals(1, move.id)
            assertEquals(ACTION_MOVE, move.action)
            assertTrue(move.x in x..99 && move.y in y..79)
            x = move.x
            y = move.y
            if (x == 99 && y == 79) assertTrue(sample.time - start >= 48)
        } while (x != 99 || y != 79)
        expect(1, ACTION_UP, 99, 79)
        expectStopped()
    }

    @Test
    fun movementAndFireKeepSeparatePointers() {
        main {
            press(2, KeymapControl("left", KeymapControl.TYPE_JOYSTICK), 10, 20)
            press(3, KeymapControl("right", KeymapControl.TYPE_SWIPE_FIRE), 90, 70)
            move(2, 20, 30)
            move(3, 85, 60)
            release(2)
            move(3, 80, 50)
            release(3)
        }
        expect(2, ACTION_DOWN, 10, 20)
        expect(3, ACTION_DOWN, 90, 70)
        expect(2, ACTION_MOVE, 20, 30)
        expect(3, ACTION_MOVE, 85, 60)
        expect(2, ACTION_UP, 20, 30)
        expect(3, ACTION_MOVE, 80, 50)
        expect(3, ACTION_UP, 80, 50)
        assertNull(events.poll())
    }

    @Test
    fun multiFinishesExactlyFourTapsAfterRelease() {
        val key = KeymapControl("multi", KeymapControl.TYPE_MULTI, intervalMs = 30, count = 4)
        main {
            press(4, key, 9, 8)
            release(4)
        }
        var previous = 0L
        repeat(key.count) {
            val time = expect(4, ACTION_DOWN, 9, 8)
            if (it > 0) assertTrue(time - previous >= key.intervalMs)
            previous = expect(4, ACTION_UP, 9, 8)
        }
        expectStopped()
    }

    @Test
    fun repeatStopsOnRelease() {
        val key = KeymapControl("repeat", KeymapControl.TYPE_REPEAT, intervalMs = 30)
        main { press(5, key, 3, 4) }
        repeat(2) {
            expect(5, ACTION_DOWN, 3, 4)
            expect(5, ACTION_UP, 3, 4)
        }
        main { release(5) }
        val pending = events.size
        assertEquals(0, pending % 2)
        repeat(pending / 2) {
            expect(5, ACTION_DOWN, 3, 4)
            expect(5, ACTION_UP, 3, 4)
        }
        expectStopped()
    }

    @Test
    fun repressAndCancelReleaseHeldPointersAndDiscardPendingCommands() {
        val delayed = macro.copy(commands = "down 2 3\nwait 50\nmove 4 5\nup")
        main {
            press(6, delayed, 0, 0)
            press(6, KeymapControl("drag", KeymapControl.TYPE_JOYSTICK), 8, 9)
        }
        expect(6, ACTION_DOWN, 2, 3)
        expect(6, ACTION_UP, 2, 3)
        expect(6, ACTION_DOWN, 8, 9)
        expectStopped()
        main {
            release(6)
            press(7, delayed, 0, 0)
            cancelAll()
        }
        expect(6, ACTION_UP, 8, 9)
        expect(7, ACTION_DOWN, 2, 3)
        expect(7, ACTION_UP, 2, 3)
        expectStopped()
    }

    @Test
    fun macroRequiresBothDimensionsBeforeSaving() {
        val profile = KeymapProfile("io.test.macro.fitkeys", listOf(macro), width = 640, height = 480)
        KeymapStore.save(context, profile)
        for (invalid in listOf(profile.copy(width = 0), profile.copy(height = 0))) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                KeymapStore.save(context, invalid)
            }
            assertTrue(error.message.orEmpty().contains("分辨率"))
            assertEquals(profile, KeymapStore.load(context, profile.packageName))
        }
    }

    @Test
    fun sharedPreviewPreservesLocalControlsAndPerAppSelection() {
        val a = "io.test.first.fitkeys"
        val b = "io.test.second.fitkeys"
        val localA = KeymapProfile(a, listOf(KeymapControl("a", KeymapControl.TYPE_TAP)))
        val localB = KeymapProfile(b, listOf(KeymapControl("b", KeymapControl.TYPE_MULTI, count = 5)))
        val shared = KeymapProfile(a, listOf(macro), enabled = false, shared = true, width = 640, height = 480)
        KeymapStore.save(context, localA)
        KeymapStore.save(context, localB)
        KeymapStore.save(context, shared)
        val preview = shared.copy(packageName = b, enabled = true)
        assertEquals(preview, KeymapStore.loadScope(context, b, true))
        assertEquals(localB, KeymapStore.load(context, b))
        assertEquals(localA.copy(enabled = false), KeymapStore.loadScope(context, a, false))
        KeymapStore.save(context, preview)
        assertEquals(shared, KeymapStore.load(context, a))
        assertEquals(preview, KeymapStore.load(context, b))
        KeymapStore.save(context, localA)
        assertEquals(localA, KeymapStore.load(context, a))
        assertEquals(preview, KeymapStore.load(context, b))
        assertEquals(localB, KeymapStore.loadScope(context, b, false))
    }
}
