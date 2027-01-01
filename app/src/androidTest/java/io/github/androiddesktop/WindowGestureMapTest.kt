package io.github.androiddesktop

import android.content.Context
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.WindowGestureMap.Action
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

internal fun withWorkspaceSwipeMapping(context: Context, count: Int, distance: Float, swipe: () -> Unit) {
    val direction = if (distance > 0f) 2 else 3
    val previous = WindowGestureMap.get(context, count, direction)
    val action = when {
        count == 4 -> Action.Overview
        distance > 0f -> Action.WorkspaceDown
        else -> Action.WorkspaceUp
    }
    WindowGestureMap.set(context, count, direction, action)
    try {
        swipe()
    } finally {
        WindowGestureMap.set(context, count, direction, previous)
    }
}

@RunWith(AndroidJUnit4::class)
class WindowGestureMapTest {
    @Test
    fun threeFingerFocus() = NiriWorkspaceIntegrationTest().withTabbedWorkspace { host, _, manager ->
        val activity = host.hostActivity
        val density = activity.resources.displayMetrics.density
        fun swipe(dx: Float, dy: Float, expected: Int) {
            val down = android.os.SystemClock.uptimeMillis()
            fun send(n: Int, action: Int, offset: Float, ms: Long) {
                val props = Array(n) { index -> MotionEvent.PointerProperties().apply {
                    id = index
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                } }
                val coords = Array(n) { index -> MotionEvent.PointerCoords().apply {
                    x = host.windowLayer.width * 0.24f + (index * 12f + offset * dx) * density
                    y = host.windowLayer.height * 0.5f + offset * dy * density
                    pressure = 1f
                    size = 1f
                } }
                val e = MotionEvent.obtain(down, down + ms, action, n, props, coords,
                    0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                activity.dispatchTouchEvent(e)
                e.recycle()
            }
            send(1, MotionEvent.ACTION_DOWN, 0f, 0)
            for (i in 1..2) send(i + 1, MotionEvent.ACTION_POINTER_DOWN or (i shl 8), 0f, i.toLong())
            send(3, MotionEvent.ACTION_MOVE, 1f, 60)
            for (i in 2 downTo 1) send(i + 1, MotionEvent.ACTION_POINTER_UP or (i shl 8), 1f, 67L - i)
            send(1, MotionEvent.ACTION_UP, 1f, 70)
            assertEquals("swipe $dx,$dy", expected, manager.snapshot().focusedWindowId)
        }
        swipe(0f, -120f, 31)
        swipe(0f, 120f, 32)
        swipe(240f, 0f, 40)
        swipe(-240f, 0f, 32)
    }

    @Test
    fun directionsAreIndependentAndResetRestoresDefaults() {
        val context = InstrumentationRegistry.getInstrumentation().context
        fun read(fingers: Int) = (0..3).map { WindowGestureMap.get(context, fingers, it) }
        val three = listOf(Action.FocusLeft, Action.FocusRight, Action.FocusUp, Action.FocusDown)
        val four = listOf(Action.WorkspaceDown, Action.WorkspaceUp, Action.Overview, Action.Overview)
        WindowGestureMap.reset(context)
        try {
            assertEquals(three, read(3))
            assertEquals(four, read(4))
            for (action in Action.entries) {
                WindowGestureMap.set(context, 3, 1, action)
                assertEquals(action, WindowGestureMap.get(context, 3, 1))
                assertEquals(four, read(4))
            }
            WindowGestureMap.set(context, 3, 1, Action.Disabled)
            WindowGestureMap.set(context, 4, 1, Action.ToggleFullscreen)
            assertEquals(Action.Disabled, WindowGestureMap.get(context, 3, 1))
            assertEquals(Action.ToggleFullscreen, WindowGestureMap.get(context, 4, 1))
            assertEquals(Action.Overview, WindowGestureMap.get(context, 4, 2))
        } finally {
            WindowGestureMap.reset(context)
        }
        assertEquals(three, read(3))
        assertEquals(four, read(4))
    }
}
