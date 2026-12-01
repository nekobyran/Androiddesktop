package io.github.androiddesktop

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RetainedDisplayCapacityTest {
    @Test
    fun seventhDisplayReclaimsIdleEncoderAndFirstTaskResumes() {
        val core = PrivilegedCoreClient(InstrumentationRegistry.getInstrumentation().targetContext)
        val displays = mutableListOf<Int>()
        val target = "com.android.settings"
        fun PrivilegedCoreClient.Result.checked(): String {
            assertTrue(response, success)
            return response
        }
        fun field(stats: String, name: String): Long =
            Regex("""(?:^| )$name=(\d+)""").find(stats)!!.groupValues[1].toLong()
        fun create(): Int {
            val created = core.createTrustedDisplay(640, 480, 160, 30)
            assertTrue(created.response, created.success)
            return requireNotNull(created.info).displayId.also(displays::add)
        }
        fun awaitFrames(display: Int, before: Long): String {
            val deadline = SystemClock.uptimeMillis() + 8_000
            var stats: String
            do {
                stats = core.displayStats(display).checked()
                if (field(stats, "encodedFrames") > before) return stats
                Thread.sleep(50)
            } while (SystemClock.uptimeMillis() < deadline)
            error("Display $display produced no frames after $before: $stats")
        }

        try {
            val first = create()
            core.launch(first, target).checked()
            val task = field(core.taskStatus(first, target).checked(), "taskId")
            val applied = core.setDisplayFrameLimit(first, 12, 10).checked()
            val limited = awaitFrames(first, field(applied, "encodedFrames") + 1)
            assertEquals(10L, field(limited, "workerCpuPercent"))
            assertTrue(limited, field(limited, "workerChargedCpuUs") > 0)
            core.setDisplayVisible(first, false, 120_000).checked()
            repeat(5) { core.setDisplayVisible(create(), false, 120_000).checked() }

            val seventh = create()
            val seventhLimited = core.setDisplayFrameLimit(seventh, 15, 30).checked()
            assertEquals(15L, field(seventhLimited, "codedFrameLimitFps"))
            val paused = core.displayStats(first).checked()
            assertTrue(paused, paused.contains("encoderLive=false") && paused.contains("encoderReleaseConfirmed=true"))
            assertTrue(core.displayStats(seventh).checked().contains("encoderLive=true"))
            assertEquals(7, displays.distinct().size)
            val count = field(paused, "encodedFrames")
            core.setDisplayFrameLimit(first, 30, 100).checked()
            core.setDisplayVisible(first, true).checked()
            val resumed = awaitFrames(first, count)
            assertEquals(100L, field(resumed, "workerCpuPercent"))
            assertEquals(task, field(core.taskStatus(first, target).checked(), "taskId"))
            Log.i("AndroiddesktopCpuBudget", "retained=$displays task=$task limited=[$limited] paused=[$paused] resumed=[$resumed]")
        } finally {
            val errors = displays.asReversed().map { core.releaseTrustedDisplay(it) }.filterNot { it.success }
            assertTrue(errors.joinToString { it.response }, errors.isEmpty())
        }
    }
}
