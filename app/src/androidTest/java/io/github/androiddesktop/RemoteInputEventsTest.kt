package io.github.androiddesktop

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class RemoteInputEventsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun pointerButtonsScrollKeyboardAndReleaseReachActivity() {
        val client = PrivilegedCoreClient(instrumentation.targetContext)
        val packageName = instrumentation.targetContext.packageName
        val userId = android.os.Process.myUid() / 100_000
        val ping = client.ping()
        assertTrue(ping.response, ping.success)
        assertTrue(
            ping.response,
            ping.response.contains("protocol=${PrivilegedCoreClient.CORE_PROTOCOL_VERSION}"),
        )

        val created = client.createTrustedDisplay(width = 800, height = 600, densityDpi = 160, fps = 60)
        assertTrue(created.response, created.success)
        val display = requireNotNull(created.info) { created.response }
        assertTrue(created.response, display.trusted)
        val motionEvents = CopyOnWriteArrayList<MotionEvent>()
        val keyEvents = CopyOnWriteArrayList<KeyEvent>()
        val inputOrder = CopyOnWriteArrayList<String>()
        val activityRef = AtomicReference<Activity?>()
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity) activityRef.set(activity)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        val application = instrumentation.targetContext.applicationContext as Application
        application.registerActivityLifecycleCallbacks(lifecycle)
        var capture: CapturingWindowCallback? = null
        try {
            val unowned = client.pointer(0, "HOVER_MOVE", 1, 1, 0, 0)
            assertFalse(unowned.response, unowned.success)
            assertTrue(unowned.response, unowned.response.contains("ERR trusted display not owned id=0"))
            val launched = client.launch(display.displayId, packageName, userId)
            assertTrue(launched.response, launched.success)
            val activity = awaitValue("MainActivity laid out on trusted display", diagnostics = {
                var summary = "no resumed Activity"
                instrumentation.runOnMainSync {
                    activityRef.get()?.let {
                        val decor = it.window.decorView
                        summary = "destroyed=${it.isDestroyed} finishing=${it.isFinishing} " +
                            "attached=${decor.isAttachedToWindow} visibility=${decor.visibility} " +
                            "size=${decor.width}x${decor.height} focus=${decor.hasWindowFocus()}"
                    }
                }
                summary
            }) {
                var ready: Activity? = null
                instrumentation.runOnMainSync {
                    activityRef.get()?.let {
                        val decor = it.window.decorView
                        if (!it.isDestroyed && !it.isFinishing && decor.isShown &&
                            decor.width > 0 && decor.height > 0 && decor.hasWindowFocus()
                        ) {
                            ready = it
                        }
                    }
                }
                ready
            }
            @Suppress("DEPRECATION")
            val activityDisplayId = activity.windowManager.defaultDisplay.displayId
            assertEquals(display.displayId, activityDisplayId)
            instrumentation.runOnMainSync {
                val delegate = activity.window.callback
                val wrapper = CapturingWindowCallback(delegate, motionEvents, keyEvents, inputOrder)
                capture = wrapper
                activity.window.setCallback(wrapper)
            }
            instrumentation.runOnMainSync {
                val decor = activity.window.decorView
                Log.i("AndroiddesktopInputTest", "INPUT_WINDOW display=$activityDisplayId focus=${decor.hasWindowFocus()} size=${decor.width}x${decor.height}")
            }

            assertEquals(
                "OK",
                pointer(client, display.displayId, "HOVER_ENTER", 100, 100, 0, 0).substringBefore(" "),
            )
            pointer(client, display.displayId, "DOWN", 100, 100, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY)
            pointer(client, display.displayId, "MOVE", 300, 220, MotionEvent.BUTTON_PRIMARY, 0)
            pointer(
                client,
                display.displayId,
                "DOWN",
                300,
                220,
                MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY,
                MotionEvent.BUTTON_SECONDARY,
            )
            pointer(
                client,
                display.displayId,
                "MOVE",
                340,
                250,
                MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY,
                0,
            )
            pointer(
                client,
                display.displayId,
                "UP",
                340,
                250,
                MotionEvent.BUTTON_PRIMARY,
                MotionEvent.BUTTON_SECONDARY,
            )
            pointer(client, display.displayId, "UP", 340, 250, 0, MotionEvent.BUTTON_PRIMARY)
            pointer(client, display.displayId, "DOWN", 420, 300, MotionEvent.BUTTON_TERTIARY, MotionEvent.BUTTON_TERTIARY)
            pointer(client, display.displayId, "UP", 420, 300, 0, MotionEvent.BUTTON_TERTIARY)
            val scroll = client.scroll(display.displayId, 460, 320, 1.5f, -2.25f, 0)
            assertTrue(scroll.response, scroll.success)
            val keyDown = client.keyboard(display.displayId, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
            assertTrue(keyDown.response, keyDown.success)
            val keyRepeat = client.keyboard(display.displayId, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON, 1)
            assertTrue(keyRepeat.response, keyRepeat.success)
            val keyUp = client.keyboard(display.displayId, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)
            assertTrue(keyUp.response, keyUp.success)

            awaitCondition("mouse and keyboard events", diagnostics = {
                "motion=${motionEvents.map { "${it.actionMasked}:${it.buttonState}" }} " +
                    "keys=${keyEvents.map { "${it.keyCode}:${it.action}" }}"
            }) {
                motionEvents.any { it.actionMasked == MotionEvent.ACTION_UP && it.buttonState == 0 } &&
                    motionEvents.any { it.actionMasked == MotionEvent.ACTION_SCROLL } &&
                    keyEvents.any { it.keyCode == KeyEvent.KEYCODE_A && it.action == KeyEvent.ACTION_UP }
            }
            val mouse = motionEvents.toList()
            assertTrue("mouse events must be SOURCE_MOUSE", mouse.all { it.source == android.view.InputDevice.SOURCE_MOUSE })
            assertTrue("mouse events must use a mouse tool", mouse.all { it.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE })
            assertTrue("mouse pointer pressure must be set", mouse.filter { it.actionMasked != MotionEvent.ACTION_SCROLL }.all { it.getPressure(0) > 0f })

            val primaryDown = mouse.first { it.actionMasked == MotionEvent.ACTION_DOWN }
            val primaryPress = mouse.first { it.actionMasked == MotionEvent.ACTION_BUTTON_PRESS }
            assertEquals(MotionEvent.BUTTON_PRIMARY, primaryPress.actionButton)
            val drag = mouse.first { it.actionMasked == MotionEvent.ACTION_MOVE && it.containsDisplayPoint(300f, 220f) }
            assertTrue("DOWN local=(${primaryDown.x},${primaryDown.y}) raw=(${primaryDown.rawX},${primaryDown.rawY})", primaryDown.containsDisplayPoint(100f, 100f))
            assertEquals(MotionEvent.BUTTON_PRIMARY, drag.buttonState)
            assertTrue(drag.downTime == primaryDown.downTime)

            val secondPress = mouse.filter { it.actionMasked == MotionEvent.ACTION_BUTTON_PRESS }[1]
            assertEquals(MotionEvent.BUTTON_SECONDARY, secondPress.actionButton)
            assertTrue(mouse.any {
                it.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE &&
                    it.actionButton == MotionEvent.BUTTON_SECONDARY &&
                    it.buttonState == MotionEvent.BUTTON_PRIMARY
            })
            assertTrue(mouse.any {
                it.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                    it.actionButton == MotionEvent.BUTTON_TERTIARY
            })
            assertTrue(mouse.any {
                it.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE &&
                    it.actionButton == MotionEvent.BUTTON_TERTIARY
            })
            assertTrue(mouse.count { it.actionMasked == MotionEvent.ACTION_UP && it.buttonState == 0 } >= 2)

            val scrollEvent = mouse.first { it.actionMasked == MotionEvent.ACTION_SCROLL }
            assertEquals(1.5f, scrollEvent.getAxisValue(MotionEvent.AXIS_HSCROLL), 0.001f)
            assertEquals(-2.25f, scrollEvent.getAxisValue(MotionEvent.AXIS_VSCROLL), 0.001f)

            val aKeys = keyEvents.filter { it.keyCode == KeyEvent.KEYCODE_A }
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), aKeys.map { it.action })
            assertEquals(listOf(0, 1, 0), aKeys.map { it.repeatCount })
            assertEquals(KeyEvent.META_CTRL_ON, aKeys[0].metaState)
            assertEquals(KeyEvent.META_CTRL_ON, aKeys[1].metaState)
            assertTrue(aKeys[0].downTime == aKeys[1].downTime && aKeys[1].downTime == aKeys[2].downTime)

            val releaseStart = motionEvents.size
            val releaseOrderStart = inputOrder.size
            pointer(client, display.displayId, "DOWN", 500, 360, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY)
            assertTrue(
                client.keyboard(
                    display.displayId,
                    KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_SHIFT_LEFT,
                    KeyEvent.META_SHIFT_ON,
                ).success,
            )
            val released = client.releaseInput(display.displayId)
            assertTrue(released.response, released.success)
            awaitCondition("release-input events") {
                motionEvents.drop(releaseStart).any { it.actionMasked == MotionEvent.ACTION_UP } &&
                    keyEvents.any { it.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT && it.action == KeyEvent.ACTION_UP }
            }
            val shiftUp = keyEvents.last { it.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT && it.action == KeyEvent.ACTION_UP }
            assertEquals(0, shiftUp.metaState)
            val cleanupMotion = motionEvents.drop(releaseStart)
            assertTrue(cleanupMotion.any {
                it.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE && it.actionButton == MotionEvent.BUTTON_PRIMARY
            })
            assertTrue(cleanupMotion.any { it.actionMasked == MotionEvent.ACTION_UP && it.buttonState == 0 })
            val releaseOrder = inputOrder.drop(releaseOrderStart)
            // Key and pointer callbacks use separate asynchronous dispatch paths.
            // Their individual release states are verified above; pointer ordering stays observable.
            assertTrue(
                releaseOrder.indexOf("button-release") < releaseOrder.indexOf("up"),
            )
            val hoverReleaseStart = motionEvents.size
            pointer(client, display.displayId, "HOVER_ENTER", 500, 360, 0, 0)
            val hoverReleased = client.releaseInput(display.displayId)
            assertTrue(hoverReleased.response, hoverReleased.success)
            awaitCondition("hover release") {
                motionEvents.drop(hoverReleaseStart).any { it.actionMasked == MotionEvent.ACTION_HOVER_EXIT }
            }
            val repeatedRelease = client.releaseInput(display.displayId)
            assertTrue(repeatedRelease.response, repeatedRelease.success)
        } finally {
            try {
                capture?.let { wrapper ->
                    activityRef.get()?.let { activity ->
                        instrumentation.runOnMainSync { activity.window.setCallback(wrapper.delegate) }
                    }
                }
                val cleanupInput = client.releaseInput(display.displayId)
                assertTrue(cleanupInput.response, cleanupInput.success)
            } finally {
                try {
                    val cleanupMove = client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
                    assertTrue(cleanupMove.response, cleanupMove.success)
                } finally {
                    try {
                        val cleanupRelease = client.releaseTrustedDisplay(display.displayId)
                        assertTrue(cleanupRelease.response, cleanupRelease.success)
                    } finally {
                        application.unregisterActivityLifecycleCallbacks(lifecycle)
                        motionEvents.forEach { it.recycle() }
                    }
                }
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
    ): String {
        val result = client.pointer(displayId, action, x, y, buttons, actionButton)
        assertTrue(result.response, result.success)
        return result.response
    }

    private fun <T : Any> awaitValue(
        stage: String,
        timeoutMs: Long = 10_000L,
        diagnostics: () -> String = { "" },
        value: () -> T?,
    ): T {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            value()?.let { return it }
            SystemClock.sleep(40L)
        }
        throw AssertionError("Timed out: $stage ${diagnostics()}")
    }

    private fun awaitCondition(
        stage: String,
        timeoutMs: Long = 10_000L,
        diagnostics: () -> String = { "" },
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(40L)
        }
        throw AssertionError("Timed out: $stage ${diagnostics()}")
    }

    private fun MotionEvent.containsDisplayPoint(targetX: Float, targetY: Float): Boolean {
        // The protocol uses display pixels. Window insets can change its local origin.
        val offsetX = rawX - x
        val offsetY = rawY - y
        for (index in 0 until historySize) {
            if (getHistoricalX(index) + offsetX == targetX && getHistoricalY(index) + offsetY == targetY) return true
        }
        return rawX == targetX && rawY == targetY
    }

    private class CapturingWindowCallback(
        val delegate: Window.Callback,
        private val motionEvents: MutableList<MotionEvent>,
        private val keyEvents: MutableList<KeyEvent>,
        private val inputOrder: MutableList<String>,
    ) : Window.Callback by delegate {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            recordMotion(event)
            if (event.source == android.view.InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchTouchEvent(event)
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            recordMotion(event)
            if (event.source == android.view.InputDevice.SOURCE_MOUSE) return true
            return delegate.dispatchGenericMotionEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            keyEvents.add(KeyEvent(event))
            if (event.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT && event.action == KeyEvent.ACTION_UP) {
                inputOrder.add("shift-up")
            }
            return true
        }

        private fun recordMotion(event: MotionEvent) {
            motionEvents.add(MotionEvent.obtain(event))
            when (event.actionMasked) {
                MotionEvent.ACTION_BUTTON_RELEASE -> inputOrder.add("button-release")
                MotionEvent.ACTION_UP -> inputOrder.add("up")
                MotionEvent.ACTION_HOVER_EXIT -> inputOrder.add("hover-exit")
            }
        }
    }
}
