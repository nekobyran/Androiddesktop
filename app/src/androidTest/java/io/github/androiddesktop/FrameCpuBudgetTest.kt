package io.github.androiddesktop

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class FrameCpuBudgetTest {
    @Test
    fun backgroundWorkerConsumesItsShareAndFocusWakesIt() {
        val budget = FrameCpuBudget().apply { setPercent(10) }
        val start = SystemClock.elapsedRealtimeNanos()
        repeat(5) {
            budget.awaitNextWork()
            budget.beginWork()
            consumeCpuMillis(12)
            budget.finishWork()
        }
        budget.awaitNextWork()
        val elapsedUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
        val cpuUs = budget.chargedCpuMicros()
        Log.i("AndroiddesktopCpuBudget", "workerCpuPercent=10 cpuUs=$cpuUs elapsedUs=$elapsedUs")
        assertTrue("Five CPU-bound units must account for at least 60ms: $cpuUs us", cpuUs >= 60_000)
        assertTrue("10% worker used $cpuUs us over $elapsedUs us", cpuUs * 10 <= elapsedUs + 2_000)

        budget.setPercent(1)
        val waiting = CountDownLatch(1)
        val resumed = CountDownLatch(1)
        val worker = Thread {
            budget.beginWork()
            consumeCpuMillis(40)
            budget.finishWork()
            waiting.countDown()
            budget.awaitNextWork()
            resumed.countDown()
        }.apply { start() }
        try {
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            val deadline = SystemClock.uptimeMillis() + 1_000
            while (worker.state != Thread.State.TIMED_WAITING && SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(1)
            }
            assertTrue("Worker must be waiting on CPU debt", worker.state == Thread.State.TIMED_WAITING)
            val focusedAt = SystemClock.elapsedRealtimeNanos()
            budget.setPercent(100)
            assertTrue("Focus must release the existing wait", resumed.await(1, TimeUnit.SECONDS))
            Log.i("AndroiddesktopCpuBudget", "workerCpuPercent=100 resumeUs=${(SystemClock.elapsedRealtimeNanos() - focusedAt) / 1_000}")
        } finally {
            worker.interrupt()
        }
    }

    private fun consumeCpuMillis(millis: Long) {
        val start = Debug.threadCpuTimeNanos()
        check(start >= 0) { "Thread CPU clock unavailable" }
        val target = start + TimeUnit.MILLISECONDS.toNanos(millis)
        while (Debug.threadCpuTimeNanos() < target) {
            // A continuously runnable frame worker exercises the cap even on a static test display.
        }
    }
}
