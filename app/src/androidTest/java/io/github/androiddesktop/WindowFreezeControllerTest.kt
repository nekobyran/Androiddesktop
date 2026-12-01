package io.github.androiddesktop

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowFreezeControllerTest {
    @Test fun staleCaptureAfterRefocusDoesNotFreezeNewIdlePeriod() {
        var now = 0L
        val target = CaptureTarget()
        val controller = WindowFreezeController(idleTimeoutMs = 10_000L, clock = { now }, target = target)
        controller.onFocusChanged(1, true)
        controller.onFocusChanged(2, true)
        now = 10_000L
        controller.onTick()
        assertEquals(1, target.pendingId)

        now++
        controller.onFocusChanged(1, true)
        controller.onFocusChanged(2, true)
        val stale = frame()
        target.complete(stale)
        assertTrue(stale.isRecycled)
        assertEquals(WindowFreezeController.State.Idle, controller.stateOf(1))
        assertNull(target.appliedId)
        assertEquals(10_000L, controller.nextIdleCheckDelayMs())

        now += 10_000L
        controller.onTick()
        val current = frame()
        target.complete(current)
        assertEquals(1, target.appliedId)
        assertEquals(WindowFreezeController.State.Frozen, controller.stateOf(1))
        controller.release()
    }

    @Test fun staleCaptureAfterVisibilityChangeRestartsIdlePeriod() {
        var now = 0L
        val target = CaptureTarget()
        val controller = WindowFreezeController(idleTimeoutMs = 10_000L, clock = { now }, target = target)
        controller.onFocusChanged(1, false)
        now = 10_000L
        controller.onTick()
        controller.onVisibilityChanged(1, false)
        now++
        controller.onVisibilityChanged(1, true)
        val stale = frame()
        target.complete(stale)

        assertTrue(stale.isRecycled)
        assertEquals(WindowFreezeController.State.Idle, controller.stateOf(1))
        assertNull(target.appliedId)
        assertEquals(10_000L, controller.nextIdleCheckDelayMs())
    }

    @Test fun failedCaptureBackoffDoesNotDelayAnotherWindowsDeadline() {
        var now = 0L
        val target = CaptureTarget()
        val controller = WindowFreezeController(idleTimeoutMs = 10_000L, clock = { now }, target = target)
        assertNull(controller.nextIdleCheckDelayMs())
        controller.onFocusChanged(1, false)
        assertEquals(10_000L, controller.nextIdleCheckDelayMs())
        now = 10_000L
        assertEquals(0L, controller.nextIdleCheckDelayMs())
        controller.onTick()
        target.complete(null)
        assertEquals(30_000L, controller.nextIdleCheckDelayMs())

        now = 15_000L
        controller.onFocusChanged(2, false)
        assertEquals(10_000L, controller.nextIdleCheckDelayMs())
        now = 25_000L
        controller.onTick()
        assertEquals(2, target.pendingId)
        target.complete(null)
        assertEquals(15_000L, controller.nextIdleCheckDelayMs())
    }

    @Test fun pendingCaptureDoesNotCauseBusyPollingOrDelayFutureDeadline() {
        var now = 0L
        val target = CaptureTarget()
        val controller = WindowFreezeController(idleTimeoutMs = 10_000L, clock = { now }, target = target)
        controller.onFocusChanged(1, false)
        controller.onFocusChanged(2, false)
        now = 8_000L
        controller.onFocusChanged(3, false)
        now = 10_000L
        controller.onTick()
        assertEquals(1, target.pendingId)
        assertEquals(8_000L, controller.nextIdleCheckDelayMs())
        controller.onVisibilityChanged(3, false)
        assertEquals(30_000L, controller.nextIdleCheckDelayMs())
    }

    private fun frame(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    private class CaptureTarget : WindowFreezeController.FreezeTarget {
        var pendingId: Int? = null
        var appliedId: Int? = null
        private var pending: ((Bitmap?) -> Unit)? = null

        override fun captureFrozenFrame(windowId: Int, callback: (Bitmap?) -> Unit) {
            check(pending == null)
            pendingId = windowId
            pending = callback
        }

        override fun applyFrozenFrame(windowId: Int, frame: Bitmap) {
            appliedId = windowId
        }

        override fun clearFrozenFrame(windowId: Int, frame: Bitmap) {
            frame.recycle()
        }

        fun complete(frame: Bitmap?) {
            val callback = checkNotNull(pending)
            pending = null
            pendingId = null
            callback(frame)
        }
    }
}
